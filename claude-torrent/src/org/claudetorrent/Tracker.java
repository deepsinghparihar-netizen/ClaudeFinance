package org.claudetorrent;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Tracker client: HTTP and HTTPS announce and scrape (BEP 3, 23) and UDP announce and scrape (BEP 15). */
public final class Tracker {

    public static final class Result {
        public int seeders = -1;
        public int leechers = -1;
        public int interval = 1800;
        public final List<InetSocketAddress> peers = new ArrayList<>();
    }

    public static final int EVENT_NONE = 0, EVENT_COMPLETED = 1, EVENT_STARTED = 2, EVENT_STOPPED = 3;
    static final long UDP_MAGIC = 0x41727101980L;
    private static final SecureRandom RND = new SecureRandom();

    public static Result announce(String url, byte[] hash, byte[] peerId, int port, long up, long down, long left,
                                  int event, int numwant, int budgetMs) throws IOException {
        if (url.startsWith("udp://")) return udp(url, hash, peerId, port, up, down, left, event, numwant, budgetMs, false);
        return httpAnnounce(url, hash, peerId, port, up, down, left, event, numwant, budgetMs);
    }

    /** Seed and peer counts only. Uses scrape where the tracker has it, otherwise an announce asking for no peers. */
    public static Result health(String url, byte[] hash, byte[] peerId, int budgetMs) throws IOException {
        long deadline = System.currentTimeMillis() + budgetMs;
        if (url.startsWith("udp://")) return udp(url, hash, peerId, Config.PORT, 0, 0, 1, EVENT_NONE, 0, budgetMs, true);
        String scrape = scrapeUrl(url);
        if (scrape != null) {
            try {
                return httpScrape(scrape, hash, budgetMs);
            } catch (IOException e) {
                // fall through to the announce
            }
        }
        int rest = (int) (deadline - System.currentTimeMillis());
        if (rest < 500) throw new SocketTimeoutException("The tracker did not answer in time");
        return httpAnnounce(url, hash, peerId, Config.PORT, 0, 0, 1, EVENT_NONE, 0, rest);
    }

    // ---------- HTTP ----------

    /** The scrape address for an announce address, or null when the tracker has no scrape (BEP 48). */
    public static String scrapeUrl(String announce) {
        int slash = announce.lastIndexOf('/');
        if (slash < 0 || !announce.startsWith("announce", slash + 1)) return null;
        return announce.substring(0, slash + 1) + "scrape" + announce.substring(slash + 9);
    }

    public static String announceUrl(String url, byte[] hash, byte[] peerId, int port, long up, long down, long left,
                                     int event, int numwant) {
        StringBuilder u = new StringBuilder(url);
        u.append(url.indexOf('?') >= 0 ? '&' : '?');
        u.append("info_hash=").append(escape(hash));
        u.append("&peer_id=").append(escape(peerId));
        u.append("&port=").append(port);
        u.append("&uploaded=").append(up).append("&downloaded=").append(down).append("&left=").append(left);
        u.append("&compact=1&numwant=").append(numwant);
        if (event == EVENT_STARTED) u.append("&event=started");
        else if (event == EVENT_COMPLETED) u.append("&event=completed");
        else if (event == EVENT_STOPPED) u.append("&event=stopped");
        return u.toString();
    }

    @SuppressWarnings("unchecked")
    private static Result httpAnnounce(String url, byte[] hash, byte[] peerId, int port, long up, long down, long left,
                                       int event, int numwant, int budgetMs) throws IOException {
        Object o = Bencode.decode(get(announceUrl(url, hash, peerId, port, up, down, left, event, numwant), budgetMs));
        if (!(o instanceof Map)) throw new IOException("The tracker sent a bad answer");
        Map<String, Object> m = (Map<String, Object>) o;
        String fail = Bencode.str(m.get("failure reason"));
        if (fail != null) throw new IOException("Tracker says: " + fail);
        Result r = new Result();
        r.seeders = (int) Bencode.num(m.get("complete"), -1);
        r.leechers = (int) Bencode.num(m.get("incomplete"), -1);
        r.interval = (int) Bencode.num(m.get("interval"), 1800);
        Object peers = m.get("peers");
        if (peers instanceof byte[]) {
            compactPeers((byte[]) peers, 0, r.peers);
        } else if (peers instanceof List) {
            for (Object po : (List<Object>) peers) {
                if (!(po instanceof Map)) continue;
                Map<String, Object> pm = (Map<String, Object>) po;
                String ip = Bencode.str(pm.get("ip"));
                int pt = (int) Bencode.num(pm.get("port"), 0);
                if (ip == null || pt <= 0 || pt > 65535 || !ip.matches("\\d{1,3}(\\.\\d{1,3}){3}")) continue;
                try {
                    r.peers.add(new InetSocketAddress(InetAddress.getByName(ip), pt));
                } catch (IOException ignored) { }
            }
        }
        return r;
    }

    @SuppressWarnings("unchecked")
    private static Result httpScrape(String scrape, byte[] hash, int budgetMs) throws IOException {
        String u = scrape + (scrape.indexOf('?') >= 0 ? '&' : '?') + "info_hash=" + escape(hash);
        Object o = Bencode.decode(get(u, budgetMs));
        if (!(o instanceof Map)) throw new IOException("The tracker sent a bad answer");
        Object files = ((Map<String, Object>) o).get("files");
        if (!(files instanceof Map) || ((Map<String, Object>) files).isEmpty()) throw new IOException("The tracker does not know this torrent");
        Object first = ((Map<String, Object>) files).values().iterator().next();
        if (!(first instanceof Map)) throw new IOException("The tracker sent a bad answer");
        Map<String, Object> fm = (Map<String, Object>) first;
        Result r = new Result();
        r.seeders = (int) Bencode.num(fm.get("complete"), -1);
        r.leechers = (int) Bencode.num(fm.get("incomplete"), -1);
        return r;
    }

    private static byte[] get(String url, int budgetMs) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(Math.max(500, Math.min(budgetMs, 10000)));
            c.setReadTimeout(Math.max(500, Math.min(budgetMs, 15000)));
            c.setRequestProperty("User-Agent", "ClaudeTorrent/1.0");
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("The tracker answered with HTTP " + code);
            try (InputStream in = c.getInputStream()) {
                return readAll(in, 2 << 20);
            }
        } finally {
            c.disconnect();
        }
    }

    static byte[] readAll(InputStream in, int max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            if (out.size() > max) throw new IOException("The answer is too large");
        }
        return out.toByteArray();
    }

    static String escape(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 3);
        for (byte x : b) {
            int v = x & 0xff;
            if ((v >= '0' && v <= '9') || (v >= 'a' && v <= 'z') || (v >= 'A' && v <= 'Z') || v == '-' || v == '_' || v == '.' || v == '~') {
                sb.append((char) v);
            } else {
                sb.append('%').append(Character.toUpperCase(Character.forDigit(v >> 4, 16))).append(Character.toUpperCase(Character.forDigit(v & 15, 16)));
            }
        }
        return sb.toString();
    }

    static void compactPeers(byte[] b, int from, List<InetSocketAddress> out) {
        for (int i = from; i + 6 <= b.length; i += 6) {
            int port = ((b[i + 4] & 0xff) << 8) | (b[i + 5] & 0xff);
            if (port == 0) continue;
            try {
                out.add(new InetSocketAddress(InetAddress.getByAddress(new byte[] {b[i], b[i + 1], b[i + 2], b[i + 3]}), port));
            } catch (IOException ignored) { }
        }
    }

    // ---------- UDP (BEP 15) ----------

    public static byte[] connectPacket(int txid) {
        return ByteBuffer.allocate(16).putLong(UDP_MAGIC).putInt(0).putInt(txid).array();
    }

    public static byte[] announcePacket(long connId, int txid, byte[] hash, byte[] peerId, long down, long left, long up,
                                        int event, int key, int numwant, int port) {
        ByteBuffer b = ByteBuffer.allocate(98);
        b.putLong(connId).putInt(1).putInt(txid).put(hash).put(peerId);
        b.putLong(down).putLong(left).putLong(up);
        b.putInt(event).putInt(0).putInt(key).putInt(numwant).putShort((short) port);
        return b.array();
    }

    public static byte[] scrapePacket(long connId, int txid, byte[] hash) {
        return ByteBuffer.allocate(36).putLong(connId).putInt(2).putInt(txid).put(hash).array();
    }

    private static Result udp(String url, byte[] hash, byte[] peerId, int port, long up, long down, long left,
                              int event, int numwant, int budgetMs, boolean scrapeOnly) throws IOException {
        URI uri;
        try {
            uri = new URI(url);
        } catch (Exception e) {
            throw new IOException("Bad tracker address");
        }
        if (uri.getHost() == null || uri.getPort() <= 0) throw new IOException("Bad tracker address");
        long deadline = System.currentTimeMillis() + budgetMs;
        InetSocketAddress addr = new InetSocketAddress(InetAddress.getByName(uri.getHost()), uri.getPort());
        try (DatagramSocket s = new DatagramSocket()) {
            int tx = RND.nextInt();
            ByteBuffer cr = exchange(s, addr, connectPacket(tx), 0, tx, 16, deadline);
            long connId = cr.getLong(8);
            Result r = new Result();
            tx = RND.nextInt();
            if (scrapeOnly) {
                ByteBuffer sr = exchange(s, addr, scrapePacket(connId, tx, hash), 2, tx, 20, deadline);
                r.seeders = sr.getInt(8);
                r.leechers = sr.getInt(16);
                return r;
            }
            ByteBuffer ar = exchange(s, addr, announcePacket(connId, tx, hash, peerId, down, left, up, event, RND.nextInt(), numwant, port), 1, tx, 20, deadline);
            r.interval = ar.getInt(8);
            r.leechers = ar.getInt(12);
            r.seeders = ar.getInt(16);
            compactPeers(ar.array(), 20, r.peers);
            return r;
        }
    }

    /** Sends a request and waits for the matching answer. Waits 15 x 2^n seconds, two tries at most. */
    private static ByteBuffer exchange(DatagramSocket s, InetSocketAddress addr, byte[] req, int action, int txid,
                                       int minLen, long deadline) throws IOException {
        for (int n = 0; n < 2; n++) {
            long tryEnd = Math.min(deadline, System.currentTimeMillis() + (15000L << n));
            if (tryEnd - System.currentTimeMillis() < 50) break;
            s.send(new DatagramPacket(req, req.length, addr));
            while (true) {
                long wait = tryEnd - System.currentTimeMillis();
                if (wait <= 0) break;
                s.setSoTimeout((int) wait);
                byte[] buf = new byte[4096];
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    s.receive(p);
                } catch (SocketTimeoutException e) {
                    break;
                }
                if (p.getLength() < 8) continue;
                ByteBuffer b = ByteBuffer.wrap(java.util.Arrays.copyOf(buf, p.getLength()));
                if (b.getInt(4) != txid) continue;
                if (b.getInt(0) == 3) throw new IOException("Tracker says: " + new String(buf, 8, p.getLength() - 8, StandardCharsets.UTF_8));
                if (b.getInt(0) == action && p.getLength() >= minLen) return b;
            }
        }
        throw new SocketTimeoutException("The tracker did not answer in time");
    }
}
