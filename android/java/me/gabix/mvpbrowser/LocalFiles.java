package me.gabix.mvpbrowser;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import java.util.Locale;

/**
 * Helyi fajlok (content:// a rendszer fajlvalasztojabol, file:// hivatkozasok)
 * felismerese: megjelenitett nev, MIME tipus es hogy a WebView meg tudja-e jeleniteni.
 */
final class LocalFiles {
    private LocalFiles() {
    }

    /** Helyi fajlra mutato URL-e (content:// vagy file://). */
    static boolean isLocal(String url) {
        return url != null && (url.startsWith("content://") || url.startsWith("file://"));
    }

    /** content:// URI (a fajlvalaszto / mas app altal atadott fajl). */
    static boolean isContent(Uri uri) {
        return uri != null && "content".equals(uri.getScheme());
    }

    /** A fajl megjelenitett neve: OpenableColumns.DISPLAY_NAME, vagy az URI utolso szegmense. */
    static String displayName(Context ctx, Uri uri) {
        if (uri == null) {
            return "";
        }
        if (isContent(uri)) {
            Cursor c = null;
            try {
                c = ctx.getContentResolver().query(uri,
                        new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
                if (c != null && c.moveToFirst()) {
                    int i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    if (i >= 0 && !c.isNull(i)) {
                        String n = c.getString(i);
                        if (n != null && !n.isEmpty()) {
                            return n;
                        }
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (c != null) {
                    try {
                        c.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        String last = uri.getLastPathSegment();
        if (last == null || last.isEmpty()) {
            return uri.toString();
        }
        int slash = last.lastIndexOf('/');
        return slash >= 0 && slash + 1 < last.length() ? last.substring(slash + 1) : last;
    }

    /** MIME tipus: a ContentResolver altal adott ertek, vagy kiterjesztesbol becsult. */
    static String mimeType(Context ctx, Uri uri) {
        String mime = null;
        if (isContent(uri)) {
            try {
                mime = ctx.getContentResolver().getType(uri);
            } catch (Throwable ignored) {
            }
        }
        if (mime == null || mime.isEmpty() || "application/octet-stream".equals(mime)) {
            String ext = extOf(displayName(ctx, uri));
            if (!ext.isEmpty()) {
                String byExt = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
                if (byExt != null && !byExt.isEmpty()) {
                    return byExt;
                }
            }
        }
        return mime == null ? "" : mime;
    }

    /** Alap MIME tipus (parameterek nelkul, kisbetuvel). */
    static String baseMime(Context ctx, Uri uri) {
        String mime = mimeType(ctx, uri).toLowerCase(Locale.ROOT);
        int semi = mime.indexOf(';');
        if (semi >= 0) {
            mime = mime.substring(0, semi).trim();
        }
        return mime;
    }

    /** Olyan kep, amit a sajat kepnezegeto jelenit meg (minden image/*, kiveve az SVG). */
    static boolean isImage(Context ctx, Uri uri) {
        if (uri == null) {
            return false;
        }
        String mime = baseMime(ctx, uri);
        if (mime.equals("image/svg+xml")) {
            return false;
        }
        if (mime.startsWith("image/")) {
            return true;
        }
        return isImageName(displayName(ctx, uri));
    }

    /** Kep-e a fajlnev kiterjesztese alapjan (folderlistazas a kepnezegetoben). */
    static boolean isImageName(String name) {
        if (name == null) {
            return false;
        }
        String ext = extOf(name);
        switch (ext) {
            case "jpg":
            case "jpeg":
            case "jpe":
            case "png":
            case "gif":
            case "webp":
            case "bmp":
            case "heic":
            case "heif":
            case "avif":
                return true;
            default:
                return false;
        }
    }

    /** Videofajl-e (MP4 es egyeb, a VideoView/MediaPlayer altal altalaban tamogatott formatumok). */
    static boolean isVideo(Context ctx, Uri uri) {
        if (uri == null) {
            return false;
        }
        if (baseMime(ctx, uri).startsWith("video/")) {
            return true;
        }
        return isVideoName(displayName(ctx, uri));
    }

    /** Videofajl-e a fajlnev kiterjesztese alapjan. */
    static boolean isVideoName(String name) {
        if (name == null) {
            return false;
        }
        String ext = extOf(name);
        switch (ext) {
            case "mp4":
            case "m4v":
            case "mov":
            case "mkv":
            case "webm":
            case "3gp":
            case "3g2":
            case "ts":
            case "m2ts":
            case "avi":
            case "flv":
            case "wmv":
                return true;
            default:
                return false;
        }
    }

    /** Meg tudja-e jeleniteni a WebView (HTML, szoveg, JSON/XML, kep, SVG). */
    static boolean isRenderable(Context ctx, Uri uri) {
        String mime = baseMime(ctx, uri);
        if (mime.isEmpty()) {
            return false;
        }
        return mime.startsWith("text/")
                || mime.startsWith("image/")
                || mime.equals("application/xhtml+xml")
                || mime.equals("application/xml")
                || mime.equals("application/json")
                || mime.equals("application/javascript")
                || mime.equals("application/x-javascript")
                || mime.equals("application/rss+xml")
                || mime.equals("application/atom+xml");
    }

    private static String extOf(String name) {
        if (name == null) {
            return "";
        }
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot + 1 >= name.length()) {
            return "";
        }
        return name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
