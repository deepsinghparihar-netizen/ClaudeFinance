package org.claudetorrent;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Bencode decoder and encoder (BEP 3).
 * Decoded types: Long, byte[], List<Object>, Map<String,Object>.
 * Dictionary keys are kept as ISO-8859-1 strings, so every key byte survives and the
 * natural String order equals the raw byte order the format requires.
 */
public final class Bencode {

    /** The decoded value, where it ended, and the byte range of the top-level "info" value. */
    public static final class Decoded {
        public Object value;
        public int end;
        public int infoStart = -1;
        public int infoEnd = -1;
    }

    private final byte[] b;
    private int p;
    private int depth;
    private int infoStart = -1;
    private int infoEnd = -1;

    private Bencode(byte[] data, int from) {
        b = data;
        p = from;
    }

    public static Object decode(byte[] data) throws IOException {
        return decodeFull(data, 0).value;
    }

    public static Decoded decodeFull(byte[] data, int from) throws IOException {
        Bencode d = new Bencode(data, from);
        Decoded out = new Decoded();
        try {
            out.value = d.read();
        } catch (IndexOutOfBoundsException | NumberFormatException e) {
            throw new IOException("Bad bencode data");
        }
        out.end = d.p;
        out.infoStart = d.infoStart;
        out.infoEnd = d.infoEnd;
        return out;
    }

    private Object read() throws IOException {
        if (depth > 200) throw new IOException("Bencode nested too deeply");
        byte c = b[p];
        if (c == 'i') {
            int e = find((byte) 'e');
            long v = Long.parseLong(new String(b, p + 1, e - p - 1, StandardCharsets.ISO_8859_1));
            p = e + 1;
            return v;
        }
        if (c == 'l') {
            p++;
            depth++;
            List<Object> l = new ArrayList<>();
            while (b[p] != 'e') l.add(read());
            p++;
            depth--;
            return l;
        }
        if (c == 'd') {
            p++;
            depth++;
            Map<String, Object> m = new TreeMap<>();
            while (b[p] != 'e') {
                String k = new String(readBytes(), StandardCharsets.ISO_8859_1);
                if (depth == 1 && k.equals("info") && infoStart < 0) {
                    infoStart = p;
                    m.put(k, read());
                    infoEnd = p;
                } else {
                    m.put(k, read());
                }
            }
            p++;
            depth--;
            return m;
        }
        if (c >= '0' && c <= '9') return readBytes();
        throw new IOException("Bad bencode data");
    }

    private byte[] readBytes() throws IOException {
        int colon = find((byte) ':');
        long n = Long.parseLong(new String(b, p, colon - p, StandardCharsets.ISO_8859_1));
        if (n < 0 || n > b.length - colon - 1) throw new IOException("Bad bencode string length");
        byte[] out = new byte[(int) n];
        System.arraycopy(b, colon + 1, out, 0, (int) n);
        p = colon + 1 + (int) n;
        return out;
    }

    private int find(byte ch) throws IOException {
        for (int i = p; i < b.length && i < p + 24; i++) if (b[i] == ch) return i;
        throw new IOException("Bad bencode data");
    }

    public static byte[] encode(Object o) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        write(out, o);
        return out.toByteArray();
    }

    @SuppressWarnings("unchecked")
    private static void write(ByteArrayOutputStream out, Object o) {
        if (o instanceof Number) {
            put(out, ("i" + ((Number) o).longValue() + "e").getBytes(StandardCharsets.ISO_8859_1));
        } else if (o instanceof byte[]) {
            byte[] v = (byte[]) o;
            put(out, (v.length + ":").getBytes(StandardCharsets.ISO_8859_1));
            put(out, v);
        } else if (o instanceof String) {
            write(out, ((String) o).getBytes(StandardCharsets.UTF_8));
        } else if (o instanceof List) {
            out.write('l');
            for (Object x : (List<Object>) o) write(out, x);
            out.write('e');
        } else if (o instanceof Map) {
            out.write('d');
            TreeMap<String, Object> sorted = new TreeMap<>((Map<String, Object>) o);
            for (Map.Entry<String, Object> e : sorted.entrySet()) {
                write(out, e.getKey().getBytes(StandardCharsets.ISO_8859_1));
                write(out, e.getValue());
            }
            out.write('e');
        } else {
            throw new IllegalArgumentException("Cannot bencode " + o);
        }
    }

    private static void put(ByteArrayOutputStream out, byte[] v) {
        out.write(v, 0, v.length);
    }

    /** Text of a decoded byte string, or null when the value is something else. */
    public static String str(Object o) {
        return o instanceof byte[] ? new String((byte[]) o, StandardCharsets.UTF_8) : null;
    }

    public static long num(Object o, long fallback) {
        return o instanceof Long ? (Long) o : fallback;
    }
}
