package io.floci.core.storage.emulator;

import io.floci.core.storage.InMemoryStorage;
import io.floci.core.storage.ScopeKeyCodec;
import io.floci.core.storage.ScopeSupplier;
import io.floci.core.storage.ScopedStorageBackend;
import io.floci.core.storage.StorageBackend;
import io.floci.core.storage.StorageException;
import io.floci.core.storage.StorageFactory;
import io.floci.core.storage.StorageFiles;
import io.floci.core.storage.StorageJson;
import io.floci.core.storage.StorageQuarantine;
import io.floci.core.storage.StorageSettings;
import io.floci.core.storage.WalDialect;
import org.jboss.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.core.type.TypeReference;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The storage API as an emulator's code uses it, from outside the storage package: so the calls here compile only
 * against what is public.
 */
class EmulatorStorageApiTest {

    private static final TypeReference<Map<String, String>> TYPE = new TypeReference<>() {};

    @TempDir
    Path tempDir;

    private record Settings(String persistentPath, String mode, long walCompactionIntervalMs, WalDialect walDialect,
                            String configPrefix) implements StorageSettings {
    }

    private StorageFactory factory(String mode) {
        return new StorageFactory(new Settings(tempDir.toString(), mode, 60_000L, WalDialect.PUT_DELETE, "floci-gcp"));
    }

    /**
     * A service with a constructor taking the factory and one taking the store, the first delegating to the second
     * with the store the factory creates: the call resolves to the store's constructor. It was ambiguous while
     * {@code create} was generic in its return type, as {@code StorageFactory} could have been that type.
     */
    static final class Service {

        private final StorageBackend<String, String> store;
        private final String name;

        Service(StorageFactory factory, String name) {
            this(factory.create("svc", "svc.json", TYPE), name);
        }

        Service(StorageBackend<String, String> store, String name) {
            this.store = store;
            this.name = name;
        }

        /** The same through createGlobal, from a factory and two other arguments. */
        Service(StorageFactory factory, String name, boolean global) {
            this(factory.createGlobal("svc", "svc-global.json", TYPE), name + (global ? "-global" : ""));
        }
    }

    @Test
    void aDelegatingConstructorResolvesToTheStoresConstructor() {
        StorageFactory factory = factory("memory");
        try {
            Service service = new Service(factory, "x");
            assertSame(factory.create("svc", "svc.json", TYPE), service.store);
            assertEquals("x", service.name);
            Service global = new Service(factory, "y", true);
            assertSame(factory.createGlobal("svc", "svc-global.json", TYPE), global.store);
            assertEquals("y-global", global.name);
        } finally {
            factory.shutdownAll();
        }
    }

    /** A one-argument type witness names the value type, as callers wrote it for their own factories. */
    @Test
    void aOneArgumentTypeWitnessCompiles() {
        StorageFactory factory = factory("memory");
        try {
            StorageBackend<String, String> store = factory.<String>create("svc", "svc.json", TYPE);
            StorageBackend<String, String> global = factory.<String>createGlobal("svc", "svc-g.json", TYPE);
            store.put("k", "v");
            global.put("k", "g");
            assertEquals("v", store.get("k").orElseThrow());
            assertEquals("g", global.get("k").orElseThrow());
        } finally {
            factory.shutdownAll();
        }
    }

    @Test
    void theLockFileIsNamedForTheEmulatorAndHeldWhileTheFactoryOwnsTheDirectory() {
        assertEquals(".floci-gcp.lock", StorageFactory.lockFileName("floci-gcp"));
        assertEquals(".floci-az.lock", StorageFactory.lockFileName("floci-az"));
        StorageFactory factory = factory("hybrid");
        assertEquals(tempDir.resolve(".floci-gcp.lock"), factory.lockFile());
        factory.create("svc", "svc.json", TYPE).put("k", "v");
        assertTrue(Files.exists(factory.lockFile()));
        assertFalse(factory.workersStopped());
        factory.shutdownAll();
        assertTrue(factory.workersStopped());
    }

    /** One failure type for every storage write, still caught where code catches an UncheckedIOException. */
    @Test
    void aWalWriteFailureIsAStorageExceptionAndAnUncheckedIOException() {
        StorageFactory factory = factory("wal");
        StorageBackend<String, String> store = factory.create("svc", "svc.json", TYPE);
        factory.shutdownAll();
        try {
            store.put("after", "shutdown");
        } catch (UncheckedIOException e) {
            StorageException failure = assertInstanceOf(StorageException.class, e);
            assertEquals("WAL writer is not open", failure.getMessage());
            assertInstanceOf(IOException.class, failure.getCause());
            return;
        }
        throw new AssertionError("a write after shutdown must fail");
    }

    @Test
    void aStorageExceptionsCauseIsAlwaysAnIOException() {
        IOException io = new IOException("disk full");
        assertSame(io, new StorageException("write failed", io).getCause());

        IllegalArgumentException other = new IllegalArgumentException("not serializable");
        StorageException wrapped = new StorageException("write failed", other);
        assertEquals("write failed", wrapped.getMessage());
        assertSame(other, wrapped.getCause().getCause());
        assertEquals("not serializable", wrapped.getCause().getMessage());

        StorageException none = new StorageException("no writer", (Throwable) null);
        assertEquals("no writer", none.getCause().getMessage());
        assertNull(none.getCause().getCause());
        assertEquals("no writer", new StorageException("no writer").getCause().getMessage());
    }

    @Test
    void theAtomicBatchNamesAreBatchesOfTheBackend() {
        InMemoryStorage<String, String> raw = new InMemoryStorage<>();
        StorageBackend<String, String> scoped = new ScopedStorageBackend<>(raw, new ScopeKeyCodec() {
            @Override
            public String prefix(String scope) {
                return scope + "/";
            }

            @Override
            public Optional<String> scopeOf(String storedKey) {
                int slash = storedKey.indexOf('/');
                return slash > 0 ? Optional.of(storedKey.substring(0, slash)) : Optional.empty();
            }
        }, ScopeSupplier.fixed("acct"));

        scoped.putAllAtomically(Map.of("a", "1", "b", "2"));
        scoped.deleteAllAtomically(Set.of("a"));

        assertEquals(Set.of("acct/b"), raw.keys());
        assertEquals(Optional.of("2"), scoped.get("b"));
    }

    @Test
    void theFileHelpersArePublic(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("data.json");
        StorageFiles.writeAtomically(file, temp -> StorageJson.builder().build().writeValue(temp.toFile(), Map.of("k", "v")));
        assertEquals(Map.of("k", "v"), StorageJson.mapper().readValue(file.toFile(), Map.class));
        assertEquals(Map.of("k", "v"),
                StorageJson.cborMapper().readValue(StorageJson.cborMapper().writeValueAsBytes(Map.of("k", "v")), Map.class));

        ScheduledExecutorService scheduler = StorageFiles.scheduleEvery("helper-test", 60_000, () -> { });
        assertTrue(StorageFiles.stop(scheduler));

        StorageQuarantine.quarantine(file, new IOException("bad"), Logger.getLogger(getClass()));
        assertFalse(Files.exists(file));
        assertTrue(Files.exists(directory.resolve("data.json.corrupt")));
    }
}
