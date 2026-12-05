package io.floci.core.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.core.type.TypeReference;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Two components request the same storage file: the factory must hand both the same backend, or on graceful
 * shutdown a stale duplicate flushes last and overwrites the state the live one persisted.
 */
class StorageFactoryDuplicateBackendTest {

    private static final TypeReference<Map<String, String>> TYPE = new TypeReference<>() {};
    private static final String FILE_NAME = "dynamodb-tables.json";

    @TempDir
    Path tempDir;

    @Test
    void duplicateBackendsForSameFileDoNotClobberOnFlush() {
        StorageFactory storageFactory = new StorageFactory(TestStorageSettings.of("memory", tempDir)
                .withServiceMode("dynamodb", "persistent"));
        try {
            // Active component (e.g. DynamoDbService) opens the tables file.
            StorageBackend<String, String> active = storageFactory.create("dynamodb", FILE_NAME, TYPE);
            // A second component (e.g. DynamoDbStreamService) opens the same file later.
            storageFactory.create("dynamodb", FILE_NAME, TYPE);

            // Active component writes tables; persistent mode write-throughs to disk.
            for (int i = 0; i < 60; i++) {
                active.put("table-" + i, "definition-" + i);
            }

            // Graceful shutdown flushes every registered backend. The stale duplicate must not
            // overwrite the active instance's data.
            storageFactory.flushAll();

            // Read the persisted file back with an independent reader.
            PersistentStorage<String, String> reader = new PersistentStorage<>(tempDir.resolve(FILE_NAME), TYPE);
            reader.load();

            assertEquals(60, reader.keys().size(),
                    "persisted table definitions should survive flushAll despite the duplicate backend");
        } finally {
            storageFactory.shutdownAll();
        }
    }

    @Test
    void aSecondRequestForAFileGetsTheFirstBackend() {
        StorageFactory factory = new StorageFactory(TestStorageSettings.of("hybrid", tempDir));
        try {
            assertSame(factory.create("gcs", "gcs-buckets.json", TYPE),
                    factory.create("gcs", "gcs-buckets.json", TYPE));
            ScopedStorageBackend<String> scoped = factory.createScoped("pubsub", "pubsub-topics.json", TYPE,
                    GcpProjectKeys.INSTANCE, ScopeSupplier.fixed("p"), "p");
            // One view per file, so every caller shares its monitor (migrate-on-read holds it).
            assertSame(scoped, factory.createScoped("pubsub", "pubsub-topics.json", TYPE,
                    GcpProjectKeys.INSTANCE, ScopeSupplier.fixed("other"), "other"));
        } finally {
            factory.shutdownAll();
        }
    }

    /** An emulator's own scoping subclass is built once per file, over the loaded backend. */
    @Test
    void anEmulatorsOwnScopingViewIsBuiltOnce() {
        StorageFactory factory = new StorageFactory(TestStorageSettings.of("persistent", tempDir));
        try {
            int[] built = {0};
            AwsAccountStore<String> first = factory.createScoped("sqs", "sqs-queues.json", TYPE, backend -> {
                built[0]++;
                return new AwsAccountStore<>(backend, () -> null, "000000000000");
            });
            AwsAccountStore<String> second = factory.createScoped("sqs", "sqs-queues.json", TYPE,
                    backend -> new AwsAccountStore<>(backend, () -> null, "000000000000"));
            assertSame(first, second);
            assertEquals(1, built[0]);
        } finally {
            factory.shutdownAll();
        }
    }

    /** A file is either global or scoped: asking for it the other way would hand out a view with other keys. */
    @Test
    void aFileOpenedOneWayCannotBeOpenedTheOther() {
        StorageFactory factory = new StorageFactory(TestStorageSettings.of("memory", tempDir));
        factory.create("gcs", "gcs-buckets.json", TYPE);
        factory.createScoped("pubsub", "pubsub-topics.json", TYPE, GcpProjectKeys.INSTANCE,
                ScopeSupplier.fixed("p"), "p");

        IllegalStateException scopedOverGlobal = assertThrows(IllegalStateException.class,
                () -> factory.createScoped("gcs", "gcs-buckets.json", TYPE, GcpProjectKeys.INSTANCE,
                        ScopeSupplier.fixed("p"), "p"));
        assertTrue(scopedOverGlobal.getMessage().contains("already open as a global store"),
                scopedOverGlobal.getMessage());
        IllegalStateException globalOverScoped = assertThrows(IllegalStateException.class,
                () -> factory.create("pubsub", "pubsub-topics.json", TYPE));
        assertTrue(globalOverScoped.getMessage().contains("already open as a scoped store"),
                globalOverScoped.getMessage());
    }
}
