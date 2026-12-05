package io.floci.core.storage;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static io.floci.core.storage.OciTenancyKeys.regionalPartition;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * floci-oci's {@code TenancyAwareStorageBackendTest} on core: a {@link ScopedStorageBackend} with
 * {@link OciTenancyKeys}, whose scope is a tenancy or a {@code <tenancy>:<region>} partition, keeps partitions apart;
 * floci-oci's own startup move and cross-partition lookups ({@link OciTenancyStore}) sit on core unchanged.
 */
class OciTenancyKeysTest {

    private static final String TENANCY = "ocid1.tenancy.oc1..t";
    private static final String ASHBURN = regionalPartition(TENANCY, "us-ashburn-1");

    private static OciTenancyStore<String> store(StorageBackend<String, String> raw, ScopeSupplier partition) {
        return new OciTenancyStore<>(raw, partition, ASHBURN);
    }

    @Test
    void partitionsKeepRegionsApart() {
        AtomicReference<String> region = new AtomicReference<>("us-ashburn-1");
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        OciTenancyStore<String> store = store(raw, () -> TENANCY + ":" + region.get());

        store.put("q1", "ashburn");
        region.set("us-phoenix-1");
        store.put("q2", "phoenix");

        assertTrue(store.get("q1").isEmpty());
        assertEquals(List.of("phoenix"), store.scan(k -> true));
        region.set("us-ashburn-1");
        assertEquals("ashburn", store.get("q1").orElseThrow());
        assertEquals(Set.of(TENANCY + ":us-ashburn-1/q1", TENANCY + ":us-phoenix-1/q2"), raw.keys());
    }

    @Test
    void aGlobalStoreKeysByTheTenancyAlone() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        OciTenancyStore<String> store = new OciTenancyStore<>(raw, ScopeSupplier.fixed(TENANCY), TENANCY);

        store.put("compartment", "value");

        assertEquals(Set.of(TENANCY + "/compartment"), raw.keys());
        assertEquals(Set.of(TENANCY), store.scopes());
    }

    @Test
    void aMissMovesABareKeyIntoTheCurrentPartition() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put("bucket/object", "pre-tenancy");
        OciTenancyStore<String> store = store(raw, ScopeSupplier.fixed(ASHBURN));

        assertEquals("pre-tenancy", store.get("bucket/object").orElseThrow());

        assertEquals(Set.of(ASHBURN + "/bucket/object"), raw.keys());
    }

    @Test
    void legacyTenancyKeysMoveIntoTheGivenRegion() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put(TENANCY + "/q1", "legacy");
        raw.put(TENANCY + ":us-phoenix-1/q2", "already regional");
        OciTenancyStore<String> store = store(raw, ScopeSupplier.fixed(ASHBURN));

        assertEquals(1, store.migrateToRegion(TENANCY, "us-ashburn-1"));

        assertEquals("legacy", store.get("q1").orElseThrow());
        assertTrue(raw.get(TENANCY + "/q1").isEmpty());
        assertEquals("already regional", raw.get(TENANCY + ":us-phoenix-1/q2").orElseThrow());
        assertEquals(0, store.migrateToRegion(TENANCY, "us-ashburn-1"));
    }

    @Test
    void bareLegacyKeysMoveIntoTheDefaultTenancyAndRegion() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put("bucket/object", "pre-tenancy");
        AtomicReference<String> region = new AtomicReference<>("us-phoenix-1");
        OciTenancyStore<String> store = store(raw, () -> TENANCY + ":" + region.get());

        assertEquals(1, store.migrateToRegion(TENANCY, "us-ashburn-1"));

        assertTrue(store.get("bucket/object").isEmpty(), "a Phoenix read must not claim it");
        region.set("us-ashburn-1");
        assertEquals("pre-tenancy", store.get("bucket/object").orElseThrow());
    }

    @Test
    void getInAndPutInReachAnotherPartition() {
        OciTenancyStore<String> store = store(new InMemoryStorage<>(), ScopeSupplier.fixed(ASHBURN));
        String phoenix = regionalPartition(TENANCY, "us-phoenix-1");

        store.putIn(phoenix, "q1", "phoenix");

        assertTrue(store.get("q1").isEmpty());
        assertEquals("phoenix", store.getIn(phoenix, "q1").orElseThrow());
    }

    @Test
    void findInRegionLooksAcrossTenanciesButNotAcrossRegions() {
        String other = "ocid1.tenancy.oc1..other";
        OciTenancyStore<String> store = store(new InMemoryStorage<>(), ScopeSupplier.fixed(ASHBURN));
        store.putIn(other + ":us-ashburn-1", "token", "ashburn");
        store.putIn(other + ":us-phoenix-1", "elsewhere", "phoenix");

        OciTenancyStore.Owned<String> found = store.findInRegion("us-ashburn-1", "token").orElseThrow();

        assertEquals(other, found.tenancyId());
        assertEquals("ashburn", found.value());
        assertTrue(store.findInRegion("us-ashburn-1", "elsewhere").isEmpty());
    }

    @Test
    void regionOfReadsTheRegionOfARegionalPartition() {
        assertEquals(Optional.of("us-phoenix-1"), OciTenancyKeys.regionOf(regionalPartition(TENANCY, "us-phoenix-1")));
        assertTrue(OciTenancyKeys.regionOf(TENANCY).isEmpty());
        assertEquals(TENANCY, OciTenancyKeys.tenancyOf(regionalPartition(TENANCY, "us-phoenix-1")));
    }

    /** floci-oci's {@code putAllIn} and {@code deleteAllIn}: core's batch in a named scope. */
    @Test
    void batchesInAPartitionChangeOnlyThatPartition() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        OciTenancyStore<String> store = store(raw, ScopeSupplier.fixed(ASHBURN));
        String phoenix = regionalPartition(TENANCY, "us-phoenix-1");
        store.put("q1", "ashburn");

        store.applyIn(phoenix, StorageBatch.puts(Map.of("q1", "phoenix", "q2", "phoenix")));
        store.applyIn(phoenix, StorageBatch.deletes(List.of("q1")));

        assertEquals("ashburn", store.get("q1").orElseThrow());
        assertEquals(Set.of("q2"), store.keysIn(phoenix));
        assertEquals(Set.of(ASHBURN + "/q1", phoenix + "/q2"), raw.keys());
    }

    /** floci-oci's {@code scanAll}, which includes keys from before multi-tenancy. */
    @Test
    void scanEveryScopeReadsEveryPartitionAndBareKeys() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        OciTenancyStore<String> store = store(raw, ScopeSupplier.fixed(ASHBURN));
        store.put("q1", "ashburn");
        store.putIn("ocid1.tenancy.oc1..other:us-phoenix-1", "q2", "phoenix");
        raw.put("bare", "pre-tenancy");

        assertEquals(Set.of("ashburn", "phoenix", "pre-tenancy"), Set.copyOf(store.scanEveryScope(k -> true)));
        assertEquals(Set.of(ASHBURN, "ocid1.tenancy.oc1..other:us-phoenix-1"), store.scopes());
    }

    @Test
    void findInTenancyLooksAcrossRegionsButNotAcrossTenancies() {
        String other = "ocid1.tenancy.oc1..other";
        OciTenancyStore<String> store = store(new InMemoryStorage<>(), ScopeSupplier.fixed(ASHBURN));
        store.putIn(TENANCY + ":us-phoenix-1", "cluster", "phoenix");
        store.putIn(other + ":us-ashburn-1", "foreign", "other");

        assertEquals("phoenix", store.findInTenancy(TENANCY, "cluster").orElseThrow());
        assertTrue(store.findInTenancy(TENANCY, "foreign").isEmpty());
    }

    @Test
    void entriesByPartitionGroupsEntriesByPartition() {
        OciTenancyStore<String> store = store(new InMemoryStorage<>(), ScopeSupplier.fixed(ASHBURN));
        store.put("q1", "ashburn");
        store.putIn(TENANCY + ":us-phoenix-1", "q2", "phoenix");

        assertEquals(Map.of(TENANCY + ":us-ashburn-1", Map.of("q1", "ashburn"),
                        TENANCY + ":us-phoenix-1", Map.of("q2", "phoenix")),
                store.entriesByPartition());
    }
}
