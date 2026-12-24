package com.openipc.decoder;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.util.Log;

public final class UpdateInstallReceiver extends BroadcastReceiver {
    static final String ACTION = "com.openipc.decoder.UPDATE_RESULT";
    @Override public void onReceive(Context context, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        String message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirmation = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirmation != null) {
                confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try { context.startActivity(confirmation); }
                catch (RuntimeException e) { Log.w("OpenIPCDecoder", "Cannot show APK confirmation", e); }
            }
        }
        if (status == PackageInstaller.STATUS_SUCCESS) {
            Intent open = new Intent(context, Decoder.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            try { context.startActivity(open); }
            catch (RuntimeException e) { Log.w("OpenIPCDecoder", "Cannot relaunch decoder", e); }
        }
        Log.i("OpenIPCDecoder", "APK update result: " + status + (message == null ? "" : " " + message));
    }
}
