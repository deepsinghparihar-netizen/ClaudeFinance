package org.claudetorrent;

/**
 * Public trackers used when a magnet link or torrent carries none.
 * Edit this list here, or in the app under Settings, Tracker list.
 * None of these needs an account.
 */
public final class Trackers {
    public static final String[] DEFAULTS = {
        "udp://tracker.opentrackr.org:1337/announce",
        "udp://open.demonii.com:1337/announce",
        "udp://open.stealth.si:80/announce",
        "udp://tracker.torrent.eu.org:451/announce",
        "udp://exodus.desync.com:6969/announce",
        "udp://explodie.org:6969/announce",
        "udp://tracker.dler.org:6969/announce",
        "http://tracker.opentrackr.org:1337/announce",
    };

    /** The list in use. The app replaces it with the saved one from Settings. */
    public static volatile String[] current = DEFAULTS;
}
