package dev.s1mp1e.client.invite;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 最小的 UPnP IGD 用戶端（只給「邀請朋友 → 讓外網的基岩版朋友加入」用）：SSDP 找路由器、讀它的裝置描述拿 WANIPConnection /
 * WANPPPConnection 的 controlURL，用 SOAP 問外網 IP、開一個連接埠轉進這台電腦、關回去。全部在背景執行緒，每一步最多等 3 秒。
 */
final class Upnp {
    private Upnp() {
    }

    private static final String[] SEARCH = {
            "urn:schemas-upnp-org:device:InternetGatewayDevice:1",
            "urn:schemas-upnp-org:service:WANIPConnection:1",
            "urn:schemas-upnp-org:service:WANPPPConnection:1",
            "urn:schemas-upnp-org:device:InternetGatewayDevice:2"};
    private static final Pattern SERVICE = Pattern.compile(
            "<service>.*?<serviceType>\\s*(urn:schemas-upnp-org:service:WAN(?:IP|PPP)Connection:\\d)\\s*</serviceType>.*?<controlURL>\\s*([^<]+?)\\s*</controlURL>.*?</service>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final int TIMEOUT = 3000;

    /** 一台路由器：SOAP 的網址、服務種類、這台電腦連它用的 IP。 */
    record Gateway(String control, String service, String localIp) {
    }

    /** 開好的一個連接埠（關回去用）。 */
    record Mapping(Gateway gateway, int port, String proto) {
    }

    /** SSDP 找路由器（最多 3 秒）；沒有 = null。 */
    static Gateway find() throws IOException {
        Set<String> locations = new LinkedHashSet<>();
        try (DatagramSocket s = new DatagramSocket()) {
            s.setSoTimeout(1200);
            InetAddress group = InetAddress.getByName("239.255.255.250");
            for (String st : SEARCH) {
                byte[] msg = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nST: " + st + "\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII);
                s.send(new DatagramPacket(msg, msg.length, group, 1900));
            }
            long end = System.currentTimeMillis() + 2500L;
            byte[] buf = new byte[2048];
            while (System.currentTimeMillis() < end) {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    s.receive(p);
                } catch (SocketTimeoutException e) {
                    if (!locations.isEmpty()) break;
                    continue;
                }
                String r = new String(p.getData(), 0, p.getLength(), StandardCharsets.US_ASCII);
                for (String line : r.split("\r\n")) {
                    if (line.toLowerCase(Locale.ROOT).startsWith("location:")) locations.add(line.substring(9).trim());
                }
            }
        }
        for (String loc : locations) {
            try {
                String xml = get(loc);
                Matcher m = SERVICE.matcher(xml);
                while (m.find()) {
                    String service = m.group(1).trim(), control = m.group(2).trim();
                    URL base = URI.create(loc).toURL();
                    Matcher b = Pattern.compile("<URLBase>\\s*([^<]+?)\\s*</URLBase>", Pattern.CASE_INSENSITIVE).matcher(xml);
                    if (b.find()) base = URI.create(b.group(1)).toURL();
                    URL url = URI.create(base.toString()).resolve(control).toURL();
                    return new Gateway(url.toString(), service, localIpFor(url));
                }
            } catch (Throwable ignored) {
                // 下一台
            }
        }
        return null;
    }

    /** 連到路由器時用的本機 IP（不送東西）。 */
    private static String localIpFor(URL url) throws IOException {
        try (DatagramSocket s = new DatagramSocket()) {
            s.connect(InetAddress.getByName(url.getHost()), url.getPort() > 0 ? url.getPort() : 80);
            return s.getLocalAddress().getHostAddress();
        }
    }

    static String externalIp(Gateway g) {
        try {
            String r = soap(g, "GetExternalIPAddress", "");
            Matcher m = Pattern.compile("<NewExternalIPAddress>\\s*([^<]*?)\\s*</NewExternalIPAddress>").matcher(r);
            return m.find() ? m.group(1) : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 開連接埠（外 = 內 = port，轉到這台電腦）：先試 2 小時的租期，路由器只收永久的（錯誤 725）再用 0。 */
    static Mapping add(Gateway g, int port, String proto, String desc) throws IOException {
        IOException last = null;
        for (int lease : new int[] {7200, 0}) {
            try {
                soap(g, "AddPortMapping", "<NewRemoteHost></NewRemoteHost><NewExternalPort>" + port + "</NewExternalPort><NewProtocol>" + proto
                        + "</NewProtocol><NewInternalPort>" + port + "</NewInternalPort><NewInternalClient>" + g.localIp()
                        + "</NewInternalClient><NewEnabled>1</NewEnabled><NewPortMappingDescription>" + desc
                        + "</NewPortMappingDescription><NewLeaseDuration>" + lease + "</NewLeaseDuration>");
                return new Mapping(g, port, proto);
            } catch (IOException e) {
                last = e;
                if (!String.valueOf(e.getMessage()).contains("725")) break;
            }
        }
        throw last != null ? last : new IOException("AddPortMapping");
    }

    static void remove(Mapping mp) {
        if (mp == null) return;
        try {
            soap(mp.gateway(), "DeletePortMapping", "<NewRemoteHost></NewRemoteHost><NewExternalPort>" + mp.port() + "</NewExternalPort><NewProtocol>"
                    + mp.proto() + "</NewProtocol>");
        } catch (Throwable t) {
            System.out.println("[S1mp1e] UPnP: could not close port " + mp.port() + ": " + t.getMessage());
        }
    }

    /** 外網 IP 其實是私有的（電信業者的 NAT、或兩層路由器）。 */
    static boolean isPrivate(String ip) {
        try {
            String[] p = ip.trim().split("\\.");
            if (p.length != 4) return true;
            int a = Integer.parseInt(p[0]), b = Integer.parseInt(p[1]);
            return a == 10 || a == 127 || a == 0 || (a == 172 && b >= 16 && b <= 31) || (a == 192 && b == 168)
                    || (a == 100 && b >= 64 && b <= 127) || (a == 169 && b == 254);
        } catch (NumberFormatException e) {
            return true;
        }
    }

    /** 給使用者看的原因（UPnP 的錯誤碼、逾時）。 */
    static String reason(Throwable e) {
        String m = String.valueOf(e.getMessage());
        if (e instanceof SocketTimeoutException) return "路由器沒有回應";
        if (m.contains("718")) return "這個連接埠已經被別台電腦用了";
        if (m.contains("606") || m.contains("401")) return "路由器不允許";
        return m.length() > 40 ? m.substring(0, 40) + "…" : m;
    }

    private static String soap(Gateway g, String action, String args) throws IOException {
        String body = "<?xml version=\"1.0\"?>\r\n<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
                + "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:" + action + " xmlns:u=\"" + g.service() + "\">" + args
                + "</u:" + action + "></s:Body></s:Envelope>\r\n";
        HttpURLConnection c = (HttpURLConnection) URI.create(g.control()).toURL().openConnection();
        c.setConnectTimeout(TIMEOUT);
        c.setReadTimeout(TIMEOUT);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"");
        c.setRequestProperty("SOAPAction", "\"" + g.service() + "#" + action + "\"");
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        c.setFixedLengthStreamingMode(b.length);
        try (OutputStream o = c.getOutputStream()) {
            o.write(b);
        }
        int code = c.getResponseCode();
        String text = read(code >= 400 ? c.getErrorStream() : c.getInputStream());
        if (code >= 400) {
            Matcher m = Pattern.compile("<errorCode>\\s*(\\d+)\\s*</errorCode>").matcher(text);
            throw new IOException("UPnP " + action + " " + (m.find() ? m.group(1) : String.valueOf(code)));
        }
        return text;
    }

    private static String get(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) URI.create(url).toURL().openConnection();
        c.setConnectTimeout(TIMEOUT);
        c.setReadTimeout(TIMEOUT);
        return read(c.getInputStream());
    }

    private static String read(InputStream in) throws IOException {
        if (in == null) return "";
        try (in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0 && out.size() < 1 << 20) out.write(buf, 0, n);
            return out.toString(StandardCharsets.UTF_8);
        }
    }
}
