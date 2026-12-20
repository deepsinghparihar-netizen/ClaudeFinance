package org.claudetorrent;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;

/** A parsed magnet link: xt=urn:btih (40 hex or 32 base32), dn, tr and ws. */
public final class Magnet {
    public byte[] infoHash;
    public String name;
    public final List<String> trackers = new ArrayList<>();
    public final List<String> webSeeds = new ArrayList<>();

    public static Magnet parse(String uri) throws IOException {
        if (uri == null) throw new IOException("Not a magnet link");
        uri = uri.trim();
        if (!uri.regionMatches(true, 0, "magnet:?", 0, 8)) throw new IOException("Not a magnet link");
        Magnet m = new Magnet();
        for (String part : uri.substring(8).split("&")) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            String k = part.substring(0, eq).toLowerCase();
            String v = dec(part.substring(eq + 1));
            if (k.equals("xt") || k.startsWith("xt.")) {
                if (v.regionMatches(true, 0, "urn:btih:", 0, 9) && m.infoHash == null) m.infoHash = hash(v.substring(9));
            } else if (k.equals("dn")) {
                m.name = v;
            } else if (k.equals("tr") || k.startsWith("tr.")) {
                if ((v.startsWith("http://") || v.startsWith("https://") || v.startsWith("udp://")) && !m.trackers.contains(v)) m.trackers.add(v);
            } else if (k.equals("ws")) {
                Meta.addWebSeed(m.webSeeds, v);
            }
        }
        if (m.infoHash == null) throw new IOException("The magnet link has no usable info hash");
        return m;
    }

    static byte[] hash(String s) throws IOException {
        s = s.trim();
        byte[] out = new byte[20];
        if (s.length() == 40) {
            for (int i = 0; i < 20; i++) {
                int hi = Character.digit(s.charAt(i * 2), 16), lo = Character.digit(s.charAt(i * 2 + 1), 16);
                if (hi < 0 || lo < 0) throw new IOException("The magnet link has a bad info hash");
                out[i] = (byte) (hi << 4 | lo);
            }
            return out;
        }
        if (s.length() == 32) {
            long buf = 0;
            int bits = 0, n = 0;
            for (int i = 0; i < 32; i++) {
                int v = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(Character.toUpperCase(s.charAt(i)));
                if (v < 0) throw new IOException("The magnet link has a bad info hash");
                buf = (buf << 5) | v;
                bits += 5;
                if (bits >= 8) {
                    bits -= 8;
                    out[n++] = (byte) (buf >> bits);
                }
            }
            return out;
        }
        throw new IOException("The magnet link has a bad info hash");
    }

    public String uri() {
        StringBuilder sb = new StringBuilder("magnet:?xt=urn:btih:").append(Meta.hex(infoHash));
        if (name != null) sb.append("&dn=").append(enc(name));
        for (String t : trackers) sb.append("&tr=").append(enc(t));
        for (String w : webSeeds) sb.append("&ws=").append(enc(w));
        return sb.toString();
    }

    static String dec(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (UnsupportedEncodingException | IllegalArgumentException e) {
            return s;
        }
    }

    static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            return s;
        }
    }
}
