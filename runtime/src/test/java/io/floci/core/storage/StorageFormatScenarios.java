package io.floci.core.storage;

import io.floci.core.storage.AwsStoredModels.ChecksumType;
import io.floci.core.storage.AwsStoredModels.ExportDescription;
import io.floci.core.storage.AwsStoredModels.Message;
import io.floci.core.storage.AwsStoredModels.MessageAttributeValue;
import io.floci.core.storage.AwsStoredModels.Part;
import io.floci.core.storage.AwsStoredModels.S3Object;
import io.floci.core.storage.AwsStoredModels.Secret;
import io.floci.core.storage.AwsStoredModels.SecretVersion;
import tools.jackson.core.type.TypeReference;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The stores behind the files in {@code src/test/resources/storage/{persistent,hybrid,wal}}, and the records in
 * them.
 *
 * <p>Each {@code write*} method runs one fixed sequence of operations against a real backend in
 * {@code work} and copies the files the backend left on disk into {@code out} before shutting it
 * down (shutdown compacts a log away). The fixtures were produced by these methods in floci-aws with its
 * Jackson 2 mappers and stored models ({@link AwsStoredModels} has their shapes); {@link StorageFormatFixtureTest}
 * runs them again with this code and compares the bytes.
 */
final class StorageFormatScenarios {

    static final String ACCOUNT = "000000000000";
    static final String OTHER_ACCOUNT = "111111111111";
    static final long INTERVAL_MS = 3_600_000;
    static final String SCOPED_RECORDS = "scoped-records.json";
    static final String DEFAULT_REGION = "us-east-1";

    static final TypeReference<Map<String, Secret>> SECRETS = new TypeReference<>() {};
    static final TypeReference<Map<String, List<Message>>> MESSAGES = new TypeReference<>() {};
    static final TypeReference<Map<String, ExportDescription>> EXPORTS = new TypeReference<>() {};
    static final TypeReference<Map<String, S3Object>> OBJECTS = new TypeReference<>() {};
    static final TypeReference<Map<String, String>> STRINGS = new TypeReference<>() {};

    // Sub-second and whole-second instants: Jackson writes the two differently in both of its forms.
    static final Instant T1 = Instant.parse("2026-03-14T15:09:26.535897932Z");
    static final Instant T2 = Instant.parse("2026-01-01T00:00:00Z");
    static final Instant T3 = Instant.parse("2026-06-30T23:59:59.120Z");

    static final String SQS_QUEUE = ACCOUNT + "/us-east-1/orders.fifo";

    private StorageFormatScenarios() {
    }

    // --- write-ahead log (WalStorage): puts, deletes, both batch kinds, a snapshot ---

    /**
     * {@code wal/secrets-snapshot.json} and {@code wal/secrets.wal}: two secrets compacted into the
     * snapshot, then a log of PUT, DELETE, BATCH (two entries and one) and DELETE_BATCH (two keys and
     * one) records, including an unprefixed pre-multi-account key.
     */
    static void writeSecretsWal(Path work, Path out) {
        Path snapshot = work.resolve("secrets-snapshot.json");
        Path log = work.resolve("secrets.wal");
        WalStorage<String, Secret> store = new WalStorage<>(snapshot, log, SECRETS, INTERVAL_MS, WalDialect.AWS_CBOR);
        store.load();
        try {
            store.put(ACCOUNT + "/alpha", secret("alpha"));
            store.put(ACCOUNT + "/zeta", minimalSecret("zeta"));
            store.flush();

            store.put(ACCOUNT + "/beta", minimalSecret("beta"));
            store.put("legacy-gamma", minimalSecret("legacy-gamma"));
            store.delete(ACCOUNT + "/beta");
            Map<String, Secret> batch = new LinkedHashMap<>();
            batch.put(OTHER_ACCOUNT + "/delta", secret("delta"));
            batch.put(ACCOUNT + "/epsilon", minimalSecret("epsilon"));
            store.apply(StorageBatch.puts(batch));
            store.apply(StorageBatch.deletes(new LinkedHashSet<>(List.of(ACCOUNT + "/epsilon", ACCOUNT + "/never-written"))));
            store.apply(StorageBatch.puts(Map.of(ACCOUNT + "/alpha", rotatedSecret("alpha"))));
            store.apply(StorageBatch.deletes(Set.of(ACCOUNT + "/zeta")));
            store.delete(OTHER_ACCOUNT + "/never-written");

            copy(snapshot, out.resolve("wal/secrets-snapshot.json"));
            copy(log, out.resolve("wal/secrets.wal"));
        } finally {
            store.shutdown();
        }
    }

    /** The store {@code wal/secrets-*} holds once the log is replayed over the snapshot. */
    static Map<String, Secret> secretsWalContents() {
        Map<String, Secret> expected = new LinkedHashMap<>();
        expected.put(ACCOUNT + "/alpha", rotatedSecret("alpha"));
        expected.put("legacy-gamma", minimalSecret("legacy-gamma"));
        expected.put(OTHER_ACCOUNT + "/delta", secret("delta"));
        return expected;
    }

    /** {@code wal/sqs-messages.wal}: PUT records of message lists (binary attributes, instants). */
    static void writeMessagesWal(Path work, Path out) {
        Path log = work.resolve("sqs-messages.wal");
        WalStorage<String, List<Message>> store =
                new WalStorage<>(work.resolve("sqs-messages-snapshot.json"), log, MESSAGES, INTERVAL_MS,
                        WalDialect.AWS_CBOR);
        store.load();
        try {
            messagesContents().forEach(store::put);
            copy(log, out.resolve("wal/sqs-messages.wal"));
        } finally {
            store.shutdown();
        }
    }

    /** {@code wal/dynamodb-exports.wal}: a PUT and a one-entry BATCH of BigDecimal-bearing records. */
    static void writeExportsWal(Path work, Path out) {
        Path log = work.resolve("dynamodb-exports.wal");
        WalStorage<String, ExportDescription> store =
                new WalStorage<>(work.resolve("dynamodb-exports-snapshot.json"), log, EXPORTS, INTERVAL_MS,
                        WalDialect.AWS_CBOR);
        store.load();
        try {
            Map<String, ExportDescription> contents = exportsContents();
            List<String> keys = new ArrayList<>(contents.keySet());
            store.put(keys.get(0), contents.get(keys.get(0)));
            store.apply(StorageBatch.puts(Map.of(keys.get(1), contents.get(keys.get(1)))));
            copy(log, out.resolve("wal/dynamodb-exports.wal"));
        } finally {
            store.shutdown();
        }
    }

    // --- persistent and hybrid JSON files ---

    /**
     * {@code persistent/s3-objects.json}: S3 object metadata in two accounts, one entry under its
     * unprefixed pre-multi-account key, and one written through a one-entry atomic batch.
     */
    static void writeObjectsPersistent(Path work, Path out) {
        Path file = work.resolve("s3-objects.json");
        PersistentStorage<String, S3Object> store = new PersistentStorage<>(file, OBJECTS);
        store.load();
        Map<String, S3Object> contents = objectsContents();
        List<String> keys = new ArrayList<>(contents.keySet());
        for (int i = 0; i < keys.size() - 1; i++) {
            store.put(keys.get(i), contents.get(keys.get(i)));
        }
        String last = keys.get(keys.size() - 1);
        store.apply(StorageBatch.puts(Map.of(last, contents.get(last))));
        copy(file, out.resolve("persistent/s3-objects.json"));
    }

    /** {@code persistent/dynamodb-exports.json}: DynamoDB export descriptions with BigDecimal times. */
    static void writeExportsPersistent(Path work, Path out) {
        Path file = work.resolve("dynamodb-exports.json");
        PersistentStorage<String, ExportDescription> store = new PersistentStorage<>(file, EXPORTS);
        store.load();
        exportsContents().forEach(store::put);
        copy(file, out.resolve("persistent/dynamodb-exports.json"));
    }

    /** {@code hybrid/sqs-messages.json}: SQS message lists written by a hybrid store's flush. */
    static void writeMessagesHybrid(Path work, Path out) {
        Path file = work.resolve("sqs-messages.json");
        HybridStorage<String, List<Message>> store = new HybridStorage<>(file, MESSAGES, INTERVAL_MS);
        store.load();
        try {
            messagesContents().forEach(store::put);
            store.flush();
            copy(file, out.resolve("hybrid/sqs-messages.json"));
        } finally {
            store.shutdown();
        }
    }

    /** Every scenario of this slice's backends, in the order the fixtures were written. */
    static void writeAll(Path work, Path out) {
        writeSecretsWal(work.resolve("1"), out);
        writeMessagesWal(work.resolve("2"), out);
        writeExportsWal(work.resolve("3"), out);
        writeObjectsPersistent(work.resolve("4"), out);
        writeExportsPersistent(work.resolve("5"), out);
        writeMessagesHybrid(work.resolve("6"), out);
        writeScopedRecordsPersistent(work.resolve("9"), out);
    }

    /**
     * {@code persistent/scoped-records.json}: the keys a floci-aws service's account store keeps: unprefixed keys left by
     * a release before multi-account support (written to the file directly, as that release did), account-prefixed
     * keys in two accounts, and Region-scoped keys ({@code <account>/<region>/<key>}) written through a Region view in
     * two Regions. Nothing reads the unprefixed keys here, so they are not moved. floci-aws wrote it through its storage
     * factory; here the same stores are a {@link PersistentStorage} under an {@link AwsAccountStore} and
     * {@link AwsRegionStore}s.
     */
    static void writeScopedRecordsPersistent(Path work, Path out) {
        Path file = work.resolve(SCOPED_RECORDS);
        PersistentStorage<String, String> older = new PersistentStorage<>(file, STRINGS);
        older.load();
        older.put("legacy-record", "written before accounts");
        older.put("legacy-regional", "written before Regions");

        PersistentStorage<String, String> backend = new PersistentStorage<>(file, STRINGS);
        backend.load();
        AwsAccountStore<String> store = new AwsAccountStore<>(backend, ACCOUNT);
        store.put("account-record", "default account");
        store.putIn(OTHER_ACCOUNT, "account-record", "other account");
        regionView(store, "us-east-1").put("regional", "default Region");
        regionView(store, "eu-west-1").put("regional", "other Region");
        store.flush();
        copy(file, out.resolve("persistent/" + SCOPED_RECORDS));
    }

    /** The raw keys and values {@code persistent/scoped-records.json} holds. */
    static Map<String, String> scopedRecordsContents() {
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("legacy-record", "written before accounts");
        expected.put("legacy-regional", "written before Regions");
        expected.put(ACCOUNT + "/account-record", "default account");
        expected.put(OTHER_ACCOUNT + "/account-record", "other account");
        expected.put(ACCOUNT + "/us-east-1/regional", "default Region");
        expected.put(ACCOUNT + "/eu-west-1/regional", "other Region");
        return expected;
    }

    /** The account store as a request in {@code region} sees it, us-east-1 being the default. */
    static AwsRegionStore<String> regionView(AwsAccountStore<String> store, String region) {
        return new AwsRegionStore<>(store, ScopeSupplier.fixed(region), DEFAULT_REGION);
    }

    // --- records ---

    static Secret secret(String name) {
        Secret secret = new Secret();
        secret.setName(name);
        secret.setArn("arn:aws:secretsmanager:us-east-1:" + ACCOUNT + ":secret:" + name + "-AbCdEf");
        secret.setDescription("Fixture secret \"" + name + "\" with unicode é and a newline\n");
        secret.setKmsKeyId("alias/aws/secretsmanager");
        secret.setRotationEnabled(true);
        secret.setRotationConfigured(true);
        secret.setCreatedDate(T1);
        secret.setLastChangedDate(T2);
        secret.setLastAccessedDate(T2);
        secret.setTags(List.of(new Secret.Tag("env", "test"), new Secret.Tag("empty", "")));
        Map<String, SecretVersion> versions = new LinkedHashMap<>();
        versions.put("v-1", version("v-1", "{\"password\":\"p@ss\"}", null, List.of("AWSPREVIOUS"), T1));
        versions.put("v-2", version("v-2", null, "AAECAwQF/w==", List.of("AWSCURRENT"), T3));
        secret.setVersions(versions);
        secret.setCurrentVersionId("v-2");
        secret.setRotationLambdaArn("arn:aws:lambda:us-east-1:" + ACCOUNT + ":function:rotate");
        secret.setRotationRules(new Secret.RotationRules(30, null, null));
        secret.setLastRotatedDate(T3);
        secret.setNextRotationDate(T3.plusSeconds(30L * 24 * 3600));
        secret.setResourcePolicy("{\"Version\":\"2012-10-17\"}");
        secret.setReplicationStatus(List.of(new Secret.ReplicaStatus("eu-west-1", null, "InSync", null, T1)));
        return secret;
    }

    static Secret rotatedSecret(String name) {
        Secret secret = secret(name);
        secret.getVersions().put("v-3", version("v-3", "rotated", null, List.of("AWSPENDING"), T2));
        secret.setLastChangedDate(T3);
        secret.setRotationRules(new Secret.RotationRules(null, "2h", "rate(4 hours)"));
        return secret;
    }

    /** A secret with every optional field left null. */
    static Secret minimalSecret(String name) {
        Secret secret = new Secret();
        secret.setName(name);
        secret.setCreatedDate(T2);
        return secret;
    }

    private static SecretVersion version(String id, String string, String binary, List<String> stages,
                                         Instant created) {
        SecretVersion version = new SecretVersion();
        version.setVersionId(id);
        version.setSecretString(string);
        version.setSecretBinary(binary);
        version.setVersionStages(stages);
        version.setCreatedDate(created);
        return version;
    }

    static Map<String, List<Message>> messagesContents() {
        Message first = new Message();
        first.setMessageId("6a1b2c3d-0000-4000-8000-000000000001");
        first.setBody("{\"order\":42,\"total\":12.50}");
        first.setMd5OfBody("0f343b0931126a20f133d67c2b018a3b");
        Map<String, MessageAttributeValue> attributes = new LinkedHashMap<>();
        attributes.put("blob", new MessageAttributeValue(new byte[] {0, 1, 2, (byte) 0xfe, (byte) 0xff}, "Binary"));
        attributes.put("count", new MessageAttributeValue("3", "Number"));
        first.setMessageAttributes(attributes);
        first.setSentTimestamp(T1);
        first.setFirstReceiveTimestamp(T3);
        first.setReceiveCount(2);
        first.setMessageGroupId("group-1");
        first.setMessageDeduplicationId("dedup-1");
        first.setSequenceNumber(18_000_000_000_000_000L);
        first.setReceiptHandle("handle-1");
        first.setVisibleAt(T3.plusSeconds(30));
        first.setSenderId("AIDAEXAMPLE");
        first.setRetentionStartTimestamp(T1);

        Message second = new Message();
        second.setMessageId("6a1b2c3d-0000-4000-8000-000000000002");
        second.setBody("plain body with emoji 😀");
        second.setSentTimestamp(T2);

        Message third = new Message();
        third.setMessageId("6a1b2c3d-0000-4000-8000-000000000003");
        third.setBody("");
        third.setSentTimestamp(T3);
        third.setAwsTraceHeader("Root=1-5759e988-bd862e3fe1be46a994272793");

        Map<String, List<Message>> contents = new LinkedHashMap<>();
        contents.put(SQS_QUEUE, List.of(first, second));
        contents.put(ACCOUNT + "/us-east-1/empty", List.of());
        contents.put(OTHER_ACCOUNT + "/eu-west-1/standard", List.of(third));
        return contents;
    }

    static Map<String, ExportDescription> exportsContents() {
        ExportDescription completed = new ExportDescription();
        completed.setExportArn("arn:aws:dynamodb:us-east-1:" + ACCOUNT + ":table/Orders/export/01767225600000-abc");
        completed.setExportStatus("COMPLETED");
        completed.setTableArn("arn:aws:dynamodb:us-east-1:" + ACCOUNT + ":table/Orders");
        completed.setTableId("0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0");
        completed.setExportFormat("DYNAMODB_JSON");
        completed.setExportType("FULL_EXPORT");
        completed.setExportTime(BigDecimal.valueOf(1_767_225_600_000L, 3));
        completed.setStartTime(BigDecimal.valueOf(1_767_225_600_123L, 3));
        completed.setEndTime(new BigDecimal("1767225661.5"));
        completed.setItemCount(1_234_567_890_123L);
        completed.setBilledSizeBytes(0L);

        ExportDescription failed = new ExportDescription();
        failed.setExportArn("arn:aws:dynamodb:us-east-1:" + ACCOUNT + ":table/Orders/export/01767225600999-def");
        failed.setExportStatus("FAILED");
        failed.setStartTime(new BigDecimal("1.7672256E+9"));
        failed.setFailureCode("S3NoSuchBucket");
        failed.setFailureMessage(null);

        Map<String, ExportDescription> contents = new LinkedHashMap<>();
        contents.put(ACCOUNT + "/us-east-1/completed", completed);
        contents.put(ACCOUNT + "/us-east-1/failed", failed);
        return contents;
    }

    static Map<String, S3Object> objectsContents() {
        S3Object photo = new S3Object("bucket-a", "photos/cat.jpg", 5L, "image/jpeg",
                "\"5d41402abc4b2a76b9719d911017c592\"");
        photo.setLastModified(T3);
        photo.getMetadata().put("x-amz-meta-owner", "ada");
        photo.getChecksum().setChecksumCRC32("NSRBwg==");
        photo.setTags(new LinkedHashMap<>(Map.of("env", "test")));
        photo.setVersionId("3HL4kqtJlcpXroDTDmJ+rmSpXd3dIbrHY");
        photo.setObjectLockMode("GOVERNANCE");
        photo.setRetainUntilDate(T1);
        photo.setLegalHoldStatus("OFF");
        photo.setOwnerAccountId(ACCOUNT);
        photo.setEventSequencer("0055AED6DCD90281E5");

        S3Object multipart = new S3Object("bucket-b", "docs/report.pdf", 10_485_760L, "application/pdf",
                "\"d41d8cd98f00b204e9800998ecf8427e-2\"");
        multipart.setLastModified(T2);
        multipart.getChecksum().setChecksumType(ChecksumType.COMPOSITE);
        multipart.getChecksum().setChecksumSHA256("47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU=-2");
        multipart.setParts(List.of(part(1, "\"a\""), part(2, "\"b\"")));
        multipart.setStorageClass("GLACIER");
        multipart.setRestoreCompletionAt(T1);
        multipart.setRestoreExpiryAt(T3);

        S3Object legacy = new S3Object("bucket-a", "legacy.txt", 0L, null, "\"d41d8cd98f00b204e9800998ecf8427e\"");
        legacy.setLastModified(T2);
        legacy.setChecksum(null);

        S3Object marker = new S3Object();
        marker.setBucketName("bucket-a");
        marker.setKey("deleted.txt");
        marker.setDeleteMarker(true);
        marker.setLatest(false);
        marker.setLastModified(T1);

        Map<String, S3Object> contents = new LinkedHashMap<>();
        contents.put(ACCOUNT + "/bucket-a/photos/cat.jpg", photo);
        contents.put(OTHER_ACCOUNT + "/bucket-b/docs/report.pdf", multipart);
        contents.put("bucket-a/legacy.txt", legacy);
        contents.put(ACCOUNT + "/bucket-a/deleted.txt", marker);
        return contents;
    }

    private static Part part(int number, String eTag) {
        Part part = new Part(number, eTag, 5_242_880L);
        part.setLastModified(T2);
        return part;
    }

    // --- files ---

    static void copy(Path from, Path to) {
        try {
            Files.createDirectories(to.getParent());
            Files.copy(from, to);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
