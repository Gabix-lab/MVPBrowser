package me.gabix.mvpbrowser;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * Automatikus frissites: a GitHub legujabb release-enek (Gabix-lab/MVPBrowser)
 * lekerdezese, az APK letoltese es telepitese a rendszer PackageInstallerevel
 * (a rendszer telepitoje a telepites elott mindig joovahagyast ker).
 */
final class UpdateChecker {

    static final String API_URL = "https://api.github.com/repos/Gabix-lab/MVPBrowser/releases/latest";
    private static final String APK_NAME = "mvpbrowser.apk";
    private static final int TIMEOUT_MS = 15000;

    private UpdateChecker() {
    }

    /** Egy kiadott verzio adatai (a GitHub release-bol). */
    static final class Release {
        String tag = "";
        String name = "";
        String body = "";
        String apkName = APK_NAME;
        String downloadUrl = "";
        /** "sha256:<hex>" vagy ures, ha a GitHub nem adta meg. */
        String digest = "";
        long size = -1;
        /** A kiadott verzio olvashato szama (a tag eleji "v" nelkul). */
        String version() {
            return stripV(tag);
        }
    }

    /** Letoltesi visszajelzes (hatterszalban hivodik). */
    interface ProgressListener {
        void onProgress(long done, long total, int percent);
        boolean isCancelled();
    }

    /** A letoltott fajl ellenorzoosszege nem egyezik a release-ben megadottal. */
    static final class IntegrityException extends IOException {
        IntegrityException() {
            super("sha256 elteres");
        }
    }

    /** A telepitett app verzioprogramja (versionName), pl. "0.2.0". */
    static String currentVersion(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return pi.versionName == null ? "" : pi.versionName;
        } catch (Exception e) {
            return "";
        }
    }

    private static String stripV(String v) {
        if (v == null) {
            return "";
        }
        v = v.trim();
        if (v.startsWith("v") || v.startsWith("V")) {
            v = v.substring(1);
        }
        return v;
    }

    /**
     * Ket verzioszam osszehasonlitasa (pontokkal tagolt szamok; a betus utotagokat,
     * pl. "-beta", figyelmen kivul hagyja). Pozitiv: a > b, 0: egyenlo, negativ: a < b.
     */
    static int compareVersions(String a, String b) {
        String[] pa = stripV(a).split("\\.");
        String[] pb = stripV(b).split("\\.");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            long va = i < pa.length ? leadingNumber(pa[i]) : 0;
            long vb = i < pb.length ? leadingNumber(pb[i]) : 0;
            if (va != vb) {
                return Long.compare(va, vb);
            }
        }
        return 0;
    }

    private static long leadingNumber(String s) {
        if (s == null) {
            return 0;
        }
        int end = 0;
        while (end < s.length() && Character.isDigit(s.charAt(end))) {
            end++;
        }
        if (end == 0) {
            return 0;
        }
        try {
            return Long.parseLong(s.substring(0, end));
        } catch (Exception e) {
            return 0;
        }
    }

    /** Igaz, ha a release tagje ujabb, mint a telepitett verzio. */
    static boolean isNewer(Release r, String currentVersion) {
        if (r == null || r.tag.isEmpty()) {
            return false;
        }
        if (currentVersion == null || currentVersion.trim().isEmpty()) {
            return false;
        }
        return compareVersions(r.tag, currentVersion) > 0;
    }

    /** A legujabb (nem elore jelzett, nem piszkozat) release lekerdezese. */
    static Release fetchLatest(Context ctx) throws Exception {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(API_URL).openConnection();
            c.setConnectTimeout(TIMEOUT_MS);
            c.setReadTimeout(TIMEOUT_MS);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", "MVPBrowser/" + currentVersion(ctx));
            c.setRequestProperty("Accept", "application/vnd.github+json");
            int code = c.getResponseCode();
            if (code != 200) {
                throw new IOException("HTTP " + code);
            }
            String body = readText(c.getInputStream());
            JSONObject root = new JSONObject(body);
            Release r = new Release();
            r.tag = root.optString("tag_name", "").trim();
            r.name = root.optString("name", r.tag);
            r.body = root.optString("body", "");
            JSONObject apk = null;
            JSONArray assets = root.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.optJSONObject(i);
                    if (a == null) {
                        continue;
                    }
                    String n = a.optString("name", "");
                    if (n.equalsIgnoreCase(APK_NAME)) {
                        apk = a;
                        break;
                    }
                    if (apk == null && n.toLowerCase(Locale.ROOT).endsWith(".apk")) {
                        apk = a;
                    }
                }
            }
            if (apk == null) {
                throw new IOException("nincs APK a release-ben");
            }
            r.apkName = apk.optString("name", APK_NAME);
            r.downloadUrl = apk.optString("browser_download_url", "");
            r.digest = apk.optString("digest", "");
            r.size = apk.optLong("size", -1);
            if (r.tag.isEmpty() || r.downloadUrl.isEmpty()) {
                throw new IOException("hianyos release adat");
            }
            return r;
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    private static String readText(InputStream in) throws IOException {
        try (InputStream is = in) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) {
                bo.write(buf, 0, n);
            }
            return bo.toString("UTF-8");
        }
    }

    /**
     * A release APK-janak letoltese a megadott fajlba (elobb .part fajlba irja,
     * ellenorzi a meretet es a GitHub altal megadott SHA-256-ot, majd atnevezi).
     */
    static void download(Context ctx, Release r, File dest, ProgressListener listener) throws Exception {
        File dir = dest.getParentFile();
        if (dir != null && !dir.exists() && !dir.mkdirs()) {
            throw new IOException("a konyvtar nem hozhato letre");
        }
        File tmp = new File(dest.getAbsolutePath() + ".part");
        HttpURLConnection c = null;
        try {
            URL url = new URL(r.downloadUrl);
            int redirects = 0;
            while (true) {
                if (listener != null && listener.isCancelled()) {
                    throw new IOException("megszakitva");
                }
                c = (HttpURLConnection) url.openConnection();
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(TIMEOUT_MS);
                c.setReadTimeout(30000);
                c.setRequestProperty("User-Agent", "MVPBrowser/" + currentVersion(ctx));
                c.setRequestProperty("Accept", "application/octet-stream");
                int code = c.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = c.getHeaderField("Location");
                    c.disconnect();
                    c = null;
                    if (loc == null || ++redirects > 6) {
                        throw new IOException("tul sok atiranyitas");
                    }
                    url = new URL(url, loc);
                    continue;
                }
                if (code != 200) {
                    throw new IOException("HTTP " + code);
                }
                break;
            }
            long total = c.getContentLengthLong();
            if (total <= 0) {
                total = r.size;
            }
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            long done = 0;
            int lastPct = -1;
            long lastReported = 0;
            try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[16 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (listener != null && listener.isCancelled()) {
                        throw new IOException("megszakitva");
                    }
                    out.write(buf, 0, n);
                    md.update(buf, 0, n);
                    done += n;
                    if (listener != null) {
                        int pct = total > 0 ? (int) Math.min(100, done * 100 / total) : -1;
                        if (pct >= 0) {
                            if (pct != lastPct) {
                                lastPct = pct;
                                listener.onProgress(done, total, pct);
                            }
                        } else if (done - lastReported >= 256 * 1024) {
                            lastReported = done;
                            listener.onProgress(done, total, -1);
                        }
                    }
                }
            }
            c.disconnect();
            c = null;
            if (r.size > 0 && done != r.size) {
                throw new IOException("meret elteres: " + done + " != " + r.size);
            }
            String dg = r.digest == null ? "" : r.digest.trim();
            if (dg.toLowerCase(Locale.ROOT).startsWith("sha256:")) {
                String want = dg.substring(7).trim();
                String got = toHex(md.digest());
                if (!got.equalsIgnoreCase(want)) {
                    throw new IntegrityException();
                }
            }
            if (dest.exists() && !dest.delete()) {
                throw new IOException("a regi fajl nem torolheto");
            }
            if (!tmp.renameTo(dest)) {
                throw new IOException("a fajl nem nevezheto at");
            }
            if (listener != null) {
                listener.onProgress(done, done, 100);
            }
        } catch (Exception e) {
            try {
                tmp.delete();
            } catch (Throwable ignored) {
            }
            throw e;
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        }
        return sb.toString();
    }

    /**
     * Az APK telepitese a rendszer PackageInstaller sessionjen keresztul. A rendszer
     * a visszajelzest az UpdateInstallReceivernek kuldoni (STATUS_PENDING_USER_ACTION
     * -> a telepito joovahagyast ker o ablakat nyitjuk meg).
     */
    static void install(Context ctx, File apk) throws Exception {
        PackageInstaller pi = ctx.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setSize(apk.length());
        int sessionId = pi.createSession(params);
        try {
            try (PackageInstaller.Session session = pi.openSession(sessionId)) {
                try (InputStream in = new FileInputStream(apk);
                     OutputStream out = session.openWrite("base.apk", 0, apk.length())) {
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                    }
                    out.flush();
                    try {
                        session.fsync(out);
                    } catch (Throwable ignored) {
                    }
                }
                Intent status = new Intent(ctx, UpdateInstallReceiver.class);
                status.setAction(UpdateInstallReceiver.ACTION_INSTALL_STATUS);
                status.putExtra(UpdateInstallReceiver.EXTRA_SESSION_ID, sessionId);
                PendingIntent pending = PendingIntent.getBroadcast(ctx, sessionId, status,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
                session.commit(pending.getIntentSender());
            }
        } catch (Exception e) {
            try {
                pi.abandonSession(sessionId);
            } catch (Throwable ignored) {
            }
            throw e;
        }
    }
}
