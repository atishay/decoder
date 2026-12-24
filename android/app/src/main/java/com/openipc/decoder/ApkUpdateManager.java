package com.openipc.decoder;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.util.Base64;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.SecureRandom;

/** Validates and hands a decoder APK to Android's user-confirmed installer. */
final class ApkUpdateManager {
    private static final String TAG = "OpenIPCDecoder";
    private static final String PREFS = "decoder_update";
    private static final String TOKEN = "token";
    private static final int MAX_APK_BYTES = 100 * 1024 * 1024;
    static int maxBytes() { return MAX_APK_BYTES; }

    static String token(Context c) {
        String value = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(TOKEN, null);
        if (value != null && !value.isEmpty()) return value;
        byte[] bytes = new byte[18]; new SecureRandom().nextBytes(bytes);
        value = Base64.encodeToString(bytes, Base64.NO_WRAP | Base64.URL_SAFE);
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(TOKEN, value).apply();
        Log.i(TAG, "APK update token: " + value);
        return value;
    }

    static boolean authorized(Context c, String supplied) {
        return supplied != null && supplied.equals(token(c));
    }

    static String install(Context c, byte[] apk) {
        if (apk == null || apk.length == 0) return "empty APK";
        if (apk.length > MAX_APK_BYTES) return "APK exceeds 100 MiB limit";
        File file = new File(c.getCacheDir(), "decoder-update.apk");
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(file)) { out.write(apk); }
        catch (IOException e) { return "cannot save APK: " + e.getMessage(); }

        PackageManager pm = c.getPackageManager();
        PackageInfo candidate = pm.getPackageArchiveInfo(file.getPath(),
                Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES);
        if (candidate == null) return "invalid APK";
        if (!c.getPackageName().equals(candidate.packageName)) return "package name does not match decoder";
        try {
            PackageInfo installed = pm.getPackageInfo(c.getPackageName(),
                    Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES);
            if (!sameSigner(installed, candidate)) return "APK signing certificate does not match installed decoder";
            long installedVersion = Build.VERSION.SDK_INT >= 28 ? installed.getLongVersionCode() : installed.versionCode;
            long candidateVersion = Build.VERSION.SDK_INT >= 28 ? candidate.getLongVersionCode() : candidate.versionCode;
            if (candidateVersion <= installedVersion) return "APK version is not newer";
        } catch (PackageManager.NameNotFoundException e) { return "installed package not found"; }
        catch (Exception e) { return "cannot verify APK signature: " + e.getMessage(); }

        try (FileInputStream in = new FileInputStream(file)) {
            PackageInstaller installer = pm.getPackageInstaller();
            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(c.getPackageName());
            if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED);
            int id = installer.createSession(params);
            PackageInstaller.Session session = installer.openSession(id);
            try (OutputStream out = session.openWrite("decoder-update.apk", 0, file.length())) {
                byte[] buf = new byte[64 * 1024]; for (int n; (n = in.read(buf)) != -1;) out.write(buf, 0, n);
                session.fsync(out);
            }
            Intent intent = new Intent(c, UpdateInstallReceiver.class).setAction(UpdateInstallReceiver.ACTION);
            PendingIntent pending = PendingIntent.getBroadcast(c, id, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
            session.commit(pending.getIntentSender());
            session.close();
            file.delete();
            return "update staged; confirm the Android installation prompt";
        } catch (Exception e) {
            file.delete();
            Log.w(TAG, "APK update failed", e);
            return "installer error: " + e.getMessage();
        }
    }

    private static boolean sameSigner(PackageInfo a, PackageInfo b) throws Exception {
        Signature[] x, y;
        if (Build.VERSION.SDK_INT >= 28) {
            x = a.signingInfo.getApkContentsSigners();
            y = b.signingInfo.getApkContentsSigners();
        } else { x = a.signatures; y = b.signatures; }
        if (x == null || y == null || x.length == 0 || y.length == 0) return false;
        return sha256(x[0]).equals(sha256(y[0]));
    }
    private static String sha256(Signature s) throws Exception {
        return Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(s.toByteArray()), Base64.NO_WRAP);
    }
}
