package org.claudetorrent;

import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Asks the home router to pass one TCP port through to this device (UPnP Internet Gateway Device).
 * Many routers have this switched off, so a failure here is normal and nothing depends on it.
 */
public final class Upnp {
    private static final Pattern LOCATION = Pattern.compile("(?im)^location:\\s*(\\S+)");
    private static final Pattern SERVICE = Pattern.compile("<service>(.*?)</service>", Pattern.DOTALL);
    private static final Pattern TYPE = Pattern.compile("<serviceType>\\s*(urn:schemas-upnp-org:service:WAN(?:IP|PPP)Connection:[12])\\s*</serviceType>");
    private static final Pattern CONTROL = Pattern.compile("<controlURL>\\s*(.*?)\\s*</controlURL>");

    private Upnp() { }

    /** Returns true when the router agreed to forward the port. Takes up to about eight seconds. */
    public static boolean map(int port, String description) {
        DatagramSocket s = null;
        try {
            s = new DatagramSocket();
            String ask = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\n"
                    + "ST: urn:schemas-upnp-org:device:InternetGatewayDevice:1\r\n\r\n";
            byte[] q = ask.getBytes(StandardCharsets.ISO_8859_1);
            s.send(new DatagramPacket(q, q.length, new InetSocketAddress("239.255.255.250", 1900)));
            s.setSoTimeout(3000);
            byte[] buf = new byte[2048];
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            String location;
            try {
                s.receive(p);
                Matcher m = LOCATION.matcher(new String(buf, 0, p.getLength(), StandardCharsets.ISO_8859_1));
                if (!m.find()) return false;
                location = m.group(1);
            } catch (SocketTimeoutException e) {
                return false;
            }
            URL base = new URL(location);
            String xml = new String(Tracker.readAll(open(base, null, null).getInputStream(), 1 << 20), StandardCharsets.UTF_8);
            String type = null, control = null;
            Matcher sm = SERVICE.matcher(xml);
            while (sm.find()) {
                Matcher t = TYPE.matcher(sm.group(1)), c = CONTROL.matcher(sm.group(1));
                if (t.find() && c.find()) {
                    type = t.group(1);
                    control = c.group(1);
                    break;
                }
            }
            if (type == null) return false;
            // The address this device has on the router's network.
            DatagramSocket probe = new DatagramSocket();
            probe.connect(new InetSocketAddress(base.getHost(), base.getPort() < 0 ? 80 : base.getPort()));
            InetAddress local = probe.getLocalAddress();
            probe.close();
            URL url = new URL(base, control);
            for (int lease : new int[] {3600, 0}) {
                String body = "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
                        + "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:AddPortMapping xmlns:u=\"" + type + "\">"
                        + "<NewRemoteHost></NewRemoteHost><NewExternalPort>" + port + "</NewExternalPort><NewProtocol>TCP</NewProtocol>"
                        + "<NewInternalPort>" + port + "</NewInternalPort><NewInternalClient>" + local.getHostAddress() + "</NewInternalClient>"
                        + "<NewEnabled>1</NewEnabled><NewPortMappingDescription>" + description + "</NewPortMappingDescription>"
                        + "<NewLeaseDuration>" + lease + "</NewLeaseDuration></u:AddPortMapping></s:Body></s:Envelope>";
                HttpURLConnection c = open(url, "\"" + type + "#AddPortMapping\"", body.getBytes(StandardCharsets.UTF_8));
                if (c.getResponseCode() == 200) return true;
            }
            return false;
        } catch (Throwable e) {
            return false;
        } finally {
            if (s != null) s.close();
        }
    }

    private static HttpURLConnection open(URL url, String action, byte[] body) throws java.io.IOException {
        HttpURLConnection c = (HttpURLConnection) url.openConnection(java.net.Proxy.NO_PROXY);
        c.setConnectTimeout(3000);
        c.setReadTimeout(4000);
        if (body != null) {
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"");
            c.setRequestProperty("SOAPAction", action);
            try (OutputStream o = c.getOutputStream()) {
                o.write(body);
            }
        }
        return c;
    }
}
