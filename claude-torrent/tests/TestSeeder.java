import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import org.claudetorrent.Bencode;
import org.claudetorrent.DiskStorage;
import org.claudetorrent.Meta;

/** A tiny seeding peer for the tests, written from the specs and independent of the app's Peer class. */
final class TestSeeder implements Runnable {
    final ServerSocket server;
    final Meta meta;
    final DiskStorage disk;
    final int corruptPiece;      // this piece is sent damaged the first time it is asked for
    volatile boolean sentBad;
    volatile int uploadedBlocks;
    volatile int metadataPiecesServed;

    TestSeeder(Meta meta, java.io.File root, int corruptPiece) throws Exception {
        this.meta = meta;
        this.disk = new DiskStorage(root, meta);
        this.corruptPiece = corruptPiece;
        server = new ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"));
        Thread t = new Thread(this);
        t.setDaemon(true);
        t.start();
    }

    int port() {
        return server.getLocalPort();
    }

    @Override public void run() {
        while (!server.isClosed()) {
            try {
                final Socket s = server.accept();
                Thread t = new Thread(new Runnable() {
                    @Override public void run() {
                        try {
                            serve(s);
                        } catch (Exception ignored) { }
                    }
                });
                t.setDaemon(true);
                t.start();
            } catch (Exception e) {
                return;
            }
        }
    }

    @SuppressWarnings("unchecked")
    void serve(Socket s) throws Exception {
        DataInputStream in = new DataInputStream(s.getInputStream());
        DataOutputStream out = new DataOutputStream(s.getOutputStream());
        byte[] hs = new byte[68];
        in.readFully(hs);
        if (!Arrays.equals(Arrays.copyOfRange(hs, 28, 48), meta.infoHash)) {
            s.close();
            return;
        }
        byte[] reply = hs.clone();
        System.arraycopy("-TS0001-seederseeder".getBytes("ISO-8859-1"), 0, reply, 48, 20);
        out.write(reply);
        Map<String, Object> m = new HashMap<>();
        Map<String, Object> ids = new HashMap<>();
        ids.put("ut_metadata", 3L);
        m.put("m", ids);
        m.put("metadata_size", (long) meta.infoBytes.length);
        byte[] eh = Bencode.encode(m);
        out.writeInt(2 + eh.length);
        out.writeByte(20);
        out.writeByte(0);
        out.write(eh);
        byte[] bf = new byte[(meta.numPieces + 7) / 8];
        for (int i = 0; i < meta.numPieces; i++) bf[i >> 3] |= (byte) (0x80 >> (i & 7));
        out.writeInt(1 + bf.length);
        out.writeByte(5);
        out.write(bf);
        out.flush();
        int theirMeta = 0;
        while (true) {
            int len = in.readInt();
            if (len == 0) continue;
            byte[] body = new byte[len];
            in.readFully(body);
            ByteBuffer b = ByteBuffer.wrap(body);
            int id = b.get();
            if (id == 2) {                       // interested: unchoke
                out.writeInt(1);
                out.writeByte(1);
            } else if (id == 6) {                // request
                int idx = b.getInt(), begin = b.getInt(), n = b.getInt();
                byte[] data = new byte[n];
                int pos = 0;
                for (Meta.Span sp : meta.spans((long) idx * meta.pieceLength + begin, n)) {
                    disk.read(sp.file, sp.offset, ByteBuffer.wrap(data, pos, sp.length));
                    pos += sp.length;
                }
                if (idx == corruptPiece && !sentBad) {
                    data[0] ^= 0x55;
                    sentBad = true;
                }
                out.writeInt(9 + n);
                out.writeByte(7);
                out.writeInt(idx);
                out.writeInt(begin);
                out.write(data);
                uploadedBlocks++;
            } else if (id == 20) {
                int ext = b.get();
                Map<String, Object> d = (Map<String, Object>) Bencode.decode(Arrays.copyOfRange(body, 2, body.length));
                if (ext == 0) {
                    Object mm = d.get("m");
                    if (mm instanceof Map) theirMeta = (int) Bencode.num(((Map<String, Object>) mm).get("ut_metadata"), 0);
                } else if (ext == 3 && Bencode.num(d.get("msg_type"), -1) == 0) {
                    int piece = (int) Bencode.num(d.get("piece"), 0);
                    int from = piece * 16384;
                    byte[] chunk = Arrays.copyOfRange(meta.infoBytes, from, Math.min(meta.infoBytes.length, from + 16384));
                    Map<String, Object> r = new HashMap<>();
                    r.put("msg_type", 1L);
                    r.put("piece", (long) piece);
                    r.put("total_size", (long) meta.infoBytes.length);
                    byte[] rd = Bencode.encode(r);
                    out.writeInt(2 + rd.length + chunk.length);
                    out.writeByte(20);
                    out.writeByte(theirMeta);
                    out.write(rd);
                    out.write(chunk);
                    metadataPiecesServed++;
                }
            }
            out.flush();
        }
    }
}
