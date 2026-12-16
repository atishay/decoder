package com.openipc.decoder;

import android.util.Log;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/** Optional, LAN-only configuration endpoint. It never participates in playback. */
final class ConfigServer {
    static final int PORT = 8081;
    private static final int MAX_BODY = 64 * 1024, MAX_HEADER = 8192;
    private static ConfigServer instance;
    private static volatile Decoder pendingDecoder;
    private final Decoder decoder;
    private volatile ServerSocket server;
    private final ExecutorService pool = Executors.newFixedThreadPool(2);

    private ConfigServer(Decoder d) { decoder = d; }

    static synchronized void start(Decoder d) {
        pendingDecoder = d;
        if (instance != null || !WebPort.allowed(App.context)) return;
        instance = new ConfigServer(d);
        Thread t = new Thread(instance::loop, "config-http");
        t.setDaemon(true); t.start();
    }

    private void loop() {
        while (WebPort.allowed(App.context)) {
            try (ServerSocket s = new ServerSocket()) {
                s.setReuseAddress(true); s.bind(new InetSocketAddress(PORT));
                server = s;
                Log.i("OpenIPCDecoder", "Config HTTP server on port " + PORT);
                while (WebPort.allowed(App.context)) { Socket c = s.accept(); pool.execute(() -> handle(c)); }
            } catch (IOException e) {
                if (WebPort.allowed(App.context)) {
                    Log.w("OpenIPCDecoder", "Config server unavailable; retrying: " + e.getMessage());
                    try { Thread.sleep(5000); } catch (InterruptedException x) { Thread.currentThread().interrupt(); return; }
                }
            }
        }
    }

    static synchronized void onRemoteAccessChanged() {
        if (WebPort.allowed(App.context) && pendingDecoder != null) start(pendingDecoder);
        else if (!WebPort.allowed(App.context) && instance != null) {
            try { if (instance.server != null) instance.server.close(); } catch (IOException ignored) {}
            instance = null;
        }
    }

    private void handle(Socket c) {
        try (Socket s = c) {
            if (!NetInfo.isLocalClient(s.getInetAddress())) { reply(s, 403, "LAN only\n", "text/plain"); return; }
            InputStream in = s.getInputStream(); String head = readHead(in); if (head == null) return;
            String[] first = head.split("\\n", 2)[0].trim().split(" ");
            if (first.length < 2) { reply(s, 400, "Bad request\n", "text/plain"); return; }
            String path = first[1].split("\\?", 2)[0]; int len = headerInt(head, "Content-Length");
            if (len < 0 || len > MAX_BODY) { reply(s, 413, "Body too large\n", "text/plain"); return; }
            byte[] body = readFully(in, len);
            if ("GET".equals(first[0]) && ("/".equals(path) || "/index.html".equals(path))) reply(s, 200, page(), "text/html; charset=utf-8");
            else if ("GET".equals(first[0]) && "/codemirror.js".equals(path)) reply(s, 200, asset("config/codemirror.js"), "text/javascript; charset=utf-8");
            else if ("GET".equals(first[0]) && "/codemirror.css".equals(path)) reply(s, 200, asset("config/codemirror.css"), "text/css; charset=utf-8");
            else if ("GET".equals(first[0]) && "/config".equals(path)) reply(s, 200, get(), "application/json; charset=utf-8");
            else if (("POST".equals(first[0]) || "PUT".equals(first[0])) && "/config".equals(path)) {
                if (body == null) { reply(s, 400, "Incomplete body\n", "text/plain"); return; }
                String error = put(new String(body, StandardCharsets.UTF_8));
                reply(s, error == null ? 200 : 400, error == null ? get() : "{\"error\":" + DebugServer.toJson(error) + "}", "application/json");
            } else reply(s, 404, "Not found\n", "text/plain");
        } catch (IOException | RuntimeException e) { Log.w("OpenIPCDecoder", "Config request failed: " + e.getMessage()); }
    }

    private String get() {
        final String[] out = {"{}"}; runUi(() -> out[0] = DebugServer.toJson(decoder.configSnapshot(), true)); return out[0];
    }
    private String put(String text) {
        Map<String,Object> json = Jieli.parseJson(text); if (json == null) return "body must be a JSON object";
        final String[] error = {null}; runUi(() -> error[0] = decoder.applyConfig(json)); return error[0];
    }
    private void runUi(Runnable r) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) { r.run(); return; }
        CountDownLatch latch = new CountDownLatch(1); decoder.runOnUiThread(() -> { try { r.run(); } finally { latch.countDown(); } });
        try { latch.await(10, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private static String readHead(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream(); int ch, state = 0;
        while (b.size() < MAX_HEADER && (ch = in.read()) >= 0) {
            b.write(ch);
            if (state == 0 && ch == '\r') state = 1;
            else if (state == 1 && ch == '\n') state = 2;
            else if (state == 2 && ch == '\r') state = 3;
            else if (state == 3 && ch == '\n') break;
            else if (ch == '\n') state = 2;
            else state = 0;
        }
        return b.size() == 0 ? null : b.toString("ISO-8859-1");
    }
    private static int headerInt(String h, String wanted) {
        for (String line : h.split("\\n")) { int p = line.indexOf(':'); if (p > 0 && wanted.equalsIgnoreCase(line.substring(0,p).trim())) try { return Integer.parseInt(line.substring(p+1).trim()); } catch (NumberFormatException e) { return -1; } }
        return 0;
    }
    private static byte[] readFully(InputStream in, int n) throws IOException {
        byte[] b = new byte[n]; int at = 0; while (at < n) { int k = in.read(b, at, n-at); if (k < 0) return null; at += k; } return b;
    }
    private static String asset(String name) throws IOException {
        try (InputStream in = App.context.getAssets().open(name)) {
            ByteArrayOutputStream b = new ByteArrayOutputStream(); byte[] buf = new byte[4096];
            for (int n; (n = in.read(buf)) > 0;) b.write(buf, 0, n);
            return b.toString("UTF-8");
        }
    }
    private static void reply(Socket s, int code, String body, String type) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8); String status = code == 200 ? "OK" : code == 400 ? "Bad Request" : code == 403 ? "Forbidden" : code == 413 ? "Payload Too Large" : "Not Found";
        OutputStream o = s.getOutputStream(); o.write(("HTTP/1.1 " + code + " " + status + "\r\nContent-Type: " + type + "\r\nContent-Length: " + b.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII)); o.write(b); o.flush();
    }
    private static String page() {
        return "<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'><title>Decoder config</title><link rel=stylesheet href=/codemirror.css><style>body{font:16px sans-serif;max-width:1000px;margin:2em auto;padding:0 1em;background:#111;color:#eee}button{padding:.7em 1.5em;margin:.6em .4em 0 0}</style><h1>Decoder configuration</h1><p>LAN-only. GET redacts URL credentials; enter them explicitly before saving.</p><textarea id=editor></textarea><br><button onclick=load()>Load</button><button onclick=save()>Save</button><pre id=status></pre><script src=/codemirror.js></script><script>const cm=CodeMirror.fromTextArea(editor,{lineNumbers:true,mode:{name:'javascript',json:true}});async function load(){let r=await fetch('/config');cm.setValue(JSON.stringify(await r.json(),null,2));status.textContent='Loaded'}async function save(){try{let r=await fetch('/config',{method:'PUT',headers:{'Content-Type':'application/json'},body:cm.getValue()});status.textContent=await r.text()}catch(e){status.textContent=e}}load()</script>";
    }
}
