package com.openipc.decoder;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Optional app-local DNS resolver. Empty dns_server preserves normal Android resolution. */
final class DnsResolver {
    private static final String PREFS = "settings", KEY = "dns_server";
    private static final String LAN_DNS = "10.233.0.1";
    private static final long CACHE_MS = 60_000;
    private static final int PORT = 53, TIMEOUT_MS = 1500;
    private static final Map<String, Entry> CACHE = new ConcurrentHashMap<>();
    private DnsResolver() {}

    static String server(Context c) {
        return c == null ? "" : c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "").trim();
    }

    static boolean literal(String host) {
        return host != null && (host.matches("[0-9.]+") || host.matches("[0-9A-Fa-f:]+"));
    }

    /** Returns an IP for the active connection, or the original host on disabled/failure. */
    static String resolve(Context c, String host) {
        return resolve(c, host, "");
    }

    static String resolve(Context c, String host, String fallback) {
        if (host == null || literal(host)) return host;
        long now = System.currentTimeMillis();
        Entry old = CACHE.get(key(c, host));
        if (old != null && now - old.at < CACHE_MS) return old.ip != null ? old.ip : host;
        String ip = null;
        String configured = server(c);
        String candidates = configured.isEmpty() ? LAN_DNS : configured + "," + LAN_DNS;
        for (String dns : candidates.split(",")) {
            dns = dns.trim();
            if (!dns.isEmpty()) { ip = query(dns, host); if (ip != null) break; }
        }
        CACHE.put(key(c, host), new Entry(ip, now));
        return ip != null ? ip : (literal(fallback) ? fallback : host);
    }

    private static String key(Context c, String host) { return server(c) + "|" + host.toLowerCase(); }
    private static final class Entry { final String ip; final long at; Entry(String i, long a) { ip=i; at=a; } }

    private static String query(String dns, String host) {
        try {
            int id = (int)(System.nanoTime() & 0xffff);
            ByteArrayOutputStream q = new ByteArrayOutputStream();
            q.write(id >> 8); q.write(id); q.write(1); q.write(0); q.write(0); q.write(1);
            q.write(0); q.write(0); q.write(0); q.write(0); q.write(0); q.write(0);
            for (String label : host.split("\\.")) { q.write(label.length()); q.write(label.getBytes(StandardCharsets.US_ASCII)); }
            q.write(0); q.write(0); q.write(1); q.write(0); q.write(1);
            byte[] packet = q.toByteArray();
            java.net.DatagramSocket s = new java.net.DatagramSocket();
            try {
                s.setSoTimeout(TIMEOUT_MS);
                java.net.DatagramPacket out = new java.net.DatagramPacket(packet, packet.length,
                        InetAddress.getByName(dns), PORT);
                s.send(out);
                byte[] buf = new byte[2048];
                java.net.DatagramPacket in = new java.net.DatagramPacket(buf, buf.length);
                s.receive(in);
                return answer(buf, in.getLength());
            } finally { s.close(); }
        } catch (IOException | RuntimeException e) { return null; }
    }

    private static String answer(byte[] b, int n) throws IOException {
        if (n < 12 || (b[2] & 0x80) == 0 || (b[3] & 0x0f) != 0) return null;
        int qd = u16(b, 4), an = u16(b, 6), p = 12;
        for (int i=0; i<qd; i++) { p = skipName(b, n, p); p += 4; }
        for (int i=0; i<an; i++) {
            p = skipName(b, n, p); if (p + 10 > n) return null;
            int type=u16(b,p), cls=u16(b,p+2), len=u16(b,p+8); p += 10;
            if (type == 1 && cls == 1 && len == 4 && p + 4 <= n)
                return (b[p]&255)+"."+(b[p+1]&255)+"."+(b[p+2]&255)+"."+(b[p+3]&255);
            p += len;
        }
        return null;
    }
    private static int u16(byte[] b,int p){return ((b[p]&255)<<8)|(b[p+1]&255);}
    private static int skipName(byte[] b,int n,int p)throws IOException{int steps=0;while(p<n&&steps++<256){int l=b[p]&255;if(l==0)return p+1;if((l&192)==192)return p+2;p+=l+1;}throw new IOException("bad DNS name");}
}
