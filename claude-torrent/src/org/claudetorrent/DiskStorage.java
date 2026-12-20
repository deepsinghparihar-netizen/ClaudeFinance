package org.claudetorrent;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.HashMap;
import java.util.Map;

/** Plain folder storage. Used by the tests on a computer; the app uses SafStorage. */
public final class DiskStorage implements Storage {
    private final File root;
    private final Meta meta;
    private final Map<Integer, RandomAccessFile> open = new HashMap<>();

    public DiskStorage(File root, Meta meta) {
        this.root = root;
        this.meta = meta;
    }

    private File file(int i) {
        return new File(root, meta.files.get(i).path);
    }

    private synchronized FileChannel channel(int i, boolean create) throws IOException {
        RandomAccessFile r = open.get(i);
        if (r == null) {
            File f = file(i);
            if (!f.exists()) {
                if (!create) throw new IOException("File is missing: " + f.getName());
                File parent = f.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("Cannot create folder " + parent);
            }
            r = new RandomAccessFile(f, "rw");
            open.put(i, r);
        }
        return r.getChannel();
    }

    @Override public long length(int i) {
        File f = file(i);
        return f.isFile() ? f.length() : -1;
    }

    @Override public void read(int i, long offset, ByteBuffer dst) throws IOException {
        FileChannel c = channel(i, false);
        while (dst.hasRemaining()) {
            int n = c.read(dst, offset);
            if (n < 0) throw new IOException("File is shorter than expected");
            offset += n;
        }
    }

    @Override public void write(int i, long offset, ByteBuffer src) throws IOException {
        FileChannel c = channel(i, true);
        while (src.hasRemaining()) offset += c.write(src, offset);
    }

    @Override public synchronized void close() {
        for (RandomAccessFile r : open.values()) {
            try { r.close(); } catch (IOException ignored) { }
        }
        open.clear();
    }
}
