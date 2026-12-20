package org.claudetorrent;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A small JSON reader: Map, List, String, Double, Boolean and null. Enough for search answers. */
public final class Json {
    private final String s;
    private int p;

    private Json(String s) {
        this.s = s;
    }

    public static Object parse(String text) throws IOException {
        try {
            Json j = new Json(text);
            return j.value();
        } catch (RuntimeException e) {
            throw new IOException("Bad JSON");
        }
    }

    private void ws() {
        while (p < s.length() && s.charAt(p) <= ' ') p++;
    }

    private Object value() {
        ws();
        char c = s.charAt(p);
        if (c == '{') {
            Map<String, Object> m = new LinkedHashMap<>();
            p++;
            ws();
            if (s.charAt(p) == '}') {
                p++;
                return m;
            }
            while (true) {
                ws();
                String k = string();
                ws();
                p++; // colon
                m.put(k, value());
                ws();
                if (s.charAt(p++) == '}') return m;
            }
        }
        if (c == '[') {
            List<Object> l = new ArrayList<>();
            p++;
            ws();
            if (s.charAt(p) == ']') {
                p++;
                return l;
            }
            while (true) {
                l.add(value());
                ws();
                if (s.charAt(p++) == ']') return l;
            }
        }
        if (c == '"') return string();
        if (s.startsWith("true", p)) {
            p += 4;
            return Boolean.TRUE;
        }
        if (s.startsWith("false", p)) {
            p += 5;
            return Boolean.FALSE;
        }
        if (s.startsWith("null", p)) {
            p += 4;
            return null;
        }
        int start = p;
        while (p < s.length() && "+-0123456789.eE".indexOf(s.charAt(p)) >= 0) p++;
        return Double.parseDouble(s.substring(start, p));
    }

    private String string() {
        StringBuilder sb = new StringBuilder();
        p++;
        while (true) {
            char c = s.charAt(p++);
            if (c == '"') return sb.toString();
            if (c != '\\') {
                sb.append(c);
                continue;
            }
            char e = s.charAt(p++);
            switch (e) {
                case 'n': sb.append('\n'); break;
                case 't': sb.append('\t'); break;
                case 'r': sb.append('\r'); break;
                case 'b': sb.append('\b'); break;
                case 'f': sb.append('\f'); break;
                case 'u':
                    sb.append((char) Integer.parseInt(s.substring(p, p + 4), 16));
                    p += 4;
                    break;
                default: sb.append(e);
            }
        }
    }

    /** Text of a value that may be a string, a number, or a list whose first entry is used. */
    public static String text(Object o) {
        if (o instanceof List) return ((List<?>) o).isEmpty() ? null : text(((List<?>) o).get(0));
        if (o instanceof Double) {
            double d = (Double) o;
            return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d);
        }
        return o == null ? null : o.toString();
    }

    public static long number(Object o, long fallback) {
        if (o instanceof Double) return (long) (double) (Double) o;
        if (o instanceof String) {
            try {
                return Long.parseLong((String) o);
            } catch (NumberFormatException e) {
                return fallback;
            }
        }
        return fallback;
    }
}
