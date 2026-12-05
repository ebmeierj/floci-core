package io.floci.core.storage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Pins the bytes of the WAL records {@link WalStorage#apply} writes: a batch of puts is the {@code 0x03}
 * record and a batch of deletes the {@code 0x04} record the emulators' atomic batch methods have always
 * written, byte for byte.
 */
class WalStorageApplyRecordTest {

    private static final TypeReference<Map<String, Integer>> TYPE = new TypeReference<>() {};
    private static final HexFormat HEX = HexFormat.of();

    // Written by the atomic batch methods that came before apply, for the same input.
    private static final String PUT_ONE = "0300000007bf636b657901ff";
    private static final String DELETE_ONE = "040000000581636b6579";

    @TempDir
    Path directory;

    private Path log;
    private WalStorage<String, Integer> store;

    @BeforeEach
    void open() {
        log = directory.resolve("data.wal");
        store = new WalStorage<>(directory.resolve("data.json"), log, TYPE, Long.MAX_VALUE, WalDialect.AWS_CBOR);
        store.load();
    }

    @AfterEach
    void close() {
        store.shutdown();
    }

    @Test
    void aSinglePutAndASingleDeleteKeepTheirRecords() throws Exception {
        assertEquals(PUT_ONE, HEX.formatHex(appended(() -> store.apply(StorageBatch.puts(Map.of("key", 1))))));
        assertEquals(DELETE_ONE, HEX.formatHex(appended(() -> store.apply(StorageBatch.deletes(Set.of("key"))))));
    }

    /**
     * A record of several entries holds them in {@code Map.copyOf} / {@code Set.copyOf} order, which the JVM
     * salts per run, so it cannot be pinned as constant bytes. It is decoded and compared with the batch, and
     * compared byte for byte with the frame the atomic batch methods before {@code apply} built in this run: the
     * copy of the caller's batch, encoded as CBOR, behind its op byte and length.
     */
    @Test
    void aBatchOfSeveralEntriesIsTheFrameTheLegacyCodeBuilt() throws Exception {
        Map<String, Integer> puts = new LinkedHashMap<>();
        Set<String> deletes = new LinkedHashSet<>();
        for (int i = 0; i < 40; i++) {
            puts.put("key-" + i, i * 1000);
            if (i % 3 == 0) {
                deletes.add("key-" + i);
            }
        }
        ObjectMapper cbor = StorageJson.cborMapper();

        byte[] putRecord = appended(() -> store.apply(StorageBatch.puts(puts)));
        assertEquals(WalFormat.OP_BATCH, putRecord[0]);
        assertEquals(puts, cbor.readValue(payload(putRecord), TYPE));
        assertArrayEquals(frame(WalFormat.OP_BATCH, cbor.writeValueAsBytes(Map.copyOf(puts))), putRecord);

        byte[] deleteRecord = appended(() -> store.apply(StorageBatch.deletes(deletes)));
        assertEquals(WalFormat.OP_DELETE_BATCH, deleteRecord[0]);
        assertEquals(deletes, Set.copyOf(cbor.readValue(payload(deleteRecord), new TypeReference<List<String>>() {})));
        assertArrayEquals(frame(WalFormat.OP_DELETE_BATCH, cbor.writeValueAsBytes(Set.copyOf(deletes))), deleteRecord);
    }

    private static byte[] payload(byte[] record) {
        int length = ByteBuffer.wrap(record, 1, Integer.BYTES).getInt();
        assertEquals(record.length - 1 - Integer.BYTES, length);
        return Arrays.copyOfRange(record, 1 + Integer.BYTES, record.length);
    }

    private byte[] appended(Runnable write) throws Exception {
        int before = Files.exists(log) ? Files.readAllBytes(log).length : 0;
        write.run();
        byte[] after = Files.readAllBytes(log);
        return Arrays.copyOfRange(after, before, after.length);
    }

    private static byte[] frame(byte op, byte[] payload) {
        return ByteBuffer.allocate(1 + Integer.BYTES + payload.length).put(op).putInt(payload.length).put(payload).array();
    }
}
