package io.floci.core.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Reads the storage fixtures the other emulators pin (floci-gcp, floci-oci, floci-az, under
 * {@code storage/<emulator>/}) with these backends: persistent and hybrid JSON files, WAL snapshots, and their
 * headerless logs, each in the {@link WalDialect} of the emulator that wrote it.
 *
 * <p>The records are those emulators' own models, which floci-core does not have, so the files are read as
 * untyped values ({@code Map<String, Object>}). Each file must load with every key the emulator's own test
 * expects, without being quarantined or cut, and writing the same values again in the same order must give the
 * same bytes: a JSON object and a bean both become an indefinite-length CBOR map and a JSON object, so the
 * untyped values write what the models wrote. A loaded headerless log is then rewritten as an empty version 1 log
 * beside a snapshot that holds its contents.
 *
 * <p>floci-az's {@code 0x03} batch record is a different format from floci-aws's {@code 0x03} (see
 * {@code storage/az/README.md}): it is read in the {@link WalDialect#AZURE_BINARY} dialect, and read in any other
 * dialect it fails the load and leaves the log as it is.
 */
class EmulatorFixtureCompatibilityTest {

    private static final TypeReference<Map<String, Object>> RAW = new TypeReference<>() {};
    private static final long INTERVAL_MS = 3_600_000;

    private static final Map<String, String> FIXTURES = new TreeMap<>(Map.of(
            "gcp/persistent-0.14.0.json", "c8b4e880eda8a96b7989eb4b47c86cf40bb5ce2f5ef71bc6cabe69fc6e34bc66",
            "gcp/wal-0.14.0-snapshot.json", "323633a74c774d46035353797859b1638c250d66cafe674536534e7b1daf218f",
            "gcp/wal-0.14.0.wal", "3f6b2c1f179caff0aa242a5554000588ed0990f75e994fc79c39d5802050787d",
            "gcp/wal-0.14.0-records.wal", "2ebb572e31c56c2a97cc85e74327dd7e15f5d3e7340ff4963c84c756c1c33f20",
            "gcp/wal-0.14.0-gke-operations.wal", "fad9185a56599412e9504177d18c05c777fdc471a5ca2b0f3b9cf6f1147fa72e",
            "oci/wal-retry-receipts-snapshot.json", "d9ccd52e3579217ded2dbf801ad7f4a3a6cff1af119cad0606e3151a9c6edca2",
            "oci/wal-retry-receipts.wal", "440c5acb63c3bab7448e0e648aee1aaac79688255af080abcfe0fc46f06594cd",
            "oci/persistent-buckets.json", "25fcebd186ae9f925c8caddb68ef532a17a5c603f436064627333d434f83cef4",
            "oci/hybrid-node-pools.json", "160459f2c47d5f4bdd35b4ceca2b0acf25f569baa54cd4f290dee408c8ebbc36",
            "az/wal-0.18.0.wal", "818f44f60c8c3a80c7fa0dd4355f8ca1c1528a0a214ce3310c7d265c65fd17a3"));

    // floci-gcp's keys (StorageFormatGoldenTest).
    private static final String GCP_ALPHA = "demo-project/tokens/alpha";
    private static final String GCP_BETA = "demo-project/tokens/beta";
    private static final String GCP_ORDERS = "other-project/datasets/sales/tables/orders";
    private static final String GCP_OP_CURRENT = "demo-project/operations/operation-current";
    private static final String GCP_OP_RETIRED = "demo-project/operations/operation-retired";

    // floci-oci's regional keys (StorageFormatFixtureTest): <tenancy>:<region>/<key>.
    private static final String OCI_PARTITION = "ocid1.tenancy.oc1..aaaaaaaafixture:us-ashburn-1/";

    // floci-az 0.18.0's log (WalGoldenLogTest): three PUTs, a DELETE, a batch, a PUT, a DELETE, a batch.
    private static final int AZ_FIRST_BATCH_OFFSET = 211;

    @TempDir
    Path temp;

    @Test
    void fixturesAreTheEmulatorsFiles() throws Exception {
        for (Map.Entry<String, String> fixture : FIXTURES.entrySet()) {
            assertEquals(fixture.getValue(), sha256(resource(fixture.getKey())), fixture.getKey());
        }
    }

    // --- floci-gcp 0.14.0 ---

    @Test
    void gcpPersistentFileLoadsAndIsWrittenTheSame() throws IOException {
        assertJsonFileLoadsAndRewrites("gcp/persistent-0.14.0.json", Set.of(GCP_ALPHA, GCP_BETA, GCP_ORDERS));
    }

    @Test
    void gcpPersistentFileLoadsInAHybridStoreAndIsFlushedTheSame() throws IOException {
        assertHybridFileLoadsAndRewrites("gcp/persistent-0.14.0.json", Set.of(GCP_ALPHA, GCP_BETA, GCP_ORDERS));
    }

    @Test
    void gcpLogReplaysOverItsSnapshot() throws IOException {
        Path snapshot = install("gcp/wal-0.14.0-snapshot.json");
        Path log = install("gcp/wal-0.14.0.wal");
        WalStorage<String, Object> store = new WalStorage<>(snapshot, log, RAW, INTERVAL_MS, WalDialect.PUT_DELETE);
        Map<String, Object> loaded;
        try {
            store.load();
            assertEquals(Set.of(GCP_BETA, GCP_ORDERS), store.keys());
            assertEquals("second version", field(store, GCP_BETA, "note"));
            assertEquals("orders", field(store, GCP_ORDERS, "name"));
            loaded = contents(store);
        } finally {
            store.shutdown();
        }
        assertRewrittenAsVersion1(snapshot, log, loaded);
    }

    /** A headerless log that holds a record its dialect has none of fails the load and is left as it is. */
    @Test
    void aGcpLogWithABatchRecordFailsInThePutDeleteDialect() throws IOException {
        byte[] gcp = resource("gcp/wal-0.14.0-records.wal");
        byte[] batch = HexFormat.of().parseHex("0300000007bf636b657901ff");
        byte[] log = Arrays.copyOf(gcp, gcp.length + batch.length);
        System.arraycopy(batch, 0, log, gcp.length, batch.length);
        assertLoadFailsAndLeavesTheLog(log, WalDialect.PUT_DELETE, gcp.length);
    }

    @Test
    void gcpSnapshotLoadsAndIsWrittenTheSame() throws IOException {
        assertSnapshotLoadsAndRewrites("gcp/wal-0.14.0-snapshot.json", Set.of(GCP_ALPHA, GCP_BETA));
    }

    @Test
    void gcpLogRecordsAreWrittenTheSame() throws IOException {
        assertLogRecordsRewrite(resource("gcp/wal-0.14.0.wal"), List.of(WalFormat.OP_PUT, WalFormat.OP_DELETE,
                WalFormat.OP_PUT));
    }

    @Test
    void gcpRecordsLogReplaysAndIsWrittenTheSame() throws IOException {
        assertLogLoads("gcp/wal-0.14.0-records.wal", WalDialect.PUT_DELETE, Set.of(GCP_ALPHA, GCP_BETA, GCP_ORDERS));
        assertLogRecordsRewrite(resource("gcp/wal-0.14.0-records.wal"),
                List.of(WalFormat.OP_PUT, WalFormat.OP_PUT, WalFormat.OP_PUT));
    }

    @Test
    void gcpOperationsLogReplaysAndIsWrittenTheSame() throws IOException {
        assertLogLoads("gcp/wal-0.14.0-gke-operations.wal", WalDialect.PUT_DELETE,
                Set.of(GCP_OP_CURRENT, GCP_OP_RETIRED));
        assertLogRecordsRewrite(resource("gcp/wal-0.14.0-gke-operations.wal"),
                List.of(WalFormat.OP_PUT, WalFormat.OP_PUT));
    }

    /**
     * floci-gcp's project keys ({@link GcpProjectKeys}) over its 0.14.0 file: each project sees only its own entries,
     * as floci-gcp's {@code projectScopedViewsOfTheLoadedStore} pins.
     */
    @Test
    void gcpProjectScopedViewsOfThePersistentFile() throws IOException {
        PersistentStorage<String, Object> inner = new PersistentStorage<>(install("gcp/persistent-0.14.0.json"), RAW);
        inner.load();
        ScopedStorageBackend<Object> scoped = new ScopedStorageBackend<>(inner, GcpProjectKeys.INSTANCE,
                ScopeSupplier.fixed("demo-project"), "demo-project");

        assertEquals(Set.of("tokens/alpha", "tokens/beta"), scoped.keys());
        assertEquals(Set.of("datasets/sales/tables/orders"), scoped.keysIn("other-project"));
        assertEquals("orders", field(scoped.in("other-project"), "datasets/sales/tables/orders", "name"));
        assertTrue(scoped.get("datasets/sales/tables/orders").isEmpty());
        assertEquals(Set.of("demo-project", "other-project"), scoped.scopes());
        assertEquals(3, scoped.scanEveryScope(key -> true).size());
        assertEquals(Set.of(GCP_ALPHA, GCP_BETA, GCP_ORDERS), inner.keys());
    }

    // --- floci-oci ---

    @Test
    void ociPersistentFileLoadsAndIsWrittenTheSame() throws IOException {
        assertJsonFileLoadsAndRewrites("oci/persistent-buckets.json",
                Set.of(OCI_PARTITION + "bucket-1", OCI_PARTITION + "bucket-2"));
    }

    @Test
    void ociHybridFileLoadsAndIsFlushedTheSame() throws IOException {
        assertHybridFileLoadsAndRewrites("oci/hybrid-node-pools.json",
                Set.of(OCI_PARTITION + "node-pool-1", OCI_PARTITION + "node-pool-2"));
    }

    @Test
    void ociLogReplaysOverItsSnapshot() throws IOException {
        Path snapshot = install("oci/wal-retry-receipts-snapshot.json");
        Path log = install("oci/wal-retry-receipts.wal");
        WalStorage<String, Object> store = new WalStorage<>(snapshot, log, RAW, INTERVAL_MS, WalDialect.PUT_DELETE);
        Map<String, Object> loaded;
        try {
            store.load();
            assertEquals(Set.of(OCI_PARTITION + "receipt-2", OCI_PARTITION + "receipt-3"), store.keys());
            assertEquals(true, field(store, OCI_PARTITION + "receipt-2", "invalidated"));
            assertEquals("fingerprint-3", field(store, OCI_PARTITION + "receipt-3", "fingerprint"));
            loaded = contents(store);
        } finally {
            store.shutdown();
        }
        assertRewrittenAsVersion1(snapshot, log, loaded);
    }

    @Test
    void ociSnapshotLoadsAndIsWrittenTheSame() throws IOException {
        assertSnapshotLoadsAndRewrites("oci/wal-retry-receipts-snapshot.json",
                Set.of(OCI_PARTITION + "receipt-1", OCI_PARTITION + "receipt-2"));
    }

    /**
     * floci-oci's tenancy keys ({@link OciTenancyKeys}) over its regional files: the {@code <tenancy>:<region>}
     * partition reads each entry, it is the only partition, and other partitions see nothing, as floci-oci's
     * {@code snapshotAndWalReplayRebuildTheStore} pins.
     */
    @Test
    void ociRegionalPartitionReadsItsReceiptsAndBuckets() throws IOException {
        String partition = OciTenancyKeys.regionalPartition("ocid1.tenancy.oc1..aaaaaaaafixture", "us-ashburn-1");
        WalStorage<String, Object> log = new WalStorage<>(install("oci/wal-retry-receipts-snapshot.json"),
                install("oci/wal-retry-receipts.wal"), RAW, INTERVAL_MS, WalDialect.PUT_DELETE);
        try {
            log.load();
            ScopedStorageBackend<Object> receipts = new ScopedStorageBackend<>(log, OciTenancyKeys.INSTANCE,
                    ScopeSupplier.fixed(partition), partition);
            assertEquals(Set.of(partition), receipts.scopes());
            assertEquals(Set.of("receipt-2", "receipt-3"), receipts.keys());
            assertEquals(true, field(receipts, "receipt-2", "invalidated"));
            assertEquals("fingerprint-3", field(receipts, "receipt-3", "fingerprint"));
            assertTrue(receipts.get("receipt-1").isEmpty());
            assertTrue(receipts.keysIn(OciTenancyKeys.regionalPartition("ocid1.tenancy.oc1..aaaaaaaafixture",
                    "us-phoenix-1")).isEmpty());
        } finally {
            log.shutdown();
        }

        PersistentStorage<String, Object> buckets = new PersistentStorage<>(install("oci/persistent-buckets.json"), RAW);
        buckets.load();
        ScopedStorageBackend<Object> scoped = new ScopedStorageBackend<>(buckets, OciTenancyKeys.INSTANCE,
                ScopeSupplier.fixed(partition), partition);
        assertEquals(Set.of("bucket-1", "bucket-2"), scoped.keys());
        assertEquals("bucket-1", field(scoped, "bucket-1", "name"));
        assertEquals(Set.of(partition), scoped.scopes());
    }

    @Test
    void ociLogRecordsAreWrittenTheSame() throws IOException {
        assertLogRecordsRewrite(resource("oci/wal-retry-receipts.wal"),
                List.of(WalFormat.OP_PUT, WalFormat.OP_DELETE, WalFormat.OP_PUT));
    }

    // --- floci-az 0.18.0 ---

    /** The log's PUT and DELETE records, without its two batch records, are the format core reads and writes. */
    @Test
    void azPutAndDeleteRecordsReplayAndAreWrittenTheSame() throws IOException {
        List<WalRecord> records = parse(resource("az/wal-0.18.0.wal"));
        assertEquals(List.of(WalFormat.OP_PUT, WalFormat.OP_PUT, WalFormat.OP_PUT, WalFormat.OP_DELETE,
                WalFormat.OP_BATCH, WalFormat.OP_PUT, WalFormat.OP_DELETE, WalFormat.OP_BATCH),
                records.stream().map(WalRecord::op).toList());
        byte[] withoutBatches = concat(records.stream().filter(r -> r.op() != WalFormat.OP_BATCH).toList());

        Path log = temp.resolve("az-records.wal");
        Files.write(log, withoutBatches);
        Path snapshot = temp.resolve("az-records-snapshot.json");
        WalStorage<String, Object> store = new WalStorage<>(snapshot, log, RAW, INTERVAL_MS, WalDialect.AZURE_BINARY);
        Map<String, Object> expected = new TreeMap<>();
        expected.put("acct/blob-b", azBlob("blob-b", 22, false));
        expected.put("acct/blob-c", azBlob("blob-c", 333, false));
        expected.put("acct/blob-e", azBlob("blob-e", 0, false));
        try {
            store.load();
            assertEquals(expected, contents(store));
        } finally {
            store.shutdown();
        }
        assertRewrittenAsVersion1(snapshot, log, expected);
        assertLogRecordsRewrite(withoutBatches, List.of(WalFormat.OP_PUT, WalFormat.OP_PUT, WalFormat.OP_PUT,
                WalFormat.OP_DELETE, WalFormat.OP_PUT, WalFormat.OP_DELETE));
    }

    /** In its own dialect, floci-az 0.18.0's log replays to the store floci-az builds from it, batches included. */
    @Test
    void azLogReplaysInTheAzureDialectAndIsRewrittenAsVersion1() throws IOException {
        Path snapshot = temp.resolve("az-snapshot.json");
        Path log = install("az/wal-0.18.0.wal");
        Map<String, Object> azReplay = new TreeMap<>();
        azReplay.put("acct/blob-c", azBlob("blob-c", 4444, true));
        azReplay.put("acct/blob-d", azBlob("blob-d", 55555, false));
        azReplay.put("acct/blob-e", azBlob("blob-e", 0, false));
        azReplay.put("acct/blob-f", azBlob("blob-f", 6, true));
        WalStorage<String, Object> store = new WalStorage<>(snapshot, log, RAW, INTERVAL_MS, WalDialect.AZURE_BINARY);
        try {
            store.load();
            assertEquals(azReplay, contents(store));
            assertEquals(azReplay, WalStorage.readContents(snapshot, log, RAW, WalDialect.AZURE_BINARY));
        } finally {
            store.shutdown();
        }
        assertRewrittenAsVersion1(snapshot, log, azReplay);
    }

    /**
     * floci-az's first {@code 0x03} record, at offset 211, holds a delete count where floci-aws's {@code 0x03}
     * holds a CBOR map, and a headerless log in the put/delete dialect has no {@code 0x03} at all. Read in either
     * dialect, the load fails there and the log is left byte for byte as it was, instead of being cut and losing
     * the batch and every record after it.
     */
    @Test
    void azLogFailsInTheOtherDialectsAndIsLeftAsItIs() throws IOException {
        byte[] fixture = resource("az/wal-0.18.0.wal");
        assertEquals(WalFormat.OP_BATCH, fixture[AZ_FIRST_BATCH_OFFSET]);
        assertLoadFailsAndLeavesTheLog(fixture, WalDialect.AWS_CBOR, AZ_FIRST_BATCH_OFFSET);
        assertLoadFailsAndLeavesTheLog(fixture, WalDialect.PUT_DELETE, AZ_FIRST_BATCH_OFFSET);
    }

    // --- checks ---

    private void assertJsonFileLoadsAndRewrites(String name, Set<String> keys) throws IOException {
        Path file = install(name);
        PersistentStorage<String, Object> store = new PersistentStorage<>(file, RAW);
        store.load();
        assertEquals(keys, store.keys());
        assertTrue(Files.exists(file), "the file was quarantined");

        Path rewritten = temp.resolve("rewritten-" + file.getFileName());
        PersistentStorage<String, Object> writer = new PersistentStorage<>(rewritten, RAW);
        writer.load();
        inFileOrder(name).forEach(writer::put);
        assertSameJson(name, rewritten);
    }

    private void assertHybridFileLoadsAndRewrites(String name, Set<String> keys) throws IOException {
        Path file = install(name);
        HybridStorage<String, Object> store = new HybridStorage<>(file, RAW, INTERVAL_MS);
        try {
            store.load();
            assertEquals(keys, store.keys());
            assertTrue(Files.exists(file), "the file was quarantined");
        } finally {
            store.shutdown();
        }

        Path rewritten = temp.resolve("flushed-" + file.getFileName());
        HybridStorage<String, Object> writer = new HybridStorage<>(rewritten, RAW, INTERVAL_MS);
        try {
            writer.load();
            inFileOrder(name).forEach(writer::put);
            writer.flush();
        } finally {
            writer.shutdown();
        }
        assertSameJson(name, rewritten);
    }

    private void assertSnapshotLoadsAndRewrites(String name, Set<String> keys) throws IOException {
        Path snapshot = install(name);
        WalStorage<String, Object> store = new WalStorage<>(snapshot, temp.resolve("absent.wal"), RAW, INTERVAL_MS,
                WalDialect.AWS_CBOR);
        try {
            store.load();
            assertEquals(keys, store.keys());
            assertTrue(Files.exists(snapshot), "the snapshot was quarantined");
        } finally {
            store.shutdown();
        }

        Path rewritten = temp.resolve("compacted-" + snapshot.getFileName());
        WalStorage<String, Object> writer = new WalStorage<>(rewritten, temp.resolve("compacted.wal"), RAW,
                INTERVAL_MS, WalDialect.AWS_CBOR);
        try {
            writer.load();
            inFileOrder(name).forEach(writer::put);
            writer.flush();
        } finally {
            writer.shutdown();
        }
        assertSameJson(name, rewritten);
    }

    private void assertLogLoads(String name, WalDialect dialect, Set<String> keys) throws IOException {
        Path log = install(name);
        Path snapshot = temp.resolve("snapshot-" + log.getFileName() + ".json");
        WalStorage<String, Object> store = new WalStorage<>(snapshot, log, RAW, INTERVAL_MS, dialect);
        Map<String, Object> loaded;
        try {
            store.load();
            assertEquals(keys, store.keys());
            loaded = contents(store);
        } finally {
            store.shutdown();
        }
        assertRewrittenAsVersion1(snapshot, log, loaded);
    }

    /**
     * After loading a headerless log, the log is an empty version 1 log and the snapshot holds what the log held:
     * a store opened over the two files, in any dialect, holds {@code expected}. The values are compared as the JSON
     * text they write, because untyped CBOR reads a byte string as a {@code byte[]} where the snapshot's JSON holds the
     * same bytes as Base64 text, which reads back as a string.
     */
    private static void assertRewrittenAsVersion1(Path snapshot, Path log, Map<String, Object> expected)
            throws IOException {
        assertArrayEquals(WalFormat.header(), Files.readAllBytes(log), "the log is not an empty version 1 log");
        assertTrue(Files.exists(snapshot), "no snapshot was written");
        assertEquals(json(expected), json(WalStorage.readContents(snapshot, log, RAW, WalDialect.PUT_DELETE)));
        WalStorage<String, Object> reopened = new WalStorage<>(snapshot, log, RAW, INTERVAL_MS, WalDialect.PUT_DELETE);
        try {
            reopened.load();
            assertEquals(json(expected), json(contents(reopened)));
        } finally {
            reopened.shutdown();
        }
    }

    private static String json(Map<String, Object> contents) {
        return StorageJson.mapper().writeValueAsString(new TreeMap<>(contents));
    }

    private void assertLoadFailsAndLeavesTheLog(byte[] bytes, WalDialect dialect, long offset) throws IOException {
        Path directory = Files.createTempDirectory(temp, "failing");
        Path log = directory.resolve("failing.wal");
        Path snapshot = directory.resolve("failing-snapshot.json");
        Files.write(log, bytes);
        WalStorage<String, Object> store = new WalStorage<>(snapshot, log, RAW, INTERVAL_MS, dialect);
        try {
            WalFormatException failure = assertThrows(WalFormatException.class, store::load);
            assertEquals(log, failure.log());
            assertEquals(offset, failure.offset(), failure.getMessage());
            assertTrue(failure.getMessage().contains(log.toString()), failure.getMessage());
            assertTrue(failure.getMessage().contains("op byte 3"), failure.getMessage());
            assertTrue(failure.getMessage().contains("offset " + offset), failure.getMessage());
        } finally {
            store.shutdown();
        }
        assertArrayEquals(bytes, Files.readAllBytes(log), "the log was changed");
        assertFalse(Files.exists(snapshot), "a snapshot was written");
    }

    /**
     * Decodes each PUT and DELETE record of {@code log} as untyped values, writes them again through a fresh
     * store in the same order, and compares the log it appends with {@code log}, byte for byte.
     */
    private void assertLogRecordsRewrite(byte[] log, List<Byte> ops) throws IOException {
        List<WalRecord> records = parse(log);
        assertEquals(ops, records.stream().map(WalRecord::op).toList());
        ObjectMapper cbor = StorageJson.cborMapper();
        Path directory = Files.createTempDirectory(temp, "rewritten");
        Path rewritten = directory.resolve("rewritten.wal");
        WalStorage<String, Object> writer = new WalStorage<>(directory.resolve("rewritten-snapshot.json"), rewritten,
                RAW, INTERVAL_MS, WalDialect.AWS_CBOR);
        byte[] written;
        try {
            writer.load();
            for (WalRecord record : records) {
                String key = cbor.readValue(record.key(), String.class);
                if (record.op() == WalFormat.OP_PUT) {
                    writer.put(key, cbor.readValue(record.value(), Object.class));
                } else {
                    writer.delete(key);
                }
            }
            // Read before shutdown(), which compacts the log away.
            written = Files.readAllBytes(rewritten);
        } finally {
            writer.shutdown();
        }
        // A new log is version 1: the header, then the records as the emulator wrote them.
        assertArrayEquals(WalFormat.header(), Arrays.copyOf(written, WalFormat.HEADER_LENGTH));
        assertEquals(HexFormat.of().formatHex(log),
                HexFormat.of().formatHex(Arrays.copyOfRange(written, WalFormat.HEADER_LENGTH, written.length)));
    }

    private void assertSameJson(String fixture, Path written) throws IOException {
        assertTrue(Files.exists(written), fixture + ": nothing was written to " + written);
        assertEquals(lf(new String(resource(fixture), StandardCharsets.UTF_8)), lf(Files.readString(written)),
                fixture + " written with different bytes");
    }

    // --- helpers ---

    private static Map<String, Object> azBlob(String name, int size, boolean sealed) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("name", name);
        value.put("size", size);
        value.put("sealed", sealed);
        value.put("tags", List.of("t-" + name));
        return value;
    }

    private static Object field(StorageBackend<String, Object> store, String key, String field) {
        Object value = store.get(key).orElseThrow();
        assertTrue(value instanceof Map<?, ?>, key + " is not an object");
        return ((Map<?, ?>) value).get(field);
    }

    private static Map<String, Object> contents(StorageBackend<String, Object> store) {
        Map<String, Object> contents = new TreeMap<>();
        for (String key : store.keys()) {
            contents.put(key, store.get(key).orElseThrow());
        }
        return contents;
    }

    /** The entries of a JSON fixture in the order the file lists them. */
    private static Map<String, Object> inFileOrder(String name) throws IOException {
        Map<String, Object> entries = StorageJson.mapper().readValue(resource(name), RAW);
        assertFalse(entries.isEmpty(), name + " is empty");
        return entries;
    }

    /**
     * One WAL record: its op byte, its bytes as they stand in the log, and for a PUT or DELETE its key and value
     * frames. A {@code 0x03} or {@code 0x04} record is one length-prefixed frame in both floci-aws's and
     * floci-az's logs, so it is framed here without being decoded.
     */
    private record WalRecord(byte op, byte[] bytes, byte[] key, byte[] value) {}

    private static List<WalRecord> parse(byte[] log) throws IOException {
        List<WalRecord> records = new ArrayList<>();
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(log))) {
            int offset = 0;
            while (in.available() > 0) {
                byte op = in.readByte();
                byte[] first = readFrame(in);
                byte[] second = op == WalFormat.OP_PUT ? readFrame(in) : null;
                if (op != WalFormat.OP_PUT && op != WalFormat.OP_DELETE && op != WalFormat.OP_BATCH
                        && op != WalFormat.OP_DELETE_BATCH) {
                    throw new IOException("Unknown WAL op byte " + op + " at offset " + offset);
                }
                int length = 1 + 4 + first.length + (second == null ? 0 : 4 + second.length);
                records.add(new WalRecord(op, Arrays.copyOfRange(log, offset, offset + length), first, second));
                offset += length;
            }
        }
        return records;
    }

    private static byte[] concat(List<WalRecord> records) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        records.forEach(record -> out.writeBytes(record.bytes()));
        return out.toByteArray();
    }

    private static byte[] readFrame(DataInputStream in) throws IOException {
        int length = in.readInt();
        byte[] bytes = in.readNBytes(length);
        if (bytes.length < length) {
            throw new EOFException("Truncated WAL record");
        }
        return bytes;
    }

    private Path install(String name) throws IOException {
        Path target = temp.resolve(name);
        Files.createDirectories(target.getParent());
        Files.write(target, resource(name));
        return target;
    }

    private static byte[] resource(String name) throws IOException {
        try (InputStream in = EmulatorFixtureCompatibilityTest.class.getResourceAsStream("/storage/" + name)) {
            assertNotNull(in, "missing test resource /storage/" + name);
            return in.readAllBytes();
        }
    }

    /** Jackson's pretty printer ends lines with the platform separator. */
    private static String lf(String text) {
        return text.replace("\r\n", "\n");
    }

    private static String sha256(byte[] bytes) throws NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
