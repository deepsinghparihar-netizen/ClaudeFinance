package org.claudetorrent;

import java.io.IOException;
import java.nio.ByteBuffer;

/** Where the files of one torrent live. File numbers follow Meta.files. Safe to call from many threads. */
public interface Storage {
    /** Length of the file on disk, or -1 when it does not exist yet. */
    long length(int file) throws IOException;

    /** Fills dst from the file at the given position. Throws when the data is not there. */
    void read(int file, long offset, ByteBuffer dst) throws IOException;

    /** Writes all of src at the given position. The file and its folders are created when needed. */
    void write(int file, long offset, ByteBuffer src) throws IOException;

    void close();

    interface Factory {
        Storage open(Meta meta) throws IOException;
    }
}
