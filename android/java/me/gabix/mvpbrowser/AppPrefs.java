package me.gabix.mvpbrowser;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;

/**
 * A bongeszo sajat (Java oldali) beallitasai: kezdolap, kereso motor, privat alap,
 * asztali nezet, szovegmeret, sotet kényszerites, munkamenet (lapok), letoltesek.
 * A szurolistakkal / blokkolassal / konyvjelzokkel kapcsolatos beallitasok a Rust magban
 * elnek (NativeCore).
 */
final class AppPrefs {
    private static final String NAME = "mvp_prefs";

    public static final String DEFAULT_HOME = "https://www.google.com/";

    private static final String K_HOME = "homepage";
    private static final String K_SEARCH_PREFIX = "search_prefix";
    private static final String K_SEARCH_NAME = "search_name";
    private static final String K_PRIVATE_DEFAULT = "private_default";
    private static final String K_DESKTOP = "desktop_mode";
    private static final String K_TEXT_ZOOM = "text_zoom";
    private static final String K_FORCE_DARK = "force_dark";
    private static final String K_SESSION = "session_json";
    private static final String K_DOWNLOADS = "download_ids";
    private static final String K_AUTO_UPDATE = "auto_update";
    private static final String K_UPDATE_SKIP_TAG = "update_skip_tag";
    private static final String K_UPDATE_SKIP_TIME = "update_skip_time";
    private static final String K_UPDATE_LAST_CHECK = "update_last_check";

    /** Keresomotorok: megjeleno nev + URL-elotag. */
    public static final String[] SEARCH_NAMES = {
            "Google", "Bing", "DuckDuckGo", "Brave Search", "Startpage"
    };
    public static final String[] SEARCH_PREFIXES = {
            "https://www.google.com/search?q=",
            "https://www.bing.com/search?q=",
            "https://duckduckgo.com/?q=",
            "https://search.brave.com/search?q=",
            "https://www.startpage.com/sp/search?query="
    };

    private AppPrefs() {
    }

    private static SharedPreferences sp(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    // ---- kezdolap / kereso ----

    public static String getHomepage(Context ctx) {
        String v = sp(ctx).getString(K_HOME, DEFAULT_HOME);
        if (v == null || v.trim().isEmpty()) {
            return DEFAULT_HOME;
        }
        return v.trim();
    }

    public static void setHomepage(Context ctx, String url) {
        String v = url == null ? "" : url.trim();
        if (v.isEmpty()) {
            v = DEFAULT_HOME;
        }
        sp(ctx).edit().putString(K_HOME, v).apply();
    }

    public static String getSearchPrefix(Context ctx) {
        String v = sp(ctx).getString(K_SEARCH_PREFIX, SEARCH_PREFIXES[0]);
        if (v == null || v.trim().isEmpty()) {
            return SEARCH_PREFIXES[0];
        }
        return v.trim();
    }

    public static String getSearchName(Context ctx) {
        String v = sp(ctx).getString(K_SEARCH_NAME, SEARCH_NAMES[0]);
        String prefix = getSearchPrefix(ctx);
        // ha az elotagot kezzel irtak at, a nev legyen az URL
        if (v == null || v.trim().isEmpty() || (!prefix.equals(prefixOfName(v)) && indexOfPrefix(prefix) < 0)) {
            return prefix.equals(SEARCH_PREFIXES[0]) ? SEARCH_NAMES[0] : prefix;
        }
        return v;
    }

    private static int indexOfPrefix(String prefix) {
        for (int i = 0; i < SEARCH_PREFIXES.length; i++) {
            if (SEARCH_PREFIXES[i].equals(prefix)) {
                return i;
            }
        }
        return -1;
    }

    private static String prefixOfName(String name) {
        for (int i = 0; i < SEARCH_NAMES.length; i++) {
            if (SEARCH_NAMES[i].equals(name)) {
                return SEARCH_PREFIXES[i];
            }
        }
        return null;
    }

    public static void setSearchEngine(Context ctx, String name, String prefix) {
        sp(ctx).edit().putString(K_SEARCH_NAME, name).putString(K_SEARCH_PREFIX, prefix).apply();
    }

    // ---- kapcsolok ----

    public static boolean isPrivateDefault(Context ctx) {
        return sp(ctx).getBoolean(K_PRIVATE_DEFAULT, false);
    }

    public static void setPrivateDefault(Context ctx, boolean v) {
        sp(ctx).edit().putBoolean(K_PRIVATE_DEFAULT, v).apply();
    }

    public static boolean isDesktopMode(Context ctx) {
        return sp(ctx).getBoolean(K_DESKTOP, false);
    }

    public static void setDesktopMode(Context ctx, boolean v) {
        sp(ctx).edit().putBoolean(K_DESKTOP, v).apply();
    }

    /** Szovegmeret szazalekban (80..200, alap 100). */
    public static int getTextZoom(Context ctx) {
        int v = sp(ctx).getInt(K_TEXT_ZOOM, 100);
        if (v < 60 || v > 250) {
            v = 100;
        }
        return v;
    }

    public static void setTextZoom(Context ctx, int v) {
        if (v < 60) {
            v = 60;
        }
        if (v > 250) {
            v = 250;
        }
        sp(ctx).edit().putInt(K_TEXT_ZOOM, v).apply();
    }

    public static boolean isForceDark(Context ctx) {
        return sp(ctx).getBoolean(K_FORCE_DARK, false);
    }

    public static void setForceDark(Context ctx, boolean v) {
        sp(ctx).edit().putBoolean(K_FORCE_DARK, v).apply();
    }

    // ---- munkamenet (lapok) ----

    public static String getSession(Context ctx) {
        return sp(ctx).getString(K_SESSION, "");
    }

    public static void setSession(Context ctx, String json) {
        sp(ctx).edit().putString(K_SESSION, json == null ? "" : json).apply();
    }

    public static void clearSession(Context ctx) {
        sp(ctx).edit().remove(K_SESSION).apply();
    }

    // ---- letoltesek ----

    public static void addDownload(Context ctx, long id) {
        if (id < 0) {
            return;
        }
        JSONArray old = getDownloadIds(ctx);
        for (int i = 0; i < old.length(); i++) {
            if (old.optLong(i, -1) == id) {
                return;
            }
        }
        old.put(id);
        // legfeljebb 200 bejegyzes
        while (old.length() > 200) {
            old.remove(0);
        }
        sp(ctx).edit().putString(K_DOWNLOADS, old.toString()).apply();
    }

    public static JSONArray getDownloadIds(Context ctx) {
        String s = sp(ctx).getString(K_DOWNLOADS, "[]");
        try {
            return new JSONArray(s);
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    public static boolean hasDownload(Context ctx, long id) {
        JSONArray ids = getDownloadIds(ctx);
        for (int i = 0; i < ids.length(); i++) {
            if (ids.optLong(i, -1) == id) {
                return true;
            }
        }
        return false;
    }

    public static void removeDownload(Context ctx, long id) {
        JSONArray old = getDownloadIds(ctx);
        JSONArray out = new JSONArray();
        for (int i = 0; i < old.length(); i++) {
            long v = old.optLong(i, -1);
            if (v != id) {
                out.put(v);
            }
        }
        sp(ctx).edit().putString(K_DOWNLOADS, out.toString()).apply();
    }

    public static void clearDownloads(Context ctx) {
        sp(ctx).edit().remove(K_DOWNLOADS).apply();
    }

    // ---- automatikus frissites ----

    /** Inditaskor ellenorizze-e a GitHubon a legujabb verziot (alap: igen). */
    public static boolean isAutoUpdateEnabled(Context ctx) {
        return sp(ctx).getBoolean(K_AUTO_UPDATE, true);
    }

    public static void setAutoUpdateEnabled(Context ctx, boolean v) {
        sp(ctx).edit().putBoolean(K_AUTO_UPDATE, v).apply();
    }

    /** A "Kesobb" gombbal elhalasztott verzio tagje (pl. "v0.2.0") es ideje. */
    public static String getUpdateSkipTag(Context ctx) {
        return sp(ctx).getString(K_UPDATE_SKIP_TAG, "");
    }

    public static long getUpdateSkipTime(Context ctx) {
        return sp(ctx).getLong(K_UPDATE_SKIP_TIME, 0L);
    }

    public static void setUpdateSkipped(Context ctx, String tag) {
        sp(ctx).edit().putString(K_UPDATE_SKIP_TAG, tag == null ? "" : tag)
                .putLong(K_UPDATE_SKIP_TIME, System.currentTimeMillis()).apply();
    }

    public static void clearUpdateSkipped(Context ctx) {
        sp(ctx).edit().remove(K_UPDATE_SKIP_TAG).remove(K_UPDATE_SKIP_TIME).apply();
    }

    /** Az utolso automatikus frissitesellenorzes ideje (ezenyorzes). */
    public static long getUpdateLastCheck(Context ctx) {
        return sp(ctx).getLong(K_UPDATE_LAST_CHECK, 0L);
    }

    public static void setUpdateLastCheck(Context ctx, long time) {
        sp(ctx).edit().putLong(K_UPDATE_LAST_CHECK, time).apply();
    }
}
