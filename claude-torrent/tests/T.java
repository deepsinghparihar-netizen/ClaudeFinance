import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import org.claudetorrent.Bencode;
import org.claudetorrent.Meta;

/** Shared helpers for the tests: a tiny check counter and a torrent maker. */
final class T {
    static int passed, failed;

    static void ok(boolean cond, String what) {
        if (cond) {
            passed++;
            System.out.println("  pass  " + what);
        } else {
            failed++;
            System.out.println("  FAIL  " + what);
        }
    }

    static void eq(Object a, Object b, String what) {
        ok(a == null ? b == null : a.equals(b), what + (a != null && a.equals(b) ? "" : "  (got " + a + ", wanted " + b + ")"));
    }

    static void done(String suite) {
        System.out.println(suite + ": " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    static byte[] unhex(String s) {
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) out[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        return out;
    }

    /** Writes random files under dir/name and returns a multi-file torrent for them. */
    static byte[] makeTorrent(File dir, String name, String[] paths, int[] sizes, int pieceLength,
                              String tracker, String webSeed, long seed) throws IOException {
        Random r = new Random(seed);
        java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream();
        List<Object> files = new ArrayList<>();
        for (int i = 0; i < paths.length; i++) {
            byte[] data = new byte[sizes[i]];
            r.nextBytes(data);
            File f = new File(new File(dir, name), paths[i]);
            f.getParentFile().mkdirs();
            try (FileOutputStream o = new FileOutputStream(f)) {
                o.write(data);
            }
            all.write(data);
            Map<String, Object> fm = new HashMap<>();
            fm.put("length", (long) sizes[i]);
            fm.put("path", new ArrayList<Object>(Arrays.asList((Object[]) paths[i].split("/"))));
            files.add(fm);
        }
        byte[] data = all.toByteArray();
        java.io.ByteArrayOutputStream hashes = new java.io.ByteArrayOutputStream();
        for (int off = 0; off < data.length; off += pieceLength) {
            hashes.write(Meta.sha1(data, off, Math.min(pieceLength, data.length - off)));
        }
        Map<String, Object> info = new HashMap<>();
        info.put("name", name);
        info.put("piece length", (long) pieceLength);
        info.put("pieces", hashes.toByteArray());
        info.put("files", files);
        Map<String, Object> root = new HashMap<>();
        root.put("info", info);
        if (tracker != null) root.put("announce", tracker);
        if (webSeed != null) root.put("url-list", new ArrayList<Object>(Arrays.asList((Object) webSeed)));
        return Bencode.encode(root);
    }

    static boolean sameTree(File a, File b) throws IOException {
        if (a.isDirectory()) {
            String[] names = a.list();
            if (names == null) return false;
            for (String n : names) if (!sameTree(new File(a, n), new File(b, n))) return false;
            return true;
        }
        return b.isFile() && Arrays.equals(java.nio.file.Files.readAllBytes(a.toPath()), java.nio.file.Files.readAllBytes(b.toPath()));
    }

    static void wipe(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) wipe(k);
        f.delete();
    }
}
