package io.floci.core.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tools.jackson.core.type.TypeReference;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link StorageBackend#checkpoint()}: once it returns, the store's current contents survive a process crash, and a
 * failure throws a {@link StorageException}; {@link StorageBackend#flush()} stays best-effort.
 */
class StorageCheckpointTest {

    private static final TypeReference<Map<String, String>> STRING_MAP = new TypeReference<>() {};

    @TempDir
    Path tempDir;

    @ParameterizedTest
    @EnumSource(StorageMode.class)
    void checkpointPersistsPriorMutations(StorageMode mode) {
        StorageBackend<String, String> storage = open(mode, tempDir.resolve("success"), STRING_MAP, 60_000);
        storage.load();
        storage.put("key", "value");

        storage.checkpoint();
        close(storage);

        StorageBackend<String, String> restarted = open(mode, tempDir.resolve("success"), STRING_MAP, 60_000);
        restarted.load();
        assertEquals("value", restarted.get("key").orElseThrow());
        close(restarted);
    }

    /** Without a stop, what the file holds after the checkpoint is what a crashed process leaves behind. */
    @ParameterizedTest
    @EnumSource(StorageMode.class)
    void checkpointedContentsAreOnDiskBeforeAnyStop(StorageMode mode) {
        Path base = tempDir.resolve("crash-" + mode);
        StorageBackend<String, String> storage = open(mode, base, STRING_MAP, 60_000);
        storage.load();
        try {
            storage.put("key", "value");
            storage.apply(StorageBatch.puts(Map.of("batched", "b")));
            storage.checkpoint();

            Map<String, String> onDisk = mode == StorageMode.WAL
                    ? WalStorage.readContents(base.resolve("store.json"), base.resolve("store.wal"), STRING_MAP,
                            WalDialect.AWS_CBOR)
                    : readFile(base.resolve("store.json"));
            assertEquals(Map.of("key", "value", "batched", "b"), onDisk);
        } finally {
            close(storage);
        }
    }

    /**
     * A {@code hybrid} store accepts writes before its directory exists, so the checkpoint is where a directory it
     * cannot create shows. A {@code persistent} store rejects the write itself, and its checkpoint still throws. (So
     * does a WAL store; see {@link #checkpointReportsAFailedWriteAfterLoad}.)
     */
    @ParameterizedTest
    @EnumSource(value = StorageMode.class, names = {"PERSISTENT", "HYBRID"})
    void checkpointReportsFilesystemFailure(StorageMode mode) throws Exception {
        Path invalidParent = tempDir.resolve("not-a-directory-" + mode);
        Files.writeString(invalidParent, "file");
        StorageBackend<String, String> storage = open(mode, invalidParent.resolve("store"), STRING_MAP, 60_000);
        putUnlessRejected(mode, storage);

        try {
            assertThrows(StorageException.class, storage::checkpoint);
        } finally {
            close(storage);
        }
    }

    @ParameterizedTest
    @EnumSource(value = StorageMode.class, names = {"PERSISTENT", "HYBRID"})
    void flushStaysBestEffortWhereCheckpointThrows(StorageMode mode) throws Exception {
        Path invalidParent = tempDir.resolve("flush-not-a-directory-" + mode);
        Files.writeString(invalidParent, "file");
        StorageBackend<String, String> storage = open(mode, invalidParent.resolve("store"), STRING_MAP, 60_000);
        putUnlessRejected(mode, storage);

        try {
            assertDoesNotThrow(storage::flush);
        } finally {
            close(storage);
        }
    }

    /** The file cannot be replaced (its {@code .tmp} sibling is a directory): the checkpoint throws, then retries. */
    @ParameterizedTest
    @EnumSource(StorageMode.class)
    void checkpointReportsAFailedWriteAfterLoad(StorageMode mode) throws IOException {
        Path base = tempDir.resolve("blocked-" + mode);
        StorageBackend<String, String> storage = open(mode, base, STRING_MAP, 60_000);
        storage.load();
        Path blocker = base.resolve("store.json.tmp");
        try {
            storage.put("key", "value");
            Files.createDirectories(blocker.resolve("child"));

            assertThrows(StorageException.class, storage::checkpoint);
            assertEquals("value", storage.get("key").orElseThrow(), "a failed checkpoint changes no entries");

            Files.delete(blocker.resolve("child"));
            Files.delete(blocker);
            storage.checkpoint();
        } finally {
            close(storage);
        }
        StorageBackend<String, String> restarted = open(mode, base, STRING_MAP, 60_000);
        restarted.load();
        assertEquals("value", restarted.get("key").orElseThrow());
        close(restarted);
    }

    @Test
    void hybridCheckpointDoesNotClearDirtyMutationMadeDuringPersistence() throws Exception {
        Path base = tempDir.resolve("hybrid-race");
        CountDownLatch serializingOldValue = new CountDownLatch(1);
        CountDownLatch continueSerialization = new CountDownLatch(1);
        TypeReference<Map<String, BlockingValue>> type = new TypeReference<>() {};
        HybridStorage<String, BlockingValue> storage = new HybridStorage<>(base.resolve("store.json"), type, 250);
        storage.put("key", new BlockingValue("old", serializingOldValue, continueSerialization));

        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<?> checkpoint = executor.submit(storage::checkpoint);
            assertTrue(serializingOldValue.await(5, TimeUnit.SECONDS));
            storage.put("key", new BlockingValue("new", null, null));
            continueSerialization.countDown();
            checkpoint.get(5, TimeUnit.SECONDS);
        }

        Thread.sleep(500);
        HybridStorage<String, BlockingValue> restarted = new HybridStorage<>(base.resolve("store.json"), type, 60_000);
        restarted.load();
        assertEquals("new", restarted.get("key").orElseThrow().getValue());
        restarted.shutdown();
        storage.shutdown();
    }

    /** A checkpoint with nothing new since the last one leaves the snapshot and the empty log as they are. */
    @Test
    void walCheckpointWithNothingNewWritesNothing() throws IOException {
        Path base = tempDir.resolve("wal-idle");
        WalStorage<String, String> storage = new WalStorage<>(base.resolve("store.json"), base.resolve("store.wal"),
                STRING_MAP, 60_000, WalDialect.AWS_CBOR);
        storage.load();
        try {
            storage.put("key", "value");
            storage.checkpoint();
            assertArrayEquals(WalFormat.header(), Files.readAllBytes(base.resolve("store.wal")),
                    "the checkpoint empties the log");
            assertTrue(Files.readString(base.resolve("store.json")).contains("value"));
            // A marker only a rewrite would replace.
            String marker = "{ \"marker\" : \"untouched\" }";
            Files.writeString(base.resolve("store.json"), marker);

            storage.checkpoint();

            assertEquals(marker, Files.readString(base.resolve("store.json")));
            assertArrayEquals(WalFormat.header(), Files.readAllBytes(base.resolve("store.wal")));
        } finally {
            storage.shutdown();
        }
    }

    /**
     * After a write whose rollback failed the log may hold a record no caller saw succeed, so no checkpoint can
     * vouch for it: the checkpoint throws, and leaves the log for recovery.
     */
    @Test
    void walCheckpointAfterAnUncertainWriteThrowsAndLeavesTheLog() throws IOException {
        Path base = tempDir.resolve("wal-uncertain");
        AtomicBoolean failSync = new AtomicBoolean();
        WalStorage<String, String> storage = new WalStorage<>(base.resolve("store.json"), base.resolve("store.wal"),
                STRING_MAP, Long.MAX_VALUE, WalDialect.AWS_CBOR, channel -> {
                    if (failSync.get()) {
                        throw new IOException("synthetic disk failure during sync and rollback");
                    }
                    channel.force(true);
                });
        storage.load();
        try {
            storage.put("keep", "old");
            byte[] committedLog = Files.readAllBytes(base.resolve("store.wal"));
            failSync.set(true);
            assertThrows(UncheckedIOException.class, () -> storage.apply(StorageBatch.puts(Map.of("keep", "new"))));

            StorageException failure = assertThrows(StorageException.class, storage::checkpoint);
            assertTrue(failure.getMessage().contains("recovery"), failure.getMessage());
            assertArrayEquals(committedLog, Files.readAllBytes(base.resolve("store.wal")));
            assertTrue(Files.notExists(base.resolve("store.json")));
        } finally {
            storage.shutdown();
        }
    }

    @Test
    void inMemoryCheckpointIsANoOp() {
        InMemoryStorage<String, String> storage = new InMemoryStorage<>();
        storage.put("key", "value");

        assertDoesNotThrow(storage::checkpoint);
        assertEquals("value", storage.get("key").orElseThrow());
    }

    @Test
    void aScopedStoreCheckpointsItsBackendAndPassesTheFailureOn() throws IOException {
        Path invalidParent = tempDir.resolve("scoped-not-a-directory");
        Files.writeString(invalidParent, "file");
        ScopedStorageBackend<String> scoped = new ScopedStorageBackend<>(
                new PersistentStorage<>(invalidParent.resolve("store.json"), STRING_MAP), GcpProjectKeys.INSTANCE,
                ScopeSupplier.fixed("p"), "p");
        assertThrows(StorageException.class, () -> scoped.put("key", "value"));

        StorageException failure = assertThrows(StorageException.class, scoped::checkpoint);
        assertSame(StorageException.class, failure.getClass());

        Path base = tempDir.resolve("scoped");
        ScopedStorageBackend<String> working = new ScopedStorageBackend<>(
                new PersistentStorage<>(base.resolve("store.json"), STRING_MAP), GcpProjectKeys.INSTANCE,
                ScopeSupplier.fixed("p"), "p");
        working.put("key", "value");
        working.checkpoint();
        assertEquals(Map.of("p/key", "value"), readFile(base.resolve("store.json")));
    }

    /**
     * Writes one entry to a store whose directory cannot be created: a {@code persistent} store commits the write to
     * its file first, so the write is rejected and nothing is kept; a {@code hybrid} store keeps it for later.
     */
    private static void putUnlessRejected(StorageMode mode, StorageBackend<String, String> storage) {
        if (mode == StorageMode.PERSISTENT) {
            assertThrows(StorageException.class, () -> storage.put("key", "value"));
            assertTrue(storage.get("key").isEmpty());
        } else {
            storage.put("key", "value");
        }
    }

    private static Map<String, String> readFile(Path file) {
        PersistentStorage<String, String> reader = new PersistentStorage<>(file, STRING_MAP);
        reader.load();
        Map<String, String> contents = new HashMap<>();
        for (String key : reader.keys()) {
            contents.put(key, reader.get(key).orElseThrow());
        }
        return contents;
    }

    private static <V> StorageBackend<String, V> open(StorageMode mode, Path base,
            TypeReference<Map<String, V>> type, long intervalMs) {
        return switch (mode) {
            case PERSISTENT -> new PersistentStorage<>(base.resolve("store.json"), type);
            case HYBRID -> new HybridStorage<>(base.resolve("store.json"), type, intervalMs);
            case WAL -> new WalStorage<>(base.resolve("store.json"), base.resolve("store.wal"), type, intervalMs,
                    WalDialect.AWS_CBOR);
        };
    }

    private static void close(StorageBackend<?, ?> storage) {
        if (storage instanceof HybridStorage<?, ?> hybrid) {
            hybrid.shutdown();
        } else if (storage instanceof WalStorage<?, ?> wal) {
            wal.shutdown();
        }
    }

    private enum StorageMode {
        PERSISTENT,
        HYBRID,
        WAL
    }

    public static final class BlockingValue {
        private String value;
        private transient CountDownLatch entered;
        private transient CountDownLatch release;

        public BlockingValue() {}

        BlockingValue(String value, CountDownLatch entered, CountDownLatch release) {
            this.value = value;
            this.entered = entered;
            this.release = release;
        }

        public String getValue() {
            if (entered != null) {
                entered.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) {
                        throw new AssertionError("timed out waiting to continue serialization");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }
            }
            return value;
        }

        public void setValue(String value) {
            this.value = value;
        }
    }
}
