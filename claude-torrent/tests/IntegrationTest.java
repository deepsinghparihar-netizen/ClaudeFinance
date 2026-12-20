import java.io.File;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import org.claudetorrent.Bencode;
import org.claudetorrent.DiskStorage;
import org.claudetorrent.Download;
import org.claudetorrent.Magnet;
import org.claudetorrent.Meta;
import org.claudetorrent.Storage;
import org.claudetorrent.Tracker;
import org.claudetorrent.Trackers;

/**
 * Local end-to-end tests. Nothing here needs the internet:
 * a web server with Range support acts as the web seed, a small peer acts as the swarm,
 * and small HTTP and UDP trackers hand out that peer's address.
 */
public final class IntegrationTest {
    static File work;
    static final AtomicInteger rangeRequests = new AtomicInteger();

    public static void main(String[] a) throws Exception {
        work = java.nio.file.Files.createTempDirectory("ct-int").toFile();
        Trackers.current = new String[0];
        try {
            webSeedDownload();
            peerDownload();
            magnetDownload();
            udpTracker();
            directDownload();
        } finally {
            T.wipe(work);
        }
        T.done("Integration tests");
        System.exit(0);
    }

    static Storage.Factory into(final File dir) {
        return new Storage.Factory() {
            @Override public Storage open(Meta meta) {
                return new DiskStorage(dir, meta);
            }
        };
    }

    static boolean waitFor(Download d, int state, int seconds) throws Exception {
        long end = System.currentTimeMillis() + seconds * 1000L;
        while (System.currentTimeMillis() < end) {
            if (d.state == state) return true;
            if (d.state == Download.ERROR) return false;
            Thread.sleep(50);
        }
        return false;
    }

    static HttpServer fileServer(final File root) throws Exception {
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.setExecutor(Executors.newCachedThreadPool());
        s.createContext("/", new HttpHandler() {
            @Override public void handle(HttpExchange x) throws java.io.IOException {
                File f = new File(root, x.getRequestURI().getPath());
                if (!f.isFile()) {
                    x.sendResponseHeaders(404, -1);
                    return;
                }
                String range = x.getRequestHeaders().getFirst("Range");
                long from = 0, to = f.length() - 1;
                int code = 200;
                if (range != null && range.startsWith("bytes=")) {
                    String[] p = range.substring(6).split("-", 2);
                    from = Long.parseLong(p[0]);
                    if (p.length > 1 && !p[1].isEmpty()) to = Long.parseLong(p[1]);
                    code = 206;
                    rangeRequests.incrementAndGet();
                    if (from >= f.length()) {
                        x.sendResponseHeaders(416, -1);
                        return;
                    }
                    x.getResponseHeaders().set("Content-Range", "bytes " + from + "-" + to + "/" + f.length());
                }
                byte[] buf = new byte[(int) (to - from + 1)];
                try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
                    r.seek(from);
                    r.readFully(buf);
                }
                x.sendResponseHeaders(code, buf.length);
                try (OutputStream o = x.getResponseBody()) {
                    o.write(buf);
                }
            }
        });
        s.start();
        return s;
    }

    static void webSeedDownload() throws Exception {
        System.out.println("Web seed download from a local server");
        File src = new File(work, "ws-src"), dst = new File(work, "ws-dst");
        HttpServer server = fileServer(src);
        String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        byte[] torrent = T.makeTorrent(src, "web set", new String[] {"first file.bin", "deep/second.bin", "third.txt"},
                new int[] {300000, 123457, 4000}, 32768, null, base, 11);
        Meta meta = Meta.fromTorrent(torrent);
        Download d = new Download(meta);
        d.storageFactory = into(dst);
        long t0 = System.currentTimeMillis();
        d.start();
        T.ok(waitFor(d, Download.FINISHED, 30), "download from the web seed reaches Finished");
        d.join();
        T.eq(d.piecesDone(), meta.numPieces, "every piece passed the SHA-1 check (" + meta.numPieces + " pieces)");
        T.ok(T.sameTree(new File(src, "web set"), new File(dst, "web set")), "saved files are identical to the originals");
        T.ok(rangeRequests.get() >= meta.numPieces, "pieces came through HTTP Range requests (" + rangeRequests.get() + " requests)");
        System.out.println("        " + meta.totalSize + " bytes in " + (System.currentTimeMillis() - t0) + " ms");

        // Resume: damage one piece on disk, re-check, and only that piece is fetched again.
        try (RandomAccessFile r = new RandomAccessFile(new File(dst, "web set/first file.bin"), "rw")) {
            r.seek(40000);
            r.write(new byte[] {1, 2, 3, 4});
        }
        int before = rangeRequests.get();
        Download again = new Download(Meta.fromTorrent(torrent));
        again.storageFactory = into(dst);
        again.start();
        T.ok(waitFor(again, Download.FINISHED, 30), "re-check finds the damaged piece and the download finishes again");
        again.join();
        T.eq(rangeRequests.get() - before, 1, "only the one damaged piece was fetched again");
        T.ok(T.sameTree(new File(src, "web set"), new File(dst, "web set")), "files are identical after the repair");

        // File selection: only the last file is ticked.
        File dst2 = new File(work, "ws-dst2");
        Download part = new Download(Meta.fromTorrent(torrent));
        part.selected = new boolean[] {false, false, true};
        part.storageFactory = into(dst2);
        part.start();
        T.ok(waitFor(part, Download.FINISHED, 30), "download with only one file ticked finishes");
        part.join();
        T.ok(part.piecesDone() < meta.numPieces, "pieces of unticked files were skipped (" + part.piecesDone() + " of " + meta.numPieces + " fetched)");
        T.ok(T.sameTree(new File(src, "web set/third.txt"), new File(dst2, "web set/third.txt")), "the ticked file is complete");
        server.stop(0);
    }

    /** An HTTP tracker that always answers with one peer, in compact form. */
    static HttpServer tracker(final int peerPort, final AtomicInteger hits) throws Exception {
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.createContext("/announce", new HttpHandler() {
            @Override public void handle(HttpExchange x) throws java.io.IOException {
                hits.incrementAndGet();
                Map<String, Object> m = new HashMap<>();
                m.put("interval", 1800L);
                m.put("complete", 1L);
                m.put("incomplete", 0L);
                m.put("peers", new byte[] {127, 0, 0, 1, (byte) (peerPort >> 8), (byte) peerPort});
                byte[] body = Bencode.encode(m);
                x.sendResponseHeaders(200, body.length);
                try (OutputStream o = x.getResponseBody()) {
                    o.write(body);
                }
            }
        });
        s.start();
        return s;
    }

    static void peerDownload() throws Exception {
        System.out.println("Peer download through a local tracker and a local peer");
        File src = new File(work, "p-src"), dst = new File(work, "p-dst");
        byte[] torrent = T.makeTorrent(src, "peer set", new String[] {"a.bin", "b/c.bin"}, new int[] {700000, 250001}, 65536, "http://placeholder/announce", null, 22);
        Meta meta = Meta.fromTorrent(torrent);
        TestSeeder seeder = new TestSeeder(meta, src, 3);
        AtomicInteger hits = new AtomicInteger();
        HttpServer tr = tracker(seeder.port(), hits);
        meta.trackers.clear();
        meta.trackers.add("http://127.0.0.1:" + tr.getAddress().getPort() + "/announce");
        Download d = new Download(meta);
        d.storageFactory = into(dst);
        d.start();
        T.ok(waitFor(d, Download.FINISHED, 40), "download from a peer reaches Finished");
        d.join();
        T.ok(hits.get() >= 1, "the HTTP tracker was asked for peers");
        T.eq(d.seeds(), 1, "seed count read from the tracker");
        T.ok(seeder.sentBad, "the peer sent one damaged piece on purpose");
        T.ok(T.sameTree(new File(src, "peer set"), new File(dst, "peer set")), "the damaged piece was caught, fetched again, and the files are identical");
        tr.stop(0);
        seeder.server.close();
    }

    static void magnetDownload() throws Exception {
        System.out.println("Magnet link: metadata from a peer, then the download");
        File src = new File(work, "m-src"), dst = new File(work, "m-dst");
        // Many small files make the info dictionary larger than one 16 KB metadata piece.
        String[] paths = new String[400];
        int[] sizes = new int[400];
        for (int i = 0; i < 400; i++) {
            paths[i] = "folder " + (i % 7) + "/file number " + i + " with a long name.dat";
            sizes[i] = 500 + i;
        }
        Meta meta = Meta.fromTorrent(T.makeTorrent(src, "magnet set", paths, sizes, 16384, null, null, 33));
        T.ok(meta.infoBytes.length > 16384, "the info dictionary spans several metadata pieces (" + meta.infoBytes.length + " bytes)");
        TestSeeder seeder = new TestSeeder(meta, src, -1);
        HttpServer tr = tracker(seeder.port(), new AtomicInteger());
        Magnet mg = Magnet.parse("magnet:?xt=urn:btih:" + Meta.hex(meta.infoHash) + "&dn=magnet+set&tr=http%3A%2F%2F127.0.0.1%3A" + tr.getAddress().getPort() + "%2Fannounce");

        Download probe = new Download(mg);
        probe.metaOnly = true;
        probe.start();
        T.ok(waitFor(probe, Download.READY, 30), "metadata arrives through ut_metadata");
        probe.join();
        T.ok(probe.meta != null && probe.meta.files.size() == 400, "the fetched metadata lists all 400 files");
        T.ok(seeder.metadataPiecesServed >= 2, "it came in 16 KB pieces (" + seeder.metadataPiecesServed + " served)");

        Download d = new Download(mg);
        d.storageFactory = into(dst);
        d.start();
        T.ok(waitFor(d, Download.FINISHED, 40), "magnet download reaches Finished");
        d.join();
        T.ok(T.sameTree(new File(src, "magnet set"), new File(dst, "magnet set")), "saved files are identical to the originals");
        T.eq(Meta.hex(Meta.fromTorrent(d.meta.toTorrentBytes()).infoHash), Meta.hex(meta.infoHash), "the .torrent saved for resume has the same info hash");
        tr.stop(0);
        seeder.server.close();
    }

    static void udpTracker() throws Exception {
        System.out.println("UDP tracker exchange against a local UDP tracker");
        final DatagramSocket s = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"));
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    while (true) {
                        byte[] buf = new byte[512];
                        DatagramPacket p = new DatagramPacket(buf, buf.length);
                        s.receive(p);
                        ByteBuffer in = ByteBuffer.wrap(buf, 0, p.getLength());
                        ByteBuffer out;
                        int action = in.getInt(8), tx = in.getInt(12);
                        if (action == 0 && in.getLong(0) == 0x41727101980L && p.getLength() == 16) {
                            out = ByteBuffer.allocate(16).putInt(0).putInt(tx).putLong(0xCAFEL);
                        } else if (action == 1 && in.getLong(0) == 0xCAFEL && p.getLength() == 98) {
                            out = ByteBuffer.allocate(32).putInt(1).putInt(tx).putInt(900).putInt(4).putInt(12)
                                    .put(new byte[] {10, 0, 0, 1, 0x1a, (byte) 0xe1, 10, 0, 0, 2, 0x1a, (byte) 0xe2});
                        } else if (action == 2 && in.getLong(0) == 0xCAFEL) {
                            out = ByteBuffer.allocate(20).putInt(2).putInt(tx).putInt(12).putInt(99).putInt(4);
                        } else {
                            continue;
                        }
                        s.send(new DatagramPacket(out.array(), out.capacity(), p.getSocketAddress()));
                    }
                } catch (Exception ignored) { }
            }
        });
        t.setDaemon(true);
        t.start();
        String url = "udp://127.0.0.1:" + s.getLocalPort() + "/announce";
        byte[] hash = new byte[20], pid = new byte[20];
        Tracker.Result r = Tracker.announce(url, hash, pid, 6881, 0, 0, 100, Tracker.EVENT_STARTED, 50, 5000);
        T.eq(r.seeders, 12, "announce: seeders");
        T.eq(r.leechers, 4, "announce: leechers");
        T.eq(r.interval, 900, "announce: interval");
        T.eq(r.peers.toString(), "[/10.0.0.1:6881, /10.0.0.2:6882]", "announce: compact peer list");
        Tracker.Result h = Tracker.health(url, hash, pid, 5000);
        T.eq(h.seeders + "/" + h.leechers, "12/4", "scrape: seeders and leechers");
        s.close();
        long t0 = System.currentTimeMillis();
        boolean threw = false;
        try {
            Tracker.health("udp://127.0.0.1:9/announce", hash, pid, 1500);
        } catch (java.io.IOException e) {
            threw = true;
        }
        T.ok(threw && System.currentTimeMillis() - t0 < 4000, "a silent tracker gives up inside its time budget");
    }

    static void directDownload() throws Exception {
        System.out.println("Plain web file with resume");
        File src = new File(work, "d-src"), dst = new File(work, "d-dst");
        T.makeTorrent(src, "x", new String[] {"book.epub"}, new int[] {555555}, 65536, null, null, 44);
        HttpServer server = fileServer(src);
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/x/book.epub";
        dst.mkdirs();
        byte[] all = java.nio.file.Files.readAllBytes(new File(src, "x/book.epub").toPath());
        java.nio.file.Files.write(new File(dst, "book.epub").toPath(), java.util.Arrays.copyOf(all, 200000));
        Download d = new Download(url, "book.epub", -1);
        d.storageFactory = into(dst);
        d.start();
        T.ok(waitFor(d, Download.FINISHED, 30), "web file download reaches Finished");
        d.join();
        T.ok(java.util.Arrays.equals(all, java.nio.file.Files.readAllBytes(new File(dst, "book.epub").toPath())), "it resumed from byte 200000 and the file is identical");
        server.stop(0);
    }
}
