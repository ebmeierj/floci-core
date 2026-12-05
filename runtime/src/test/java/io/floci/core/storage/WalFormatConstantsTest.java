package io.floci.core.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.core.type.TypeReference;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link WalFormat}'s public constants are the bytes on disk, so an emulator test that pins a log's bytes can name
 * them; and every way to open or read a log names its dialect.
 */
class WalFormatConstantsTest {

    private static final TypeReference<Map<String, Integer>> TYPE = new TypeReference<>() {};
    private static final HexFormat HEX = HexFormat.of();

    @TempDir
    Path directory;

    /** The header {@link WalFormatTest} pins as hex, and its parts. */
    @Test
    void theHeaderIsTheMagicThenVersionOne() {
        assertEquals("464c574c01", HEX.formatHex(WalFormat.header()));
        assertEquals(WalFormat.HEADER_LENGTH, WalFormat.header().length);
        assertEquals("FLWL", new String(WalFormat.header(), 0, WalFormat.MAGIC_LENGTH, StandardCharsets.US_ASCII));
        assertEquals(0x01, WalFormat.VERSION_1);
        assertEquals(WalFormat.VERSION_1, WalFormat.header()[WalFormat.MAGIC_LENGTH]);
    }

    @Test
    void theHeaderIsANewCopyEveryTime() {
        byte[] header = WalFormat.header();
        header[0] = 0;
        assertEquals("464c574c01", HEX.formatHex(WalFormat.header()));
    }

    @Test
    void theOpBytesAreTheFormatsRecordTypes() {
        assertArrayEquals(new byte[] {0x01, 0x02, 0x03, 0x04, 0x05}, new byte[] {WalFormat.OP_PUT,
                WalFormat.OP_DELETE, WalFormat.OP_BATCH, WalFormat.OP_DELETE_BATCH, WalFormat.OP_MIXED_BATCH});
    }

    /** The headerless fixtures every emulator's log tests replay start with a PUT record. */
    @Test
    void theFixturesStartWithAPutRecord() throws IOException {
        for (String fixture : List.of("wal/secrets.wal", "wal/sqs-messages.wal", "wal/dynamodb-exports.wal",
                "gcp/wal-0.14.0.wal", "oci/wal-retry-receipts.wal", "az/wal-0.18.0.wal")) {
            try (InputStream in = getClass().getResourceAsStream("/storage/" + fixture)) {
                assertEquals(WalFormat.OP_PUT, (byte) in.read(), fixture);
            }
        }
    }

    /** A log this release writes: the header, then one record of each type, each starting with its op byte. */
    @Test
    void aWrittenLogIsTheHeaderThenRecordsWithTheseOpBytes() throws IOException {
        Path log = directory.resolve("data.wal");
        WalStorage<String, Integer> store = new WalStorage<>(directory.resolve("data.json"), log, TYPE,
                Long.MAX_VALUE, WalDialect.PUT_DELETE);
        byte[] bytes;
        try {
            store.load();
            store.put("a", 1);
            store.delete("a");
            store.apply(StorageBatch.puts(Map.of("b", 2)));
            store.apply(StorageBatch.deletes(List.of("b")));
            store.apply(StorageBatch.of(Map.of("c", 3), List.of("d")));
            // Read before the shutdown, whose final flush compacts the log.
            bytes = Files.readAllBytes(log);
        } finally {
            store.shutdown();
        }

        assertArrayEquals(WalFormat.header(), Arrays.copyOf(bytes, WalFormat.HEADER_LENGTH));
        assertEquals(List.of(WalFormat.OP_PUT, WalFormat.OP_DELETE, WalFormat.OP_BATCH, WalFormat.OP_DELETE_BATCH,
                WalFormat.OP_MIXED_BATCH), opBytes(Arrays.copyOfRange(bytes, WalFormat.HEADER_LENGTH, bytes.length)));
    }

    private static List<Byte> opBytes(byte[] records) throws IOException {
        List<Byte> ops = new ArrayList<>();
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(records))) {
            while (in.available() > 0) {
                byte op = in.readByte();
                ops.add(op);
                in.skipNBytes(in.readInt());
                if (op == WalFormat.OP_PUT) {
                    in.skipNBytes(in.readInt());
                }
            }
        }
        return ops;
    }

    /** No public way to open or read a log leaves its dialect out, so none defaults to another emulator's. */
    @Test
    void everyPublicWayToOpenOrReadALogTakesADialect() {
        for (Constructor<?> constructor : WalStorage.class.getDeclaredConstructors()) {
            if (Modifier.isPublic(constructor.getModifiers())) {
                assertTrue(Arrays.asList(constructor.getParameterTypes()).contains(WalDialect.class),
                        constructor.toString());
            }
        }
        List<Method> readers = Arrays.stream(WalStorage.class.getDeclaredMethods())
                .filter(method -> method.getName().equals("readContents")).toList();
        assertFalse(readers.isEmpty());
        for (Method reader : readers) {
            assertTrue(Arrays.asList(reader.getParameterTypes()).contains(WalDialect.class), reader.toString());
        }
    }

    @Test
    void aNullDialectIsRefused() {
        Path snapshot = directory.resolve("data.json");
        Path log = directory.resolve("data.wal");
        assertThrows(NullPointerException.class, () -> new WalStorage<>(snapshot, log, TYPE, Long.MAX_VALUE, null));
        assertThrows(NullPointerException.class, () -> WalStorage.readContents(snapshot, log, TYPE, null));
    }
}
