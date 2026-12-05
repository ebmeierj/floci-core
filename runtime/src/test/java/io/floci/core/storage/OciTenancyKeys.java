package io.floci.core.storage;

import java.util.Optional;

/**
 * floci-oci's tenancy keys, reproduced as a {@link ScopeKeyCodec}: {@code <partition>/<key>}, where a partition is a
 * tenancy OCID in a global store and {@code <tenancy>:<region>} in a regional one (the scope supplier composes it, see
 * {@link #regionalPartition}). A stored key belongs to the partition before its first slash, when there is one past
 * the first character. A bare key from before multi-tenancy moves into the current partition on a {@code get} that
 * misses it, whatever its shape, and reads across every partition include it.
 */
final class OciTenancyKeys implements ScopeKeyCodec {

    static final OciTenancyKeys INSTANCE = new OciTenancyKeys();

    private OciTenancyKeys() {
    }

    @Override
    public String prefix(String partition) {
        return partition + "/";
    }

    @Override
    public Optional<String> scopeOf(String storedKey) {
        int slash = storedKey.indexOf('/');
        return slash > 0 ? Optional.of(storedKey.substring(0, slash)) : Optional.empty();
    }

    @Override
    public boolean migratesOnRead(String key) {
        return true;
    }

    @Override
    public boolean legacyInDefaultScope() {
        return true;
    }

    /** The partition of a regional store: {@code <tenancy>:<region>}. */
    static String regionalPartition(String tenancyId, String region) {
        return tenancyId + ":" + region;
    }

    /** The tenancy OCID a partition belongs to, for either a global or a regional store. */
    static String tenancyOf(String partition) {
        int colon = partition.indexOf(':');
        return colon < 0 ? partition : partition.substring(0, colon);
    }

    /** The region of a regional partition; empty for a global store's partition. */
    static Optional<String> regionOf(String partition) {
        int colon = partition.indexOf(':');
        return colon < 0 ? Optional.empty() : Optional.of(partition.substring(colon + 1));
    }
}
