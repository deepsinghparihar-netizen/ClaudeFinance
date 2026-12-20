package org.claudetorrent;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Everything read from a .torrent file or from an info dictionary fetched through a magnet link. */
public final class Meta {

    public static final class FileEntry {
        public String path;     // relative path with "/" between parts; starts with the torrent name when multi-file
        public long length;
        public long offset;     // where the file starts in the torrent's single run of bytes
        public boolean pad;     // BEP 47 padding file: never stored
    }

    /** A run of bytes inside one file. */
    public static final class Span {
        public int file;
        public long offset;
        public int length;
    }

    public byte[] infoHash;
    public byte[] infoBytes;
    public byte[] pieces;
    public String name;
    public int pieceLength;
    public int numPieces;
    public long totalSize;
    public boolean multi;
    public boolean isPrivate;
    public final List<FileEntry> files = new ArrayList<>();
    public final List<String> trackers = new ArrayList<>();
    public final List<String> webSeeds = new ArrayList<>();

    @SuppressWarnings("unchecked")
    public static Meta fromTorrent(byte[] torrent) throws IOException {
        Bencode.Decoded d = Bencode.decodeFull(torrent, 0);
        if (!(d.value instanceof Map) || d.infoStart < 0) throw new IOException("This is not a torrent file");
        Map<String, Object> root = (Map<String, Object>) d.value;
        byte[] info = new byte[d.infoEnd - d.infoStart];
        System.arraycopy(torrent, d.infoStart, info, 0, info.length);
        Meta m = fromInfo(info);
        addTracker(m.trackers, Bencode.str(root.get("announce")));
        Object al = root.get("announce-list");
        if (al instanceof List) {
            for (Object tier : (List<Object>) al) {
                if (tier instanceof List) {
                    for (Object t : (List<Object>) tier) addTracker(m.trackers, Bencode.str(t));
                } else {
                    addTracker(m.trackers, Bencode.str(tier));
                }
            }
        }
        Object ul = root.get("url-list");
        if (ul instanceof List) {
            for (Object u : (List<Object>) ul) addWebSeed(m.webSeeds, Bencode.str(u));
        } else {
            addWebSeed(m.webSeeds, Bencode.str(ul));
        }
        return m;
    }

    /** Parses a raw info dictionary. The bytes are kept as they are; their SHA-1 is the info hash. */
    @SuppressWarnings("unchecked")
    public static Meta fromInfo(byte[] info) throws IOException {
        Object o = Bencode.decode(info);
        if (!(o instanceof Map)) throw new IOException("The torrent data is not valid");
        Map<String, Object> im = (Map<String, Object>) o;
        Meta m = new Meta();
        m.infoBytes = info;
        m.infoHash = sha1(info, 0, info.length);
        Object nm = im.containsKey("name.utf-8") ? im.get("name.utf-8") : im.get("name");
        m.name = safePart(Bencode.str(nm));
        m.pieceLength = (int) Bencode.num(im.get("piece length"), 0);
        Object pc = im.get("pieces");
        if (!(pc instanceof byte[]) || m.pieceLength <= 0) throw new IOException("The torrent data is not valid");
        m.pieces = (byte[]) pc;
        m.isPrivate = Bencode.num(im.get("private"), 0) == 1;
        Object fl = im.get("files");
        long off = 0;
        if (fl instanceof List) {
            m.multi = true;
            for (Object fo : (List<Object>) fl) {
                if (!(fo instanceof Map)) throw new IOException("The torrent data is not valid");
                Map<String, Object> fm = (Map<String, Object>) fo;
                Object po = fm.containsKey("path.utf-8") ? fm.get("path.utf-8") : fm.get("path");
                if (!(po instanceof List) || ((List<Object>) po).isEmpty()) throw new IOException("The torrent data is not valid");
                StringBuilder sb = new StringBuilder(m.name);
                for (Object part : (List<Object>) po) sb.append('/').append(safePart(Bencode.str(part)));
                FileEntry f = new FileEntry();
                f.path = sb.toString();
                f.length = Bencode.num(fm.get("length"), -1);
                if (f.length < 0) throw new IOException("The torrent data is not valid");
                f.offset = off;
                String attr = Bencode.str(fm.get("attr"));
                f.pad = attr != null && attr.indexOf('p') >= 0;
                off += f.length;
                m.files.add(f);
            }
        } else {
            FileEntry f = new FileEntry();
            f.path = m.name;
            f.length = Bencode.num(im.get("length"), -1);
            if (f.length < 0) throw new IOException("The torrent data is not valid");
            off = f.length;
            m.files.add(f);
        }
        m.totalSize = off;
        m.numPieces = m.pieces.length / 20;
        long expect = (m.totalSize + m.pieceLength - 1) / m.pieceLength;
        if (m.totalSize <= 0 || m.pieces.length % 20 != 0 || expect != m.numPieces) {
            throw new IOException("The torrent data is not valid");
        }
        return m;
    }

    /** One path part. Anything that could climb out of the save folder is refused. */
    static String safePart(String s) throws IOException {
        if (s == null || s.isEmpty() || s.equals(".") || s.equals("..")
                || s.indexOf('/') >= 0 || s.indexOf('\\') >= 0 || s.indexOf('\0') >= 0) {
            throw new IOException("The torrent has an unsafe file path");
        }
        return s;
    }

    private static void addTracker(List<String> list, String t) {
        if (t == null) return;
        t = t.trim();
        if ((t.startsWith("http://") || t.startsWith("https://") || t.startsWith("udp://")) && !list.contains(t)) list.add(t);
    }

    static void addWebSeed(List<String> list, String u) {
        if (u == null) return;
        u = u.trim();
        if ((u.startsWith("http://") || u.startsWith("https://")) && !list.contains(u)) list.add(u);
    }

    public int pieceSize(int piece) {
        if (piece == numPieces - 1) return (int) (totalSize - (long) pieceLength * (numPieces - 1));
        return pieceLength;
    }

    /** Maps a run of torrent bytes onto the files it touches, in order. */
    public List<Span> spans(long offset, int length) {
        List<Span> out = new ArrayList<>();
        int lo = 0, hi = files.size() - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (files.get(mid).offset <= offset) lo = mid; else hi = mid - 1;
        }
        long pos = offset;
        long end = offset + length;
        for (int i = lo; i < files.size() && pos < end; i++) {
            FileEntry f = files.get(i);
            long fileEnd = f.offset + f.length;
            if (fileEnd <= pos) continue;
            Span s = new Span();
            s.file = i;
            s.offset = pos - f.offset;
            s.length = (int) (Math.min(end, fileEnd) - pos);
            out.add(s);
            pos += s.length;
        }
        return out;
    }

    public List<Span> pieceSpans(int piece) {
        return spans((long) piece * pieceLength, pieceSize(piece));
    }

    /** A .torrent built around the untouched info bytes, so a magnet download can be saved and resumed. */
    public byte[] toTorrentBytes() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write('d');
        if (!trackers.isEmpty()) {
            List<Object> tiers = new ArrayList<>();
            for (String t : trackers) {
                List<Object> tier = new ArrayList<>();
                tier.add(t);
                tiers.add(tier);
            }
            byte[] al = Bencode.encode(tiers);
            byte[] k = "13:announce-list".getBytes(StandardCharsets.ISO_8859_1);
            out.write(k, 0, k.length);
            out.write(al, 0, al.length);
        }
        byte[] ik = "4:info".getBytes(StandardCharsets.ISO_8859_1);
        out.write(ik, 0, ik.length);
        out.write(infoBytes, 0, infoBytes.length);
        if (!webSeeds.isEmpty()) {
            byte[] ul = Bencode.encode(new ArrayList<Object>(webSeeds));
            byte[] k = "8:url-list".getBytes(StandardCharsets.ISO_8859_1);
            out.write(k, 0, k.length);
            out.write(ul, 0, ul.length);
        }
        out.write('e');
        return out.toByteArray();
    }

    public String magnet() {
        StringBuilder sb = new StringBuilder("magnet:?xt=urn:btih:").append(hex(infoHash));
        sb.append("&dn=").append(Magnet.enc(name));
        for (String t : trackers) sb.append("&tr=").append(Magnet.enc(t));
        for (String w : webSeeds) sb.append("&ws=").append(Magnet.enc(w));
        return sb.toString();
    }

    public static byte[] sha1(byte[] data, int off, int len) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            md.update(data, off, len);
            return md.digest();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) {
            sb.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
        }
        return sb.toString();
    }
}
