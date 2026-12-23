package org.claudetorrent;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A small client for the mainline DHT (BEP 5). It only asks: each lookup walks towards the info hash
 * with get_peers queries and collects the peers that nodes report. It keeps no routing table beyond a
 * short list of nodes that answered, which the next lookup starts from.
 */
public final class Dht {
    /** Well-known entry points. Each is a public bootstrap node run by a BitTorrent client project. */
    public static volatile String[] bootstrap = {
        "router.bittorrent.com:6881",
        "dht.transmissionbt.com:6881",
        "router.utorrent.com:6881",
        "dht.libtorrent.org:25401",
    };
    public static volatile boolean enabled = true;

    private static final SecureRandom RND = new SecureRandom();
    private static final byte[] NODE_ID = new byte[20];
    private static final List<Node> KNOWN = new ArrayList<>();
    private static final int ALPHA = 8, MAX_QUERIES = 160;

    static {
        RND.nextBytes(NODE_ID);
    }

    static final class Node {
        final byte[] id;                 // null for a bootstrap address
        final InetSocketAddress addr;
        boolean asked, answered;
        byte[] token;

        Node(byte[] id, InetSocketAddress addr) {
            this.id = id;
            this.addr = addr;
        }
    }

    public static final class Found {
        public final List<InetSocketAddress> peers = new ArrayList<>();
        public int nodesAsked, nodesAnswered;
    }

    private Dht() { }

    /**
     * Looks for peers of one torrent. Returns what was found inside the time budget.
     * When announcePort is above zero, the closest nodes are also told that we are a peer on that port.
     */
    public static Found lookup(final byte[] infoHash, int budgetMs, int announcePort) {
        Found out = new Found();
        if (!enabled) return out;
        long deadline = System.currentTimeMillis() + budgetMs;
        List<Node> list = new ArrayList<>();
        Set<InetSocketAddress> seenNodes = new HashSet<>();
        Set<InetSocketAddress> seenPeers = new HashSet<>();
        synchronized (KNOWN) {
            for (Node n : KNOWN) if (seenNodes.add(n.addr)) list.add(new Node(n.id, n.addr));
        }
        for (String b : bootstrap) {
            try {
                int c = b.lastIndexOf(':');
                InetSocketAddress a = new InetSocketAddress(InetAddress.getByName(b.substring(0, c)), Integer.parseInt(b.substring(c + 1)));
                if (seenNodes.add(a)) list.add(new Node(null, a));
            } catch (Exception e) {
                // a bootstrap name that does not resolve is skipped
            }
        }
        if (list.isEmpty()) return out;
        Comparator<Node> byDistance = new Comparator<Node>() {
            @Override public int compare(Node a, Node b) {
                if (a.id == null || b.id == null) return a.id == null ? (b.id == null ? 0 : 1) : -1;
                for (int i = 0; i < 20; i++) {
                    int x = (a.id[i] ^ infoHash[i]) & 0xff, y = (b.id[i] ^ infoHash[i]) & 0xff;
                    if (x != y) return x < y ? -1 : 1;
                }
                return 0;
            }
        };
        DatagramSocket sock = null;
        try {
            sock = new DatagramSocket();
            Map<String, Node> waiting = new HashMap<>();
            Map<String, Long> sentAt = new HashMap<>();
            byte[] buf = new byte[2048];
            int tx = RND.nextInt(60000);
            while (System.currentTimeMillis() < deadline) {
                // Forget queries that got no answer in two seconds.
                long now = System.currentTimeMillis();
                for (String k : new ArrayList<>(sentAt.keySet())) {
                    if (now - sentAt.get(k) > 2000) {
                        sentAt.remove(k);
                        waiting.remove(k);
                    }
                }
                Collections.sort(list, byDistance);
                // Ask the closest nodes not yet asked. Stop once the 8 closest known nodes have all answered.
                boolean settled = true;
                int rank = 0;
                for (Node n : list) {
                    if (n.id == null) continue;
                    if (rank++ >= 8) break;
                    if (!n.answered) settled = false;
                }
                if (rank == 0) settled = false;
                for (Node n : list) {
                    if (waiting.size() >= ALPHA || out.nodesAsked >= MAX_QUERIES) break;
                    if (n.asked) continue;
                    n.asked = true;
                    String t = tid(tx++);
                    Map<String, Object> a = new HashMap<>();
                    a.put("id", NODE_ID);
                    a.put("info_hash", infoHash);
                    send(sock, n.addr, query(t, "get_peers", a));
                    waiting.put(t, n);
                    sentAt.put(t, now);
                    out.nodesAsked++;
                }
                if (waiting.isEmpty()) {
                    if (settled || out.nodesAsked >= MAX_QUERIES) break;
                    boolean any = false;
                    for (Node n : list) if (!n.asked) any = true;
                    if (!any) break;
                    continue;
                }
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                sock.setSoTimeout((int) Math.max(1, Math.min(500, deadline - System.currentTimeMillis())));
                try {
                    sock.receive(p);
                } catch (SocketTimeoutException e) {
                    continue;
                }
                Map<String, Object> m = decode(buf, p.getLength());
                if (m == null) continue;
                Object to = m.get("t");
                String t = to instanceof byte[] ? new String((byte[]) to, StandardCharsets.ISO_8859_1) : null;
                Node from = t == null ? null : waiting.remove(t);
                if (from == null) continue;
                sentAt.remove(t);
                Object ro = m.get("r");
                if (!(ro instanceof Map)) continue;
                @SuppressWarnings("unchecked") Map<String, Object> r = (Map<String, Object>) ro;
                from.answered = true;
                out.nodesAnswered++;
                Object tok = r.get("token");
                if (tok instanceof byte[]) from.token = (byte[]) tok;
                Object values = r.get("values");
                if (values instanceof List) {
                    for (Object v : (List<?>) values) {
                        if (!(v instanceof byte[])) continue;
                        byte[] b = (byte[]) v;
                        if (b.length != 6) continue;
                        InetSocketAddress a = address(b, 0);
                        if (a != null && seenPeers.add(a)) out.peers.add(a);
                    }
                }
                Object nodes = r.get("nodes");
                if (nodes instanceof byte[]) {
                    byte[] b = (byte[]) nodes;
                    for (int i = 0; i + 26 <= b.length && list.size() < 600; i += 26) {
                        InetSocketAddress a = address(b, i + 20);
                        if (a != null && seenNodes.add(a)) list.add(new Node(Arrays.copyOfRange(b, i, i + 20), a));
                    }
                }
                if (out.peers.size() >= 200) break;
            }
            Collections.sort(list, byDistance);
            if (announcePort > 0) {
                int told = 0;
                for (Node n : list) {
                    if (told >= 8) break;
                    if (n.token == null) continue;
                    Map<String, Object> a = new HashMap<>();
                    a.put("id", NODE_ID);
                    a.put("info_hash", infoHash);
                    a.put("port", (long) announcePort);
                    a.put("token", n.token);
                    send(sock, n.addr, query(tid(tx++), "announce_peer", a));
                    told++;
                }
            }
            synchronized (KNOWN) {
                KNOWN.clear();
                for (Node n : list) {
                    if (KNOWN.size() >= 40) break;
                    if (n.answered && n.id != null) KNOWN.add(n);
                }
            }
        } catch (IOException e) {
            // no network: the lookup simply finds nothing
        } finally {
            if (sock != null) sock.close();
        }
        return out;
    }

    /** Forgets the remembered nodes. Used by the tests. */
    public static void reset() {
        synchronized (KNOWN) {
            KNOWN.clear();
        }
    }

    private static String tid(int n) {
        return new String(new byte[] {(byte) (n >> 8), (byte) n}, StandardCharsets.ISO_8859_1);
    }

    static byte[] query(String t, String name, Map<String, Object> args) {
        Map<String, Object> m = new HashMap<>();
        m.put("t", t.getBytes(StandardCharsets.ISO_8859_1));
        m.put("y", "q");
        m.put("q", name);
        m.put("a", args);
        return Bencode.encode(m);
    }

    private static void send(DatagramSocket s, InetSocketAddress to, byte[] data) {
        try {
            s.send(new DatagramPacket(data, data.length, to));
        } catch (Exception e) {
            // an address that cannot be reached is skipped
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> decode(byte[] buf, int len) {
        try {
            Object o = Bencode.decode(Arrays.copyOf(buf, len));
            return o instanceof Map ? (Map<String, Object>) o : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static InetSocketAddress address(byte[] b, int off) {
        try {
            int port = ((b[off + 4] & 0xff) << 8) | (b[off + 5] & 0xff);
            if (port == 0) return null;
            return new InetSocketAddress(InetAddress.getByAddress(Arrays.copyOfRange(b, off, off + 4)), port);
        } catch (Exception e) {
            return null;
        }
    }
}
