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
            String query = first[1].contains("?") ? first[1].substring(first[1].indexOf('?') + 1) : "";
            boolean apkUpdate = "POST".equals(first[0]) && "/update.apk".equals(path);
            int limit = apkUpdate ? ApkUpdateManager.maxBytes() : MAX_BODY;
            if (len < 0 || len > limit) { reply(s, 413, "Body too large\n", "text/plain"); return; }
            byte[] body = readFully(in, len);
            if ("GET".equals(first[0]) && ("/".equals(path) || "/index.html".equals(path))) reply(s, 200, page(), "text/html; charset=utf-8");
            else if ("GET".equals(first[0]) && "/codemirror.js".equals(path)) reply(s, 200, asset("config/codemirror.js"), "text/javascript; charset=utf-8");
            else if ("GET".equals(first[0]) && "/codemirror.css".equals(path)) reply(s, 200, asset("config/codemirror.css"), "text/css; charset=utf-8");
            else if ("GET".equals(first[0]) && "/config".equals(path)) reply(s, 200, get(), "application/json; charset=utf-8");
            else if ("GET".equals(first[0]) && "/logs".equals(path)) reply(s, 200, DebugServer.get().logText(), "text/plain; charset=utf-8");
            else if ("GET".equals(first[0]) && "/stats.json".equals(path)) reply(s, 200, DebugServer.get().statsJson(), "application/json; charset=utf-8");
            else if ("GET".equals(first[0]) && "/preview.jpg".equals(path)) {
                byte[] image = DebugServer.get().previewJpeg();
                if (image == null) reply(s, 503, "No preview\n", "text/plain");
                else reply(s, 200, image, "image/jpeg");
            }
            else if ("GET".equals(first[0]) && isEmbeddedDebugPath(path)) {
                DebugServer.get().serve(s.getOutputStream(), path, query);
            }
            else if (apkUpdate) {
                String result = ApkUpdateManager.install(App.context, body);
                reply(s, result.startsWith("update staged") ? 200 : 400, result + "\n", "text/plain");
            }
            else if (("POST".equals(first[0]) || "PUT".equals(first[0])) && "/config".equals(path)) {
                if (body == null) { reply(s, 400, "Incomplete body\n", "text/plain"); return; }
                String error = put(new String(body, StandardCharsets.UTF_8));
                reply(s, error == null ? 200 : 400, error == null ? get() : "{\"error\":" + DebugServer.toJson(error) + "}", "application/json");
            } else reply(s, 404, "Not found\n", "text/plain");
        } catch (IOException | RuntimeException e) { Log.w("OpenIPCDecoder", "Config request failed: " + e.getMessage()); }
    }

    private static boolean isEmbeddedDebugPath(String path) {
        return "/snapshot.jpg".equals(path) || "/grid.mjpeg".equals(path)
                || "/control".equals(path) || "/log".equals(path)
                || "/report.txt".equals(path) || "/jieli-frame.jpg".equals(path)
                || "/jieli-dropped.bin".equals(path);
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
    private static String headerValue(String h, String wanted) {
        for (String line : h.split("\\n")) { int p = line.indexOf(':'); if (p > 0 && wanted.equalsIgnoreCase(line.substring(0,p).trim())) return line.substring(p+1).trim(); }
        return null;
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
    private static void reply(Socket s, int code, byte[] body, String type) throws IOException {
        byte[] b = body == null ? new byte[0] : body;
        String status = code == 200 ? "OK" : code == 400 ? "Bad Request" : code == 403 ? "Forbidden" : code == 413 ? "Payload Too Large" : "Not Found";
        OutputStream o = s.getOutputStream();
        o.write(("HTTP/1.1 " + code + " " + status + "\r\nContent-Type: " + type
                + "\r\nContent-Length: " + b.length + "\r\nConnection: close\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII));
        o.write(b); o.flush();
    }
    private static String page() {
        return "<!doctype html><html><head><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'><title>Decoder</title><style>\n"
                + "*{box-sizing:border-box}body{font:16px system-ui,sans-serif;max-width:1280px;margin:0 auto;padding:18px;background:#111;color:#eee}h1{margin:0 0 14px;font-size:26px}h2{font-size:18px;margin:0 0 10px}button,a.button{display:inline-block;padding:10px 16px;margin:0 8px 8px 0;border:1px solid #555;border-radius:8px;background:#242424;color:#fff;text-decoration:none;cursor:pointer}button.primary,a.primary{background:#1769aa;border-color:#318bd1;font-weight:600}.toolbar{display:flex;flex-wrap:wrap;align-items:center;gap:4px;margin-bottom:14px}.card{background:#1b1b1b;border:1px solid #333;border-radius:12px;padding:14px;margin:12px 0}.preview{width:100%;max-height:58vh;min-height:220px;object-fit:contain;background:#000;border-radius:8px}.status{color:#aaa;margin:4px 0 12px}.cameras{display:grid;grid-template-columns:repeat(auto-fit,minmax(180px,1fr));gap:8px}.camera{padding:10px;background:#242424;border-radius:8px;cursor:pointer}.camera:hover{background:#303030}.camera small{display:block;color:#aaa;margin-top:4px}.advanced{margin-top:18px}.advanced summary{cursor:pointer;color:#aaa;padding:8px 0}textarea{width:100%;min-height:55vh;background:#111;color:#eee;border:1px solid #444;border-radius:6px;padding:10px;font:14px monospace}@media(max-width:650px){body{padding:10px}.preview{min-height:160px}}\n"
                + "</style></head><body><h1>Decoder</h1><div class=toolbar><button class='primary' onclick=go('/')>Live Grid</button><button onclick=control('page_down')>Previous page</button><button onclick=control('page_up')>Next page</button><button id=cycle>Auto-cycle: on</button><a class=button href='#settings'>Settings</a></div>"
                + "<section class=card><h2>Live preview</h2><img id=preview class=preview src=/preview.jpg><div id=state class=status>Loading camera status…</div></section>"
                + "<section class=card><h2>Cameras</h2><div id=cameras class=cameras></div></section>"
                + "<details id=settings class=card><summary>Settings</summary><p class=status>Detailed configuration is available below. Credentials are redacted on GET; enter them explicitly before saving.</p><textarea id=editor></textarea><p><button onclick=load()>Load</button><button class=primary onclick=save()>Save</button></p><pre id=saveStatus class=status></pre></details>"
                + "<details class=advanced><summary>Advanced</summary><p><a class=button href=/stats.json target=_blank>Live stats</a><a class=button href=/logs target=_blank>Logs</a><button onclick=debugOpen('/report.txt')>Report</button><button onclick=debugOpen('/snapshot.jpg')>Snapshot</button><button onclick=control('restream')>Force restream</button><button onclick=control('decoder_restart')>Restart decoder</button></p></details>"
                + "<script>const preview=document.getElementById('preview'),state=document.getElementById('state'),cameras=document.getElementById('cameras');let config={},cycling=true;function debug(action){return '/control?action='+action}"
                + "function debugOpen(path){window.open(path,'_blank')}function control(action){window.open(debug(action),'_blank')}function go(path){window.open(path,'_blank')}async function load(){let r=await fetch('/config');config=await r.json();editor.value=JSON.stringify(config,null,2);renderCameras();saveStatus.textContent='Loaded'}function renderCameras(){let list=config.cameras||config.camera||[];if(!Array.isArray(list))list=Object.values(list);cameras.innerHTML=list.map((c,i)=>{let n=c.name||c.title||('Camera '+(i+1));return '<div class=camera onclick=control(\"camera:'+(i+1)+'\")><strong>'+(i+1)+'. '+n+'</strong><small>Click to open</small></div>'}).join('')||'<div class=status>No cameras configured</div>'}"
                + "async function save(){try{let r=await fetch('/config',{method:'PUT',headers:{'Content-Type':'application/json'},body:editor.value});saveStatus.textContent=await r.text();load()}catch(e){saveStatus.textContent=e}}document.getElementById('cycle').onclick=()=>{cycling=!cycling;cycle.textContent='Auto-cycle: '+(cycling?'on':'off')};setInterval(()=>{preview.src='/preview.jpg?t='+Date.now();if(cycling)fetch(debug('page_up')).catch(()=>{})},3000);load()</script></body></html>";
    }
}
