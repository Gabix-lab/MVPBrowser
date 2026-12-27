package me.gabix.mvpbrowser;

import android.webkit.CookieManager;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Privat mod suti-kezelese.
 *
 * A WebView CookieManager-e nem tudja kulon a privat lapok sutijeit tarolni, ezert
 * a privat mod elindulásakor pillanatkepet keszitunk a mar meglevo sutikrol, es
 * a privat mod elhagyásakor az azota keletkezett uj sutiket lejarattal toroljuk.
 * Igy a bejelentkezesek es a korabbi sutik erintetlenek maradnak.
 *
 * A CookieManager.getAllCookies() csak API 21+ publikus metodusa (a fordito
 * android.jar-jaban nincs deklaralva), ezert megjelenitesi (reflection) uton erjuk el.
 */
final class PrivateCookies {
    private PrivateCookies() {
    }

    private static final class Entry {
        String name;
        String domain;
        String path;
        boolean secure;
        boolean httpOnly;
        String value;
    }

    private static List<?> getAllCookies() {
        try {
            CookieManager cm = CookieManager.getInstance();
            Method m = null;
            try {
                m = CookieManager.class.getMethod("getAllCookies");
            } catch (NoSuchMethodException e) {
                m = cm.getClass().getMethod("getAllCookies");
            }
            Object res = m.invoke(cm);
            if (res instanceof List) {
                return (List<?>) res;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Entry read(Object cookie) {
        try {
            Entry e = new Entry();
            e.name = String.valueOf(cookie.getClass().getMethod("getName").invoke(cookie));
            Object d = cookie.getClass().getMethod("getDomain").invoke(cookie);
            e.domain = d == null ? "" : String.valueOf(d);
            Object p = cookie.getClass().getMethod("getPath").invoke(cookie);
            e.path = p == null ? "/" : String.valueOf(p);
            Object s = cookie.getClass().getMethod("isSecure").invoke(cookie);
            e.secure = Boolean.TRUE.equals(s);
            Object h = cookie.getClass().getMethod("isHttpOnly").invoke(cookie);
            e.httpOnly = Boolean.TRUE.equals(h);
            Object v = cookie.getClass().getMethod("getValue").invoke(cookie);
            e.value = v == null ? "" : String.valueOf(v);
            return e;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String key(Entry e) {
        return e.name + "|" + e.domain + "|" + e.path;
    }

    /** Pillanatkep a jelenlegi sutikrol (a privat mod elott). */
    static Set<String> snapshot() {
        Set<String> out = new HashSet<>();
        List<?> list = getAllCookies();
        if (list == null) {
            return out;
        }
        for (Object c : list) {
            Entry e = read(c);
            if (e != null) {
                out.add(key(e));
            }
        }
        return out;
    }

    /**
     * A pillanatkep ota keletkezett uj sutik torlese (Max-Age=0); a pillanatkepben
     * mar szereplo sutik erintetlenek maradnak. Visszaadja a torolt sutik szamat.
     */
    static int purgeNew(Set<String> before) {
        if (before == null) {
            return 0;
        }
        List<?> list = getAllCookies();
        if (list == null) {
            return 0;
        }
        int removed = 0;
        try {
            CookieManager cm = CookieManager.getInstance();
            for (Object c : list) {
                Entry e = read(c);
                if (e == null || before.contains(key(e))) {
                    continue;
                }
                String domain = e.domain.startsWith(".") ? e.domain.substring(1) : e.domain;
                if (domain.isEmpty() || e.name.isEmpty()) {
                    continue;
                }
                String url = (e.secure ? "https://" : "http://") + domain + (e.path.startsWith("/") ? e.path : "/" + e.path);
                StringBuilder sb = new StringBuilder();
                sb.append(e.name).append("=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=")
                        .append(e.path.startsWith("/") ? e.path : "/" + e.path);
                if (!e.domain.isEmpty()) {
                    sb.append("; Domain=").append(e.domain);
                }
                if (e.secure) {
                    sb.append("; Secure");
                }
                if (e.httpOnly) {
                    sb.append("; HttpOnly");
                }
                try {
                    cm.setCookie(url, sb.toString());
                    removed++;
                } catch (Throwable ignored) {
                }
            }
            cm.flush();
        } catch (Throwable ignored) {
        }
        return removed;
    }
}
