package io.floci.core.storage;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Test reference: a Region view built on core's storage types, reproducing the one floci-aws keeps for itself. Only
 * floci-aws scopes by Region inside a scope (floci-oci writes its Region into the scope string instead), so the view
 * stays in floci-aws; it lives here to prove it can be built on {@link ScopedStorageBackend} and
 * {@link ScopeKeyCodec} with floci-aws's keys unchanged.
 *
 * <p>A Region view of a store, for resources that live in one Region: each key is stored under the current call's
 * Region, with the prefix the Region codec writes ({@code us-east-1/key}), so a Region sees only its own. Over a
 * {@link ScopedStorageBackend}, the Region is stored inside the current scope ({@code <account>/<region>/<key>}).
 *
 * <p>Keys stored before the view existed carry no Region. They belong to the default Region only: it reads them in
 * place, and its {@link #put} and {@link #delete} of such a key drop the regionless copy, so new writes always
 * record their Region. A logical key may hold any character, a slash and a leading Region included, since every key
 * this view writes starts with its own Region; only a stored key whose first segment the codec does not read as a
 * Region ({@link ScopeKeyCodec#scopeOf}) is regionless.
 *
 * @param <V> the value type
 */
public class RegionScopedStorage<V> implements StorageBackend<String, V> {

    private final StorageBackend<String, V> delegate;
    private final ScopeKeyCodec regions;
    private final ScopeSupplier currentRegion;
    private final String defaultRegion;

    /**
     * @param delegate      the store the Regions are kept in, usually the current scope of a
     *                      {@link ScopedStorageBackend}
     * @param regions       how a Region is written into a key, and which stored keys start with one
     * @param currentRegion the Region of the current call
     * @param defaultRegion the Region that owns keys stored without one
     */
    public RegionScopedStorage(StorageBackend<String, V> delegate, ScopeKeyCodec regions, ScopeSupplier currentRegion,
                               String defaultRegion) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.regions = Objects.requireNonNull(regions, "regions");
        this.currentRegion = Objects.requireNonNull(currentRegion, "currentRegion");
        this.defaultRegion = Objects.requireNonNull(defaultRegion, "defaultRegion");
    }

    @Override
    public void put(String key, V value) {
        String region = currentRegion();
        delegate.put(regions.prefix(region) + key, value);
        if (regionlessIn(region, key) && delegate.get(key).isPresent()) {
            delegate.delete(key);
        }
    }

    @Override
    public Optional<V> get(String key) {
        String region = currentRegion();
        return delegate.get(regions.prefix(region) + key)
                .or(() -> regionlessIn(region, key) ? delegate.get(key) : Optional.empty());
    }

    @Override
    public void delete(String key) {
        String region = currentRegion();
        if (regionlessIn(region, key)) {
            delegate.delete(key);
        }
        delegate.delete(regions.prefix(region) + key);
    }

    /**
     * Applies the batch in the current Region as one batch of the store, each key prefixed with the Region as
     * {@link #put} and {@link #delete} store it. In the default Region they also drop a key's regionless copy, and
     * so does this: a deleted key's always, a put key's when one is stored, which makes a batch of puts one of puts
     * and deletes.
     */
    @Override
    public void apply(StorageBatch<String, V> batch) {
        String region = currentRegion();
        String prefix = regions.prefix(region);
        Map<String, V> puts = new LinkedHashMap<>();
        Set<String> deletes = new LinkedHashSet<>();
        for (String key : batch.deletes()) {
            deletes.add(prefix + key);
            if (regionlessIn(region, key)) {
                deletes.add(key);
            }
        }
        batch.puts().forEach((key, value) -> {
            puts.put(prefix + key, value);
            if (regionlessIn(region, key) && delegate.get(key).isPresent()) {
                deletes.add(key);
            }
        });
        delegate.apply(new StorageBatch<>(puts, deletes));
    }

    @Override
    public List<V> scan(Predicate<String> keyFilter) {
        List<V> values = new ArrayList<>();
        for (String key : keys()) {
            if (keyFilter.test(key)) {
                get(key).ifPresent(values::add);
            }
        }
        return values;
    }

    @Override
    public Set<String> keys() {
        String region = currentRegion();
        Set<String> keys = new HashSet<>();
        for (String stored : delegate.keys()) {
            keyIn(region, stored).ifPresent(keys::add);
        }
        return keys;
    }

    /** Deletes the current Region's keys, regionless ones included in the default Region. */
    @Override
    public void clear() {
        keys().forEach(this::delete);
    }

    @Override
    public void checkpoint() {
        delegate.checkpoint();
    }

    @Override
    public void flush() {
        delegate.flush();
    }

    @Override
    public void load() {
        delegate.load();
    }

    /**
     * The store's values in every Region, each with the Region whose view holds it and its key there, a regionless
     * key's being the default Region's: for a worker that acts on every Region's resources, each in its own Region.
     */
    public List<ScopedEntry<V>> entriesInEveryRegion() {
        List<ScopedEntry<V>> entries = new ArrayList<>();
        for (String stored : delegate.keys()) {
            Optional<String> storedRegion = regions.scopeOf(stored);
            String region = storedRegion.orElse(defaultRegion);
            String key = storedRegion.isPresent() ? stored.substring(regions.prefix(region).length()) : stored;
            delegate.get(stored).ifPresent(value -> entries.add(new ScopedEntry<>(region, key, value)));
        }
        return entries;
    }

    /** The Region of the current call. */
    public String currentRegion() {
        return currentRegion.currentScope();
    }

    /** The Region that owns keys stored without one. */
    public String defaultRegion() {
        return defaultRegion;
    }

    // --- for an emulator's own subclass ---

    /** The store the Regions are kept in. Writes through it bypass the Region prefix. */
    protected StorageBackend<String, V> delegate() {
        return delegate;
    }

    protected ScopeKeyCodec regions() {
        return regions;
    }

    /**
     * Whether {@code key} may also be stored regionless, as it was before this view, and is read that way in
     * {@code region}: only in the default Region, and only when it does not start with a Region, as every stored key
     * of this view does.
     */
    protected boolean regionlessIn(String region, String key) {
        return key != null && region.equals(defaultRegion) && regions.scopeOf(key).isEmpty();
    }

    /**
     * The key {@code stored} (a key of the store) holds in {@code region}'s view, or empty when it is another
     * Region's. A regionless key is the default Region's.
     */
    protected Optional<String> keyIn(String region, String stored) {
        String prefix = regions.prefix(region);
        if (stored.startsWith(prefix)) {
            return Optional.of(stored.substring(prefix.length()));
        }
        return region.equals(defaultRegion) && regions.scopeOf(stored).isEmpty() ? Optional.of(stored) : Optional.empty();
    }
}
