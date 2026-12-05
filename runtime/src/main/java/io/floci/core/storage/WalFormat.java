package io.floci.core.storage;

/**
 * The on-disk format of the write-ahead log {@link WalStorage} writes: its version 1 header and the op byte every
 * record starts with. These bytes are what the emulators' users have on disk, so they never change within a major
 * version; an emulator test that pins the bytes of a log it wrote can name them through these constants.
 *
 * <p>A version 1 log is the {@linkplain #header() header} followed by records:
 * <pre>
 *   PUT:          [0x01] [4-byte key length] [key bytes] [4-byte value length] [value bytes]
 *   DELETE:       [0x02] [4-byte key length] [key bytes]
 *   BATCH:        [0x03] [4-byte map length] [CBOR map of puts]
 *   DELETE_BATCH: [0x04] [4-byte array length] [CBOR array of deleted keys]
 *   MIXED_BATCH:  [0x05] [4-byte length] [CBOR map {"deletes": [keys...], "puts": {key: value...}}]
 * </pre>
 * Lengths are big-endian; keys, values and payloads are Jackson CBOR. A headerless log was written before an
 * emulator used floci-core and is read in its {@link WalDialect}, whose records share the PUT and DELETE layout.
 */
public final class WalFormat {

    /** A put of one entry: {@code [0x01] [4-byte key length] [key] [4-byte value length] [value]}. */
    public static final byte OP_PUT = 0x01;

    /** A delete of one key: {@code [0x02] [4-byte key length] [key]}. */
    public static final byte OP_DELETE = 0x02;

    /** An atomic batch of puts: {@code [0x03] [4-byte length] [CBOR map]}. */
    public static final byte OP_BATCH = 0x03;

    /** An atomic batch of deletes: {@code [0x04] [4-byte length] [CBOR array of keys]}. */
    public static final byte OP_DELETE_BATCH = 0x04;

    /**
     * An atomic batch of deletes and puts: {@code [0x05] [4-byte length] [CBOR map]} holding exactly
     * {@code "deletes"} then {@code "puts"}; its deletes are applied before its puts.
     */
    public static final byte OP_MIXED_BATCH = 0x05;

    /** The length of the {@linkplain #header() header}, in bytes. */
    public static final int HEADER_LENGTH = 5;

    /** The length of the header's magic, {@code FLWL}, in bytes. */
    public static final int MAGIC_LENGTH = 4;

    /** The format version the header names, and the only one this release reads and writes. */
    public static final byte VERSION_1 = 0x01;

    private static final byte[] HEADER = {0x46, 0x4C, 0x57, 0x4C, VERSION_1};

    private WalFormat() {
    }

    /**
     * The version 1 header, a new copy on every call: the magic {@code FLWL} ({@code 0x46 0x4C 0x57 0x4C}), then
     * {@link #VERSION_1}.
     */
    public static byte[] header() {
        return HEADER.clone();
    }

    /** Byte {@code index} of the header, without copying it. */
    static byte headerByte(int index) {
        return HEADER[index];
    }
}
