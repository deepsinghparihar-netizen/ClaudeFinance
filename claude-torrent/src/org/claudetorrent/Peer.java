package org.claudetorrent;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * One connection to another peer: the peer wire protocol (BEP 3), the extension protocol (BEP 10)
 * and metadata exchange (BEP 9). One thread reads, one thread writes from a queue, so a slow peer
 * never holds up anything else.
 */
final class Peer implements Runnable {
    static final int CHOKE = 0, UNCHOKE = 1, INTERESTED = 2, NOT_INTERESTED = 3, HAVE = 4, BITFIELD = 5,
            REQUEST = 6, PIECE = 7, CANCEL = 8, EXTENDED = 20;
    private static final byte[] PROTOCOL = "BitTorrent protocol".getBytes(StandardCharsets.ISO_8859_1);
    private static final byte[] POISON = new byte[0];
    private static final int MAX_MESSAGE = (1 << 20) + 64;
    private static final int OUR_UT_METADATA = 1, OUR_UT_PEX = 2;

    final Download d;
    final InetSocketAddress addr;
    private Socket sock;
    private final LinkedBlockingQueue<byte[]> queue = new LinkedBlockingQueue<>();

    // Guarded by the download's lock.
    final BitSet has = new BitSet();
    final ArrayList<Long> pending = new ArrayList<>();
    int strikes;

    volatile boolean connected, closed;
    volatile boolean peerChoking = true, peerInterested, amChoking = true, amInterested;
    volatile long lastBlock;
    volatile long received;          // payload bytes from this peer, for choosing who to unchoke
    long receivedAtLastRound;
    int utMetadata;                  // the peer's id for ut_metadata, 0 when it has none
    int metaSize;
    int metaCursor;
    boolean metaRejected;

    private byte[] theirHandshake;   // set when the other side connected to us

    Peer(Download d, InetSocketAddress addr) {
        this.d = d;
        this.addr = addr;
    }

    /** A peer that connected to us. Its 68-byte handshake has already been read from the socket. */
    Peer(Download d, Socket accepted, byte[] theirHandshake) {
        this.d = d;
        this.addr = (InetSocketAddress) accepted.getRemoteSocketAddress();
        this.sock = accepted;
        this.theirHandshake = theirHandshake;
    }

    @Override public void run() {
        try {
            if (sock == null) {
                sock = new Socket();
                sock.connect(addr, 8000);
            }
            sock.setSoTimeout(20000);
            sock.setTcpNoDelay(true);
            OutputStream rawOut = sock.getOutputStream();
            DataInputStream in = new DataInputStream(new BufferedInputStream(sock.getInputStream(), 65536));

            ByteBuffer hs = ByteBuffer.allocate(68);
            byte[] reserved = new byte[8];
            reserved[5] = 0x10; // extension protocol
            hs.put((byte) 19).put(PROTOCOL).put(reserved).put(d.infoHash).put(d.peerId);
            rawOut.write(hs.array());
            rawOut.flush();

            byte[] their = theirHandshake;
            if (their == null) {
                their = new byte[68];
                in.readFully(their);
            }
            if (their[0] != 19 || !Arrays.equals(Arrays.copyOfRange(their, 1, 20), PROTOCOL)) throw new IOException("Not a BitTorrent peer");
            if (!Arrays.equals(Arrays.copyOfRange(their, 28, 48), d.infoHash)) throw new IOException("Wrong torrent");
            if (Arrays.equals(Arrays.copyOfRange(their, 48, 68), d.peerId)) throw new IOException("Connected to ourselves");
            boolean ext = (their[25] & 0x10) != 0;

            sock.setSoTimeout(150000);
            connected = true;
            lastBlock = System.currentTimeMillis();
            final OutputStream out = new BufferedOutputStream(rawOut, 32768);
            d.pool.execute(new Runnable() {
                @Override public void run() {
                    writeLoop(out);
                }
            });
            if (ext) sendExtHandshake();
            byte[] bf = d.ourBitfield();
            if (bf != null) send(message(BITFIELD, bf));
            d.peerReady(this);

            while (!closed) {
                int len = in.readInt();
                if (len == 0) continue; // keep-alive
                if (len < 0 || len > MAX_MESSAGE) throw new IOException("Message too large");
                byte[] body = new byte[len];
                in.readFully(body);
                handle(body);
            }
        } catch (Throwable t) {
            // any failure simply ends this connection
        } finally {
            close();
            d.peerGone(this);
        }
    }

    private void handle(byte[] body) throws IOException {
        ByteBuffer b = ByteBuffer.wrap(body);
        int id = b.get();
        switch (id) {
            case CHOKE:
                peerChoking = true;
                d.releasePending(this);
                break;
            case UNCHOKE:
                peerChoking = false;
                d.fill(this);
                break;
            case INTERESTED:
                peerInterested = true;
                break;
            case NOT_INTERESTED:
                peerInterested = false;
                break;
            case HAVE:
                if (body.length != 5) throw new IOException("Bad have");
                d.onHave(this, b.getInt());
                break;
            case BITFIELD:
                d.onBitfield(this, Arrays.copyOfRange(body, 1, body.length));
                break;
            case REQUEST:
                if (body.length != 13) throw new IOException("Bad request");
                d.onRequest(this, b.getInt(), b.getInt(), b.getInt());
                break;
            case PIECE:
                if (body.length < 9 || body.length - 9 > Config.BLOCK) throw new IOException("Bad piece");
                d.onBlock(this, b.getInt(), b.getInt(), body, 9, body.length - 9);
                Config.pauseForLimit(body.length - 9);
                break;
            case EXTENDED:
                if (body.length < 2) throw new IOException("Bad extended message");
                extended(body[1] & 0xff, body);
                break;
            default:
                break; // cancel and anything unknown is ignored
        }
    }

    // ---------- extension protocol ----------

    private void sendExtHandshake() {
        Map<String, Object> m = new HashMap<>();
        Map<String, Object> ids = new HashMap<>();
        ids.put("ut_metadata", (long) OUR_UT_METADATA);
        if (Config.pex && !d.isPrivate()) ids.put("ut_pex", (long) OUR_UT_PEX);
        if (Config.listenPort > 0) m.put("p", (long) Config.listenPort);
        m.put("m", ids);
        m.put("v", "Claude Torrent 1.2");
        m.put("reqq", 250L);
        Meta meta = d.meta;
        if (meta != null && meta.infoBytes != null) m.put("metadata_size", (long) meta.infoBytes.length);
        sendExt(0, Bencode.encode(m), null);
    }

    private void sendExt(int extId, byte[] dict, byte[] tail) {
        int n = dict.length + (tail == null ? 0 : tail.length);
        ByteBuffer b = ByteBuffer.allocate(6 + n);
        b.putInt(2 + n).put((byte) EXTENDED).put((byte) extId).put(dict);
        if (tail != null) b.put(tail);
        send(b.array());
    }

    @SuppressWarnings("unchecked")
    private void extended(int extId, byte[] body) throws IOException {
        Bencode.Decoded dec = Bencode.decodeFull(body, 2);
        if (!(dec.value instanceof Map)) return;
        Map<String, Object> m = (Map<String, Object>) dec.value;
        if (extId == 0) {
            Object ids = m.get("m");
            if (ids instanceof Map) utMetadata = (int) Bencode.num(((Map<String, Object>) ids).get("ut_metadata"), 0);
            metaSize = (int) Bencode.num(m.get("metadata_size"), 0);
            if (utMetadata > 0 && metaSize > 0 && d.metaOffer(this, metaSize)) requestMeta();
            return;
        }
        if (extId == OUR_UT_PEX) {
            // Peer exchange (BEP 11): the peer lists other peers it is connected to.
            Object added = m.get("added");
            if (Config.pex && !d.isPrivate() && added instanceof byte[]) {
                java.util.List<InetSocketAddress> list = new ArrayList<>();
                byte[] a = (byte[]) added;
                Tracker.compactPeers(a.length > 300 ? Arrays.copyOf(a, 300) : a, 0, list);
                d.addCandidates(list);
            }
            return;
        }
        if (extId != OUR_UT_METADATA) return;
        int type = (int) Bencode.num(m.get("msg_type"), -1);
        int piece = (int) Bencode.num(m.get("piece"), -1);
        if (type == 1) {
            d.onMetaPiece(this, piece, Arrays.copyOfRange(body, dec.end, body.length));
            requestMeta();
        } else if (type == 2) {
            metaRejected = true;
        } else if (type == 0 && utMetadata > 0) {
            Meta meta = d.meta;
            Map<String, Object> r = new HashMap<>();
            r.put("piece", (long) piece);
            byte[] info = meta == null ? null : meta.infoBytes;
            if (info == null || piece < 0 || (long) piece * Config.BLOCK >= info.length) {
                r.put("msg_type", 2L);
                sendExt(utMetadata, Bencode.encode(r), null);
            } else {
                int from = piece * Config.BLOCK;
                r.put("msg_type", 1L);
                r.put("total_size", (long) info.length);
                sendExt(utMetadata, Bencode.encode(r), Arrays.copyOfRange(info, from, Math.min(info.length, from + Config.BLOCK)));
            }
        }
    }

    private void requestMeta() {
        if (metaRejected || utMetadata <= 0) return;
        int p = d.nextMetaPiece(this);
        if (p < 0) return;
        Map<String, Object> r = new HashMap<>();
        r.put("msg_type", 0L);
        r.put("piece", (long) p);
        sendExt(utMetadata, Bencode.encode(r), null);
    }

    // ---------- sending ----------

    static byte[] message(int id, int... ints) {
        ByteBuffer b = ByteBuffer.allocate(5 + ints.length * 4);
        b.putInt(1 + ints.length * 4).put((byte) id);
        for (int v : ints) b.putInt(v);
        return b.array();
    }

    static byte[] message(int id, byte[] payload) {
        return ByteBuffer.allocate(5 + payload.length).putInt(1 + payload.length).put((byte) id).put(payload).array();
    }

    void send(byte[] msg) {
        if (closed) return;
        if (queue.size() > 4000) {
            close();
            return;
        }
        queue.offer(msg);
    }

    int queued() {
        return queue.size();
    }

    private void writeLoop(OutputStream out) {
        try {
            while (!closed) {
                byte[] msg = queue.poll(60, TimeUnit.SECONDS);
                if (msg == POISON) break;
                if (msg == null) {
                    out.write(new byte[4]); // keep-alive
                    out.flush();
                    continue;
                }
                if (msg.length > 13 && msg[4] == PIECE) {
                    long wait = Config.reserve(msg.length - 13);
                    if (wait > 0) Thread.sleep(Math.min(wait, 30000));
                    d.countUp(msg.length - 13);
                }
                out.write(msg);
                if (queue.isEmpty()) out.flush();
            }
        } catch (Throwable t) {
            // ends the connection
        } finally {
            close();
        }
    }

    void close() {
        if (closed) return;
        closed = true;
        try {
            if (sock != null) sock.close();
        } catch (IOException ignored) { }
        queue.offer(POISON);
    }
}
