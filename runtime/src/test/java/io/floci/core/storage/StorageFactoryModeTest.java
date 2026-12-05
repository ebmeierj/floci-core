package io.floci.core.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tools.jackson.core.type.TypeReference;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Which backend {@link StorageFactory} builds for a service, and the files it leaves on disk: the files each
 * emulator writes today ({@code <name>.json}, {@code <name>-snapshot.json}, {@code <name>.wal}), plus the data
 * directory's lock file.
 */
class StorageFactoryModeTest {

    private static final TypeReference<Map<String, String>> TYPE = new TypeReference<>() {};
    private static final TypeReference<Map<String, Object>> RAW = new TypeReference<>() {};

    @TempDir
    Path tempDir;

    /**
     * Each emulator's config prefix, legacy WAL dialect, a store it names today, and the codec and a scope of its
     * scoped keys (floci-az has no scoped stores: its services write the account into their keys).
     */
    enum Emulator {
        AWS("floci", WalDialect.AWS_CBOR, "sqs-queues.json", AwsAccountKeys.INSTANCE, "000000000000"),
        AZ("floci-az", WalDialect.AZURE_BINARY, "blob.json", null, null),
        GCP("floci-gcp", WalDialect.PUT_DELETE, "gcs-buckets.json", GcpProjectKeys.INSTANCE, "my-project"),
        OCI("floci-oci", WalDialect.PUT_DELETE, "identity-users.json", OciTenancyKeys.INSTANCE,
                OciTenancyKeys.regionalPartition("ocid1.tenancy.oc1..test", "us-ashburn-1"));

        final String prefix;
        final WalDialect dialect;
        final String fileName;
        final ScopeKeyCodec codec;
        final String scope;

        Emulator(String prefix, WalDialect dialect, String fileName, ScopeKeyCodec codec, String scope) {
            this.prefix = prefix;
            this.dialect = dialect;
            this.fileName = fileName;
            this.codec = codec;
            this.scope = scope;
        }

        String base() {
            return fileName.substring(0, fileName.length() - ".json".length());
        }
    }

    @ParameterizedTest
    @EnumSource(Emulator.class)
    void eachModeWritesTheFilesTheEmulatorWritesToday(Emulator emulator) throws IOException {
        String lock = "." + emulator.prefix + ".lock";
        Map<String, Set<String>> expected = Map.of(
                "memory", Set.of(),
                "persistent", Set.of(lock, emulator.fileName),
                "hybrid", Set.of(lock, emulator.fileName),
                "wal", Set.of(lock, emulator.base() + "-snapshot.json", emulator.base() + ".wal"));
        for (Map.Entry<String, Set<String>> mode : expected.entrySet()) {
            Path dir = tempDir.resolve(emulator + "-" + mode.getKey());
            StorageFactory factory = factory(emulator, mode.getKey(), dir);
            StorageBackend<String, String> store = factory.create("svc", emulator.fileName, TYPE);
            store.put("key", "value");
            factory.shutdownAll();

            assertEquals(mode.getValue(), list(dir), emulator + " in " + mode.getKey() + " mode");
            StorageFactory reopened = factory(emulator, mode.getKey(), dir);
            assertEquals(mode.getKey().equals("memory") ? null : "value",
                    reopened.create("svc", emulator.fileName, TYPE).get("key").orElse(null));
            reopened.shutdownAll();
        }
    }

    @ParameterizedTest
    @EnumSource(Emulator.class)
    void theFactoryNamesTheFilesOfAStore(Emulator emulator) {
        StorageFactory factory = factory(emulator, "memory", tempDir);
        assertEquals(tempDir.resolve(emulator.fileName), factory.file(emulator.fileName));
        assertEquals(tempDir.resolve(emulator.base() + "-snapshot.json"), factory.snapshotFile(emulator.fileName));
        assertEquals(tempDir.resolve(emulator.base() + ".wal"), factory.walFile(emulator.fileName));
        assertEquals(tempDir, factory.dataPath());
    }

    /** A scoped store writes the emulator's scope prefix into each key; a global store writes keys as given. */
    @ParameterizedTest
    @EnumSource(value = Emulator.class, names = {"AWS", "GCP", "OCI"})
    void scopedStoresPrefixTheirKeysAndGlobalStoresDoNot(Emulator emulator) {
        StorageFactory factory = factory(emulator, "persistent", tempDir);
        try {
            ScopedStorageBackend<String> scoped = factory.createScoped("svc", "scoped.json", TYPE, emulator.codec,
                    ScopeSupplier.fixed(emulator.scope), emulator.scope);
            StorageBackend<String, String> global = factory.create("svc", "global.json", TYPE);
            scoped.put("key", "scoped-value");
            global.put("key", "global-value");

            assertEquals(Map.of(emulator.codec.prefix(emulator.scope) + "key", "scoped-value"),
                    readFile(tempDir.resolve("scoped.json")));
            assertEquals(Map.of("key", "global-value"), readFile(tempDir.resolve("global.json")));
            assertEquals(emulator.scope, scoped.currentScope());
        } finally {
            factory.shutdownAll();
        }
    }

    @Test
    void theBackendFollowsTheMode() {
        Map<String, Class<?>> backends = Map.of(
                "memory", InMemoryStorage.class,
                "persistent", PersistentStorage.class,
                "hybrid", HybridStorage.class,
                "wal", WalStorage.class);
        for (Map.Entry<String, Class<?>> mode : backends.entrySet()) {
            StorageFactory factory = new StorageFactory(TestStorageSettings.of(mode.getKey(),
                    tempDir.resolve(mode.getKey())));
            try {
                assertInstanceOf(mode.getValue(), factory.create("svc", "svc.json", TYPE));
                ScopedStorageBackend<String> scoped = factory.createScoped("svc", "scoped.json", TYPE,
                        GcpProjectKeys.INSTANCE, ScopeSupplier.fixed("p"), "p");
                assertInstanceOf(mode.getValue(), scoped.delegate());
            } finally {
                factory.shutdownAll();
            }
        }
    }

    /**
     * A per-service storage mode takes effect: with memory for storage as a whole and ACM's own mode set to
     * persistent, an ACM store writes through to its file, and a store of another service never writes one.
     */
    @Test
    void aServiceModeOverridesTheGlobalMode() {
        StorageFactory factory = new StorageFactory(TestStorageSettings.of("memory", tempDir)
                .withServiceMode("acm", "persistent"));
        try {
            factory.create("acm", "acm-test.json", TYPE).put("probe", "persisted");
            factory.create("sqs", "sqs-test.json", TYPE).put("probe", "in memory");

            assertTrue(Files.exists(tempDir.resolve("acm-test.json")), "the ACM store should write through");
            assertFalse(Files.exists(tempDir.resolve("sqs-test.json")), "a store in memory mode writes no file");
            assertEquals("persistent", factory.mode("acm"));
            assertEquals("memory", factory.mode("sqs"));
        } finally {
            factory.shutdownAll();
        }
    }

    @Test
    void anUnknownModeIsRejected() {
        StorageFactory factory = new StorageFactory(TestStorageSettings.of("memory", tempDir)
                .withServiceMode("svc", "bogus"));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> factory.create("svc", "svc.json", TYPE));
        assertEquals("Unknown storage mode: bogus", e.getMessage());
        assertFalse(Files.exists(tempDir.resolve(".floci-gcp.lock")), "a rejected store takes no lock");
    }

    /** A service's flush interval wins, then the global hybrid interval, then 5 seconds. */
    @Test
    void theFlushIntervalComesFromTheServiceThenTheHybridSettingThenTheDefault() {
        TestStorageSettings defaults = TestStorageSettings.of("hybrid", tempDir);
        assertEquals(5000L, new StorageFactory(defaults).flushIntervalMs("svc"));

        TestStorageSettings settings = defaults.withHybridFlushInterval(Duration.ofSeconds(7))
                .withServiceFlushInterval("cloudwatchlogs", Duration.ofMillis(15_000));
        StorageFactory factory = new StorageFactory(settings);
        assertEquals(15_000L, factory.flushIntervalMs("cloudwatchlogs"));
        assertEquals(7000L, factory.flushIntervalMs("svc"));
    }

    /** A hybrid store writes its file on its service's flush interval, with no explicit flush. */
    @Test
    void aHybridStoreFlushesOnItsServiceInterval() throws InterruptedException {
        StorageFactory factory = new StorageFactory(TestStorageSettings.of("hybrid", tempDir)
                .withHybridFlushInterval(Duration.ofHours(1))
                .withServiceFlushInterval("fast", Duration.ofMillis(50)));
        try {
            factory.create("fast", "fast.json", TYPE).put("key", "value");
            factory.create("slow", "slow.json", TYPE).put("key", "value");
            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (!Files.exists(tempDir.resolve("fast.json")) && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            assertTrue(Files.exists(tempDir.resolve("fast.json")), "the 50 ms store should have flushed");
            assertFalse(Files.exists(tempDir.resolve("slow.json")), "the hourly store should not have flushed yet");
        } finally {
            factory.shutdownAll();
        }
    }

    /**
     * A WAL store reads a headerless log in the emulator's dialect: floci-az's 0.18.0 log, batch records included,
     * replays in floci-az's dialect and is rewritten as a version 1 log, and fails to load in another.
     */
    @Test
    void aWalStoreReadsALegacyLogInTheEmulatorsDialect() throws IOException {
        Path azDir = tempDir.resolve("az");
        Files.createDirectories(azDir);
        Files.write(azDir.resolve("blob.wal"), resource("az/wal-0.18.0.wal"));
        StorageFactory az = factory(Emulator.AZ, "wal", azDir);
        try {
            StorageBackend<String, Object> blobs = az.create("blob", "blob.json", RAW);
            assertEquals(Set.of("acct/blob-c", "acct/blob-d", "acct/blob-e", "acct/blob-f"), blobs.keys());
            assertArrayEquals(WalFormat.header(), Files.readAllBytes(azDir.resolve("blob.wal")));
        } finally {
            az.shutdownAll();
        }

        Path awsDir = tempDir.resolve("aws");
        Files.createDirectories(awsDir);
        byte[] fixture = resource("az/wal-0.18.0.wal");
        Files.write(awsDir.resolve("blob.wal"), fixture);
        StorageFactory aws = factory(Emulator.AWS, "wal", awsDir);
        try {
            assertThrows(WalFormatException.class, () -> aws.create("blob", "blob.json", RAW));
            assertArrayEquals(fixture, Files.readAllBytes(awsDir.resolve("blob.wal")), "the log is left as it is");
        } finally {
            aws.shutdownAll();
        }
    }

    private static StorageFactory factory(Emulator emulator, String mode, Path dir) {
        return new StorageFactory(TestStorageSettings.of(mode, dir).withEmulator(emulator.prefix, emulator.dialect));
    }

    private static Set<String> list(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return Set.of();
        }
        try (Stream<Path> files = Files.list(dir)) {
            return files.map(file -> file.getFileName().toString()).collect(Collectors.toSet());
        }
    }

    private static Map<String, String> readFile(Path file) {
        PersistentStorage<String, String> reader = new PersistentStorage<>(file, TYPE);
        reader.load();
        Map<String, String> contents = new HashMap<>();
        for (String key : reader.keys()) {
            contents.put(key, reader.get(key).orElseThrow());
        }
        return contents;
    }

    private static byte[] resource(String name) throws IOException {
        try (InputStream in = StorageFactoryModeTest.class.getResourceAsStream("/storage/" + name)) {
            assertNotNull(in, "missing test resource /storage/" + name);
            return in.readAllBytes();
        }
    }
}
