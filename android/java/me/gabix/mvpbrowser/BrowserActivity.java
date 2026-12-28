package me.gabix.mvpbrowser;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.DownloadManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Base64;
import android.util.Log;
import android.util.TypedValue;
import android.view.ContextMenu;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.animation.DecelerateInterpolator;
import android.widget.AbsListView;
import android.widget.FrameLayout;
import android.widget.ListView;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.JsPromptResult;
import android.webkit.SslErrorHandler;
import android.webkit.URLUtil;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.GridView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * MVP Browser fo kepernyo: egy WebView (a rendszer Chromium motorja) plusz egy
 * minimalista eszkoztar. A bongeszo "esze" (URL feloldas, sator blokkolas,
 * elozmenyek) a Rust magban el, ezt a NativeCore-on keresztul erjuk el.
 */
public class BrowserActivity extends Activity implements DownloadBar.Host {

    /** Alapertelmezett kezdolap (a tenyleges kezdolap az AppPrefs-ban allithato). */
    private static final String HOME_PAGE = AppPrefs.DEFAULT_HOME;

    /** Asztali nezet User-Agent-je. */
    private static final String DESKTOP_UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    /** Az elemvalaszto (zapper) altal kuldott prompt-elotagok. */
    private static final String ZAP_PICK = "__mvp_pick__";
    private static final String ZAP_CANCEL = "__mvp_zcancel__";

    /** Teljesitmenynaplo (adb logcat -s mvp-perf). */
    private static final String PERF_TAG = "mvp-perf";

    /** 1x1 atlatszo GIF (a blokkolt kepkeresek helyett). */
    private static final String GIF_1X1_B64 = "R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7";

    /**
     * Privat lapon a history.pushState / replaceState helyere nem tortenik semmi,
     * hogy az oldal ne irjon uj bejegyzeseket a WebView elore-hatra listajaba.
     */
    private static final String PRIVATE_HISTORY_JS =
            "(function(){try{history.pushState=function(){return null;};"
                    + "history.replaceState=function(){return null;};}catch(e){}})();";

    /** Elemvalaszto (zapper): a lap aljan savot mutat, a koppintott elem szelektorat kuld promptban. */
    private static final String ZAPPER_JS = "(function(){"
            + "try{"
            + "var old=document.getElementById('__mvp_zbar');if(old&&old.parentNode)old.parentNode.removeChild(old);"
            + "var esc=function(v){return (window.CSS&&CSS.escape)?CSS.escape(v):v;};"
            + "var sel=function(el){"
            + "if(!el||el.nodeType!==1)return '';"
            + "if(el.id){try{if(document.querySelectorAll('#'+esc(el.id)).length===1)return '#'+el.id;}catch(e){}}"
            + "var parts=[],cur=el;"
            + "while(cur&&cur.nodeType===1&&cur!==document.documentElement&&cur!==document.body){"
            + "if(cur.id&&/^[A-Za-z][A-Za-z0-9_-]*$/.test(cur.id)){parts.unshift('#'+cur.id);break;}"
            + "var n=1,sib=cur;while((sib=sib.previousElementSibling)){if(sib.tagName===cur.tagName)n++;}"
            + "parts.unshift(cur.tagName.toLowerCase()+':nth-of-type('+n+')');"
            + "cur=cur.parentElement;"
            + "}"
            + "return parts.join(' > ');"
            + "};"
            + "var bar=document.createElement('div');bar.id='__mvp_zbar';"
            + "bar.textContent='Elem elrejtése: koppints egy elemre · Mégse';"
            + "bar.setAttribute('style','position:fixed;left:0;right:0;bottom:0;z-index:2147483647;padding:14px 12px;background:#222;color:#fff;font:15px sans-serif;text-align:center;box-shadow:0 -2px 8px rgba(0,0,0,.4);');"
            + "var hl=null;"
            + "var over=function(ev){if(hl){try{hl.style.outline=hl.__mvp_ol||'';}catch(e){}}var el=ev.target;"
            + "if(el&&el.nodeType===1&&el!==bar&&!bar.contains(el)){hl=el;hl.__mvp_ol=el.style.outline;el.style.outline='2px solid #e53935';}};"
            + "var stop=function(){document.removeEventListener('click',pick,true);document.removeEventListener('mouseover',over,true);"
            + "if(hl){try{hl.style.outline=hl.__mvp_ol||'';}catch(e){}}hl=null;if(bar&&bar.parentNode)bar.parentNode.removeChild(bar);};"
            + "var pick=function(ev){if(ev.target===bar||bar.contains(ev.target))return;ev.preventDefault();ev.stopPropagation();"
            + "var s=sel(ev.target);stop();if(s){try{prompt('__mvp_pick__'+s,'');}catch(e){}}};"
            + "bar.addEventListener('click',function(ev){ev.preventDefault();ev.stopPropagation();stop();try{prompt('__mvp_zcancel__','');}catch(e){}},true);"
            + "document.addEventListener('click',pick,true);document.addEventListener('mouseover',over,true);"
            + "if(document.body)document.body.appendChild(bar);else document.documentElement.appendChild(bar);"
            + "}catch(e){}"
            + "})();";

    private static final int MENU_HOME = 1;
    private static final int MENU_HISTORY = 2;
    private static final int MENU_BLOCKING = 3;
    private static final int MENU_SHARE = 4;
    private static final int MENU_ABOUT = 5;
    private static final int MENU_SOURCE = 6;
    private static final int MENU_FIND = 7;
    private static final int MENU_LOGIN = 8;
    private static final int MENU_NEW_TAB = 9;
    private static final int MENU_NEW_PRIVATE_TAB = 10;
    private static final int MENU_BOOKMARKS = 11;
    private static final int MENU_DOWNLOADS = 12;
    private static final int MENU_BOOKMARK_TOGGLE = 13;
    private static final int MENU_SITE_EXEMPT = 14;
    private static final int MENU_ZAPPER = 15;
    private static final int MENU_READER = 16;
    private static final int MENU_DESKTOP = 17;
    private static final int MENU_SETTINGS = 18;
    private static final int MENU_FILTERS = 19;
    private static final int MENU_OPEN_FILE = 20;
    private static final int MENU_CHECK_UPDATE = 21;

    /** Automatikus frissitesellenorzes: ennyi idon belul legfeljebb egyszer kerdezunk ra a GitHubon. */
    private static final long UPDATE_AUTO_INTERVAL_MS = 6L * 60 * 60 * 1000;
    /** A "Kesobb" gombbal elhalasztott verzio ennyi ideig nem kerdezodik ujra. */
    private static final long UPDATE_SNOOZE_MS = 24L * 60 * 60 * 1000;

    /** Google-fiók bejelentkező oldala (a Google a beagyazott, "wv" WebView-okat elutasitja). */
    private static final String LOGIN_PAGE = "https://accounts.google.com/";

    private static final int CTX_OPEN_NEW_TAB = 100;
    private static final int CTX_COPY_LINK = 101;
    private static final int CTX_SHARE_LINK = 102;
    /** Elozmenyek kepernyo (eredmeny: a valasztott elozmeny URL-je). */
    private static final int REQ_HISTORY = 200;
    private static final int REQ_BOOKMARKS = 202;
    private static final int REQ_SETTINGS = 203;
    private static final int REQ_FILTERS = 204;
    /** Fajlvalaszto (rendszer FAJLVALASZTO -> helyi fajl megnyitasa). */
    private static final int REQ_OPEN_FILE = 205;
    /** Letoltesek kepernyo (eredmeny: a megnyitando letoltott fajl content:// URI-je). */
    private static final int REQ_DOWNLOADS = 206;

    /** Egyszerre ennyi lap lehet nyitva. */
    private static final int MAX_TABS = 10;

    /** Kilepes megerositese: ennyi idon belul kell ujra megnyomni a Vissza gombot. */
    private static final long EXIT_CONFIRM_MS = 2000L;

    /** A sajat, baratsagos hibaoldal linkjei (ezeket a shouldOverrideUrlLoading kapja el). */
    private static final String RETRY_URL = "mvp-retry://retry";
    private static final String HOME_URL = "mvp-home://home";

    /**
     * A Gmail webes feluleten az app-ajanlo (teljes kepernyos "Valtson a Gmail
     * alkalmazasra") "Webes verzio hasznalata" linkjet megkeresi es automatikusan
     * rakoppint, igy ahelyett hogy ott ragadnank, rogton a postafiok jon.
     */
    private static final String GMAIL_SKIP_PROMO_JS = "(function(){"
            + "var tries=0;"
            + "function bypass(){"
            + "var as=document.querySelectorAll('a[data-onclick]');"
            + "for(var i=0;i<as.length;i++){var el=as[i];"
            + "if(/Webes verzi/i.test(el.textContent||'')){el.click();return true;}}"
            + "return false;}"
            + "if(!bypass()){var t=setInterval(function(){if(bypass()||++tries>24){clearInterval(t);}},350);}"
            + "})();";

    /**
     * A <video> elemeket kattinthatova teszi: ha a videonak van linkje (a sajat
     * src attributuma, az elso <source> src-je, vagy a videot korbefogo <a href>),
     * akkor ra koppintva a link megnyilik a bongeszoben. A sajat vezerlovel
     * (controls) mukodo videoknal a beepitett lejatszokezelok maradnak; ha a
     * video nem toltodott be (hibas), ott is a link nyilik meg. A linket talan
     * a video elem nyeli el (a beagyazott lejatszo nem engedi tovabb a kattintast),
     * ezert dokumentum szinten, rogzito fazisban figyeljuk a koppintast.
     */
    private static final String VIDEO_LINK_JS = "(function(){"
            + "if(window.__mvpVideoLinks){return;}window.__mvpVideoLinks=true;"
            + "document.addEventListener('click',function(ev){"
            + "if(ev.defaultPrevented){return;}"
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
            + "ev.preventDefault();"
            + "window.location.href=u;"
            + "},false);"
            + "})();";

    /** Egy lap: sajat WebView es a laphoz tartozo allapot. */
    private static class Tab {
        WebView view;
        String url = "";
        String title = "";
        boolean loading = false;
        /** Ha igaz, a lapon a sajat, baratsagos hibaoldal latszik. */
        boolean errorPageShowing = false;
        String failedUrl = null;
        /** Annak az oldalnak az URL-je, amelyiken a felhasznalo az x-szel elrejtette a videolink-savot. */
        String videoBarDismissedUrl = null;
        /** Ha igaz, a lap kovetkezo betoltese utan rogton a forras kepernyot nyitjuk. */
        boolean pendingSource = false;
        /** Ha igaz, a WebView eppen szuneteltetve van (nem aktiv lap vagy hatterben az app). */
        boolean paused = false;
        /** Elonezet (a lap kepernyokepe) a lapvalaszto kartyaahoz; null, ha meg nincs. */
        Bitmap thumb = null;
        /** Az oldal kedvenc ikonja (favicon) a lapvalasztohoz; null, ha meg nincs. */
        Bitmap favicon = null;
        /** Privat lap: nem kerul az elozmenyekbe, nem mentodik a munkamenetbe. */
        boolean privateTab = false;
    }

    /** Az aktiv lap WebView-ja (minden meglevo kod ezt hasznalja). */
    private WebView webView;
    private EditText urlBar;
    private ProgressBar progress;
    private ImageButton btnBack;
    private ImageButton btnForward;
    private ImageButton btnReload;
    private ImageButton btnMenu;
    private ImageButton btnTabs;
    private FrameLayout webContainer;

    // lapok
    private final List<Tab> tabs = new ArrayList<>();
    private Tab active = null;

    // lapvalaszto: teljes kepernyos kartyas attekinto
    private View tabOverview;
    private EditText tabSearch;
    private GridView tabGrid;
    private ListView tabList;
    private View tabEmpty;
    private TextView tabCountBadge;
    private ImageButton tabModeList;
    private ImageButton tabMenu;
    private TabGridAdapter tabAdapter;
    private TabRowAdapter tabRowAdapter;
    private final List<Tab> filteredTabs = new ArrayList<>();
    /** Elonezet-elkapas folyamatban (a megnyitas a kepkocka utan tortenik). */
    private boolean tabOverviewPending = false;
    private boolean tabOverviewClosing = false;
    /** Listanezet van-e bekapcsolva (alapbol kartya-racs). */
    private boolean tabListViewMode = false;
    /** A kartya merete pixelben (az oszlopszamhoz igazodva, a kepernyomeretbol szamolva). */
    private int tabCardWidthPx = 0;
    private int tabCardHeightPx = 0;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    // automatikus frissites
    private boolean updateCheckRunning = false;
    private boolean updateDownloading = false;
    // a bongeszobol inditott video/kep letoltes befejezeset figyelo dinamikus vevo
    private BroadcastReceiver downloadCompleteReceiver;
    private volatile boolean updateCancelRequested = false;
    private AlertDialog updateProgressDialog;
    /** Letoltott, telepitesre varo APK (pl. amig a felhasznalo engedelyezi a telepitesi jogot). */
    private File pendingInstallApk;

    // kereses az oldalon
    private View findBar;
    private EditText findInput;
    private TextView findCount;

    // videolink-sav a kepernyo tetejen (az oldal <video> elemeihez tartozo linkek)
    private LinearLayout videoBar;
    // letoltes-csik a kepernyo tetejen (letoltes inditasakor jelenik meg)
    private LinearLayout downloadBar;

    // az url sav torlo (x) ikonja
    private Drawable clearIcon;
    private int clearIconWidth = 0;

    // hosszu nyomas linken: a menupontokhoz tartozo link
    private String contextLink = null;

    private long lastBackPress = 0L;

    // eloug ro ablak (window.open / target=_blank)
    private Dialog popupDialog = null;
    private WebView popupWebView = null;

    // beallitasok / kezdolap / munkamenet / privat mod
    /** Az eppen ervenyes kezdolap (AppPrefs-bol). */
    private String homePage = HOME_PAGE;
    /** A rendszer WebView-janak tiszta, mobil User-Agentje (lazisan szamolva). */
    private String defaultMobileUa = null;
    /** A legutobb alkalmazott asztali nezet / sotet kenyszerites (valtozas -> ujratoltes). */
    private boolean appliedDesktop = false;
    private boolean appliedDark = false;
    /** Privat mod elotti sutik pillanatkepe; null, ha eppen nincs privat lap. */
    private java.util.Set<String> privateCookieSnapshot = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        NativeCore.nativeInit(getFilesDir().getAbsolutePath());
        homePage = AppPrefs.getHomepage(this);
        appliedDesktop = AppPrefs.isDesktopMode(this);
        appliedDark = AppPrefs.isForceDark(this);

        setContentView(R.layout.activity_main);

        registerDownloadWatcher();

        webContainer = findViewById(R.id.webContainer);
        urlBar = findViewById(R.id.urlBar);
        progress = findViewById(R.id.progress);
        btnBack = findViewById(R.id.btnBack);
        btnForward = findViewById(R.id.btnForward);
        btnReload = findViewById(R.id.btnReload);
        btnMenu = findViewById(R.id.btnMenu);
        btnTabs = findViewById(R.id.btnTabs);
        findBar = findViewById(R.id.findBar);
        findInput = findViewById(R.id.findInput);
        findCount = findViewById(R.id.findCount);
        videoBar = findViewById(R.id.videoBar);
        downloadBar = findViewById(R.id.downloadBar);
        tabOverview = findViewById(R.id.tabOverview);
        tabSearch = findViewById(R.id.tabSearch);
        tabGrid = findViewById(R.id.tabGrid);
        tabList = findViewById(R.id.tabList);
        tabEmpty = findViewById(R.id.tabEmpty);
        tabCountBadge = findViewById(R.id.tabCountBadge);
        tabModeList = findViewById(R.id.tabModeList);
        tabMenu = findViewById(R.id.tabMenu);

        // Tavoli hibakereses (adb: chrome://inspect) a fejlesztoi gepen.
        WebView.setWebContentsDebuggingEnabled(true);
        setupToolbar();
        setupFindBar();
        setupTabOverview();
        updateTabCount();

        // elozo munkamenet lapjainak visszaallitasa; az erkezo link (ha van) ezutan nyilik meg
        boolean restored = restoreSession();
        if (!handleIntent(getIntent())) {
            if (!restored) {
                openTab(homePage, true, false, AppPrefs.isPrivateDefault(this));
            }
        }

        // csendes frissitesellenorzes inditaskor (ha be van kapcsolva)
        maybeAutoCheckUpdate();
    }

    /** Az aktiv lap hibaoldala latszik-e. */
    private boolean isErrorPage() {
        return active != null && active.errorPageShowing;
    }

    /** Az aktiv lap tolt-e eppen. */
    private boolean isLoading() {
        return active != null && active.loading;
    }

    /**
     * A WebView kozos beallitasai (a fonezet es az eloug ro ablakok is ezt kapjak).
     */
    private void applyWebSettings(WebSettings s) {
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setSafeBrowsingEnabled(true);
        // Helyi fajlok megnyitasa: file:// hivatkozasok (csak az app altal olvashato utak)
        // es content:// URI-k (a rendszer fajlvalasztojabol vagy mas appbol erkezo fajlok).
        // Idegen oldal nem tud file:// aleroforrast betolteni (allowFileAccessFromFileURLs
        // alapertelmezesben hamis).
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        // Eloug ro ablakok (window.open / target=_blank) engedelyezve: a Google
        // "Bejelentkezes Google-fiokkal" (Identity Services) folyamata kulon
        // ablakban fut, es csak igy tud visszajelzest kuldeni a megnyito oldalnak.
        s.setSupportMultipleWindows(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        // Tiszta, asztali Chromera emlekezteto User-Agent: a rendszer WebView-janak
        // alap UA-ja "; wv)" jelzest tartalmaz, amire a Google a bejelentkezest
        // "Ez a bongeszo vagy alkalmazas nem biztonsagos" hibaval elutasitja.
        // Asztali nezetben asztali UA-t kuldunk, egyebkent a tiszta mobil UA-t.
        s.setUserAgentString(AppPrefs.isDesktopMode(this) ? DESKTOP_UA : defaultMobileUa());
        // Szovegmeret es sotet tema kenyszeritese a beallitasokbol.
        s.setTextZoom(AppPrefs.getTextZoom(this));
        applyForceDark(s, AppPrefs.isForceDark(this));

        // Sutik: elso es harmadik feltol szarmazo sutik is engedelyezve. Az elso
        // feltol szarmazo sutik a bejelentkezve maradashoz kellenek, a harmadik
        // feltol szarmazoak pedig az olyan oldalak "Bejelentkezes Google-fiokkal"
        // gombjahoz (Google Identity Services), amelyek beagyazott keretben
        // ellenorzik a Google sutiket; ek nelkul a Google azt irja ki, hogy
        // "a cookie-k le vannak tiltva".
        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
    }

    /** A rendszer WebView-janak tiszta (wv jelzes nelkuli) mobil User-Agentje. */
    private String defaultMobileUa() {
        if (defaultMobileUa == null) {
            String ua = null;
            try {
                ua = cleanUserAgent(WebSettings.getDefaultUserAgent(this));
            } catch (Throwable ignored) {
            }
            defaultMobileUa = cleanUserAgent(ua);
        }
        return defaultMobileUa;
    }

    /**
     * Sotet tema kenzseritese: bekapcsolva a vilagos oldalakat is sotetre szinezi,
     * kikapcsolva kikapcsolja a rendszer automatikus besotetiteset is.
     */
    @SuppressWarnings("deprecation")
    private static void applyForceDark(WebSettings s, boolean on) {
        try {
            s.setForceDark(on ? WebSettings.FORCE_DARK_ON : WebSettings.FORCE_DARK_OFF);
        } catch (Throwable ignored) {
        }
    }

    /**
     * A WebView alap hattere. Sotet tema kikenyszeritese nelkul mindig vilagos, kulonben
     * a sajat hatter nelkuli oldalak (pl. stilus nelkuli helyi HTML) fekete szoveggel
     * sötet alapon jelennenek meg, olvashatatlanul.
     */
    private void applyWebBackground(WebView v, boolean forceDark) {
        v.setBackgroundColor(forceDark ? getColor(R.color.window_bg) : Color.WHITE);
    }

    /** Az AppPrefs-bol szarmazo beallitasok alkalmazasa a meglevo lapokra (Beallitasok utan). */
    private void applySettingsNow(boolean allowReload) {
        homePage = AppPrefs.getHomepage(this);
        boolean desktop = AppPrefs.isDesktopMode(this);
        boolean dark = AppPrefs.isForceDark(this);
        int zoom = AppPrefs.getTextZoom(this);
        boolean uaChanged = desktop != appliedDesktop;
        boolean darkChanged = dark != appliedDark;
        appliedDesktop = desktop;
        appliedDark = dark;
        String ua = desktop ? DESKTOP_UA : defaultMobileUa();
        for (Tab t : tabs) {
            if (t.view == null) {
                continue;
            }
            try {
                WebSettings s = t.view.getSettings();
                s.setUserAgentString(ua);
                s.setTextZoom(zoom);
                applyForceDark(s, dark);
                applyWebBackground(t.view, dark);
            } catch (Throwable ignored) {
            }
        }
        if (popupWebView != null) {
            try {
                WebSettings s = popupWebView.getSettings();
                s.setUserAgentString(ua);
                s.setTextZoom(zoom);
                applyForceDark(s, dark);
                applyWebBackground(popupWebView, dark);
            } catch (Throwable ignored) {
            }
        }
        // az UA vagy a sotet kényszerites valtozasa csak ujratoltessel ervenyesul
        if (allowReload && (uaChanged || darkChanged) && active != null && active.view != null
                && !active.errorPageShowing && !isHomeUrl(active.url)) {
            active.view.reload();
        }
    }

    private void setupToolbar() {
        btnBack.setOnClickListener(v -> {
            if (webView != null && webView.canGoBack()) {
                webView.goBack();
            }
        });
        btnForward.setOnClickListener(v -> {
            if (webView != null && webView.canGoForward()) {
                webView.goForward();
            }
        });
        btnReload.setOnClickListener(v -> {
            if (webView == null) {
                return;
            }
            if (isLoading()) {
                webView.stopLoading();
                setLoading(false);
            } else {
                webView.reload();
            }
        });
        btnTabs.setOnClickListener(v -> showTabOverview());
        btnMenu.setOnClickListener(this::showMenu);

        urlBar.setOnEditorActionListener((v, actionId, event) -> {
            boolean enter = actionId == EditorInfo.IME_ACTION_GO
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || actionId == EditorInfo.IME_ACTION_SEND
                    || actionId == EditorInfo.IME_ACTION_NEXT
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                        && event.getAction() == KeyEvent.ACTION_DOWN);
            if (enter) {
                navigateFromBar();
                return true;
            }
            return false;
        });
        urlBar.setOnKeyListener((v, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_ENTER && event.getAction() == KeyEvent.ACTION_DOWN) {
                navigateFromBar();
                return true;
            }
            return false;
        });

        // Torlo (x) ikon az url sav jobb szelen, ha van benne szoveg es aktiv.
        clearIcon = getDrawable(R.drawable.ic_close).mutate();
        clearIcon.setTint(getColor(R.color.text_secondary));
        clearIconWidth = dp(18);
        clearIcon.setBounds(0, 0, clearIconWidth, clearIconWidth);
        urlBar.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                updateClearIcon();
            }
        });
        urlBar.setOnFocusChangeListener((v, hasFocus) -> {
            updateClearIcon();
            if (hasFocus && urlBar.length() > 0) {
                urlBar.selectAll();
            }
        });
        urlBar.setOnTouchListener((v, event) -> {
            if (event.getAction() == android.view.MotionEvent.ACTION_UP && urlBar.hasFocus()
                    && urlBar.length() > 0 && clearIconWidth > 0) {
                int slop = dp(8);
                float x = event.getX();
                if (x >= urlBar.getWidth() - urlBar.getPaddingEnd() - clearIconWidth - slop) {
                    urlBar.setText("");
                    return true;
                }
            }
            return false;
        });

        updateNavButtons();
        updateClearIcon();
    }

    private void updateClearIcon() {
        boolean show = urlBar != null && urlBar.hasFocus() && urlBar.length() > 0 && clearIcon != null;
        urlBar.setCompoundDrawablesRelative(null, null, show ? clearIcon : null, null);
    }

    // ---------------------------------------------------------------- kereses az oldalon

    private void setupFindBar() {
        ImageButton prev = findViewById(R.id.findPrev);
        ImageButton next = findViewById(R.id.findNext);
        ImageButton close = findViewById(R.id.findClose);
        if (findBar == null || findInput == null) {
            return;
        }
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
                    runPageFind(s == null ? "" : s.toString());
                }
            }
        });
        findInput.setOnEditorActionListener((v, actionId, event) -> {
            boolean enter = event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN;
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE
                    || actionId == EditorInfo.IME_ACTION_GO || enter) {
                pageFindStep(true);
                return true;
            }
            return false;
        });
        prev.setOnClickListener(v -> pageFindStep(false));
        next.setOnClickListener(v -> pageFindStep(true));
        close.setOnClickListener(v -> closePageFind());
    }

    /** A WebView sajat talalat-visszajelzese: hanyadik talalat / osszesen (csak az aktiv lapon). */
    private void attachFindListener(final WebView v) {
        v.setFindListener((activeMatchOrdinal, numberOfMatches, isDoneCounting) -> {
            if (v != webView) {
                return;
            }
            if (!isDoneCounting || findBar.getVisibility() != View.VISIBLE) {
                return;
            }
            String q = findInput.getText().toString();
            if (q.isEmpty()) {
                findCount.setText("");
            } else if (numberOfMatches <= 0) {
                findCount.setText("0/0");
            } else {
                findCount.setText(activeMatchOrdinal + "/" + numberOfMatches);
            }
        });
    }

    private void openPageFind() {
        if (webView == null) {
            return;
        }
        String url = webView.getUrl();
        if (url == null || url.startsWith("about:") || isErrorPage()) {
            toast(getString(R.string.find_not_loaded));
            return;
        }
        if (isLoading()) {
            toast(getString(R.string.find_not_loaded));
        }
        if (urlBar.hasFocus()) {
            urlBar.clearFocus();
        }
        findBar.setVisibility(View.VISIBLE);
        findInput.requestFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.showSoftInput(findInput, InputMethodManager.SHOW_IMPLICIT);
        }
        if (findInput.length() > 0) {
            runPageFind(findInput.getText().toString());
        }
    }

    private void closePageFind() {
        if (findBar.getVisibility() != View.VISIBLE) {
            return;
        }
        findInput.setText("");
        findCount.setText("");
        findBar.setVisibility(View.GONE);
        if (webView != null) {
            webView.clearMatches();
        }
        findInput.clearFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(findInput.getWindowToken(), 0);
        }
    }

    private void runPageFind(String query) {
        if (webView == null) {
            return;
        }
        if (query == null || query.isEmpty()) {
            webView.clearMatches();
            findCount.setText("");
            return;
        }
        findCount.setText("");
        webView.findAllAsync(query);
    }

    private void pageFindStep(boolean forward) {
        if (webView == null || findBar.getVisibility() != View.VISIBLE || findInput.length() == 0) {
            return;
        }
        webView.findNext(forward);
    }

    /** Az uj oldal betoltese utan, ha a keresosav nyitva van, ujra keresunk benne. */
    private void refindAfterLoad() {
        if (findBar.getVisibility() == View.VISIBLE && findInput.length() > 0 && webView != null) {
            final WebView v = webView;
            v.postDelayed(() -> {
                if (v == webView && findBar.getVisibility() == View.VISIBLE
                        && findInput.length() > 0 && !isLoading()) {
                    runPageFind(findInput.getText().toString());
                }
            }, 300);
        }
    }

    // ---------------------------------------------------------------- navigacio

    private void navigateFromBar() {
        String text = urlBar.getText().toString();
        String url = NativeCore.nativeResolveInputEx(text, homePage, AppPrefs.getSearchPrefix(this));
        navigateTo(url);
    }

    private void navigateTo(String url) {
        hideKeyboard();
        urlBar.clearFocus();
        if (active != null) {
            active.errorPageShowing = false;
            active.failedUrl = null;
            active.url = url;
        }
        lastBackPress = 0L;
        urlBar.setText(displayUrl(url));
        if (webView != null) {
            webView.loadUrl(url);
        }
    }

    /**
     * A videolink-sav frissitese az oldal betoltese utan. Ha a felhasznalo ezen
     * az oldalon az x-szel mar elrejtette, nem jelenik meg ujra.
     */
    private void updateVideoBar(final String pageUrl, java.util.List<String> links) {
        if (videoBar == null) {
            return;
        }
        if (pageUrl != null && active != null && pageUrl.equals(active.videoBarDismissedUrl)) {
            VideoLinks.hide(videoBar);
            return;
        }
        VideoLinks.fill(this, videoBar, links,
                getColor(R.color.accent), getColor(R.color.accent), R.drawable.bg_url,
                new VideoLinks.Actions() {
                    @Override
                    public void open(String url) {
                        navigateTo(url);
                    }

                    @Override
                    public void copy(String url) {
                        VideoLinks.copyToClipboard(BrowserActivity.this, url);
                    }

                    @Override
                    public void dismiss() {
                        if (active != null) {
                            active.videoBarDismissedUrl = pageUrl;
                        }
                    }
                });
    }

    private void updateNavButtons() {
        boolean canBack = webView != null && webView.canGoBack();
        boolean canForward = webView != null && webView.canGoForward();
        btnBack.setEnabled(canBack);
        btnBack.setAlpha(canBack ? 1f : 0.3f);
        btnForward.setEnabled(canForward);
        btnForward.setAlpha(canForward ? 1f : 0.3f);
    }

    private void setLoading(boolean nowLoading) {
        if (active != null) {
            active.loading = nowLoading;
        }
        btnReload.setImageResource(nowLoading ? R.drawable.ic_close : R.drawable.ic_refresh);
        btnReload.setContentDescription(getString(nowLoading ? R.string.cd_stop : R.string.cd_reload));
        if (nowLoading) {
            progress.setProgress(0);
            progress.setVisibility(View.VISIBLE);
        } else {
            progress.setVisibility(View.INVISIBLE);
        }
    }

    private String displayUrl(String url) {
        if (url == null) {
            return "";
        }
        if (isHomeUrl(url)) {
            return "";
        }
        if (LocalFiles.isLocal(url)) {
            // helyi fajl: az URL helyett a fajl neve latszik
            return LocalFiles.displayName(this, Uri.parse(url));
        }
        return url;
    }

    /** Web (http/https) URL-e; csak ezek kerulnek az elozmenyekbe es a munkamenetbe. */
    private static boolean isWebUrl(String url) {
        return url != null && (url.startsWith("http://") || url.startsWith("https://"));
    }

    /** A beallitott kezdolap-e az URL (ilyenkor az url sav ures). */
    private boolean isHomeUrl(String url) {
        return url != null && (url.equals(homePage) || url.equals(HOME_PAGE));
    }

    /**
     * A WebView alap User-Agent-jebol kiveszi a beagyazott WebView-ra utalo
     * jelzese ket ("; wv)", "Version/4.0 "), igy sima mobil Chrome-nak latszik.
     */
    private static String cleanUserAgent(String ua) {
        if (ua == null || ua.isEmpty()) {
            return "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";
        }
        String out = ua.replace("; wv)", ")").replace(" wv)", ")").replace("Version/4.0 ", "");
        return out;
    }

    @Override
    public void onBackPressed() {
        if (popupDialog != null) {
            closePopupWindow();
            return;
        }
        if (tabOverview != null && tabOverview.getVisibility() == View.VISIBLE) {
            hideTabOverview();
            return;
        }
        if (findBar != null && findBar.getVisibility() == View.VISIBLE) {
            closePageFind();
            return;
        }
        if (urlBar.hasFocus()) {
            // a cimsavban elkezdett, de el nem inditott szoveget eldobjuk
            urlBar.setText(displayUrl(webView == null ? null : webView.getUrl()));
            urlBar.clearFocus();
            hideKeyboard();
            return;
        }
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
            return;
        }
        // veletlen kilepes ellen: ketszer kell megnyomni a Vissza gombot
        long now = SystemClock.uptimeMillis();
        if (now - lastBackPress < EXIT_CONFIRM_MS) {
            super.onBackPressed();
        } else {
            lastBackPress = now;
            toast(getString(R.string.exit_confirm));
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    /** VIEW (http/https link) vagy SEND (megosztott szoveg) intent feldolgozasa. */
    private boolean handleIntent(Intent intent) {
        if (intent == null) {
            return false;
        }
        String action = intent.getAction();
        // helyi fajl megnyitasa mas appbol (file:// vagy content:// hivatkozas)
        if (Intent.ACTION_VIEW.equals(action) && intent.getData() != null
                && LocalFiles.isLocal(intent.getData().toString())) {
            lastBackPress = 0L;
            openLocalUri(intent.getData());
            return true;
        }
        String target = null;
        if (Intent.ACTION_VIEW.equals(action) && intent.getDataString() != null) {
            target = intent.getDataString();
        } else if (Intent.ACTION_SEND.equals(action) && "text/plain".equals(intent.getType())) {
            target = intent.getStringExtra(Intent.EXTRA_TEXT);
        }
        if (target == null || target.trim().isEmpty()) {
            return false;
        }
        lastBackPress = 0L;
        // "view-source:..." link: betoltjuk az oldalt, majd forras nezetben nyitjuk meg
        String trimmed = target.trim();
        boolean source = false;
        String url;
        String searchPrefix = AppPrefs.getSearchPrefix(this);
        if (trimmed.regionMatches(true, 0, "view-source:", 0, "view-source:".length())) {
            source = true;
            url = NativeCore.nativeResolveInputEx(trimmed.substring("view-source:".length()), homePage, searchPrefix);
        } else {
            url = NativeCore.nativeResolveInputEx(target, homePage, searchPrefix);
        }
        urlBar.setText(displayUrl(url));
        urlBar.clearFocus();
        // Ha az aktiv lap meg ures/kezdolap, abban nyitjuk meg; kulonben uj lapon,
        // hogy a mar megnyitott oldalak megmaradjanak.
        // A privat lapbol nyitott uj lap privat lesz.
        boolean newPrivate = AppPrefs.isPrivateDefault(this) || (active != null && active.privateTab);
        if (active == null) {
            openTab(url, true, source, newPrivate);
        } else if (isBlankTab(active)) {
            active.errorPageShowing = false;
            active.failedUrl = null;
            active.pendingSource = source;
            active.url = url;
            if (webView != null) {
                webView.loadUrl(url);
            }
        } else if (openTab(url, true, source, newPrivate) == null) {
            // betelt a lapkeret: az aktiv lapban nyitjuk meg
            active.pendingSource = source;
            navigateTo(url);
        }
        return true;
    }

    /** Ures vagy kezdolapi lap-e (ide meg nyithato az erkezo link a sajat lapjan). */
    private boolean isBlankTab(Tab t) {
        return t == null || t.url == null || t.url.isEmpty()
                || isHomeUrl(t.url) || t.url.equals("about:blank");
    }

    // ---------------------------------------------------------------- lapok

    /**
     * Uj lap nyitasa a megadott cimmel. Visszaadja az uj lapot, vagy null-t,
     * ha mar betelt a lapkeret (ilyenkor figyelmezteto uzenet).
     */
    private Tab openTab(String url, boolean activate, boolean pendingSource) {
        return openTab(url, activate, pendingSource, AppPrefs.isPrivateDefault(this));
    }

    /**
     * Uj lap nyitasa privat vagy normál modban. Az elso privat lap nyitasakor
     * pillanatkep keszul a meglevo sutikrol, hogy a privat mod vegen csak az
     * azota keletkezett sutiket toroljuk.
     */
    private Tab openTab(String url, boolean activate, boolean pendingSource, boolean privateTab) {
        if (tabs.size() >= MAX_TABS) {
            toast(getString(R.string.tabs_limit, MAX_TABS));
            return null;
        }
        final String loadUrl = (url == null || url.isEmpty()) ? homePage : url;
        final Tab tab = new Tab();
        tab.pendingSource = pendingSource;
        tab.url = loadUrl;
        tab.privateTab = privateTab;
        if (privateTab && privateCookieSnapshot == null) {
            privateCookieSnapshot = PrivateCookies.snapshot();
        }

        WebView v = new WebView(this);
        applyWebSettings(v.getSettings());
        CookieManager.getInstance().setAcceptThirdPartyCookies(v, true);
        applyWebBackground(v, AppPrefs.isForceDark(this));
        v.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        v.setWebViewClient(new BrowserClient());
        v.setWebChromeClient(new BrowserChrome());
        v.setDownloadListener(this::startDownload);
        // hosszu nyomas linken: link megnyitasa uj lapon / masolasa / megosztasa
        registerForContextMenu(v);
        attachFindListener(v);
        v.setVisibility(View.GONE);
        tab.view = v;

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        webContainer.addView(v, lp);
        tabs.add(tab);

        if (activate) {
            // eloszor lathatova tesszuk az uj lapot, utana indul a betoltes
            switchTab(tab);
        }
        v.loadUrl(loadUrl);
        updateTabCount();
        refreshTabOverviewIfVisible();
        return tab;
    }

    /** Valtas egy mar megnyitott lapra. */
    private void switchTab(Tab tab) {
        if (tab == null || tab == active || !tabs.contains(tab) || tab.view == null) {
            return;
        }
        if (active != null && active.view != null) {
            active.view.setVisibility(View.GONE);
            if (!active.paused) {
                active.view.onPause();
                active.paused = true;
            }
        }
        // az elozo lapon nyitott kereses bezarasa (a talalatok ne maradjanak kiemelve)
        if (findBar.getVisibility() == View.VISIBLE) {
            closePageFind();
        }
        active = tab;
        webView = tab.view;
        webView.setVisibility(View.VISIBLE);
        if (tab.paused) {
            webView.onResume();
            tab.paused = false;
        }

        urlBar.clearFocus();
        lastBackPress = 0L;
        if (!urlBar.hasFocus()) {
            urlBar.setText(displayUrl(tab.url));
        }
        setLoading(tab.loading);
        if (tab.loading) {
            progress.setProgress(0);
            progress.setVisibility(View.VISIBLE);
        } else {
            progress.setVisibility(View.INVISIBLE);
        }
        updateNavButtons();
        updateTabCount();
        refreshVideoBarForActive();
    }

    /** A most lathato lap videolink-savjanak ujraepitese (lapvaltas utan). */
    private void refreshVideoBarForActive() {
        if (videoBar == null) {
            return;
        }
        VideoLinks.hide(videoBar);
        final Tab tab = active;
        if (tab == null || tab.view == null || tab.errorPageShowing || tab.loading) {
            return;
        }
        final String url = tab.url;
        if (url == null || url.isEmpty() || isHomeUrl(url) || url.startsWith("about:")) {
            return;
        }
        // tarolt (gyorsitotarazott) tartalombol dolgozik: nincs uj halozati keres
        tab.view.evaluateJavascript(VideoLinks.COLLECT_JS, value -> {
            if (isFinishing() || isDestroyed() || tab != active) {
                return;
            }
            updateVideoBar(url, VideoLinks.parse(decodeJsString(value)));
        });
    }

    /**
     * Egy lap bezarasa. Az utolso nyitott lap x-e is valodi bezarast jelent: a lap
     * (WebView) megszunik, a lapvalaszto bezarodik, es helyette friss kezdolap nyilik
     * (nem a meglevo lap toltodik ujra, igy a gomb nem tunik semmittevesnek).
     */
    private void closeTab(Tab tab) {
        if (tab == null || !tabs.contains(tab) || tab.view == null) {
            return;
        }
        if (tabs.size() <= 1) {
            closeLastTabAndOpenHome(tab);
            return;
        }
        int idx = tabs.indexOf(tab);
        if (tab == active) {
            // szomszed lapra valtunk: elobb az elozo, ha van, kulonben a kovetkezo
            Tab next = tabs.get(idx > 0 ? idx - 1 : idx + 1);
            switchTab(next);
            // ha kozben valamiert megis ugyanaz aktiv, kenyszeritsuk at valtasat
            if (active == tab) {
                active = null;
                webView = null;
                switchTab(next);
            }
        }
        tabs.remove(tab);
        tab.thumb = null;
        tab.favicon = null;
        WebView v = tab.view;
        tab.view = null;
        try {
            v.stopLoading();
            v.setWebChromeClient(null);
            v.setWebViewClient(new WebViewClient());
            v.setDownloadListener(null);
            webContainer.removeView(v);
            v.destroy();
        } catch (Exception ignored) {
        }
        purgePrivateCookiesIfUnused();
        updateTabCount();
        refreshTabOverviewIfVisible();
    }

    /** Az utolso lap bezarasa: a lap megszunik, a lapvalaszto zarul, es friss kezdolap nyilik. */
    private void closeLastTabAndOpenHome(Tab tab) {
        hideTabOverview();
        if (findBar != null && findBar.getVisibility() == View.VISIBLE) {
            closePageFind();
        }
        // a bezart lap WebView-janak felszabaditasa
        tabs.remove(tab);
        tab.thumb = null;
        tab.favicon = null;
        WebView v = tab.view;
        tab.view = null;
        active = null;
        webView = null;
        if (v != null) {
            try {
                v.stopLoading();
                v.setWebChromeClient(null);
                v.setWebViewClient(new WebViewClient());
                v.setDownloadListener(null);
                webContainer.removeView(v);
                v.destroy();
            } catch (Exception ignored) {
            }
        }
        // a privat sutik torlese a friss kezdolap nyitasa elott
        purgePrivateCookiesIfUnused();
        lastBackPress = 0L;
        openTab(homePage, true, false);
        progress.setVisibility(View.INVISIBLE);
        updateTabCount();
        refreshTabOverviewIfVisible();
    }

    /**
     * Ha mar nincs nyitva privat lap, a privat mod kezdete ota keletkezett sutiket
     * lejarattal toroljuk (a korabban meglevo sutik es a bejelentkezesek erintetlenek).
     */
    private void purgePrivateCookiesIfUnused() {
        for (Tab t : tabs) {
            if (t.privateTab) {
                return;
            }
        }
        if (privateCookieSnapshot != null) {
            java.util.Set<String> snap = privateCookieSnapshot;
            privateCookieSnapshot = null;
            try {
                PrivateCookies.purgeNew(snap);
            } catch (Throwable ignored) {
            }
        }
    }

    /** A lapok gomb leirasa (hany lap van nyitva) es az attekinto szamlaloja. */
    private void updateTabCount() {
        if (tabCountBadge != null) {
            tabCountBadge.setText(String.valueOf(tabs.size()));
        }
        if (btnTabs == null) {
            return;
        }
        if (tabs.size() > 1) {
            btnTabs.setContentDescription(getString(R.string.cd_tabs) + " (" + tabs.size() + ")");
        } else {
            btnTabs.setContentDescription(getString(R.string.cd_tabs));
        }
    }

    /** A lapvalaszto attekinto beallitasa (kartyaracs, kereses, uj lap gomb). */
    private void setupTabOverview() {
        tabAdapter = new TabGridAdapter();
        tabGrid.setAdapter(tabAdapter);
        tabRowAdapter = new TabRowAdapter();
        tabList.setAdapter(tabRowAdapter);
        computeTabCardSize();
        tabCountBadge.setOnClickListener(v -> setTabListViewMode(false));
        tabModeList.setOnClickListener(v -> setTabListViewMode(true));
        tabMenu.setOnClickListener(this::showTabOverviewMenu);
        tabSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (tabOverview != null && tabOverview.getVisibility() == View.VISIBLE) {
                    refreshTabOverview();
                }
            }
        });
        findViewById(R.id.tabAdd).setOnClickListener(v -> {
            if (openTab(homePage, true, false) != null) {
                hideTabOverview();
            }
        });
        updateTabViewModeUi();
    }

    /**
     * A kartya meretenek es az oszlopszamnak a kiszamitasa a kepernyomeretbol:
     * allitva ket oszlop (nagy, portre aranyu kartyak), fekvo/tablet tobb oszlop.
     */
    private void computeTabCardSize() {
        if (tabGrid == null) {
            return;
        }
        int wDp = Math.round(getResources().getDisplayMetrics().widthPixels
                / getResources().getDisplayMetrics().density);
        int hDp = Math.round(getResources().getDisplayMetrics().heightPixels
                / getResources().getDisplayMetrics().density);
        int cols;
        if (wDp >= 600) {
            cols = 4;
        } else if (wDp > hDp) {
            cols = 3;
        } else {
            cols = 2;
        }
        int pad = 8;
        int spacing = 8;
        tabGrid.setNumColumns(cols);
        tabGrid.setHorizontalSpacing(dp(spacing));
        tabGrid.setVerticalSpacing(dp(10));
        int cardW = (wDp - 2 * pad - (cols - 1) * spacing) / cols;
        if (cardW < 96) {
            cardW = 96;
        }
        // allitva a kartya magassaga a kepernyo szelessegeben merve, fekvo/tablet
        // esetben a kepernyo magassagahoz igazitva, hogy kenyelmesen lathato legyen
        int cardH = Math.round(cardW * 1.5f);
        int maxH = Math.round(hDp * (wDp > hDp ? 0.62f : 0.60f));
        if (cardH > maxH) {
            cardH = maxH;
        }
        if (cardH < 120) {
            cardH = 120;
        }
        tabCardWidthPx = dp(cardW);
        tabCardHeightPx = dp(cardH);
    }

    /** Racs- vagy listanezet valtasa a lapvalasztoban. */
    private void setTabListViewMode(boolean listMode) {
        if (tabListViewMode == listMode) {
            return;
        }
        tabListViewMode = listMode;
        updateTabViewModeUi();
        refreshTabOverview();
    }

    private void updateTabViewModeUi() {
        if (tabCountBadge == null || tabModeList == null) {
            return;
        }
        TypedValue tv = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true);
        int borderless = tv.resourceId;
        if (tabListViewMode) {
            tabCountBadge.setBackground(null);
            tabCountBadge.setTextColor(getColor(R.color.text_primary));
            tabModeList.setBackgroundResource(R.drawable.bg_tab_segment_on);
            tabModeList.setImageTintList(android.content.res.ColorStateList.valueOf(getColor(R.color.accent)));
        } else {
            tabCountBadge.setBackgroundResource(R.drawable.bg_tab_segment_on);
            tabCountBadge.setTextColor(getColor(R.color.accent));
            tabModeList.setBackgroundResource(borderless);
            tabModeList.setImageTintList(android.content.res.ColorStateList.valueOf(getColor(R.color.toolbar_icon)));
        }
        if (tabGrid != null) {
            tabGrid.setVisibility(tabListViewMode ? View.GONE : View.VISIBLE);
        }
        if (tabList != null) {
            tabList.setVisibility(tabListViewMode ? View.VISIBLE : View.GONE);
        }
    }

    /** A lapvalaszto jobb felso menuje: osszes lap bezarasa. */
    private void showTabOverviewMenu(View anchor) {
        PopupMenu pm = new PopupMenu(this, anchor);
        pm.getMenu().add(0, 1, 0, R.string.tabs_close_all);
        pm.setOnMenuItemClickListener(item -> {
            confirmCloseAllTabs();
            return true;
        });
        pm.show();
    }

    private void confirmCloseAllTabs() {
        new AlertDialog.Builder(this)
                .setMessage(R.string.tabs_close_all_confirm)
                .setPositiveButton(R.string.tabs_close_all, (d, w) -> closeAllTabs())
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** Minden lap bezarasa es egyetlen, friss kezdolapos lap nyitasa. */
    private void closeAllTabs() {
        hideTabOverview();
        for (Tab t : new ArrayList<>(tabs)) {
            WebView v = t.view;
            t.view = null;
            t.thumb = null;
            t.favicon = null;
            if (v != null) {
                try {
                    v.stopLoading();
                    v.setWebChromeClient(null);
                    v.setWebViewClient(new WebViewClient());
                    v.setDownloadListener(null);
                    webContainer.removeView(v);
                    v.destroy();
                } catch (Exception ignored) {
                }
            }
        }
        tabs.clear();
        active = null;
        webView = null;
        // a privat sutik torlese meg a friss kezdolap nyitasa elott
        purgePrivateCookiesIfUnused();
        openTab(homePage, true, false);
        refreshTabOverviewIfVisible();
    }

    /** A lapvalaszto megnyitasa: elobb az aktiv lap elonezetet elkapjuk, utana jelenik meg az attekinto. */
    private void showTabOverview() {
        if (tabOverview == null || tabOverview.getVisibility() == View.VISIBLE || tabOverviewPending) {
            return;
        }
        hideKeyboard();
        urlBar.clearFocus();
        tabOverviewPending = true;
        final boolean[] fired = new boolean[1];
        final Runnable open = () -> {
            if (fired[0]) {
                return;
            }
            fired[0] = true;
            if (!tabOverviewPending) {
                return;
            }
            tabOverviewPending = false;
            showTabOverviewNow();
        };
        captureTabThumb(active, open);
        // biztonsagi ido: ha a kepkocka nem erkezne meg, akkor is nyiljon meg
        uiHandler.postDelayed(open, 160);
    }

    private void showTabOverviewNow() {
        if (tabOverview == null || tabOverview.getVisibility() == View.VISIBLE) {
            return;
        }
        tabOverviewClosing = false;
        computeTabCardSize();
        tabSearch.setText("");
        refreshTabOverview();
        tabOverview.animate().cancel();
        tabOverview.setAlpha(0f);
        tabOverview.setScaleX(0.97f);
        tabOverview.setScaleY(0.97f);
        tabOverview.setVisibility(View.VISIBLE);
        tabOverview.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(160)
                .setInterpolator(new DecelerateInterpolator(1.6f))
                .start();
    }

    /** A lapvalaszto bezarasa (valtas / uj lap / Vissza gomb), rovid halvanyitassal. */
    private void hideTabOverview() {
        tabOverviewPending = false;
        if (tabOverview == null || tabOverview.getVisibility() != View.VISIBLE) {
            return;
        }
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(tabSearch.getWindowToken(), 0);
        }
        tabSearch.clearFocus();
        tabOverviewClosing = true;
        tabOverview.animate().cancel();
        tabOverview.animate()
                .alpha(0f)
                .setDuration(110)
                .withEndAction(() -> {
                    if (tabOverview != null && tabOverviewClosing) {
                        tabOverview.setVisibility(View.GONE);
                        tabOverview.setAlpha(1f);
                        tabOverviewClosing = false;
                    }
                })
                .start();
    }

    private void refreshTabOverviewIfVisible() {
        if (tabOverview != null && tabOverview.getVisibility() == View.VISIBLE) {
            refreshTabOverview();
        }
    }

    /** A kartyaracs ujratoltese a jelenlegi kereses szerint. */
    private void refreshTabOverview() {
        if (tabOverview == null || tabGrid == null || tabAdapter == null) {
            return;
        }
        if (tabCountBadge != null) {
            tabCountBadge.setText(String.valueOf(tabs.size()));
        }
        String q = tabSearch == null ? "" : tabSearch.getText().toString().trim().toLowerCase(Locale.getDefault());
        filteredTabs.clear();
        for (Tab t : tabs) {
            if (q.isEmpty() || matchesTabQuery(t, q)) {
                filteredTabs.add(t);
            }
        }
        tabAdapter.notifyDataSetChanged();
        if (tabRowAdapter != null) {
            tabRowAdapter.notifyDataSetChanged();
        }
        if (tabEmpty != null) {
            tabEmpty.setVisibility(filteredTabs.isEmpty() ? View.VISIBLE : View.GONE);
        }
    }

    /** Az oldal doménje (www. nelkul) a kartya / sor masodik sorahoz. */
    private String tabDomain(Tab tab) {
        if (tab == null || TextUtils.isEmpty(tab.url)) {
            return "";
        }
        String host = Uri.parse(tab.url).getHost();
        if (!TextUtils.isEmpty(host)) {
            if (host.startsWith("www.")) {
                host = host.substring(4);
            }
            return host;
        }
        String shown = displayUrl(tab.url);
        return shown == null ? "" : shown;
    }

    /** Favicon vagy kezdobetu beallitasa az adott lap ikonhelyere. */
    private void bindTabIcon(Tab tab, ImageView faviconView, TextView letterView, String letter) {
        Bitmap fav = (!tab.errorPageShowing && tab.favicon != null && !tab.favicon.isRecycled())
                ? tab.favicon : null;
        if (fav != null) {
            faviconView.setImageBitmap(fav);
            faviconView.setVisibility(View.VISIBLE);
            letterView.setVisibility(View.GONE);
        } else {
            faviconView.setImageDrawable(null);
            faviconView.setVisibility(View.GONE);
            letterView.setVisibility(View.VISIBLE);
            letterView.setText(letter);
        }
    }

    /** Elonezet beallitasa a kartya kephelyere: a lap teteje latszik (felulrol vagva). */
    private void bindTabThumb(ImageView thumbView, Bitmap bmp) {
        int vw = thumbView.getWidth() > 0 ? thumbView.getWidth() : tabCardWidthPx;
        int vh = thumbView.getHeight() > 0 ? thumbView.getHeight() : tabCardHeightPx;
        int bw = bmp.getWidth();
        int bh = bmp.getHeight();
        if (vw <= 0 || vh <= 0 || bw <= 0 || bh <= 0) {
            thumbView.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumbView.setImageBitmap(bmp);
            return;
        }
        float scale = Math.max(vw / (float) bw, vh / (float) bh);
        float dx = (vw - bw * scale) / 2f;
        Matrix m = new Matrix();
        m.setScale(scale, scale);
        m.postTranslate(dx, 0f);
        thumbView.setScaleType(ImageView.ScaleType.MATRIX);
        thumbView.setImageMatrix(m);
        thumbView.setImageBitmap(bmp);
    }

    private void notifyTabAdapters() {
        if (tabAdapter != null) {
            tabAdapter.notifyDataSetChanged();
        }
        if (tabRowAdapter != null) {
            tabRowAdapter.notifyDataSetChanged();
        }
    }

    private boolean matchesTabQuery(Tab tab, String q) {
        if (tab == null || q == null || q.isEmpty()) {
            return true;
        }
        if (tab.title != null && tab.title.toLowerCase(Locale.getDefault()).contains(q)) {
            return true;
        }
        if (tab.url != null) {
            if (tab.url.toLowerCase(Locale.getDefault()).contains(q)) {
                return true;
            }
            String shown = displayUrl(tab.url);
            if (shown != null && shown.toLowerCase(Locale.getDefault()).contains(q)) {
                return true;
            }
        }
        return false;
    }

    private String tabDisplayTitle(Tab tab) {
        String base;
        if (!TextUtils.isEmpty(tab.title)) {
            base = tab.title;
        } else if (!TextUtils.isEmpty(tab.url) && !isHomeUrl(tab.url) && !tab.url.equals("about:blank")
                && !TextUtils.isEmpty(displayUrl(tab.url))) {
            base = displayUrl(tab.url);
        } else {
            base = getString(R.string.tabs_untitled);
        }
        if (tab.privateTab) {
            return getString(R.string.tabs_private_badge) + " · " + base;
        }
        return base;
    }

    /** A kartya ikonjan / betuhelyettesitojen lathato kezdobetu. */
    private String tabInitial(Tab tab) {
        String s = null;
        if (!TextUtils.isEmpty(tab.title)) {
            s = tab.title.trim();
        }
        if (TextUtils.isEmpty(s) && !TextUtils.isEmpty(tab.url)) {
            String host = Uri.parse(tab.url).getHost();
            if (!TextUtils.isEmpty(host)) {
                if (host.startsWith("www.")) {
                    host = host.substring(4);
                }
                s = host;
            }
        }
        if (TextUtils.isEmpty(s)) {
            return "\u2022";
        }
        int i = 0;
        while (i < s.length() && !Character.isLetterOrDigit(s.charAt(i))) {
            i++;
        }
        if (i >= s.length()) {
            return "\u2022";
        }
        return s.substring(i, i + 1).toUpperCase(Locale.getDefault());
    }

    /**
     * Elonezet keszitese a lap kepernyon lathato WebView-jarol (a kovetkezo kirajzolt
     * kepkockabol, PixelCopy-val), majd lekicsinyitve a laphoz menti. Ha nem lehet
     * elkapni (pl. hatterben levo lap), a done visszahivas azonnal lefut.
     */
    private void captureTabThumb(final Tab tab, final Runnable done) {
        final WebView v = tab == null ? null : tab.view;
        boolean can = v != null && v.getWidth() > 0 && v.getHeight() > 0
                && v.getWindowToken() != null && v.isShown() && !isFinishing() && !isDestroyed();
        if (!can) {
            if (done != null) {
                done.run();
            }
            return;
        }
        final int w = v.getWidth();
        final int h = v.getHeight();
        final int[] loc = new int[2];
        v.getLocationInWindow(loc);
        final Rect src = new Rect(loc[0], loc[1], loc[0] + w, loc[1] + h);
        final Bitmap full;
        try {
            full = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        } catch (Throwable t) {
            if (done != null) {
                done.run();
            }
            return;
        }
        try {
            PixelCopy.request(getWindow(), src, full, result -> {
                if (result == PixelCopy.SUCCESS) {
                    try {
                        int tw = Math.min(384, w);
                        int th = Math.max(1, Math.round(h * (tw / (float) w)));
                        Bitmap scaled = Bitmap.createScaledBitmap(full, tw, th, true);
                        if (scaled != full) {
                            full.recycle();
                        }
                        // a regi elonezetet nem recyclazzuk: az ImageView meg rajzolhatja
                        tab.thumb = scaled;
                        if (tabOverview != null && tabOverview.getVisibility() == View.VISIBLE) {
                            notifyTabAdapters();
                        }
                    } catch (Throwable ignored) {
                        if (!full.isRecycled()) {
                            full.recycle();
                        }
                    }
                } else if (!full.isRecycled()) {
                    full.recycle();
                }
                if (done != null) {
                    done.run();
                }
            }, uiHandler);
        } catch (Throwable t) {
            if (!full.isRecycled()) {
                full.recycle();
            }
            if (done != null) {
                done.run();
            }
        }
    }

    /** A lapvalaszto kartyaracsa: nagy portre kartyak elonezettel, faviconnal, cimmel es x-szel. */
    private class TabGridAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return filteredTabs.size();
        }

        @Override
        public Object getItem(int position) {
            return filteredTabs.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View card = convertView;
            if (card == null) {
                card = LayoutInflater.from(BrowserActivity.this)
                        .inflate(R.layout.item_tab_card, parent, false);
            }
            final Tab tab = filteredTabs.get(position);
            boolean isActive = tab == active;

            // kartya merete: a kepernyomeretbol szamolt nagy portre arany
            if (tabCardWidthPx > 0 && tabCardHeightPx > 0) {
                AbsListView.LayoutParams lp = card.getLayoutParams() instanceof AbsListView.LayoutParams
                        ? (AbsListView.LayoutParams) card.getLayoutParams()
                        : new AbsListView.LayoutParams(tabCardWidthPx, tabCardHeightPx);
                if (lp.width != tabCardWidthPx || lp.height != tabCardHeightPx) {
                    lp.width = tabCardWidthPx;
                    lp.height = tabCardHeightPx;
                    card.setLayoutParams(lp);
                }
            }

            View body = card.findViewById(R.id.tabCardBody);
            body.setBackgroundResource(isActive
                    ? R.drawable.bg_tab_card_active : R.drawable.bg_tab_card);
            // az XML-beli clipToOutline nem ervenyesul, ezert programbol kapcsoljuk be,
            // hogy az elonezet a kartya lekerekitett sarkaira legyen vagva
            body.setClipToOutline(true);
            // a szegely a tartalom (elonezet, fejlec) felett legyen, kulonben eltakarja
            body.setForeground(getDrawable(isActive
                    ? R.drawable.bg_tab_card_stroke_active : R.drawable.bg_tab_card_stroke));

            String letter = tabInitial(tab);
            TextView title = card.findViewById(R.id.tabCardTitle);
            title.setText(tabDisplayTitle(tab));
            TextView domain = card.findViewById(R.id.tabCardDomain);
            domain.setText(tabDomain(tab));

            bindTabIcon(tab, (ImageView) card.findViewById(R.id.tabCardFavicon),
                    (TextView) card.findViewById(R.id.tabCardIcon), letter);

            ImageView thumb = card.findViewById(R.id.tabCardThumb);
            TextView big = card.findViewById(R.id.tabCardLetter);
            Bitmap bmp = tab.thumb;
            if (bmp != null && !bmp.isRecycled()) {
                bindTabThumb(thumb, bmp);
                thumb.setVisibility(View.VISIBLE);
                big.setVisibility(View.GONE);
            } else {
                thumb.setImageDrawable(null);
                thumb.setVisibility(View.GONE);
                big.setVisibility(View.VISIBLE);
                big.setText(letter);
            }

            TextView badge = card.findViewById(R.id.tabCardBadge);
            badge.setVisibility(isActive ? View.VISIBLE : View.GONE);

            ImageButton close = card.findViewById(R.id.tabCardClose);
            close.setOnClickListener(v -> closeTab(tab));

            card.setOnClickListener(v -> {
                hideTabOverview();
                switchTab(tab);
            });
            return card;
        }
    }

    /** A lapvalaszto listanezete: kompakt sorok faviconnal, cimmel, domainnel es x-szel. */
    private class TabRowAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return filteredTabs.size();
        }

        @Override
        public Object getItem(int position) {
            return filteredTabs.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View row = convertView;
            if (row == null) {
                row = LayoutInflater.from(BrowserActivity.this)
                        .inflate(R.layout.item_tab_row, parent, false);
            }
            final Tab tab = filteredTabs.get(position);
            boolean isActive = tab == active;

            TypedValue tv = new TypedValue();
            getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
            row.setBackgroundResource(isActive ? R.drawable.bg_tab_row_active : tv.resourceId);

            String letter = tabInitial(tab);
            TextView title = row.findViewById(R.id.tabRowTitle);
            title.setText(tabDisplayTitle(tab));
            title.setTextColor(getColor(isActive ? R.color.accent : R.color.text_primary));
            TextView domain = row.findViewById(R.id.tabRowDomain);
            domain.setText(tabDomain(tab));

            bindTabIcon(tab, (ImageView) row.findViewById(R.id.tabRowFavicon),
                    (TextView) row.findViewById(R.id.tabRowIcon), letter);

            ImageButton close = row.findViewById(R.id.tabRowClose);
            close.setOnClickListener(v -> closeTab(tab));

            row.setOnClickListener(v -> {
                hideTabOverview();
                switchTab(tab);
            });
            return row;
        }
    }

    // ---------------------------------------------------------------- webview

    /** Melyik laphoz tartozik a WebView (vagy null, ha mar bezart lapszorol jott visszahivas). */
    private Tab tabOf(WebView view) {
        if (view == null) {
            return null;
        }
        for (Tab t : tabs) {
            if (t.view == view) {
                return t;
            }
        }
        return null;
    }

    private class BrowserClient extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri uri = request.getUrl();
            if (uri == null) {
                return false;
            }
            Tab tab = tabOf(view);
            String scheme = uri.getScheme();
            // a sajat hibaoldal gombjai
            if ("mvp-retry".equals(scheme)) {
                retryFailedPage(tab);
                return true;
            }
            if ("mvp-home".equals(scheme)) {
                if (tab != null) {
                    tab.errorPageShowing = false;
                    tab.failedUrl = null;
                    if (tab == active) {
                        navigateTo(homePage);
                    } else {
                        tab.url = homePage;
                        tab.view.loadUrl(homePage);
                    }
                }
                return true;
            }
            if ("intent".equals(scheme)) {
                // pl. a Gmail "alkalmazas megnyitasa" gombja: a szandekolt app megnyitasa,
                // ha nincs telepítve, a linkben megadott tartalek webcim betoltese
                openIntentUri(uri.toString(), tab);
                return true;
            }
            // a file:// es content:// hivatkozasokat a WebView tolti be (helyi fajlok megnyitasa)
            if ("http".equals(scheme) || "https".equals(scheme) || "about".equals(scheme)
                    || "data".equals(scheme) || "javascript".equals(scheme) || "blob".equals(scheme)
                    || "file".equals(scheme) || "content".equals(scheme)) {
                if (tab != null && tab.privateTab && ("http".equals(scheme) || "https".equals(scheme))) {
                    handlePrivateNavigation(tab, uri);
                }
                return false;
            }
            // mailto:, tel:, market: stb. -> rendszer szinten
            openExternally(uri);
            return true;
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            super.onReceivedError(view, request, error);
            if (request == null || !request.isForMainFrame()) {
                return;
            }
            Tab tab = tabOf(view);
            if (tab == null) {
                return;
            }
            String url = request.getUrl() == null ? null : request.getUrl().toString();
            int code = error == null ? 0 : error.getErrorCode();
            showErrorPage(tab, url, code, false);
        }

        @Override
        public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
            // hibas tanusitvany: nem engedjuk tovabb, hanem ertheto uzenetet mutatunk
            handler.cancel();
            Tab tab = tabOf(view);
            if (tab == null) {
                return;
            }
            String url = error == null ? null : error.getUrl();
            showErrorPage(tab, url, 0, true);
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            Uri uri = request.getUrl();
            if (uri == null) {
                return null;
            }
            String scheme = uri.getScheme();
            if (!"http".equals(scheme) && !"https".equals(scheme)) {
                return null;
            }
            Tab tab = tabOf(view);
            String pageUrl = tab != null && tab.url != null ? tab.url : uri.toString();
            int rtype = resourceTypeOf(request);
            int action;
            long t0 = SystemClock.uptimeMillis();
            try {
                action = NativeCore.nativeShouldBlockRequestAction(uri.toString(), pageUrl, rtype);
            } catch (Throwable t) {
                action = 0;
            }
            long dt = SystemClock.uptimeMillis() - t0;
            if (action != 0) {
                Log.i(PERF_TAG, "block action=" + action + " type=" + rtype + " ms=" + dt
                        + " url=" + shortUrl(uri.toString()));
                return blockedResponse(action);
            }
            return null;
        }

        @Override
        public void onPageCommitVisible(WebView view, String url) {
            super.onPageCommitVisible(view, url);
            injectCosmetic(view, url);
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) {
            super.onPageStarted(view, url, favicon);
            // scriptlet-ek es a stilus-szabalyok mar a betoltes elejen (ha az oldal meg nem
            // letezik, a WebView eldobja; a commit es a finish utani injektalas potolja)
            injectCosmetic(view, url);
            if (favicon != null) {
                FaviconCache.put(url, favicon);
            }
            Tab tab = tabOf(view);
            if (tab == null) {
                return;
            }
            if (tab.privateTab) {
                // privat lap: a history.pushState/replaceState ne irjon a WebView elozmenyeibe
                try {
                    view.evaluateJavascript(PRIVATE_HISTORY_JS, null);
                } catch (Throwable ignored) {
                }
            }
            if (url != null && !tab.errorPageShowing) {
                // masik oldalra leptunk: a regi oldal faviconja nem ervenyes tovabb
                String oldHost = tab.url == null ? null : Uri.parse(tab.url).getHost();
                String newHost = Uri.parse(url).getHost();
                if (oldHost != null && newHost != null && !oldHost.equalsIgnoreCase(newHost)) {
                    tab.favicon = null;
                }
                tab.url = url;
            }
            if (favicon != null && !tab.errorPageShowing) {
                tab.favicon = favicon;
            }
            tab.loading = true;
            if (tab != active) {
                // hatterben toltodo lap: csak a lap allapotat kovetjuk, a lathato felulethez nem nyulunk
                refreshTabOverviewIfVisible();
                return;
            }
            // uj oldal toltodik: a korabbi oldal videolink-savja ne maradjon a tetejen
            VideoLinks.hide(videoBar);
            tab.videoBarDismissedUrl = null;
            if (tab.errorPageShowing) {
                // a sajat hibaoldalunk toltodik: ne allitsuk vissza a toltes jelzot
                updateNavButtons();
                return;
            }
            lastBackPress = 0L;
            setLoading(true);
            if (!urlBar.hasFocus()) {
                urlBar.setText(displayUrl(url));
            }
            updateNavButtons();
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            super.onPageFinished(view, url);
            Tab tab = tabOf(view);
            if (tab == null) {
                return;
            }
            tab.loading = false;
            String title = view.getTitle() == null ? "" : view.getTitle();
            if (!tab.errorPageShowing) {
                if (url != null) {
                    tab.url = url;
                }
                // helyi fajl: ha az oldalnak nincs cime, a fajl neve legyen a lap cime
                if (url != null && LocalFiles.isLocal(url) && (title.isEmpty() || title.equals(url))) {
                    title = LocalFiles.displayName(BrowserActivity.this, Uri.parse(url));
                }
                tab.title = title;
                // helyi fajlok nem kerulnek az elozmenyekbe
                if (url != null && isWebUrl(url)) {
                    if (tab.privateTab) {
                        // privat lap: nem kerul az elozmenyekbe
                        handlePrivatePageFinished(tab, url, title);
                    } else {
                        NativeCore.nativeOnPageFinished(url, title);
                    }
                }
            }
            if (tab != active) {
                // hatterben betolto tt lap: a lap listajaban frissul a cim, a felulet nem valtozik
                refreshTabOverviewIfVisible();
                return;
            }
            setLoading(false);
            if (tab.errorPageShowing || url == null) {
                return;
            }
            if (!urlBar.hasFocus()) {
                urlBar.setText(displayUrl(url));
            }
            updateNavButtons();
            if (tab.pendingSource) {
                tab.pendingSource = false;
                viewSource();
            }
            // kozmetikai szures: a reklamblokkok elrejtese (ha meg nem tortent meg)
            injectCosmetic(view, url);
            // a <video src="link"> elemek kattinthatok legyenek (a link megnyiljon)
            view.evaluateJavascript(VIDEO_LINK_JS, null);
            // a videolinkek a kepernyo tetejen is megjelennek (koppinthatol, masolhatol)
            final Tab cbTab = tab;
            view.evaluateJavascript(VideoLinks.COLLECT_JS, value -> {
                if (isFinishing() || isDestroyed() || cbTab != active) {
                    return;
                }
                updateVideoBar(url, VideoLinks.parse(decodeJsString(value)));
            });
            // a Gmail teljes kepernyos "Valtson a Gmail alkalmazasra" ajanlojanak atlepese,
            // hogy rogton a webes postafiok latszodjon
            String host = Uri.parse(url).getHost();
            if (host != null && (host.equals("mail.google.com") || host.endsWith(".mail.google.com"))) {
                view.evaluateJavascript(GMAIL_SKIP_PROMO_JS, null);
            }
            refindAfterLoad();
            refreshTabOverviewIfVisible();
            // elonezet a lapvalasztohoz (a rajzolas befejezese utan, kis kesessel)
            final Tab shotTab = tab;
            uiHandler.postDelayed(() -> {
                if (shotTab == active && tabOverview != null
                        && tabOverview.getVisibility() != View.VISIBLE) {
                    captureTabThumb(shotTab, null);
                }
            }, 450);
        }

        @Override
        public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
            super.doUpdateVisitedHistory(view, url, isReload);
            Tab tab = tabOf(view);
            if (tab == null) {
                return;
            }
            if (!tab.errorPageShowing && url != null) {
                tab.url = url;
            }
            if (tab != active || tab.errorPageShowing) {
                return;
            }
            if (!urlBar.hasFocus()) {
                urlBar.setText(displayUrl(url));
            }
            updateNavButtons();
        }
    }

    private class BrowserChrome extends WebChromeClient {
        @Override
        public void onProgressChanged(WebView view, int newProgress) {
            if (view != webView) {
                return;
            }
            if (newProgress >= 100) {
                progress.setVisibility(View.INVISIBLE);
            } else {
                progress.setProgress(newProgress);
                if (progress.getVisibility() != View.VISIBLE) {
                    progress.setVisibility(View.VISIBLE);
                }
            }
        }

        @Override
        public void onReceivedTitle(WebView view, String title) {
            Tab tab = tabOf(view);
            if (tab != null && title != null && !tab.errorPageShowing) {
                tab.title = title;
                refreshTabOverviewIfVisible();
            }
        }

        @Override
        public void onReceivedIcon(WebView view, Bitmap icon) {
            if (icon != null) {
                // az elozmenyek kepernyo is ezt hasznalja (host szerinti gyorsitotar)
                FaviconCache.put(view.getUrl(), icon);
            }
            Tab tab = tabOf(view);
            if (tab != null && icon != null && !tab.errorPageShowing) {
                tab.favicon = icon;
                refreshTabOverviewIfVisible();
            }
        }

        @Override
        public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
            return openPopupWindow(resultMsg);
        }

        @Override
        public void onCloseWindow(WebView window) {
            if (window == popupWebView) {
                closePopupWindow();
            }
        }

        @Override
        public boolean onJsPrompt(WebView view, String url, String message, String defaultValue, JsPromptResult result) {
            // az elemvalaszto (zapper) ebbol a promptbol kuld a kivalasztott szelektort
            if (message != null && message.startsWith(ZAP_PICK)) {
                final String selector = message.substring(ZAP_PICK.length()).trim();
                result.confirm("");
                handleZapperPick(view, url, selector);
                return true;
            }
            if (message != null && message.startsWith(ZAP_CANCEL)) {
                result.confirm("");
                return true;
            }
            return super.onJsPrompt(view, url, message, defaultValue, result);
        }
    }

    // ------------------------------------------------------- eloug ro ablakok

    /**
     * Uj ablakkerest (window.open, target=_blank, Google-bejelentkezes popupja)
     * sajat kis ablakban nyitja meg a fooldal felett. Az ablak fejlecben cimmel es
     * bezaro gombbal rendelkezik; a Vissza gomb, a bezaras es a window.close()
     * is bezarja. Igy a megnyito oldal el sem tunik, es a popup uzenetei (pl. a
     * Google bejelentkezesi tokenje) atjutnak a megnyito oldalnak.
     */
    private boolean openPopupWindow(Message resultMsg) {
        if (resultMsg == null || !(resultMsg.obj instanceof WebView.WebViewTransport)) {
            return false;
        }
        // csak egy eloug ro ablak legyen nyitva egyszerre
        closePopupWindow();

        final WebView popup = new WebView(this);
        applyWebSettings(popup.getSettings());
        CookieManager.getInstance().setAcceptThirdPartyCookies(popup, true);
        applyWebBackground(popup, AppPrefs.isForceDark(this));
        popup.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);

        // fejlec: cim + bezaras gomb
        final TextView titleView = new TextView(this);
        titleView.setTextColor(getColor(R.color.text_primary));
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setText(R.string.popup_title);
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(getColor(R.color.toolbar_bg));
        header.setPadding(dp(12), 0, dp(4), 0);
        header.addView(titleView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ImageButton closeBtn = new ImageButton(this);
        closeBtn.setImageResource(R.drawable.ic_close);
        closeBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        closeBtn.setColorFilter(getColor(R.color.toolbar_icon));
        closeBtn.setContentDescription(getString(R.string.close));
        TypedValue ripple = new TypedValue();
        if (getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true)) {
            closeBtn.setBackgroundResource(ripple.resourceId);
        }
        closeBtn.setOnClickListener(v -> closePopupWindow());
        header.addView(closeBtn, new LinearLayout.LayoutParams(dp(42), dp(42)));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(getColor(R.color.window_bg));
        root.addView(header, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        root.addView(popup, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        popup.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (uri == null) {
                    return false;
                }
                String scheme = uri.getScheme();
                if ("intent".equals(scheme)) {
                    openIntentUri(uri.toString(), null);
                    return true;
                }
                if ("http".equals(scheme) || "https".equals(scheme) || "about".equals(scheme)
                        || "data".equals(scheme) || "javascript".equals(scheme) || "blob".equals(scheme)) {
                    return false;
                }
                openExternally(uri);
                return true;
            }

            @Override
            public void onReceivedSslError(WebView v, SslErrorHandler handler, SslError error) {
                handler.cancel();
                toast(getString(R.string.err_ssl_body));
            }

            @Override
            public void onPageCommitVisible(WebView v, String url) {
                super.onPageCommitVisible(v, url);
                injectCosmetic(v, url);
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                // kozmetikai szures az eloug ro ablakban is
                injectCosmetic(v, url);
                // a <video src="link"> elemek kattinthatok legyenek itt is
                v.evaluateJavascript(VIDEO_LINK_JS, null);
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (uri == null) {
                    return null;
                }
                String scheme = uri.getScheme();
                if (!"http".equals(scheme) && !"https".equals(scheme)) {
                    return null;
                }
                int action;
                try {
                    action = NativeCore.nativeShouldBlockRequestAction(uri.toString(), v.getUrl(), resourceTypeOf(request));
                } catch (Throwable t) {
                    action = 0;
                }
                if (action != 0) {
                    Log.i(PERF_TAG, "block action=" + action + " type=" + resourceTypeOf(request)
                            + " ms=0 url=" + shortUrl(uri.toString()));
                    return blockedResponse(action);
                }
                return null;
            }
        });
        popup.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onReceivedTitle(WebView v, String title) {
                if (title != null && !title.isEmpty()) {
                    titleView.setText(title);
                }
            }

            @Override
            public boolean onCreateWindow(WebView v, boolean isDialog, boolean isUserGesture, Message msg) {
                return openPopupWindow(msg);
            }

            @Override
            public void onCloseWindow(WebView w) {
                if (w == popup) {
                    closePopupWindow();
                }
            }
        });

        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(root);
        dialog.setOnDismissListener(d -> {
            WebView p = popupWebView;
            popupWebView = null;
            popupDialog = null;
            if (p != null) {
                p.stopLoading();
                p.setWebChromeClient(null);
                p.setWebViewClient(new WebViewClient());
                p.destroy();
            }
        });
        Window win = dialog.getWindow();
        if (win != null) {
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        popupDialog = dialog;
        popupWebView = popup;
        dialog.show();
        if (win != null) {
            // a dialog megjelenese utan is a teljes kepernyot toltse ki
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }

        WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
        transport.setWebView(popup);
        resultMsg.sendToTarget();
        return true;
    }

    private void closePopupWindow() {
        if (popupDialog != null) {
            try {
                popupDialog.dismiss();
            } catch (Exception ignored) {
            }
        }
    }

    private void openExternally(Uri uri) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, uri);
            startActivity(intent);
        } catch (Exception e) {
            toast(getString(R.string.no_app_to_open));
        }
    }

    /**
     * intent:// hivatkozas (Chrome "intent" sema) kezelese: a szandekolt app
     * megnyitasa; ha nincs telepítve, a browser_fallback_url betoltese, ha
     * ilyen sincs, ertheto uzenet.
     */
    private void openIntentUri(String url, Tab tab) {
        try {
            Intent intent = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
            intent.addCategory(Intent.CATEGORY_BROWSABLE);
            intent.setComponent(null);
            intent.setSelector(null);
            try {
                startActivity(intent);
                return;
            } catch (Exception notInstalled) {
                String fallback = intent.getStringExtra("browser_fallback_url");
                if (fallback != null && (fallback.startsWith("http://") || fallback.startsWith("https://"))
                        && tab != null && tab.view != null && tabOf(tab.view) == tab) {
                    tab.errorPageShowing = false;
                    tab.failedUrl = null;
                    tab.url = fallback;
                    if (tab == active) {
                        urlBar.setText(displayUrl(fallback));
                    }
                    tab.view.loadUrl(fallback);
                    return;
                }
                // ha az app boltbol telepitheto, a Play Store-t probaljuk
                String pkg = intent.getPackage();
                if (pkg == null && intent.getData() != null) {
                    pkg = null;
                }
                if (pkg != null) {
                    try {
                        Intent market = new Intent(Intent.ACTION_VIEW,
                                Uri.parse("market://details?id=" + Uri.encode(pkg)));
                        market.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(market);
                        return;
                    } catch (Exception ignored) {
                    }
                }
            }
        } catch (Exception ignored) {
        }
        toast(getString(R.string.no_app_to_open));
    }

    @SuppressWarnings("deprecation")
    private void startDownload(String url, String userAgent, String contentDisposition,
                               String mimetype, long contentLength) {
        try {
            String fileName = downloadFileName(url, contentDisposition, mimetype);
            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
            request.addRequestHeader("User-Agent", userAgent);
            String cookie = CookieManager.getInstance().getCookie(url);
            if (cookie != null) {
                request.addRequestHeader("Cookie", cookie);
            }
            if (mimetype != null) {
                request.setMimeType(mimetype);
            }
            // video es kep: sajat ertesites (koppintasra a sajat nezegetoben/lejatszoban nyilik),
            // egyeb fajl: a rendszer DownloadManager ertesitese
            boolean media = DownloadReceiver.isMediaDownload(fileName, mimetype);
            // media: a rendszer ertesitese csak letoltes kozben latszik (VISIBILITY_HIDDEN-et
            // a MIUI DownloadManager nem fogad el), befejezeskor a sajatunk jelenik meg
            request.setNotificationVisibility(media
                    ? DownloadManager.Request.VISIBILITY_VISIBLE
                    : DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName);
            DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
            long downloadId = dm.enqueue(request);
            // a letoltes ID-jet elmentjuk, hogy a Letoltesek kepernyon listazhassuk
            AppPrefs.addDownload(this, downloadId);
            DownloadBar.show(this, downloadBar, fileName,
                    getColor(R.color.accent), getColor(R.color.text_secondary),
                    R.drawable.bg_url, this);
        } catch (Exception e) {
            toast(getString(R.string.download_failed));
        }
    }

    /**
     * Letoltesi fajlnev. A rendszer guessFileName-je application/octet-stream tipusnal
     * (pl. GitHub-kiadasoknal) .bin nevet ad akkor is, ha a szerver vagy az URL kiterjeszteses
     * fajlnevet ad; ilyenkor a Content-Dispositionbol (idezozjel nelkul is) vagy az URL-bol
     * vesszuk a nevet, hogy a letoltott .apk/.png stb. a helyes kiterjesztessel mentodjon.
     */
    private static String downloadFileName(String url, String contentDisposition, String mimetype) {
        String name = URLUtil.guessFileName(url, contentDisposition, mimetype);
        if (name.toLowerCase(Locale.US).endsWith(".bin")) {
            String fromCd = fileNameFromContentDisposition(contentDisposition);
            if (fromCd != null) {
                return fromCd;
            }
            String fromUrl = fileNameFromUrl(url);
            if (fromUrl != null) {
                return fromUrl;
            }
        }
        return name;
    }

    /** Fajlnev a Content-Disposition fejlecbol (a "filename=..." idezojel nelkuli alakjat is kezeli). */
    private static String fileNameFromContentDisposition(String cd) {
        if (cd == null) {
            return null;
        }
        try {
            int idx = cd.toLowerCase(Locale.US).indexOf("filename=");
            if (idx < 0) {
                return null;
            }
            String rest = cd.substring(idx + 9).trim();
            String raw;
            if (rest.startsWith("\"")) {
                int end = rest.indexOf('"', 1);
                raw = end > 1 ? rest.substring(1, end) : null;
            } else {
                int end = rest.indexOf(';');
                raw = (end >= 0 ? rest.substring(0, end) : rest).trim();
            }
            return raw == null ? null : sanitizeFileName(Uri.decode(raw));
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Az URL utolso szegmense, ha ertelmes kiterjesztese van, kulonben null. */
    private static String fileNameFromUrl(String url) {
        try {
            String last = Uri.parse(url).getLastPathSegment();
            return last == null ? null : sanitizeFileName(Uri.decode(last));
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Biztonsagos fajlnev: utvonal-elvalasztok es tiltott karakterek nelkul, 1-8 betus/szamos kiterjesztessel. */
    private static String sanitizeFileName(String raw) {
        if (raw == null) {
            return null;
        }
        String decoded = raw.trim();
        StringBuilder sb = new StringBuilder(decoded.length());
        for (int i = 0; i < decoded.length(); i++) {
            char c = decoded.charAt(i);
            if (c < 32 || c == 127 || c == '/' || c == '\\' || c == ':' || c == '*'
                    || c == '?' || c == '"' || c == '<' || c == '>' || c == '|') {
                continue;
            }
            sb.append(c);
        }
        String clean = sb.toString();
        int dot = clean.lastIndexOf('.');
        if (dot <= 0 || dot == clean.length() - 1) {
            return null;
        }
        String ext = clean.substring(dot + 1);
        if (ext.length() > 8) {
            return null;
        }
        for (int i = 0; i < ext.length(); i++) {
            if (!Character.isLetterOrDigit(ext.charAt(i))) {
                return null;
            }
        }
        String base = clean.substring(0, dot);
        if (base.length() > 100) {
            base = base.substring(0, 100);
        }
        return base + "." + ext;
    }

    // ---------------------------------------------------------------- helyi fajlok

    /** "Fajl megnyitasa": a rendszer fajlvalasztoja (Storage Access Framework). */
    private void pickFile() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_OPEN_FILE);
        } catch (Exception e) {
            toast(getString(R.string.no_file_picker));
        }
    }

    /**
     * Helyi fajl megnyitasa. Ha a WebView meg tudja jeleniteni (HTML, szoveg, JSON/XML,
     * kep, SVG), uj lapon nyitjuk; kulonben a rendszer megfelelo alkalmazasanak adjuk at.
     */
    private void openLocalUri(Uri uri) {
        if (uri == null) {
            return;
        }
        String scheme = uri.getScheme();
        if (!"content".equals(scheme) && !"file".equals(scheme)) {
            return;
        }
        if ("content".equals(scheme)) {
            // a fajlvalaszto altal adott olvasasi jog megmarad az app ujrainditasa utan is
            try {
                getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {
            }
        }
        // kep -> sajat kepnezegeto, video -> sajat videolejatszo (MP4 lejatszo)
        if (LocalFiles.isVideo(this, uri)) {
            openViewer(VideoActivity.class, uri, LocalFiles.mimeType(this, uri));
            return;
        }
        if (LocalFiles.isImage(this, uri)) {
            openViewer(ImageActivity.class, uri, LocalFiles.mimeType(this, uri));
            return;
        }
        if (LocalFiles.isRenderable(this, uri)) {
            String openUrl = uri.toString();
            if ("content".equals(scheme)) {
                // a WebView a content:// fajl alerőforrásait (pl. a kepnezet <img>-jet) nem
                // tudja betolteni; ezert gyorsitotarba masoljuk es file:// cimkent nyitjuk meg
                String cached = cacheLocalContent(uri);
                if (cached != null) {
                    openUrl = cached;
                }
            }
            openLocalTab(openUrl);
        } else {
            openLocalExternally(uri);
        }
    }

    /**
     * content:// fajl atmasolasa az app gyorsitotaraba (cache/local/<hash>/<nev>), hogy a
     * WebView file:// uton biztosan meg tudja jeleniteni. Hiba vagy 64 MB feletti meret
     * eseten null (ilyenkor marad az eredeti content:// URL).
     */
    private String cacheLocalContent(Uri uri) {
        File out = null;
        try {
            String name = LocalFiles.displayName(this, uri);
            if (name == null) {
                name = "";
            }
            name = name.replace('/', '_').replace('\\', '_').trim();
            if (name.isEmpty() || name.equals(".") || name.equals("..")) {
                name = "file";
            }
            if (name.length() > 100) {
                int dot = name.lastIndexOf('.');
                if (dot > 0 && name.length() - dot <= 12) {
                    name = name.substring(0, 100 - (name.length() - dot)) + name.substring(dot);
                } else {
                    name = name.substring(0, 100);
                }
            }
            File dir = new File(new File(getCacheDir(), "local"),
                    Integer.toHexString(uri.toString().hashCode()));
            if (!dir.exists() && !dir.mkdirs()) {
                return null;
            }
            out = new File(dir, name);
            InputStream in = getContentResolver().openInputStream(uri);
            if (in == null) {
                return null;
            }
            try (InputStream src = in; OutputStream dst = new FileOutputStream(out)) {
                byte[] buf = new byte[16 * 1024];
                long total = 0;
                int n;
                while ((n = src.read(buf)) > 0) {
                    total += n;
                    if (total > 64L * 1024 * 1024) {
                        throw new IllegalStateException("too large");
                    }
                    dst.write(buf, 0, n);
                }
            }
            return Uri.fromFile(out).toString();
        } catch (Throwable ignored) {
            if (out != null) {
                try {
                    out.delete();
                } catch (Throwable ignored2) {
                }
            }
            return null;
        }
    }

    /** Helyi fajl megnyitasa uj lapon (vagy az aktiv ures/kezdolapi lapon). */
    private void openLocalTab(String url) {
        lastBackPress = 0L;
        urlBar.clearFocus();
        if (active == null) {
            openTab(url, true, false, false);
        } else if (isBlankTab(active)) {
            active.errorPageShowing = false;
            active.failedUrl = null;
            active.pendingSource = false;
            active.url = url;
            if (webView != null) {
                webView.loadUrl(url);
            }
        } else if (openTab(url, true, false, false) == null) {
            // betelt a lapkeret: az aktiv lapban nyitjuk meg
            navigateTo(url);
        }
    }

    /** Helyi kep vagy video megnyitasa a sajat nezegetoben (ImageActivity / VideoActivity). */
    private void openViewer(Class<?> activityClass, Uri uri, String mime) {
        try {
            Intent i = new Intent(this, activityClass);
            i.setAction(Intent.ACTION_VIEW);
            i.setDataAndType(uri, TextUtils.isEmpty(mime) ? "*/*" : mime);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(i);
        } catch (Exception e) {
            toast(getString(R.string.no_app_to_open));
        }
    }

    /** Nem megjelenitheto helyi fajl (PDF, DOCX, ZIP...) atadasa a megfelelo alkalmazasnak. */
    private void openLocalExternally(Uri uri) {
        try {
            String mime = LocalFiles.mimeType(this, uri);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, TextUtils.isEmpty(mime) ? "*/*" : mime);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(i, getString(R.string.open_file_with)));
        } catch (Exception e) {
            toast(getString(R.string.no_app_to_open));
        }
    }

    // ---------------------------------------------------------------- baratsagos hibaoldal

    /** Van-e aktualis internetkapcsolat (Wi-Fi vagy mobiladat). */
    private boolean hasInternet() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return true;
            }
            Network n = cm.getActiveNetwork();
            if (n == null) {
                return false;
            }
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Exception e) {
            return true;
        }
    }

    /**
     * Ha az oldal nem toltheto be (nincs net, ismeretlen cim, idotullepes, hibas
     * tanusitvany), a WebView angol hibasorzata helyett egy ertheto magyar
     * oldalt mutatunk "Ujraprob alas" es "Kezdolap" gombokkal.
     */
    private void showErrorPage(Tab tab, String url, int errorCode, boolean ssl) {
        if (isFinishing() || isDestroyed() || tab == null || tab.view == null || tabOf(tab.view) != tab) {
            return;
        }
        if (url != null && !url.isEmpty()) {
            tab.failedUrl = url;
            tab.url = url;
        }
        String shownUrl = url == null ? "" : url;
        if (shownUrl.length() > 400) {
            shownUrl = shownUrl.substring(0, 400) + "…";
        }
        int titleRes;
        int bodyRes;
        if (ssl) {
            titleRes = R.string.err_ssl_title;
            bodyRes = R.string.err_ssl_body;
        } else if (!hasInternet()) {
            titleRes = R.string.err_offline_title;
            bodyRes = R.string.err_offline_body;
        } else if (errorCode == WebViewClient.ERROR_HOST_LOOKUP) {
            titleRes = R.string.err_host_title;
            bodyRes = R.string.err_host_body;
        } else if (errorCode == WebViewClient.ERROR_TIMEOUT) {
            titleRes = R.string.err_timeout_title;
            bodyRes = R.string.err_timeout_body;
        } else if (errorCode == WebViewClient.ERROR_CONNECT) {
            titleRes = R.string.err_connect_title;
            bodyRes = R.string.err_connect_body;
        } else {
            titleRes = R.string.err_generic_title;
            bodyRes = R.string.err_generic_body;
        }
        tab.errorPageShowing = true;
        tab.loading = false;
        tab.title = getString(titleRes);
        tab.favicon = null;
        refreshTabOverviewIfVisible();
        String html = buildErrorHtml(getString(titleRes), getString(bodyRes), shownUrl,
                tab.failedUrl != null && !tab.failedUrl.isEmpty());
        tab.view.loadDataWithBaseURL(null, html, "text/html", "utf-8", null);
        if (tab == active) {
            setLoading(false);
            progress.setVisibility(View.INVISIBLE);
            updateNavButtons();
        }
    }

    private void retryFailedPage(Tab tab) {
        if (tab == null || tab.view == null || tab.failedUrl == null || tab.failedUrl.isEmpty()
                || tabOf(tab.view) != tab) {
            return;
        }
        tab.errorPageShowing = false;
        tab.url = tab.failedUrl;
        if (tab == active) {
            lastBackPress = 0L;
            urlBar.setText(displayUrl(tab.failedUrl));
        }
        tab.view.loadUrl(tab.failedUrl);
    }

    private String buildErrorHtml(String title, String body, String url, boolean canRetry) {
        String css = ":root{color-scheme:light dark}"
                + "body{margin:0;font:15px/1.55 system-ui,-apple-system,'Segoe UI',Roboto,sans-serif;background:#ffffff;color:#202124;display:flex;justify-content:center;padding:40px 22px}"
                + ".card{max-width:420px;width:100%}"
                + ".ico{width:56px;height:56px;border-radius:50%;background:rgba(234,67,53,.12);color:#d93025;display:flex;align-items:center;justify-content:center;margin-bottom:18px}"
                + ".ico svg{width:30px;height:30px;display:block}"
                + "h1{font-size:21px;line-height:1.3;margin:0 0 8px;font-weight:600}"
                + "p{margin:0 0 18px;color:#5f6368}"
                + ".url{font:12.5px/1.45 ui-monospace,SFMono-Regular,Menlo,Consolas,monospace;background:#f1f3f4;border-radius:10px;padding:10px 12px;word-break:break-all;color:#3c4043;margin-bottom:22px}"
                + ".lbl{display:block;font:600 10.5px/1.4 system-ui,sans-serif;text-transform:uppercase;letter-spacing:.06em;color:#80868b;margin-bottom:4px}"
                + "a.btn{display:block;text-align:center;text-decoration:none;border-radius:22px;padding:12px 18px;font-weight:600;font-size:15px;margin-bottom:10px;-webkit-tap-highlight-color:transparent}"
                + "a.primary{background:#1a73e8;color:#ffffff}"
                + "a.secondary{background:transparent;color:#1a73e8;border:1px solid #dadce0;font-weight:500}"
                + "a.btn:active{opacity:.75}"
                + "@media (prefers-color-scheme:dark){"
                + "body{background:#0f1012;color:#e8eaed}"
                + ".ico{background:rgba(242,139,130,.16);color:#f28b82}"
                + "p{color:#9aa0a6}"
                + ".url{background:#1f2124;color:#c9cdd3}"
                + "a.primary{background:#8ab4f8;color:#0f1012}"
                + "a.secondary{color:#8ab4f8;border-color:#3c4043}}";
        StringBuilder sb = new StringBuilder(4096);
        sb.append("<!DOCTYPE html><html lang=\"hu\"><head><meta charset=\"utf-8\">")
          .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
          .append("<title>").append(escapeHtml(title)).append("</title>")
          .append("<style>").append(css).append("</style></head><body><div class=\"card\">")
          .append("<div class=\"ico\"><svg viewBox=\"0 0 24 24\" fill=\"currentColor\">")
          .append("<path d=\"M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm1 15h-2v-2h2v2zm0-4h-2V7h2v6z\"/>")
          .append("</svg></div>")
          .append("<h1>").append(escapeHtml(title)).append("</h1>")
          .append("<p>").append(escapeHtml(body)).append("</p>");
        if (url != null && !url.isEmpty()) {
            sb.append("<div class=\"url\"><span class=\"lbl\">")
              .append(escapeHtml(getString(R.string.err_url_label)))
              .append("</span>").append(escapeHtml(url)).append("</div>");
        }
        if (canRetry) {
            sb.append("<a class=\"btn primary\" href=\"").append(RETRY_URL).append("\">")
              .append(escapeHtml(getString(R.string.err_retry))).append("</a>");
        }
        sb.append("<a class=\"btn secondary\" href=\"").append(HOME_URL).append("\">")
          .append(escapeHtml(getString(R.string.err_home))).append("</a>");
        sb.append("</div></body></html>");
        return sb.toString();
    }

    private static String escapeHtml(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&': sb.append("&amp;"); break;
                case '<': sb.append("&lt;"); break;
                case '>': sb.append("&gt;"); break;
                case '"': sb.append("&quot;"); break;
                case '\'': sb.append("&#39;"); break;
                default: sb.append(c);
            }
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------- hosszu nyomas linken

    @Override
    public void onCreateContextMenu(ContextMenu menu, View v, ContextMenu.ContextMenuInfo menuInfo) {
        super.onCreateContextMenu(menu, v, menuInfo);
        if (v != webView) {
            return;
        }
        WebView.HitTestResult hit = webView.getHitTestResult();
        if (hit == null) {
            return;
        }
        int type = hit.getType();
        if (type != WebView.HitTestResult.SRC_ANCHOR_TYPE
                && type != WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
            return;
        }
        String link = hit.getExtra();
        if (link == null || link.isEmpty()) {
            return;
        }
        contextLink = link;
        String shown = link.length() > 60 ? link.substring(0, 60) + "…" : link;
        menu.setHeaderTitle(shown);
        menu.add(Menu.NONE, CTX_OPEN_NEW_TAB, 0, R.string.ctx_open_new_tab);
        menu.add(Menu.NONE, CTX_COPY_LINK, 1, R.string.ctx_copy_link);
        menu.add(Menu.NONE, CTX_SHARE_LINK, 2, R.string.ctx_share_link);
    }

    @Override
    public boolean onContextItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == CTX_OPEN_NEW_TAB && contextLink != null) {
            String link = NativeCore.nativeResolveInputEx(contextLink, homePage, AppPrefs.getSearchPrefix(this));
            boolean priv = AppPrefs.isPrivateDefault(this) || (active != null && active.privateTab);
            openTab(link, true, false, priv);
            return true;
        }
        if (id == CTX_COPY_LINK && contextLink != null) {
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("link", contextLink));
                    toast(getString(R.string.link_copied));
                }
            } catch (Exception ignored) {
            }
            return true;
        }
        if (id == CTX_SHARE_LINK && contextLink != null) {
            try {
                Intent send = new Intent(Intent.ACTION_SEND);
                send.setType("text/plain");
                send.putExtra(Intent.EXTRA_TEXT, contextLink);
                startActivity(Intent.createChooser(send, getString(R.string.share_subject)));
            } catch (Exception e) {
                toast(getString(R.string.no_app_to_open));
            }
            return true;
        }
        return super.onContextItemSelected(item);
    }

    // ---------------------------------------------------------------- menu

    private static void addMenuItem(List<Integer> ids, List<String> labels, int id, String label) {
        ids.add(id);
        labels.add(label);
    }

    /**
     * Fo menu: gorgetheto listas dialogus (sok menupont miatt), az eppen aktualis
     * allapotokhoz igazodo feliratokkal (konyvjelzo, kivetel, savszuro, asztali nezet).
     */
    private void showMenu(View anchor) {
        final List<Integer> ids = new ArrayList<>();
        final List<String> labels = new ArrayList<>();

        boolean blocking = false;
        try {
            blocking = NativeCore.nativeIsBlockingEnabled();
        } catch (Throwable ignored) {
        }
        final String pageUrl = currentMenuUrl();
        String host = hostOf(pageUrl);
        boolean exempt = false;
        boolean bookmarked = false;
        if (pageUrl != null) {
            try {
                exempt = NativeCore.nativeIsSiteExempt(pageUrl);
            } catch (Throwable ignored) {
            }
            try {
                bookmarked = NativeCore.nativeIsBookmarked(pageUrl);
            } catch (Throwable ignored) {
            }
        }
        boolean desktop = AppPrefs.isDesktopMode(this);

        addMenuItem(ids, labels, MENU_NEW_TAB, getString(R.string.menu_new_tab));
        addMenuItem(ids, labels, MENU_NEW_PRIVATE_TAB, getString(R.string.menu_new_private_tab));
        addMenuItem(ids, labels, MENU_HOME, getString(R.string.menu_home));
        addMenuItem(ids, labels, MENU_HISTORY, getString(R.string.menu_history));
        addMenuItem(ids, labels, MENU_BOOKMARKS, getString(R.string.menu_bookmarks));
        addMenuItem(ids, labels, MENU_DOWNLOADS, getString(R.string.menu_downloads));
        addMenuItem(ids, labels, MENU_OPEN_FILE, getString(R.string.menu_open_file));
        if (pageUrl != null) {
            addMenuItem(ids, labels, MENU_BOOKMARK_TOGGLE,
                    getString(bookmarked ? R.string.menu_bookmark_remove : R.string.menu_bookmark_add));
        }
        addMenuItem(ids, labels, MENU_BLOCKING,
                getString(blocking ? R.string.menu_blocking_on : R.string.menu_blocking_off));
        if (host != null) {
            addMenuItem(ids, labels, MENU_SITE_EXEMPT,
                    getString(exempt ? R.string.menu_site_exempt_off : R.string.menu_site_exempt_on));
        }
        if (pageUrl != null) {
            addMenuItem(ids, labels, MENU_ZAPPER, getString(R.string.menu_zapper));
            addMenuItem(ids, labels, MENU_READER, getString(R.string.menu_reader));
        }
        addMenuItem(ids, labels, MENU_DESKTOP,
                getString(desktop ? R.string.menu_desktop_off : R.string.menu_desktop_on));
        addMenuItem(ids, labels, MENU_FIND, getString(R.string.menu_find));
        addMenuItem(ids, labels, MENU_LOGIN, getString(R.string.menu_login));
        addMenuItem(ids, labels, MENU_SOURCE, getString(R.string.menu_source));
        addMenuItem(ids, labels, MENU_SHARE, getString(R.string.menu_share));
        addMenuItem(ids, labels, MENU_SETTINGS, getString(R.string.menu_settings));
        addMenuItem(ids, labels, MENU_FILTERS, getString(R.string.menu_filters));
        addMenuItem(ids, labels, MENU_ABOUT, getString(R.string.menu_about));
        addMenuItem(ids, labels, MENU_CHECK_UPDATE, getString(R.string.menu_check_update));

        String[] items = labels.toArray(new String[0]);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setItems(items, (d, which) -> onMenuAction(ids.get(which)))
                .create();
        dialog.show();
        if (dialog.getListView() != null) {
            try {
                dialog.getListView().setVerticalScrollBarEnabled(true);
                dialog.getListView().setScrollbarFadingEnabled(false);
            } catch (Throwable ignored) {
            }
        }
    }

    /** A menubol valaszthato muvelet vegrehajtasa. */
    private void onMenuAction(int id) {
        switch (id) {
            case MENU_NEW_TAB:
                openTab(homePage, true, false);
                return;
            case MENU_NEW_PRIVATE_TAB:
                openTab(homePage, true, false, true);
                return;
            case MENU_HOME:
                navigateTo(homePage);
                return;
            case MENU_HISTORY:
                showHistory();
                return;
            case MENU_BOOKMARKS:
                startActivityForResult(new Intent(this, BookmarksActivity.class), REQ_BOOKMARKS);
                return;
            case MENU_DOWNLOADS:
                openDownloads();
                return;
            case MENU_OPEN_FILE:
                pickFile();
                return;
            case MENU_BOOKMARK_TOGGLE:
                toggleBookmark();
                return;
            case MENU_BLOCKING: {
                boolean now = !NativeCore.nativeIsBlockingEnabled();
                NativeCore.nativeSetBlockingEnabled(now);
                toast(getString(now ? R.string.menu_blocking_on : R.string.menu_blocking_off));
                // az aktualis oldal ujratoltese, hogy a blokkolas/kozmetika azonnal ervenyesuljon
                if (webView != null) {
                    webView.reload();
                }
                return;
            }
            case MENU_SITE_EXEMPT:
                toggleSiteExempt();
                return;
            case MENU_ZAPPER:
                startZapper();
                return;
            case MENU_READER:
                openReader();
                return;
            case MENU_DESKTOP: {
                boolean now = !AppPrefs.isDesktopMode(this);
                AppPrefs.setDesktopMode(this, now);
                applySettingsNow(true);
                toast(getString(now ? R.string.menu_desktop_on : R.string.menu_desktop_off));
                return;
            }
            case MENU_FIND:
                openPageFind();
                return;
            case MENU_LOGIN:
                navigateTo(LOGIN_PAGE);
                return;
            case MENU_SOURCE:
                viewSource();
                return;
            case MENU_SHARE:
                shareCurrentPage();
                return;
            case MENU_SETTINGS:
                startActivityForResult(new Intent(this, SettingsActivity.class), REQ_SETTINGS);
                return;
            case MENU_FILTERS:
                startActivityForResult(new Intent(this, FilterSettingsActivity.class), REQ_FILTERS);
                return;
            case MENU_ABOUT:
                showAbout();
                return;
            case MENU_CHECK_UPDATE:
                checkForUpdates(true);
                return;
            default:
        }
    }

    /** Az aktiv lap oldalanak URL-je a menuhöz (hibaoldal, ures oldal eseten null). */
    private String currentMenuUrl() {
        if (webView == null || isErrorPage()) {
            return null;
        }
        String u = webView.getUrl();
        if (u == null || u.isEmpty() || u.startsWith("about:") || u.startsWith("data:")
                || u.startsWith("javascript:")) {
            return null;
        }
        if (isHomeUrl(u)) {
            return null;
        }
        return u;
    }

    private static String hostOf(String url) {
        if (url == null) {
            return null;
        }
        try {
            String h = Uri.parse(url).getHost();
            return (h == null || h.isEmpty()) ? null : h;
        } catch (Exception e) {
            return null;
        }
    }

    /** Az aktiv oldal konyvjelzojenek be- vagy kikapcsolasa. */
    private void toggleBookmark() {
        String url = currentMenuUrl();
        if (url == null) {
            return;
        }
        try {
            if (NativeCore.nativeIsBookmarked(url)) {
                NativeCore.nativeRemoveBookmark(url);
                toast(getString(R.string.bookmarks_removed));
            } else {
                String title = active != null && active.title != null ? active.title : "";
                NativeCore.nativeAddBookmark(url, title);
                toast(getString(R.string.bookmarks_added));
            }
        } catch (Throwable t) {
            toast(getString(R.string.bookmarks_failed));
        }
    }

    /** Az aktiv oldal hostjanak felvetele a kivetelek koze / levetel onnan. */
    private void toggleSiteExempt() {
        String url = currentMenuUrl();
        if (url == null) {
            return;
        }
        boolean nowExempt = false;
        try {
            boolean want = !NativeCore.nativeIsSiteExempt(url);
            nowExempt = NativeCore.nativeSetSiteExempt(url, want);
        } catch (Throwable ignored) {
        }
        toast(getString(nowExempt ? R.string.site_exempt_added : R.string.site_exempt_removed));
        if (webView != null) {
            webView.reload();
        }
    }

    /** Olvasomod megnyitasa az aktualis oldalhoz. */
    private void openReader() {
        String url = currentMenuUrl();
        if (url == null) {
            toast(getString(R.string.reader_no_text));
            return;
        }
        Intent i = new Intent(this, ReaderActivity.class);
        i.putExtra(ReaderActivity.EXTRA_URL, url);
        startActivity(i);
    }

    /** Elemvalaszto (zapper) inditasa: a kovetkezo koppintas elemet rejt el az oldalon. */
    private void startZapper() {
        String url = currentMenuUrl();
        if (url == null || webView == null) {
            toast(getString(R.string.zapper_failed));
            return;
        }
        toast(getString(R.string.zapper_on));
        try {
            webView.evaluateJavascript(ZAPPER_JS, null);
        } catch (Throwable ignored) {
        }
    }

    /** Az elemvalaszto altal kivalasztott szelektor mentese es az oldal ujratoltese. */
    private void handleZapperPick(WebView view, String url, String selector) {
        if (view == null || selector == null || selector.isEmpty() || selector.length() > 400) {
            return;
        }
        final Tab tab = tabOf(view);
        if (tab == null || tab.view != view) {
            return;
        }
        final String pageUrl = (url != null && !url.isEmpty()) ? url : tab.url;
        boolean ok = false;
        try {
            ok = NativeCore.nativeAddUserCosmetic(pageUrl, selector);
        } catch (Throwable ignored) {
        }
        toast(getString(ok ? R.string.zapper_added : R.string.zapper_failed));
        if (ok) {
            view.reload();
        }
    }

    // ---------------------------------------------------------------- oldal forrasa

    /** A betoltott oldal HTML forrasanak megnyitasa kulon kepernyon. */
    private void viewSource() {
        final String url = webView == null ? null : webView.getUrl();
        if (isErrorPage() || url == null || url.isEmpty() || url.startsWith("about:")
                || url.startsWith("data:")) {
            toast(getString(R.string.source_not_loaded));
            return;
        }
        // A megjelenitett oldal HTML-je (a DOM szerializalt valtozata, a
        // scriptek altal modositott tartalommal egyutt). A nagy szoveg
        // dekodolasa es kiirasa hatterszalagon tortenik, hogy a fo szal
        // ne akadjon meg.
        webView.evaluateJavascript(
                "(function(){try{return document.documentElement?document.documentElement.outerHTML:'';}catch(e){return '';}})()",
                value -> new Thread(() -> {
                    String source = decodeJsString(value);
                    if (source == null || source.trim().isEmpty()) {
                        runOnUiThread(() -> {
                            if (!isFinishing() && !isDestroyed()) {
                                toast(getString(R.string.source_empty));
                            }
                        });
                        return;
                    }
                    openSourceScreen(source, url);
                }, "mvp-source-grab").start());
    }

    /** Hatterszalrol hivva: kiirja a forrast a gyorsitotar egy fajljaba, es a fo szalon megnyitja. */
    private void openSourceScreen(String source, String url) {
        final Intent intent = new Intent(this, SourceActivity.class);
        try {
            byte[] bytes = source.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            java.io.File file = new java.io.File(getCacheDir(), "view-source.html");
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(file)) {
                out.write(bytes);
            }
            // Az oldal-paneel is ezt a mar betoltott tartalmat kapja (nincs uj keres,
            // nincs uj session): a SourceActivity ebbol jeleniti meg az oldalt.
            java.io.File pageFile = new java.io.File(getCacheDir(), "view-source-page.html");
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(pageFile)) {
                out.write(bytes);
            }
            intent.putExtra(SourceActivity.EXTRA_FILE, file.getAbsolutePath());
            intent.putExtra(SourceActivity.EXTRA_PAGE_FILE, pageFile.getAbsolutePath());
            intent.putExtra(SourceActivity.EXTRA_URL, url);
        } catch (Exception e) {
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) {
                    toast(getString(R.string.source_empty));
                }
            });
            return;
        }
        runOnUiThread(() -> {
            if (!isFinishing() && !isDestroyed()) {
                startActivity(intent);
            }
        });
    }

    /** evaluateJavascript eredmenye JSON stringkent erkezik (vagy "null"). */
    private static String decodeJsString(String value) {
        if (value == null || value.equals("null")) {
            return null;
        }
        try {
            return new JSONArray("[" + value + "]").getString(0);
        } catch (Exception e) {
            return null;
        }
    }

    private void shareCurrentPage() {
        boolean err = isErrorPage();
        String url = (err && active != null && active.failedUrl != null)
                ? active.failedUrl : (webView == null ? null : webView.getUrl());
        if (url == null) {
            url = homePage;
        }
        // az oldal cimevel egyutt megosztva a fogado app (pl. level) szepen megjeleniti
        String title = (!err && webView != null) ? webView.getTitle() : null;
        String text = (title != null && !title.isEmpty() && !title.equals(url)) ? title + "\n" + url : url;
        try {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_SUBJECT, title == null ? "" : title);
            send.putExtra(Intent.EXTRA_TEXT, text);
            startActivity(Intent.createChooser(send, getString(R.string.share_subject)));
        } catch (Exception e) {
            toast(getString(R.string.no_app_to_open));
        }
    }

    /**
     * Az erőforrás típusa a blokkoláshoz: a WebView kérésének fejléceiből
     * (Sec-Fetch-Dest, Accept) következtetünk; ismeretlen esetben "other".
     */
    private static int resourceTypeOf(WebResourceRequest request) {
        if (request.isForMainFrame()) {
            return 0; // document
        }
        Map<String, String> h = request.getRequestHeaders();
        String dest = h == null ? null : h.get("Sec-Fetch-Dest");
        String type = dest == null ? "" : dest.toLowerCase(Locale.ROOT);
        switch (type) {
            case "script":
            case "worker":
            case "sharedworker":
                return 2;
            case "style":
                return 4;
            case "image":
                return 3;
            case "iframe":
            case "frame":
            case "embed":
            case "object":
                return 1;
            case "font":
                return 6;
            case "video":
            case "audio":
            case "track":
                return 7;
            case "empty":
                return 5;
            default:
                break;
        }
        String accept = h == null ? "" : String.valueOf(h.get("Accept")).toLowerCase(Locale.ROOT);
        if (accept.startsWith("image/")) {
            return 3;
        }
        if (accept.startsWith("text/css")) {
            return 4;
        }
        if (accept.contains("text/html")) {
            return 1;
        }
        if (accept.contains("javascript")) {
            return 2;
        }
        if (accept.contains("font/")) {
            return 6;
        }
        return 9; // other
    }

    /** Az URL rovidebb, naplozasra alkalmas alakja (sema nelkul, hosszra vagva). */
    private static String shortUrl(String url) {
        if (url == null) {
            return "";
        }
        String s = url;
        int p = s.indexOf("://");
        if (p >= 0) {
            s = s.substring(p + 3);
        }
        if (s.length() > 80) {
            s = s.substring(0, 80) + "...";
        }
        return s;
    }

    /**
     * Kozmetikai szűrő (stilus-szabalyok, scriptlet-ek, sutisav-kezeles) injektálása
     * az oldalba, ha a sávszűrő aktív. A naploba bekerul az epites es a kiértékelés ideje.
     */
    private void injectCosmetic(WebView view, String url) {
        if (view == null || url == null || url.isEmpty() || url.startsWith("about:")
                || url.startsWith("data:") || url.startsWith("javascript:") || LocalFiles.isLocal(url)) {
            return;
        }
        boolean blocking;
        try {
            blocking = NativeCore.nativeIsBlockingEnabled();
        } catch (Throwable t) {
            return;
        }
        if (!blocking) {
            return;
        }
        long t0 = SystemClock.uptimeMillis();
        try {
            String script = NativeCore.nativeCosmeticScript(url);
            long t1 = SystemClock.uptimeMillis();
            if (script != null && !script.isEmpty()) {
                view.evaluateJavascript(script, null);
                long t2 = SystemClock.uptimeMillis();
                Log.i(PERF_TAG, "cosmetic build=" + (t1 - t0) + "ms evaluate=" + (t2 - t1)
                        + "ms len=" + script.length() + " url=" + shortUrl(url));
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * A blokkolt keres helyett visszaadott valasz a blokkolasi muvelet szerint:
     * 1 = ures 204 (HTML), 2 = ures JS 200, 3 = 1x1 GIF 200, 4 = ures text/plain 200,
     * 5 = {} JSON 200, 6 = ures CSS 200, egyebkent ures 204.
     */
    private static WebResourceResponse blockedResponse(int action) {
        Map<String, String> headers = new HashMap<>();
        headers.put("Access-Control-Allow-Origin", "*");
        try {
            switch (action) {
                case 2:
                    return new WebResourceResponse("application/javascript", "utf-8", 200, "OK",
                            headers, new ByteArrayInputStream(new byte[0]));
                case 3:
                    return new WebResourceResponse("image/gif", "utf-8", 200, "OK",
                            headers, new ByteArrayInputStream(Base64.decode(GIF_1X1_B64, Base64.DEFAULT)));
                case 4:
                    return new WebResourceResponse("text/plain", "utf-8", 200, "OK",
                            headers, new ByteArrayInputStream(new byte[0]));
                case 5:
                    return new WebResourceResponse("application/json", "utf-8", 200, "OK",
                            headers, new ByteArrayInputStream("{}".getBytes("UTF-8")));
                case 6:
                    return new WebResourceResponse("text/css", "utf-8", 200, "OK",
                            headers, new ByteArrayInputStream(new byte[0]));
                case 1:
                default:
                    return new WebResourceResponse("text/plain", "utf-8", 204, "No Content",
                            headers, new ByteArrayInputStream(new byte[0]));
            }
        } catch (Throwable t) {
            return new WebResourceResponse("text/plain", "utf-8", 204, "No Content",
                    headers, new ByteArrayInputStream(new byte[0]));
        }
    }

    /** Privat lap oldalvaltasa: a history-muveletek letiltasa az uj oldalban. */
    private void handlePrivateNavigation(Tab tab, Uri uri) {
        if (tab == null || tab.view == null) {
            return;
        }
        try {
            tab.view.evaluateJavascript(PRIVATE_HISTORY_JS, null);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Privat lap betoltese kesz: nem irunk elozmenyt, a history-muveleteket
     * ujra letiltjuk (az oldal sajat scriptjei is modosithattak volna).
     */
    private void handlePrivatePageFinished(Tab tab, String url, String title) {
        if (tab == null || tab.view == null) {
            return;
        }
        try {
            tab.view.evaluateJavascript(PRIVATE_HISTORY_JS, null);
        } catch (Throwable ignored) {
        }
    }

    /**
     * A nyitott (nem privat) lapok mentese az AppPrefs-ba, hogy az app ujrainditasa
     * utan visszaalljanak. Csak a http/https lapokat mentjuk; privat lap nem kerul bele.
     */
    private void saveSession() {
        try {
            JSONArray arr = new JSONArray();
            for (Tab t : tabs) {
                if (t.privateTab || t.view == null) {
                    continue;
                }
                String u = t.url;
                // a weboldalak mellett a content:// helyi fajlok is menthetoek (a fajlvalaszto
                // altal adott tartos olvasasi jog miatt ujrainditas utan is megnyilnak)
                if (u == null || !(isWebUrl(u) || u.startsWith("content://"))) {
                    continue;
                }
                JSONObject o = new JSONObject();
                o.put("u", u);
                if (!TextUtils.isEmpty(t.title)) {
                    o.put("t", t.title);
                }
                if (t == active) {
                    o.put("a", true);
                }
                arr.put(o);
            }
            if (arr.length() == 0) {
                AppPrefs.clearSession(this);
            } else {
                AppPrefs.setSession(this, arr.toString());
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Az elozo munkamenet lapjainak visszaallitasa. Visszaadja, hogy tortent-e
     * visszaallitas (ha igen, nem nyitunk kulon kezdolapot).
     */
    private boolean restoreSession() {
        String json = null;
        try {
            json = AppPrefs.getSession(this);
        } catch (Throwable ignored) {
        }
        if (json == null || json.isEmpty()) {
            return false;
        }
        JSONArray arr;
        try {
            arr = new JSONArray(json);
        } catch (Throwable t) {
            return false;
        }
        Tab activeTab = null;
        Tab firstTab = null;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) {
                continue;
            }
            String u = o.optString("u", "");
            if (!(isWebUrl(u) || u.startsWith("content://"))) {
                continue;
            }
            Tab t = openTab(u, false, false, false);
            if (t == null) {
                break;
            }
            String title = o.optString("t", "");
            if (!title.isEmpty()) {
                t.title = title;
            }
            if (firstTab == null) {
                firstTab = t;
            }
            if (o.optBoolean("a", false)) {
                activeTab = t;
            }
        }
        if (firstTab == null) {
            return false;
        }
        switchTab(activeTab != null ? activeTab : firstTab);
        return true;
    }

    private void showAbout() {
        String text = getString(R.string.about_text, UpdateChecker.currentVersion(this),
                NativeCore.nativeVersion(), NativeCore.nativeBlockedCount());
        text += "\n" + NativeCore.nativeFilterInfo();
        new AlertDialog.Builder(this)
                .setTitle(R.string.about_title)
                .setMessage(text)
                .setPositiveButton(R.string.close, null)
                .show();
    }

    // ---------------------------------------------------------------- automatikus frissites

    /** Inditaskori csendes frissitesellenorzes (ha be van kapcsolva es nem volt mostanaban). */
    private void maybeAutoCheckUpdate() {
        try {
            if (!AppPrefs.isAutoUpdateEnabled(this)) {
                return;
            }
            long now = System.currentTimeMillis();
            long last = AppPrefs.getUpdateLastCheck(this);
            if (last > 0 && now >= last && now - last < UPDATE_AUTO_INTERVAL_MS) {
                return;
            }
            checkForUpdates(false);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Frissites ellenorzese a GitHubon. Kezi ellenorzesnel mindig jelez (toast),
     * automatikusnal csak akkor, ha ujabb verzio van es nem halasztotta el a felhasznalo.
     */
    private void checkForUpdates(final boolean manual) {
        if (updateCheckRunning || isFinishing() || isDestroyed()) {
            return;
        }
        updateCheckRunning = true;
        if (manual) {
            toast(getString(R.string.update_checking));
        }
        new Thread(() -> {
            UpdateChecker.Release rel = null;
            boolean failed = false;
            try {
                rel = UpdateChecker.fetchLatest(BrowserActivity.this);
            } catch (Throwable t) {
                failed = true;
            }
            final UpdateChecker.Release frel = rel;
            final boolean ffailed = failed;
            runOnUiThread(() -> {
                updateCheckRunning = false;
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                long now = System.currentTimeMillis();
                if (!manual) {
                    AppPrefs.setUpdateLastCheck(BrowserActivity.this, now);
                }
                String cur = UpdateChecker.currentVersion(BrowserActivity.this);
                if (ffailed || frel == null) {
                    if (manual) {
                        toast(getString(R.string.update_check_failed));
                    }
                    return;
                }
                if (UpdateChecker.isNewer(frel, cur)) {
                    if (!manual) {
                        String skip = AppPrefs.getUpdateSkipTag(BrowserActivity.this);
                        long st = AppPrefs.getUpdateSkipTime(BrowserActivity.this);
                        if (frel.tag.equals(skip) && st > 0 && now >= st && now - st < UPDATE_SNOOZE_MS) {
                            return;
                        }
                    }
                    showUpdateDialog(frel, cur);
                } else if (manual) {
                    toast(getString(R.string.update_check_latest, cur));
                }
            });
        }, "update-check").start();
    }

    /** "Uj verzio erheto el" ablak a kiadasi jegyzetekkel es a Frissites/Kesobb gombokkal. */
    private void showUpdateDialog(final UpdateChecker.Release rel, String current) {
        String notes = rel.body == null ? "" : rel.body.trim();
        if (notes.length() > 4000) {
            notes = notes.substring(0, 4000) + "…";
        }
        if (notes.isEmpty()) {
            notes = getString(R.string.update_notes_empty);
        }
        String msg = getString(R.string.update_message, current, rel.version(), notes);
        new AlertDialog.Builder(this)
                .setTitle(R.string.update_title)
                .setMessage(msg)
                .setPositiveButton(R.string.update_now, (dlg, w) -> startUpdateDownload(rel))
                .setNegativeButton(R.string.update_later,
                        (dlg, w) -> AppPrefs.setUpdateSkipped(BrowserActivity.this, rel.tag))
                .setOnCancelListener(dlg -> AppPrefs.setUpdateSkipped(BrowserActivity.this, rel.tag))
                .show();
    }

    /** Az uj APK letoltese (folyamatjelzovel), majd telepitese. */
    private void startUpdateDownload(final UpdateChecker.Release rel) {
        if (updateDownloading) {
            return;
        }
        updateDownloading = true;
        updateCancelRequested = false;
        final File dest = new File(new File(getCacheDir(), "update"), "mvpbrowser.apk");

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        box.setPadding(pad, dp(12), pad, dp(4));
        final TextView label = new TextView(this);
        label.setText(getString(R.string.update_downloading, 0));
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        label.setTextColor(getColor(R.color.text_primary));
        box.addView(label);
        final ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setProgress(0);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(12);
        box.addView(bar, blp);
        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(R.string.update_title)
                .setView(box)
                .setNegativeButton(R.string.update_cancel, (d, w) -> updateCancelRequested = true)
                .setOnCancelListener(d -> updateCancelRequested = true)
                .create();
        updateProgressDialog = dlg;
        dlg.show();

        new Thread(() -> {
            boolean ok = true;
            boolean corrupt = false;
            boolean cancelled = false;
            try {
                UpdateChecker.download(BrowserActivity.this, rel, dest, new UpdateChecker.ProgressListener() {
                    @Override
                    public void onProgress(long done, long total, int percent) {
                        if (isFinishing() || isDestroyed()) {
                            return;
                        }
                        runOnUiThread(() -> {
                            if (updateProgressDialog == null || !updateProgressDialog.isShowing()) {
                                return;
                            }
                            if (percent >= 0) {
                                bar.setProgress(percent);
                                label.setText(getString(R.string.update_downloading, percent));
                            } else {
                                label.setText(getString(R.string.update_downloading_unknown));
                            }
                        });
                    }

                    @Override
                    public boolean isCancelled() {
                        return updateCancelRequested;
                    }
                });
            } catch (UpdateChecker.IntegrityException e) {
                ok = false;
                corrupt = true;
            } catch (Throwable t) {
                ok = false;
                cancelled = updateCancelRequested;
            }
            final boolean fok = ok;
            final boolean fcorrupt = corrupt;
            final boolean fcancelled = cancelled;
            runOnUiThread(() -> {
                updateDownloading = false;
                if (updateProgressDialog != null) {
                    try {
                        updateProgressDialog.dismiss();
                    } catch (Throwable ignored) {
                    }
                    updateProgressDialog = null;
                }
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                if (!fok) {
                    if (!fcancelled) {
                        toast(getString(fcorrupt ? R.string.update_download_corrupt
                                : R.string.update_download_failed));
                    }
                    return;
                }
                installUpdate(dest);
            });
        }, "update-download").start();
    }

    /** A letoltott APK telepitese; ha az appnak nincs telepitesi engedelye, a beallitasokba kuldunk. */
    private void installUpdate(File apk) {
        if (apk == null || !apk.exists()) {
            toast(getString(R.string.update_download_failed));
            return;
        }
        if (!canInstallPackages()) {
            pendingInstallApk = apk;
            new AlertDialog.Builder(this)
                    .setTitle(R.string.update_install_title)
                    .setMessage(R.string.update_install_permission)
                    .setPositiveButton(R.string.update_install_settings, (d, w) -> openInstallPermissionSettings())
                    .setNegativeButton(R.string.update_cancel, (d, w) -> pendingInstallApk = null)
                    .show();
            return;
        }
        startPackageInstall(apk);
    }

    private boolean canInstallPackages() {
        try {
            PackageManager pm = getPackageManager();
            return pm.canRequestPackageInstalls();
        } catch (Throwable t) {
            return true;
        }
    }

    private void openInstallPermissionSettings() {
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES));
            } catch (Exception ignored) {
                toast(getString(R.string.update_install_failed));
            }
        }
    }

    /** A PackageInstaller session inditasa hatterszalban (a rendszer telepitoje ezutan joovahagyast ker). */
    private void startPackageInstall(final File apk) {
        pendingInstallApk = null;
        new Thread(() -> {
            boolean ok = true;
            try {
                UpdateChecker.install(BrowserActivity.this, apk);
            } catch (Throwable t) {
                ok = false;
            }
            final boolean fok = ok;
            runOnUiThread(() -> {
                if (!fok && !isFinishing() && !isDestroyed()) {
                    toast(getString(R.string.update_install_failed));
                }
            });
        }, "update-install").start();
    }

    // ---------------------------------------------------------------- elozmenyek

    /** Az elozmenyek kepernyo megnyitasa; a valasztott URL ide erkezik vissza. */
    private void showHistory() {
        Intent i = new Intent(this, HistoryActivity.class);
        // a "Bingeszesi adatok torlese" kepernyo a "Lapok" kartyahoz tudni akarja a nyitott lapok szamat
        i.putExtra(HistoryActivity.EXTRA_OPEN_TABS, tabs.size());
        startActivityForResult(i, REQ_HISTORY);
    }

    @Override
    public void openDownloads() {
        startActivityForResult(new Intent(this, DownloadsActivity.class), REQ_DOWNLOADS);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_HISTORY && resultCode == RESULT_OK && data != null) {
            // a torles-kepernyon kert gyorsitotar-torles; a nyitott lapokhoz nem nyulunk
            if (data.getBooleanExtra(HistoryActivity.EXTRA_CLEAR_CACHE, false) && webView != null) {
                webView.clearCache(true);
            }
            String url = data.getStringExtra(HistoryActivity.EXTRA_PICKED_URL);
            if (url != null && !url.isEmpty()) {
                navigateTo(url);
            }
        } else if (requestCode == REQ_BOOKMARKS && resultCode == RESULT_OK && data != null) {
            String url = data.getStringExtra(HistoryActivity.EXTRA_PICKED_URL);
            if (url != null && !url.isEmpty()) {
                boolean priv = AppPrefs.isPrivateDefault(this) || (active != null && active.privateTab);
                if (active == null || isBlankTab(active)) {
                    navigateTo(url);
                } else if (openTab(url, true, false, priv) == null) {
                    navigateTo(url);
                }
            }
        } else if (requestCode == REQ_SETTINGS) {
            if (resultCode == RESULT_OK) {
                applySettingsNow(true);
            }
        } else if (requestCode == REQ_FILTERS) {
            if (resultCode == RESULT_OK) {
                // kozmetika ujra minden lapra, az aktiv oldal ujratoltese
                for (Tab t : tabs) {
                    if (t.view != null) {
                        injectCosmetic(t.view, t.url);
                    }
                }
                if (active != null && active.view != null && !active.errorPageShowing
                        && !isHomeUrl(active.url)) {
                    active.view.reload();
                }
            }
        } else if (requestCode == REQ_OPEN_FILE && resultCode == RESULT_OK && data != null) {
            Uri picked = data.getData();
            if (picked != null) {
                openLocalUri(picked);
            }
        } else if (requestCode == REQ_DOWNLOADS && resultCode == RESULT_OK && data != null) {
            // a Letoltesek kepernyon valasztott, bongeszoben megjelenitheto fajl
            Uri picked = data.getData();
            if (picked != null) {
                openLocalUri(picked);
            }
        }
    }

    // ---------------------------------------------------------------- segito

    /** Menupont ikon a tema ikonszinevel (vilagos/sotet temaban is lathato). */
    private android.graphics.drawable.Drawable menuIcon(int resId) {
        android.graphics.drawable.Drawable d = getDrawable(resId).mutate();
        d.setTint(getColor(R.color.toolbar_icon));
        return d;
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(urlBar.getWindowToken(), 0);
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // csak az aktiv lapot inditjuk ujra (a tobbi hatterben szuneteltetve marad)
        if (active != null && active.view != null && active.paused) {
            active.view.onResume();
            active.paused = false;
        }
        // a telepitesi engedely megadasa utan folytatjuk a korabban letoltott frissites telepiteset
        if (pendingInstallApk != null && pendingInstallApk.exists() && canInstallPackages()) {
            startPackageInstall(pendingInstallApk);
        }
    }

    @Override
    protected void onPause() {
        // a lapok mentese, hogy ujrainditas utan visszaalljanak
        saveSession();
        // hatterbe kerul az app: minden lap szunetel
        for (Tab t : tabs) {
            if (t.view != null && !t.paused) {
                t.view.onPause();
                t.paused = true;
            }
        }
        super.onPause();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // fekvo/allitva valtas (az activity nem indul ujra): a kartyaracs ujraméretezese
        computeTabCardSize();
        notifyTabAdapters();
    }

    /**
     * A letoltes befejezeset (DownloadManager.ACTION_DOWNLOAD_COMPLETE) figyelo vevo
     * regisztralasa: manifest-bol ezt az implicit szorast Android 8+ nem adja at, ezert
     * a bongeszo futasa alatt dinamikusan figyeljuk, es a befejezeskor sajat ertesitest
     * jelenitunk meg (koppintasra a sajat lejatszoban / nezegetoben nyilik meg).
     */
    private void registerDownloadWatcher() {
        if (downloadCompleteReceiver != null) {
            return;
        }
        downloadCompleteReceiver = new DownloadReceiver();
        try {
            IntentFilter f = new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                registerReceiver(downloadCompleteReceiver, f, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(downloadCompleteReceiver, f);
            }
        } catch (Throwable ignored) {
            downloadCompleteReceiver = null;
        }
    }

    private void unregisterDownloadWatcher() {
        if (downloadCompleteReceiver == null) {
            return;
        }
        try {
            unregisterReceiver(downloadCompleteReceiver);
        } catch (Throwable ignored) {
        }
        downloadCompleteReceiver = null;
    }

    @Override
    protected void onDestroy() {
        unregisterDownloadWatcher();
        closePopupWindow();
        tabOverviewPending = false;
        updateCancelRequested = true;
        if (updateProgressDialog != null) {
            try {
                updateProgressDialog.dismiss();
            } catch (Throwable ignored) {
            }
            updateProgressDialog = null;
        }
        uiHandler.removeCallbacksAndMessages(null);
        if (tabGrid != null) {
            tabGrid.setAdapter(null);
        }
        if (tabList != null) {
            tabList.setAdapter(null);
        }
        // az osszes lap WebView-janak felszabaditasa
        for (Tab t : new ArrayList<>(tabs)) {
            WebView v = t.view;
            t.view = null;
            t.thumb = null;
            t.favicon = null;
            if (v != null) {
                try {
                    v.stopLoading();
                    v.setWebChromeClient(null);
                    v.setWebViewClient(new WebViewClient());
                    v.setDownloadListener(null);
                    webContainer.removeView(v);
                    v.destroy();
                } catch (Exception ignored) {
                }
            }
        }
        tabs.clear();
        active = null;
        webView = null;
        // ha privat lappal egyutt zarodik az activity, a privat sutik ne maradjanak
        purgePrivateCookiesIfUnused();
        super.onDestroy();
    }
}
