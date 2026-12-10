package com.oozly.core.storage.codec;

/**
 * Magic headers and format version constants for Oozly Search persistent storage files.
 */
public final class FormatConstants {

    public static final int FORMAT_VERSION = 1;

    public static final int MAGIC_META = 0x4F4F5A4D;     // OOZM
    public static final int MAGIC_TERMS = 0x4F4F5A54;    // OOZT
    public static final int MAGIC_POSTINGS = 0x4F4F5A50; // OOZP
    public static final int MAGIC_NORMS = 0x4F4F5A4E;    // OOZN
    public static final int MAGIC_STORED = 0x4F4F5A53;   // OOZS
    public static final int MAGIC_DELETES = 0x4F4F5A44;  // OOZP -> OOZD
    public static final int MAGIC_MANIFEST = 0x4F4F5A46; // OOZF
    public static final int MAGIC_WAL = 0x4F4F5A57;      // OOZW

    public static final int SKIP_BLOCK_INTERVAL = 128;

    private FormatConstants() {
    }
}
