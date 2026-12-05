package io.floci.core.storage;

import java.nio.file.Path;

/**
 * A write-ahead log holds a record its reader cannot take: an op byte its format or dialect has no record for, a
 * complete record whose payload does not decode, a negative length, or a header of an unknown version. The log is
 * left as it is, so no entry in it is lost; loading the store fails until the log is read with the right dialect
 * or by a release that knows its format.
 */
public final class WalFormatException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final transient Path log;
    private final long offset;

    WalFormatException(Path log, long offset, String problem, Throwable cause) {
        super("Cannot read WAL " + log + " at offset " + offset + ": " + problem
                + "; the log was left as it is and the store was not loaded", cause);
        this.log = log;
        this.offset = offset;
    }

    /** The log that could not be read. */
    public Path log() {
        return log;
    }

    /** Where in the log the record that could not be read starts. */
    public long offset() {
        return offset;
    }
}
