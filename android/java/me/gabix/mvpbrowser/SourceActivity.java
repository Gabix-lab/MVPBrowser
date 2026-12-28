package me.gabix.mvpbrowser;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;

/**
 * "Oldal forrasa" kepernyo osztott nezetben: az oldal (felul / allitasban balra)
 * es a forras (alul / fekvoben jobbra).
 *
 * - A forras HTML-jet a Rust mag generalja (sorszamozas, szinezes, osszehajthato
 *   elemek, kattintasos kijeloles; NativeCore.nativeFormatSource).
 * - A "Kijeloles az oldalon" gomb bekapcsolva az oldal-nezeten koppintva a
 *   megkoppintott elem a forrasban kijelolodik (a rejto osszehajtott reszek
 *   kinyilnak, es a forras-nezet odagordul az elemhez; nincs kulon informacios ablak).
 */
public class SourceActivity extends Activity implements DownloadBar.Host {

    public static final String EXTRA_FILE = "file";
    public static final String EXTRA_URL = "url";
    /** A mar betoltott oldal DOM-jenek pillanatkepe (a fonezetbol), ujrakeres nelkul. */
    public static final String EXTRA_PAGE_FILE = "pagefile";

    /** A megkoppintott elem sorszamat adja at a forras-nezetnek (csak ezt teszi). */
    private static final class PickerBridge {
        private final SourceActivity activity;

        PickerBridge(SourceActivity activity) {
            this.activity = activity;
        }

        @JavascriptInterface
        public void onPick(final int index) {
            activity.runOnUiThread(() -> activity.highlightInSource(index));
        }

        /** Az oldalpaneelen (kijelolo mod kikapcsolt allapotaban) megkoppintott video linkjenek megnyitasa. */
        @JavascriptInterface
        public void openLink(final String url) {
            activity.runOnUiThread(() -> activity.openInBrowser(url));
        }
    }

    /**
     * Az oldal-nezetbe befecskendezett script: bekapcsolt kijelolo modban a
     * koppintast elkapi, az elemet keretjelzi, es az indexet (a dokumentum
     * elemei kozott elfoglalt helye) atadja a MvpPicker hidnak.
     */
    private static final String PICKER_JS = ""
            + "(function(){"
            + "if(window.__mvpPickerInstalled){return;}"
            + "window.__mvpPickerInstalled=true;"
            + "var on=false,last=null,lastOutline='',lastOffset='';"
            + "function clearLast(){if(last){try{last.style.outline=lastOutline;last.style.outlineOffset=lastOffset;}catch(e){}last=null;}}"
            + "window.__mvpPickOn=function(){on=true;};"
            + "window.__mvpPickOff=function(){on=false;clearLast();};"
            + "document.addEventListener('click',function(ev){"
            + "if(!on){return;}"
            + "ev.preventDefault();ev.stopImmediatePropagation();ev.stopPropagation();"
            + "var el=ev.target;if(!el||el.nodeType!==1){return;}"
            + "clearLast();last=el;lastOutline=el.style.outline||'';lastOffset=el.style.outlineOffset||'';"
            + "el.style.outline='2px solid #8ab4f8';el.style.outlineOffset='1px';"
            // Az elem sorszama a dokumentum elemei kozott, a beszurt CSP-meta
            // (data-mvp-inj) kihagyasaval: a forras ugyanebbol a HTML-bol keszult,
            // ahol ez a meta nincs benne.
            + "var all=document.querySelectorAll('*');var idx=-1;var n=0;"
            + "for(var i=0;i<all.length;i++){var q=all[i];"
            + "if(q.hasAttribute&&q.hasAttribute('data-mvp-inj')){continue;}"
            + "if(q===el){idx=n;break;}n++;}"
            + "if(idx>=0&&window.MvpPicker){try{MvpPicker.onPick(idx);}catch(e){}}"
            + "},true);"
            // Kijelolo mod kikapcsolt allapotaban: a <video> elemek kattinthatok,
            // ugyanaz a link-kivalasztas, mint a fonezetben (korbefogo <a href>,
            // sajat src, elso <source src>; csak http/https).
            + "document.addEventListener('click',function(ev){"
            + "if(on||ev.defaultPrevented){return;}"
            + "var t=ev.target;"
            + "while(t&&t.nodeType===1&&t.tagName!=='VIDEO'){t=t.parentNode;}"
            + "if(!t||t.nodeType!==1){return;}"
            + "if(t.hasAttribute('onclick')){return;}"
            + "if(t.controls&&!t.error&&t.networkState!==3){return;}"
            + "var u='';"
            + "var a=t.closest?t.closest('a[href]'):null;"
            + "var ah=a?(a.getAttribute('href')||''):'';"
            + "if(a&&ah&&ah.charAt(0)!=='#'&&!/^javascript:/i.test(ah)){u=ah;}"
            + "if(!u){u=t.getAttribute('src')||'';}"
            + "if(!u){var s=t.querySelector('source[src]');if(s){u=s.getAttribute('src')||'';}}"
            + "if(!u){return;}"
            + "try{u=new URL(u,document.baseURI).href;}catch(e){return;}"
            + "if(!/^https?:/i.test(u)){return;}"
            + "ev.preventDefault();ev.stopPropagation();"
            + "if(window.MvpPicker){try{MvpPicker.openLink(u);}catch(e){}}"
            + "},true);"
            + "})();";

    /** Amig a mag hatterszalagon elkesziti a szinezett forrast, ez a jelzo oldal latszik. */
    private static final String LOADING_HTML = "<!DOCTYPE html><html><head><meta charset='utf-8'>"
            + "<meta name='viewport' content='width=device-width, initial-scale=1'>"
            + "<style>body{margin:0;background:#0f1012;color:#9aa0a6;font:13px system-ui,sans-serif;"
            + "padding:28px 16px;text-align:center}</style></head>"
            + "<body>A forrás előkészítése…</body></html>";

    /** Ennyi kesleltetessel toltodik be az oldal-nezet, hogy a forras elobb jelenjen meg. */
    private static final long PAGE_LOAD_DELAY_MS = 350;

    private volatile String rawSource = "";
    private String pageUrl = "";
    private String pageFilePath = null;

    private LinearLayout split;
    private View divider;
    private WebView pageWebView;
    private WebView sourceWebView;
    private ImageButton btnPick;
    private TextView sourceTitle;
    // videolink-sav a kepernyo tetejen (az oldal <video> elemeihez tartozo linkek)
    private LinearLayout videoBar;

    // kereses a forrasban
    private ImageButton btnFind;
    private View findBar;
    private EditText findInput;
    private TextView findCount;

    private boolean pickActive = false;
    private boolean pageLoaded = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_source);

        split = findViewById(R.id.split);
        divider = findViewById(R.id.divider);
        pageWebView = findViewById(R.id.pageWebView);
        sourceWebView = findViewById(R.id.sourceWebView);
        sourceTitle = findViewById(R.id.sourceTitle);
        videoBar = findViewById(R.id.videoBar);
        ImageButton btnClose = findViewById(R.id.btnSourceClose);
        ImageButton btnCopy = findViewById(R.id.btnSourceCopy);
        btnPick = findViewById(R.id.btnSourcePick);
        btnFind = findViewById(R.id.btnSourceFind);
        findBar = findViewById(R.id.findBar);
        findInput = findViewById(R.id.findInput);
        findCount = findViewById(R.id.findCount);
        ImageButton findPrev = findViewById(R.id.findPrev);
        ImageButton findNext = findViewById(R.id.findNext);
        ImageButton findClose = findViewById(R.id.findClose);

        Intent intent = getIntent();
        String path = intent == null ? null : intent.getStringExtra(EXTRA_FILE);
        String url = intent == null ? null : intent.getStringExtra(EXTRA_URL);
        pageUrl = url == null ? "" : url;
        pageFilePath = intent == null ? null : intent.getStringExtra(EXTRA_PAGE_FILE);

        setupSourceWebView();
        loadSourceAsync(path, pageUrl);
        setupPageWebView();

        btnClose.setOnClickListener(v -> finish());
        btnCopy.setOnClickListener(v -> copyToClipboard());
        btnPick.setOnClickListener(v -> togglePick());

        btnFind.setOnClickListener(v -> toggleFind());
        findClose.setOnClickListener(v -> closeFind());
        findPrev.setOnClickListener(v -> stepSearch(-1));
        findNext.setOnClickListener(v -> stepSearch(1));
        findInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (findBar.getVisibility() == View.VISIBLE) {
                    runFind(s == null ? "" : s.toString());
                }
            }
        });
        // a billentyuzet "Kereses" gombja: kovetkezo talalat
        findInput.setOnEditorActionListener((v, actionId, event) -> {
            boolean enter = event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN;
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE
                    || actionId == EditorInfo.IME_ACTION_GO || enter) {
                stepSearch(1);
                return true;
            }
            return false;
        });

        applyOrientation(getResources().getConfiguration().orientation);
        updatePickUi();
    }

    // ---------------------------------------------------------------- nezetek

    private void setupSourceWebView() {
        WebSettings s = sourceWebView.getSettings();
        // A forrasnezet sajat, helyben generalt oldal: a HTML forras escape-elt
        // szovegkent jelenik meg, nincs kulso eroforras. A script a
        // kattintasos kijelolest, az osszehajtast es az odagorditest kezeli.
        s.setJavaScriptEnabled(true);
        s.setAllowFileAccess(false);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        sourceWebView.setBackgroundColor(getColor(R.color.source_bg));
        sourceWebView.setWebViewClient(new WebViewClient());
        sourceWebView.loadDataWithBaseURL(null, LOADING_HTML, "text/html", "utf-8", null);
    }

    /**
     * A nyers forras beolvasasa es a megjelenitheto, szinezett HTML
     * elkeszitese (Rust mag) hatterszalagon tortenik: a nagy oldalak (pl.
     * Google) forrasanak feldolgozasa igy nem akasztja meg a feluletet.
     * Amikor kesz, a forras-nezet a fo szalon kapja meg a generalt oldalt.
     */
    private void loadSourceAsync(final String path, final String url) {
        new Thread(() -> {
            final String raw = readFile(path);
            rawSource = raw;
            if (path != null) {
                //noinspection ResultOfMethodCallIgnored
                new File(path).delete();
            }
            final String formatted = NativeCore.nativeFormatSource(raw, url);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || sourceWebView == null) {
                    return;
                }
                // A generalt oldal mar kis, legfeljebb 100 karakteres sorokbol
                // all (a hosszu, minimalizalt sorokat a mag vagja szet), igy a
                // WebView gyorsan es siman kirajzolja.
                sourceWebView.loadDataWithBaseURL(null, formatted, "text/html", "utf-8", null);
                // ha a keresosav nyitva volt, az uj forrasban ujra keressuk a szoveget
                if (findBar.getVisibility() == View.VISIBLE && findInput.length() > 0) {
                    sourceWebView.postDelayed(() -> {
                        if (sourceWebView != null && findBar.getVisibility() == View.VISIBLE) {
                            runFind(findInput.getText().toString());
                        }
                    }, 350);
                }
            });
        }, "mvp-source-format").start();
    }

    private void setupPageWebView() {
        WebSettings s = pageWebView.getSettings();
        // A script be van kapcsolva (kell a kijelolo figyelohez es a MvpPicker hidhoz),
        // de a pillanatkep HTML-je CSP-vel tiltja az oldal sajat scriptjeit: azok nem
        // futnak ujra, nem inditanak ujabb kereseket es nem valtoztatjak meg a DOM-ot.
        // (A betoltes utani kapcsolgatas renderer-ujraindulast okozna, amitol a
        // MvpPicker hid elveszne.)
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setSafeBrowsingEnabled(true);
        s.setAllowFileAccess(false);
        s.setSupportMultipleWindows(false);
        // A mar betoltott oldal kepeit, stilusait a gyorsitotarbol hasznaljuk,
        // uj adatforgalmat ne generaljunk.
        s.setCacheMode(WebSettings.LOAD_CACHE_ELSE_NETWORK);
        // Ugyanaz a tiszta User-Agent, mint a fonezetben, hogy a gyorsitotar
        // bejegyzesei illeszkedjenek (kulonben ujra letoltene az eroforrasokat).
        s.setUserAgentString(cleanUserAgent(s.getUserAgentString()));

        // A sutikhez nem nyulunk: a CookieManager az egesz alkalmazasra kozos,
        // a fonezet bejelentkezese ezen mulik.

        pageWebView.setBackgroundColor(getColor(R.color.window_bg));
        pageWebView.addJavascriptInterface(new PickerBridge(this), "MvpPicker");
        pageWebView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                // Az oldal-nezet az eredeti oldalt mutatja: link/redirect ne navigaljon el,
                // kulonben a forras es az oldal nem ugyanazt mutatna.
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                pageLoaded = true;
                view.evaluateJavascript(PICKER_JS, null);
                if (pickActive) {
                    view.evaluateJavascript("window.__mvpPickOn&&window.__mvpPickOn()", null);
                }
                // a pillanatkep <video> elemeihez tartozo linkek a kepernyo tetejere
                view.evaluateJavascript(VideoLinks.COLLECT_JS, value -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    showVideoBar(VideoLinks.parse(unquoteJsString(value)));
                });
            }
        });

        if (!pageUrl.isEmpty() && pageFilePath != null) {
            // Kicsit kesobb toltjuk be az oldalt: igy a forras elobb jelenik meg,
            // es nem egyszerre terheli a keszuleket ket nagy WebView betoltese.
            final String baseUrl = pageUrl;
            final String snapshotPath = pageFilePath;
            pageWebView.postDelayed(() -> new Thread(() -> {
                // A fonezetben mar betoltott oldal DOM-jenek pillanatkepe: nincs uj
                // kereses, nincs uj session, a tartalom ugyanaz, mint a fonezetben.
                final String html = readFile(snapshotPath);
                if (snapshotPath != null) {
                    //noinspection ResultOfMethodCallIgnored
                    new File(snapshotPath).delete();
                }
                runOnUiThread(() -> {
                    if (pageWebView != null && !isFinishing() && !isDestroyed()) {
                        VideoLinks.hide(videoBar);
                        pageWebView.loadDataWithBaseURL(baseUrl, injectScriptBlockCsp(html), "text/html", "utf-8", null);
                    }
                });
            }, "mvp-page-snapshot").start(), PAGE_LOAD_DELAY_MS);
        }
    }

    /**
     * A pillanatkep HTML-jebe a <head> eleje koze beszur egy CSP metat, ami az
     * oldal sajat scriptjeit (inline es kulso script egyarant) letiltja: a
     * pillanatkep nem futtatja ujra az oldal programjait. A metat data-mvp-inj
     * jelzi, hogy a kijelolo az elemsorszamolasnal kihagyja (a forrasban nem
     * szerepel).
     */
    private static String injectScriptBlockCsp(String html) {
        if (html == null || html.isEmpty()) {
            return html;
        }
        final String meta = "<meta http-equiv=\"Content-Security-Policy\" content=\"script-src 'none'; object-src 'none'\" data-mvp-inj=\"1\">";
        // az elso <head ...> tag vege utan szurjuk be
        int i = indexOfIgnoreCase(html, "<head", 0);
        if (i >= 0) {
            int gt = html.indexOf('>', i);
            if (gt > 0) {
                return html.substring(0, gt + 1) + meta + html.substring(gt + 1);
            }
        }
        // ritka eset: nincs <head>; az <html ...> tag utan, vagy a dokumentum elejere
        int h = indexOfIgnoreCase(html, "<html", 0);
        if (h >= 0) {
            int gt = html.indexOf('>', h);
            if (gt > 0) {
                return html.substring(0, gt + 1) + meta + html.substring(gt + 1);
            }
        }
        return meta + html;
    }

    private static int indexOfIgnoreCase(String s, String needle, int from) {
        int n = needle.length();
        for (int i = Math.max(0, from); i + n <= s.length(); i++) {
            if (s.regionMatches(true, i, needle, 0, n)) {
                return i;
            }
        }
        return -1;
    }

    /** A WebView alap User-Agent-jebol kiveszi a beagyazott WebView-ra utalo jelzeseket. */
    private static String cleanUserAgent(String ua) {
        if (ua == null || ua.isEmpty()) {
            return "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";
        }
        return ua.replace("; wv)", ")").replace(" wv)", ")").replace("Version/4.0 ", "");
    }

    /** Allitasban egymas alatt (oldal felul, forras alul), fekvoben egymas mellett. */
    private void applyOrientation(int orientation) {
        boolean landscape = orientation == Configuration.ORIENTATION_LANDSCAPE;
        split.setOrientation(landscape ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        int bar = Math.max(1, dp(1));
        LinearLayout.LayoutParams pageLp;
        LinearLayout.LayoutParams sourceLp;
        LinearLayout.LayoutParams dividerLp;
        if (landscape) {
            pageLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
            sourceLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
            dividerLp = new LinearLayout.LayoutParams(bar, LinearLayout.LayoutParams.MATCH_PARENT);
        } else {
            pageLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
            sourceLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
            dividerLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, bar);
        }
        pageWebView.setLayoutParams(pageLp);
        sourceWebView.setLayoutParams(sourceLp);
        divider.setLayoutParams(dividerLp);
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyOrientation(newConfig.orientation);
    }

    // ---------------------------------------------------------------- kijelolo mod

    private void togglePick() {
        if (pageUrl.isEmpty()) {
            toast(getString(R.string.source_not_loaded));
            return;
        }
        if (!pickActive && !pageLoaded) {
            toast(getString(R.string.source_page_loading));
        }
        pickActive = !pickActive;
        updatePickUi();
        if (pageLoaded) {
            String fn = pickActive ? "__mvpPickOn" : "__mvpPickOff";
            pageWebView.evaluateJavascript("window." + fn + "&&window." + fn + "()", null);
        }
        toast(getString(pickActive ? R.string.source_pick_on : R.string.source_pick_off));
    }

    private void updatePickUi() {
        int accent = getColor(R.color.source_pick_active);
        int normal = getColor(R.color.source_text);
        btnPick.setColorFilter(pickActive ? accent : normal);
        btnPick.setSelected(pickActive);
        btnPick.setContentDescription(getString(pickActive ? R.string.source_pick_off_cd : R.string.source_pick));
        // bekapcsolt allapotban halvany keret a gomb korul, hogy latszodjon
        if (pickActive) {
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(0x338AB4F8);
            bg.setStroke(Math.max(1, dp(1)), accent);
            btnPick.setBackground(bg);
            btnPick.setPadding(dp(8), dp(8), dp(8), dp(8));
        } else {
            btnPick.setBackgroundResource(selectableBackground());
            btnPick.setPadding(0, 0, 0, 0);
        }
        sourceTitle.setText(pickActive ? R.string.source_title_picking : R.string.source_title);
    }

    /** A megkoppintott oldal-elem kijelolese a forras-nezetben (kinyitas, kijeloles, odagordites). */
    private void highlightInSource(int index) {
        if (sourceWebView == null || index < 0) {
            return;
        }
        sourceWebView.evaluateJavascript("window.__mvpSelect&&window.__mvpSelect('" + index + "')", null);
    }

    // ---------------------------------------------------------------- kereses a forrasban

    private void toggleFind() {
        if (findBar.getVisibility() == View.VISIBLE) {
            closeFind();
        } else {
            openFind();
        }
    }

    private void openFind() {
        findBar.setVisibility(View.VISIBLE);
        btnFind.setColorFilter(getColor(R.color.source_pick_active));
        findInput.requestFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.showSoftInput(findInput, InputMethodManager.SHOW_IMPLICIT);
        }
        if (findInput.length() > 0) {
            runFind(findInput.getText().toString());
        }
    }

    private void closeFind() {
        findBar.setVisibility(View.GONE);
        btnFind.clearColorFilter();
        btnFind.setColorFilter(getColor(R.color.source_text));
        findCount.setText("");
        findInput.clearFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(findInput.getWindowToken(), 0);
        }
        evalSource("window.__mvpFindClose&&window.__mvpFindClose()", null);
    }

    /** Kereses a forras szovegeben; az eredmeny (pl. "2/5", "0/0") a talalatszamba kerul. */
    private void runFind(String query) {
        String q = query == null ? "" : query;
        String quoted;
        try {
            quoted = JSONObject.quote(q);
        } catch (Exception e) {
            quoted = "\"\"";
        }
        evalSource("window.__mvpFind&&window.__mvpFind(" + quoted + ")", this::showFindStatus);
    }

    /** Elozo (-1) vagy kovetkezo (+1) talalat; a forras-nezet odagordul hozza. */
    private void stepSearch(int dir) {
        evalSource("window.__mvpFindStep&&window.__mvpFindStep(" + (dir < 0 ? "-1" : "1") + ")", this::showFindStatus);
    }

    private void evalSource(String js, ValueCallback<String> callback) {
        if (sourceWebView == null) {
            return;
        }
        try {
            sourceWebView.evaluateJavascript(js, callback);
        } catch (Exception ignored) {
        }
    }

    private void showFindStatus(String value) {
        if (findBar.getVisibility() != View.VISIBLE) {
            return;
        }
        findCount.setText(unquoteJsString(value));
    }

    /** A WebView evaluateJavascript visszaadott erteke JSON string (pl. "\"2/5\""); ezt oldjuk ki. */
    private static String unquoteJsString(String value) {
        if (value == null || value.isEmpty() || "null".equals(value)) {
            return "";
        }
        try {
            return new JSONArray("[" + value + "]").optString(0, "");
        } catch (Exception e) {
            return value.replace("\"", "");
        }
    }

    @Override
    public void onBackPressed() {
        // ha a keresosav nyitva van, a Vissza gomb eloszor azt zarja be
        if (findBar != null && findBar.getVisibility() == View.VISIBLE) {
            closeFind();
            return;
        }
        super.onBackPressed();
    }

    // ---------------------------------------------------------------- segito

    private int selectableBackground() {
        android.util.TypedValue tv = new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true);
        return tv.resourceId;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private static String readFile(String path) {
        if (path == null) {
            return "";
        }
        try (FileInputStream in = new FileInputStream(path)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    /** A videolink-sav feltoltese az oldalpaneel <video> elemeihez tartozo linkekkel. */
    private void showVideoBar(java.util.List<String> links) {
        if (videoBar == null) {
            return;
        }
        int color = getColor(R.color.source_pick_active);
        VideoLinks.fill(this, videoBar, links, color, color, R.drawable.bg_link_pill,
                new VideoLinks.Actions() {
                    @Override
                    public void open(String url) {
                        openInBrowser(url);
                    }

                    @Override
                    public void copy(String url) {
                        VideoLinks.copyToClipboard(SourceActivity.this, url);
                    }

                    @Override
                    public void dismiss() {
                        // csak az adott oldalhoz tartozik, nincs teendő
                    }
                });
    }

    /** A letoltes-csik koppintasara a Letoltesek kepernyo (nem for-result hivas: a bongeszoben nyit). */
    @Override
    public void openDownloads() {
        Intent i = new Intent(this, DownloadsActivity.class);
        i.putExtra(DownloadsActivity.EXTRA_FROM_BAR, true);
        startActivity(i);
    }

    /** http/https link megnyitasa a fonezetben (a BrowserActivity a mar futó példányt kapja meg). */
    private void openInBrowser(String url) {
        if (url == null) {
            return;
        }
        final String lower = url.toLowerCase(java.util.Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            toast(getString(R.string.video_link_failed));
            return;
        }
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.setClass(this, BrowserActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(i);
        } catch (Exception e) {
            toast(getString(R.string.video_link_failed));
        }
    }

    private void copyToClipboard() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("HTML forrás", rawSource));
                toast(getString(R.string.source_copied));
            }
        } catch (Exception e) {
            toast(getString(R.string.source_copy_failed));
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (pageWebView != null) {
            pageWebView.onResume();
        }
        if (sourceWebView != null) {
            sourceWebView.onResume();
        }
    }

    @Override
    protected void onPause() {
        if (pageWebView != null) {
            pageWebView.onPause();
        }
        if (sourceWebView != null) {
            sourceWebView.onPause();
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (pageWebView != null) {
            pageWebView.stopLoading();
            pageWebView.removeJavascriptInterface("MvpPicker");
            pageWebView.setWebChromeClient(null);
            pageWebView.setWebViewClient(new WebViewClient());
            pageWebView.destroy();
            pageWebView = null;
        }
        if (sourceWebView != null) {
            sourceWebView.stopLoading();
            sourceWebView.setWebChromeClient(null);
            sourceWebView.setWebViewClient(new WebViewClient());
            sourceWebView.destroy();
            sourceWebView = null;
        }
        super.onDestroy();
    }
}
