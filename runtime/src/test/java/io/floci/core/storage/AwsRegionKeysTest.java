package io.floci.core.storage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.core.type.TypeReference;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * floci-aws's {@code RegionScopedStorageTest} on core: a {@link RegionScopedStorage} with {@link AwsRegionKeys} over
 * an account store ({@link AwsAccountStore}) keeps each Region's keys apart, reads regionless keys in the default
 * Region only, and lets no key escape its Region, over every backend.
 */
class AwsRegionKeysTest {

    private static final TypeReference<Map<String, String>> STRINGS = new TypeReference<>() {};
    private static final String DEFAULT_REGION = "us-east-1";

    @TempDir
    Path directory;

    private StorageBackend<String, String> backend;

    @AfterEach
    void shutdown() {
        if (backend instanceof HybridStorage<String, String> hybrid) {
            hybrid.shutdown();
        } else if (backend instanceof WalStorage<String, String> wal) {
            wal.shutdown();
        }
    }

    private AwsAccountStore<String> accountStore(String mode) {
        Path file = directory.resolve("records.json");
        backend = switch (mode) {
            case "memory" -> new InMemoryStorage<>();
            case "persistent" -> new PersistentStorage<>(file, STRINGS);
            case "hybrid" -> new HybridStorage<>(file, STRINGS, 3_600_000);
            case "wal" -> new WalStorage<>(directory.resolve("records-snapshot.json"), directory.resolve("records.wal"),
                    STRINGS, 3_600_000, WalDialect.AWS_CBOR);
            default -> throw new IllegalArgumentException(mode);
        };
        backend.load();
        return new AwsAccountStore<>(backend, "000000000000");
    }

    private static AwsRegionStore<String> store(AwsAccountStore<String> accounts, String region) {
        return new AwsRegionStore<>(accounts, ScopeSupplier.fixed(region), DEFAULT_REGION);
    }

    @ParameterizedTest
    @ValueSource(strings = {"memory", "persistent", "hybrid", "wal"})
    void legacyKeysAndScopedKeysCannotEscapeTheirRegion(String mode) {
        AwsAccountStore<String> legacy = accountStore(mode);
        legacy.put("existing", "legacy");
        RegionScopedStorage<String> east = store(legacy, "us-east-1");
        RegionScopedStorage<String> west = store(legacy, "us-west-2");
        assertEquals(Optional.of("legacy"), east.get("existing"));
        assertEquals(Optional.empty(), west.get("existing"));
        east.put("existing", "east");
        west.put("existing", "west");
        legacy.put("untouched", "older-record");

        assertEquals(Optional.empty(), legacy.get("existing"));
        assertEquals(Optional.of("east"), east.get("existing"));
        assertEquals(Optional.of("west"), west.get("existing"));
        assertEquals(Set.of("existing", "untouched"), east.keys());
        assertEquals(Set.of("existing"), west.keys());
        assertEquals(List.of("west"), west.scan(key -> key.equals("existing")));
        List<String> selected = west.scan(key -> true);
        selected.clear();
        assertEquals(List.of("west"), west.scan(key -> true));

        // A key naming another Region is a key of this one: it never reaches that Region's record.
        assertEquals(Optional.empty(), east.get("us-west-2/existing"));
        east.delete("us-west-2/existing");
        east.put("us-west-2/existing", "east-named-west");
        assertEquals(Optional.of("east-named-west"), east.get("us-west-2/existing"));
        assertEquals(Set.of("existing", "untouched", "us-west-2/existing"), east.keys());
        assertEquals(Optional.of("west"), west.get("existing"));
        assertEquals(Set.of("existing"), west.keys());
        east.clear();
        assertEquals(Set.of(), east.keys());
        assertEquals(Optional.of("west"), west.get("existing"));
        assertEquals(Set.of("000000000000/us-west-2/existing"), backend.keys());
    }

    @ParameterizedTest
    @ValueSource(strings = {"memory", "persistent", "hybrid", "wal"})
    void aKeyWithASlashThatIsNotARegionStaysInItsRegion(String mode) {
        AwsAccountStore<String> legacy = accountStore(mode);
        legacy.put("older/record", "legacy");
        RegionScopedStorage<String> east = store(legacy, "us-east-1");
        RegionScopedStorage<String> west = store(legacy, "us-west-2");

        west.put("sales/2024:orders", "west");
        west.put("my-cd-1/plan", "west-plan");

        assertEquals(Optional.of("west"), west.get("sales/2024:orders"));
        assertEquals(Optional.of("west-plan"), west.get("my-cd-1/plan"));
        assertEquals(Optional.empty(), east.get("sales/2024:orders"));
        assertEquals(Set.of("sales/2024:orders", "my-cd-1/plan"), west.keys());
        assertEquals(Optional.of("legacy"), east.get("older/record"));
        assertEquals(Set.of("older/record"), east.keys());
        assertEquals(Optional.empty(), west.get("older/record"));

        west.put("eu-west-1/plan", "west-named-eu");
        east.put("us-east-1/plan", "east-named-east");
        assertEquals(Optional.of("west-named-eu"), west.get("eu-west-1/plan"));
        assertEquals(Optional.of("east-named-east"), east.get("us-east-1/plan"));
        assertEquals(Optional.empty(), east.get("eu-west-1/plan"));
        assertEquals(Optional.empty(), west.get("us-east-1/plan"));
        assertEquals(Set.of("sales/2024:orders", "my-cd-1/plan", "eu-west-1/plan"), west.keys());
        assertEquals(Set.of("older/record", "us-east-1/plan"), east.keys());
        east.delete("us-east-1/plan");
        assertEquals(Optional.empty(), east.get("us-east-1/plan"));
        assertEquals(Optional.of("legacy"), east.get("older/record"));
        assertEquals(Set.of("000000000000/older/record", "000000000000/us-west-2/sales/2024:orders",
                "000000000000/us-west-2/my-cd-1/plan", "000000000000/us-west-2/eu-west-1/plan"), backend.keys());
    }

    @ParameterizedTest
    @ValueSource(strings = {"memory", "persistent", "hybrid", "wal"})
    void matchingDeletionsStayInTheirRegion(String mode) {
        AwsAccountStore<String> legacy = accountStore(mode);
        legacy.put("older", "db");
        AwsRegionStore<String> east = store(legacy, "us-east-1");
        AwsRegionStore<String> west = store(legacy, "us-west-2");
        east.put("a", "db");
        east.put("kept", "other");
        west.put("a", "db");

        west.deleteMatchingAtomically(key -> true, "db"::equals);

        assertEquals(Set.of(), west.keys());
        assertEquals(Set.of("a", "kept", "older"), east.keys());

        east.deleteMatchingAtomically(key -> true, "db"::equals);

        assertEquals(Set.of("kept"), east.keys());
        assertEquals(Set.of("us-east-1/kept"), legacy.keys());
    }

    /** A batch in a Region is one batch of the store, and in the default Region it drops regionless copies too. */
    @ParameterizedTest
    @ValueSource(strings = {"memory", "persistent", "hybrid", "wal"})
    void aBatchStaysInItsRegionAndDropsRegionlessCopiesInTheDefaultRegion(String mode) {
        AwsAccountStore<String> legacy = accountStore(mode);
        legacy.put("older", "regionless");
        legacy.put("gone", "regionless");
        RegionScopedStorage<String> east = store(legacy, "us-east-1");
        RegionScopedStorage<String> west = store(legacy, "us-west-2");

        west.apply(StorageBatch.of(Map.of("older", "west"), List.of("gone")));
        assertEquals(Set.of("000000000000/older", "000000000000/gone", "000000000000/us-west-2/older"),
                backend.keys());

        east.apply(StorageBatch.of(Map.of("older", "east"), List.of("gone")));
        assertEquals(Set.of("000000000000/us-east-1/older", "000000000000/us-west-2/older"), backend.keys());
        assertEquals(Optional.of("east"), east.get("older"));
        assertEquals(Optional.of("west"), west.get("older"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"memory", "persistent", "hybrid", "wal"})
    void aScanOfEveryRegionGivesEachValueTheRegionHoldingIt(String mode) {
        AwsAccountStore<String> legacy = accountStore(mode);
        legacy.put("older", "regionless");
        legacy.putIn("111111111111", "us-west-2/app", "another-account");
        store(legacy, "us-west-2").put("app", "west");
        store(legacy, "eu-west-1").put("app", "eu");
        store(legacy, "eu-west-1").put("my-cd-1/plan", "eu-plan");

        assertEquals(Set.of(
                new ScopedEntry<>("us-east-1", "older", "regionless"),
                new ScopedEntry<>("us-west-2", "app", "west"),
                new ScopedEntry<>("eu-west-1", "app", "eu"),
                new ScopedEntry<>("eu-west-1", "my-cd-1/plan", "eu-plan")),
                Set.copyOf(store(legacy, "us-west-2").entriesInEveryRegion()));
    }

    @Test
    void aReadInAnAccountAndRegionFindsItsKeyInPlace() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        AwsRegionStore<String> east = store(new AwsAccountStore<>(raw, "000000000000"), "us-east-1");
        raw.put("111111111111/us-west-2/app", "west");
        raw.put("111111111111/older", "regionless");
        raw.put("oldest", "before-accounts");

        assertEquals(Optional.of("west"), east.readInAccount("111111111111", "us-west-2", "app"));
        assertEquals(Optional.empty(), east.readInAccount("111111111111", "us-east-1", "app"));
        assertEquals(Optional.empty(), east.readInAccount("222222222222", "us-west-2", "app"));
        assertEquals(Optional.of("regionless"), east.readInAccount("111111111111", "us-east-1", "older"));
        assertEquals(Optional.empty(), east.readInAccount("111111111111", "us-west-2", "older"));
        assertEquals(Optional.of("before-accounts"), east.readInAccount("000000000000", "us-east-1", "oldest"));
        assertEquals(Optional.empty(), east.readInAccount("111111111111", "us-east-1", "oldest"));
        assertEquals(Set.of("111111111111/us-west-2/app", "111111111111/older", "oldest"), raw.keys());
    }
}
