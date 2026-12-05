package io.floci.core.storage;

/**
 * The records a write-ahead log without the version 1 header holds, which depends on the emulator release
 * that wrote it. The owner of a log declares its dialect; {@link WalStorage} reads a headerless log with it once,
 * then rewrites the log in version 1.
 *
 * <p>PUT ({@code 0x01}) and DELETE ({@code 0x02}) records are the same in every dialect:
 * {@code [op] [4-byte key length] [CBOR key]}, followed for a PUT by {@code [4-byte value length] [CBOR value]}.
 */
public enum WalDialect {

    /** Only PUT and DELETE records: floci-gcp and floci-oci, whose logs have no batch records. */
    PUT_DELETE,

    /**
     * floci-aws: PUT and DELETE, {@code 0x03} a length-prefixed CBOR map of puts and {@code 0x04} a
     * length-prefixed CBOR array of deleted keys. Version 1 keeps these two records as they are.
     */
    AWS_CBOR,

    /**
     * floci-az: PUT and DELETE, and {@code 0x03} a length-prefixed binary batch frame: a 4-byte delete count, that
     * many length-prefixed CBOR keys, a 4-byte put count, and that many length-prefixed CBOR key and value pairs,
     * applied deletes first. Its {@code 0x03} is not version 1's {@code 0x03}.
     */
    AZURE_BINARY;

    /** Whether a headerless log in this dialect can hold a record with {@code op}. */
    boolean reads(byte op) {
        return switch (this) {
            case PUT_DELETE -> op == WalFormat.OP_PUT || op == WalFormat.OP_DELETE;
            case AWS_CBOR -> op >= WalFormat.OP_PUT && op <= WalFormat.OP_DELETE_BATCH;
            case AZURE_BINARY -> op >= WalFormat.OP_PUT && op <= WalFormat.OP_BATCH;
        };
    }
}
