package io.floci.core.storage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tools.jackson.core.type.TypeReference;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link StorageBackend#apply} as every backend implements it. */
class StorageBackendApplyContractTest {

    private static final TypeReference<Map<String, Integer>> TYPE = new TypeReference<>() {};

    /** A backend under test. */
    enum Kind {
        MEMORY(false, true), PERSISTENT(true, true), HYBRID(true, true), WAL(true, true);

        final boolean persistent;
        final boolean combinedBatches;

        Kind(boolean persistent, boolean combinedBatches) {
            this.persistent = persistent;
            this.combinedBatches = combinedBatches;
        }
    }

    @TempDir
    Path directory;

    private final List<StorageBackend<String, Integer>> opened = new ArrayList<>();

    @AfterEach
    void close() {
        opened.forEach(StorageBackendApplyContractTest::shutdown);
    }

    @ParameterizedTest
    @EnumSource(Kind.class)
    void putsAndDeletesAreVisibleTogether(Kind kind) {
        StorageBackend<String, Integer> store = open(kind);
        store.apply(StorageBatch.puts(Map.of("a", 1, "b", 2, "c", 3)));
        if (kind.combinedBatches) {
            store.apply(StorageBatch.of(Map.of("d", 4, "a", 10), Set.of("b", "c")));
            assertEquals(Map.of("a", 10, "d", 4), contents(store));
        } else {
            // The WAL has no record holding both halves, so the batch is refused before anything changes.
            assertThrows(UnsupportedOperationException.class,
                    () -> store.apply(StorageBatch.of(Map.of("d", 4), Set.of("b"))));
            assertEquals(Map.of("a", 1, "b", 2, "c", 3), contents(store));
        }
    }

    @ParameterizedTest
    @EnumSource(Kind.class)
    void deletesRunBeforePuts(Kind kind) {
        StorageBackend<String, Integer> store = open(kind);
        store.apply(StorageBatch.puts(Map.of("a", 1)));
        if (kind.combinedBatches) {
            store.apply(StorageBatch.of(Map.of("a", 2), Set.of("a")));
            assertEquals(Map.of("a", 2), contents(store));
        } else {
            assertThrows(UnsupportedOperationException.class,
                    () -> store.apply(StorageBatch.of(Map.of("a", 2), Set.of("a"))));
            assertEquals(Map.of("a", 1), contents(store));
        }
    }

    @ParameterizedTest
    @EnumSource(Kind.class)
    void anEmptyBatchChangesNothing(Kind kind) throws Exception {
        StorageBackend<String, Integer> store = open(kind);
        store.apply(StorageBatch.puts(Map.of("a", 1)));
        Map<Path, byte[]> files = files();

        store.apply(StorageBatch.of(Map.of(), Set.of()));
        store.apply(StorageBatch.puts(Map.of()));
        store.apply(StorageBatch.deletes(Set.of()));

        assertEquals(Map.of("a", 1), contents(store));
        Map<Path, byte[]> after = files();
        assertEquals(files.keySet(), after.keySet());
        files.forEach((file, bytes) -> assertArrayEquals(bytes, after.get(file), file.toString()));
    }

    @ParameterizedTest
    @EnumSource(Kind.class)
    void aReloadSeesWhatApplyCommitted(Kind kind) {
        StorageBackend<String, Integer> store = open(kind);
        store.apply(StorageBatch.puts(Map.of("a", 1, "b", 2, "c", 3)));
        store.apply(StorageBatch.deletes(Set.of("b")));
        if (kind.combinedBatches) {
            store.apply(StorageBatch.of(Map.of("d", 4), Set.of("c")));
        }
        Map<String, Integer> expected = kind.combinedBatches ? Map.of("a", 1, "d", 4) : Map.of("a", 1, "c", 3);
        assertEquals(expected, contents(store));
        if (!kind.persistent) {
            return;
        }
        if (kind == Kind.HYBRID) {
            // Hybrid keeps its asynchronous durability: the batch reaches disk on the next flush.
            store.flush();
        }
        // Persistent and WAL commit before apply returns, so a reader of the files needs no flush.
        assertEquals(expected, reopenedContents(kind));
    }

    @Test
    void theBatchCopiesItsHalvesAndRejectsNulls() {
        Map<String, Integer> puts = new HashMap<>(Map.of("a", 1));
        Set<String> deletes = new HashSet<>(Set.of("b"));
        StorageBatch<String, Integer> batch = StorageBatch.of(puts, deletes);
        puts.put("c", 3);
        deletes.add("d");

        assertEquals(Map.of("a", 1), batch.puts());
        assertEquals(Set.of("b"), batch.deletes());
        assertThrows(UnsupportedOperationException.class, () -> batch.puts().put("e", 5));
        assertThrows(UnsupportedOperationException.class, () -> batch.deletes().add("e"));
        LinkedHashMap<String, Integer> ordered = new LinkedHashMap<>();
        for (int i = 20; i > 0; i--) {
            ordered.put("k" + i, i);
        }
        assertEquals(List.copyOf(ordered.keySet()), List.copyOf(StorageBatch.puts(ordered).puts().keySet()));
        List<String> deleteOrder = List.of("z", "a", "m", "b");
        assertEquals(deleteOrder, List.copyOf(StorageBatch.<String, Integer>deletes(deleteOrder).deletes()));
        assertFalse(batch.isEmpty());
        assertTrue(StorageBatch.<String, Integer>deletes(List.of()).isEmpty());
        assertEquals(Set.of("x"), StorageBatch.<String, Integer>deletes(List.of("x", "x")).deletes());
        HashMap<String, Integer> withNull = new HashMap<>();
        withNull.put("a", null);
        assertThrows(NullPointerException.class, () -> StorageBatch.puts(withNull));
        assertThrows(NullPointerException.class, () -> StorageBatch.of(null, Set.of()));
        assertThrows(NullPointerException.class, () -> StorageBatch.of(Map.of(), null));
        HashSet<String> nullKey = new HashSet<>();
        nullKey.add(null);
        assertThrows(NullPointerException.class, () -> StorageBatch.<String, Integer>deletes(nullKey));
    }

    @Test
    void aBackendWithoutBatchesRefusesThem() {
        StorageBackend<String, Integer> plain = new StorageBackend<>() {
            @Override public void put(String key, Integer value) { }
            @Override public Optional<Integer> get(String key) { return Optional.empty(); }
            @Override public void delete(String key) { }
            @Override public List<Integer> scan(Predicate<String> keyFilter) { return new ArrayList<>(); }
            @Override public Set<String> keys() { return Set.of(); }
            @Override public void flush() { }
            @Override public void load() { }
            @Override public void clear() { }
        };

        assertEquals("Atomic batches are not supported by this backend", assertThrows(
                UnsupportedOperationException.class, () -> plain.apply(StorageBatch.puts(Map.of("a", 1)))).getMessage());
        assertEquals("Atomic deletions are not supported by this backend", assertThrows(
                UnsupportedOperationException.class, () -> plain.apply(StorageBatch.deletes(Set.of("a")))).getMessage());
    }

    private StorageBackend<String, Integer> open(Kind kind) {
        StorageBackend<String, Integer> raw = raw(kind);
        raw.load();
        opened.add(raw);
        return raw;
    }

    private StorageBackend<String, Integer> raw(Kind kind) {
        Path json = directory.resolve("data.json");
        return switch (kind) {
            case MEMORY -> new InMemoryStorage<>();
            case PERSISTENT -> new PersistentStorage<>(json, TYPE);
            case HYBRID -> new HybridStorage<>(json, TYPE, Long.MAX_VALUE);
            case WAL -> new WalStorage<>(json, directory.resolve("data.wal"), TYPE, Long.MAX_VALUE,
                    WalDialect.AWS_CBOR);
        };
    }

    /**
     * The contents the files hold, read without writing to them: the WAL's snapshot with its log replayed, or
     * the JSON file the others write.
     */
    private Map<String, Integer> reopenedContents(Kind kind) {
        Path json = directory.resolve("data.json");
        if (kind == Kind.WAL) {
            return WalStorage.readContents(json, directory.resolve("data.wal"), TYPE, WalDialect.AWS_CBOR);
        }
        PersistentStorage<String, Integer> reader = new PersistentStorage<>(json, TYPE);
        reader.load();
        return contents(reader);
    }

    private static Map<String, Integer> contents(StorageBackend<String, Integer> store) {
        Map<String, Integer> contents = new HashMap<>();
        for (String key : store.keys()) {
            store.get(key).ifPresent(value -> contents.put(key, value));
        }
        return contents;
    }

    private Map<Path, byte[]> files() throws Exception {
        Map<Path, byte[]> files = new HashMap<>();
        try (Stream<Path> paths = Files.list(directory)) {
            for (Path file : paths.toList()) {
                files.put(file.getFileName(), Files.readAllBytes(file));
            }
        }
        return files;
    }

    private static void shutdown(StorageBackend<String, Integer> store) {
        if (store instanceof WalStorage<String, Integer> wal) {
            wal.shutdown();
        } else if (store instanceof HybridStorage<String, Integer> hybrid) {
            hybrid.shutdown();
        }
    }
}
