package org.claudetorrent;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/** HTTP web seeds (BEP 19): whole pieces fetched with Range requests, across file boundaries. */
public final class WebSeed {

    /** Told about every chunk as it arrives, and asked whether to give up. */
    public interface Watcher {
        void received(int bytes);
        boolean stopped();
    }

    /** Where a redirect led last time, so the next piece skips the extra round trip. */
    private static final ConcurrentHashMap<String, String> REDIRECTS = new ConcurrentHashMap<>();

    /**
     * The address of one file of the torrent on a web seed.
     * Single file: a base ending in "/" gets the name added, any other base is the file itself.
     * Multi file: base, then the torrent name, then the path inside the torrent.
     */
    public static String fileUrl(String base, Meta m, int file) {
        if (!m.multi) return base.endsWith("/") ? base + encodePath(m.name) : base;
        return (base.endsWith("/") ? base : base + "/") + encodePath(m.files.get(file).path);
    }

    static String encodePath(String path) {
        StringBuilder sb = new StringBuilder();
        for (byte x : path.getBytes(StandardCharsets.UTF_8)) {
            int v = x & 0xff;
            if ((v >= '0' && v <= '9') || (v >= 'a' && v <= 'z') || (v >= 'A' && v <= 'Z') || v == '-' || v == '_' || v == '.' || v == '~' || v == '/') {
                sb.append((char) v);
            } else {
                sb.append('%').append(Character.toUpperCase(Character.forDigit(v >> 4, 16))).append(Character.toUpperCase(Character.forDigit(v & 15, 16)));
            }
        }
        return sb.toString();
    }

    public static byte[] fetchPiece(Meta m, String base, int piece, Watcher w) throws IOException {
        byte[] out = new byte[m.pieceSize(piece)];
        int pos = 0;
        List<Meta.Span> spans = m.pieceSpans(piece);
        for (Meta.Span s : spans) {
            if (!m.files.get(s.file).pad) fetchRange(fileUrl(base, m, s.file), s.offset, out, pos, s.length, w, 20000);
            pos += s.length;
        }
        return out;
    }

    /** True when the web seed answers a one-byte Range request for the first real file. */
    public static boolean probe(Meta m, String base, int timeoutMs) {
        for (int i = 0; i < m.files.size(); i++) {
            Meta.FileEntry f = m.files.get(i);
            if (f.pad || f.length == 0) continue;
            try {
                fetchRange(fileUrl(base, m, i), 0, new byte[1], 0, 1, null, timeoutMs);
                return true;
            } catch (IOException e) {
                return false;
            }
        }
        return false;
    }

    static void fetchRange(String url, long start, byte[] dst, int dstPos, int len, Watcher w, int timeoutMs) throws IOException {
        String cached = REDIRECTS.get(url);
        if (cached != null) {
            try {
                fetchOnce(url, cached, start, dst, dstPos, len, w, timeoutMs);
                return;
            } catch (IOException e) {
                REDIRECTS.remove(url);
                if (w != null && w.stopped()) throw e;
            }
        }
        fetchOnce(url, url, start, dst, dstPos, len, w, timeoutMs);
    }

    private static void fetchOnce(String key, String url, long start, byte[] dst, int dstPos, int len, Watcher w, int timeoutMs) throws IOException {
        HttpURLConnection c = open(url, start, start + len - 1, timeoutMs);
        try {
            String fin = c.getURL().toString();
            if (!fin.equals(key)) REDIRECTS.put(key, fin);
            int code = c.getResponseCode();
            if (code == 200 && start != 0) throw new IOException("The web seed does not support partial downloads");
            if (code != 200 && code != 206) throw new IOException("The web seed answered with HTTP " + code);
            try (InputStream in = c.getInputStream()) {
                int got = 0;
                while (got < len) {
                    if (w != null && w.stopped()) throw new IOException("Stopped");
                    int n = in.read(dst, dstPos + got, Math.min(len - got, 65536));
                    if (n < 0) throw new IOException("The web seed closed the connection early");
                    got += n;
                    if (w != null) w.received(n);
                }
            }
        } finally {
            c.disconnect();
        }
    }

    /** Opens a GET, following redirects by hand so a hop between http and https also works. */
    static HttpURLConnection open(String url, long from, long to, int timeoutMs) throws IOException {
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(Math.min(timeoutMs, 15000));
            c.setReadTimeout(timeoutMs);
            c.setRequestProperty("User-Agent", "ClaudeTorrent/1.0");
            c.setRequestProperty("Accept-Encoding", "identity");
            if (from >= 0) c.setRequestProperty("Range", "bytes=" + from + "-" + (to >= 0 ? String.valueOf(to) : ""));
            int code = c.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) throw new IOException("Bad redirect");
                url = new URL(new URL(url), loc).toString();
                continue;
            }
            return c;
        }
        throw new IOException("Too many redirects");
    }
}
