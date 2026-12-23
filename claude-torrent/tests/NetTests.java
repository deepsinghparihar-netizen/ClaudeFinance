import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.claudetorrent.Bencode;
import org.claudetorrent.Config;
import org.claudetorrent.Dht;
import org.claudetorrent.DiskStorage;
import org.claudetorrent.Download;
import org.claudetorrent.Listener;
import org.claudetorrent.Meta;
import org.claudetorrent.Storage;
import org.claudetorrent.Trackers;

/** Local tests for the DHT lookup and for peers that connect to us. Nothing here needs the internet. */
public class NetTests {
    public static void main(String[] args) throws Exception {
        dht();
        incoming();
        T.done("Network tests");
        System.exit(0);
    }

    /** A pretend DHT node: answers get_peers with either closer nodes or peers, and records announce_peer. */
    static final class FakeNode extends Thread {
        final DatagramSocket sock = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"));
        final byte[] id = new byte[20];
        byte[] nodes, value;
        volatile long announcedPort = -1;
        volatile boolean tokenMatched;
        volatile int queries;

        FakeNode(int fill) throws Exception {
            Arrays.fill(id, (byte) fill);
            setDaemon(true);
        }

        @Override public void run() {
            byte[] buf = new byte[2048];
            while (true) {
                try {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    sock.receive(p);
                    @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) Bencode.decode(Arrays.copyOf(buf, p.getLength()));
                    @SuppressWarnings("unchecked") Map<String, Object> a = (Map<String, Object>) m.get("a");
                    String q = new String((byte[]) m.get("q"));
                    queries++;
                    if (q.equals("announce_peer")) {
                        announcedPort = (Long) a.get("port");
                        tokenMatched = Arrays.equals((byte[]) a.get("token"), "tok".getBytes());
                        continue;
                    }
                    Map<String, Object> r = new HashMap<>();
                    r.put("id", id);
                    r.put("token", "tok".getBytes());
                    if (nodes != null) r.put("nodes", nodes);
                    if (value != null) {
                        List<Object> vs = new ArrayList<>();
                        vs.add(value);
                        r.put("values", vs);
                    }
                    Map<String, Object> out = new HashMap<>();
                    out.put("t", m.get("t"));
                    out.put("y", "r".getBytes());
                    out.put("r", r);
                    byte[] data = Bencode.encode(out);
                    sock.send(new DatagramPacket(data, data.length, p.getSocketAddress()));
                } catch (Exception e) {
                    return;
                }
            }
        }
    }

    static void dht() throws Exception {
        System.out.println("DHT lookup against two local nodes");
        byte[] hash = new byte[20];
        Arrays.fill(hash, (byte) 0x11);
        FakeNode far = new FakeNode(0xEE), near = new FakeNode(0x10);
        ByteBuffer compact = ByteBuffer.allocate(26);
        compact.put(near.id).put(new byte[] {127, 0, 0, 1}).putShort((short) near.sock.getLocalPort());
        far.nodes = compact.array();
        near.value = new byte[] {10, 1, 2, 3, 0x1A, (byte) 0xE1};
        far.start();
        near.start();
        Dht.reset();
        Dht.bootstrap = new String[] {"127.0.0.1:" + far.sock.getLocalPort()};
        long t0 = System.currentTimeMillis();
        Dht.Found f = Dht.lookup(hash, 8000, 7001);
        long took = System.currentTimeMillis() - t0;
        T.eq(f.peers.size(), 1, "one peer found by following a node to a closer node");
        T.ok(!f.peers.isEmpty() && f.peers.get(0).equals(new InetSocketAddress(InetAddress.getByAddress(new byte[] {10, 1, 2, 3}), 6881)), "the peer address and port are decoded correctly");
        T.eq(f.nodesAnswered, 2, "both nodes answered");
        T.ok(took < 4000, "the lookup stops by itself once the closest nodes have answered (" + took + " ms)");
        Thread.sleep(300);
        T.eq(near.announcedPort, 7001L, "the closest node was told our port");
        T.ok(near.tokenMatched, "the announce carried the token that node gave us");
        Dht.bootstrap = new String[] {"127.0.0.1:9"};
        Dht.reset();
        t0 = System.currentTimeMillis();
        Dht.Found none = Dht.lookup(hash, 2500, 0);
        T.ok(none.peers.isEmpty() && System.currentTimeMillis() - t0 < 4000, "a silent bootstrap node ends inside the time budget");
    }

    static void incoming() throws Exception {
        System.out.println("A peer that connects to us");
        Dht.enabled = false;
        Trackers.current = new String[0];
        File base = Files.createTempDirectory("ct-net").toFile();
        File src = new File(base, "src"), dst = new File(base, "dst");
        String[] paths = {"a.bin", "sub/b.bin"};
        int[] sizes = {150000, 70001};
        byte[] torrent = T.makeTorrent(src, "Incoming", paths, sizes, 32768, null, null, 77);
        final Meta meta = Meta.fromTorrent(torrent);
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        for (String p : paths) all.write(Files.readAllBytes(new File(new File(src, "Incoming"), p).toPath()));
        final byte[] data = all.toByteArray();

        int port = Listener.start(17881);
        T.ok(port >= 17881 && Config.listenPort == port, "the listener found a port (" + port + ")");
        Download d = new Download(meta);
        final File into = dst;
        d.storageFactory = new Storage.Factory() {
            @Override public Storage open(Meta m) throws java.io.IOException {
                return new DiskStorage(into, m);
            }
        };
        d.sequential = true;
        d.start();
        Thread.sleep(1500);

        Socket wrong = new Socket("127.0.0.1", port);
        byte[] bad = new byte[68];
        bad[0] = 19;
        System.arraycopy("BitTorrent protocol".getBytes(), 0, bad, 1, 19);
        wrong.getOutputStream().write(bad);
        wrong.setSoTimeout(5000);
        T.eq(wrong.getInputStream().read(), -1, "a peer asking for an unknown torrent is hung up on");
        wrong.close();

        Socket s = new Socket("127.0.0.1", port);
        s.setSoTimeout(20000);
        DataOutputStream out = new DataOutputStream(s.getOutputStream());
        DataInputStream in = new DataInputStream(s.getInputStream());
        byte[] hs = new byte[68];
        hs[0] = 19;
        System.arraycopy("BitTorrent protocol".getBytes(), 0, hs, 1, 19);
        System.arraycopy(meta.infoHash, 0, hs, 28, 20);
        Arrays.fill(hs, 48, 68, (byte) 'Z');
        out.write(hs);
        byte[] back = new byte[68];
        in.readFully(back);
        T.ok(Arrays.equals(Arrays.copyOfRange(back, 28, 48), meta.infoHash), "our side answers the handshake with the same info hash");
        byte[] bits = new byte[(meta.numPieces + 7) / 8];
        for (int i = 0; i < meta.numPieces; i++) bits[i / 8] |= (byte) (0x80 >> (i % 8));
        out.writeInt(1 + bits.length);
        out.write(5);
        out.write(bits);
        out.writeInt(1);
        out.write(1); // unchoke
        out.flush();
        List<Integer> order = new ArrayList<>();
        long end = System.currentTimeMillis() + 30000;
        try {
            while (d.state != Download.FINISHED && System.currentTimeMillis() < end) {
                int len = in.readInt();
                if (len == 0) continue;
                byte[] body = new byte[len];
                in.readFully(body);
                if (body[0] != 6) continue;
                ByteBuffer b = ByteBuffer.wrap(body, 1, 12);
                int idx = b.getInt(), begin = b.getInt(), n = b.getInt();
                if (order.isEmpty() || order.get(order.size() - 1) != idx) order.add(idx);
                long at = (long) idx * meta.pieceLength + begin;
                out.writeInt(9 + n);
                out.write(7);
                out.writeInt(idx);
                out.writeInt(begin);
                out.write(data, (int) at, n);
                out.flush();
            }
        } catch (java.io.IOException e) {
            // our side closes the connection when it has finished
        }
        for (int i = 0; i < 50 && d.state != Download.FINISHED; i++) Thread.sleep(100);
        T.eq(d.state, Download.FINISHED, "the download finished from a peer that dialled in");
        T.ok(T.sameTree(new File(src, "Incoming"), new File(dst, "Incoming")), "the files are identical");
        boolean rising = true;
        for (int i = 1; i < order.size(); i++) if (order.get(i) < order.get(i - 1)) rising = false;
        T.ok(rising && order.size() == meta.numPieces, "in-order mode asked for the pieces first to last");
        Listener.stop();
        T.wipe(base);
    }
}
