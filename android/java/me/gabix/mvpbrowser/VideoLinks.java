package me.gabix.mvpbrowser;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Paint;
import android.net.Uri;
import android.os.Environment;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.URLUtil;
import android.webkit.WebSettings;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.List;

/**
 * Videolink-sav: az oldal &lt;video&gt; elemeihez tartozo linkeket (sajat src,
 * az elso &lt;source&gt; src-je, vagy a videot korbefogo &lt;a href&gt;) gyujti
 * ossze es a kepernyo tetejen koppinthatol es masolhato formaban jeleniti meg.
 *
 * A link kivalasztasa ugyanaz, mint a video kattintasanal (VIDEO_LINK_JS a
 * fonezetben, PICKER_JS az oldalpaneelen): elso a korbefogo &lt;a href&gt;, aztan
 * a video src-je, aztan az elso source src-je; csak http/https link szamit.
 */
final class VideoLinks {

    interface Actions {
        void open(String url);

        void copy(String url);

        void dismiss();
    }

    private static final int MAX_LINKS = 5;

    /**
     * A video linkeket osszegyujti es JSON tombkent (stringek) adja vissza.
     * Az evaluateJavascript ezt ismet JSON stringkent kodolja, ezert a collect
     * eredmenye maga egy JSON szoveg.
     */
    static final String COLLECT_JS = "(function(){"
            + "var out=[],seen={};"
            + "function add(u){"
            + "if(!u){return;}"
            + "try{u=new URL(u,document.baseURI).href;}catch(e){return;}"
            + "if(!/^https?:/i.test(u)){return;}"
            + "if(seen[u]){return;}seen[u]=1;out.push(u);}"
            + "var vs=document.querySelectorAll('video');"
            + "for(var i=0;i<vs.length&&out.length<" + MAX_LINKS + ";i++){"
            + "var v=vs[i],u='';"
            + "var a=v.closest?v.closest('a[href]'):null;"
            + "var ah=a?(a.getAttribute('href')||''):'';"
            + "if(a&&ah&&ah.charAt(0)!=='#'&&!/^javascript:/i.test(ah)){u=ah;}"
            + "if(!u){u=v.getAttribute('src')||'';}"
            + "if(!u){var s=v.querySelector('source[src]');if(s){u=s.getAttribute('src')||'';}}"
            + "add(u);}"
            + "return JSON.stringify(out);"
            + "})();";

    private VideoLinks() {
    }

    /** A COLLECT_JS altal adott JSON tombbol http/https linkek listaja (max 5). */
    static List<String> parse(String json) {
        List<String> out = new ArrayList<>();
        if (json == null || json.trim().isEmpty()) {
            return out;
        }
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length() && out.size() < MAX_LINKS; i++) {
                String u = arr.optString(i, "");
                if (u.startsWith("http://") || u.startsWith("https://") || u.startsWith("HTTP://")
                        || u.startsWith("HTTPS://")) {
                    if (!out.contains(u)) {
                        out.add(u);
                    }
                }
            }
        } catch (Exception e) {
            // hibas/ures eredmeny: nincs mit mutatni
        }
        return out;
    }

    static void hide(LinearLayout bar) {
        if (bar == null) {
            return;
        }
        bar.removeAllViews();
        bar.setVisibility(View.GONE);
    }

    /**
     * A savot feltolti a linkekkel. Minden sor: a link (koppintas = megnyitas,
     * hosszu nyomas = masolas), "Masolas" gomb, es az elso sorban a bezaro x.
     * Ha nincs link, a sav elrejtodik.
     */
    static void fill(final Activity a, final LinearLayout bar, final List<String> links,
                     int textColor, int linkColor, int pillBgRes, final Actions actions) {
        if (bar == null) {
            return;
        }
        bar.removeAllViews();
        if (links == null || links.isEmpty()) {
            bar.setVisibility(View.GONE);
            return;
        }
        bar.setVisibility(View.VISIBLE);
        final int padH = dp(a, 12);
        final int padV = dp(a, 6);
        for (int i = 0; i < links.size(); i++) {
            final String url = links.get(i);

            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            TextView link = new TextView(a);
            link.setText(url);
            link.setTextColor(linkColor);
            link.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            link.setSingleLine(true);
            link.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            link.setPaintFlags(link.getPaintFlags() | Paint.UNDERLINE_TEXT_FLAG);
            link.setGravity(Gravity.CENTER_VERTICAL);
            link.setPadding(dp(a, 4), padV, dp(a, 8), padV);
            link.setContentDescription(a.getString(R.string.video_link_open, url));
            link.setOnClickListener(v -> actions.open(url));
            link.setOnLongClickListener(v -> {
                actions.copy(url);
                return true;
            });
            row.addView(link, new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView copy = new TextView(a);
            copy.setText(R.string.video_link_copy);
            copy.setTextColor(textColor);
            copy.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            copy.setGravity(Gravity.CENTER);
            copy.setSingleLine(true);
            copy.setBackgroundResource(pillBgRes);
            copy.setPadding(padH, padV, padH, padV);
            copy.setMinHeight(dp(a, 36));
            copy.setContentDescription(a.getString(R.string.video_link_copy_cd, url));
            copy.setOnClickListener(v -> actions.copy(url));
            row.addView(copy, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            // rovid "Letoltes" gomb: koppintasra azonnal inditja a letoltest a Letoltesek mappaba
            TextView download = new TextView(a);
            download.setText(R.string.video_link_download);
            download.setTextColor(textColor);
            download.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            download.setGravity(Gravity.CENTER);
            download.setSingleLine(true);
            download.setBackgroundResource(pillBgRes);
            download.setPadding(padH, padV, padH, padV);
            download.setMinHeight(dp(a, 36));
            download.setContentDescription(a.getString(R.string.video_link_download_cd, url));
            download.setOnClickListener(v -> download(a, url));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            dlp.setMarginStart(dp(a, 6));
            row.addView(download, dlp);

            if (i == 0) {
                TextView close = new TextView(a);
                close.setText("\u00d7");
                close.setTextColor(textColor);
                close.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
                close.setGravity(Gravity.CENTER);
                close.setMinWidth(dp(a, 40));
                close.setMinHeight(dp(a, 40));
                close.setContentDescription(a.getString(R.string.video_link_close));
                TypedValue tv = new TypedValue();
                if (a.getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)) {
                    close.setBackgroundResource(tv.resourceId);
                }
                close.setOnClickListener(v -> {
                    hide(bar);
                    if (actions != null) {
                        actions.dismiss();
                    }
                });
                row.addView(close, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            }

            bar.addView(row);
        }
    }

    /**
     * A link azonnali letoltese a rendszer Letoltesek mappajaba (DownloadManager),
     * ugyanugy, ahogy a bongeszo a letoltesi linkeket kezeli: a lap suti-jevel es
     * User-Agent-jevel, ertesitessel.
     */
    @SuppressWarnings("deprecation")
    static void download(Activity a, String url) {
        if (a == null || url == null) {
            return;
        }
        final String lower = url.toLowerCase(java.util.Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            Toast.makeText(a, R.string.download_failed, Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            String fileName = URLUtil.guessFileName(url, null, null);
            if (fileName == null || fileName.trim().isEmpty()) {
                fileName = "video";
            }
            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
            try {
                String ua = WebSettings.getDefaultUserAgent(a);
                if (ua == null || ua.isEmpty()) {
                    ua = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";
                } else {
                    // ugyanaz a tisztitas, mint a bongeszo User-Agentjenel (a "; wv)" jelzes
                    // miatt egyes szerverek elutasithatjak a kérést)
                    ua = ua.replace("; wv)", ")").replace(" wv)", ")").replace("Version/4.0 ", "");
                }
                request.addRequestHeader("User-Agent", ua);
            } catch (Exception ignored) {
            }
            String cookie = CookieManager.getInstance().getCookie(url);
            if (cookie != null) {
                request.addRequestHeader("Cookie", cookie);
            }
            String mime = guessMime(fileName);
            if (mime != null) {
                request.setMimeType(mime);
            }
            // kep/video: sajat ertesites (koppintasra a sajat lejatszoban/nezegetoben nyilik),
            // egyeb fajl: a rendszer DownloadManager ertesitese
            boolean media = DownloadReceiver.isMediaDownload(fileName, mime);
            // media: a rendszer ertesitese csak letoltes kozben latszik (VISIBILITY_HIDDEN-et
            // a MIUI DownloadManager nem fogad el), befejezeskor a sajatunk jelenik meg
            request.setNotificationVisibility(media
                    ? DownloadManager.Request.VISIBILITY_VISIBLE
                    : DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName);
            DownloadManager dm = (DownloadManager) a.getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm == null) {
                Toast.makeText(a, R.string.download_failed, Toast.LENGTH_SHORT).show();
                return;
            }
            long downloadId = dm.enqueue(request);
            AppPrefs.addDownload(a, downloadId);
            DownloadBar.Host host = a instanceof DownloadBar.Host ? (DownloadBar.Host) a : null;
            LinearLayout bar = null;
            try {
                bar = a.findViewById(R.id.downloadBar);
            } catch (Exception ignored) {
            }
            boolean source = a instanceof SourceActivity;
            DownloadBar.show(a, bar, fileName,
                    a.getColor(source ? R.color.source_pick_active : R.color.accent),
                    a.getColor(source ? R.color.source_text : R.color.text_secondary),
                    source ? R.drawable.bg_link_pill : R.drawable.bg_url, host);
        } catch (Exception e) {
            Toast.makeText(a, R.string.download_failed, Toast.LENGTH_SHORT).show();
        }
    }

    private static String guessMime(String fileName) {
        String n = fileName.toLowerCase(java.util.Locale.ROOT);
        if (n.endsWith(".mp4") || n.endsWith(".m4v")) {
            return "video/mp4";
        }
        if (n.endsWith(".webm")) {
            return "video/webm";
        }
        if (n.endsWith(".mkv")) {
            return "video/x-matroska";
        }
        if (n.endsWith(".3gp")) {
            return "video/3gpp";
        }
        if (n.endsWith(".mov")) {
            return "video/quicktime";
        }
        if (n.endsWith(".mp3")) {
            return "audio/mpeg";
        }
        return null;
    }

    static void copyToClipboard(Activity a, String url) {
        if (a == null || url == null) {
            return;
        }
        try {
            ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("video link", url));
                Toast.makeText(a, R.string.link_copied, Toast.LENGTH_SHORT).show();
            }
        } catch (Exception e) {
            Toast.makeText(a, R.string.source_copy_failed, Toast.LENGTH_SHORT).show();
        }
    }

    private static int dp(Activity a, int value) {
        return Math.round(value * a.getResources().getDisplayMetrics().density);
    }
}
