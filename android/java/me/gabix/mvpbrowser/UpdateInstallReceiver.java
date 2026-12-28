package me.gabix.mvpbrowser;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.widget.Toast;

/**
 * A PackageInstaller session allapotu jelzeseit fogadja (a manifestben
 * exported=false): STATUS_PENDING_USER_ACTION eseten megnyitja a rendszer
 * telepitojenek joovahagyast kero ablakát, egyebkent tost mutat.
 */
public class UpdateInstallReceiver extends BroadcastReceiver {

    static final String ACTION_INSTALL_STATUS = "me.gabix.mvpbrowser.UPDATE_INSTALL_STATUS";
    static final String EXTRA_SESSION_ID = "session_id";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null
                || !ACTION_INSTALL_STATUS.equals(intent.getAction())) {
            return;
        }
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS,
                PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = null;
            try {
                confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            } catch (Throwable ignored) {
            }
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    context.startActivity(confirm);
                } catch (Exception e) {
                    toast(context, context.getString(R.string.update_install_failed));
                }
            }
        } else if (status == PackageInstaller.STATUS_SUCCESS) {
            toast(context, context.getString(R.string.update_installed));
        } else {
            String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            String text = context.getString(R.string.update_install_failed);
            if (msg != null && !msg.trim().isEmpty()) {
                text = text + " (" + msg.trim() + ")";
            }
            toast(context, text);
        }
    }

    private static void toast(Context context, String text) {
        try {
            Toast.makeText(context.getApplicationContext(), text, Toast.LENGTH_LONG).show();
        } catch (Throwable ignored) {
        }
    }
}
