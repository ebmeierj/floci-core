package io.floci.core.storage;

import java.util.Optional;

/**
 * floci-gcp's project keys, reproduced as a {@link ScopeKeyCodec}: {@code <project>/<key>}. Every stored key with a
 * slash belongs to the project before it; floci-gcp has no keys from before projects, so nothing migrates, and reads
 * across every project skip a key without a slash.
 */
final class GcpProjectKeys implements ScopeKeyCodec {

    static final GcpProjectKeys INSTANCE = new GcpProjectKeys();

    private GcpProjectKeys() {
    }

    @Override
    public String prefix(String project) {
        return project + "/";
    }

    @Override
    public Optional<String> scopeOf(String storedKey) {
        int slash = storedKey.indexOf('/');
        return slash >= 0 ? Optional.of(storedKey.substring(0, slash)) : Optional.empty();
    }
}
