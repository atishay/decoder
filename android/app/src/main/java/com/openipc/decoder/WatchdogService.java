package com.openipc.decoder;

import android.app.ActivityManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.util.Log;
import android.app.ActivityManager.RunningTaskInfo;

/** Restarts the live-view activity after an unexpected main-process crash. */
public final class WatchdogService extends Service {
    private static final String CHANNEL = "watchdog";
    private static final int NOTIFICATION_ID = 0x5744;
    private static final long CHECK_MS = 5000;
    /** Process visibility can briefly disappear while SurfaceFlinger changes activity state. */
    private static final int MISSING_CHECKS_REQUIRED = 4;
    private final Handler handler = new Handler();
    private int missingChecks;
    private long backgroundSinceMs;

    static void start(Context context) {
        if (!BootReceiver.enabled(context) && !BootReceiver.forceForeground(context)) return;
        Intent i = new Intent(context, WatchdogService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i);
            else context.startService(i);
        } catch (RuntimeException e) {
            Log.w("OpenIPCDecoder", "Watchdog could not start: " + e.getMessage());
        }
    }

    private final Runnable check = new Runnable() {
        @Override public void run() {
            if (!BootReceiver.enabled(WatchdogService.this)
                    && !BootReceiver.forceForeground(WatchdogService.this)) { stopSelf(); return; }
            boolean processAlive = mainProcessAlive();
            // Do not treat the short gap between onPause/onResume (or a SurfaceView
            // transition) as a crashed process.  Starting Decoder here tears down every
            // MediaCodec/SurfaceView at once and appears to the user as a synchronized
            // camera blackout.
            boolean missing = !processAlive && !Decoder.openOrOpening();
            boolean background = BootReceiver.forceForeground(WatchdogService.this)
                    && !Decoder.sShown && !decoderIsTop();
            if (!background) backgroundSinceMs = 0;
            else if (backgroundSinceMs == 0) backgroundSinceMs = android.os.SystemClock.elapsedRealtime();
            int delay = BootReceiver.foregroundDelaySeconds(WatchdogService.this);
            // Never recycle a live decoder process just because sShown is briefly false.
            // Restarting the activity disconnects every SurfaceView/MediaCodec at once and
            // produces the synchronized blackout seen on this Rockchip firmware. A genuine
            // process death is still handled by the missing-process path above.
            boolean reclaim = false;
            if (!getSharedPreferences("settings", MODE_PRIVATE).getBoolean("watchdog_suppressed", false)
                    && (missing || reclaim)) {
                if (++missingChecks >= MISSING_CHECKS_REQUIRED) {
                    missingChecks = 0;
                    Intent open = new Intent(WatchdogService.this, Decoder.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    try {
                        startActivity(open);
                        Log.w("OpenIPCDecoder", "Watchdog restarted live view: processAlive="
                                + processAlive + " opening=" + Decoder.sOpening
                                + " shown=" + Decoder.sShown + " reclaim=" + reclaim);
                    }
                    catch (RuntimeException e) { Log.w("OpenIPCDecoder", "Watchdog restart blocked: " + e.getMessage()); }
                }
            } else missingChecks = 0;
            handler.postDelayed(this, CHECK_MS);
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(new NotificationChannel(
                CHANNEL, "Decoder watchdog", NotificationManager.IMPORTANCE_LOW));
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_launcher_foreground).setContentTitle("Decoder")
                .setContentText("Live-view watchdog active").setOngoing(true)
                .setContentIntent(PendingIntent.getActivity(this, 0,
                        new Intent(this, Decoder.class), Build.VERSION.SDK_INT >= 23
                                ? PendingIntent.FLAG_IMMUTABLE : 0));
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFICATION_ID, b.build(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(NOTIFICATION_ID, b.build());
        handler.post(check);
    }

    private boolean mainProcessAlive() {
        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        for (ActivityManager.RunningAppProcessInfo p : am.getRunningAppProcesses())
            if (getPackageName().equals(p.processName)) return true;
        return false;
    }

    /** sShown briefly becomes false during SurfaceView/activity transitions. */
    @SuppressWarnings("deprecation")
    private boolean decoderIsTop() {
        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        try {
            java.util.List<RunningTaskInfo> tasks = am.getRunningTasks(1);
            if (tasks == null || tasks.isEmpty() || tasks.get(0).topActivity == null) return false;
            return getPackageName().equals(tasks.get(0).topActivity.getPackageName());
        } catch (RuntimeException e) {
            Log.w("OpenIPCDecoder", "Watchdog could not inspect top activity: " + e.getMessage());
            return false;
        }
    }

    @Override public void onDestroy() { handler.removeCallbacksAndMessages(null); super.onDestroy(); }
    @Override public int onStartCommand(Intent intent, int flags, int startId) { return START_STICKY; }
    @Override public IBinder onBind(Intent intent) { return null; }
}
