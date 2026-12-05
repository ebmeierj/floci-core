package io.floci.core.storage;

import java.util.Optional;
import java.util.Set;

/**
 * floci-aws's Region keys inside an account, reproduced as a {@link ScopeKeyCodec}: {@code <region>/<key>}. A stored
 * key starts with a Region when the label before its first slash is one a partition knows (floci-aws asks
 * {@code RegionResolver.isKnownRegion}; this test codec knows a fixed list); any other key is regionless.
 */
final class AwsRegionKeys implements ScopeKeyCodec {

    static final AwsRegionKeys INSTANCE = new AwsRegionKeys();

    private static final Set<String> KNOWN = Set.of("us-east-1", "us-east-2", "us-west-1", "us-west-2", "eu-west-1",
            "eu-west-2", "eu-central-1", "ap-southeast-1", "ap-northeast-1", "sa-east-1");

    private AwsRegionKeys() {
    }

    @Override
    public String prefix(String region) {
        return region + "/";
    }

    @Override
    public Optional<String> scopeOf(String storedKey) {
        int slash = storedKey.indexOf('/');
        return slash > 0 && KNOWN.contains(storedKey.substring(0, slash))
                ? Optional.of(storedKey.substring(0, slash)) : Optional.empty();
    }
}
