package io.floci.core.storage;

import java.util.Objects;

/**
 * The store a {@link StoreScoping} is asked to scope: the service whose storage mode it is in and the file name it
 * was requested under, as passed to {@link StorageFactory#create} or {@link StorageFactory#createGlobal}.
 *
 * @param service  the service whose storage mode and flush interval apply ({@code sqs}, {@code gcs}, ...)
 * @param fileName the store's file name, {@code <name>.json}
 */
public record StoreFile(String service, String fileName) {

    public StoreFile {
        Objects.requireNonNull(service, "service");
        Objects.requireNonNull(fileName, "fileName");
    }
}
