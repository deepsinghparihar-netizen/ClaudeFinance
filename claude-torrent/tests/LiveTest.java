import java.io.File;
import java.util.List;

import org.claudetorrent.DiskStorage;
import org.claudetorrent.Download;
import org.claudetorrent.Meta;
import org.claudetorrent.Search;
import org.claudetorrent.Storage;

/** Tests that need the internet: the search sources, and a real download of a small legal torrent. */
public final class LiveTest {
    public static void main(String[] a) throws Exception {
        File work = java.nio.file.Files.createTempDirectory("ct-live").toFile();
        Search.cacheDir = new File(work, "cache");
        System.out.println("Source check");
        Search.checkSources();
        for (Search.Provider p : Search.PROVIDERS) {
            Search.Status s = Search.status(p.name());
            T.ok(s.error == null, p.name() + (s.error == null ? " answers" : " failed: " + s.error));
        }
        for (String[] q : new String[][] {{"big buck bunny", Search.ALL}, {"ubuntu", Search.ALL}, {"debian netinst", Search.SOFTWARE},
                {"pride and prejudice", Search.BOOKS}, {"newpipe", Search.SOFTWARE}, {"arch", Search.SOFTWARE}}) {
            Search.Outcome o = Search.run(q[0], q[1]);
            System.out.println("Search \"" + q[0] + "\" (" + q[1] + "): " + o.results.size() + " results from " + o.answered + " of " + o.asked + " sources");
            T.ok(!o.results.isEmpty(), "\"" + q[0] + "\" returns results");
            java.util.Map<String, Integer> per = new java.util.TreeMap<>();
            for (Search.Result r : o.results) per.put(r.source, per.containsKey(r.source) ? per.get(r.source) + 1 : 1);
            System.out.println("        " + per);
        }

        System.out.println("Result details filled in from the .torrent and the trackers");
        Search.Outcome o = Search.run("big buck bunny", Search.VIDEO);
        final Search.Result first = o.results.get(0);
        Search.enrich(first, new Runnable() {
            @Override public void run() { }
        });
        for (int i = 0; i < 300 && !first.checked; i++) Thread.sleep(100);
        T.ok(first.meta != null, "the .torrent of \"" + first.title + "\" was fetched and parsed");
        if (first.meta != null) {
            System.out.println("        size " + first.size + ", files " + first.meta.files.size() + ", trackers " + first.meta.trackers
                    + ", web seeds " + first.meta.webSeeds.size() + ", seeds " + first.seeds + ", peers " + first.peers + ", label " + Search.label(first));
            T.ok(first.webSeed, "its web seed answers a Range request");
        }

        System.out.println("Real download of a small Internet Archive torrent");
        Search.Result pick = null;
        Meta meta = null;
        for (String q : new String[] {"short film", "poem", "public domain cartoon", "test"}) {
            if (pick != null) break;
            for (Search.Result r : Search.run(q, Search.ALL).results) {
                if (r.torrentUrl == null || r.size < 3000000 || r.size > 60000000) continue;
                try {
                    Meta m = Meta.fromTorrent(Search.fetch(r.torrentUrl, 4 << 20, 15000, Search.DAY));
                    if (!m.webSeeds.isEmpty()) {
                        pick = r;
                        meta = m;
                        break;
                    }
                } catch (Exception ignored) { }
            }
        }
        T.ok(pick != null, "found a small item to download");
        if (pick != null) {
            System.out.println("        " + pick.title + " (" + pick.detail + "), " + meta.totalSize + " bytes, " + meta.numPieces + " pieces, " + meta.files.size() + " files");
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
            while (d.state != Download.FINISHED && d.state != Download.ERROR && System.currentTimeMillis() - t0 < 240000) {
                Thread.sleep(1000);
                peak = Math.max(peak, d.speedDown());
                peers = Math.max(peers, d.connectedPeers());
                System.out.println("        " + Download.label(d.state) + " " + (int) (d.progress() * 100) + "%  " + d.speedDown() / 1024 + " KB/s  peers " + d.connectedPeers() + "  seeds " + d.seeds());
            }
            long ms = System.currentTimeMillis() - t0;
            if (d.state != Download.FINISHED) d.stop(Download.PAUSED);
            d.join();
            System.out.println("        pieces verified: " + d.piecesDone() + " of " + meta.numPieces + ", time " + ms / 1000.0 + " s, average "
                    + (d.doneBytes / 1024 * 1000 / Math.max(1, ms)) + " KB/s, peak " + peak / 1024 + " KB/s, most peers at once " + peers);
            T.ok(d.state == Download.FINISHED, "the real download finished");
            // Prove it independently: a fresh engine re-checks the files on disk and needs nothing more.
            Download again = new Download(Meta.fromTorrent(meta.toTorrentBytes()));
            again.storageFactory = d.storageFactory;
            again.start();
            for (int i = 0; i < 600 && again.state != Download.FINISHED && again.state != Download.DOWNLOADING; i++) Thread.sleep(100);
            T.ok(again.state == Download.FINISHED && again.downloaded.get() == 0, "a second pass over the saved files passes the SHA-1 check on every piece");
            again.stop(Download.PAUSED);
        }
        T.wipe(work);
        T.done("Live tests");
        System.exit(0);
    }
}
