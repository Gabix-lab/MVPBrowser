package me.gabix.mvpbrowser;

import android.app.Activity;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;
import android.webkit.CookieManager;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * Olvasomod: az aktualis oldal tartalmat ujra letolti (a lap sutijevel), kinyeri
 * a cikk szoveget (article vagy a leghosszabb bekezdesek), es tiszta, nagybetus
 * szovegkent jeleniti meg. A betumeret az A- / A+ gombokkal allithato.
 *
 * Egyszerusitett, szoveg-alapu olvasomod: kepeket, tablazatokat nem jelenit meg.
 */
public class ReaderActivity extends Activity {
    public static final String EXTRA_URL = "reader_url";

    private TextView headline;
    private TextView meta;
    private TextView body;
    private TextView status;
    private TextView retry;
    private ScrollView scroll;
    private View statusBox;

    private String url;
    private float fontSizeSp = 18f;
    private int loadToken = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_reader);

        headline = findViewById(R.id.readerHeadline);
        meta = findViewById(R.id.readerMeta);
        body = findViewById(R.id.readerBody);
        status = findViewById(R.id.readerStatus);
        retry = findViewById(R.id.btnReaderRetry);
        scroll = findViewById(R.id.readerScroll);
        statusBox = findViewById(R.id.readerStatusBox);

        findViewById(R.id.btnReaderClose).setOnClickListener(v -> finish());
        findViewById(R.id.btnReaderMinus).setOnClickListener(v -> setFontSize(fontSizeSp - 1.5f));
        findViewById(R.id.btnReaderPlus).setOnClickListener(v -> setFontSize(fontSizeSp + 1.5f));
        retry.setOnClickListener(v -> load());

        url = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_URL);
        TextView header = findViewById(R.id.readerHeader);
        String host = url == null ? null : android.net.Uri.parse(url).getHost();
        if (host != null && !host.isEmpty()) {
            header.setText(host.startsWith("www.") ? host.substring(4) : host);
        }
        if (TextUtils.isEmpty(url) || (!url.startsWith("http://") && !url.startsWith("https://"))) {
            showError(getString(R.string.reader_no_text), false);
            return;
        }
        load();
    }

    private void setFontSize(float sp) {
        if (sp < 12f) {
            sp = 12f;
        }
        if (sp > 32f) {
            sp = 32f;
        }
        fontSizeSp = sp;
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSizeSp);
    }

    private void showError(String message, boolean canRetry) {
        scroll.setVisibility(View.INVISIBLE);
        statusBox.setVisibility(View.VISIBLE);
        status.setText(message);
        retry.setVisibility(canRetry ? View.VISIBLE : View.GONE);
    }

    private void load() {
        final int myToken = ++loadToken;
        scroll.setVisibility(View.INVISIBLE);
        statusBox.setVisibility(View.VISIBLE);
        retry.setVisibility(View.GONE);
        status.setText(R.string.reader_loading);

        final String cookie = CookieManager.getInstance().getCookie(url);
        new Thread(() -> {
            try {
                final Page page = fetch(url, cookie);
                final Article article = extract(page.html, page.finalUrl);
                final String text = article.text == null ? "" : article.text.trim();
                runOnUiThread(() -> {
                    if (myToken != loadToken || isFinishing() || isDestroyed()) {
                        return;
                    }
                    if (text.isEmpty()) {
                        showError(getString(R.string.reader_no_text), true);
                    } else {
                        bind(article);
                    }
                });
            } catch (Throwable t) {
                runOnUiThread(() -> {
                    if (myToken != loadToken || isFinishing() || isDestroyed()) {
                        return;
                    }
                    showError(getString(R.string.reader_failed), true);
                });
            }
        }, "reader-load").start();
    }

    private void bind(Article a) {
        headline.setText(a.title == null || a.title.isEmpty() ? a.finalUrl : a.title);
        String host = android.net.Uri.parse(a.finalUrl).getHost();
        if (host == null) {
            host = "";
        }
        meta.setText(getString(R.string.reader_by, host, a.finalUrl));
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSizeSp);
        body.setText(a.text);
        statusBox.setVisibility(View.GONE);
        scroll.setVisibility(View.VISIBLE);
        scroll.scrollTo(0, 0);
    }

    // ------------------------------------------------------------------ letoltes

    private static final class Page {
        String html;
        String finalUrl;
    }

    private static Page fetch(String start, String cookie) throws Exception {
        URL cur = new URL(start);
        HttpURLConnection conn = null;
        for (int hop = 0; hop < 6; hop++) {
            conn = (HttpURLConnection) cur.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(25000);
            conn.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android 11; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36");
            conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
            conn.setRequestProperty("Accept-Language", "hu-HU,hu;q=0.9,en;q=0.8");
            conn.setRequestProperty("Accept-Encoding", "gzip");
            if (cookie != null && !cookie.isEmpty()) {
                conn.setRequestProperty("Cookie", cookie);
            }
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                conn = null;
                if (loc == null || loc.isEmpty()) {
                    throw new IOException("hianyzo atiranyitas");
                }
                cur = new URL(cur, loc);
                continue;
            }
            if (code != 200) {
                if (conn != null) {
                    conn.disconnect();
                }
                throw new IOException("HTTP " + code);
            }
            String enc = conn.getContentEncoding();
            String ct = conn.getContentType();
            InputStream raw = conn.getInputStream();
            InputStream in = (enc != null && enc.toLowerCase(Locale.ROOT).contains("gzip"))
                    ? new GZIPInputStream(raw) : raw;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            int total = 0;
            try {
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > 3_000_000) {
                        break;
                    }
                    bos.write(buf, 0, n);
                }
            } finally {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
                conn.disconnect();
            }
            byte[] data = bos.toByteArray();
            Charset cs = StandardCharsets.UTF_8;
            try {
                cs = Charset.forName(charsetOf(ct, data));
            } catch (Exception ignored) {
            }
            Page p = new Page();
            p.html = new String(data, cs);
            p.finalUrl = cur.toString();
            return p;
        }
        throw new IOException("tul sok atiranyitas");
    }

    private static String charsetOf(String contentType, byte[] data) {
        if (contentType != null) {
            String low = contentType.toLowerCase(Locale.ROOT);
            int i = low.indexOf("charset=");
            if (i >= 0) {
                String v = low.substring(i + 8).trim();
                int end = 0;
                while (end < v.length()) {
                    char c = v.charAt(end);
                    if (c == ';' || c == ' ' || c == '"' || c == '\'') {
                        break;
                    }
                    end++;
                }
                if (end > 0) {
                    return v.substring(0, end);
                }
            }
        }
        int scan = Math.min(data.length, 4096);
        String head = new String(data, 0, scan, StandardCharsets.ISO_8859_1);
        Matcher m = Pattern.compile("(?i)charset\\s*=\\s*[\"']?([a-zA-Z0-9_\\-]+)").matcher(head);
        if (m.find()) {
            return m.group(1);
        }
        return "UTF-8";
    }

    // ------------------------------------------------------------------ kinyeres

    private static final class Article {
        String title;
        String text;
        String finalUrl;
    }

    private static String firstGroup(String html, String regex) {
        Matcher m = Pattern.compile(regex).matcher(html);
        if (m.find()) {
            String g = m.group(1);
            return g == null ? "" : g;
        }
        return "";
    }

    private Article extract(String html, String finalUrl) {
        Article a = new Article();
        a.finalUrl = finalUrl;
        String h = html == null ? "" : html;

        // Cim: og:title, majd h1, vegul <title>
        String title = firstGroup(h, "(?is)<meta[^>]+property\\s*=\\s*[\"']og:title[\"'][^>]+content\\s*=\\s*[\"']([^\"']+)[\"']");
        if (title.isEmpty()) {
            title = firstGroup(h, "(?is)<meta[^>]+content\\s*=\\s*[\"']([^\"']+)[\"'][^>]+property\\s*=\\s*[\"']og:title[\"']");
        }
        if (title.isEmpty()) {
            title = stripTags(firstGroup(h, "(?is)<h1\\b[^>]*>(.*?)</h1\\s*>"));
        }
        if (title.isEmpty()) {
            title = stripTags(firstGroup(h, "(?is)<title[^>]*>(.*?)</title\\s*>"));
        }
        a.title = collapse(decodeEntities(title));

        // Zaj eltavolitasa
        String clean = h.replaceAll("(?s)<!--.*?-->", " ");
        String junk = "script|style|noscript|svg|iframe|form|nav|header|footer|aside|template|button|select|textarea|canvas|dialog";
        clean = clean.replaceAll("(?is)<(" + junk + ")\\b[^>]*>.*?</\\1\\s*>", " ");
        clean = clean.replaceAll("(?is)<(" + junk + ")\\b[^>]*/>", " ");

        // Cikk-tartalom: <article>, kulonben a hosszu bekezdesek, kulonben a body
        String fragment = null;
        Matcher am = Pattern.compile("(?is)<article\\b[^>]*>(.*?)</article\\s*>").matcher(clean);
        int bestLen = 0;
        String best = null;
        while (am.find()) {
            String inner = am.group(1);
            int len = plainText(inner).length();
            if (len > bestLen) {
                bestLen = len;
                best = inner;
            }
        }
        if (best != null && bestLen >= 400) {
            fragment = best;
        }
        if (fragment == null) {
            Matcher pm = Pattern.compile("(?is)<p\\b[^>]*>(.*?)</p\\s*>").matcher(clean);
            StringBuilder sb = new StringBuilder();
            int kept = 0;
            int keptLen = 0;
            while (pm.find()) {
                String inner = pm.group(1);
                int len = plainText(inner).trim().length();
                if (len >= 60) {
                    sb.append("<p>").append(inner).append("</p>\n");
                    kept++;
                    keptLen += len;
                }
            }
            if (kept >= 2 || (kept == 1 && keptLen >= 280)) {
                fragment = sb.toString();
            }
        }
        if (fragment == null) {
            String b = firstGroup(clean, "(?is)<body\\b[^>]*>(.*?)</body\\s*>");
            fragment = b.isEmpty() ? clean : b;
        }
        String text = normalize(htmlToText(fragment));
        if (text.length() > 120000) {
            text = text.substring(0, 120000) + "…";
        }
        a.text = text;
        return a;
    }

    private static String htmlToText(String frag) {
        String s = frag;
        s = s.replaceAll("(?is)<(script|style|noscript)\\b[^>]*>.*?</\\1\\s*>", " ");
        s = s.replaceAll("(?i)<br\\s*/?>", "\n");
        s = s.replaceAll("(?i)</(p|div|h[1-6]|li|blockquote|tr|section|article|ul|ol|table|pre|figure|figcaption)\\s*>", "\n\n");
        s = s.replaceAll("(?i)<li\\b[^>]*>", "\n• ");
        s = s.replaceAll("(?i)</t[dh]\\s*>", "  ");
        s = s.replaceAll("(?s)<[^>]+>", "");
        return decodeEntities(s);
    }

    private static String stripTags(String frag) {
        return decodeEntities(frag.replaceAll("(?s)<[^>]+>", " "));
    }

    private static String plainText(String frag) {
        return collapse(decodeEntities(frag.replaceAll("(?s)<[^>]+>", " ")));
    }

    private static String collapse(String s) {
        return s.replace('\u00a0', ' ').replaceAll("\\s+", " ").trim();
    }

    private static String normalize(String s) {
        s = s.replace('\u00a0', ' ').replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = s.split("\n", -1);
        StringBuilder out = new StringBuilder();
        int blanks = 0;
        for (String line : lines) {
            String l = line.replaceAll("[ \\t\\f\\u000B]+", " ").trim();
            if (l.isEmpty() || l.equals("•")) {
                blanks++;
                if (blanks <= 1 && out.length() > 0) {
                    out.append('\n');
                }
                continue;
            }
            blanks = 0;
            if (out.length() > 0 && out.charAt(out.length() - 1) != '\n') {
                out.append('\n');
            }
            out.append(l).append('\n');
        }
        return out.toString().trim();
    }

    private static String decodeEntities(String s) {
        if (s.indexOf('&') < 0) {
            return s;
        }
        String out = s;
        // szamrendszeru entitasok (&#123; es &#x1F600;)
        Matcher m = Pattern.compile("&#(x?)([0-9a-fA-F]+);").matcher(out);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String rep;
            try {
                int cp = m.group(1).isEmpty() ? Integer.parseInt(m.group(2)) : Integer.parseInt(m.group(2), 16);
                if (cp <= 0 || cp > 0x10FFFF) {
                    cp = ' ';
                }
                rep = new String(Character.toChars(cp));
            } catch (Exception e) {
                rep = " ";
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(rep));
        }
        m.appendTail(sb);
        out = sb.toString();

        // gyakori neves entitasok (az &amp; legyen az utolso)
        String[][] named = {
                {"&nbsp;", " "}, {"&shy;", ""}, {"&zwnj;", ""}, {"&zwj;", ""},
                {"&ensp;", " "}, {"&emsp;", " "}, {"&thinsp;", " "},
                {"&lt;", "<"}, {"&gt;", ">"}, {"&quot;", "\""}, {"&apos;", "'"},
                {"&bdquo;", "\u201E"}, {"&rdquo;", "\u201D"}, {"&ldquo;", "\u201C"},
                {"&lsquo;", "\u2018"}, {"&rsquo;", "\u2019"},
                {"&ndash;", "\u2013"}, {"&mdash;", "\u2014"}, {"&hellip;", "\u2026"},
                {"&laquo;", "\u00AB"}, {"&raquo;", "\u00BB"},
                {"&aacute;", "\u00E1"}, {"&eacute;", "\u00E9"}, {"&iacute;", "\u00ED"},
                {"&oacute;", "\u00F3"}, {"&ouml;", "\u00F6"}, {"&uacute;", "\u00FA"},
                {"&uuml;", "\u00FC"}, {"&odblac;", "\u0151"}, {"&udblac;", "\u0171"},
                {"&Aacute;", "\u00C1"}, {"&Eacute;", "\u00C9"}, {"&Iacute;", "\u00CD"},
                {"&Oacute;", "\u00D3"}, {"&Ouml;", "\u00D6"}, {"&Uacute;", "\u00DA"},
                {"&Uuml;", "\u00DC"}, {"&Odblac;", "\u0150"}, {"&Udblac;", "\u0170"},
                {"&auml;", "\u00E4"}, {"&ouml;", "\u00F6"}, {"&szlig;", "\u00DF"},
                {"&ccedil;", "\u00E7"}, {"&ntilde;", "\u00F1"},
                {"&copy;", "\u00A9"}, {"&reg;", "\u00AE"}, {"&trade;", "\u2122"},
                {"&euro;", "\u20AC"}, {"&pound;", "\u00A3"}, {"&deg;", "\u00B0"},
                {"&middot;", "\u00B7"}, {"&bull;", "\u2022"}, {"&sect;", "\u00A7"},
                {"&times;", "\u00D7"}, {"&divide;", "\u00F7"},
                {"&frac12;", "\u00BD"}, {"&frac14;", "\u00BC"}, {"&frac34;", "\u00BE"}
        };
        for (String[] e : named) {
            if (out.contains(e[0])) {
                out = out.replace(e[0], e[1]);
            }
        }
        if (out.contains("&amp;")) {
            out = out.replace("&amp;", "&");
        }
        return out;
    }
}
