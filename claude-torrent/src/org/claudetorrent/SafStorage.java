package org.claudetorrent;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.os.StatFs;
import android.provider.DocumentsContract;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Storage inside the folder the user picked, through the Storage Access Framework.
 * Files and sub-folders are made with DocumentsContract and written in place with positional
 * FileChannel writes, so pieces can arrive in any order. Nothing is copied afterwards.
 */
final class SafStorage implements Storage {
    private static final int MAX_OPEN = 12;
    private static final String MIME_FILE = "application/octet-stream";

    private final ContentResolver cr;
    private final Uri tree;
    private final Meta meta;
    private final Map<String, Map<String, String>> listings = new HashMap<>();   // folder id -> name -> child id
    private final Map<Integer, String> fileIds = new HashMap<>();
    private final LinkedHashMap<Integer, Open> open = new LinkedHashMap<>(16, 0.75f, true);

    private static final class Open {
        ParcelFileDescriptor pfd;
        FileChannel in, out;

        void close() {
            try { in.close(); } catch (IOException ignored) { }
            try { out.close(); } catch (IOException ignored) { }
            try { pfd.close(); } catch (IOException ignored) { }
        }
    }

    SafStorage(Context c, Uri tree, Meta meta) throws IOException {
        this.cr = c.getContentResolver();
        this.tree = tree;
        this.meta = meta;
        if (!canWrite(c, tree)) throw new IOException("Folder permission lost");
    }

    /** True while the app still holds read and write permission for the folder, and the folder exists. */
    static boolean canWrite(Context c, Uri tree) {
        try {
            boolean held = false;
            for (android.content.UriPermission p : c.getContentResolver().getPersistedUriPermissions()) {
                if (p.getUri().equals(tree) && p.isWritePermission() && p.isReadPermission()) held = true;
            }
            if (!held) return false;
            Uri doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
            try (Cursor cur = c.getContentResolver().query(doc, new String[] {DocumentsContract.Document.COLUMN_DOCUMENT_ID}, null, null, null)) {
                return cur != null && cur.moveToFirst();
            }
        } catch (Throwable e) {
            return false;
        }
    }

    /** The provider replaces these characters itself; doing it first keeps names findable later. */
    static String safeName(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            sb.append(ch < 0x20 || ch == 0x7f || "\"*/:<>?\\|".indexOf(ch) >= 0 ? '_' : ch);
        }
        String out = sb.toString().trim();
        while (out.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 240) out = out.substring(1);
        return out.isEmpty() ? "_" : out;
    }

    private Map<String, String> listing(String folderId) throws IOException {
        Map<String, String> m = listings.get(folderId);
        if (m != null) return m;
        m = new HashMap<>();
        Uri kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, folderId);
        try (Cursor cur = cr.query(kids, new String[] {DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (cur == null) throw new IOException("Folder cannot be read");
            while (cur.moveToNext()) m.put(cur.getString(1), cur.getString(0));
        } catch (RuntimeException e) {
            throw new IOException("Folder cannot be read: " + e.getMessage());
        }
        listings.put(folderId, m);
        return m;
    }

    private String child(String folderId, String name, String mime, boolean create) throws IOException {
        Map<String, String> l = listing(folderId);
        String id = l.get(name);
        if (id != null || !create) return id;
        try {
            Uri made = DocumentsContract.createDocument(cr, DocumentsContract.buildDocumentUriUsingTree(tree, folderId), mime, name);
            if (made == null) throw new IOException("Cannot create " + name);
            id = DocumentsContract.getDocumentId(made);
        } catch (RuntimeException e) {
            throw new IOException("Cannot create " + name + ": " + e.getMessage());
        }
        l.put(name, id);
        return id;
    }

    /** The document id of a torrent file, or null when it does not exist and create is false. */
    private String fileId(int i, boolean create) throws IOException {
        String id = fileIds.get(i);
        if (id != null) return id;
        String[] parts = meta.files.get(i).path.split("/");
        String folder = DocumentsContract.getTreeDocumentId(tree);
        for (int k = 0; k < parts.length - 1; k++) {
            folder = child(folder, safeName(parts[k]), DocumentsContract.Document.MIME_TYPE_DIR, create);
            if (folder == null) return null;
        }
        id = child(folder, safeName(parts[parts.length - 1]), MIME_FILE, create);
        if (id != null) fileIds.put(i, id);
        return id;
    }

    private Open channel(int i, boolean create) throws IOException {
        Open o = open.get(i);
        if (o != null) return o;
        String id = fileId(i, create);
        if (id == null) throw new IOException("File is missing");
        try {
            ParcelFileDescriptor pfd = cr.openFileDescriptor(DocumentsContract.buildDocumentUriUsingTree(tree, id), "rw");
            if (pfd == null) throw new IOException("Cannot open file");
            o = new Open();
            o.pfd = pfd;
            o.in = new FileInputStream(pfd.getFileDescriptor()).getChannel();
            o.out = new FileOutputStream(pfd.getFileDescriptor()).getChannel();
        } catch (RuntimeException e) {
            throw new IOException("Cannot open file: " + e.getMessage());
        }
        open.put(i, o);
        if (open.size() > MAX_OPEN) {
            Iterator<Map.Entry<Integer, Open>> it = open.entrySet().iterator();
            it.next().getValue().close();
            it.remove();
        }
        return o;
    }

    @Override public synchronized long length(int i) throws IOException {
        String id = fileId(i, false);
        if (id == null) return -1;
        try (Cursor cur = cr.query(DocumentsContract.buildDocumentUriUsingTree(tree, id),
                new String[] {DocumentsContract.Document.COLUMN_SIZE}, null, null, null)) {
            if (cur == null || !cur.moveToFirst()) return -1;
            return cur.getLong(0);
        } catch (RuntimeException e) {
            throw new IOException("Folder cannot be read: " + e.getMessage());
        }
    }

    @Override public synchronized void read(int i, long offset, ByteBuffer dst) throws IOException {
        FileChannel c = channel(i, false).in;
        while (dst.hasRemaining()) {
            int n = c.read(dst, offset);
            if (n < 0) throw new IOException("File is shorter than expected");
            offset += n;
        }
    }

    @Override public synchronized void write(int i, long offset, ByteBuffer src) throws IOException {
        FileChannel c = channel(i, true).out;
        while (src.hasRemaining()) offset += c.write(src, offset);
    }

    @Override public synchronized void close() {
        for (Open o : open.values()) o.close();
        open.clear();
        listings.clear();
        fileIds.clear();
    }

    // ---------- helpers for the screens ----------

    /** The document address of one finished file, for opening it. */
    static Uri fileUri(Context c, Uri tree, Meta meta, int i) {
        try {
            SafStorage s = new SafStorage(c, tree, meta);
            String id = s.fileId(i, false);
            return id == null ? null : DocumentsContract.buildDocumentUriUsingTree(tree, id);
        } catch (IOException e) {
            return null;
        }
    }

    /** Deletes what a download saved: the torrent's own folder, or its single file. */
    static void delete(Context c, Uri tree, Meta meta) {
        try {
            SafStorage s = new SafStorage(c, tree, meta);
            String root = DocumentsContract.getTreeDocumentId(tree);
            String top = safeName(meta.files.get(0).path.split("/")[0]);
            String id = s.listing(root).get(top);
            if (id != null) DocumentsContract.deleteDocument(c.getContentResolver(), DocumentsContract.buildDocumentUriUsingTree(tree, id));
        } catch (Throwable ignored) { }
    }

    /** Free bytes in the folder's storage, or -1 when the folder does not say. */
    static long freeSpace(Uri tree) {
        try {
            if (!"com.android.externalstorage.documents".equals(tree.getAuthority())) return -1;
            String id = DocumentsContract.getTreeDocumentId(tree);
            String volume = id.substring(0, Math.max(0, id.indexOf(':')));
            String path = volume.equals("primary") ? Environment.getExternalStorageDirectory().getPath() : "/storage/" + volume;
            return new StatFs(path).getAvailableBytes();
        } catch (Throwable e) {
            return -1;
        }
    }

    /** A short name for the folder, for buttons and lists. */
    static String folderName(Uri tree) {
        try {
            String id = DocumentsContract.getTreeDocumentId(tree);
            String path = id.substring(id.indexOf(':') + 1);
            if (path.isEmpty()) return id.startsWith("primary") ? "Internal storage" : "Storage root";
            return path.substring(path.lastIndexOf('/') + 1);
        } catch (Throwable e) {
            return "the chosen folder";
        }
    }

    /** The address the Files app understands for showing the folder. */
    static Uri folderViewUri(Uri tree) {
        return DocumentsContract.buildDocumentUri(tree.getAuthority(), DocumentsContract.getTreeDocumentId(tree));
    }
}
