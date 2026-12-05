package io.floci.core.storage;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.core.type.TypeReference;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Whatever a store writes, it reads back, however large: floci-gcp keeps Cloud Storage object bytes as base64 text
 * in a store, and a value longer than Jackson's string limit (20,000,000 characters in Jackson 2, 100,000,000 in
 * Jackson 3) was written but could not be read, so the next start moved the whole file aside as corrupt and started
 * empty. Each test writes one value through the factory, restarts, and reads it back, in every mode that writes a
 * file; the WAL test also reads the value from the log itself, before a compaction moves it into the snapshot.
 */
class LargeValueRoundTripTest {

    private static final TypeReference<Map<String, String>> TYPE = new TypeReference<>() {};
    /** Past Jackson 2's longest string, the limit the storage mappers had. */
    private static final int OVER_JACKSON2_LIMIT = 25_000_000;
    /** Past Jackson 3's default longest string. */
    private static final int OVER_JACKSON3_LIMIT = 101_000_000;
    /** About what the largest round trip holds at once: the value, the parser's buffers and the copy read back. */
    private static final long HEAP_FOR_THE_LARGEST = 2_000_000_000L;

    @TempDir
    Path tempDir;

    @ParameterizedTest
    @ValueSource(strings = {"persistent", "hybrid", "wal"})
    void aValuePastJackson2sStringLimitReadsBack(String mode) throws IOException {
        roundTrip(mode, base64Like(OVER_JACKSON2_LIMIT));
    }

    @ParameterizedTest
    @ValueSource(strings = {"persistent", "hybrid", "wal"})
    void aValuePastJackson3sStringLimitReadsBack(String mode) throws IOException {
        assumeTrue(Runtime.getRuntime().maxMemory() >= HEAP_FOR_THE_LARGEST,
                "needs a heap of about 2 GB (-DargLine=-Xmx3g)");
        roundTrip(mode, base64Like(OVER_JACKSON3_LIMIT));
    }

    private void roundTrip(String mode, String value) throws IOException {
        StorageFactory writer = new StorageFactory(TestStorageSettings.of(mode, tempDir));
        try {
            StorageBackend<String, String> store = writer.create("gcs", "gcs-object-data.json", TYPE);
            store.put("bucket/object", value);
            store.put("small", "kept beside it");
            if (mode.equals(StorageSettings.WAL)) {
                // The value is in the log as CBOR; read it from there before the shutdown compacts it away.
                Map<String, String> fromLog = WalStorage.readContents(writer.snapshotFile("gcs-object-data.json"),
                        writer.walFile("gcs-object-data.json"), TYPE, WalDialect.PUT_DELETE);
                assertSameValue(value, fromLog.get("bucket/object"));
            }
        } finally {
            writer.shutdownAll();
        }

        StorageFactory reader = new StorageFactory(TestStorageSettings.of(mode, tempDir));
        try {
            StorageBackend<String, String> store = reader.create("gcs", "gcs-object-data.json", TYPE);
            assertSameValue(value, store.get("bucket/object").orElse(null));
            assertEquals("kept beside it", store.get("small").orElse(null));
        } finally {
            reader.shutdownAll();
        }
        try (Stream<Path> files = Files.list(tempDir)) {
            assertTrue(files.noneMatch(file -> file.getFileName().toString().endsWith(".corrupt")),
                    "a store file was quarantined");
        }
    }

    /** Compared without printing either side, which a failed assertEquals would do. */
    private static void assertSameValue(String expected, String actual) {
        assertTrue(actual != null, "the value was not read back");
        assertEquals(expected.length(), actual.length(), "length of the value read back");
        assertTrue(expected.equals(actual), "the value read back differs from the one written");
    }

    /** Base64 text of {@code length} characters, as a stored object's bytes are, with a distinct end. */
    private static String base64Like(int length) {
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        String end = "end==";
        int body = length - end.length();
        return alphabet.repeat(body / alphabet.length()) + alphabet.substring(0, body % alphabet.length()) + end;
    }
}
