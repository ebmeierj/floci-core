package io.floci.core.storage;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import static io.floci.core.storage.AwsAccountKeys.hasAccountPrefix;

/**
 * floci-aws's account store rebuilt as an emulator subclass of {@link ScopedStorageBackend}, to prove that what only
 * floci-aws needs sits on core unchanged: its legacy-key lookups and migrations (each {@code synchronized}, so they
 * share the monitor core's migrate-on-read holds) and its index of the accounts that own keys (fed by
 * {@link #scopeWritten} and {@link #load}). Each method is floci-aws's code with its raw delegate calls kept.
 */
class AwsAccountStore<V> extends ScopedStorageBackend<V> {

    /** A value together with the account partition that owns it. */
    record OwnedEntry<V>(String account, V value) {
    }

    private final Set<String> ownerAccounts = ConcurrentHashMap.newKeySet();
    private volatile boolean trackingOwners;
    private volatile boolean ownersComplete;

    AwsAccountStore(StorageBackend<String, V> delegate, Supplier<String> requestAccount, String defaultAccountId) {
        super(delegate, AwsAccountKeys.INSTANCE,
                ScopeSupplier.orElse(requestAccount != null ? requestAccount : () -> null, defaultAccountId),
                defaultAccountId);
    }

    AwsAccountStore(StorageBackend<String, V> delegate, String defaultAccountId) {
        this(delegate, null, defaultAccountId);
    }

    @Override
    protected void scopeWritten(String account) {
        if (trackingOwners && !ownerAccounts.contains(account)) {
            ownerAccounts.add(account);
        }
    }

    @Override
    public void load() {
        super.load();
        if (trackingOwners) {
            addOwnersFromKeys();
        }
    }

    boolean isEmptyInAllAccounts() {
        return delegate().isEmpty();
    }

    Optional<V> getLegacyForAccount(String accountId, String key) {
        return defaultScope().equals(accountId) && !hasAccountPrefix(key) ? delegate().get(key) : Optional.empty();
    }

    synchronized Optional<V> getForAccountMigratingLegacy(String accountId, String key, Predicate<V> legacyOwner) {
        Optional<V> scoped = getIn(accountId, key);
        if (scoped.isPresent() || hasAccountPrefix(key)) {
            return scoped;
        }
        Optional<V> legacy = delegate().get(key).filter(legacyOwner);
        if (legacy.isEmpty()) {
            return Optional.empty();
        }
        delegate().put(accountId + "/" + key, legacy.get());
        scopeWritten(accountId);
        delegate().delete(key);
        return legacy;
    }

    synchronized Optional<V> getForAccountMigratingLegacyKeys(String accountId, String key, List<String> legacyKeys,
                                                              Predicate<V> legacyOwner) {
        return getForAccountMigratingLegacyKeys(accountId, key, legacyKeys, legacyOwner, true);
    }

    synchronized Optional<V> getForAccountMigratingLegacyKeys(String accountId, String key, List<String> legacyKeys,
                                                              Predicate<V> legacyOwner,
                                                              boolean includeUnscopedLegacyKeys) {
        String destinationKey = accountId + "/" + key;
        Set<String> candidates = legacyCandidates(accountId, key, legacyKeys, includeUnscopedLegacyKeys);
        Optional<V> scoped = delegate().get(destinationKey);
        if (scoped.isPresent()) {
            if (scoped.filter(legacyOwner).isEmpty()) {
                return Optional.empty();
            }
            for (String candidateKey : candidates) {
                if (delegate().get(candidateKey).filter(legacyOwner).isPresent()) {
                    delegate().delete(candidateKey);
                }
            }
            return scoped;
        }
        for (String candidateKey : candidates) {
            Optional<V> legacy = delegate().get(candidateKey).filter(legacyOwner);
            if (legacy.isEmpty()) {
                continue;
            }
            delegate().put(destinationKey, legacy.get());
            scopeWritten(accountId);
            delegate().delete(candidateKey);
            return legacy;
        }
        return Optional.empty();
    }

    synchronized Optional<V> getForAccountWithLegacyKeys(String accountId, String key, List<String> legacyKeys,
                                                         Predicate<V> legacyOwner) {
        Optional<V> scoped = delegate().get(accountId + "/" + key);
        if (scoped.isPresent()) {
            return scoped.filter(legacyOwner);
        }
        for (String candidateKey : legacyCandidates(accountId, key, legacyKeys, true)) {
            Optional<V> legacy = delegate().get(candidateKey).filter(legacyOwner);
            if (legacy.isPresent()) {
                return legacy;
            }
        }
        return Optional.empty();
    }

    private static Set<String> legacyCandidates(String accountId, String key, List<String> legacyKeys,
                                                boolean includeUnscopedLegacyKeys) {
        Set<String> candidates = new LinkedHashSet<>();
        if (includeUnscopedLegacyKeys) {
            candidates.add(key);
        }
        if (legacyKeys != null) {
            for (String legacyKey : legacyKeys) {
                if (legacyKey == null || legacyKey.isBlank()) {
                    continue;
                }
                candidates.add(accountId + "/" + legacyKey);
                if (includeUnscopedLegacyKeys) {
                    candidates.add(legacyKey);
                }
            }
        }
        candidates.remove(accountId + "/" + key);
        return candidates;
    }

    Map<String, V> scanAllAccountsRaw() {
        Map<String, V> result = new LinkedHashMap<>();
        for (String rawKey : delegate().keys()) {
            if (rawKey.indexOf('/') >= 0) {
                delegate().get(rawKey).ifPresent(v -> result.put(rawKey, v));
            }
        }
        migrateLegacyEntries(defaultScope(), key -> key.indexOf('/') < 0, (key, value) -> key, value -> true);
        for (String rawKey : delegate().keys()) {
            if (rawKey.indexOf('/') >= 0) {
                delegate().get(rawKey).ifPresent(v -> result.put(rawKey, v));
            }
        }
        return result;
    }

    synchronized void migrateLegacyEntries(String accountId, Predicate<String> legacyKeyFilter,
                                           Function<V, String> destinationKey, Predicate<V> legacyOwner) {
        migrateLegacyEntries(accountId, legacyKeyFilter, (ignored, value) -> destinationKey.apply(value), legacyOwner);
    }

    synchronized void migrateLegacyEntriesInAllAccounts(Predicate<String> legacyKeyFilter,
                                                        Function<V, String> destinationKey) {
        migrateLegacyEntriesInAllAccounts(legacyKeyFilter, destinationKey, (accountId, value) -> true);
    }

    synchronized void migrateLegacyEntriesInAllAccounts(Predicate<String> legacyKeyFilter,
                                                        Function<V, String> destinationKey,
                                                        BiPredicate<String, V> legacyOwner) {
        Set<String> accounts = new LinkedHashSet<>();
        for (String rawKey : delegate().keys()) {
            accounts.add(ownerOf(rawKey));
        }
        for (String accountId : accounts) {
            migrateLegacyEntries(accountId, legacyKeyFilter, destinationKey, value -> legacyOwner.test(accountId, value));
        }
    }

    synchronized void migrateLegacyEntriesToRegions(Predicate<String> legacyKeyFilter, String defaultRegion,
                                                    BiFunction<String, V, Set<String>> regionsUsing,
                                                    BiFunction<String, V, String> keyIn, UnaryOperator<V> copy) {
        for (ScopedEntry<V> entry : entriesInEveryScope(legacyKeyFilter)) {
            for (String region : regionsUsing.apply(entry.scope(), entry.value())) {
                String key = keyIn.apply(region, entry.value());
                if (!region.equals(defaultRegion) && key != null && getIn(entry.scope(), key).isEmpty()) {
                    putIn(entry.scope(), key, copy.apply(entry.value()));
                }
            }
        }
        migrateLegacyEntriesInAllAccounts(legacyKeyFilter, value -> keyIn.apply(defaultRegion, value));
    }

    private synchronized void migrateLegacyEntries(String accountId, Predicate<String> legacyKeyFilter,
                                                   BiFunction<String, V, String> destinationKey,
                                                   Predicate<V> legacyOwner) {
        for (String rawKey : new ArrayList<>(delegate().keys())) {
            boolean prefixed = hasAccountPrefix(rawKey);
            if (!accountId.equals(ownerOf(rawKey))) {
                continue;
            }
            String logicalKey = prefixed ? rawKey.substring(13) : rawKey;
            if (!legacyKeyFilter.test(logicalKey)) {
                continue;
            }
            Optional<V> value = delegate().get(rawKey);
            if (value.isEmpty() || !legacyOwner.test(value.get())) {
                continue;
            }
            String newLogicalKey = destinationKey.apply(logicalKey, value.get());
            if (newLogicalKey == null) {
                continue;
            }
            String destination = accountId + "/" + newLogicalKey;
            if (!destination.equals(rawKey)) {
                if (delegate().get(destination).isEmpty()) {
                    delegate().put(destination, value.get());
                    scopeWritten(accountId);
                }
                delegate().delete(rawKey);
            }
        }
    }

    Set<String> keysIncludingLegacyForAccount(String accountId, Predicate<String> keyFilter) {
        Set<String> keys = new LinkedHashSet<>();
        for (String rawKey : delegate().keys()) {
            if (!accountId.equals(ownerOf(rawKey))) {
                continue;
            }
            String key = hasAccountPrefix(rawKey) ? rawKey.substring(13) : rawKey;
            if (keyFilter.test(key)) {
                keys.add(key);
            }
        }
        return keys;
    }

    synchronized void deleteMatchingIncludingLegacyAtomically(Predicate<String> keyFilter, Predicate<V> valueFilter) {
        String account = currentScope();
        String accountPrefix = account + "/";
        Set<String> rawKeys = new LinkedHashSet<>();
        for (String rawKey : delegate().keys()) {
            boolean prefixed = hasAccountPrefix(rawKey);
            boolean owned = prefixed ? rawKey.startsWith(accountPrefix) : defaultScope().equals(account);
            if (owned) {
                String key = prefixed ? rawKey.substring(accountPrefix.length()) : rawKey;
                if (keyFilter.test(key) && delegate().get(rawKey).filter(valueFilter).isPresent()) {
                    rawKeys.add(rawKey);
                }
            }
        }
        delegate().apply(StorageBatch.deletes(rawKeys));
    }

    Optional<V> findAnyAccount(String key) {
        return findAnyAccountEntry(key).map(OwnedEntry::value);
    }

    Optional<OwnedEntry<V>> findAnyAccountEntry(String key) {
        String callerAccount = currentScope();
        Optional<V> own = getIn(callerAccount, key);
        // get locks the store on a miss, so call it only when there is legacy data to migrate
        if (own.isEmpty() && delegate().get(key).isPresent()) {
            own = get(key);
        }
        if (own.isPresent()) {
            return Optional.of(new OwnedEntry<>(callerAccount, own.get()));
        }
        if (!ownersComplete) {
            startTrackingOwners();
        }
        for (String account : ownerAccounts) {
            Optional<V> value = getIn(account, key);
            if (value.isPresent()) {
                return Optional.of(new OwnedEntry<>(account, value.get()));
            }
        }
        return Optional.empty();
    }

    List<ScopedEntry<V>> findAllAccountEntries(String key) {
        if (!ownersComplete) {
            startTrackingOwners();
        }
        List<ScopedEntry<V>> result = new ArrayList<>();
        if (!hasAccountPrefix(key)) {
            delegate().get(key).ifPresent(value -> result.add(new ScopedEntry<>(defaultScope(), key, value)));
        }
        for (String account : ownerAccounts) {
            String rawKey = account + "/" + key;
            if (hasAccountPrefix(rawKey)) {
                delegate().get(rawKey).ifPresent(value -> result.add(new ScopedEntry<>(account, key, value)));
            }
        }
        return result;
    }

    private void startTrackingOwners() {
        synchronized (ownerAccounts) {
            if (ownersComplete) {
                return;
            }
            trackingOwners = true;
            addOwnersFromKeys();
            ownersComplete = true;
        }
    }

    private void addOwnersFromKeys() {
        for (String rawKey : delegate().keys()) {
            int slash = rawKey.indexOf('/');
            if (slash > 0) {
                ownerAccounts.add(rawKey.substring(0, slash));
            }
        }
    }

    private String ownerOf(String rawKey) {
        return hasAccountPrefix(rawKey) ? rawKey.substring(0, 12) : defaultScope();
    }
}
