package me.gabix.mvpbrowser;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Szurolista-letolto: az ABP listakat (EasyList, EasyPrivacy, Hufilter) a
 * megadott URL-ekrol letolti a filesDir/filters mappaba, ellenorzi, hogy a
 * tartalom valoban ABP-lista, majd ujratolti a magot.
 *
 * Ha egy lista letoltese nem sikerul, a korabban letoltott (vagy a beepitett)
 * valtozat marad ervenyben. Minden halozati muvelet meg hivhato szalon fut,
 * a hivo aktivitasnak kell a fo szalra visszapostaznia az eredmenyt.
 */
final class FilterUpdate {
    private FilterUpdate() {
    }

    static final class Result {
        int ok;
        int total;
        StringBuilder errors = new StringBuilder();
        StringBuilder okNames = new StringBuilder();

        public String summary() {
            if (total == 0) {
                return "Nincs frissithető szűrőlista.";
            }
            if (ok == total) {
                return "Minden szűrőlista frissítve (" + ok + "/" + total + ").";
            }
            if (ok == 0) {
                return "A frissítés nem sikerült: " + errors;
            }
            return "Részben frissült (" + ok + "/" + total + "): " + okNames + ". Hiba: " + errors;
        }
    }

    private static final int MIN_BYTES = 2048;
    private static final int MIN_RULES = 20;

    static File filtersDir(Context ctx) {
        File dir = new File(ctx.getFilesDir(), "filters");
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    /** Ellenorzes: valoban ABP-szurolista-e (nem HTML hibaoldal, nem ures). */
    static boolean validList(byte[] data) {
        if (data == null || data.length < MIN_BYTES) {
            return false;
        }
        String text = new String(data, StandardCharsets.UTF_8);
        String t = text.trim();
        if (t.isEmpty()) {
            return false;
        }
        char c = t.charAt(0);
        if (c == '<' || c == '{') {
            return false;
        }
        if (c == '[' && !t.startsWith("[Adblock")) {
            return false;
        }
        int rules = 0;
        int start = 0;
        int n = text.length();
        while (start < n) {
            int end = text.indexOf('\n', start);
            if (end < 0) {
                end = n;
            }
            String line = text.substring(start, end).trim();
            start = end + 1;
            if (line.isEmpty() || line.startsWith("!") || line.startsWith("[")) {
                continue;
            }
            rules++;
            if (rules >= MIN_RULES) {
                return true;
            }
        }
        return false;
    }

    /**
     * Az osszes szurolista letoltese, majd a mag ujratoltese.
     * Blokkolo (halozati) hivas, hatter-szalon hivando.
     */
    static Result updateAll(Context ctx) {
        Result r = new Result();
        JSONArray lists;
        try {
            lists = new JSONArray(NativeCore.nativeFilterListsJson());
        } catch (Throwable t) {
            r.errors.append("a lista nem olvashato");
            return r;
        }
        File dir = filtersDir(ctx);
        for (int i = 0; i < lists.length(); i++) {
            JSONObject item = lists.optJSONObject(i);
            if (item == null) {
                continue;
            }
            String key = item.optString("key", "");
            String label = item.optString("label", key);
            String url = item.optString("url", "");
            if (key.isEmpty() || url.isEmpty()) {
                continue;
            }
            r.total++;
            try {
                byte[] data = download(url);
                if (!validList(data)) {
                    throw new IllegalStateException("a letöltött tartalom nem szűrőlista");
                }
                File target = new File(dir, key + ".txt");
                File tmp = new File(dir, key + ".txt.tmp");
                FileOutputStream out = new FileOutputStream(tmp);
                try {
                    out.write(data);
                    out.getFD().sync();
                } finally {
                    out.close();
                }
                if (target.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    target.delete();
                }
                if (!tmp.renameTo(target)) {
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                    throw new IllegalStateException("nem sikerült a fájl mentése");
                }
                r.ok++;
                if (r.okNames.length() > 0) {
                    r.okNames.append(", ");
                }
                r.okNames.append(label);
            } catch (Throwable t) {
                if (r.errors.length() > 0) {
                    r.errors.append("; ");
                }
                r.errors.append(label).append(": ").append(shortError(t));
            }
        }
        try {
            NativeCore.nativeReloadFilters();
        } catch (Throwable ignored) {
        }
        return r;
    }

    private static String shortError(Throwable t) {
        String m = t.getMessage();
        if (m == null || m.trim().isEmpty()) {
            m = t.getClass().getSimpleName();
        }
        if (m.length() > 90) {
            m = m.substring(0, 90) + "…";
        }
        return m;
    }

    private static byte[] download(String urlStr) throws Exception {
        HttpURLConnection conn = null;
        try {
            URL u = new URL(urlStr);
            for (int redirects = 0; redirects < 5; redirects++) {
                conn = (HttpURLConnection) u.openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(30000);
                conn.setRequestProperty("User-Agent",
                        "Mozilla/5.0 (Linux; Android 11) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36");
                conn.setRequestProperty("Accept", "text/plain,*/*;q=0.8");
                conn.setRequestProperty("Accept-Encoding", "identity");
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    conn.disconnect();
                    conn = null;
                    if (loc == null || loc.isEmpty()) {
                        throw new IllegalStateException("hibás átirányítás");
                    }
                    u = new URL(u, loc);
                    continue;
                }
                if (code != 200) {
                    throw new IllegalStateException("HTTP " + code);
                }
                InputStream in = conn.getInputStream();
                try {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[16384];
                    int n;
                    int total = 0;
                    while ((n = in.read(buf)) > 0) {
                        total += n;
                        if (total > 16 * 1024 * 1024) {
                            throw new IllegalStateException("túl nagy fájl");
                        }
                        bos.write(buf, 0, n);
                    }
                    return bos.toByteArray();
                } finally {
                    in.close();
                }
            }
            throw new IllegalStateException("túl sok átirányítás");
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }
}
