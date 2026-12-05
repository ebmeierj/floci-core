package io.floci.core.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.core.type.TypeReference;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link StorageFactory#create(String)}: the store of an emulator whose stores all hold one value type, named by the
 * service alone (floci-az's convention).
 */
class StorageFactoryDefaultStoreTest {

    /** A value type of its own, as floci-az's {@code StoredObject} is. */
    record Item(String name, int size) {
    }

    private static final TypeReference<Map<String, Item>> ITEMS = new TypeReference<>() {};

    @TempDir
    Path tempDir;

    /** Settings that name {@link #ITEMS} as the default value type. */
    private record WithDefault(StorageSettings delegate) implements StorageSettings {

        @Override
        public String persistentPath() {
            return delegate.persistentPath();
        }

        @Override
        public String mode() {
            return delegate.mode();
        }

        @Override
        public Optional<String> serviceMode(String service) {
            return delegate.serviceMode(service);
        }

        @Override
        public Duration hybridFlushInterval() {
            return delegate.hybridFlushInterval();
        }

        @Override
        public Optional<Duration> serviceFlushInterval(String service) {
            return delegate.serviceFlushInterval(service);
        }

        @Override
        public long walCompactionIntervalMs() {
            return delegate.walCompactionIntervalMs();
        }

        @Override
        public WalDialect walDialect() {
            return delegate.walDialect();
        }

        @Override
        public String configPrefix() {
            return delegate.configPrefix();
        }

        @Override
        public Optional<TypeReference<? extends Map<String, ?>>> defaultValueType() {
            return Optional.of(ITEMS);
        }
    }

    private static StorageSettings azure(String mode, Path dir) {
        return new WithDefault(TestStorageSettings.of(mode, dir).withEmulator("floci-az", WalDialect.AZURE_BINARY));
    }

    @Test
    void theStoreIsTheOneTheFullFormOpensForTheServiceFile() {
        StorageFactory factory = new StorageFactory(azure(StorageSettings.PERSISTENT, tempDir));
        try {
            StorageBackend<String, Item> byName = factory.create("blob");
            assertSame(byName, factory.create("blob"));
            assertSame(byName, factory.create("blob", "blob.json", ITEMS));
        } finally {
            factory.shutdownAll();
        }
    }

    @Test
    void valuesOfTheDefaultTypeSurviveAReload() {
        StorageFactory first = new StorageFactory(azure(StorageSettings.PERSISTENT, tempDir));
        StorageBackend<String, Item> store = first.create("blob");
        store.put("acct/container/a.txt", new Item("a.txt", 3));
        first.flushAll();
        first.shutdownAll();
        assertTrue(Files.exists(tempDir.resolve("blob.json")));

        StorageFactory second = new StorageFactory(azure(StorageSettings.PERSISTENT, tempDir));
        try {
            StorageBackend<String, Item> reloaded = second.create("blob");
            second.loadAll();
            assertEquals(new Item("a.txt", 3), reloaded.get("acct/container/a.txt").orElseThrow());
        } finally {
            second.shutdownAll();
        }
    }

    @Test
    void theNameIsTheServiceWhoseModeApplies() {
        StorageSettings settings = new WithDefault(TestStorageSettings.of(StorageSettings.PERSISTENT, tempDir)
                .withEmulator("floci-az", WalDialect.AZURE_BINARY)
                .withServiceMode("queue", StorageSettings.MEMORY));
        StorageFactory factory = new StorageFactory(settings);
        try {
            assertInstanceOf(InMemoryStorage.class, factory.create("queue"));
            assertFalse(Files.exists(tempDir.resolve("queue.json")));
        } finally {
            factory.shutdownAll();
        }
    }

    @Test
    void anEmulatorWithoutADefaultTypeIsToldToNameTheFileAndType() {
        StorageFactory factory = new StorageFactory(TestStorageSettings.of(StorageSettings.MEMORY, tempDir));
        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> factory.create("blob"));
        assertTrue(failure.getMessage().contains("create(\"blob\")"), failure.getMessage());
        assertTrue(failure.getMessage().contains("floci-gcp"), failure.getMessage());
    }
}
