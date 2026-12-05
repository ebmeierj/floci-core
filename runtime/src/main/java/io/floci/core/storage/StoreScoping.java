package io.floci.core.storage;

import java.util.Objects;

/**
 * How an emulator scopes the stores {@link StorageFactory#create} (or {@link StorageFactory#createGlobal}) hands its
 * services: the view it builds over each store's backend, such as its own subclass of {@link ScopedStorageBackend}.
 * The emulator gives the factory one scoping for each of the two calls; each defaults to {@link #unscoped()}.
 *
 * <p>The factory asks a scoping for a view once per file, the first time the file is requested, right after the
 * backend has loaded; every later request for the file returns that same view. After the view is in place the
 * factory calls {@link #created} once, for a step the emulator runs once per file (registering a data migration
 * with {@link StorageFactory#afterLoad}, for example). {@link #onCreate} adds such a step to a scoping written as a
 * lambda:
 *
 * <pre>{@code
 * StoreScoping regional = (backend, file) -> new TenancyStore<>(backend, regionalPartition);
 * new StorageFactory(settings,
 *         regional.onCreate((factory, view, file) -> factory.afterLoad(() -> migrate(view))),
 *         (backend, file) -> new TenancyStore<>(backend, tenancyPartition));
 * }</pre>
 *
 * <p>A file is one store with one scoping: requesting it again through a call whose scoping is another object
 * throws, so no file is ever handed out with two different key layouts.
 */
@FunctionalInterface
public interface StoreScoping {

    /**
     * The view the factory's callers get over {@code backend}, the loaded store of {@code file}. Called once per file.
     * The view must store its entries in {@code backend}, which the factory flushes and stops; a view whose type
     * is not the one the callers declare fails at their assignment with a {@link ClassCastException}.
     */
    StorageBackend<String, ?> scope(StorageBackend<String, ?> backend, StoreFile file);

    /**
     * Called once per file, right after {@link #scope} built its view and the factory started tracking it, still
     * inside the request that created the store: a later request for the file does not call it. When it throws,
     * the factory stops tracking the store and the exception reaches the caller; what the step itself registered
     * stays. Does nothing by default.
     *
     * @param factory the factory that created the store, for {@link StorageFactory#afterLoad} and the like
     * @param view    the view {@link #scope} returned
     * @param file    the store's service and file name
     */
    default void created(StorageFactory factory, StorageBackend<String, ?> view, StoreFile file) {
        // Nothing once per file by default.
    }

    /** This scoping, followed on each new store by {@code hook} (after this scoping's own {@link #created}). */
    default StoreScoping onCreate(OnCreate hook) {
        Objects.requireNonNull(hook, "hook");
        StoreScoping scoping = this;
        return new StoreScoping() {
            @Override
            public StorageBackend<String, ?> scope(StorageBackend<String, ?> backend, StoreFile file) {
                return scoping.scope(backend, file);
            }

            @Override
            public void created(StorageFactory factory, StorageBackend<String, ?> view, StoreFile file) {
                scoping.created(factory, view, file);
                hook.created(factory, view, file);
            }
        };
    }

    /**
     * No scoping: callers get the backend itself, and its keys are stored as given. The same object on every
     * call, so stores opened unscoped through any of the factory's calls are the same store.
     */
    static StoreScoping unscoped() {
        return Unscoped.INSTANCE;
    }

    /** A step the emulator runs once per file, when the factory creates its store; see {@link #created}. */
    @FunctionalInterface
    interface OnCreate {

        /** As {@link StoreScoping#created}. */
        void created(StorageFactory factory, StorageBackend<String, ?> view, StoreFile file);
    }
}
