package io.floci.core.storage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.core.type.TypeReference;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The emulator gives the factory a scoping for {@link StorageFactory#create} and one for
 * {@link StorageFactory#createGlobal}, so its services keep injecting the factory itself and get the emulator's
 * scoped stores from it, each file with one view and one once-per-file step.
 */
class StorageFactoryScopingTest {

    private static final TypeReference<Map<String, String>> TYPE = new TypeReference<>() {};
    private static final String TENANCY = "ocid1.tenancy.oc1..aaaa";
    private static final String REGION = "us-ashburn-1";
    private static final String ACCOUNT = "111111111111";

    @TempDir
    Path tempDir;

    private final List<StorageFactory> factories = new ArrayList<>();

    @AfterEach
    void shutDown() {
        factories.forEach(StorageFactory::shutdownAll);
    }

    private StorageFactory factory(String mode, StoreScoping scoping, StoreScoping globalScoping) {
        StorageFactory factory = new StorageFactory(TestStorageSettings.of(mode, tempDir), scoping, globalScoping);
        factories.add(factory);
        return factory;
    }

    /** floci-oci's two scopings: {@code <tenancy>:<region>} for create, the tenancy for createGlobal. */
    private static StoreScoping regional() {
        return (backend, file) -> new ScopedStorageBackend<>(backend, OciTenancyKeys.INSTANCE,
                ScopeSupplier.fixed(OciTenancyKeys.regionalPartition(TENANCY, REGION)));
    }

    private static StoreScoping tenancy() {
        return (backend, file) -> new ScopedStorageBackend<>(backend, OciTenancyKeys.INSTANCE,
                ScopeSupplier.fixed(TENANCY));
    }

    private static Map<String, String> onDisk(Path file) {
        PersistentStorage<String, String> reader = new PersistentStorage<>(file, TYPE);
        reader.load();
        Map<String, String> contents = new TreeMap<>();
        reader.keys().forEach(key -> contents.put(key, reader.get(key).orElseThrow()));
        return contents;
    }

    @Test
    void withoutScopingsEveryCallReturnsTheSameUnscopedStore() {
        StorageFactory factory = new StorageFactory(TestStorageSettings.of("persistent", tempDir));
        factories.add(factory);

        StorageBackend<String, String> created = factory.create("gcs", "gcs-buckets.json", TYPE);
        StorageBackend<String, String> global = factory.createGlobal("gcs", "gcs-buckets.json", TYPE);
        StorageBackend<String, String> unscoped = factory.createUnscoped("gcs", "gcs-buckets.json", TYPE);

        assertSame(created, global);
        assertSame(created, unscoped);
        assertInstanceOf(PersistentStorage.class, created);
        created.put("bucket", "v");
        assertEquals(Map.of("bucket", "v"), onDisk(tempDir.resolve("gcs-buckets.json")));
    }

    @Test
    void createAndCreateGlobalReturnTheirScopingsViewsAndWriteTheirKeys() {
        StorageFactory factory = factory("persistent", regional(), tenancy());

        StorageBackend<String, String> buckets = factory.create("objectstorage", "buckets.json", TYPE);
        StorageBackend<String, String> compartments = factory.createGlobal("identity", "compartments.json", TYPE);
        StorageBackend<String, String> plain = factory.createUnscoped("events", "events.json", TYPE);
        buckets.put("b1", "v");
        compartments.put("c1", "v");
        plain.put("e1", "v");

        assertEquals(Map.of(TENANCY + ":" + REGION + "/b1", "v"), onDisk(tempDir.resolve("buckets.json")));
        assertEquals(Map.of(TENANCY + "/c1", "v"), onDisk(tempDir.resolve("compartments.json")));
        assertEquals(Map.of("e1", "v"), onDisk(tempDir.resolve("events.json")));
        assertInstanceOf(ScopedStorageBackend.class, buckets);
        assertInstanceOf(ScopedStorageBackend.class, compartments);
        assertFalse(plain instanceof ScopedStorageBackend<?>);
    }

    /** gcp: create scoped by project, createGlobal left unscoped. */
    @Test
    void aScopedCreateAndAnUnscopedCreateGlobal() {
        StoreScoping project = (backend, file) -> new ScopedStorageBackend<>(backend, GcpProjectKeys.INSTANCE,
                ScopeSupplier.fixed("demo-project"), "demo-project");
        StorageFactory factory = factory("persistent", project, StoreScoping.unscoped());

        StorageBackend<String, String> topics = factory.create("pubsub", "pubsub-topics.json", TYPE);
        StorageBackend<String, String> projects = factory.createGlobal("projects", "projects.json", TYPE);
        topics.put("t", "v");
        projects.put("p", "v");

        assertInstanceOf(ScopedStorageBackend.class, topics);
        assertSame(projects, factory.createUnscoped("projects", "projects.json", TYPE));
        assertEquals(Map.of("demo-project/t", "v"), onDisk(tempDir.resolve("pubsub-topics.json")));
        assertEquals(Map.of("p", "v"), onDisk(tempDir.resolve("projects.json")));
    }

    /**
     * aws: services declare the emulator's own view type, which its subclass of the factory returns from an
     * override of create, so they get it without a cast.
     */
    @Test
    void anEmulatorsSubclassReturnsItsOwnViewType() {
        AccountStorageFactory factory = new AccountStorageFactory(TestStorageSettings.of("memory", tempDir));
        factories.add(factory);

        AwsAccountStore<String> queues = factory.create("sqs", "sqs-queues.json", TYPE);
        StorageFactory plain = factory;
        StorageBackend<String, String> same = plain.create("sqs", "sqs-queues.json", TYPE);
        queues.put("q", "v");

        assertSame(queues, same);
        assertEquals(Set.of(ACCOUNT), queues.scopes());
        assertFalse(factory.createGlobal("iam", "iam-users.json", TYPE) instanceof ScopedStorageBackend<?>);
    }

    /** As floci-aws's factory: create returns its account store, whose type its scoping builds. */
    private static final class AccountStorageFactory extends StorageFactory {

        AccountStorageFactory(StorageSettings settings) {
            super(settings, (backend, file) -> new AwsAccountStore<>(backend, () -> ACCOUNT, "000000000000"),
                    StoreScoping.unscoped());
        }

        @Override
        public <V> AwsAccountStore<V> create(String service, String fileName,
                                             TypeReference<Map<String, V>> typeReference) {
            return (AwsAccountStore<V>) super.create(service, fileName, typeReference);
        }
    }

    @Test
    void reopeningAFileReturnsTheSameViewAndBuildsItOnce() {
        AtomicInteger built = new AtomicInteger();
        StoreScoping counting = (backend, file) -> {
            built.incrementAndGet();
            return regional().scope(backend, file);
        };
        StorageFactory factory = factory("wal", counting, tenancy());

        StorageBackend<String, String> first = factory.create("queue", "queues.json", TYPE);
        StorageBackend<String, String> again = factory.create("queue", "queues.json", TYPE);
        StorageBackend<String, String> other = factory.create("queue", "messages.json", TYPE);

        assertSame(first, again);
        assertNotSame(first, other);
        assertEquals(2, built.get());
        StorageBackend<String, String> global = factory.createGlobal("identity", "users.json", TYPE);
        assertSame(global, factory.createGlobal("identity", "users.json", TYPE));
    }

    @Test
    void aFileOpenedWithOneScopingCannotBeOpenedWithAnother() {
        StorageFactory factory = factory("memory", regional(), tenancy());
        factory.create("workrequests", "workrequests.json", TYPE);
        factory.createGlobal("identity", "users.json", TYPE);
        factory.createUnscoped("events", "events.json", TYPE);

        IllegalStateException globalOverCreate = assertThrows(IllegalStateException.class,
                () -> factory.createGlobal("workrequests", "workrequests.json", TYPE));
        assertTrue(globalOverCreate.getMessage().contains("already open as a create-scoped store"),
                globalOverCreate.getMessage());
        IllegalStateException unscopedOverGlobal = assertThrows(IllegalStateException.class,
                () -> factory.createUnscoped("identity", "users.json", TYPE));
        assertTrue(unscopedOverGlobal.getMessage().contains("already open as a createGlobal-scoped store"),
                unscopedOverGlobal.getMessage());
        IllegalStateException createOverUnscoped = assertThrows(IllegalStateException.class,
                () -> factory.create("events", "events.json", TYPE));
        assertTrue(createOverUnscoped.getMessage().contains("already open as a global store"),
                createOverUnscoped.getMessage());
        assertThrows(IllegalStateException.class, () -> factory.createScoped("events", "events.json", TYPE,
                GcpProjectKeys.INSTANCE, ScopeSupplier.fixed("p"), "p"));
    }

    /** One scoping for both calls: the two calls open a file as the same store. */
    @Test
    void theSameScopingForBothCallsSharesTheirFiles() {
        StoreScoping shared = tenancy();
        StorageFactory factory = factory("memory", shared, shared);

        assertSame(factory.create("identity", "users.json", TYPE), factory.createGlobal("identity", "users.json", TYPE));
    }

    @Test
    void theCreatedStepRunsOncePerFileAfterTheViewIsInPlace() {
        List<String> created = new ArrayList<>();
        AtomicReference<StorageBackend<String, ?>> seen = new AtomicReference<>();
        StoreScoping scoping = regional().onCreate((factory, view, file) -> {
            created.add(file.service() + ":" + file.fileName());
            seen.set(view);
        });
        StorageFactory factory = factory("persistent", scoping, tenancy());

        StorageBackend<String, String> buckets = factory.create("objectstorage", "buckets.json", TYPE);
        factory.create("objectstorage", "buckets.json", TYPE);
        factory.create("queue", "queues.json", TYPE);
        factory.create("queue", "queues.json", TYPE);
        factory.createGlobal("identity", "users.json", TYPE);
        factory.loadAll();
        factory.create("objectstorage", "buckets.json", TYPE);

        assertEquals(List.of("objectstorage:buckets.json", "queue:queues.json"), created);
        assertSame(factory.create("queue", "queues.json", TYPE), seen.get());
        assertNotSame(buckets, seen.get());
    }

    /** floci-oci's region migration: registered with afterLoad only the first time its file is opened. */
    @Test
    void aOncePerFileMigrationIsRegisteredOnce() {
        PersistentStorage<String, String> seed = new PersistentStorage<>(tempDir.resolve("buckets.json"), TYPE);
        seed.load();
        seed.put("legacy", "v");
        AtomicInteger runs = new AtomicInteger();
        StoreScoping scoping = regional().onCreate((factory, view, file) -> factory.afterLoad(() -> {
            runs.incrementAndGet();
            ScopedStorageBackend<?> store = (ScopedStorageBackend<?>) view;
            // Reading the legacy key through the store moves it into the current partition.
            store.get("legacy");
        }));
        StorageFactory factory = factory("persistent", scoping, tenancy());

        factory.create("objectstorage", "buckets.json", TYPE);
        factory.create("objectstorage", "buckets.json", TYPE);
        assertEquals(1, runs.get());
        factory.loadAll();
        assertEquals(2, runs.get(), "the hook was registered once and runs again after loadAll");
        assertEquals(Map.of(TENANCY + ":" + REGION + "/legacy", "v"), onDisk(tempDir.resolve("buckets.json")));
    }

    @Test
    void aCreatedStepThatThrowsLeavesTheFileUnopened() {
        AtomicInteger attempts = new AtomicInteger();
        StoreScoping scoping = regional().onCreate((factory, view, file) -> {
            if (attempts.incrementAndGet() == 1) {
                throw new IllegalStateException("migration failed");
            }
        });
        StorageFactory factory = factory("hybrid", scoping, tenancy());

        assertThrows(IllegalStateException.class, () -> factory.create("queue", "queues.json", TYPE));
        StorageBackend<String, String> store = factory.create("queue", "queues.json", TYPE);

        assertEquals(2, attempts.get());
        assertSame(store, factory.create("queue", "queues.json", TYPE));
    }

    @Test
    void createScopedAndRegisterStillWorkBesideTheScopings() {
        StorageFactory factory = factory("memory", regional(), tenancy());

        ScopedStorageBackend<String> scoped = factory.createScoped("pubsub", "pubsub-topics.json", TYPE,
                GcpProjectKeys.INSTANCE, ScopeSupplier.fixed("p"), "p");
        InMemoryStorage<String, String> registered = factory.register(tempDir.resolve("custom"),
                InMemoryStorage::new, backend -> { });

        assertSame(scoped, factory.createScoped("pubsub", "pubsub-topics.json", TYPE,
                GcpProjectKeys.INSTANCE, ScopeSupplier.fixed("p"), "p"));
        assertSame(registered, factory.register(tempDir.resolve("custom"), InMemoryStorage::new, backend -> { }));
    }
}
