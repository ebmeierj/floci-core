package io.floci.core.storage;

import java.util.Optional;
import java.util.function.Predicate;

/**
 * floci-aws's Region view rebuilt as an emulator subclass of {@link RegionScopedStorage} over an
 * {@link AwsAccountStore}, with the two methods only floci-aws has: a read in a named account and Region that moves
 * nothing (IAM's reads of a resource's tags), and a matching deletion in one commit that takes, in the default
 * Region, the account store's regionless and pre-account keys too.
 */
final class AwsRegionStore<V> extends RegionScopedStorage<V> {

    AwsRegionStore(AwsAccountStore<V> accounts, ScopeSupplier currentRegion, String defaultRegion) {
        super(accounts, AwsRegionKeys.INSTANCE, currentRegion, defaultRegion);
    }

    Optional<V> readInAccount(String accountId, String region, String key) {
        return readIn(accountId, regions().prefix(region) + key)
                .or(() -> regionlessIn(region, key) ? readIn(accountId, key) : Optional.empty());
    }

    void deleteMatchingAtomically(Predicate<String> keyFilter, Predicate<V> valueFilter) {
        String region = currentRegion();
        accounts().deleteMatchingIncludingLegacyAtomically(
                stored -> keyIn(region, stored).filter(keyFilter).isPresent(), valueFilter);
    }

    private Optional<V> readIn(String accountId, String key) {
        return accounts().getIn(accountId, key).or(() -> accounts().getLegacyForAccount(accountId, key));
    }

    @SuppressWarnings("unchecked")
    private AwsAccountStore<V> accounts() {
        return (AwsAccountStore<V>) delegate();
    }
}
