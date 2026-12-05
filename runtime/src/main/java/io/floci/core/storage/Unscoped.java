package io.floci.core.storage;

/** The one {@link StoreScoping#unscoped()} instance. */
final class Unscoped implements StoreScoping {

    static final Unscoped INSTANCE = new Unscoped();

    private Unscoped() {
    }

    @Override
    public StorageBackend<String, ?> scope(StorageBackend<String, ?> backend, StoreFile file) {
        return backend;
    }

    @Override
    public String toString() {
        return "unscoped";
    }
}
