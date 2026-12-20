import java.io.File;

import org.claudetorrent.DiskStorage;
import org.claudetorrent.Download;
import org.claudetorrent.Magnet;
import org.claudetorrent.Meta;
import org.claudetorrent.Search;
import org.claudetorrent.Storage;
import org.claudetorrent.Tracker;
import org.claudetorrent.Trackers;

/**
 * Real swarm test: the built-in trackers, then the Debian network installer from real peers.
 * Usage: java PeerLiveTest [seconds]   (default 150; the download stops at the time limit or when it finishes)
 */
public final class PeerLiveTest {
    public static void main(String[] a) throws Exception {
        int limit = a.length > 0 ? Integer.parseInt(a[0]) : 150;
        File work = java.nio.file.Files.createTempDirectory("ct-peer").toFile();
        Search.cacheDir = new File(work, "cache");
        Search.Result pick = null;
        for (Search.Result r : Search.run("debian netinst", Search.SOFTWARE).results) {
            if (r.source.equals("Open-source releases") && r.title.contains("netinst") && !r.title.contains("edu") && !r.title.contains("mac")) pick = r;
        }
        T.ok(pick != null, "found the Debian network installer on the official page");
        Meta meta = Meta.fromTorrent(Search.fetch(pick.torrentUrl, 4 << 20, 15000, 0));
        System.out.println("        " + meta.name + ", " + meta.totalSize + " bytes, " + meta.numPieces + " pieces, trackers " + meta.trackers);

        System.out.println("Built-in trackers, asked about this torrent");
        int answered = 0;
        for (String t : Trackers.DEFAULTS) {
            try {
                Tracker.Result r = Tracker.health(t, meta.infoHash, new byte[20], 6000);
                System.out.println("        answers   " + t + "  seeds " + r.seeders + " peers " + r.leechers);
                answered++;
            } catch (Exception e) {
                System.out.println("        no answer " + t + "  (" + e.getMessage() + ")");
            }
        }
        T.ok(answered > 0, answered + " of " + Trackers.DEFAULTS.length + " built-in trackers answered");

        System.out.println("Magnet link to metadata from real peers");
        Magnet mg = Magnet.parse(meta.magnet());
        Download probe = new Download(mg);
        probe.metaOnly = true;
        long m0 = System.currentTimeMillis();
        probe.start();
        while (probe.state == Download.METADATA && System.currentTimeMillis() - m0 < 60000) Thread.sleep(200);
        probe.stop(Download.PAUSED);
        T.ok(probe.meta != null && Meta.hex(probe.meta.infoHash).equals(Meta.hex(meta.infoHash)),
                "metadata fetched from the swarm in " + (System.currentTimeMillis() - m0) / 1000.0 + " s and its SHA-1 matches");

        System.out.println("Download from real peers");
        final File dst = new File(work, "dl");
        Download d = new Download(meta);
        d.storageFactory = new Storage.Factory() {
            @Override public Storage open(Meta m) {
                return new DiskStorage(dst, m);
            }
        };
        long t0 = System.currentTimeMillis();
        d.start();
        long peak = 0;
        int peers = 0;
        while (d.state != Download.FINISHED && d.state != Download.ERROR && System.currentTimeMillis() - t0 < limit * 1000L) {
            Thread.sleep(5000);
            peak = Math.max(peak, d.speedDown());
            peers = Math.max(peers, d.connectedPeers());
            System.out.println("        " + Download.label(d.state) + " " + String.format("%.1f", d.progress() * 100) + "%  " + d.speedDown() / 1024 + " KB/s down  "
                    + d.speedUp() / 1024 + " KB/s up  peers " + d.connectedPeers() + "  seeds " + d.seeds() + "  time left " + d.eta() + " s");
        }
        long ms = System.currentTimeMillis() - t0;
        boolean finished = d.state == Download.FINISHED;
        long done = d.doneBytes;
        int pieces = d.piecesDone();
        d.stop(Download.PAUSED);
        d.join();
        System.out.println("        " + (finished ? "finished" : "stopped at the time limit") + ": " + pieces + " of " + meta.numPieces + " pieces verified, "
                + done / 1048576 + " MB in " + ms / 1000 + " s, average " + done / 1024 * 1000 / ms + " KB/s, peak " + peak / 1024 + " KB/s, most peers at once " + peers
                + ", uploaded " + d.uploaded.get() / 1024 + " KB");
        T.ok(peers > 0, "connected to real peers");
        T.ok(pieces > 0, "pieces from peers passed the SHA-1 check");
        Download again = new Download(Meta.fromTorrent(meta.toTorrentBytes()));
        again.storageFactory = d.storageFactory;
        again.start();
        while (again.state == Download.CHECKING) Thread.sleep(100);
        int kept = again.piecesDone();
        again.stop(Download.PAUSED);
        again.join();
        T.eq(kept, pieces, "a fresh re-check of the saved data finds the same pieces good");
        T.wipe(work);
        T.done("Real swarm test");
        System.exit(0);
    }
}
