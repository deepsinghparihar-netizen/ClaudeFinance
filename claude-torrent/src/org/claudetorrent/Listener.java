package org.claudetorrent;

import java.io.DataInputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Arrays;

/**
 * Accepts connections from other peers. Each one sends its handshake first, which names the torrent,
 * and the connection is handed to the download that is running for it.
 */
public final class Listener {
    private static ServerSocket server;
    private static Thread thread;

    private Listener() { }

    /** Starts listening on the first free port from the given one upwards. Returns the port, or 0. */
    public static synchronized int start(int firstPort) {
        if (server != null) return Config.listenPort;
        for (int port = firstPort; port < firstPort + 10; port++) {
            try {
                ServerSocket s = new ServerSocket();
                s.setReuseAddress(true);
                s.bind(new InetSocketAddress(port), 50);
                server = s;
                break;
            } catch (Exception e) {
                // that port is taken: try the next one
            }
        }
        if (server == null) return 0;
        Config.listenPort = server.getLocalPort();
        final ServerSocket mine = server;
        thread = new Thread(new Runnable() {
            @Override public void run() {
                while (!mine.isClosed()) {
                    try {
                        final Socket s = mine.accept();
                        new Thread(new Runnable() {
                            @Override public void run() {
                                greet(s);
                            }
                        }, "incoming-peer").start();
                    } catch (Exception e) {
                        // closed, or one bad connection
                    }
                }
            }
        }, "peer-listener");
        thread.setDaemon(true);
        thread.start();
        return Config.listenPort;
    }

    public static synchronized void stop() {
        Config.listenPort = 0;
        try {
            if (server != null) server.close();
        } catch (Exception ignored) { }
        server = null;
    }

    private static void greet(Socket s) {
        boolean taken = false;
        try {
            s.setSoTimeout(10000);
            byte[] hs = new byte[68];
            new DataInputStream(s.getInputStream()).readFully(hs);
            Download d = Download.RUNNING.get(Meta.hex(Arrays.copyOfRange(hs, 28, 48)));
            taken = d != null && d.accept(s, hs);
        } catch (Exception e) {
            // not a peer, or it went away
        } finally {
            if (!taken) {
                try {
                    s.close();
                } catch (Exception ignored) { }
            }
        }
    }
}
