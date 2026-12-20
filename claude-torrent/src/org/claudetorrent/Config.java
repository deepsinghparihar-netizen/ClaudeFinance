package org.claudetorrent;

/** Settings the engine reads while it runs. The app keeps them in step with the Settings screen. */
public final class Config {
    public static volatile boolean share = true;       // upload to peers while downloading
    public static volatile int uploadLimit = 0;         // bytes per second, 0 means no limit
    public static final int MAX_PEERS = 30;
    public static final int PIPELINE = 8;
    public static final int BLOCK = 16384;
    public static final int PORT = 6881;

    private static long nextFree;

    /** Upload limiter. Returns how long the caller should wait before sending n bytes. */
    static synchronized long reserve(int n) {
        int limit = uploadLimit;
        if (limit <= 0) return 0;
        long now = System.currentTimeMillis();
        long wait = Math.max(0, nextFree - now);
        nextFree = Math.max(now, nextFree) + n * 1000L / limit;
        return wait;
    }
}
