package io.floci.core.storage;

import io.floci.core.storage.AwsStoredModels.ExportDescription;
import io.floci.core.storage.AwsStoredModels.Message;
import io.floci.core.storage.AwsStoredModels.S3Object;
import io.floci.core.storage.AwsStoredModels.Secret;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

import static io.floci.core.storage.StorageFormatScenarios.ACCOUNT;
import static io.floci.core.storage.StorageFormatScenarios.INTERVAL_MS;
import static io.floci.core.storage.StorageFormatScenarios.OTHER_ACCOUNT;
import static io.floci.core.storage.StorageFormatScenarios.SCOPED_RECORDS;
import static io.floci.core.storage.StorageFormatScenarios.STRINGS;
import static io.floci.core.storage.StorageFormatScenarios.regionView;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins what the file storages keep on disk with files floci-aws wrote with its Jackson 2 code.
 *
 * <p>The files under {@code src/test/resources/storage/{persistent,hybrid,wal}} were produced by
 * {@link StorageFormatScenarios#writeAll} in floci-aws, with its Jackson 2 mappers: write-ahead logs (PUT,
 * DELETE, BATCH and DELETE_BATCH records, Jackson CBOR) with their JSON snapshot, and persistent and hybrid
 * JSON files. The records are floci-aws's stored models (Secrets Manager secrets, SQS messages, S3 object
 * metadata and DynamoDB export descriptions, reproduced in {@link AwsStoredModels}) with instants, nulls,
 * BigDecimals and byte arrays, in two accounts and under an unprefixed pre-multi-account key.
 * {@code persistent/scoped-records.json} pins the keys an account store keeps (account-prefixed, Region-scoped and
 * unprefixed), written and read here through floci-aws's key codecs ({@link AwsAccountKeys}, {@link AwsRegionKeys}).
 *
 * <p>Each file is read back with this code, and the same operations are run again with this code and
 * must write the same bytes (for JSON, the same lines: see {@link #jsonLines}). The fixtures
 * must stay byte for byte: if a change makes these tests fail, it changes the format existing users
 * have on disk; never regenerate them to make it pass.
 */
class StorageFormatFixtureTest {

    /** Reads fixture JSON for comparison only; it never writes. */
    private static final ObjectMapper TREE_READER = Jackson2Mappers.jsonMapperBuilder().build();

    /** The directories this class pins; the other emulators' fixtures sit beside them. */
    private static final List<String> FORMATS = List.of("hybrid", "persistent", "wal");

    private static final Map<String, String> FIXTURES = new TreeMap<>(Map.ofEntries(
            Map.entry("hybrid/sqs-messages.json",
                    "f985b56a94fbba50ca319d23be0d5aa562034a05320f29ecc131dd11c5754341"),
            Map.entry("persistent/dynamodb-exports.json",
                    "dca2f5da5404e6c4200e66872a93f80731841031d4c3ee1b068848e42231c9ff"),
            Map.entry("persistent/s3-objects.json",
                    "ab0dc5cf83e5674d204c65a3ad087baf41f5e99c24b459ed8505ffbb926fe960"),
            Map.entry("persistent/scoped-records.json",
                    "cded434b9b9ce3e2fb2a7a5a2750cdf85456e06f6373ec832575973862f6ad65"),
            Map.entry("wal/dynamodb-exports.wal",
                    "154966f7b1ac2fee37712a8ce76526e276d501ccc32cc3a2012c3c729ea7db0c"),
            Map.entry("wal/secrets-snapshot.json",
                    "297dcd5ab28c8bb2938c378e44ce24d7c15737dfec3f5f5bc60edeed88252a40"),
            Map.entry("wal/secrets.wal",
                    "9bb152f95e9814b6e77e5ffa4b72b1373bfb7d96b47ba2cb89e9c563342d8931"),
            Map.entry("wal/sqs-messages.wal",
                    "82467c7bbd2dbfdadd48c310169c8ec7e67096662bdeee089ad791ed3d04f9ee")
    ));

    @TempDir
    Path temp;

    @Test
    void fixturesAreUnchanged() throws Exception {
        Path root = resourceRoot();
        List<String> present = new ArrayList<>();
        for (String format : FORMATS) {
            try (Stream<Path> files = Files.walk(root.resolve(format))) {
                files.filter(Files::isRegularFile).map(file -> root.relativize(file).toString().replace('\\', '/'))
                        .forEach(present::add);
            }
        }
        present.sort(null);
        assertEquals(List.copyOf(FIXTURES.keySet()), present);
        for (Map.Entry<String, String> fixture : FIXTURES.entrySet()) {
            assertEquals(fixture.getValue(), sha256(fixtureBytes(fixture.getKey())), fixture.getKey());
        }
    }

    @Test
    void secretsLogReplaysOverItsSnapshot() {
        WalStorage<String, Secret> store = new WalStorage<>(install("wal/secrets-snapshot.json"),
                install("wal/secrets.wal"), StorageFormatScenarios.SECRETS, INTERVAL_MS, WalDialect.AWS_CBOR);
        try {
            store.load();
            assertThat(contents(store)).usingRecursiveComparison()
                    .isEqualTo(new TreeMap<>(StorageFormatScenarios.secretsWalContents()));
        } finally {
            store.shutdown();
        }
    }

    /** Read in the floci-aws dialect, the headerless log is folded into the snapshot and becomes a version 1 log. */
    @Test
    void secretsLogIsRewrittenAsAVersion1Log() throws IOException {
        Path snapshot = install("wal/secrets-snapshot.json");
        Path log = install("wal/secrets.wal");
        WalStorage<String, Secret> store = new WalStorage<>(snapshot, log, StorageFormatScenarios.SECRETS, INTERVAL_MS,
                WalDialect.AWS_CBOR);
        try {
            store.load();
            assertArrayEquals(WalFormat.header(), Files.readAllBytes(log));
        } finally {
            store.shutdown();
        }
        WalStorage<String, Secret> reopened = new WalStorage<>(snapshot, log, StorageFormatScenarios.SECRETS,
                INTERVAL_MS, WalDialect.PUT_DELETE);
        try {
            reopened.load();
            assertThat(contents(reopened)).usingRecursiveComparison()
                    .isEqualTo(new TreeMap<>(StorageFormatScenarios.secretsWalContents()));
        } finally {
            reopened.shutdown();
        }
    }

    @Test
    void secretsSnapshotAloneHoldsTheCompactedSecrets() {
        WalStorage<String, Secret> store = new WalStorage<>(install("wal/secrets-snapshot.json"),
                temp.resolve("absent.wal"), StorageFormatScenarios.SECRETS, INTERVAL_MS, WalDialect.AWS_CBOR);
        try {
            store.load();
            Map<String, Secret> expected = new TreeMap<>();
            expected.put(ACCOUNT + "/alpha", StorageFormatScenarios.secret("alpha"));
            expected.put(ACCOUNT + "/zeta", StorageFormatScenarios.minimalSecret("zeta"));
            assertThat(contents(store)).usingRecursiveComparison().isEqualTo(expected);
        } finally {
            store.shutdown();
        }
    }

    @Test
    void messagesLogReplays() {
        WalStorage<String, List<Message>> store = new WalStorage<>(temp.resolve("snapshot.json"),
                install("wal/sqs-messages.wal"), StorageFormatScenarios.MESSAGES, INTERVAL_MS, WalDialect.AWS_CBOR);
        try {
            store.load();
            assertThat(contents(store)).usingRecursiveComparison()
                    .isEqualTo(new TreeMap<>(StorageFormatScenarios.messagesContents()));
        } finally {
            store.shutdown();
        }
    }

    @Test
    void exportsLogReplaysBigDecimalsExactly() {
        WalStorage<String, ExportDescription> store = new WalStorage<>(temp.resolve("snapshot.json"),
                install("wal/dynamodb-exports.wal"), StorageFormatScenarios.EXPORTS, INTERVAL_MS, WalDialect.AWS_CBOR);
        try {
            store.load();
            assertExports(contents(store));
        } finally {
            store.shutdown();
        }
    }

    @Test
    void persistentObjectsLoadInEveryAccount() {
        PersistentStorage<String, S3Object> file = new PersistentStorage<>(install("persistent/s3-objects.json"),
                StorageFormatScenarios.OBJECTS);
        file.load();
        assertThat(contents(file)).usingRecursiveComparison()
                .isEqualTo(new TreeMap<>(StorageFormatScenarios.objectsContents()));
    }

    @Test
    void persistentExportsLoadBigDecimalsExactly() {
        PersistentStorage<String, ExportDescription> file = new PersistentStorage<>(
                install("persistent/dynamodb-exports.json"), StorageFormatScenarios.EXPORTS);
        file.load();
        assertExports(contents(file));
    }

    @Test
    void hybridMessagesLoad() {
        HybridStorage<String, List<Message>> store = new HybridStorage<>(install("hybrid/sqs-messages.json"),
                StorageFormatScenarios.MESSAGES, INTERVAL_MS);
        try {
            store.load();
            assertThat(contents(store)).usingRecursiveComparison()
                    .isEqualTo(new TreeMap<>(StorageFormatScenarios.messagesContents()));
        } finally {
            store.shutdown();
        }
    }

    /** floci-aws's account store over its secrets log reads a pre-account key in the default account and moves it. */
    @Test
    void accountScopedLogReadsAnUnprefixedKeyInTheDefaultAccount() {
        WalStorage<String, Secret> wal = new WalStorage<>(install("wal/secrets-snapshot.json"),
                install("wal/secrets.wal"), StorageFormatScenarios.SECRETS, INTERVAL_MS, WalDialect.AWS_CBOR);
        AwsAccountStore<Secret> store = new AwsAccountStore<>(wal, ACCOUNT);
        try {
            store.load();
            assertThat(store.keys()).containsExactlyInAnyOrder("alpha");
            assertThat(store.get("legacy-gamma")).get().usingRecursiveComparison()
                    .isEqualTo(StorageFormatScenarios.minimalSecret("legacy-gamma"));
            assertThat(wal.keys()).contains(ACCOUNT + "/legacy-gamma").doesNotContain("legacy-gamma");
            assertThat(store.getIn(OTHER_ACCOUNT, "delta")).get().usingRecursiveComparison()
                    .isEqualTo(StorageFormatScenarios.secret("delta"));
        } finally {
            wal.shutdown();
        }
    }

    /**
     * floci-aws's account store over {@code persistent/scoped-records.json} reads every key where it was written:
     * account-prefixed keys in their account, Region-scoped keys in their Region, and unprefixed keys from before
     * multi-account support in the default account (and the default Region). Reads of scoped keys leave the file as
     * it was; reading an unprefixed key moves it under the default account's prefix, and nothing else.
     */
    @Test
    void accountStoreReadsAccountRegionAndLegacyKeysWhereTheyWereWritten() throws IOException {
        byte[] written = fixtureBytes("persistent/" + SCOPED_RECORDS);
        Path file = temp.resolve(SCOPED_RECORDS);
        Files.write(file, written);

        PersistentStorage<String, String> backend = new PersistentStorage<>(file, STRINGS);
        backend.load();
        AwsAccountStore<String> store = new AwsAccountStore<>(backend, ACCOUNT);
        assertEquals(new TreeMap<>(StorageFormatScenarios.scopedRecordsContents()), contents(backend));
        assertEquals(Optional.of("default account"), store.get("account-record"));
        assertEquals(Optional.of("other account"), store.getIn(OTHER_ACCOUNT, "account-record"));
        assertEquals(Optional.of("default Region"), regionView(store, "us-east-1").get("regional"));
        assertEquals(Optional.of("other Region"), regionView(store, "eu-west-1").get("regional"));
        assertEquals(Optional.empty(), regionView(store, "us-west-2").get("regional"));
        assertEquals(Optional.empty(), regionView(store, "eu-west-1").get("legacy-regional"));
        assertEquals(Set.of("account-record", "regional"), regionView(store, "us-east-1").keys());
        assertEquals(Set.of(ACCOUNT, OTHER_ACCOUNT), store.scopes());
        store.flush();
        byte[] flushed = Files.readAllBytes(file);
        assertEquals(jsonTree(written), jsonTree(flushed), "reading scoped keys must not change the file");
        assertEquals(jsonLines(written), jsonLines(flushed), "reading scoped keys must not change the file");

        assertEquals(Optional.of("written before accounts"), store.get("legacy-record"));
        assertEquals(Optional.of("written before Regions"), regionView(store, "us-east-1").get("legacy-regional"));

        PersistentStorage<String, String> reread = new PersistentStorage<>(file, STRINGS);
        reread.load();
        Map<String, String> migrated = new TreeMap<>(StorageFormatScenarios.scopedRecordsContents());
        migrated.put(ACCOUNT + "/legacy-record", migrated.remove("legacy-record"));
        migrated.put(ACCOUNT + "/legacy-regional", migrated.remove("legacy-regional"));
        assertEquals(migrated, contents(reread));
    }

    @Test
    void todaysCodeWritesTheSameBytes() throws IOException {
        Path fresh = temp.resolve("fresh");
        StorageFormatScenarios.writeAll(temp.resolve("work"), fresh);
        List<String> written;
        try (Stream<Path> files = Files.walk(fresh)) {
            written = files.filter(Files::isRegularFile).map(file -> fresh.relativize(file).toString().replace('\\', '/'))
                    .sorted().toList();
        }
        assertEquals(List.copyOf(FIXTURES.keySet()), written);
        for (String name : written) {
            byte[] expected = fixtureBytes(name);
            byte[] actual = Files.readAllBytes(fresh.resolve(name));
            if (name.startsWith("wal/") && name.endsWith(".wal")) {
                // The fixtures are headerless logs; this code writes the version 1 header, then the same records.
                assertArrayEquals(WalFormat.header(), Arrays.copyOf(actual, WalFormat.HEADER_LENGTH), name);
                assertEquals(walRecords(expected),
                        walRecords(Arrays.copyOfRange(actual, WalFormat.HEADER_LENGTH, actual.length)), name);
            } else if (name.endsWith(".json")) {
                assertEquals(jsonTree(expected), jsonTree(actual), name + ": values or structure differ");
                assertEquals(jsonLines(expected), jsonLines(actual), name + ": formatting differs");
            } else {
                assertArrayEquals(expected, actual, name);
            }
        }
    }

    // --- helpers ---

    private static void assertExports(Map<String, ExportDescription> actual) {
        assertThat(actual).usingRecursiveComparison().isEqualTo(new TreeMap<>(StorageFormatScenarios.exportsContents()));
        // Recursive comparison compares BigDecimals with equals(), so this also pins their scale.
        ExportDescription completed = actual.get(ACCOUNT + "/us-east-1/completed");
        assertEquals("1767225600.000", completed.getExportTime().toString());
        assertEquals("1767225661.5", completed.getEndTime().toString());
        assertEquals("1.7672256E+9", actual.get(ACCOUNT + "/us-east-1/failed").getStartTime().toString());
    }

    /**
     * A JSON file as a tree: each value stays inside its object and arrays keep their order, while the order of an
     * object's properties is ignored (see {@link #jsonLines}).
     */
    private static JsonNode jsonTree(byte[] json) {
        return TREE_READER.readTree(json);
    }

    /**
     * A JSON file's lines without trailing commas, sorted. This pins the formatting (indentation, how each value is
     * written), which {@link #jsonTree} does not; the tree check pins which object each line belongs to.
     * Jackson writes the properties a class has no field for (S3Object's {@code etag}, from {@code getETag()}) in
     * the order the JVM lists the class's methods, which changes from one JVM to the next.
     */
    private static List<String> jsonLines(byte[] json) {
        return new String(json, StandardCharsets.UTF_8).lines()
                .map(line -> line.endsWith(",") ? line.substring(0, line.length() - 1) : line)
                .sorted()
                .toList();
    }

    private static <V> Map<String, V> contents(StorageBackend<String, V> store) {
        Map<String, V> contents = new TreeMap<>();
        for (String key : store.keys()) {
            contents.put(key, store.get(key).orElseThrow());
        }
        return contents;
    }

    private Path install(String name) {
        Path target = temp.resolve(name);
        try {
            Files.createDirectories(target.getParent());
            Files.write(target, fixtureBytes(name));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return target;
    }

    /**
     * A WalStorage log as one string per record, each record's bytes in hex. A batch's CBOR map or
     * array is written from a {@code Map.copyOf}/{@code Set.copyOf}, whose order changes from one
     * JVM to the next, so the entries of a batch are sorted; everything else is compared as written.
     */
    private static List<String> walRecords(byte[] log) throws IOException {
        HexFormat hex = HexFormat.of();
        List<String> records = new ArrayList<>();
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(log))) {
            while (in.available() > 0) {
                byte op = in.readByte();
                byte[] first = readFrame(in);
                String record = switch (op) {
                    case WalFormat.OP_PUT -> "PUT " + hex.formatHex(first) + " " + hex.formatHex(readFrame(in));
                    case WalFormat.OP_DELETE -> "DELETE " + hex.formatHex(first);
                    case WalFormat.OP_BATCH -> "BATCH " + Cbor.sortedContainer(first, 2);
                    case WalFormat.OP_DELETE_BATCH -> "DELETE_BATCH " + Cbor.sortedContainer(first, 1);
                    default -> throw new IOException("Unknown WAL op byte " + op);
                };
                records.add(record);
            }
        }
        return records;
    }

    private static byte[] readFrame(DataInputStream in) throws IOException {
        int length = in.readInt();
        byte[] bytes = in.readNBytes(length);
        if (bytes.length < length) {
            throw new EOFException("Truncated WAL record");
        }
        return bytes;
    }

    /** Just enough CBOR (RFC 8949) to split a top-level map or array into its entries' bytes. */
    private static final class Cbor {

        /**
         * The container's header in hex, then its entries' bytes in hex, sorted; {@code itemsPerEntry}
         * is 2 for a map (key and value) and 1 for an array.
         */
        static String sortedContainer(byte[] bytes, int itemsPerEntry) {
            HexFormat hex = HexFormat.of();
            int major = (bytes[0] & 0xff) >>> 5;
            assertTrue(major == (itemsPerEntry == 2 ? 5 : 4), "not a CBOR " + (itemsPerEntry == 2 ? "map" : "array"));
            boolean indefinite = (bytes[0] & 0x1f) == 31;
            long[] header = argument(bytes, 0);
            int position = (int) header[1];
            List<String> entries = new ArrayList<>();
            long count = indefinite ? Long.MAX_VALUE : header[0];
            for (long i = 0; i < count; i++) {
                if (indefinite && (bytes[position] & 0xff) == 0xff) {
                    break;
                }
                int start = position;
                for (int item = 0; item < itemsPerEntry; item++) {
                    position = skip(bytes, position);
                }
                entries.add(hex.formatHex(bytes, start, position));
            }
            if (indefinite) {
                assertEquals(0xff, bytes[position] & 0xff, "missing CBOR break");
                position++;
            }
            assertEquals(bytes.length, position, "trailing bytes after the CBOR container");
            entries.sort(null);
            return hex.formatHex(bytes, 0, (int) header[1]) + " " + entries + (indefinite ? " ff" : "");
        }

        /** The position just past the data item at {@code position}. */
        static int skip(byte[] bytes, int position) {
            int major = (bytes[position] & 0xff) >>> 5;
            boolean indefinite = (bytes[position] & 0x1f) == 31;
            long[] argument = argument(bytes, position);
            int next = (int) argument[1];
            if (indefinite) {
                if (major == 7) {
                    return next;
                }
                int perItem = major == 5 ? 2 : 1;
                while ((bytes[next] & 0xff) != 0xff) {
                    for (int i = 0; i < perItem; i++) {
                        next = skip(bytes, next);
                    }
                }
                return next + 1;
            }
            return switch (major) {
                case 0, 1, 7 -> next;
                case 2, 3 -> next + (int) argument[0];
                case 4 -> skipItems(bytes, next, argument[0]);
                case 5 -> skipItems(bytes, next, argument[0] * 2);
                case 6 -> skip(bytes, next);
                default -> throw new IllegalStateException("bad CBOR major type " + major);
            };
        }

        private static int skipItems(byte[] bytes, int position, long items) {
            for (long i = 0; i < items; i++) {
                position = skip(bytes, position);
            }
            return position;
        }

        /** The initial byte's argument and the position after it, as {@code [argument, next]}. */
        private static long[] argument(byte[] bytes, int position) {
            int info = bytes[position] & 0x1f;
            int next = position + 1;
            if (info < 24 || info == 31) {
                return new long[] {info == 31 ? 0 : info, next};
            }
            int length = switch (info) {
                case 24 -> 1;
                case 25 -> 2;
                case 26 -> 4;
                case 27 -> 8;
                default -> throw new IllegalStateException("bad CBOR additional info " + info);
            };
            long value = 0;
            for (int i = 0; i < length; i++) {
                value = (value << 8) | (bytes[next + i] & 0xff);
            }
            return new long[] {value, next + length};
        }
    }

    private static Path resourceRoot() {
        try {
            return Path.of(StorageFormatFixtureTest.class.getResource("/storage/wal/secrets.wal").toURI())
                    .getParent().getParent();
        } catch (Exception e) {
            throw new IllegalStateException("missing storage fixtures", e);
        }
    }

    private static byte[] fixtureBytes(String name) {
        try (InputStream in = StorageFormatFixtureTest.class.getResourceAsStream("/storage/" + name)) {
            assertNotNull(in, "missing test resource /storage/" + name);
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String sha256(byte[] bytes) throws NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
