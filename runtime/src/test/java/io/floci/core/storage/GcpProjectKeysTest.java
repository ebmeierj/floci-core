package io.floci.core.storage;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * floci-gcp's {@code ProjectAwareStorageBackendTest} on core: a {@link ScopedStorageBackend} with
 * {@link GcpProjectKeys} stores {@code <project>/<key>}, falls back to the default project outside a request, keeps
 * projects apart, and moves nothing.
 */
class GcpProjectKeysTest {

    private final AtomicReference<String> requestProject = new AtomicReference<>();
    private InMemoryStorage<String, String> delegate;
    private ScopedStorageBackend<String> backend;

    @BeforeEach
    void setUp() {
        delegate = new InMemoryStorage<>();
        backend = new ScopedStorageBackend<>(delegate, GcpProjectKeys.INSTANCE,
                ScopeSupplier.orElse(requestProject::get, "default-project"), "default-project");
    }

    private void withProject(String projectId) {
        requestProject.set(projectId);
    }

    @Test
    void explicitViewClearCannotEraseAnotherProject() {
        backend.putIn("first", "same", "one");
        backend.putIn("second", "same", "two");
        StorageBackend<String, String> first = backend.in("first");
        assertEquals(List.of("one"), first.scan(k -> true));
        first.clear();
        assertTrue(first.keys().isEmpty());
        assertEquals(Optional.of("two"), backend.getIn("second", "same"));
    }

    @Test
    void theViewOfAProjectWritesAndBatchesInThatProjectOnly() {
        withProject("proj-a");
        StorageBackend<String, String> other = backend.in("proj-b");
        other.put("topics/t1", "b");
        other.apply(StorageBatch.of(Map.of("topics/t2", "b2"), List.of("topics/t1")));

        assertEquals(Set.of("proj-b/topics/t2"), delegate.keys());
        assertEquals(Optional.of("b2"), other.get("topics/t2"));
        assertTrue(backend.keys().isEmpty());
    }

    @Test
    void putPrefixesKeyWithProject() {
        withProject("proj-a");
        backend.put("topics/t1", "value");
        assertEquals(Optional.of("value"), delegate.get("proj-a/topics/t1"));
    }

    @Test
    void getResolvesWithProjectPrefix() {
        delegate.put("proj-a/topics/t1", "value");
        withProject("proj-a");
        assertEquals(Optional.of("value"), backend.get("topics/t1"));
    }

    @Test
    void getMissingReturnsEmpty() {
        withProject("proj-a");
        assertEquals(Optional.empty(), backend.get("topics/missing"));
    }

    @Test
    void aMissNeverReadsAnUnprefixedKey() {
        delegate.put("topics/t1", "unscoped");
        withProject("proj-a");
        assertEquals(Optional.empty(), backend.get("topics/t1"));
        assertEquals(Set.of("topics/t1"), delegate.keys());
    }

    @Test
    void deleteRemovesPrefixedKey() {
        delegate.put("proj-a/topics/t1", "value");
        withProject("proj-a");
        backend.delete("topics/t1");
        assertEquals(Optional.empty(), delegate.get("proj-a/topics/t1"));
    }

    @Test
    void applyPrefixesBothHalvesWithTheProject() {
        delegate.put("proj-a/topics/old", "old");
        delegate.put("proj-b/topics/old", "other");
        withProject("proj-a");
        backend.apply(StorageBatch.of(Map.of("topics/new", "new"), List.of("topics/old")));
        assertEquals(Set.of("proj-a/topics/new", "proj-b/topics/old"), delegate.keys());
    }

    @Test
    void scanFiltersToCurrentProject() {
        delegate.put("proj-a/topics/t1", "v1");
        delegate.put("proj-a/topics/t2", "v2");
        delegate.put("proj-b/topics/t3", "v3");
        withProject("proj-a");

        List<String> results = backend.scan(k -> k.startsWith("topics/"));
        assertEquals(2, results.size());
        assertTrue(results.containsAll(List.of("v1", "v2")));
    }

    @Test
    void scanPredicateReceivesUnprefixedKey() {
        delegate.put("proj-a/topics/t1", "v1");
        delegate.put("proj-a/subs/s1", "v2");
        withProject("proj-a");

        assertEquals(List.of("v1"), backend.scan(k -> k.startsWith("topics/")));
    }

    @Test
    void keysReturnsUnprefixedKeysForCurrentProject() {
        delegate.put("proj-a/topics/t1", "v1");
        delegate.put("proj-a/topics/t2", "v2");
        delegate.put("proj-b/topics/t3", "v3");
        withProject("proj-a");

        assertEquals(Set.of("topics/t1", "topics/t2"), backend.keys());
    }

    @Test
    void fallsBackToDefaultProjectWhenProjectIdIsNull() {
        withProject(null);
        backend.put("topics/t1", "value");
        assertEquals(Optional.of("value"), delegate.get("default-project/topics/t1"));
    }

    @Test
    void getInIgnoresTheRequestProject() {
        delegate.put("proj-x/topics/t1", "value");
        withProject("proj-a");
        assertEquals(Optional.of("value"), backend.getIn("proj-x", "topics/t1"));
    }

    @Test
    void putInIgnoresTheRequestProject() {
        withProject("proj-a");
        backend.putIn("proj-x", "topics/t1", "v");
        assertEquals(Optional.of("v"), delegate.get("proj-x/topics/t1"));
    }

    @Test
    void deleteInIgnoresTheRequestProject() {
        delegate.put("proj-x/topics/t1", "v");
        backend.deleteIn("proj-x", "topics/t1");
        assertEquals(Optional.empty(), delegate.get("proj-x/topics/t1"));
    }

    @Test
    void scanInIsScopedToTheGivenProject() {
        delegate.put("proj-x/topics/t1", "v1");
        delegate.put("proj-y/topics/t2", "v2");
        assertEquals(List.of("v1"), backend.scanIn("proj-x", k -> true));
    }

    @Test
    void keysInIsScopedToTheGivenProject() {
        delegate.put("proj-x/topics/t1", "v1");
        delegate.put("proj-x/topics/t2", "v2");
        delegate.put("proj-y/topics/t3", "v3");
        assertEquals(Set.of("topics/t1", "topics/t2"), backend.keysIn("proj-x"));
    }

    /** floci-gcp's {@code scanAllProjects}. */
    @Test
    void scanEveryScopePreservesValuesWithSameLogicalKeyAcrossProjects() {
        delegate.put("proj-a/instances/pg-main", "a");
        delegate.put("proj-b/instances/pg-main", "b");
        delegate.put("proj-b/topics/t1", "topic");

        List<String> all = backend.scanEveryScope(k -> k.startsWith("instances/"));

        assertEquals(2, all.size());
        assertTrue(all.containsAll(List.of("a", "b")));
        assertEquals(Set.of("proj-a", "proj-b"), backend.scopes());
    }

    @Test
    void scanEveryScopeSkipsKeysWithoutSlash() {
        delegate.put("badkey", "v");

        assertTrue(backend.scanEveryScope(k -> true).isEmpty());
        assertTrue(backend.entriesInEveryScope(k -> true).isEmpty());
        assertTrue(backend.scopes().isEmpty());
    }
}
