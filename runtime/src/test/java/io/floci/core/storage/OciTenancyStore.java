package io.floci.core.storage;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static io.floci.core.storage.OciTenancyKeys.regionalPartition;
import static io.floci.core.storage.OciTenancyKeys.tenancyOf;

/**
 * floci-oci's tenancy store rebuilt as an emulator subclass of {@link ScopedStorageBackend}, with what only floci-oci
 * has, each floci-oci's code on core's operations: the startup move of keys from before region partitioning, and the
 * lookups across partitions that a request without a signature, or a worker, makes.
 */
final class OciTenancyStore<V> extends ScopedStorageBackend<V> {

    /** An entry of a regional store and the tenancy whose partition holds it. */
    record Owned<V>(String tenancyId, V value) {
    }

    OciTenancyStore(StorageBackend<String, V> delegate, ScopeSupplier partition, String defaultPartition) {
        super(delegate, OciTenancyKeys.INSTANCE, partition, defaultPartition);
    }

    /**
     * Moves entries written before region partitioning into {@code <tenancy>:<region>/<key>}: {@code <tenancy>/<key>}
     * keeps its tenancy, and a bare key goes to {@code defaultTenancyId}. Returns the number of entries moved.
     */
    int migrateToRegion(String defaultTenancyId, String region) {
        Map<String, V> moves = new LinkedHashMap<>();
        List<String> oldKeys = new ArrayList<>();
        for (String rawKey : delegate().keys()) {
            int slash = rawKey.indexOf('/');
            String head = slash < 0 ? rawKey : rawKey.substring(0, slash);
            String target;
            if (!head.startsWith("ocid1.tenancy.")) {
                target = regionalPartition(defaultTenancyId, region) + "/" + rawKey;
            } else if (slash > 0 && !head.contains(":")) {
                target = regionalPartition(head, region) + rawKey.substring(slash);
            } else {
                continue;
            }
            Optional<V> value = delegate().get(rawKey);
            if (value.isPresent()) {
                moves.put(target, value.get());
                oldKeys.add(rawKey);
            }
        }
        if (!moves.isEmpty()) {
            delegate().apply(StorageBatch.of(moves, oldKeys));
        }
        return moves.size();
    }

    Optional<V> findInTenancy(String tenancyId, String key) {
        for (String partition : scopes()) {
            if (tenancyOf(partition).equals(tenancyId)) {
                Optional<V> found = getIn(partition, key);
                if (found.isPresent()) {
                    return found;
                }
            }
        }
        return Optional.empty();
    }

    Optional<Owned<V>> findInRegion(String region, String key) {
        for (String partition : scopes()) {
            String tenancyId = tenancyOf(partition);
            if (partition.equals(regionalPartition(tenancyId, region))) {
                Optional<V> value = getIn(partition, key);
                if (value.isPresent()) {
                    return Optional.of(new Owned<>(tenancyId, value.get()));
                }
            }
        }
        return Optional.empty();
    }

    Map<String, Map<String, V>> entriesByPartition() {
        Map<String, Map<String, V>> result = new LinkedHashMap<>();
        for (String partition : scopes()) {
            Map<String, V> entries = new LinkedHashMap<>();
            for (String key : keysIn(partition)) {
                getIn(partition, key).ifPresent(value -> entries.put(key, value));
            }
            result.put(partition, entries);
        }
        return result;
    }
}
