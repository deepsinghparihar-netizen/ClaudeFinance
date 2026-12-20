import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.claudetorrent.Bencode;
import org.claudetorrent.Magnet;
import org.claudetorrent.Meta;
import org.claudetorrent.Tracker;
import org.claudetorrent.WebSeed;

public final class UnitTests {
    static final String TORRENT_HEX = "64383a616e6e6f756e636533313a687474703a2f2f747261636b65722e6578616d706c652f616e6e6f756e636531333a616e6e6f756e63652d6c6973746c6c33313a687474703a2f2f747261636b65722e6578616d706c652f616e6e6f756e6365656c32383a7564703a2f2f747261636b65722e6578616d706c653a38302f616e6e6565343a696e666f64363a6c656e67746869313165343a6e616d65393a68656c6c6f2e74787431323a7069656365206c656e67746869313633383465363a70696563657332303a2aae6c35c94fcfb415dbe95f408b9ce91ee846ed65383a75726c2d6c6973746c32313a687474703a2f2f6578616d706c652e6f72672f662f6565";
    static final String HASH_HEX = "e797b1908e6938957d0d5c4598e57abc9ee3a60b";   // SHA-1 of the info bytes, worked out with Python
    static final String HASH_B32 = "46L3DEEONE4JK7INLRCZRZL2XSPOHJQL";

    public static void main(String[] a) throws Exception {
        System.out.println("Bencode");
        String[] samples = {"i0e", "i-42e", "4:spam", "0:", "le", "de", "l4:spami42ee", "d3:bar4:spam3:fooi42ee",
                "d1:ad1:bl1:ci1eeee"};
        for (String s : samples) {
            byte[] raw = s.getBytes(StandardCharsets.ISO_8859_1);
            T.ok(Arrays.equals(Bencode.encode(Bencode.decode(raw)), raw), "round trip " + s);
        }
        byte[] bin = new byte[256];
        for (int i = 0; i < 256; i++) bin[i] = (byte) i;
        T.ok(Arrays.equals((byte[]) Bencode.decode(Bencode.encode(bin)), bin), "round trip of all 256 byte values");
        Map<String, Object> m = new HashMap<>();
        m.put("zeta", 1L);
        m.put("alpha", "x");
        T.eq(new String(Bencode.encode(m), StandardCharsets.ISO_8859_1), "d5:alpha1:x4:zetai1ee", "dictionary keys are written in order");
        for (String bad : new String[] {"i12", "5:abc", "l", "d3:fooe", "x", ""}) {
            boolean threw = false;
            try {
                Bencode.decode(bad.getBytes(StandardCharsets.ISO_8859_1));
            } catch (java.io.IOException e) {
                threw = true;
            }
            T.ok(threw, "rejects broken input \"" + bad + "\"");
        }
        byte[] torrent = T.unhex(TORRENT_HEX);
        T.ok(Arrays.equals(Bencode.encode(Bencode.decode(torrent)), torrent), "round trip of a whole .torrent");

        System.out.println("Torrent parsing");
        Meta meta = Meta.fromTorrent(torrent);
        T.eq(Meta.hex(meta.infoHash), HASH_HEX, "info hash of a known .torrent");
        T.eq(meta.name, "hello.txt", "name");
        T.eq(meta.totalSize, 11L, "total size");
        T.eq(meta.numPieces, 1, "piece count");
        T.eq(meta.trackers.toString(), "[http://tracker.example/announce, udp://tracker.example:80/ann]", "announce and announce-list, no repeats");
        T.eq(meta.webSeeds.toString(), "[http://example.org/f/]", "url-list web seed");
        T.eq(Meta.hex(Meta.fromTorrent(meta.toTorrentBytes()).infoHash), HASH_HEX, "rebuilt .torrent keeps the info hash");
        for (String evil : new String[] {"..", "a/b", "", "a\\b"}) {
            Map<String, Object> info = new HashMap<>();
            info.put("name", "safe");
            info.put("piece length", 16384L);
            info.put("pieces", new byte[20]);
            Map<String, Object> f = new HashMap<>();
            f.put("length", 5L);
            f.put("path", new ArrayList<Object>(Arrays.asList((Object) "ok", evil)));
            info.put("files", new ArrayList<Object>(Arrays.asList((Object) f)));
            boolean threw = false;
            try {
                Meta.fromInfo(Bencode.encode(info));
            } catch (java.io.IOException e) {
                threw = true;
            }
            T.ok(threw, "rejects the path part \"" + evil + "\"");
        }

        System.out.println("Magnet links");
        Magnet mg = Magnet.parse("magnet:?xt=urn:btih:" + HASH_HEX.toUpperCase() + "&dn=Hello%20World+file&tr=udp%3A%2F%2Ft.example%3A80%2Fannounce&tr=http://b.example/announce&ws=https%3A%2F%2Fexample.org%2Ff%2F");
        T.eq(Meta.hex(mg.infoHash), HASH_HEX, "40 character hex hash");
        T.eq(mg.name, "Hello World file", "display name");
        T.eq(mg.trackers.toString(), "[udp://t.example:80/announce, http://b.example/announce]", "several trackers");
        T.eq(mg.webSeeds.toString(), "[https://example.org/f/]", "web seed");
        T.eq(Meta.hex(Magnet.parse("magnet:?xt=urn:btih:" + HASH_B32).infoHash), HASH_HEX, "32 character base32 hash");
        T.eq(Meta.hex(Magnet.parse(mg.uri()).infoHash), HASH_HEX, "written magnet parses back");
        boolean threw = false;
        try {
            Magnet.parse("magnet:?xt=urn:btih:xyz");
        } catch (java.io.IOException e) {
            threw = true;
        }
        T.ok(threw, "rejects a bad hash");

        System.out.println("Piece to file mapping");
        java.io.File tmp = java.nio.file.Files.createTempDirectory("ct-unit").toFile();
        Meta multi = Meta.fromTorrent(T.makeTorrent(tmp, "set", new String[] {"a.bin", "sub/b c.bin", "empty", "d.txt"},
                new int[] {100, 50, 0, 30}, 64, null, "http://seed.example/base", 1));
        T.wipe(tmp);
        T.eq(multi.numPieces, 3, "180 bytes in 64 byte pieces is 3 pieces");
        T.eq(multi.pieceSize(2), 52, "last piece is short");
        T.eq(spans(multi.pieceSpans(0)), "0@0+64", "piece 0 sits inside the first file");
        T.eq(spans(multi.pieceSpans(1)), "0@64+36 1@0+28", "piece 1 crosses from file 0 into file 1");
        T.eq(spans(multi.pieceSpans(2)), "1@28+22 3@0+30", "piece 2 crosses file 1 into file 3, skipping the empty file");
        T.eq(spans(multi.spans(99, 2)), "0@99+1 1@0+1", "a two byte run over a boundary");
        T.eq(multi.files.get(1).path, "set/sub/b c.bin", "file path keeps the torrent name as its root");

        System.out.println("Web seed addresses");
        T.eq(WebSeed.fileUrl("http://seed.example/base", multi, 1), "http://seed.example/base/set/sub/b%20c.bin", "multi-file: base, name, path, with escaping");
        T.eq(WebSeed.fileUrl("http://seed.example/base/", multi, 0), "http://seed.example/base/set/a.bin", "multi-file with a trailing slash");
        T.eq(WebSeed.fileUrl("http://example.org/f/", meta, 0), "http://example.org/f/hello.txt", "single file: a folder address gets the name");
        T.eq(WebSeed.fileUrl("http://example.org/f/other.bin", meta, 0), "http://example.org/f/other.bin", "single file: a file address is used as it is");

        System.out.println("UDP tracker packets");
        byte[] c = Tracker.connectPacket(0x01020304);
        T.eq(c.length, 16, "connect is 16 bytes");
        T.eq(Meta.hex(c), "00000417271019800000000001020304", "connect: magic, action 0, transaction id");
        byte[] hash = T.unhex(HASH_HEX);
        byte[] pid = "-CT0100-abcdefghijkl".getBytes(StandardCharsets.ISO_8859_1);
        byte[] an = Tracker.announcePacket(0x1122334455667788L, 7, hash, pid, 100, 200, 300, 2, 0x0a0b0c0d, 50, 6881);
        ByteBuffer b = ByteBuffer.wrap(an);
        T.eq(an.length, 98, "announce is 98 bytes");
        T.eq(b.getLong(0), 0x1122334455667788L, "announce: connection id at 0");
        T.eq(b.getInt(8), 1, "announce: action 1 at 8");
        T.eq(b.getInt(12), 7, "announce: transaction id at 12");
        T.ok(Arrays.equals(Arrays.copyOfRange(an, 16, 36), hash), "announce: info hash at 16");
        T.ok(Arrays.equals(Arrays.copyOfRange(an, 36, 56), pid), "announce: peer id at 36");
        T.eq(b.getLong(56), 100L, "announce: downloaded at 56");
        T.eq(b.getLong(64), 200L, "announce: left at 64");
        T.eq(b.getLong(72), 300L, "announce: uploaded at 72");
        T.eq(b.getInt(80), 2, "announce: event at 80");
        T.eq(b.getInt(84), 0, "announce: IP address 0 at 84");
        T.eq(b.getInt(88), 0x0a0b0c0d, "announce: key at 88");
        T.eq(b.getInt(92), 50, "announce: numwant at 92");
        T.eq(b.getShort(96) & 0xffff, 6881, "announce: port at 96");
        byte[] sc = Tracker.scrapePacket(5, 9, hash);
        T.eq(sc.length, 36, "scrape is 36 bytes");
        T.eq(ByteBuffer.wrap(sc).getInt(8), 2, "scrape: action 2");
        T.eq(Tracker.scrapeUrl("http://t.example/announce?key=1"), "http://t.example/scrape?key=1", "scrape address from an announce address");
        T.eq(Tracker.scrapeUrl("http://t.example/a"), null, "no scrape when the address does not end in announce");
        T.ok(Tracker.announceUrl("http://t.example/announce", hash, pid, 6881, 0, 0, 5, 2, 0)
                .startsWith("http://t.example/announce?info_hash=%E7%97%B1%90%8Ei8%95%7D%0D%5CE%98%E5z%BC%9E%E3%A6%0B&peer_id=-CT0100-abcdefghijkl&port=6881"), "HTTP announce escapes the info hash byte by byte");
        T.done("Unit tests");
    }

    static String spans(List<Meta.Span> l) {
        StringBuilder sb = new StringBuilder();
        for (Meta.Span s : l) sb.append(sb.length() > 0 ? " " : "").append(s.file).append('@').append(s.offset).append('+').append(s.length);
        return sb.toString();
    }
}
