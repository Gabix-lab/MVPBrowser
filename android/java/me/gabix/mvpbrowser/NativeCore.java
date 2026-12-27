package me.gabix.mvpbrowser;

/**
 * A Rustban irodott bongeszo-mag (libbrowser_core.so) JNI felulete.
 * Minden metodus a Rust oldali src/lib.rs megfelelo native fuggvenyet hivja.
 */
public final class NativeCore {
    static {
        System.loadLibrary("browser_core");
    }

    private NativeCore() {
    }

    /** Adatkonyvtar beallitasa, elozmenyek es beallitasok betoltese. */
    public static native void nativeInit(String dataDir);

    /** Beirt szoveg (keresoszo vagy cim) -> bongeszheto URL. */
    public static native String nativeResolveInput(String input, String homepage);

    /** Mint a nativeResolveInput, de a kereso motor URL-elotagja is megadhato. */
    public static native String nativeResolveInputEx(String input, String homepage, String searchPrefix);

    /** Sator (hirdetes/koveto) URL eldontese; fo keretet nem blokkol. */
    public static native boolean nativeShouldBlock(String url, boolean mainFrame);

    /**
     * Teljes kérés-blokkolás: a fix alap-lista + a betöltött ABP-szűrőlisták
     * (EasyList, EasyPrivacy, Hufilter) alapján, erőforrás-típussal és az oldal URL-jével.
     * resourceType: 0=document, 1=subdocument, 2=script, 3=image, 4=stylesheet,
     * 5=xhr, 6=font, 7=media, 8=object, 9=other.
     */
    public static native boolean nativeShouldBlockRequest(String url, String pageUrl, int resourceType);

    /**
     * Kérés eldöntése kóddal: 0 = engedve, 1 = blokkolva, 2..6 = átirányítás üres
     * erőforrásra: 2 = js, 3 = kép, 4 = szöveg, 5 = json, 6 = css.
     */
    public static native int nativeShouldBlockRequestAction(String url, String pageUrl, int resourceType);

    /**
     * Az oldalhoz tartozó injektálandó JavaScript: kozmetikai szűrő, scriptlet-ek,
     * elemrejtés (zapper) és cookie-sáv kezelő; vagy üres string.
     */
    public static native String nativeCosmeticScript(String pageUrl);

    /** Tájékoztató szöveg a betöltött szűrőlistákról (a Névjegyhez). */
    public static native String nativeFilterInfo();

    // ---- szűrőlisták kezelése ----

    /** A szűrőlisták újratöltése (letöltés vagy kapcsolás után). */
    public static native void nativeReloadFilters();

    /** A szűrőlisták állapota JSON tömbben. */
    public static native String nativeFilterListsJson();

    /** Egy szűrőlista be- vagy kikapcsolása (kulcs: easylist, easyprivacy, hufilter). */
    public static native boolean nativeSetFilterListEnabled(String key, boolean enabled);

    // ---- oldalankénti kivétel / elemrejtés ----

    public static native boolean nativeIsSiteExempt(String url);

    /** Kivétel be-/kikapcsolása; visszaadja az új állapotot (true = kivételes). */
    public static native boolean nativeSetSiteExempt(String url, boolean exempt);

    /** Kivételes hostok JSON tömbben. */
    public static native String nativeGetSiteExceptions();

    /** Saját kozmetikai szabály (elemrejtés) hozzáadása az oldal hostjához. */
    public static native boolean nativeAddUserCosmetic(String url, String selector);

    public static native boolean nativeRemoveUserCosmetic(String url, String selector);

    /** Az oldal hostjához felvett szelektorok JSON tömbben. */
    public static native String nativeGetUserCosmetic(String url);

    /** Az összes saját kozmetikai szabály: [{"host":"..","selector":".."}]. */
    public static native String nativeGetAllUserCosmetic();

    // ---- cookie-sáv ----

    public static native void nativeSetCookieBannersEnabled(boolean enabled);

    public static native boolean nativeIsCookieBannersEnabled();

    // ---- könyvjelzők ----

    public static native void nativeAddBookmark(String url, String title);

    public static native boolean nativeRemoveBookmark(String url);

    public static native boolean nativeIsBookmarked(String url);

    /** Könyvjelzők JSON tömbben, a legújabbtól a legrégebbiig. */
    public static native String nativeGetBookmarks();

    /** Egy oldal betoltese utan: elozmeny rogzitese. */
    public static native void nativeOnPageFinished(String url, String title);

    /** Elozmenyek JSON tombkent, a legujabbtol a legregyebbig. */
    public static native String nativeGetHistory();

    public static native void nativeClearHistory();

    /** Egyetlen elozmeny-bejegyzes torlese URL szerint. */
    public static native void nativeRemoveHistoryEntry(String url);

    /** Elozmenyek torlese egy idoponttol (Unix masodperc): az ennel kesobbi bejegyzesek torlodnek. */
    public static native void nativeClearHistorySince(long sinceSec);

    public static native void nativeSetBlockingEnabled(boolean enabled);

    public static native boolean nativeIsBlockingEnabled();

    /** Ebben a munkamenetben blokkolt keresek szama. */
    public static native long nativeBlockedCount();

    /** Oldal forrasanak megjelenithetove alakítása (sorszámozott, színezett HTML dokumentum). */
    public static native String nativeFormatSource(String html, String url);

    public static native String nativeVersion();
}
