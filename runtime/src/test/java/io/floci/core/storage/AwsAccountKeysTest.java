package io.floci.core.storage;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * floci-aws's account keys on core: the assertions of floci-aws's {@code AccountAwareStorageBackendTest} about the
 * keys on disk, the moves of pre-account keys, isolation between accounts and the owner index, run against a
 * {@link ScopedStorageBackend} with {@link AwsAccountKeys} and, for what only floci-aws has, its subclass
 * {@link AwsAccountStore}.
 */
class AwsAccountKeysTest {

    private static AwsAccountStore<String> store(StorageBackend<String, String> raw, String defaultAccount) {
        return new AwsAccountStore<>(raw, defaultAccount);
    }

    @Test
    void keysIncludingLegacyFiltersOwnershipWithoutReadingOrMigratingValues() {
        RecordingStorage<String> raw = new RecordingStorage<>();
        String account = "000000000000";
        String other = "111111111111";
        String shared = "rule:us-east-1:default/old/name";
        raw.seed(shared, "legacy");
        raw.seed(account + "/" + shared, "explicit");
        raw.seed(other + "/rule:us-east-1:default/foreign", "foreign");
        raw.seed("unrelated", "unrelated");
        Set<String> before = raw.storedKeys();
        AwsAccountStore<String> storage = store(raw, account);

        assertEquals(Set.of(shared), storage.keysIncludingLegacyForAccount(account, key -> key.startsWith("rule:")));
        assertEquals(Set.of("rule:us-east-1:default/foreign"),
                storage.keysIncludingLegacyForAccount(other, key -> key.startsWith("rule:")));
        assertEquals(List.of("keys", "keys"), raw.calls());
        assertEquals(before, raw.storedKeys());
    }

    @Test
    void getInReadsTheNamedAccountOutsideAnyRequest() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        AwsAccountStore<String> storage = store(raw, "000000000000");
        raw.put("000000000000/resource", "default");
        raw.put("111111111111/resource", "owned");

        assertEquals(Optional.of("owned"), storage.getIn("111111111111", "resource"));
        assertEquals(Optional.empty(), storage.getIn("222222222222", "resource"));
    }

    @Test
    void putInWritesTheNamedAccountOutsideAnyRequest() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        AwsAccountStore<String> storage = store(raw, "000000000000");

        storage.putIn("111111111111", "resource", "owned");

        assertEquals(Optional.of("owned"), raw.get("111111111111/resource"));
        assertEquals(Optional.empty(), raw.get("000000000000/resource"));
    }

    @Test
    void deleteInDeletesOnlyTheNamedAccountsEntry() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        AwsAccountStore<String> storage = store(raw, "000000000000");
        raw.put("000000000000/resource", "default");
        raw.put("111111111111/resource", "owned");

        storage.deleteIn("111111111111", "resource");

        assertEquals(Set.of("000000000000/resource"), raw.keys());
    }

    @Test
    void scanInScansOnlyTheNamedAccount() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        AwsAccountStore<String> storage = store(raw, "000000000000");
        raw.put("000000000000/rule:a", "default");
        raw.put("111111111111/rule:a", "owned");
        raw.put("111111111111/archive:a", "other-kind");

        assertEquals(List.of("owned"), storage.scanIn("111111111111", k -> k.startsWith("rule:")));
        assertEquals(List.of(), storage.scanIn("222222222222", k -> k.startsWith("rule:")));
        assertEquals(Set.of("rule:a", "archive:a"), storage.keysIn("111111111111"));
    }

    @Test
    void currentScopeIsTheDefaultAccountOutsideARequest() {
        AwsAccountStore<String> storage = store(new InMemoryStorage<>(), "111111111111");

        assertEquals("111111111111", storage.currentScope());
        assertEquals("111111111111", storage.defaultScope());
    }

    @Test
    void theRequestAccountPrefixesEveryKeyAndANullOneFallsBackToTheDefault() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        AtomicReference<String> request = new AtomicReference<>("222222222222");
        AwsAccountStore<String> storage = new AwsAccountStore<>(raw, request::get, "111111111111");

        storage.put("resource", "requested");
        request.set(null);
        storage.put("resource", "default");

        assertEquals(Optional.of("requested"), raw.get("222222222222/resource"));
        assertEquals(Optional.of("default"), raw.get("111111111111/resource"));
    }

    @Test
    void isEmptyLooksOnlyAtTheCurrentAccount() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        AwsAccountStore<String> first = store(raw, "111111111111");
        AwsAccountStore<String> second = store(raw, "222222222222");

        assertTrue(first.isEmpty());
        assertTrue(second.isEmpty());

        first.put("resource", "value");

        assertFalse(first.isEmpty());
        assertTrue(second.isEmpty());
        assertFalse(second.isEmptyInAllAccounts());
    }

    @Test
    void applyPrefixesEveryEntryWithTheRequestScope() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put("111111111111/old", "gone");
        AwsAccountStore<String> storage = store(raw, "111111111111");

        storage.apply(StorageBatch.of(Map.of("key1", "value1", "key2", "value2"), List.of("old")));

        assertEquals("value1", raw.get("111111111111/key1").orElseThrow());
        assertEquals("value2", raw.get("111111111111/key2").orElseThrow());
        assertTrue(raw.get("key1").isEmpty());
        assertTrue(raw.get("key2").isEmpty());
        assertEquals(Set.of("111111111111/key1", "111111111111/key2"), raw.keys());
    }

    @Test
    void guardedLegacyLookupMigratesMatchingRawValue() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put("resource", "owned");
        AwsAccountStore<String> storage = store(raw, "111111111111");

        assertEquals("owned", storage.getForAccountMigratingLegacy(
                "111111111111", "resource", "owned"::equals).orElseThrow());
        assertTrue(raw.get("resource").isEmpty());
        assertEquals("owned", raw.get("111111111111/resource").orElseThrow());
    }

    @Test
    void legacyLookupReadsUnprefixedKeyInPlaceOnlyForDefaultAccount() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put("resource", "legacy");
        AwsAccountStore<String> storage = store(raw, "111111111111");

        assertEquals("legacy", storage.getLegacyForAccount("111111111111", "resource").orElseThrow());
        assertTrue(storage.getLegacyForAccount("222222222222", "resource").isEmpty());
        assertEquals("legacy", raw.get("resource").orElseThrow());
        assertTrue(raw.get("111111111111/resource").isEmpty());
    }

    @Test
    void guardedLegacyLookupLeavesRejectedRawValueUntouched() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put("resource", "foreign");
        AwsAccountStore<String> storage = store(raw, "111111111111");

        assertTrue(storage.getForAccountMigratingLegacy("111111111111", "resource", "owned"::equals).isEmpty());
        assertEquals("foreign", raw.get("resource").orElseThrow());
        assertTrue(raw.get("111111111111/resource").isEmpty());
    }

    @Test
    void guardedLegacyLookupPrefersExistingScopedValue() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put("resource", "legacy");
        raw.put("111111111111/resource", "scoped");
        AwsAccountStore<String> storage = store(raw, "111111111111");

        assertEquals("scoped", storage.getForAccountMigratingLegacy(
                "111111111111", "resource", value -> true).orElseThrow());
        assertEquals("legacy", raw.get("resource").orElseThrow());
        assertEquals("scoped", raw.get("111111111111/resource").orElseThrow());
    }

    @Test
    void guardedLegacyLookupCanMigrateToExplicitNonDefaultAccount() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put("resource", "owned");
        AwsAccountStore<String> storage = store(raw, "111111111111");

        assertEquals("owned", storage.getForAccountMigratingLegacy(
                "222222222222", "resource", value -> true).orElseThrow());
        assertTrue(raw.get("resource").isEmpty());
        assertEquals("owned", raw.get("222222222222/resource").orElseThrow());
    }

    @Test
    void guardedLegacyKeyLookupMigratesOlderAccountScopedKey() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put("111111111111/resource", "owned");
        AwsAccountStore<String> storage = store(raw, "111111111111");

        assertEquals("owned", storage.getForAccountMigratingLegacyKeys(
                "111111111111", "us-west-2::resource", List.of("resource"), "owned"::equals).orElseThrow());
        assertTrue(raw.get("111111111111/resource").isEmpty());
        assertEquals("owned", raw.get("111111111111/us-west-2::resource").orElseThrow());
    }

    @Test
    void legacyKeyLookupInPlaceFindsWhatTheMigratingOneWouldAndMovesNothing() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put("111111111111/account-scoped", "owned");
        raw.put("unprefixed", "owned");
        raw.put("us-west-2::unprefixed-scoped", "owned");
        raw.put("111111111111/us-west-2::current", "owned");
        raw.put("111111111111/us-west-2::foreign", "other");
        raw.put("111111111111/foreign", "owned");
        AwsAccountStore<String> storage = store(raw, "111111111111");
        Set<String> before = Set.copyOf(raw.keys());

        for (String name : List.of("account-scoped", "unprefixed", "unprefixed-scoped", "current")) {
            assertEquals("owned", storage.getForAccountWithLegacyKeys("111111111111", "us-west-2::" + name,
                    List.of(name), "owned"::equals).orElseThrow(), name);
        }
        assertTrue(storage.getForAccountWithLegacyKeys("111111111111", "us-west-2::foreign", List.of("foreign"),
                "owned"::equals).isEmpty());
        assertTrue(storage.getForAccountWithLegacyKeys("111111111111", "us-west-2::missing", List.of("missing"),
                "owned"::equals).isEmpty());
        assertEquals(before, Set.copyOf(raw.keys()));
    }

    @Test
    void guardedLegacyKeyLookupDoesNotClaimWrongScope() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put("111111111111/resource", "us-east-1");
        AwsAccountStore<String> storage = store(raw, "111111111111");

        assertTrue(storage.getForAccountMigratingLegacyKeys(
                "111111111111", "us-west-2::resource", List.of("resource"), "us-west-2"::equals).isEmpty());
        assertEquals("us-east-1", raw.get("111111111111/resource").orElseThrow());
        assertTrue(raw.get("111111111111/us-west-2::resource").isEmpty());
    }

    @Test
    void guardedLegacyKeyLookupPreservesOwnedLegacyWhenCanonicalHasWrongOwner() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put("111111111111/us-west-2::resource", "us-east-1");
        raw.put("111111111111/resource", "us-west-2");
        AwsAccountStore<String> storage = store(raw, "111111111111");

        assertTrue(storage.getForAccountMigratingLegacyKeys(
                "111111111111", "us-west-2::resource", List.of("resource"), "us-west-2"::equals).isEmpty());
        assertEquals("us-east-1", raw.get("111111111111/us-west-2::resource").orElseThrow());
        assertEquals("us-west-2", raw.get("111111111111/resource").orElseThrow());
    }

    @Test
    void scanAllAccountsRawAttributesLegacyUnprefixedKeysToDefaultAccount() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put("us-east-1::LegacyTable", "legacy-value");
        raw.put("111111111111/us-east-1::NewTable", "new-value");
        AwsAccountStore<String> aware = store(raw, "000000000000");

        Map<String, String> result = aware.scanAllAccountsRaw();

        assertEquals(2, result.size());
        assertEquals("legacy-value", result.get("000000000000/us-east-1::LegacyTable"));
        assertEquals("new-value", result.get("111111111111/us-east-1::NewTable"));
        assertTrue(result.keySet().stream().allMatch(k -> k.indexOf('/') >= 0));
    }

    @Test
    void scanAllAccountsRawMigratesLegacyKeyIntoUnderlyingStorage() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put("us-east-1::LegacyTable", "legacy-value");

        store(raw, "000000000000").scanAllAccountsRaw();

        assertEquals(Optional.empty(), raw.get("us-east-1::LegacyTable"));
        assertEquals(Optional.of("legacy-value"), raw.get("000000000000/us-east-1::LegacyTable"));
    }

    @Test
    void scanAllAccountsRawPrefersAlreadyPrefixedEntryOverStaleLegacyKeyAndDeletesTheStaleOne() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put("us-east-1::Orders", "stale-legacy-value");
        raw.put("000000000000/us-east-1::Orders", "current-value");

        Map<String, String> result = store(raw, "000000000000").scanAllAccountsRaw();

        assertEquals(1, result.size());
        assertEquals("current-value", result.get("000000000000/us-east-1::Orders"));
        assertEquals(Optional.empty(), raw.get("us-east-1::Orders"));
    }

    /** floci-aws's {@code scanAllAccountEntries}: core's {@link ScopedStorageBackend#entriesInEveryScope}. */
    @Test
    void entriesInEveryScopePreservesOwnersAndTreatsNonAwsPrefixesAsLegacy() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put("123456789012/us-east-1::api-a", "account-a");
        raw.put("210987654321/us-east-1::api-b", "account-b");
        raw.put("legacy/path", "legacy");
        raw.put("12345678901/short", "short-prefix");
        raw.put("1234567890123/long", "long-prefix");
        raw.put("１２３４５６７８９０１２/unicode", "unicode-prefix");
        AwsAccountStore<String> storage = store(raw, "000000000000");

        assertEquals(Set.of(
                new ScopedEntry<>("123456789012", "us-east-1::api-a", "account-a"),
                new ScopedEntry<>("210987654321", "us-east-1::api-b", "account-b"),
                new ScopedEntry<>("000000000000", "legacy/path", "legacy"),
                new ScopedEntry<>("000000000000", "12345678901/short", "short-prefix"),
                new ScopedEntry<>("000000000000", "1234567890123/long", "long-prefix"),
                new ScopedEntry<>("000000000000", "１２３４５６７８９０１２/unicode", "unicode-prefix")),
                Set.copyOf(storage.entriesInEveryScope(key -> true)));
        assertEquals(Set.of("123456789012", "210987654321"), storage.scopes());
        assertEquals(Set.of("account-a", "account-b", "legacy", "short-prefix", "long-prefix", "unicode-prefix"),
                Set.copyOf(storage.scanEveryScope(key -> true)));
    }

    @Test
    void entriesInEveryScopeFiltersAccountRelativeKeys() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put("123456789012/us-east-1::api-a", "account-a");
        raw.put("210987654321/eu-west-1::api-b", "account-b");
        raw.put("us-east-1::legacy", "legacy");
        AwsAccountStore<String> storage = store(raw, "000000000000");

        assertEquals(Set.of(
                new ScopedEntry<>("123456789012", "us-east-1::api-a", "account-a"),
                new ScopedEntry<>("000000000000", "us-east-1::legacy", "legacy")),
                Set.copyOf(storage.entriesInEveryScope(key -> key.startsWith("us-east-1::"))));
        assertEquals(Set.of("account-a", "legacy"),
                Set.copyOf(storage.scanEveryScope(key -> key.startsWith("us-east-1::"))));
    }

    @Test
    void migrateLegacyEntriesMovesGen0KeyAndDeletesExactSource() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put("legacy", "owned");
        AwsAccountStore<String> storage = store(raw, "111111111111");

        storage.migrateLegacyEntries("111111111111", "legacy"::equals, value -> "us-east-1/" + value, "owned"::equals);

        assertEquals("owned", raw.get("111111111111/us-east-1/owned").orElseThrow());
        assertFalse(raw.get("legacy").isPresent());
    }

    @Test
    void migrateLegacyEntriesMovesGen1KeyAndDeletesExactSource() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put("111111111111/legacy", "owned");
        AwsAccountStore<String> storage = store(raw, "000000000000");

        storage.migrateLegacyEntries("111111111111", "legacy"::equals, value -> "us-east-1/" + value, "owned"::equals);

        assertEquals("owned", raw.get("111111111111/us-east-1/owned").orElseThrow());
        assertFalse(raw.get("111111111111/legacy").isPresent());
    }

    @Test
    void migrateLegacyEntriesIsIdempotent() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put("legacy", "owned");
        AwsAccountStore<String> storage = store(raw, "111111111111");

        storage.migrateLegacyEntries("111111111111", "legacy"::equals, value -> "us-east-1/" + value, "owned"::equals);
        storage.migrateLegacyEntries("111111111111", "legacy"::equals, value -> "us-east-1/" + value, "owned"::equals);

        assertEquals(Set.of("111111111111/us-east-1/owned"), raw.keys());
    }

    @Test
    void migrateLegacyEntriesLeavesNonOwnerUntouched() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put("legacy", "foreign");
        AwsAccountStore<String> storage = store(raw, "111111111111");

        storage.migrateLegacyEntries("111111111111", "legacy"::equals, value -> "us-east-1/" + value, "owned"::equals);

        assertEquals("foreign", raw.get("legacy").orElseThrow());
        assertTrue(raw.get("111111111111/us-east-1/foreign").isEmpty());
    }

    @Test
    void migrateLegacyEntriesDeletesSourceWhenDestinationAlreadyExists() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put("111111111111/legacy", "stale");
        raw.put("111111111111/us-east-1/current", "current");
        AwsAccountStore<String> storage = store(raw, "000000000000");

        storage.migrateLegacyEntries("111111111111", "legacy"::equals, value -> "us-east-1/current", "stale"::equals);

        assertEquals("current", raw.get("111111111111/us-east-1/current").orElseThrow());
        assertFalse(raw.get("111111111111/legacy").isPresent());
    }

    @Test
    void migrateLegacyEntriesInAllAccountsMovesEachWithinItsOwnAccount() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put("gen0", "default-owned");
        raw.put("123456789012/gen1", "account-owned");
        raw.put("123456789012/kept", "not-owned");
        raw.put("123456789012/us-east-1::current", "current");
        AwsAccountStore<String> storage = store(raw, "000000000000");
        List<String> ownerChecks = new ArrayList<>();

        storage.migrateLegacyEntriesInAllAccounts(key -> !key.contains("::"), value -> "us-east-1::" + value,
                (account, value) -> {
                    ownerChecks.add(account + " " + value);
                    return !value.equals("not-owned");
                });

        assertEquals(List.of("000000000000 default-owned", "123456789012 account-owned", "123456789012 not-owned"),
                ownerChecks.stream().sorted().toList());
        assertEquals(Set.of("000000000000/us-east-1::default-owned", "123456789012/us-east-1::account-owned",
                "123456789012/kept", "123456789012/us-east-1::current"), Set.copyOf(raw.keys()));
    }

    @Test
    void migrateLegacyEntriesInAllAccountsWithoutAnOwnerCheckMovesEveryLegacyEntry() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put("gen0", "default");
        raw.put("123456789012/gen1", "account");
        AwsAccountStore<String> storage = store(raw, "000000000000");

        storage.migrateLegacyEntriesInAllAccounts(key -> !key.contains("::"), value -> "us-east-1::" + value);

        assertEquals(Set.of("000000000000/us-east-1::default", "123456789012/us-east-1::account"),
                Set.copyOf(raw.keys()));
    }

    @Test
    void migrateLegacyEntriesToRegionsCopiesEachToTheRegionsUsingItThenMovesItToTheDefaultRegion() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put("123456789012/used", "used");
        raw.put("123456789012/unused", "unused");
        raw.put("123456789012/eu-west-1::used", "already there");
        raw.put("gen0", "default-account");
        AwsAccountStore<String> storage = store(raw, "000000000000");
        List<String> asked = new ArrayList<>();

        storage.migrateLegacyEntriesToRegions(key -> !key.contains("::"), "us-east-1",
                (account, value) -> {
                    asked.add(account + " " + value);
                    return value.equals("used") ? Set.of("us-east-1", "eu-central-1", "eu-west-1") : Set.of();
                },
                (region, value) -> region + "::" + value, value -> value + " (copy)");

        assertEquals(List.of("000000000000 default-account", "123456789012 unused", "123456789012 used"),
                asked.stream().sorted().toList());
        assertEquals(Map.of(
                        "123456789012/us-east-1::used", "used",
                        "123456789012/eu-central-1::used", "used (copy)",
                        "123456789012/eu-west-1::used", "already there",
                        "123456789012/us-east-1::unused", "unused",
                        "000000000000/us-east-1::default-account", "default-account"),
                raw.keys().stream().collect(Collectors.toMap(key -> key, key -> raw.get(key).orElseThrow())));
    }

    /**
     * Core's migrate-on-read and floci-aws's {@code getForAccountMigratingLegacy} hold the same monitor, so two readers
     * resolving one pre-account key from different accounts never both copy it. The first reader is parked inside its
     * legacy read, where an unsynchronized version would let the second in.
     */
    @Test
    void concurrentLegacyMigrationsDoNotForkTheEntryAcrossAccounts() throws Exception {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put("resource", "v");
        CountDownLatch parked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        StorageBackend<String, String> parking = new StorageBackend<>() {
            @Override
            public void put(String k, String v) {
                raw.put(k, v);
            }

            @Override
            public void delete(String k) {
                raw.delete(k);
            }

            @Override
            public List<String> scan(Predicate<String> f) {
                return raw.scan(f);
            }

            @Override
            public Set<String> keys() {
                return raw.keys();
            }

            @Override
            public void flush() {
            }

            @Override
            public void load() {
            }

            @Override
            public void clear() {
                raw.clear();
            }

            @Override
            public Optional<String> get(String k) {
                if ("resource".equals(k) && parked.getCount() > 0) {
                    parked.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                return raw.get(k);
            }
        };
        AwsAccountStore<String> storage = store(parking, "111111111111");

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> ambient = pool.submit(() -> storage.get("resource"));
            assertTrue(parked.await(2, TimeUnit.SECONDS), "the ambient reader reached its legacy read");

            Future<?> owner = pool.submit(() -> storage.getForAccountMigratingLegacy("222222222222", "resource", v -> true));
            assertThrows(TimeoutException.class, () -> owner.get(300, TimeUnit.MILLISECONDS),
                    "the second migration ran concurrently with the first");

            release.countDown();
            ambient.get(2, TimeUnit.SECONDS);
            owner.get(2, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        assertTrue(raw.get("resource").isEmpty(), "the legacy key is consumed exactly once");
        long copies = List.of("111111111111/resource", "222222222222/resource").stream()
                .filter(k -> raw.get(k).isPresent())
                .count();
        assertEquals(1, copies, "the entry landed in exactly one account partition, not forked into both");
    }

    // --- the owner index, built on scopeWritten ---

    @Test
    void findAnyAccountEntryUsesTrackedAccountsWithoutScanning() {
        RecordingStorage<String> raw = new RecordingStorage<>();
        AwsAccountStore<String> storage = store(raw, "111111111111");
        storage.findAnyAccountEntry("MISSING");
        raw.clearCalls();
        storage.putIn("222222222222", "ASIAKEY", "session");

        for (int i = 0; i < 2; i++) {
            AwsAccountStore.OwnedEntry<String> entry = storage.findAnyAccountEntry("ASIAKEY").orElseThrow();
            assertEquals("222222222222", entry.account());
            assertEquals("session", entry.value());
        }
        assertTrue(storage.findAnyAccountEntry("MISSING").isEmpty());

        assertEquals(0, raw.count("keys"));
    }

    @Test
    void findAnyAccountEntryScansOnceForLoadedData() {
        RecordingStorage<String> raw = new RecordingStorage<>();
        raw.seed("222222222222/ASIAKEY", "session");
        AwsAccountStore<String> storage = store(raw, "111111111111");

        assertEquals("222222222222", storage.findAnyAccountEntry("ASIAKEY").orElseThrow().account());
        assertEquals("222222222222", storage.findAnyAccountEntry("ASIAKEY").orElseThrow().account());

        assertEquals(1, raw.count("keys"));
    }

    @Test
    void writesBeforeTheFirstCrossAccountLookupAreFoundByTheInitialScan() {
        RecordingStorage<String> raw = new RecordingStorage<>();
        AwsAccountStore<String> storage = store(raw, "111111111111");
        storage.putIn("222222222222", "ASIAKEY", "session");

        assertEquals("222222222222", storage.findAnyAccountEntry("ASIAKEY").orElseThrow().account());
        assertEquals("222222222222", storage.findAnyAccountEntry("ASIAKEY").orElseThrow().account());

        assertEquals(1, raw.count("keys"));
    }

    @Test
    void findAllAccountEntriesReturnsWhatTheScanReturns() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put("111111111111/AKIAKEY", "first");
        raw.put("222222222222/AKIAKEY", "second");
        raw.put("AKIAKEY", "legacy");
        raw.put("333333333333/OTHER", "other");
        raw.put("notanaccount/AKIAKEY", "malformed");
        AwsAccountStore<String> storage = store(raw, "000000000000");

        List<ScopedEntry<String>> found = storage.findAllAccountEntries("AKIAKEY");

        assertEquals(Set.of("111111111111", "222222222222", "000000000000"),
                found.stream().map(ScopedEntry::scope).collect(Collectors.toSet()));
        assertEquals(3, found.size());
        assertEquals(Set.copyOf(storage.entriesInEveryScope("AKIAKEY"::equals)), Set.copyOf(found));
    }

    @Test
    void findAllAccountEntriesDoesNotReadAnAccountPrefixedIdAsALegacyKey() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put("222222222222/AKIAKEY", "owned");
        AwsAccountStore<String> storage = store(raw, "000000000000");

        assertTrue(storage.findAllAccountEntries("222222222222/AKIAKEY").isEmpty());
        assertTrue(storage.entriesInEveryScope("222222222222/AKIAKEY"::equals).isEmpty());
    }

    @Test
    void findAllAccountEntriesDoesNotMigrateLegacyEntries() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put("AKIAKEY", "legacy");
        AwsAccountStore<String> storage = store(raw, "000000000000");

        assertEquals(1, storage.findAllAccountEntries("AKIAKEY").size());

        assertTrue(raw.get("AKIAKEY").isPresent());
        assertEquals(Set.of("AKIAKEY"), raw.keys());
    }

    @Test
    void findAllAccountEntriesScansOnceAndSeesLaterWrites() {
        RecordingStorage<String> raw = new RecordingStorage<>();
        AwsAccountStore<String> storage = store(raw, "000000000000");

        assertTrue(storage.findAllAccountEntries("AKIAKEY").isEmpty());
        storage.putIn("222222222222", "AKIAKEY", "value");

        assertEquals("222222222222", storage.findAllAccountEntries("AKIAKEY").get(0).scope());
        assertEquals(1, raw.count("keys"));
    }

    @Test
    void writeDuringTheInitialScanIsStillTracked() {
        RecordingStorage<String> raw = new RecordingStorage<>();
        AwsAccountStore<String> storage = store(raw, "111111111111");
        raw.duringKeys(() -> {
            raw.duringKeys(() -> { });
            storage.putIn("333333333333", "LATE", "value");
        });

        assertTrue(storage.findAnyAccountEntry("MISSING").isEmpty());

        assertEquals("333333333333", storage.findAnyAccountEntry("LATE").orElseThrow().account());
    }

    @Test
    void loadAfterTheFirstCrossAccountLookupTracksLoadedAccounts() {
        RecordingStorage<String> raw = new RecordingStorage<>();
        AwsAccountStore<String> storage = store(raw, "111111111111");
        raw.duringLoad(() -> raw.seed("333333333333/LOADED", "value"));
        storage.findAnyAccountEntry("MISSING");

        storage.load();

        assertEquals("333333333333", storage.findAnyAccountEntry("LOADED").orElseThrow().account());
    }

    /** floci-aws pins this for {@code putAllForAccount}; core's batch into a named scope is tracked the same way. */
    @Test
    void aBatchIntoAnotherAccountIsTracked() {
        AwsAccountStore<String> storage = store(new InMemoryStorage<>(), "111111111111");
        storage.findAnyAccountEntry("MISSING");

        storage.applyIn("222222222222", StorageBatch.puts(Map.of("ASIAKEY", "session")));

        assertEquals("222222222222", storage.findAnyAccountEntry("ASIAKEY").orElseThrow().account());
    }

    /** floci-aws pins this for {@code putAll}; core's batch in the request's account is tracked the same way. */
    @Test
    void aBatchFromAnotherRequestAccountIsTracked() {
        AtomicReference<String> request = new AtomicReference<>();
        AwsAccountStore<String> storage = new AwsAccountStore<>(new InMemoryStorage<>(), request::get, "111111111111");
        storage.findAnyAccountEntry("MISSING");

        request.set("222222222222");
        storage.apply(StorageBatch.puts(Map.of("ASIAKEY", "session")));
        request.set("111111111111");

        assertEquals("222222222222", storage.findAnyAccountEntry("ASIAKEY").orElseThrow().account());
    }

    @Test
    void legacyMigrationIntoAnotherAccountIsTracked() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        AwsAccountStore<String> storage = store(raw, "111111111111");
        storage.findAnyAccountEntry("MISSING");
        raw.put("LEGACY", "value");

        storage.getForAccountMigratingLegacy("222222222222", "LEGACY", value -> true);

        assertEquals("222222222222", storage.findAnyAccountEntry("LEGACY").orElseThrow().account());
    }

    /** Core's own migrate-on-read reports the account it moved an entry into. */
    @Test
    void migrationOnReadIntoTheRequestAccountIsTracked() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        AtomicReference<String> request = new AtomicReference<>();
        AwsAccountStore<String> storage = new AwsAccountStore<>(raw, request::get, "111111111111");
        storage.findAnyAccountEntry("MISSING");
        raw.put("LEGACY", "value");

        request.set("222222222222");
        assertEquals(Optional.of("value"), storage.get("LEGACY"));
        request.set("111111111111");

        assertEquals("222222222222", storage.findAnyAccountEntry("LEGACY").orElseThrow().account());
    }

    @Test
    void deleteAndClearHideEntriesFromCrossAccountLookup() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        AwsAccountStore<String> storage = store(raw, "111111111111");
        storage.findAnyAccountEntry("MISSING");
        storage.putIn("222222222222", "ASIAKEY", "session");
        storage.deleteIn("222222222222", "ASIAKEY");
        assertTrue(storage.findAnyAccountEntry("ASIAKEY").isEmpty());

        storage.putIn("222222222222", "ASIAKEY", "session");
        storage.clear();
        assertTrue(storage.findAnyAccountEntry("ASIAKEY").isEmpty());
        storage.putIn("333333333333", "ASIAKEY", "fresh");
        assertEquals("333333333333", storage.findAnyAccountEntry("ASIAKEY").orElseThrow().account());
    }

    @Test
    void findAnyAccountEntryMigratesUnprefixedDataIntoTheCallerAccount() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        raw.put("LEGACY", "value");
        AwsAccountStore<String> storage = store(raw, "111111111111");

        AwsAccountStore.OwnedEntry<String> entry = storage.findAnyAccountEntry("LEGACY").orElseThrow();

        assertEquals("111111111111", entry.account());
        assertEquals("value", entry.value());
        assertEquals(Optional.of("value"), raw.get("111111111111/LEGACY"));
        assertTrue(raw.get("LEGACY").isEmpty());
    }

    @Test
    void crossAccountLookupDoesNotWaitForTheStoreMonitor() throws Exception {
        AwsAccountStore<String> storage = store(new InMemoryStorage<>(), "111111111111");
        storage.putIn("222222222222", "ASIAKEY", "session");
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            synchronized (storage) {
                Future<Optional<String>> lookup = pool.submit(() -> storage.findAnyAccount("ASIAKEY"));
                assertEquals(Optional.of("session"), lookup.get(5, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
        }
    }

    /** floci-aws's {@code entriesInEveryAccount} and {@code valuesInEveryAccount} on an account store. */
    @Test
    void entriesInEveryScopeReadsEachAccount() {
        AwsAccountStore<String> storage = store(new InMemoryStorage<>(), "111111111111");
        storage.putIn("111111111111", "keep:a", "first");
        storage.putIn("222222222222", "keep:b", "second");
        storage.putIn("222222222222", "skip:c", "third");

        assertEquals(Set.of(new ScopedEntry<>("111111111111", "keep:a", "first"),
                new ScopedEntry<>("222222222222", "keep:b", "second")),
                Set.copyOf(storage.entriesInEveryScope(key -> key.startsWith("keep:"))));
        assertEquals(Set.of("first", "second"), Set.copyOf(storage.scanEveryScope(key -> key.startsWith("keep:"))));
    }
}
