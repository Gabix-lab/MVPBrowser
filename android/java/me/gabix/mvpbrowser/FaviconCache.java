package me.gabix.mvpbrowser;

import android.graphics.Bitmap;
import android.net.Uri;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Az oldalak faviconjanak gyorsitotara a munkamenet idejere: a bongeszo a
 * WebView-bol erkezo ikonokat host szerint ide teszi, az elozmenyek kepernyo
 * pedig innen veszi ki a sorok ikonjahoz.
 */
public final class FaviconCache {
    private static final int MAX = 120;

    private static final Map<String, Bitmap> CACHE =
            Collections.synchronizedMap(new LinkedHashMap<String, Bitmap>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Bitmap> eldest) {
                    return size() > MAX;
                }
            });

    private FaviconCache() {
    }

    /** Az URL hostja kisbetuvel (www. nelkul is megtalalhato), vagy null. */
    private static String hostOf(String url) {
        if (url == null) {
            return null;
        }
        try {
            String h = Uri.parse(url).getHost();
            if (h == null || h.isEmpty()) {
                return null;
            }
            h = h.toLowerCase(Locale.ROOT);
            return h.startsWith("www.") ? h.substring(4) : h;
        } catch (Exception e) {
            return null;
        }
    }

    public static void put(String url, Bitmap icon) {
        String host = hostOf(url);
        if (host == null || icon == null || icon.isRecycled()) {
            return;
        }
        CACHE.put(host, icon);
    }

    public static Bitmap get(String url) {
        String host = hostOf(url);
        if (host == null) {
            return null;
        }
        Bitmap b = CACHE.get(host);
        return (b != null && !b.isRecycled()) ? b : null;
    }
}
