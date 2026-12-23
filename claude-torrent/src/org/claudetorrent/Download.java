package org.claudetorrent;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * One download: a torrent, a magnet link, or a plain web file.
 * A manager thread drives the states; peers, trackers and web seed workers run on a pool.
 * All piece bookkeeping is guarded by this object's lock; disk and network work happens outside it.
 */
public final class Download implements Runnable, WebSeed.Watcher {
    public static final int METADATA = 0, CHECKING = 1, DOWNLOADING = 2, PAUSED = 3, FINISHED = 4, ERROR = 5,
            QUEUED = 6, READY = 7;

    public static String label(int state) {
        switch (state) {
            case METADATA: return "Fetching metadata";
            case CHECKING: return "Checking files";
            case DOWNLOADING: return "Downloading";
            case PAUSED: return "Paused";
            case FINISHED: return "Finished";
            case ERROR: return "Error";
            case QUEUED: return "Queued";
            default: return "Ready";
        }
    }

    // ---------- what the app reads ----------
    public volatile int state = PAUSED;
    public volatile String reason;            // plain words, shown under the state
    public volatile boolean needsFolder;      // the save folder has to be chosen again
    public volatile Meta meta;
    public final Magnet magnet;               // set when started from a magnet link
    public final String directUrl;            // set for a plain web file
    public final byte[] infoHash;
    public final byte[] peerId = new byte[20];
    public volatile boolean[] selected;       // per file; null means every file
    public volatile boolean needCheck = true;
    public volatile boolean fresh;            // a new plain web file: never write over a file already there
    public volatile boolean metaOnly;         // stop once the metadata has arrived
    public volatile Storage.Factory storageFactory;
    public volatile Runnable onChange;
    public volatile long doneBytes, wantedBytes;
    public volatile int checkedPieces;
    public volatile boolean webSeedWorking;
    public volatile boolean sequential;       // take pieces in order, so a file can be opened before it is complete
    public volatile int dhtPeers = -1;        // peers the last DHT lookup found, -1 before the first one
    private volatile long dhtNext;
    private volatile boolean dhtBusy;
    /** Downloads that are running now, by info hash in hex. The listener uses it to route peers that connect to us. */
    public static final Map<String, Download> RUNNING = new java.util.concurrent.ConcurrentHashMap<>();
    public volatile long finishedAt;
    public final AtomicLong downloaded = new AtomicLong(), uploaded = new AtomicLong();

    // ---------- engine state ----------
    volatile boolean running;
    volatile ExecutorService pool;
    private volatile Thread thread;
    private Storage storage;
    private final SecureRandom rnd = new SecureRandom();

    // Guarded by this.
    private BitSet have;
    private boolean[] wanted;
    private int[] avail;
    private int[] webFails;
    private int missing;
    private final LinkedHashMap<Integer, Partial> partials = new LinkedHashMap<>();
    private final Set<Integer> completing = new HashSet<>();
    private final Set<Integer> webClaimed = new HashSet<>();
    private final List<Peer> peers = new ArrayList<>();
    private final ArrayDeque<InetSocketAddress> candidates = new ArrayDeque<>();
    private final Map<InetSocketAddress, Long> nextTry = new HashMap<>();
    private final Set<InetSocketAddress> banned = new HashSet<>();
    private byte[] metaBuf;
    private boolean[] metaHave;
    private final List<Tr> trackers = new ArrayList<>();

    private final AtomicLong downAcc = new AtomicLong(), upAcc = new AtomicLong();
    private final long[] downBuckets = new long[5], upBuckets = new long[5], bucketMs = new long[5];
    private int bucket;
    private long lastRoll;
    private volatile long speedDown, speedUp;
    private int ticks;

    private static final class Partial {
        final int idx;
        final byte[] data;
        final boolean[] done;
        final byte[] req;
        int left;
        final Set<Peer> sources = new HashSet<>();

        Partial(int idx, int size) {
            this.idx = idx;
            data = new byte[size];
            int n = (size + Config.BLOCK - 1) / Config.BLOCK;
            done = new boolean[n];
            req = new byte[n];
            left = n;
        }

        int blockLen(int b) {
            return Math.min(Config.BLOCK, data.length - b * Config.BLOCK);
        }
    }

    private static final class Tr {
        String url;
        volatile long next;
        volatile boolean busy, started;
        volatile int seeders = -1, leechers = -1, fails;
    }

    public Download(Meta meta) {
        this.meta = meta;
        this.magnet = null;
        this.directUrl = null;
        this.infoHash = meta.infoHash;
        initId();
    }

    public Download(Magnet magnet) {
        this.magnet = magnet;
        this.directUrl = null;
        this.infoHash = magnet.infoHash;
        initId();
    }

    /** A plain web file. Size may be -1 when it is not known yet. */
    public Download(String url, String name, long size) {
        this.magnet = null;
        this.directUrl = url;
        this.infoHash = Meta.sha1(url.getBytes(StandardCharsets.UTF_8), 0, url.getBytes(StandardCharsets.UTF_8).length);
        Meta m = new Meta();
        m.name = cleanName(name);
        m.infoHash = infoHash;
        Meta.FileEntry f = new Meta.FileEntry();
        f.path = m.name;
        f.length = Math.max(size, 0);
        m.files.add(f);
        m.totalSize = f.length;
        this.meta = m;
        this.wantedBytes = m.totalSize;
        initId();
    }

    public static String cleanName(String s) {
        if (s == null) s = "";
        s = s.replaceAll("[\\\\/:*?\"<>|\\x00-\\x1f]", " ").trim();
        if (s.isEmpty() || s.equals(".") || s.equals("..")) s = "download";
        return s.length() > 120 ? s.substring(s.length() - 120) : s;
    }

    private void initId() {
        byte[] head = "-CT0100-".getBytes(StandardCharsets.ISO_8859_1);
        System.arraycopy(head, 0, peerId, 0, 8);
        String chars = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";
        for (int i = 8; i < 20; i++) peerId[i] = (byte) chars.charAt(rnd.nextInt(chars.length()));
    }

    // ---------- control ----------

    public String name() {
        Meta m = meta;
        if (m != null) return m.name;
        return magnet != null && magnet.name != null ? magnet.name : Meta.hex(infoHash);
    }

    public boolean isDirect() {
        return directUrl != null;
    }

    public boolean active() {
        int s = state;
        return s == METADATA || s == CHECKING || s == DOWNLOADING;
    }

    public synchronized void start() {
        if (running) return;
        running = true;
        reason = null;
        needsFolder = false;
        state = meta == null ? METADATA : needCheck ? CHECKING : DOWNLOADING;
        final Thread prev = thread;
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                if (prev != null) {
                    try { prev.join(10000); } catch (InterruptedException ignored) { }
                }
                Download.this.run();
            }
        }, "download-" + Meta.hex(infoHash).substring(0, 6));
        thread = t;
        t.start();
        changed();
    }

    /** Stops all work. The state becomes the one given: PAUSED or QUEUED. */
    public void stop(int newState) {
        boolean was = running;
        running = false;
        if (state != FINISHED && state != ERROR && state != READY) state = newState;
        Thread t = thread;
        if (was && t != null) t.interrupt();
        changed();
    }

    public void join() {
        Thread t = thread;
        if (t != null) {
            try { t.join(8000); } catch (InterruptedException ignored) { }
        }
    }

    private void changed() {
        Runnable r = onChange;
        if (r != null) {
            try { r.run(); } catch (Throwable ignored) { }
        }
    }

    private void fail(String why) {
        running = false;
        state = ERROR;
        reason = why;
    }

    private void storageFailed(IOException e) {
        if (!running) return;
        running = false;
        String msg = String.valueOf(e.getMessage());
        boolean full = msg.contains("ENOSPC") || msg.contains("No space");
        needsFolder = !full;
        reason = full ? "Storage is full. Free some space, then resume." : "The save folder cannot be reached. Choose the folder again.";
        state = PAUSED;
    }

    // ---------- the manager thread ----------

    @Override public void run() {
        pool = Executors.newCachedThreadPool();
        try {
            if (directUrl != null) {
                runDirect();
                return;
            }
            buildTrackers();
            if (!metaOnly) RUNNING.put(Meta.hex(infoHash), this);
            if (meta == null) {
                state = METADATA;
                while (running && meta == null) {
                    tick();
                    Thread.sleep(500);
                }
                if (!running) return;
            }
            if (metaOnly) {
                state = READY;
                running = false;
                return;
            }
            synchronized (this) {
                if (have == null) initPieces();
                applySelection();
            }
            try {
                storage = storageFactory.open(meta);
            } catch (IOException e) {
                storageFailed(e);
                return;
            }
            if (needCheck) {
                state = CHECKING;
                changed();
                check();
                if (!running) return;
                needCheck = false;
            }
            if (missing == 0) {
                finish();
                return;
            }
            state = DOWNLOADING;
            changed();
            List<Peer> ps;
            synchronized (this) {
                ps = new ArrayList<>(peers);
            }
            for (Peer p : ps) peerReady(p);
            int seeds = meta.webSeeds.size();
            for (int i = 0; i < (seeds == 0 ? 0 : 3); i++) {
                final int n = i;
                pool.execute(new Runnable() {
                    @Override public void run() {
                        webWorker(n);
                    }
                });
            }
            while (running && missing > 0) {
                tick();
                Thread.sleep(1000);
            }
            if (missing == 0 && state == DOWNLOADING) finish();
        } catch (InterruptedException e) {
            // paused
        } catch (Throwable t) {
            if (running) fail("Something went wrong: " + t);
        } finally {
            running = false;
            if (infoHash != null) RUNNING.remove(Meta.hex(infoHash), this);
            cleanup();
            changed();
        }
    }

    public boolean isPrivate() {
        Meta m = meta;
        return m != null && m.isPrivate;
    }

    /** Takes over a connection another peer opened to us. Returns false when there is no room for it. */
    public boolean accept(java.net.Socket s, byte[] theirHandshake) {
        Peer p;
        synchronized (this) {
            if (!running || pool == null || peers.size() >= Config.MAX_PEERS + 10) return false;
            InetSocketAddress a = (InetSocketAddress) s.getRemoteSocketAddress();
            if (a == null || banned.contains(a)) return false;
            p = new Peer(this, s, theirHandshake);
            peers.add(p);
        }
        try {
            pool.execute(p);
            return true;
        } catch (RuntimeException e) {
            synchronized (this) {
                peers.remove(p);
            }
            return false;
        }
    }

    /** Asks the DHT for peers now and then, more often while few peers are connected. */
    private void dhtDue(long now) {
        if (!Dht.enabled || isPrivate() || dhtBusy || now < dhtNext) return;
        dhtBusy = true;
        final boolean few = connectedPeers() < 10;
        pool.execute(new Runnable() {
            @Override public void run() {
                try {
                    Dht.Found f = Dht.lookup(infoHash, 25000, Config.listenPort);
                    dhtPeers = f.peers.size();
                    addCandidates(f.peers);
                } catch (Throwable e) {
                    // the next round tries again
                } finally {
                    dhtNext = System.currentTimeMillis() + (few ? 180000 : 900000);
                    dhtBusy = false;
                }
            }
        });
    }

    private void finish() {
        state = FINISHED;
        finishedAt = System.currentTimeMillis();
        doneBytes = wantedBytes;
        running = false;
    }

    private void cleanup() {
        List<Peer> ps;
        synchronized (this) {
            ps = new ArrayList<>(peers);
            candidates.clear();
            nextTry.clear();
        }
        for (Peer p : ps) p.close();
        sayStopped();
        ExecutorService ex = pool;
        if (ex != null) ex.shutdownNow();
        synchronized (this) {
            peers.clear();
            partials.clear();
            completing.clear();
            webClaimed.clear();
            if (avail != null) Arrays.fill(avail, 0);
        }
        if (storage != null) storage.close();
        storage = null;
        speedDown = 0;
        speedUp = 0;
        Arrays.fill(downBuckets, 0);
        Arrays.fill(upBuckets, 0);
    }

    /** Tells the trackers we have left, so they stop handing our address to others. Best effort. */
    private void sayStopped() {
        final List<String> urls = new ArrayList<>();
        synchronized (trackers) {
            for (Tr t : trackers) {
                if (t.started) urls.add(t.url);
                t.started = false;
            }
        }
        if (urls.isEmpty()) return;
        final long left = Math.max(0, wantedBytes - doneBytes);
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                for (String u : urls) {
                    try {
                        Tracker.announce(u, infoHash, peerId, Config.PORT, uploaded.get(), downloaded.get(), left, Tracker.EVENT_STOPPED, 0, 4000);
                    } catch (Throwable ignored) { }
                }
            }
        });
        t.setDaemon(true);
        t.start();
    }

    private void buildTrackers() {
        synchronized (trackers) {
            Set<String> urls = new java.util.LinkedHashSet<>();
            Meta m = meta;
            if (m != null) urls.addAll(m.trackers);
            if (magnet != null) urls.addAll(magnet.trackers);
            // A bare magnet link gets the built-in trackers as well, which finds peers sooner.
            if ((urls.isEmpty() && (m == null || !m.isPrivate)) || (m == null && magnet != null)) urls.addAll(Arrays.asList(Trackers.current));
            Map<String, Tr> old = new HashMap<>();
            for (Tr t : trackers) old.put(t.url, t);
            trackers.clear();
            for (String u : urls) {
                Tr t = old.get(u);
                if (t == null) {
                    t = new Tr();
                    t.url = u;
                }
                t.next = 0;
                t.busy = false;
                t.started = false;
                trackers.add(t);
            }
        }
    }

    private void tick() {
        long now = System.currentTimeMillis();
        rollSpeed(now);
        announceDue(now);
        dhtDue(now);
        connectMore(now);
        if (++ticks % 10 == 0) chokeRound();
        List<Peer> slow = new ArrayList<>();
        synchronized (this) {
            for (Peer p : peers) {
                if (p.connected && !p.pending.isEmpty() && now - p.lastBlock > 60000) slow.add(p);
            }
        }
        for (Peer p : slow) p.close();
    }

    private void rollSpeed(long now) {
        if (lastRoll == 0) lastRoll = now - 1000;
        bucket = (bucket + 1) % 5;
        downBuckets[bucket] = downAcc.getAndSet(0);
        upBuckets[bucket] = upAcc.getAndSet(0);
        bucketMs[bucket] = Math.max(1, now - lastRoll);
        lastRoll = now;
        long d = 0, u = 0, ms = 0;
        for (int i = 0; i < 5; i++) {
            d += downBuckets[i];
            u += upBuckets[i];
            ms += bucketMs[i];
        }
        speedDown = ms == 0 ? 0 : d * 1000 / ms;
        speedUp = ms == 0 ? 0 : u * 1000 / ms;
    }

    private void announceDue(long now) {
        List<Tr> list;
        synchronized (trackers) {
            list = new ArrayList<>(trackers);
        }
        int connectedNow = connectedPeers();
        for (final Tr t : list) {
            if (t.busy || now < t.next) continue;
            t.busy = true;
            final boolean few = connectedNow < 10;
            pool.execute(new Runnable() {
                @Override public void run() {
                    try {
                        long left = Math.max(1, wantedBytes - doneBytes);
                        Tracker.Result r = Tracker.announce(t.url, infoHash, peerId, Config.PORT, uploaded.get(), downloaded.get(),
                                meta == null ? 1 : left, t.started ? Tracker.EVENT_NONE : Tracker.EVENT_STARTED, 80, 50000);
                        t.seeders = r.seeders;
                        t.leechers = r.leechers;
                        t.started = true;
                        t.fails = 0;
                        int wait = Math.max(60, Math.min(r.interval, few ? 300 : 1800));
                        t.next = System.currentTimeMillis() + wait * 1000L;
                        addCandidates(r.peers);
                    } catch (Throwable e) {
                        t.fails++;
                        t.next = System.currentTimeMillis() + Math.min(1800000L, 60000L << Math.min(t.fails, 5));
                    } finally {
                        t.busy = false;
                    }
                }
            });
        }
    }

    /** Adds addresses to try. Public so the tests can point the engine at a local peer. */
    public synchronized void addCandidates(List<InetSocketAddress> list) {
        long now = System.currentTimeMillis();
        for (InetSocketAddress a : list) {
            if (banned.contains(a) || candidates.contains(a)) continue;
            Long nt = nextTry.get(a);
            if (nt != null && now < nt) continue;
            boolean live = false;
            for (Peer p : peers) {
                if (p.addr.equals(a)) {
                    live = true;
                    break;
                }
            }
            if (!live) candidates.add(a);
        }
    }

    private void connectMore(long now) {
        List<Peer> fresh = new ArrayList<>();
        synchronized (this) {
            while (peers.size() < Config.MAX_PEERS && !candidates.isEmpty()) {
                InetSocketAddress a = candidates.poll();
                nextTry.put(a, now + 300000);
                Peer p = new Peer(this, a);
                peers.add(p);
                fresh.add(p);
            }
        }
        for (Peer p : fresh) pool.execute(p);
    }

    /** At most four peers may download from us: the three that give us most, and one picked at random. */
    private void chokeRound() {
        List<Peer> ps;
        synchronized (this) {
            ps = new ArrayList<>(peers);
        }
        List<Peer> keen = new ArrayList<>();
        final Map<Peer, Long> rate = new HashMap<>();
        for (Peer p : ps) {
            rate.put(p, p.received - p.receivedAtLastRound);
            p.receivedAtLastRound = p.received;
            if (p.connected && p.peerInterested) keen.add(p);
        }
        Set<Peer> open = new HashSet<>();
        if (Config.share && state == DOWNLOADING) {
            Collections.sort(keen, new Comparator<Peer>() {
                @Override public int compare(Peer a, Peer b) {
                    return Long.compare(rate.get(b), rate.get(a));
                }
            });
            for (int i = 0; i < keen.size() && i < 3; i++) open.add(keen.get(i));
            if (keen.size() > 3) open.add(keen.get(3 + rnd.nextInt(keen.size() - 3)));
        }
        for (Peer p : ps) {
            if (!p.connected) continue;
            boolean want = open.contains(p);
            if (want && p.amChoking) {
                p.amChoking = false;
                p.send(Peer.message(Peer.UNCHOKE));
            } else if (!want && !p.amChoking) {
                p.amChoking = true;
                p.send(Peer.message(Peer.CHOKE));
            }
        }
    }

    // ---------- pieces ----------

    private void initPieces() {
        int n = meta.numPieces;
        have = new BitSet(n);
        wanted = new boolean[n];
        avail = new int[n];
        webFails = new int[n];
        for (Peer p : peers) {
            for (int i = p.has.nextSetBit(0); i >= 0 && i < n; i = p.has.nextSetBit(i + 1)) avail[i]++;
        }
    }

    /** Works out which pieces are wanted from the ticked files. A piece shared with a ticked file is wanted. */
    private void applySelection() {
        boolean[] sel = selected;
        Arrays.fill(wanted, false);
        for (int f = 0; f < meta.files.size(); f++) {
            Meta.FileEntry fe = meta.files.get(f);
            if (fe.pad || fe.length == 0 || (sel != null && f < sel.length && !sel[f])) continue;
            int first = (int) (fe.offset / meta.pieceLength);
            int last = (int) ((fe.offset + fe.length - 1) / meta.pieceLength);
            for (int i = first; i <= last; i++) wanted[i] = true;
        }
        recount();
    }

    private void recount() {
        long done = 0, total = 0;
        int miss = 0;
        for (int i = 0; i < meta.numPieces; i++) {
            if (!wanted[i]) continue;
            total += meta.pieceSize(i);
            if (have.get(i)) done += meta.pieceSize(i); else miss++;
        }
        wantedBytes = total;
        doneBytes = done;
        missing = miss;
    }

    private void check() {
        int n = meta.numPieces;
        long[] lens = new long[meta.files.size()];
        boolean any = false;
        try {
            for (int i = 0; i < lens.length; i++) {
                lens[i] = meta.files.get(i).pad ? Long.MAX_VALUE : storage.length(i);
                if (lens[i] > 0 && !meta.files.get(i).pad) any = true;
            }
        } catch (IOException e) {
            storageFailed(e);
            return;
        }
        BitSet good = new BitSet(n);
        checkedPieces = 0;
        if (any) {
            for (int i = 0; i < n && running; i++) {
                checkedPieces = i + 1;
                boolean present = true;
                for (Meta.Span s : meta.pieceSpans(i)) {
                    if (lens[s.file] < s.offset + s.length) {
                        present = false;
                        break;
                    }
                }
                if (!present) continue;
                try {
                    byte[] data = readPiece(i);
                    if (Arrays.equals(Meta.sha1(data, 0, data.length), hashOf(i))) good.set(i);
                } catch (IOException e) {
                    // unreadable counts as missing
                }
            }
        }
        if (!running) return;
        synchronized (this) {
            have = good;
            recount();
        }
    }

    private byte[] hashOf(int piece) {
        return Arrays.copyOfRange(meta.pieces, piece * 20, piece * 20 + 20);
    }

    private byte[] readPiece(int piece) throws IOException {
        byte[] data = new byte[meta.pieceSize(piece)];
        int pos = 0;
        Storage st = storage;
        if (st == null) throw new IOException("Stopped");
        for (Meta.Span s : meta.pieceSpans(piece)) {
            if (!meta.files.get(s.file).pad) st.read(s.file, s.offset, ByteBuffer.wrap(data, pos, s.length));
            pos += s.length;
        }
        return data;
    }

    private void writePiece(int piece, byte[] data) throws IOException {
        int pos = 0;
        Storage st = storage;
        if (st == null) throw new IOException("Stopped");
        for (Meta.Span s : meta.pieceSpans(piece)) {
            if (!meta.files.get(s.file).pad) st.write(s.file, s.offset, ByteBuffer.wrap(data, pos, s.length));
            pos += s.length;
        }
    }

    /** Checks a whole piece and stores it. Returns false when the SHA-1 does not match. */
    private boolean finishPiece(int idx, byte[] data, Set<Peer> sources) {
        boolean ok = Arrays.equals(Meta.sha1(data, 0, data.length), hashOf(idx));
        boolean already;
        synchronized (this) {
            already = have.get(idx);
        }
        if (ok && !already) {
            try {
                writePiece(idx, data);
            } catch (IOException e) {
                synchronized (this) {
                    completing.remove(idx);
                    webClaimed.remove(idx);
                }
                if (running) storageFailed(e);
                return true;
            }
        }
        List<Peer> ps;
        List<Peer> drop = new ArrayList<>();
        synchronized (this) {
            completing.remove(idx);
            webClaimed.remove(idx);
            if (ok && !have.get(idx)) {
                have.set(idx);
                partials.remove(idx);
                if (wanted[idx]) {
                    doneBytes += data.length;
                    missing--;
                }
            } else if (!ok && sources != null) {
                for (Peer p : sources) {
                    if (++p.strikes >= 3) {
                        banned.add(p.addr);
                        drop.add(p);
                    }
                }
            }
            ps = new ArrayList<>(peers);
        }
        for (Peer p : drop) p.close();
        if (ok && !already) {
            byte[] msg = Peer.message(Peer.HAVE, idx);
            for (Peer p : ps) if (p.connected) p.send(msg);
        }
        return ok;
    }

    // ---------- called by peers ----------

    byte[] ourBitfield() {
        Meta m = meta;
        synchronized (this) {
            if (m == null || have == null || have.isEmpty()) return null;
            byte[] bf = new byte[(m.numPieces + 7) / 8];
            for (int i = have.nextSetBit(0); i >= 0; i = have.nextSetBit(i + 1)) bf[i >> 3] |= (byte) (0x80 >> (i & 7));
            return bf;
        }
    }

    /** Decides whether a peer has anything we need, tells it so, and asks for blocks when it lets us. */
    void peerReady(Peer p) {
        if (!p.connected || state != DOWNLOADING) return;
        boolean want = false;
        synchronized (this) {
            if (wanted == null) return;
            for (int i = p.has.nextSetBit(0); i >= 0 && i < wanted.length; i = p.has.nextSetBit(i + 1)) {
                if (wanted[i] && !have.get(i)) {
                    want = true;
                    break;
                }
            }
        }
        if (want && !p.amInterested) {
            p.amInterested = true;
            p.send(Peer.message(Peer.INTERESTED));
        }
        if (want) fill(p);
    }

    void peerGone(Peer p) {
        synchronized (this) {
            peers.remove(p);
            release(p);
            if (avail != null) {
                for (int i = p.has.nextSetBit(0); i >= 0 && i < avail.length; i = p.has.nextSetBit(i + 1)) {
                    if (avail[i] > 0) avail[i]--;
                }
            }
            p.has.clear();
        }
    }

    void onBitfield(Peer p, byte[] bits) {
        Meta m = meta;
        if (m != null && bits.length != (m.numPieces + 7) / 8) {
            p.close();
            return;
        }
        synchronized (this) {
            for (int i = 0; i < bits.length * 8; i++) {
                if ((bits[i >> 3] & (0x80 >> (i & 7))) == 0 || p.has.get(i)) continue;
                if (m != null && i >= m.numPieces) continue;
                p.has.set(i);
                if (avail != null && i < avail.length) avail[i]++;
            }
        }
        peerReady(p);
    }

    void onHave(Peer p, int idx) {
        Meta m = meta;
        if (idx < 0 || idx > 4000000 || (m != null && idx >= m.numPieces)) {
            p.close();
            return;
        }
        boolean want;
        synchronized (this) {
            if (!p.has.get(idx)) {
                p.has.set(idx);
                if (avail != null && idx < avail.length) avail[idx]++;
            }
            want = wanted != null && idx < wanted.length && wanted[idx] && !have.get(idx);
        }
        if (want && state == DOWNLOADING) {
            if (!p.amInterested) {
                p.amInterested = true;
                p.send(Peer.message(Peer.INTERESTED));
            }
            fill(p);
        }
    }

    void releasePending(Peer p) {
        synchronized (this) {
            release(p);
        }
    }

    private void release(Peer p) {
        for (long key : p.pending) {
            Partial pt = partials.get((int) (key >> 32));
            int b = (int) key;
            if (pt != null && b < pt.req.length && pt.req[b] > 0) pt.req[b]--;
        }
        p.pending.clear();
    }

    /** Keeps a peer's pipeline of block requests full. */
    void fill(Peer p) {
        if (state != DOWNLOADING || p.peerChoking || !p.connected) return;
        List<int[]> reqs;
        synchronized (this) {
            if (wanted == null) return;
            reqs = pick(p, Config.PIPELINE - p.pending.size());
        }
        for (int[] r : reqs) p.send(Peer.message(Peer.REQUEST, r[0], r[1], r[2]));
    }

    private List<int[]> pick(Peer p, int n) {
        List<int[]> out = new ArrayList<>();
        if (n <= 0) return out;
        for (Partial pt : partials.values()) {
            if (p.has.get(pt.idx)) n = take(pt, p, out, n, false);
            if (n == 0) return out;
        }
        while (n > 0) {
            int idx = pickNew(p);
            if (idx < 0) break;
            Partial pt = new Partial(idx, meta.pieceSize(idx));
            partials.put(idx, pt);
            n = take(pt, p, out, n, false);
        }
        // Endgame: every missing piece is already in progress, so idle peers double up on open blocks.
        if (out.isEmpty() && p.pending.isEmpty() && partials.size() + completing.size() >= missing) {
            for (Partial pt : partials.values()) {
                if (p.has.get(pt.idx)) n = take(pt, p, out, n, true);
                if (n == 0) break;
            }
        }
        return out;
    }

    private int take(Partial pt, Peer p, List<int[]> out, int n, boolean endgame) {
        for (int b = 0; b < pt.done.length && n > 0; b++) {
            if (pt.done[b]) continue;
            long key = ((long) pt.idx << 32) | b;
            if (endgame ? (pt.req[b] >= 3 || p.pending.contains(key)) : pt.req[b] != 0) continue;
            pt.req[b]++;
            p.pending.add(key);
            out.add(new int[] {pt.idx, b * Config.BLOCK, pt.blockLen(b)});
            n--;
        }
        return n;
    }

    /** Rarest first among the pieces this peer has, with ties broken at random. */
    private int pickNew(Peer p) {
        for (int pass = 0; pass < 2; pass++) {
            int best = -1, bestAvail = Integer.MAX_VALUE, ties = 0;
            for (int i = p.has.nextSetBit(0); i >= 0 && i < wanted.length; i = p.has.nextSetBit(i + 1)) {
                if (!wanted[i] || have.get(i) || partials.containsKey(i) || completing.contains(i)) continue;
                if (pass == 0 && webClaimed.contains(i)) continue;
                if (sequential) return i;
                int a = avail[i];
                if (a < bestAvail) {
                    bestAvail = a;
                    best = i;
                    ties = 1;
                } else if (a == bestAvail && rnd.nextInt(++ties) == 0) {
                    best = i;
                }
            }
            if (best >= 0) return best;
        }
        return -1;
    }

    void onBlock(Peer p, int idx, int begin, byte[] buf, int off, int len) {
        downAcc.addAndGet(len);
        downloaded.addAndGet(len);
        p.received += len;
        p.lastBlock = System.currentTimeMillis();
        byte[] whole = null;
        Set<Peer> sources = null;
        synchronized (this) {
            int b = begin / Config.BLOCK;
            long key = ((long) idx << 32) | b;
            boolean asked = p.pending.remove(Long.valueOf(key));
            Partial pt = partials.get(idx);
            if (pt != null && begin >= 0 && begin % Config.BLOCK == 0 && b < pt.done.length && len == pt.blockLen(b) && !pt.done[b]) {
                System.arraycopy(buf, off, pt.data, begin, len);
                pt.done[b] = true;
                pt.left--;
                if (asked && pt.req[b] > 0) pt.req[b]--;
                pt.sources.add(p);
                if (pt.left == 0) {
                    partials.remove(idx);
                    completing.add(idx);
                    whole = pt.data;
                    sources = pt.sources;
                }
            }
        }
        if (whole != null) finishPiece(idx, whole, sources);
        fill(p);
    }

    void onRequest(Peer p, int idx, int begin, int len) {
        Meta m = meta;
        if (p.amChoking || !Config.share || m == null || len <= 0 || len > 32768 || begin < 0 || p.queued() > 64) return;
        synchronized (this) {
            if (have == null || idx < 0 || idx >= m.numPieces || !have.get(idx)) return;
        }
        if ((long) begin + len > m.pieceSize(idx)) return;
        byte[] msg = new byte[13 + len];
        ByteBuffer.wrap(msg).putInt(9 + len).put((byte) Peer.PIECE).putInt(idx).putInt(begin);
        try {
            int pos = 13;
            Storage st = storage;
            if (st == null) return;
            for (Meta.Span s : m.spans((long) idx * m.pieceLength + begin, len)) {
                if (!m.files.get(s.file).pad) st.read(s.file, s.offset, ByteBuffer.wrap(msg, pos, s.length));
                pos += s.length;
            }
        } catch (IOException e) {
            return;
        }
        p.send(msg);
    }

    void countUp(int n) {
        upAcc.addAndGet(n);
        uploaded.addAndGet(n);
    }

    // ---------- metadata from peers (BEP 9) ----------

    synchronized boolean metaOffer(Peer p, int size) {
        if (meta != null || size <= 0 || size > (16 << 20)) return false;
        if (metaBuf == null) {
            metaBuf = new byte[size];
            metaHave = new boolean[(size + Config.BLOCK - 1) / Config.BLOCK];
        }
        p.metaCursor = rnd.nextInt(metaHave.length);
        return metaBuf.length == size;
    }

    synchronized int nextMetaPiece(Peer p) {
        if (meta != null || metaBuf == null || p.metaSize != metaBuf.length) return -1;
        for (int k = 0; k < metaHave.length; k++) {
            int i = (p.metaCursor + k) % metaHave.length;
            if (!metaHave[i]) {
                p.metaCursor = i + 1;
                return i;
            }
        }
        return -1;
    }

    void onMetaPiece(Peer p, int piece, byte[] data) {
        boolean bad = false;
        synchronized (this) {
            if (meta != null || metaBuf == null || p.metaSize != metaBuf.length || piece < 0 || piece >= metaHave.length) return;
            int from = piece * Config.BLOCK;
            int expect = Math.min(Config.BLOCK, metaBuf.length - from);
            if (data.length != expect) return;
            System.arraycopy(data, 0, metaBuf, from, expect);
            metaHave[piece] = true;
            for (boolean h : metaHave) if (!h) return;
            if (Arrays.equals(Meta.sha1(metaBuf, 0, metaBuf.length), infoHash)) {
                try {
                    Meta m = Meta.fromInfo(metaBuf);
                    synchronized (trackers) {
                        for (Tr t : trackers) if (!m.trackers.contains(t.url)) m.trackers.add(t.url);
                    }
                    if (magnet != null) for (String w : magnet.webSeeds) Meta.addWebSeed(m.webSeeds, w);
                    meta = m;
                    initPieces();
                    applySelection();
                } catch (IOException e) {
                    fail("The torrent data is not valid.");
                }
            } else {
                Arrays.fill(metaHave, false);
                bad = true;
            }
        }
        if (bad) p.close();
    }

    // ---------- web seeds (BEP 19) ----------

    @Override public void received(int bytes) {
        downAcc.addAndGet(bytes);
        downloaded.addAndGet(bytes);
        Config.pauseForLimit(bytes);
    }

    @Override public boolean stopped() {
        return !running;
    }

    private synchronized int claimWeb() {
        if (wanted == null) return -1;
        for (int i = 0; i < wanted.length; i++) {
            if (wanted[i] && !have.get(i) && !partials.containsKey(i) && !completing.contains(i)
                    && !webClaimed.contains(i) && webFails[i] < 2) {
                webClaimed.add(i);
                return i;
            }
        }
        // Pieces a peer started and then left behind.
        for (Partial pt : partials.values()) {
            if (webClaimed.contains(pt.idx) || webFails[pt.idx] >= 2) continue;
            boolean idle = true;
            for (byte r : pt.req) if (r != 0) idle = false;
            if (idle) {
                webClaimed.add(pt.idx);
                return pt.idx;
            }
        }
        return -1;
    }

    private void webWorker(int n) {
        int fails = 0, idle = 0;
        int seed = n;
        try {
            while (running && state == DOWNLOADING) {
                int idx = claimWeb();
                if (idx < 0) {
                    Thread.sleep(1000);
                    // Pieces the web seed got wrong twice are tried again every minute while no peer can supply them.
                    if (++idle % 60 == 0 && connectedPeers() == 0) {
                        synchronized (this) {
                            Arrays.fill(webFails, 0);
                        }
                    }
                    continue;
                }
                String base = meta.webSeeds.get(seed % meta.webSeeds.size());
                try {
                    byte[] data = WebSeed.fetchPiece(meta, base, idx, this);
                    fails = 0;
                    if (finishPiece(idx, data, null)) {
                        webSeedWorking = true;
                    } else {
                        synchronized (this) {
                            webFails[idx]++;
                        }
                    }
                } catch (IOException e) {
                    synchronized (this) {
                        webClaimed.remove(idx);
                    }
                    if (!running) return;
                    fails++;
                    seed++;
                    if (fails >= 3) webSeedWorking = false;
                    Thread.sleep(Math.min(30000L, 1000L << Math.min(fails, 5)));
                }
            }
        } catch (InterruptedException e) {
            // stopped
        }
    }

    // ---------- plain web file ----------

    private void runDirect() throws InterruptedException {
        try {
            storage = storageFactory.open(meta);
        } catch (IOException e) {
            storageFailed(e);
            return;
        }
        try {
            // A new download must not continue into a different file that happens to share its name.
            String original = meta.name;
            for (int n = 2; fresh && n < 100 && storage.length(0) > 0; n++) {
                storage.close();
                int dot = original.lastIndexOf('.');
                meta.name = dot > 0 ? original.substring(0, dot) + " (" + n + ")" + original.substring(dot) : original + " (" + n + ")";
                meta.files.get(0).path = meta.name;
                storage = storageFactory.open(meta);
            }
        } catch (IOException e) {
            storageFailed(e);
            return;
        }
        fresh = false;
        state = DOWNLOADING;
        changed();
        int fails = 0;
        while (running) {
            rollSpeed(System.currentTimeMillis());
            HttpURLConnection c = null;
            try {
                long pos = Math.max(0, storage.length(0));
                c = WebSeed.open(directUrl, pos, -1, 30000);
                int code = c.getResponseCode();
                long total = meta.totalSize;
                if (code == 416 && pos > 0) {
                    wantedBytes = pos;
                    finish();
                    return;
                }
                if (code == 200) {
                    pos = 0;
                    long len = c.getContentLengthLong();
                    if (len > 0) total = len;
                } else if (code == 206) {
                    String cr = c.getHeaderField("Content-Range");
                    int slash = cr == null ? -1 : cr.lastIndexOf('/');
                    if (slash > 0 && !cr.endsWith("*")) total = Long.parseLong(cr.substring(slash + 1).trim());
                } else {
                    throw new IOException("The site answered with HTTP " + code);
                }
                if (total > 0) {
                    meta.totalSize = total;
                    meta.files.get(0).length = total;
                    wantedBytes = total;
                }
                doneBytes = pos;
                byte[] buf = new byte[65536];
                long lastTick = System.currentTimeMillis();
                try (InputStream in = c.getInputStream()) {
                    int n;
                    while (running && (n = in.read(buf)) >= 0) {
                        try {
                            storage.write(0, pos, ByteBuffer.wrap(buf, 0, n));
                        } catch (IOException e) {
                            storageFailed(e);
                            return;
                        }
                        pos += n;
                        doneBytes = pos;
                        received(n);
                        fails = 0;
                        long now = System.currentTimeMillis();
                        if (now - lastTick >= 1000) {
                            rollSpeed(now);
                            lastTick = now;
                        }
                    }
                }
                if (!running) return;
                if (total <= 0 || pos >= total) {
                    wantedBytes = pos;
                    finish();
                    return;
                }
            } catch (IOException | NumberFormatException e) {
                if (!running) return;
                if (++fails >= 8) {
                    fail("The file could not be fetched. " + e.getMessage());
                    return;
                }
                reason = "Connection lost. Trying again.";
            } finally {
                if (c != null) c.disconnect();
            }
            Thread.sleep(Math.min(30000L, 1000L << Math.min(fails, 5)));
            reason = null;
        }
    }

    // ---------- numbers for the screen ----------

    public long speedDown() {
        return speedDown;
    }

    public long speedUp() {
        return speedUp;
    }

    public float progress() {
        if (state == FINISHED) return 1f;
        if (state == CHECKING) {
            Meta m = meta;
            return m == null || m.numPieces == 0 ? 0 : (float) checkedPieces / m.numPieces;
        }
        long w = wantedBytes;
        return w <= 0 ? 0 : Math.min(1f, (float) ((double) doneBytes / w));
    }

    /** Seconds left at the current speed, or -1 when it cannot be told. */
    public long eta() {
        long s = speedDown;
        long left = wantedBytes - doneBytes;
        if (state != DOWNLOADING || s <= 0 || left <= 0) return -1;
        return left / s;
    }

    public int seeds() {
        int best = -1;
        synchronized (trackers) {
            for (Tr t : trackers) best = Math.max(best, t.seeders);
        }
        return best;
    }

    public int leechers() {
        int best = -1;
        synchronized (trackers) {
            for (Tr t : trackers) best = Math.max(best, t.leechers);
        }
        return best;
    }

    public int trackerCount() {
        synchronized (trackers) {
            return trackers.size();
        }
    }

    public synchronized int connectedPeers() {
        int n = 0;
        for (Peer p : peers) if (p.connected) n++;
        return n;
    }

    public synchronized int piecesDone() {
        return have == null ? 0 : have.cardinality();
    }
}
