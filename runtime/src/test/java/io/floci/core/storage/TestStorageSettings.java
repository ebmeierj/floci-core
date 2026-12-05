package io.floci.core.storage;

import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/** {@link StorageSettings} as an emulator would implement them from its config, built in a test. */
record TestStorageSettings(String persistentPath, String mode, Map<String, String> serviceModes,
                           Duration hybridFlushInterval, Map<String, Duration> serviceFlushIntervals,
                           long walCompactionIntervalMs, WalDialect walDialect, String configPrefix)
        implements StorageSettings {

    /** floci-gcp's settings: one mode for every service, a WAL compaction a minute apart. */
    static TestStorageSettings of(String mode, Path dir) {
        return new TestStorageSettings(dir.toString(), mode, Map.of(), DEFAULT_FLUSH_INTERVAL, Map.of(), 60_000L,
                WalDialect.PUT_DELETE, "floci-gcp");
    }

    @Override
    public Optional<String> serviceMode(String service) {
        return Optional.ofNullable(serviceModes.get(service));
    }

    @Override
    public Optional<Duration> serviceFlushInterval(String service) {
        return Optional.ofNullable(serviceFlushIntervals.get(service));
    }

    TestStorageSettings withServiceMode(String service, String serviceMode) {
        Map<String, String> modes = new HashMap<>(serviceModes);
        modes.put(service, serviceMode);
        return new TestStorageSettings(persistentPath, mode, Map.copyOf(modes), hybridFlushInterval,
                serviceFlushIntervals, walCompactionIntervalMs, walDialect, configPrefix);
    }

    TestStorageSettings withHybridFlushInterval(Duration interval) {
        return new TestStorageSettings(persistentPath, mode, serviceModes, interval, serviceFlushIntervals,
                walCompactionIntervalMs, walDialect, configPrefix);
    }

    TestStorageSettings withServiceFlushInterval(String service, Duration interval) {
        Map<String, Duration> intervals = new HashMap<>(serviceFlushIntervals);
        intervals.put(service, interval);
        return new TestStorageSettings(persistentPath, mode, serviceModes, hybridFlushInterval,
                Map.copyOf(intervals), walCompactionIntervalMs, walDialect, configPrefix);
    }

    TestStorageSettings withWalCompactionIntervalMs(long interval) {
        return new TestStorageSettings(persistentPath, mode, serviceModes, hybridFlushInterval,
                serviceFlushIntervals, interval, walDialect, configPrefix);
    }

    TestStorageSettings withEmulator(String prefix, WalDialect dialect) {
        return new TestStorageSettings(persistentPath, mode, serviceModes, hybridFlushInterval,
                serviceFlushIntervals, walCompactionIntervalMs, dialect, prefix);
    }
}
