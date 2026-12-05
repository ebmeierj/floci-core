package io.floci.core.storage;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

/**
 * An in-memory store that records the calls made to it ({@code "get k"}, {@code "keys"}, ...), for tests that pin
 * which reads a decorator makes. Hooks run inside {@link #keys} and {@link #load}, and {@link #failPutsWhere} makes
 * chosen puts throw before they write.
 */
final class RecordingStorage<V> implements StorageBackend<String, V> {

    private final InMemoryStorage<String, V> store = new InMemoryStorage<>();
    private final List<String> calls = Collections.synchronizedList(new ArrayList<>());
    private volatile Runnable duringKeys = () -> { };
    private volatile Runnable duringLoad = () -> { };
    private volatile BiPredicate<String, V> failPut = (key, value) -> false;

    /** The calls made since the last {@link #clearCalls}. */
    List<String> calls() {
        synchronized (calls) {
            return List.copyOf(calls);
        }
    }

    long count(String call) {
        return calls().stream().filter(call::equals).count();
    }

    void clearCalls() {
        calls.clear();
    }

    /** Runs {@code hook} once {@link #keys} has copied the keys it returns. */
    void duringKeys(Runnable hook) {
        duringKeys = hook;
    }

    void duringLoad(Runnable hook) {
        duringLoad = hook;
    }

    void failPutsWhere(BiPredicate<String, V> condition) {
        failPut = condition;
    }

    /** Writes straight to the store, recording nothing, as data left on disk by an older release. */
    void seed(String key, V value) {
        store.put(key, value);
    }

    /** Reads straight from the store, recording nothing. */
    Optional<V> peek(String key) {
        return store.get(key);
    }

    Set<String> storedKeys() {
        return store.keys();
    }

    @Override
    public void put(String key, V value) {
        calls.add("put " + key);
        if (failPut.test(key, value)) {
            throw new IllegalStateException("injected pre-write failure");
        }
        store.put(key, value);
    }

    @Override
    public void putAll(Map<String, V> entries) {
        calls.add("putAll " + List.copyOf(entries.keySet()));
        store.putAll(entries);
    }

    @Override
    public Optional<V> get(String key) {
        calls.add("get " + key);
        return store.get(key);
    }

    @Override
    public void delete(String key) {
        calls.add("delete " + key);
        store.delete(key);
    }

    @Override
    public void apply(StorageBatch<String, V> batch) {
        calls.add("apply " + batch.puts().keySet() + " " + batch.deletes());
        store.apply(batch);
    }

    @Override
    public List<V> scan(Predicate<String> keyFilter) {
        calls.add("scan");
        return store.scan(keyFilter);
    }

    @Override
    public Set<String> keys() {
        calls.add("keys");
        Set<String> keys = store.keys();
        duringKeys.run();
        return keys;
    }

    @Override
    public boolean isEmpty() {
        calls.add("isEmpty");
        return store.isEmpty();
    }

    @Override
    public void flush() {
        calls.add("flush");
    }

    @Override
    public void load() {
        calls.add("load");
        duringLoad.run();
    }

    @Override
    public void clear() {
        calls.add("clear");
        store.clear();
    }
}
