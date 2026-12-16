package com.openipc.decoder;

import android.util.Log;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/** Opt-in, bounded Telnet reboot recovery for cameras that remain reachable but stop streaming. */
final class TelnetRecovery {
    private static final String TAG = "OpenIPCDecoder";
    private static final int CONNECT_MS = 2000, READ_MS = 1500;

    static final class Policy {
        final boolean enabled; final String host, username, password, command;
        final int port, stallSeconds, cooldownSeconds;
        Policy(boolean enabled, String host, int port, String username, String password,
               String command, int stallSeconds, int cooldownSeconds) {
            this.enabled = enabled; this.host = host; this.port = port; this.username = username;
            this.password = password; this.command = command; this.stallSeconds = stallSeconds;
            this.cooldownSeconds = cooldownSeconds;
        }
    }

    static boolean shouldRecover(Policy p, long nowMs, long stalledSinceMs, long lastAttemptMs) {
        if (p == null || !p.enabled || p.host == null || p.host.isEmpty()) return false;
        if (stalledSinceMs < 0 || nowMs - stalledSinceMs < p.stallSeconds * 1000L) return false;
        return lastAttemptMs < 0 || nowMs - lastAttemptMs >= p.cooldownSeconds * 1000L;
    }

    static void reboot(Policy p) {
        if (p == null || !p.enabled) return;
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(p.host, p.port), CONNECT_MS);
            socket.setSoTimeout(READ_MS);
            InputStream in = socket.getInputStream(); OutputStream out = socket.getOutputStream();
            drain(in);
            if (p.username != null && !p.username.isEmpty()) send(out, p.username);
            if (p.password != null && !p.password.isEmpty()) send(out, p.password);
            send(out, p.command == null || p.command.trim().isEmpty() ? "reboot" : p.command.trim());
            Log.w(TAG, "Telnet recovery command sent to " + p.host + ":" + p.port);
            // Let the camera close/reboot; do not wait for a response or send anything else.
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Telnet recovery unavailable for " + p.host + ":" + e.getMessage());
        }
    }

    private static void send(OutputStream out, String s) throws IOException {
        out.write(s.getBytes(StandardCharsets.US_ASCII)); out.write('\r'); out.write('\n'); out.flush();
        try { TimeUnit.MILLISECONDS.sleep(100); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
    private static void drain(InputStream in) {
        byte[] b = new byte[256]; try { while (in.available() > 0) in.read(b); } catch (IOException ignored) {}
    }
    private TelnetRecovery() {}
}
