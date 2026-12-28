package me.gabix.mvpbrowser;

import android.app.DownloadManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.text.TextUtils;

import java.util.Locale;

/**
 * A bongeszobol inditott video/kep letoltes sajat ertesitese.
 * A letoltes befejezesekor (DownloadManager.ACTION_DOWNLOAD_COMPLETE) ertesitest
 * jelenit meg; arra koppintva a fajl kozvetlenul a sajat kepnezegetoben vagy
 * videolejatszoban nyilik meg (nem a rendszer Letoltesek appjan / valaszton at).
 * Az egyeb fajlok (APK, PDF, ZIP...) tovabbra is a rendszer ertesiteset hasznaljak.
 */
public class DownloadReceiver extends BroadcastReceiver {

    private static final String CHANNEL_ID = "downloads_in_app";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null
                || !DownloadManager.ACTION_DOWNLOAD_COMPLETE.equals(intent.getAction())) {
            return;
        }
        long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L);
        if (id < 0 || !AppPrefs.hasDownload(context, id)) {
            return;
        }
        finish(context.getApplicationContext(), id);
    }

    /** Video vagy (nem SVG) kep letoltes-e (a sajat ertesitest es nezegetot kapja). */
    static boolean isMediaDownload(String fileName, String mime) {
        String m = mime == null ? "" : mime.toLowerCase(Locale.ROOT);
        int semi = m.indexOf(';');
        if (semi >= 0) {
            m = m.substring(0, semi).trim();
        }
        if (m.equals("image/svg+xml")) {
            return false;
        }
        if (m.startsWith("video/") || m.startsWith("image/")) {
            return true;
        }
        return LocalFiles.isVideoName(fileName) || LocalFiles.isImageName(fileName);
    }

    private static boolean isVideoMime(String mime) {
        return mime != null && mime.toLowerCase(Locale.ROOT).startsWith("video/");
    }

    private static int notifId(long id) {
        int n = (int) (id & 0x7fffffffL);
        return n == 0 ? 1 : n;
    }

    private static NotificationManager nm(Context ctx) {
        return (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
    }

    private static void ensureChannel(Context ctx) {
        NotificationManager m = nm(ctx);
        if (m == null || m.getNotificationChannel(CHANNEL_ID) != null) {
            return;
        }
        NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                ctx.getString(R.string.dl_notif_channel), NotificationManager.IMPORTANCE_DEFAULT);
        ch.setDescription(ctx.getString(R.string.dl_notif_channel_desc));
        m.createNotificationChannel(ch);
    }

    private static PendingIntent downloadsIntent(Context ctx, long id) {
        Intent open = new Intent(ctx, DownloadsActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(ctx, notifId(id), open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Letoltes befejezese: kesz ertesites kozvetlen megnyitassal, vagy hibajelzes. */
    private static void finish(Context ctx, long id) {
        DownloadManager dm = (DownloadManager) ctx.getSystemService(Context.DOWNLOAD_SERVICE);
        NotificationManager m = nm(ctx);
        if (dm == null || m == null) {
            return;
        }
        String title = null;
        String mime = null;
        int status = DownloadManager.STATUS_FAILED;
        Cursor c = null;
        try {
            c = dm.query(new DownloadManager.Query().setFilterById(id));
            if (c != null && c.moveToFirst()) {
                int iTitle = c.getColumnIndex(DownloadManager.COLUMN_TITLE);
                int iMime = c.getColumnIndex(DownloadManager.COLUMN_MEDIA_TYPE);
                int iStatus = c.getColumnIndex(DownloadManager.COLUMN_STATUS);
                if (iTitle >= 0 && !c.isNull(iTitle)) {
                    title = c.getString(iTitle);
                }
                if (iMime >= 0 && !c.isNull(iMime)) {
                    mime = c.getString(iMime);
                }
                if (iStatus >= 0 && !c.isNull(iStatus)) {
                    status = c.getInt(iStatus);
                }
            } else {
                // mar nem letezik a letoltes (pl. torolte a rendszer)
                m.cancel(notifId(id));
                return;
            }
        } catch (Throwable t) {
            return;
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (Throwable ignored) {
                }
            }
        }
        if (TextUtils.isEmpty(title)) {
            title = ctx.getString(R.string.downloads_title);
        }
        ensureChannel(ctx);
        int nid = notifId(id);
        try {
            if (status != DownloadManager.STATUS_SUCCESSFUL) {
                if (status == DownloadManager.STATUS_FAILED) {
                    Notification n = new Notification.Builder(ctx, CHANNEL_ID)
                            .setSmallIcon(R.drawable.ic_download)
                            .setContentTitle(title)
                            .setContentText(ctx.getString(R.string.dl_notif_failed))
                            .setContentIntent(downloadsIntent(ctx, id))
                            .setAutoCancel(true)
                            .build();
                    m.notify(nid, n);
                }
                return;
            }
            Uri uri = null;
            try {
                uri = dm.getUriForDownloadedFile(id);
            } catch (Throwable ignored) {
            }
            Intent target = null;
            String text = ctx.getString(R.string.dl_notif_done);
            if (uri != null) {
                String type = LocalFiles.mimeType(ctx, uri);
                if (LocalFiles.isVideo(ctx, uri) || isVideoMime(mime) || LocalFiles.isVideoName(title)) {
                    target = new Intent(ctx, VideoActivity.class);
                    target.setAction(Intent.ACTION_VIEW);
                    target.setDataAndType(uri, TextUtils.isEmpty(type) ? "video/*" : type);
                    text = ctx.getString(R.string.dl_notif_open);
                } else if (LocalFiles.isImage(ctx, uri) || LocalFiles.isImageName(title)) {
                    target = new Intent(ctx, ImageActivity.class);
                    target.setAction(Intent.ACTION_VIEW);
                    target.setDataAndType(uri, TextUtils.isEmpty(type) ? "image/*" : type);
                    text = ctx.getString(R.string.dl_notif_open);
                }
            }
            if (target == null) {
                // nem kep/video (pl. SVG): a beepitett Letoltesek kepernyo
                target = new Intent(ctx, DownloadsActivity.class);
            } else {
                target.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            }
            target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            PendingIntent pi = PendingIntent.getActivity(ctx, nid, target,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(ctx, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_download)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build();
            m.notify(nid, n);
        } catch (Throwable t) {
            // az ertesites elmarad, a fajl a Letoltesekben ettol meg megvan
        }
    }
}
