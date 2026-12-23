package org.claudetorrent;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * The list of downloads, kept for the whole life of the process and saved after every change.
 * Everything here runs on the main thread; the downloads do their own work on their own threads.
 */
final class Engine {

    static final class Item {
        String id;
        Download d;
        Uri tree;
        long added;
        boolean want;        // the user wants this running
        boolean told;        // the Finished notification was shown
    }

    private static Engine instance;

    static Engine get(Context c) {
        if (instance == null) instance = new Engine(c.getApplicationContext());
        return instance;
    }

    final Context app;
    final List<Item> items = new ArrayList<>();
    final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    volatile Runnable listener;      // the screen, when it is showing
    boolean serviceRunning;
    volatile boolean portMapped;
    private volatile long mappedAt;
    private boolean savePending;

    private Engine(Context c) {
        app = c;
        prefs = c.getSharedPreferences("engine", Context.MODE_PRIVATE);
        Tokens.init(c);
        Search.cacheDir = new File(c.getCacheDir(), "search");
        applySettings();
        loadSources();
        load();
        new Thread(new Runnable() {
            @Override public void run() {
                Search.trimCache();
                // Once a day, test every source so searches only use the ones that work.
                if (System.currentTimeMillis() - prefs.getLong("sourcesChecked", 0) > Search.DAY) refreshSources();
            }
        }).start();
        schedule();
    }

    // ---------- settings ----------

    boolean share() { return prefs.getBoolean("share", true); }
    int uploadLimitKb() { return prefs.getInt("uploadLimit", 0); }
    boolean wifiOnly() { return prefs.getBoolean("wifiOnly", false); }
    int maxActive() { return prefs.getInt("maxActive", 3); }

    String trackerText() {
        String s = prefs.getString("trackers", null);
        if (s != null) return s;
        StringBuilder sb = new StringBuilder();
        for (String t : Trackers.DEFAULTS) sb.append(t).append('\n');
        return sb.toString();
    }

    void applySettings() {
        Config.share = share();
        Config.uploadLimit = uploadLimitKb() * 1024;
        Config.downloadLimit = prefs.getInt("downloadLimit", 0) * 1024;
        Config.pex = prefs.getBoolean("pex", true);
        Dht.enabled = prefs.getBoolean("dht", true);
        final boolean incoming = prefs.getBoolean("incoming", true);
        new Thread(new Runnable() {
            @Override public void run() {
                if (!incoming) {
                    Listener.stop();
                    portMapped = false;
                    return;
                }
                int port = Listener.start(Config.PORT);
                // Ask the router at most every half hour: its answer can take seconds.
                if (port > 0 && System.currentTimeMillis() - mappedAt > 1800000) {
                    mappedAt = System.currentTimeMillis();
                    portMapped = Upnp.map(port, "Claude Torrent");
                }
            }
        }, "listen-setup").start();
        List<String> list = new ArrayList<>();
        for (String line : trackerText().split("\n")) {
            line = line.trim();
            if (line.startsWith("udp://") || line.startsWith("http://") || line.startsWith("https://")) list.add(line);
        }
        Trackers.current = list.toArray(new String[0]);
    }

    // ---------- sources ----------

    /** Tests every search source and remembers the outcome. Runs on a background thread. */
    void refreshSources() {
        Search.checkSources();
        saveSources();
        prefs.edit().putLong("sourcesChecked", System.currentTimeMillis()).apply();
        ping();
    }

    void saveSources() {
        try {
            JSONObject o = new JSONObject();
            for (java.util.Map.Entry<String, Search.Status> e : Search.STATUS.entrySet()) {
                JSONObject s = new JSONObject();
                s.put("active", e.getValue().active);
                s.put("checkedAt", e.getValue().checkedAt);
                s.put("restUntil", e.getValue().restUntil);
                s.put("failures", e.getValue().failures);
                if (e.getValue().error != null) s.put("error", e.getValue().error);
                o.put(e.getKey(), s);
            }
            prefs.edit().putString("sources", o.toString()).apply();
        } catch (Exception ignored) { }
    }

    private void loadSources() {
        try {
            JSONObject o = new JSONObject(prefs.getString("sources", "{}"));
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                JSONObject s = o.getJSONObject(k);
                Search.Status st = Search.status(k);
                st.active = s.optBoolean("active", true);
                st.checkedAt = s.optLong("checkedAt");
                st.restUntil = s.optLong("restUntil");
                st.failures = s.optInt("failures");
                st.error = s.has("error") ? s.getString("error") : null;
            }
        } catch (Exception ignored) { }
    }

    // ---------- the list ----------

    private File torrentFile(String id) {
        File dir = new File(app.getFilesDir(), "torrents");
        dir.mkdirs();
        return new File(dir, id + ".torrent");
    }

    private void load() {
        try {
            JSONArray arr = new JSONArray(prefs.getString("items", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                try {
                    JSONObject o = arr.getJSONObject(i);
                    Item it = new Item();
                    it.id = o.getString("id");
                    it.tree = Uri.parse(o.getString("tree"));
                    it.added = o.optLong("added");
                    String state = o.optString("state", "paused");
                    if (o.has("url")) {
                        it.d = new Download(o.getString("url"), o.getString("name"), o.optLong("size", -1));
                    } else {
                        byte[] bytes;
                        try (FileInputStream in = new FileInputStream(torrentFile(it.id))) {
                            bytes = Tracker.readAll(in, 32 << 20);
                        }
                        it.d = new Download(Meta.fromTorrent(bytes));
                        String sel = o.optString("selected", "");
                        if (!sel.isEmpty()) {
                            boolean[] b = new boolean[sel.length()];
                            for (int k = 0; k < b.length; k++) b[k] = sel.charAt(k) == '1';
                            it.d.selected = b;
                        }
                    }
                    it.d.sequential = o.optBoolean("sequential", false);
                    it.d.wantedBytes = o.optLong("wanted", it.d.wantedBytes);
                    it.d.doneBytes = o.optLong("done", 0);
                    if (state.equals("finished")) {
                        it.d.state = Download.FINISHED;
                        it.d.needCheck = false;
                        it.d.doneBytes = it.d.wantedBytes;
                        it.told = true;
                    } else {
                        it.want = state.equals("run");
                        it.d.state = it.want ? Download.QUEUED : Download.PAUSED;
                    }
                    wire(it);
                    items.add(it);
                } catch (Exception e) {
                    // one broken entry must not lose the rest
                }
            }
        } catch (Exception ignored) { }
    }

    void save() {
        if (savePending) return;
        savePending = true;
        main.postDelayed(new Runnable() {
            @Override public void run() {
                savePending = false;
                saveNow();
            }
        }, 500);
    }

    void saveNow() {
        try {
            JSONArray arr = new JSONArray();
            for (Item it : items) {
                JSONObject o = new JSONObject();
                o.put("id", it.id);
                o.put("tree", it.tree.toString());
                o.put("added", it.added);
                o.put("name", it.d.name());
                o.put("state", it.d.state == Download.FINISHED ? "finished" : it.want ? "run" : "paused");
                o.put("wanted", it.d.wantedBytes);
                o.put("done", it.d.doneBytes);
                o.put("sequential", it.d.sequential);
                if (it.d.isDirect()) {
                    o.put("url", it.d.directUrl);
                    o.put("size", it.d.meta.totalSize);
                } else if (it.d.selected != null) {
                    StringBuilder sb = new StringBuilder();
                    for (boolean b : it.d.selected) sb.append(b ? '1' : '0');
                    o.put("selected", sb.toString());
                }
                arr.put(o);
            }
            prefs.edit().putString("items", arr.toString()).apply();
        } catch (Exception ignored) { }
    }

    private void wire(final Item it) {
        final Uri tree = it.tree;
        it.d.storageFactory = new Storage.Factory() {
            @Override public Storage open(Meta meta) throws IOException {
                return new SafStorage(app, tree, meta);
            }
        };
        it.d.onChange = new Runnable() {
            @Override public void run() {
                main.post(new Runnable() {
                    @Override public void run() {
                        changed(it);
                    }
                });
            }
        };
    }

    Item find(byte[] hash) {
        String id = Meta.hex(hash);
        for (Item it : items) if (it.id.equals(id)) return it;
        return null;
    }

    Item add(Meta meta, boolean[] selected, Uri tree) throws IOException {
        Item old = find(meta.infoHash);
        if (old != null) return old;
        Item it = new Item();
        it.id = Meta.hex(meta.infoHash);
        try (FileOutputStream o = new FileOutputStream(torrentFile(it.id))) {
            o.write(meta.toTorrentBytes());
        }
        it.d = new Download(meta);
        it.d.selected = selected;
        return finishAdd(it, tree);
    }

    Item addDirect(String url, String name, long size, Uri tree) {
        Download d = new Download(url, name, size);
        Item old = find(d.infoHash);
        if (old != null) return old;
        Item it = new Item();
        it.id = Meta.hex(d.infoHash);
        it.d = d;
        d.fresh = true;
        return finishAdd(it, tree);
    }

    private Item finishAdd(Item it, Uri tree) {
        it.tree = tree;
        it.added = System.currentTimeMillis();
        it.want = true;
        it.d.state = Download.QUEUED;
        wire(it);
        items.add(0, it);
        saveNow();
        schedule();
        return it;
    }

    void resume(Item it) {
        if (it.d.state == Download.FINISHED) return;
        if (it.d.state == Download.ERROR) it.d.state = Download.PAUSED;
        it.want = true;
        it.d.reason = null;
        if (!it.d.active()) it.d.state = Download.QUEUED;
        save();
        schedule();
    }

    void pause(Item it) {
        it.want = false;
        if (it.d.state != Download.FINISHED) it.d.stop(Download.PAUSED);
        it.d.reason = null;
        save();
        schedule();
    }

    void pauseAll() {
        for (Item it : items) if (it.want) pause(it);
    }

    void recheck(Item it) {
        it.d.stop(Download.PAUSED);
        it.d.needCheck = true;
        it.told = false;
        it.d.state = Download.PAUSED;
        resume(it);
    }

    void setFolder(Item it, Uri tree) {
        it.d.stop(Download.PAUSED);
        it.tree = tree;
        it.d.needCheck = true;
        it.d.needsFolder = false;
        wire(it);
        resume(it);
    }

    void remove(final Item it, final boolean deleteFiles) {
        items.remove(it);
        it.want = false;
        it.d.onChange = null;
        it.d.stop(Download.PAUSED);
        torrentFile(it.id).delete();
        app.getSystemService(NotificationManager.class).cancel(it.id.hashCode());
        if (deleteFiles) {
            new Thread(new Runnable() {
                @Override public void run() {
                    it.d.join();
                    SafStorage.delete(app, it.tree, it.d.meta);
                }
            }).start();
        }
        saveNow();
        schedule();
    }

    private void changed(Item it) {
        if (!items.contains(it)) return;
        int s = it.d.state;
        if (s == Download.FINISHED) {
            it.want = false;
            if (!it.told) {
                it.told = true;
                notifyFinished(it);
            }
        } else if (s == Download.ERROR || (s == Download.PAUSED && it.d.reason != null)) {
            it.want = false;
        }
        save();
        schedule();
    }

    boolean onWifi() {
        try {
            ConnectivityManager cm = app.getSystemService(ConnectivityManager.class);
            NetworkCapabilities nc = cm.getNetworkCapabilities(cm.getActiveNetwork());
            return nc != null && (nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET));
        } catch (Throwable e) {
            return true;
        }
    }

    /** Starts and queues downloads to respect "maximum active" and "Wi-Fi only". Called after every change and once a second. */
    void schedule() {
        boolean allowed = !wifiOnly() || onWifi();
        int max = maxActive();
        int running = 0;
        // Oldest first, so the queue is fair.
        for (int i = items.size() - 1; i >= 0; i--) {
            Item it = items.get(i);
            Download d = it.d;
            if (!it.want) continue;
            if (!allowed) {
                if (d.active()) d.stop(Download.QUEUED);
                d.state = Download.QUEUED;
                d.reason = "Waiting for Wi-Fi";
            } else if (d.active()) {
                if (running < max) {
                    running++;
                } else {
                    d.stop(Download.QUEUED);
                }
            } else if (d.state == Download.QUEUED || d.state == Download.PAUSED) {
                if (running < max) {
                    d.reason = null;
                    d.start();
                    running++;
                } else {
                    d.state = Download.QUEUED;
                    d.reason = null;
                }
            }
        }
        if (anyWanted() && !serviceRunning) {
            try {
                app.startForegroundService(new Intent(app, TorrentService.class));
                serviceRunning = true;
            } catch (Throwable e) {
                // Not allowed from the background; the next time the app is opened it starts.
            }
        }
        ping();
    }

    void resumeAll() {
        for (Item it : new ArrayList<>(items)) {
            if (!it.want && it.d.state != Download.FINISHED && !it.d.needsFolder) resume(it);
        }
    }

    /** Takes finished downloads off the list. Their files stay where they are. */
    void clearFinished() {
        for (Item it : new ArrayList<>(items)) if (it.d.state == Download.FINISHED) remove(it, false);
    }

    boolean anyWanted() {
        for (Item it : items) if (it.want) return true;
        return false;
    }

    int activeCount() {
        int n = 0;
        for (Item it : items) if (it.d.active()) n++;
        return n;
    }

    long totalSpeed() {
        long s = 0;
        for (Item it : items) if (it.d.active()) s += it.d.speedDown();
        return s;
    }

    void ping() {
        final Runnable l = listener;
        if (l == null) return;
        if (Looper.myLooper() == Looper.getMainLooper()) l.run(); else main.post(l);
    }

    // ---------- notifications ----------

    static final String CH_PROGRESS = "downloads", CH_DONE = "finished";

    void channels() {
        NotificationManager nm = app.getSystemService(NotificationManager.class);
        NotificationChannel a = new NotificationChannel(CH_PROGRESS, "Downloads in progress", NotificationManager.IMPORTANCE_LOW);
        a.setShowBadge(false);
        nm.createNotificationChannel(a);
        nm.createNotificationChannel(new NotificationChannel(CH_DONE, "Finished downloads", NotificationManager.IMPORTANCE_DEFAULT));
    }

    PendingIntent openApp() {
        Intent i = new Intent(app, MainActivity.class).putExtra("tab", 1).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(app, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private void notifyFinished(Item it) {
        try {
            channels();
            Notification n = new Notification.Builder(app, CH_DONE)
                    .setSmallIcon(R.drawable.ic_stat)
                    .setColor(Tokens.CLAY)
                    .setContentTitle("Finished: " + it.d.name())
                    .setContentText("Saved in " + SafStorage.folderName(it.tree))
                    .setContentIntent(openApp())
                    .setAutoCancel(true)
                    .build();
            app.getSystemService(NotificationManager.class).notify(it.id.hashCode(), n);
        } catch (Throwable ignored) { }
    }
}
