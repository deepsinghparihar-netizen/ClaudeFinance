package org.claudetorrent;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Search across sources of free, legally shareable files.
 * Each source is a Provider. The app keeps a score for every source: one that stops answering is
 * rested and tried again later, so searches only wait for the sources that are working now.
 */
public final class Search {

    public static final String ALL = "all", VIDEO = "video", AUDIO = "audio", BOOKS = "books", SOFTWARE = "software";
    public static final long DAY = 24L * 3600 * 1000;

    public static final class Result {
        public String title;
        public String detail;          // author, summary or file name
        public String source;          // provider name
        public String type = ALL;
        public long size = -1;
        public long downloads = -1;
        public String torrentUrl;      // a .torrent to fetch
        public String magnet;          // or a magnet link
        public String directUrl;       // or a plain file
        public String fileName;        // name to save a plain file under
        public String resolve;         // provider-specific key used to find directUrl later
        public volatile int seeds = -1, peers = -1;
        public volatile boolean webSeed;
        public volatile boolean checked;
        public volatile Meta meta;

        public boolean isDirect() {
            return torrentUrl == null && magnet == null;
        }
    }

    public interface Provider {
        String name();
        boolean covers(String type);
        List<Result> search(String query, String type) throws IOException;
        /** A cheap request that shows whether the source is up. */
        void probe() throws IOException;
    }

    /** How one source is doing. Kept between runs by the app. */
    public static final class Status {
        public volatile boolean active = true;
        public volatile long checkedAt;
        public volatile long restUntil;
        public volatile int failures;
        public volatile String error;
    }

    public static final class Outcome {
        public final List<Result> results = new ArrayList<>();
        public int asked, answered;
        public boolean offline, timedOut;
    }

    public static volatile File cacheDir;
    public static final List<Provider> PROVIDERS = new java.util.concurrent.CopyOnWriteArrayList<>();
    public static final Map<String, Status> STATUS = new ConcurrentHashMap<>();
    /** Names of sources the user has switched off. They are never asked. */
    public static final java.util.Set<String> OFF = ConcurrentHashMap.newKeySet();
    /** Names of built-in sources and release pages the user has removed. They are neither shown nor asked. */
    public static final java.util.Set<String> REMOVED = ConcurrentHashMap.newKeySet();
    private static final ExecutorService POOL = Executors.newFixedThreadPool(8);
    private static final ExecutorService HEALTH = Executors.newCachedThreadPool();

    static {
        PROVIDERS.add(new InternetArchive());
        PROVIDERS.add(new Releases());
        PROVIDERS.add(new Gutenberg());
        PROVIDERS.add(new FDroid());
        for (Provider p : PROVIDERS) STATUS.put(p.name(), new Status());
    }

    public static Status status(String name) {
        Status s = STATUS.get(name);
        if (s == null) {
            s = new Status();
            STATUS.put(name, s);
        }
        return s;
    }

    /** Tests every source and records which ones answer. Run at start, daily, and from Settings. */
    public static void checkSources() {
        List<Future<?>> jobs = new ArrayList<>();
        for (final Provider p : PROVIDERS) {
            if (REMOVED.contains(p.name())) continue;
            jobs.add(POOL.submit(new Runnable() {
                @Override public void run() {
                    Status s = status(p.name());
                    try {
                        p.probe();
                        mark(s, null);
                    } catch (Throwable e) {
                        mark(s, plain(e));
                    }
                }
            }));
        }
        for (Future<?> f : jobs) {
            try {
                f.get(20, TimeUnit.SECONDS);
            } catch (Exception ignored) { }
        }
    }

    private static void mark(Status s, String error) {
        long now = System.currentTimeMillis();
        s.checkedAt = now;
        s.error = error;
        if (error == null) {
            s.failures = 0;
            s.active = true;
            s.restUntil = 0;
        } else if (++s.failures >= 2) {
            // Rest a failing source: 15 minutes at first, up to 6 hours, then try it again.
            s.active = false;
            s.restUntil = now + Math.min(6 * 3600000L, 900000L << Math.min(s.failures - 2, 5));
        }
    }

    public static String plain(Throwable e) {
        if (e instanceof SocketTimeoutException) return "Did not answer in time";
        if (e instanceof java.net.UnknownHostException || e instanceof java.net.ConnectException) return "Could not be reached";
        if (e instanceof javax.net.ssl.SSLException) return "Secure connection failed";
        String m = e.getMessage();
        return m == null ? e.getClass().getSimpleName() : m;
    }

    /** Asks every working source that covers the type, side by side, and waits at most 15 seconds. */
    public static Outcome run(final String query, final String type) {
        Outcome out = new Outcome();
        Map<Provider, Future<List<Result>>> jobs = new LinkedHashMap<>();
        long now = System.currentTimeMillis();
        for (final Provider p : PROVIDERS) {
            if (!p.covers(type) || OFF.contains(p.name()) || REMOVED.contains(p.name())) continue;
            Status s = status(p.name());
            if (!s.active && now < s.restUntil) continue;
            out.asked++;
            jobs.put(p, POOL.submit(new java.util.concurrent.Callable<List<Result>>() {
                @Override public List<Result> call() throws Exception {
                    return p.search(query, type);
                }
            }));
        }
        long deadline = now + 15000;
        int unreachable = 0;
        for (Map.Entry<Provider, Future<List<Result>>> e : jobs.entrySet()) {
            Status s = status(e.getKey().name());
            try {
                List<Result> got = e.getValue().get(Math.max(1, deadline - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
                out.results.addAll(got);
                out.answered++;
                mark(s, null);
            } catch (java.util.concurrent.TimeoutException te) {
                e.getValue().cancel(true);
                out.timedOut = true;
                mark(s, "Did not answer in time");
            } catch (Exception ex) {
                Throwable cause = ex.getCause() == null ? ex : ex.getCause();
                if (cause instanceof java.net.UnknownHostException || cause instanceof java.net.ConnectException
                        || cause instanceof java.net.NoRouteToHostException) unreachable++;
                if (cause instanceof SocketTimeoutException) out.timedOut = true;
                mark(s, plain(cause));
            }
        }
        out.offline = out.answered == 0 && unreachable > 0;
        if (out.offline) {
            // No network is not the sources' fault: do not rest them for it.
            for (Provider p : jobs.keySet()) {
                Status s = status(p.name());
                s.failures = 0;
                s.active = true;
                s.restUntil = 0;
            }
        }
        return out;
    }

    // ---------- health ----------

    public static final int HEALTHY = 5, FAIR = 4, DIRECT = 3, WEB_SEED = 3, WEAK = 2, UNKNOWN = 1, DEAD = 0;

    public static int rank(Result r) {
        if (r.isDirect()) return DIRECT;
        int s = r.seeds;
        if (s >= 10) return HEALTHY;
        if (s >= 3) return FAIR;
        if (s <= 0 && r.webSeed) return WEB_SEED;
        if (s >= 1) return WEAK;
        if (s == 0) return DEAD;
        return UNKNOWN;
    }

    public static String label(Result r) {
        if (r.isDirect()) return "Direct";
        int s = r.seeds;
        if (s >= 10) return "Healthy";
        if (s >= 3) return "Fair";
        if (s <= 0 && r.webSeed) return "Web seed";
        if (s >= 1) return "Weak";
        if (s == 0) return "Dead";
        return r.checked ? "Unknown" : "Checking";
    }

    public static final String[] SORTS = {"Most downloaded", "Largest", "Most seeds", "A to Z"};

    /** mode is an index into SORTS. */
    public static void sort(List<Result> list, final int mode) {
        Collections.sort(list, new Comparator<Result>() {
            @Override public int compare(Result a, Result b) {
                if (mode == 1) return Long.compare(b.size, a.size);
                if (mode == 2) {
                    int c = Integer.compare(b.seeds, a.seeds);
                    return c != 0 ? c : Integer.compare(rank(b), rank(a));
                }
                if (mode == 3) return String.valueOf(a.title).compareToIgnoreCase(String.valueOf(b.title));
                int c = Integer.compare(rank(b), rank(a));
                return c != 0 ? c : Long.compare(b.downloads, a.downloads);
            }
        });
    }

    /**
     * Fills in one result in the background: fetches its .torrent, reads size, trackers and web seeds,
     * then asks the trackers for seeds and peers. onUpdate runs each time a number arrives.
     */
    public static void enrich(final Result r, final Runnable onUpdate) {
        POOL.execute(new Runnable() {
            @Override public void run() {
                try {
                    if (r.resolve != null && r.directUrl == null) FDroid.resolve(r);
                    if (r.isDirect()) return;
                    byte[] hash;
                    List<String> trackers = new ArrayList<>();
                    if (r.torrentUrl != null) {
                        Meta m = Meta.fromTorrent(fetch(r.torrentUrl, 4 << 20, 12000, DAY));
                        r.meta = m;
                        r.size = m.totalSize;
                        hash = m.infoHash;
                        trackers.addAll(m.trackers);
                        if (!m.webSeeds.isEmpty()) {
                            for (String w : m.webSeeds) {
                                if (WebSeed.probe(m, w, 6000)) {
                                    r.webSeed = true;
                                    break;
                                }
                            }
                            onUpdate.run();
                        }
                    } else {
                        Magnet mg = Magnet.parse(r.magnet);
                        hash = mg.infoHash;
                        trackers.addAll(mg.trackers);
                    }
                    if (trackers.isEmpty()) Collections.addAll(trackers, Trackers.current);
                    trackerHealth(hash, trackers, new HealthSink() {
                        @Override public void got(int seeds, int peers) {
                            synchronized (r) {
                                if (seeds > r.seeds) r.seeds = seeds;
                                if (peers > r.peers) r.peers = peers;
                            }
                            onUpdate.run();
                        }
                    });
                } catch (Throwable e) {
                    // the row simply stays without numbers
                } finally {
                    r.checked = true;
                    onUpdate.run();
                }
            }
        });
    }

    public interface HealthSink {
        void got(int seeds, int peers);
    }

    /** Asks up to eight trackers at once, six seconds each, and reports every answer as it comes. */
    public static void trackerHealth(final byte[] hash, List<String> trackers, final HealthSink sink) {
        final byte[] pid = new Download(magnetOf(hash)).peerId;
        List<Future<?>> jobs = new ArrayList<>();
        int n = 0;
        for (final String t : trackers) {
            if (++n > 8) break;
            jobs.add(HEALTH.submit(new Runnable() {
                @Override public void run() {
                    try {
                        Tracker.Result tr = Tracker.health(t, hash, pid, 6000);
                        if (tr.seeders >= 0) sink.got(tr.seeders, tr.leechers);
                    } catch (Throwable ignored) { }
                }
            }));
        }
        for (Future<?> f : jobs) {
            try {
                f.get(7, TimeUnit.SECONDS);
            } catch (Exception e) {
                f.cancel(true);
            }
        }
    }

    private static Magnet magnetOf(byte[] hash) {
        Magnet m = new Magnet();
        m.infoHash = hash;
        return m;
    }

    // ---------- fetching with a 24 hour cache ----------

    public static byte[] fetch(String url, int max, int timeoutMs, long maxAge) throws IOException {
        File dir = cacheDir;
        File f = null;
        if (dir != null && maxAge > 0) {
            byte[] u = url.getBytes(StandardCharsets.UTF_8);
            f = new File(dir, Meta.hex(Meta.sha1(u, 0, u.length)));
            if (f.isFile() && System.currentTimeMillis() - f.lastModified() < maxAge) {
                try (InputStream in = new java.io.FileInputStream(f)) {
                    return Tracker.readAll(in, max);
                } catch (IOException e) {
                    // fall through and fetch again
                }
            }
        }
        HttpURLConnection c = WebSeed.open(url, -1, -1, timeoutMs);
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code);
            byte[] body;
            try (InputStream in = c.getInputStream()) {
                body = Tracker.readAll(in, max);
            }
            if (f != null) {
                dir.mkdirs();
                File tmp = new File(dir, f.getName() + ".tmp");
                try (FileOutputStream o = new FileOutputStream(tmp)) {
                    o.write(body);
                }
                tmp.renameTo(f);
            }
            return body;
        } finally {
            c.disconnect();
        }
    }

    /** Removes cached answers older than a day. */
    public static void trimCache() {
        File dir = cacheDir;
        File[] files = dir == null ? null : dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (System.currentTimeMillis() - f.lastModified() > DAY) f.delete();
        }
    }

    static String text(String url, int timeoutMs, long maxAge) throws IOException {
        return new String(fetch(url, 3 << 20, timeoutMs, maxAge), StandardCharsets.UTF_8);
    }

    static String q(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            return s;
        }
    }

    static String unescape(String s) {
        return s.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&#x27;", "'")
                .replace("&lt;", "<").replace("&gt;", ">").trim();
    }

    // ---------- sources the user adds ----------

    /** Runs one search against an address the user is about to add, and returns how many links came back. */
    public static int testCustom(String template, String word) throws IOException {
        return new Custom("test", template).search(word, ALL).size();
    }

    /** Replaces the user's own sources. Each entry is {name, address with %s where the search words go}. */
    public static void setCustom(List<String[]> list) {
        for (Provider p : PROVIDERS) if (p instanceof Custom) PROVIDERS.remove(p);
        for (String[] e : list) PROVIDERS.add(new Custom(e[0], e[1]));
    }

    /**
     * A source typed in by the user. The address is fetched as a plain page or feed, and every magnet link
     * and .torrent link found in it becomes a result. Nothing is known about the site beyond its address.
     */
    public static final class Custom implements Provider {
        private static final Pattern MAGNET = Pattern.compile("magnet:\\?xt=urn:btih:[^\"'<>\\s]+", Pattern.CASE_INSENSITIVE);
        private static final Pattern TORRENT = Pattern.compile("(?:href|url)=[\"']([^\"'<>\\s]+\\.torrent(?:\\?[^\"'<>\\s]*)?)[\"']", Pattern.CASE_INSENSITIVE);
        private static final Pattern TAG = Pattern.compile("<[^>]+>");
        private static final Pattern RSS_TITLE = Pattern.compile("<title>(?:<!\\[CDATA\\[)?(.*?)(?:\\]\\]>)?</title>", Pattern.DOTALL);
        public final String name, template;

        Custom(String name, String template) {
            this.name = name;
            this.template = template;
        }

        @Override public String name() {
            return name;
        }

        @Override public boolean covers(String type) {
            return true;
        }

        @Override public void probe() throws IOException {
            text(template.replace("%s", "test"), 10000, 0);
        }

        @Override public List<Result> search(String query, String type) throws IOException {
            String address = template.replace("%s", q(query));
            String page = text(address, 12000, DAY);
            List<Result> out = new ArrayList<>();
            java.util.Set<String> seen = new java.util.HashSet<>();
            Matcher m = MAGNET.matcher(page);
            while (m.find() && out.size() < 60) {
                String uri = unescape(m.group());
                Magnet mg;
                try {
                    mg = Magnet.parse(uri);
                } catch (Exception e) {
                    continue;
                }
                if (!seen.add(Meta.hex(mg.infoHash))) continue;
                Result r = new Result();
                r.source = name;
                r.magnet = uri;
                r.title = mg.name != null && !mg.name.isEmpty() ? mg.name : nearbyTitle(page, m.start());
                if (r.title == null) r.title = "Magnet " + Meta.hex(mg.infoHash).substring(0, 12);
                out.add(r);
            }
            m = TORRENT.matcher(page);
            while (m.find() && out.size() < 60) {
                String url;
                try {
                    url = new java.net.URL(new java.net.URL(address), unescape(m.group(1))).toString();
                } catch (Exception e) {
                    continue;
                }
                if (!seen.add(url)) continue;
                Result r = new Result();
                r.source = name;
                r.torrentUrl = url;
                String t = nearbyTitle(page, m.start());
                if (t == null) {
                    t = url.substring(url.lastIndexOf('/') + 1).replaceAll("\\.torrent.*$", "");
                    try {
                        t = java.net.URLDecoder.decode(t, "UTF-8");
                    } catch (Exception ignored) { }
                }
                r.title = t;
                out.add(r);
            }
            if (out.isEmpty()) follow(page, address, query, out);
            return out;
        }

        private static final Pattern ANCHOR = Pattern.compile("<a\\s[^>]*href=[\"']([^\"'#<>\\s]+)[\"'][^>]*>(.*?)</a>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

        /**
         * For sites that keep the link on each result's own page: opens up to ten links on the same site
         * whose text contains a search word, and takes the first magnet or .torrent link from each.
         */
        private void follow(String page, String address, String query, final List<Result> out) {
            String[] words = query.toLowerCase().split("\\s+");
            final java.util.LinkedHashMap<String, String> pages = new java.util.LinkedHashMap<>();
            String host;
            try {
                host = new java.net.URL(address).getHost();
            } catch (Exception e) {
                return;
            }
            Matcher m = ANCHOR.matcher(page);
            while (m.find() && pages.size() < 10) {
                String text = unescape(TAG.matcher(m.group(2)).replaceAll(" ")).replaceAll("\\s+", " ").trim();
                if (text.length() < 4) continue;
                boolean match = false;
                for (String w : words) if (w.length() > 1 && text.toLowerCase().contains(w)) match = true;
                if (!match) continue;
                try {
                    java.net.URL u = new java.net.URL(new java.net.URL(address), unescape(m.group(1)));
                    if (!u.getHost().equals(host) || !u.getProtocol().startsWith("http")) continue;
                    if (!pages.containsKey(u.toString())) pages.put(u.toString(), text);
                } catch (Exception e) {
                    // not a usable link
                }
            }
            List<Future<Result>> jobs = new ArrayList<>();
            for (final Map.Entry<String, String> e : pages.entrySet()) {
                jobs.add(HEALTH.submit(new java.util.concurrent.Callable<Result>() {
                    @Override public Result call() throws Exception {
                        String sub = text(e.getKey(), 8000, DAY);
                        Result r = new Result();
                        r.source = name;
                        r.title = e.getValue();
                        Matcher mm = MAGNET.matcher(sub);
                        if (mm.find()) {
                            r.magnet = unescape(mm.group());
                            Magnet.parse(r.magnet);
                            return r;
                        }
                        Matcher tm = TORRENT.matcher(sub);
                        if (tm.find()) {
                            r.torrentUrl = new java.net.URL(new java.net.URL(e.getKey()), unescape(tm.group(1))).toString();
                            return r;
                        }
                        return null;
                    }
                }));
            }
            long deadline = System.currentTimeMillis() + 10000;
            for (Future<Result> j : jobs) {
                try {
                    Result r = j.get(Math.max(1, deadline - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
                    if (r != null) out.add(r);
                } catch (Exception e) {
                    j.cancel(true);
                }
            }
        }

        /** In a feed, the item's own title. Otherwise nothing: the magnet's name or the file name is used. */
        private static String nearbyTitle(String page, int at) {
            int item = Math.max(page.lastIndexOf("<item", at), page.lastIndexOf("<entry", at));
            if (item < 0) return null;
            Matcher t = RSS_TITLE.matcher(page).region(item, at);
            if (!t.find()) return null;
            String s = unescape(TAG.matcher(t.group(1)).replaceAll(" ")).replaceAll("\\s+", " ").trim();
            return s.isEmpty() ? null : s;
        }
    }

    // ---------- Internet Archive ----------

    static final class InternetArchive implements Provider {
        @Override public String name() {
            return "Internet Archive";
        }

        @Override public boolean covers(String type) {
            return true;
        }

        @Override public void probe() throws IOException {
            text("https://archive.org/advancedsearch.php?q=identifier%3ABigBuckBunny_124&fl[]=identifier&rows=1&output=json", 10000, 0);
        }

        @SuppressWarnings("unchecked")
        @Override public List<Result> search(String query, String type) throws IOException {
            String terms = query.replaceAll("[():\\[\\]{}\"^~*?\\\\/!+-]", " ").trim();
            String q = "(" + terms + ") AND format:(\"Archive BitTorrent\")";
            String mt = VIDEO.equals(type) ? "movies" : AUDIO.equals(type) ? "audio" : BOOKS.equals(type) ? "texts"
                    : SOFTWARE.equals(type) ? "software" : null;
            if (mt != null) q += " AND mediatype:" + mt;
            String url = "https://archive.org/advancedsearch.php?q=" + q(q)
                    + "&fl[]=identifier&fl[]=title&fl[]=item_size&fl[]=downloads&fl[]=mediatype&sort[]=downloads+desc&rows=30&output=json";
            Object o = Json.parse(text(url, 12000, DAY));
            List<Result> out = new ArrayList<>();
            Object resp = o instanceof Map ? ((Map<String, Object>) o).get("response") : null;
            Object docs = resp instanceof Map ? ((Map<String, Object>) resp).get("docs") : null;
            if (!(docs instanceof List)) throw new IOException("Unexpected answer");
            for (Object d : (List<Object>) docs) {
                if (!(d instanceof Map)) continue;
                Map<String, Object> m = (Map<String, Object>) d;
                String id = Json.text(m.get("identifier"));
                if (id == null) continue;
                Result r = new Result();
                r.source = name();
                String t = Json.text(m.get("title"));
                r.title = t == null || t.isEmpty() ? id : t;
                r.detail = id;
                r.size = Json.number(m.get("item_size"), -1);
                r.downloads = Json.number(m.get("downloads"), -1);
                String kind = String.valueOf(Json.text(m.get("mediatype")));
                r.type = kind.equals("movies") ? VIDEO : kind.equals("audio") || kind.equals("etree") ? AUDIO
                        : kind.equals("texts") ? BOOKS : kind.equals("software") ? SOFTWARE : ALL;
                r.torrentUrl = "https://archive.org/download/" + WebSeed.encodePath(id) + "/" + WebSeed.encodePath(id) + "_archive.torrent";
                out.add(r);
            }
            return out;
        }
    }

    // ---------- official open-source release pages ----------

    static final class Releases implements Provider {
        private static final Pattern LINK = Pattern.compile("href=\"([^\"]+\\.torrent)\"|href=\"(magnet:\\?[^\"]+)\"");

        @Override public String name() {
            return "Open-source releases";
        }

        @Override public boolean covers(String type) {
            return ALL.equals(type) || SOFTWARE.equals(type);
        }

        @Override public void probe() throws IOException {
            IOException last = null;
            int good = 0;
            for (String[] page : Sources.RELEASE_PAGES) {
                if (REMOVED.contains(page[0])) continue;
                Status s = status(page[0]);
                try {
                    text(page[2], 8000, 0);
                    mark(s, null);
                    good++;
                } catch (IOException e) {
                    mark(s, plain(e));
                    last = e;
                }
            }
            if (good == 0 && last != null) throw last;
        }

        @Override public List<Result> search(String query, String type) throws IOException {
            final String[] words = query.toLowerCase().trim().split("\\s+");
            final List<Result> out = Collections.synchronizedList(new ArrayList<Result>());
            final java.util.concurrent.atomic.AtomicInteger good = new java.util.concurrent.atomic.AtomicInteger();
            final String[] lastError = new String[1];
            List<Future<?>> jobs = new ArrayList<>();
            long now = System.currentTimeMillis();
            for (final String[] page : Sources.RELEASE_PAGES) {
                if (REMOVED.contains(page[0])) continue;
                // Only read pages whose name could match, and skip pages that are resting.
                boolean hit = false;
                for (String w : words) if ((page[0] + " " + page[1]).toLowerCase().contains(w)) hit = true;
                final Status s = status(page[0]);
                if (!hit || (!s.active && now < s.restUntil)) continue;
                jobs.add(HEALTH.submit(new Runnable() {
                    @Override public void run() {
                        try {
                            String html = text(page[2], 8000, DAY);
                            Set<String> seen = new LinkedHashSet<>();
                            Matcher m = LINK.matcher(html);
                            while (m.find()) {
                                String link = unescape(m.group(1) != null ? m.group(1) : m.group(2));
                                if (!seen.add(link)) continue;
                                Result r = new Result();
                                r.source = name();
                                r.type = SOFTWARE;
                                if (link.startsWith("magnet:")) {
                                    r.magnet = link;
                                    Magnet mg = Magnet.parse(link);
                                    r.title = mg.name != null ? mg.name : page[0];
                                } else {
                                    r.torrentUrl = new URL(new URL(page[2]), link).toString();
                                    String file = link.substring(link.lastIndexOf('/') + 1);
                                    r.title = Magnet.dec(file.substring(0, file.length() - 8));
                                }
                                r.detail = page[0] + ", official page";
                                String hay = (r.title + " " + page[0] + " " + page[1]).toLowerCase();
                                boolean all = true;
                                for (String w : words) if (!hay.contains(w)) all = false;
                                if (all) out.add(r);
                            }
                            mark(s, null);
                            good.incrementAndGet();
                        } catch (Throwable e) {
                            mark(s, plain(e));
                            lastError[0] = plain(e);
                        }
                    }
                }));
            }
            for (Future<?> f : jobs) {
                try {
                    f.get(10, TimeUnit.SECONDS);
                } catch (Exception ignored) { }
            }
            // Pages were asked and none answered: that is a failure, not an empty result.
            if (!jobs.isEmpty() && good.get() == 0) throw new IOException(lastError[0] == null ? "Did not answer in time" : lastError[0]);
            return new ArrayList<>(out);
        }
    }

    // ---------- Project Gutenberg (books, plain downloads) ----------

    static final class Gutenberg implements Provider {
        private static final Pattern ENTRY = Pattern.compile("<entry>(.*?)</entry>", Pattern.DOTALL);
        private static final Pattern ID = Pattern.compile("<id>https?://www\\.gutenberg\\.org/ebooks/(\\d+)\\.opds</id>");
        private static final Pattern TITLE = Pattern.compile("<title>(.*?)</title>", Pattern.DOTALL);
        private static final Pattern AUTHOR = Pattern.compile("<content type=\"text\">(.*?)</content>", Pattern.DOTALL);

        @Override public String name() {
            return "Project Gutenberg";
        }

        @Override public boolean covers(String type) {
            return ALL.equals(type) || BOOKS.equals(type);
        }

        @Override public void probe() throws IOException {
            if (!text("https://www.gutenberg.org/ebooks/search.opds/?query=austen", 10000, 0).contains("<entry>")) throw new IOException("Unexpected answer");
        }

        @Override public List<Result> search(String query, String type) throws IOException {
            String xml = text("https://www.gutenberg.org/ebooks/search.opds/?query=" + q(query), 12000, DAY);
            List<Result> out = new ArrayList<>();
            Matcher e = ENTRY.matcher(xml);
            while (e.find()) {
                String body = e.group(1);
                Matcher id = ID.matcher(body), t = TITLE.matcher(body), a = AUTHOR.matcher(body);
                if (!id.find() || !t.find()) continue;
                Result r = new Result();
                r.source = name();
                r.type = BOOKS;
                r.title = unescape(t.group(1));
                r.detail = a.find() ? unescape(a.group(1)) : "Book " + id.group(1);
                r.directUrl = "https://www.gutenberg.org/ebooks/" + id.group(1) + ".epub3.images";
                r.fileName = Download.cleanName(r.title + (a.reset().find() ? " - " + unescape(a.group(1)) : "")) + ".epub";
                r.checked = true;
                out.add(r);
            }
            return out;
        }
    }

    // ---------- F-Droid (open-source Android apps, plain downloads) ----------

    static final class FDroid implements Provider {
        private static final Pattern PKG = Pattern.compile(
                "class=\"package-header\" href=\"https://f-droid\\.org/[a-zA-Z_-]+/packages/([^\"/]+)/?\".*?class=\"package-name\">\\s*(.*?)\\s*</h4>.*?class=\"package-summary\">(.*?)</span>",
                Pattern.DOTALL);

        @Override public String name() {
            return "F-Droid";
        }

        @Override public boolean covers(String type) {
            return ALL.equals(type) || SOFTWARE.equals(type);
        }

        @Override public void probe() throws IOException {
            if (!text("https://f-droid.org/api/v1/packages/org.fdroid.fdroid", 10000, 0).contains("suggestedVersionCode")) throw new IOException("Unexpected answer");
        }

        @Override public List<Result> search(String query, String type) throws IOException {
            String html = text("https://search.f-droid.org/?q=" + q(query) + "&lang=en", 12000, DAY);
            List<Result> out = new ArrayList<>();
            Matcher m = PKG.matcher(html);
            while (m.find() && out.size() < 15) {
                Result r = new Result();
                r.source = name();
                r.type = SOFTWARE;
                r.title = unescape(m.group(2));
                r.detail = unescape(m.group(3));
                r.resolve = m.group(1);
                r.fileName = Download.cleanName(r.title + " " + m.group(1)) + ".apk";
                out.add(r);
            }
            return out;
        }

        /** Looks up the current version and builds the address of the APK in the official repository. */
        @SuppressWarnings("unchecked")
        static void resolve(Result r) throws IOException {
            Object o = Json.parse(text("https://f-droid.org/api/v1/packages/" + r.resolve, 10000, DAY));
            long code = o instanceof Map ? Json.number(((Map<String, Object>) o).get("suggestedVersionCode"), -1) : -1;
            if (code <= 0) throw new IOException("No published version");
            r.directUrl = "https://f-droid.org/repo/" + r.resolve + "_" + code + ".apk";
        }
    }
}
