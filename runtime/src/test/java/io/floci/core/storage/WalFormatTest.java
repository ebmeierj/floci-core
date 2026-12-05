package io.floci.core.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.core.type.TypeReference;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The version 1 log format: its header, the mixed batch record, legacy logs and the records that fail a load. */
class WalFormatTest {

    private static final TypeReference<Map<String, Integer>> TYPE = new TypeReference<>() {};
    private static final HexFormat HEX = HexFormat.of();

    // FLWL, then version 1.
    private static final String HEADER = "464c574c01";
    // [0x05] [length] {"deletes": ["b"], "puts": {"a": 1}}: an indefinite-length CBOR map of a definite-length
    // array and an indefinite-length map.
    private static final String MIXED_ONE = "0500000017" + "bf" + "6764656c65746573" + "81" + "6162"
            + "6470757473" + "bf" + "6161" + "01" + "ff" + "ff";
    // {"deletes": ["y", "b"], "puts": {"z": 1, "a": 2}}: both halves in the caller's order.
    private static final String MIXED_ORDERED = "050000001c" + "bf" + "6764656c65746573" + "82" + "6179" + "6162"
            + "6470757473" + "bf" + "617a" + "01" + "6161" + "02" + "ff" + "ff";

    @TempDir
    Path directory;

    @Test
    void aNewLogIsTheVersion1HeaderAlone() throws IOException {
        Path log = directory.resolve("data.wal");
        WalStorage<String, Integer> store = store(log, WalDialect.AWS_CBOR);
        try {
            store.load();
            assertEquals(HEADER, HEX.formatHex(Files.readAllBytes(log)));
            assertArrayEquals(HEX.parseHex(HEADER), WalFormat.header());
        } finally {
            store.shutdown();
        }
    }

    @Test
    void anEmptyLogBecomesAVersion1Log() throws IOException {
        Path log = directory.resolve("data.wal");
        Files.write(log, new byte[0]);
        WalStorage<String, Integer> store = store(log, WalDialect.PUT_DELETE);
        try {
            store.load();
            store.put("a", 1);
            assertEquals(HEADER + "0100000002616100000001" + "01", HEX.formatHex(Files.readAllBytes(log)));
        } finally {
            store.shutdown();
        }
    }

    @Test
    void aMixedBatchIsOneRecordInTheCallersOrder() throws IOException {
        Path log = directory.resolve("data.wal");
        WalStorage<String, Integer> store = store(log, WalDialect.AWS_CBOR);
        try {
            store.load();
            assertEquals(MIXED_ONE, HEX.formatHex(appended(log,
                    () -> store.apply(StorageBatch.of(Map.of("a", 1), Set.of("b"))))));
            Map<String, Integer> puts = new LinkedHashMap<>();
            puts.put("z", 1);
            puts.put("a", 2);
            assertEquals(MIXED_ORDERED, HEX.formatHex(appended(log,
                    () -> store.apply(StorageBatch.of(puts, List.of("y", "b"))))));
        } finally {
            store.shutdown();
        }
    }

    @Test
    void aVersion1LogReplaysEveryRecordKindIncludingMixedBatches() throws IOException {
        Path log = directory.resolve("data.wal");
        WalStorage<String, Integer> writer = store(log, WalDialect.PUT_DELETE);
        try {
            writer.load();
            writer.put("a", 1);
            writer.put("b", 2);
            writer.put("c", 3);
            writer.delete("c");
            writer.apply(StorageBatch.puts(Map.of("e", 5, "f", 6)));
            writer.apply(StorageBatch.deletes(Set.of("f")));
            writer.apply(StorageBatch.of(Map.of("d", 4, "a", 10, "b", 20), Set.of("b", "e")));
            assertEquals(Map.of("a", 10, "b", 20, "d", 4), contents(writer));
            // Before shutdown(), which compacts the log away.
            assertEquals(Map.of("a", 10, "b", 20, "d", 4),
                    WalStorage.readContents(directory.resolve("data.json"), log, TYPE, WalDialect.AWS_CBOR));
        } finally {
            writer.shutdown();
        }
        WalStorage<String, Integer> reader = store(log, WalDialect.PUT_DELETE);
        try {
            reader.load();
            assertEquals(Map.of("a", 10, "b", 20, "d", 4), contents(reader));
        } finally {
            reader.shutdown();
        }
    }

    @Test
    void everyTornPrefixOfAMixedBatchKeepsTheStoreFromBeforeIt() throws IOException {
        Path log = directory.resolve("data.wal");
        WalStorage<String, Integer> writer = store(log, WalDialect.AWS_CBOR);
        byte[] before;
        byte[] complete;
        try {
            writer.load();
            writer.put("a", 1);
            writer.put("b", 2);
            before = Files.readAllBytes(log);
            writer.apply(StorageBatch.of(Map.of("a", 10, "c", 3), Set.of("b")));
            complete = Files.readAllBytes(log);
        } finally {
            writer.shutdown();
        }
        for (int length = before.length; length <= complete.length; length++) {
            Path replayLog = directory.resolve("replay-" + length + ".wal");
            Files.write(replayLog, Arrays.copyOf(complete, length));
            WalStorage<String, Integer> replay = new WalStorage<>(directory.resolve("replay-" + length + ".json"),
                    replayLog, TYPE, Long.MAX_VALUE, WalDialect.AWS_CBOR);
            try {
                replay.load();
                Map<String, Integer> expected = length == complete.length
                        ? Map.of("a", 10, "c", 3) : Map.of("a", 1, "b", 2);
                assertEquals(expected, contents(replay), "prefix " + length);
                // The incomplete record is cut, so a later write is replayed on the next load.
                replay.put("later", 7);
                assertEquals(7, WalStorage.readContents(directory.resolve("replay-" + length + ".json"), replayLog,
                        TYPE, WalDialect.AWS_CBOR).get("later"));
            } finally {
                replay.shutdown();
            }
        }
    }

    @Test
    void aTornHeaderIsCutAndTheLogStartsOver() throws IOException {
        for (int length = 1; length < WalFormat.HEADER_LENGTH; length++) {
            Path log = directory.resolve("torn-" + length + ".wal");
            Files.write(log, Arrays.copyOf(WalFormat.header(), length));
            WalStorage<String, Integer> store = new WalStorage<>(directory.resolve("torn-" + length + ".json"), log,
                    TYPE, Long.MAX_VALUE, WalDialect.AWS_CBOR);
            try {
                store.load();
                assertTrue(store.keys().isEmpty());
                assertEquals(HEADER, HEX.formatHex(Files.readAllBytes(log)), "prefix " + length);
            } finally {
                store.shutdown();
            }
        }
    }

    @Test
    void aZeroTailAfterVersion1RecordsIsCutAndLaterAppendsReplay() throws IOException {
        byte[] records = HEX.parseHex(HEADER + "0100000002616100000001" + "01");
        assertZeroTailIsCut(records, WalDialect.PUT_DELETE, Map.of("a", 1), records);
    }

    @Test
    void aZeroTailRightAfterTheHeaderIsCut() throws IOException {
        assertZeroTailIsCut(WalFormat.header(), WalDialect.AWS_CBOR, Map.of(), WalFormat.header());
    }

    @Test
    void aZeroTailInAHeaderlessAwsLogIsCutBeforeTheLogIsRewritten() throws IOException {
        byte[] legacy = HEX.parseHex("0100000002616100000001" + "01" + "0300000008bf616201616302ff");
        assertZeroTailIsCut(legacy, WalDialect.AWS_CBOR, Map.of("a", 1, "b", 1, "c", 2), WalFormat.header());
    }

    @Test
    void zeroBytesFollowedByAnotherByteFailTheLoad() throws IOException {
        byte[] records = HEX.parseHex(HEADER + "0100000002616100000001" + "01");
        byte[] log = Arrays.copyOf(records, records.length + 40);
        log[log.length - 1] = 0x01;
        WalFormatException failure = assertLoadFails(log, WalDialect.AWS_CBOR, records.length);
        assertTrue(failure.getMessage().contains("op byte 0"), failure.getMessage());
        byte[] legacy = HEX.parseHex("0100000002616100000001" + "01" + "0000000002");
        assertLoadFails(legacy, WalDialect.AWS_CBOR, 12);
    }

    @Test
    void readingContentsSkipsAZeroTailWithoutCuttingIt() throws IOException {
        Path log = directory.resolve("zeros.wal");
        byte[] bytes = Arrays.copyOf(HEX.parseHex(HEADER + "0100000002616100000001" + "01"), 17 + 64);
        Files.write(log, bytes);
        assertEquals(Map.of("a", 1), WalStorage.readContents(directory.resolve("zeros.json"), log, TYPE,
                WalDialect.AWS_CBOR));
        assertArrayEquals(bytes, Files.readAllBytes(log));
    }

    @Test
    void aHeaderOfAnotherVersionFailsTheLoad() throws IOException {
        byte[] log = HEX.parseHex("464c574c02" + "0100000002616100000001" + "01");
        WalFormatException failure = assertLoadFails(log, WalDialect.AWS_CBOR, 0);
        assertTrue(failure.getMessage().contains("version 2"), failure.getMessage());
    }

    @Test
    void aLogStartingWithTheMagicsFirstByteButNotTheMagicFailsTheLoad() throws IOException {
        assertLoadFails(HEX.parseHex("464c000001"), WalDialect.AWS_CBOR, 0);
    }

    @Test
    void anUnknownOpByteInAVersion1LogFailsTheLoad() throws IOException {
        WalFormatException failure = assertLoadFails(HEX.parseHex(HEADER + "0100000002616100000001" + "01"
                + "0600000001" + "00"), WalDialect.AWS_CBOR, 17);
        assertTrue(failure.getMessage().contains("op byte 6"), failure.getMessage());
    }

    @Test
    void aCompleteRecordThatDoesNotDecodeFailsTheLoad() throws IOException {
        // A PUT whose value is a CBOR text string of three bytes holding one.
        assertLoadFails(HEX.parseHex(HEADER + "0100000002616100000002" + "6361"), WalDialect.AWS_CBOR, 5);
        // A mixed batch with a third entry.
        assertLoadFails(HEX.parseHex(HEADER + "0500000019" + "bf" + "6764656c65746573" + "80" + "6470757473" + "bf"
                + "ff" + "6565787472610fff"), WalDialect.AWS_CBOR, 5);
    }

    @Test
    void aMixedBatchInAHeaderlessLogFailsTheLoad() throws IOException {
        assertLoadFails(HEX.parseHex(MIXED_ONE), WalDialect.AWS_CBOR, 0);
    }

    @Test
    void aHeaderlessLogIsRewrittenAsVersion1BeforeAnyWrite() throws IOException {
        Path log = directory.resolve("legacy.wal");
        Path snapshot = directory.resolve("legacy.json");
        byte[] legacy = putRecord("a", 1);
        Files.write(log, legacy);
        WalStorage<String, Integer> store = new WalStorage<>(snapshot, log, TYPE, Long.MAX_VALUE,
                WalDialect.PUT_DELETE);
        try {
            store.load();
            assertEquals(HEADER, HEX.formatHex(Files.readAllBytes(log)));
            assertEquals(Map.of("a", 1), WalStorage.readContents(snapshot, log, TYPE, WalDialect.AWS_CBOR));
            store.put("b", 2);
            assertEquals(HEADER + HEX.formatHex(putRecord("b", 2)), HEX.formatHex(Files.readAllBytes(log)));
        } finally {
            store.shutdown();
        }
    }

    @Test
    void readingAHeaderlessLogsContentsLeavesItAsItIs() throws IOException {
        Path log = directory.resolve("legacy.wal");
        Path snapshot = directory.resolve("legacy.json");
        byte[] legacy = putRecord("a", 1);
        Files.write(log, legacy);
        assertEquals(Map.of("a", 1), WalStorage.readContents(snapshot, log, TYPE, WalDialect.PUT_DELETE));
        assertArrayEquals(legacy, Files.readAllBytes(log));
        assertFalse(Files.exists(snapshot));
    }

    @Test
    void aHeaderlessLogThatCannotBeRewrittenFailsTheLoadAndAcceptsNoWrites() throws IOException {
        Path log = directory.resolve("legacy.wal");
        // The snapshot's directory cannot be created: a file stands where it would be.
        Path blocker = Files.writeString(directory.resolve("blocker"), "a file, not a directory");
        Path snapshot = blocker.resolve("legacy.json");
        byte[] legacy = putRecord("a", 1);
        Files.write(log, legacy);
        WalStorage<String, Integer> store = new WalStorage<>(snapshot, log, TYPE, Long.MAX_VALUE,
                WalDialect.PUT_DELETE);
        try {
            StorageException failure = assertThrows(StorageException.class, store::load);
            assertTrue(failure.getMessage().contains(log.toString()), failure.getMessage());
            assertThrows(StorageException.class, () -> store.put("b", 2));
            assertArrayEquals(legacy, Files.readAllBytes(log));
        } finally {
            store.shutdown();
        }
        assertArrayEquals(legacy, Files.readAllBytes(log));
    }

    // --- helpers ---

    /**
     * Loads {@code valid} followed by 4096 zero bytes: the zeros are cut, the store holds {@code expected} and the log
     * is {@code cutTo}; a later write is replayed by the next load.
     */
    private void assertZeroTailIsCut(byte[] valid, WalDialect dialect, Map<String, Integer> expected, byte[] cutTo)
            throws IOException {
        Path log = Files.createTempDirectory(directory, "zeros").resolve("data.wal");
        Files.write(log, Arrays.copyOf(valid, valid.length + 4096));
        WalStorage<String, Integer> store = store(log, dialect);
        try {
            store.load();
            assertEquals(expected, contents(store));
            assertEquals(HEX.formatHex(cutTo), HEX.formatHex(Files.readAllBytes(log)));
            store.put("later", 7);
            // Before shutdown(), which compacts the log away.
            assertEquals(7, WalStorage.readContents(log.resolveSibling("data.json"), log, TYPE,
                    WalDialect.AWS_CBOR).get("later"));
        } finally {
            store.shutdown();
        }
        WalStorage<String, Integer> reopened = store(log, WalDialect.PUT_DELETE);
        try {
            reopened.load();
            Map<String, Integer> all = new LinkedHashMap<>(expected);
            all.put("later", 7);
            assertEquals(Map.copyOf(all), contents(reopened));
        } finally {
            reopened.shutdown();
        }
    }

    private WalFormatException assertLoadFails(byte[] bytes, WalDialect dialect, long offset) throws IOException {
        Path log = Files.createTempDirectory(directory, "failing").resolve("data.wal");
        Files.write(log, bytes);
        WalStorage<String, Integer> store = store(log, dialect);
        WalFormatException failure;
        try {
            failure = assertThrows(WalFormatException.class, store::load);
            assertEquals(log, failure.log());
            assertEquals(offset, failure.offset(), failure.getMessage());
            assertThrows(StorageException.class, () -> store.put("b", 2));
        } finally {
            store.shutdown();
        }
        assertArrayEquals(bytes, Files.readAllBytes(log), "the log was changed");
        assertFalse(Files.exists(log.resolveSibling("data.json")), "a snapshot was written");
        return failure;
    }

    private static WalStorage<String, Integer> store(Path log, WalDialect dialect) {
        return new WalStorage<>(log.resolveSibling("data.json"), log, TYPE, Long.MAX_VALUE, dialect);
    }

    private static byte[] putRecord(String key, int value) throws IOException {
        byte[] keyBytes = StorageJson.cborMapper().writeValueAsBytes(key);
        byte[] valueBytes = StorageJson.cborMapper().writeValueAsBytes(value);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeByte(WalFormat.OP_PUT);
            out.writeInt(keyBytes.length);
            out.write(keyBytes);
            out.writeInt(valueBytes.length);
            out.write(valueBytes);
        }
        return bytes.toByteArray();
    }

    private static byte[] appended(Path log, Runnable write) throws IOException {
        int before = Files.readAllBytes(log).length;
        write.run();
        byte[] after = Files.readAllBytes(log);
        return Arrays.copyOfRange(after, before, after.length);
    }

    private static Map<String, Integer> contents(StorageBackend<String, Integer> store) {
        Map<String, Integer> contents = new LinkedHashMap<>();
        for (String key : store.keys()) {
            contents.put(key, store.get(key).orElseThrow());
        }
        return Map.copyOf(contents);
    }
}
