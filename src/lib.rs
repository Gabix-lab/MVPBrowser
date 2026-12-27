//! MVP Browser (me.gabix) magkonyvtar.
//!
//! A tenyleges bongeszo-motor az Android rendszer WebView-ja (Chromium), ezt a
//! konyvtarat a `NativeCore` Java osztaly hivja JNI-n keresztul minden
//! "gondolkodo" muveletert: bemenet -> URL, sator blokkolas, elozmenyek.

pub mod blocker;
pub mod bookmarks;
pub mod filters;
pub mod history;
pub mod source;
pub mod url;
pub mod userfilters;

use std::path::PathBuf;
use std::sync::{Mutex, MutexGuard, OnceLock};
use std::time::{SystemTime, UNIX_EPOCH};

use blocker::Blocker;
use bookmarks::Bookmarks;
use filters::{NetAction, ResourceType, LIST_DEFS};
use history::History;
use userfilters::UserRules;

pub const VERSION: &str = env!("CARGO_PKG_VERSION");

const HISTORY_FILE: &str = "history.tsv";
const SETTINGS_FILE: &str = "settings.txt";
const BOOKMARKS_FILE: &str = "bookmarks.tsv";
const USERRULES_FILE: &str = "userrules.txt";

struct State {
    blocker: Blocker,
    history: History,
    bookmarks: Bookmarks,
    user_rules: UserRules,
    cookie_banners: bool,
    list_enabled: [bool; LIST_COUNT],
    data_dir: Option<PathBuf>,
}

const LIST_COUNT: usize = 3;

static STATE: OnceLock<Mutex<State>> = OnceLock::new();

fn state() -> MutexGuard<'static, State> {
    STATE
        .get_or_init(|| {
            Mutex::new(State {
                blocker: Blocker::new(),
                history: History::new(),
                bookmarks: Bookmarks::new(),
                user_rules: UserRules::new(),
                cookie_banners: true,
                list_enabled: [true; LIST_COUNT],
                data_dir: None,
            })
        })
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner())
}

fn now_secs() -> i64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_secs() as i64).unwrap_or(0)
}

/// URL-bol vagy puszta hostbol host (kisbetu). Ures string, ha nem ertelmezheto.
fn host_from_url_or_host(s: &str) -> String {
    let t = s.trim();
    if t.contains("://") {
        url::host_of(t).unwrap_or_default()
    } else {
        userfilters::normalize_host(t)
    }
}

fn parse_flag(v: &str) -> bool {
    let v = v.trim();
    v != "0" && !v.eq_ignore_ascii_case("false")
}

impl State {
    fn history_path(&self) -> Option<PathBuf> {
        self.data_dir.as_ref().map(|d| d.join(HISTORY_FILE))
    }

    fn settings_path(&self) -> Option<PathBuf> {
        self.data_dir.as_ref().map(|d| d.join(SETTINGS_FILE))
    }

    fn bookmarks_path(&self) -> Option<PathBuf> {
        self.data_dir.as_ref().map(|d| d.join(BOOKMARKS_FILE))
    }

    fn userrules_path(&self) -> Option<PathBuf> {
        self.data_dir.as_ref().map(|d| d.join(USERRULES_FILE))
    }

    fn save_history(&self) {
        if let Some(p) = self.history_path() {
            let _ = std::fs::write(p, self.history.to_storage());
        }
    }

    fn save_bookmarks(&self) {
        if let Some(p) = self.bookmarks_path() {
            let _ = std::fs::write(p, self.bookmarks.to_storage());
        }
    }

    fn save_userrules(&self) {
        if let Some(p) = self.userrules_path() {
            let _ = std::fs::write(p, self.user_rules.to_storage());
        }
    }

    fn save_settings(&self) {
        if let Some(p) = self.settings_path() {
            let mut s = String::new();
            s.push_str(&format!("blocking={}\n", if self.blocker.enabled { 1 } else { 0 }));
            for (i, def) in LIST_DEFS.iter().enumerate() {
                let on = self.list_enabled.get(i).copied().unwrap_or(true);
                s.push_str(&format!("list_{}={}\n", def.key, if on { 1 } else { 0 }));
            }
            s.push_str(&format!("cookie_banners={}\n", if self.cookie_banners { 1 } else { 0 }));
            let _ = std::fs::write(p, s);
        }
    }

    fn set_cookie_banners(&mut self, enabled: bool) {
        self.cookie_banners = enabled;
        self.save_settings();
    }
}

/// Adatkonyvtar beallitasa es az elozmenyek, konyvjelzok, felhasznaloi szabalyok,
/// beallitasok betoltese.
pub fn init(data_dir: &str) {
    let mut st = state();
    let dir = PathBuf::from(data_dir);
    let _ = std::fs::create_dir_all(&dir);
    st.history = std::fs::read_to_string(dir.join(HISTORY_FILE))
        .map(|s| History::from_storage(&s))
        .unwrap_or_default();
    st.bookmarks = std::fs::read_to_string(dir.join(BOOKMARKS_FILE))
        .map(|s| Bookmarks::from_storage(&s))
        .unwrap_or_default();
    st.user_rules = std::fs::read_to_string(dir.join(USERRULES_FILE))
        .map(|s| UserRules::from_storage(&s))
        .unwrap_or_default();
    st.cookie_banners = true;
    let mut list_enabled = [true; LIST_COUNT];
    if let Ok(settings) = std::fs::read_to_string(dir.join(SETTINGS_FILE)) {
        for line in settings.lines() {
            let line = line.trim();
            if let Some(v) = line.strip_prefix("blocking=") {
                st.blocker.enabled = parse_flag(v);
            } else if let Some(v) = line.strip_prefix("cookie_banners=") {
                st.cookie_banners = parse_flag(v);
            } else if let Some(v) = line.strip_prefix("list_") {
                if let Some((key, val)) = v.split_once('=') {
                    if let Some(i) = LIST_DEFS.iter().position(|d| d.key == key.trim()) {
                        if i < LIST_COUNT {
                            list_enabled[i] = parse_flag(val);
                        }
                    }
                }
            }
        }
    }
    st.list_enabled = list_enabled;
    st.data_dir = Some(dir.clone());
    // a nagy ABP-szuro listak hatterszalban toltodnek be; addig a fix alap-lista ved
    blocker::configure(Some(dir), list_enabled);
}

pub fn resolve_input(input: &str, homepage: &str) -> String {
    url::resolve_input(input, homepage)
}

/// Mint a `resolve_input`, de a kereso motor URL-elotagja is megadhato.
pub fn resolve_input_ex(input: &str, homepage: &str, search_prefix: &str) -> String {
    url::resolve_input_with_search(input, homepage, search_prefix)
}

pub fn should_block(url: &str, main_frame: bool) -> bool {
    state().blocker.should_block(url, main_frame)
}

/// Teljes kereses-blokkolas kodja: 0 = engedve, 1 = blokkolva, 2..6 = atiranyitas
/// (2 js, 3 kep, 4 szoveg, 5 json, 6 css).
pub fn should_block_request_action(url: &str, page_url: &str, rtype: u8) -> u8 {
    let mut st = state();
    let page_host = url::host_of(page_url).unwrap_or_default();
    // oldalankenti kivetel: az adott hoston semmi sem blokkolodik
    if !page_host.is_empty() && st.user_rules.is_exempt(&page_host) {
        return 0;
    }
    match st.blocker.decide_request(url, &page_host, ResourceType::from_wire(rtype)) {
        NetAction::Allow => 0,
        NetAction::Block => 1,
        NetAction::Redirect(k) => k.wire(),
    }
}

/// Teljes kérés-blokkolás: fix lista + ABP-szabály listák, erőforrás-típussal és oldal-hosttal.
pub fn should_block_request(url: &str, page_url: &str, rtype: u8) -> bool {
    should_block_request_action(url, page_url, rtype) != 0
}

/// Az oldalhoz tartozo injektalando JS (kozmetika, scriptlet-ek, cookie-sav kezelo),
/// vagy ures string, ha nincs mit injektalni.
pub fn cosmetic_script(page_url: &str) -> String {
    let st = state();
    let page_host = url::host_of(page_url).unwrap_or_default();
    if page_host.is_empty() || st.user_rules.is_exempt(&page_host) {
        return String::new();
    }
    let blocking = st.blocker.enabled;
    let cookies = st.cookie_banners;
    let user = st.user_rules.cosmetic_for(&page_host);
    blocker::page_script(&page_host, blocking, cookies, &user)
}

/// Tajekoztato szoveg a szuro listakrol (a Nevjegyhez).
pub fn filter_info() -> String {
    let (net, cosmetic) = blocker::lists_counts();
    if !blocker::lists_loaded() {
        return "A szűrőlisták betöltése folyamatban…".to_string();
    }
    let st = state();
    let active: Vec<&str> = LIST_DEFS
        .iter()
        .enumerate()
        .filter(|(i, _)| st.list_enabled.get(*i).copied().unwrap_or(true))
        .map(|(_, d)| d.label)
        .collect();
    let lists = if active.is_empty() { "nincs bekapcsolt lista".to_string() } else { active.join(", ") };
    drop(st);
    format!("Szűrőlisták: {} hálózati és {} kozmetikai szabály ({})", net, cosmetic, lists)
}

// ---------------------------------------------------------------- szűrőlisták kezelése

/// A szűrőlisták újratöltése (letöltés után vagy kapcsolás után).
pub fn reload_filters() {
    blocker::reload();
}

pub fn filter_lists_json() -> String {
    blocker::lists_json()
}

/// Egy szűrőlista be- vagy kikapcsolása (azonnal újraépíti a szűrőmotort).
pub fn set_filter_list_enabled(key: &str, enabled: bool) -> bool {
    let Some(i) = LIST_DEFS.iter().position(|d| d.key == key) else {
        return false;
    };
    if i >= LIST_COUNT {
        return false;
    }
    {
        let mut st = state();
        st.list_enabled[i] = enabled;
        st.save_settings();
    }
    blocker::set_list_enabled(key, enabled)
}

// ---------------------------------------------------------------- oldalankénti kivétel / zapper

pub fn is_site_exempt(page_url: &str) -> bool {
    let host = host_from_url_or_host(page_url);
    if host.is_empty() {
        return false;
    }
    state().user_rules.is_exempt(&host)
}

/// Kivétel be- vagy kikapcsolása. A visszaadott ertek: most kivételes-e az oldal.
pub fn set_site_exempt(page_url: &str, exempt: bool) -> bool {
    let host = host_from_url_or_host(page_url);
    if host.is_empty() {
        return false;
    }
    let mut st = state();
    let changed = st.user_rules.set_exempt(&host, exempt);
    if changed {
        st.save_userrules();
    }
    st.user_rules.is_exempt(&host)
}

pub fn site_exceptions_json() -> String {
    state().user_rules.exempt_json()
}

/// Sajat kozmetikai szabaly (elemrejtes) hozzaadasa az oldal hostjahoz.
pub fn add_user_cosmetic(page_url: &str, selector: &str) -> bool {
    let host = host_from_url_or_host(page_url);
    if host.is_empty() {
        return false;
    }
    let mut st = state();
    if st.user_rules.add_cosmetic(&host, selector) {
        st.save_userrules();
        true
    } else {
        false
    }
}

pub fn remove_user_cosmetic(page_url: &str, selector: &str) -> bool {
    let host = host_from_url_or_host(page_url);
    let mut st = state();
    let removed = st.user_rules.remove_cosmetic(&host, selector);
    if removed {
        st.save_userrules();
    }
    removed
}

/// Az oldal hostjahoz felvett sajat szelektorok (JSON tomb).
pub fn user_cosmetic_json(page_url: &str) -> String {
    let host = host_from_url_or_host(page_url);
    state().user_rules.cosmetic_for_json(&host)
}

/// Az osszes sajat kozmetikai szabaly: `[{"host":"..","selector":".."}]`.
pub fn all_user_cosmetic_json() -> String {
    state().user_rules.all_cosmetic_json()
}

// ---------------------------------------------------------------- cookie-sáv

pub fn set_cookie_banners_enabled(enabled: bool) {
    state().set_cookie_banners(enabled);
}

pub fn cookie_banners_enabled() -> bool {
    state().cookie_banners
}

// ---------------------------------------------------------------- könyvjelzők

pub fn add_bookmark(url: &str, title: &str) {
    let mut st = state();
    st.bookmarks.add(url, title, now_secs());
    st.save_bookmarks();
}

pub fn remove_bookmark(url: &str) -> bool {
    let mut st = state();
    let removed = st.bookmarks.remove(url);
    if removed {
        st.save_bookmarks();
    }
    removed
}

pub fn is_bookmarked(url: &str) -> bool {
    state().bookmarks.contains(url)
}

pub fn bookmarks_json() -> String {
    state().bookmarks.to_json()
}

// ---------------------------------------------------------------- előzmények

pub fn on_page_finished(url: &str, title: &str) {
    let mut st = state();
    st.history.record(url, title, now_secs());
    st.save_history();
}

pub fn history_json() -> String {
    state().history.to_json()
}

pub fn clear_history() {
    let mut st = state();
    st.history.clear();
    st.save_history();
}

/// Egyetlen elozmeny-bejegyzes torlese URL szerint.
pub fn remove_history_entry(url: &str) {
    let mut st = state();
    if st.history.remove(url) {
        st.save_history();
    }
}

/// Elozmenyek torlese egy idobelyegtol (Unix masodperc): az ennel kesobbi bejegyzesek mennek.
pub fn clear_history_since(since: i64) {
    let mut st = state();
    if st.history.clear_since(since) {
        st.save_history();
    }
}

pub fn set_blocking_enabled(enabled: bool) {
    let mut st = state();
    st.blocker.enabled = enabled;
    st.save_settings();
}

pub fn blocking_enabled() -> bool {
    state().blocker.enabled
}

pub fn blocked_count() -> i64 {
    state().blocker.blocked as i64
}

/// Oldal forrasanak megjelenithetove alakitas (sorszamozott, szinezett HTML).
pub fn format_source(html: &str, url: &str) -> String {
    source::format_source(html, url)
}

#[cfg(target_os = "android")]
mod android {
    use super::*;
    use jni::objects::{JClass, JString};
    use jni::sys::{jboolean, jint, jlong, jstring, JNI_FALSE, JNI_TRUE};
    use jni::JNIEnv;

    fn get(env: &mut JNIEnv, s: &JString) -> String {
        env.get_string(s).map(|v| v.into()).unwrap_or_default()
    }

    fn put(env: &mut JNIEnv, s: &str) -> jstring {
        env.new_string(s).map(|v| v.into_raw()).unwrap_or(std::ptr::null_mut())
    }

    fn b(v: bool) -> jboolean {
        if v {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeInit<'l>(
        mut env: JNIEnv<'l>,
        _class: JClass<'l>,
        data_dir: JString<'l>,
    ) {
        let dir = get(&mut env, &data_dir);
        init(&dir);
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeResolveInput<'l>(
        mut env: JNIEnv<'l>,
        _class: JClass<'l>,
        input: JString<'l>,
        homepage: JString<'l>,
    ) -> jstring {
        let input = get(&mut env, &input);
        let homepage = get(&mut env, &homepage);
        let result = resolve_input(&input, &homepage);
        put(&mut env, &result)
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeResolveInputEx<'l>(
        mut env: JNIEnv<'l>,
        _class: JClass<'l>,
        input: JString<'l>,
        homepage: JString<'l>,
        search_prefix: JString<'l>,
    ) -> jstring {
        let input = get(&mut env, &input);
        let homepage = get(&mut env, &homepage);
        let search_prefix = get(&mut env, &search_prefix);
        let result = resolve_input_ex(&input, &homepage, &search_prefix);
        put(&mut env, &result)
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeShouldBlock<'l>(
        mut env: JNIEnv<'l>,
        _class: JClass<'l>,
        url: JString<'l>,
        main_frame: jboolean,
    ) -> jboolean {
        let url = get(&mut env, &url);
        b(should_block(&url, main_frame != JNI_FALSE))
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeShouldBlockRequest<'l>(
        mut env: JNIEnv<'l>,
        _class: JClass<'l>,
        url: JString<'l>,
        page_url: JString<'l>,
        resource_type: jint,
    ) -> jboolean {
        let url = get(&mut env, &url);
        let page_url = get(&mut env, &page_url);
        b(should_block_request(&url, &page_url, resource_type as u8))
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeShouldBlockRequestAction<'l>(
        mut env: JNIEnv<'l>,
        _class: JClass<'l>,
        url: JString<'l>,
        page_url: JString<'l>,
        resource_type: jint,
    ) -> jint {
        let url = get(&mut env, &url);
        let page_url = get(&mut env, &page_url);
        should_block_request_action(&url, &page_url, resource_type as u8) as jint
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeCosmeticScript<'l>(
        mut env: JNIEnv<'l>,
        _class: JClass<'l>,
        page_url: JString<'l>,
    ) -> jstring {
        let page_url = get(&mut env, &page_url);
        let script = cosmetic_script(&page_url);
        put(&mut env, &script)
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeFilterInfo<'l>(
        mut env: JNIEnv<'l>,
        _class: JClass<'l>,
    ) -> jstring {
        put(&mut env, &filter_info())
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeReloadFilters<'l>(
        _env: JNIEnv<'l>,
        _class: JClass<'l>,
    ) {
        reload_filters();
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeFilterListsJson<'l>(
        mut env: JNIEnv<'l>,
        _class: JClass<'l>,
    ) -> jstring {
        put(&mut env, &filter_lists_json())
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeSetFilterListEnabled<'l>(
        mut env: JNIEnv<'l>,
        _class: JClass<'l>,
        key: JString<'l>,
        enabled: jboolean,
    ) -> jboolean {
        let key = get(&mut env, &key);
        b(set_filter_list_enabled(&key, enabled != JNI_FALSE))
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeIsSiteExempt<'l>(
        mut env: JNIEnv<'l>,
        _class: JClass<'l>,
        url: JString<'l>,
    ) -> jboolean {
        let url = get(&mut env, &url);
        b(is_site_exempt(&url))
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeSetSiteExempt<'l>(
        mut env: JNIEnv<'l>,
        _class: JClass<'l>,
        url: JString<'l>,
        exempt: jboolean,
    ) -> jboolean {
        let url = get(&mut env, &url);
        b(set_site_exempt(&url, exempt != JNI_FALSE))
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeGetSiteExceptions<'l>(
        mut env: JNIEnv<'l>,
        _class: JClass<'l>,
    ) -> jstring {
        put(&mut env, &site_exceptions_json())
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeAddUserCosmetic<'l>(
        mut env: JNIEnv<'l>,
        _class: JClass<'l>,
        url: JString<'l>,
        selector: JString<'l>,
    ) -> jboolean {
        let url = get(&mut env, &url);
        let selector = get(&mut env, &selector);
        b(add_user_cosmetic(&url, &selector))
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeRemoveUserCosmetic<'l>(
        mut env: JNIEnv<'l>,
        _class: JClass<'l>,
        url: JString<'l>,
        selector: JString<'l>,
    ) -> jboolean {
        let url = get(&mut env, &url);
        let selector = get(&mut env, &selector);
        b(remove_user_cosmetic(&url, &selector))
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeGetUserCosmetic<'l>(
        mut env: JNIEnv<'l>,
        _class: JClass<'l>,
        url: JString<'l>,
    ) -> jstring {
        let url = get(&mut env, &url);
        put(&mut env, &user_cosmetic_json(&url))
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeGetAllUserCosmetic<'l>(
        mut env: JNIEnv<'l>,
        _class: JClass<'l>,
    ) -> jstring {
        put(&mut env, &all_user_cosmetic_json())
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeSetCookieBannersEnabled<'l>(
        _env: JNIEnv<'l>,
        _class: JClass<'l>,
        enabled: jboolean,
    ) {
        set_cookie_banners_enabled(enabled != JNI_FALSE);
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeIsCookieBannersEnabled<'l>(
        _env: JNIEnv<'l>,
        _class: JClass<'l>,
    ) -> jboolean {
        b(cookie_banners_enabled())
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeAddBookmark<'l>(
        mut env: JNIEnv<'l>,
        _class: JClass<'l>,
        url: JString<'l>,
        title: JString<'l>,
    ) {
        let url = get(&mut env, &url);
        let title = get(&mut env, &title);
        add_bookmark(&url, &title);
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeRemoveBookmark<'l>(
        mut env: JNIEnv<'l>,
        _class: JClass<'l>,
        url: JString<'l>,
    ) -> jboolean {
        let url = get(&mut env, &url);
        b(remove_bookmark(&url))
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeIsBookmarked<'l>(
        mut env: JNIEnv<'l>,
        _class: JClass<'l>,
        url: JString<'l>,
    ) -> jboolean {
        let url = get(&mut env, &url);
        b(is_bookmarked(&url))
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeGetBookmarks<'l>(
        mut env: JNIEnv<'l>,
        _class: JClass<'l>,
    ) -> jstring {
        put(&mut env, &bookmarks_json())
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeOnPageFinished<'l>(
        mut env: JNIEnv<'l>,
        _class: JClass<'l>,
        url: JString<'l>,
        title: JString<'l>,
    ) {
        let url = get(&mut env, &url);
        let title = get(&mut env, &title);
        on_page_finished(&url, &title);
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeGetHistory<'l>(
        mut env: JNIEnv<'l>,
        _class: JClass<'l>,
    ) -> jstring {
        put(&mut env, &history_json())
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeClearHistory<'l>(
        _env: JNIEnv<'l>,
        _class: JClass<'l>,
    ) {
        clear_history();
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeRemoveHistoryEntry<'l>(
        mut env: JNIEnv<'l>,
        _class: JClass<'l>,
        url: JString<'l>,
    ) {
        let url = get(&mut env, &url);
        remove_history_entry(&url);
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeClearHistorySince<'l>(
        _env: JNIEnv<'l>,
        _class: JClass<'l>,
        since: jlong,
    ) {
        clear_history_since(since as i64);
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeSetBlockingEnabled<'l>(
        _env: JNIEnv<'l>,
        _class: JClass<'l>,
        enabled: jboolean,
    ) {
        set_blocking_enabled(enabled != JNI_FALSE);
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeIsBlockingEnabled<'l>(
        _env: JNIEnv<'l>,
        _class: JClass<'l>,
    ) -> jboolean {
        b(blocking_enabled())
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeBlockedCount<'l>(
        _env: JNIEnv<'l>,
        _class: JClass<'l>,
    ) -> jlong {
        blocked_count()
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeFormatSource<'l>(
        mut env: JNIEnv<'l>,
        _class: JClass<'l>,
        html: JString<'l>,
        url: JString<'l>,
    ) -> jstring {
        let html = get(&mut env, &html);
        let url = get(&mut env, &url);
        let result = format_source(&html, &url);
        put(&mut env, &result)
    }

    #[no_mangle]
    pub extern "system" fn Java_me_gabix_mvpbrowser_NativeCore_nativeVersion<'l>(
        mut env: JNIEnv<'l>,
        _class: JClass<'l>,
    ) -> jstring {
        put(&mut env, VERSION)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn blocking_toggle_persists_through_state() {
        set_blocking_enabled(false);
        assert!(!blocking_enabled());
        assert!(!should_block("https://ad.doubleclick.net/x", false));
        set_blocking_enabled(true);
        assert!(blocking_enabled());
        assert!(should_block("https://ad.doubleclick.net/x", false));
    }

    #[test]
    fn bookmarks_roundtrip() {
        let url = "https://pelda.hu/cikk?q=1";
        let _ = remove_bookmark(url);
        assert!(!is_bookmarked(url));
        add_bookmark(url, "Pelda cikk");
        assert!(bookmarked_state_contains(url));
        assert!(bookmarks_json().contains("\"title\":\"Pelda cikk\""));
        assert!(remove_bookmark(url));
        assert!(!bookmarked_state_contains(url));
    }

    fn bookmarked_state_contains(url: &str) -> bool {
        state().bookmarks.contains(url)
    }

    #[test]
    fn site_exempt_and_user_cosmetic_state() {
        let mut st = state();
        st.user_rules = UserRules::new();
        drop(st);
        assert!(!is_site_exempt("https://kivetel.hu/cikk"));
        assert!(set_site_exempt("https://kivetel.hu/cikk", true));
        assert!(is_site_exempt("https://kivetel.hu/masik"));
        assert!(is_site_exempt("https://www.kivetel.hu/"));
        assert!(site_exceptions_json().contains("\"kivetel.hu\""));
        // kivételes oldal: semmi sem blokkolódik
        assert!(!should_block_request("https://ad.doubleclick.net/x.js", "https://kivetel.hu/", 2));
        assert!(!set_site_exempt("kivetel.hu", false));
        assert!(!is_site_exempt("https://kivetel.hu/"));
        // a kivétel feloldása utan ujra blokkol
        assert!(should_block_request("https://ad.doubleclick.net/x.js", "https://kivetel.hu/", 2));
        assert!(!set_site_exempt("", true));

        assert!(add_user_cosmetic("https://pelda.hu/x", "div#hirdetes"));
        assert!(user_cosmetic_json("https://pelda.hu/mas").contains("div#hirdetes"));
        assert!(all_user_cosmetic_json().contains("\"host\":\"pelda.hu\""));
        assert!(!add_user_cosmetic("https://pelda.hu/x", ""));
        assert!(remove_user_cosmetic("https://pelda.hu/x", "div#hirdetes"));
        let mut st = state();
        st.user_rules = UserRules::new();
    }

    #[test]
    fn cookie_banner_toggle_and_script() {
        set_cookie_banners_enabled(false);
        assert!(!cookie_banners_enabled());
        // script nelkul (blokkolas ki, sajat szabaly nincs, cookie ki) nincs mit injektalni
        let s = cosmetic_script("https://pelda-oldal.hu/x");
        assert!(!s.contains("__mvpCookie"));
        set_cookie_banners_enabled(true);
        assert!(cookie_banners_enabled());
        let s = cosmetic_script("https://pelda-oldal.hu/x");
        assert!(s.contains("__mvpCookie"));
        // ures / ervenytelen URL: nincs script
        assert!(cosmetic_script("").is_empty());
        assert!(cosmetic_script("about:blank").is_empty());
        set_cookie_banners_enabled(false);
    }

    #[test]
    fn resolve_ex_uses_search_prefix() {
        assert_eq!(
            resolve_input_ex("cica", "https://kezdo.hu/", "https://duckduckgo.com/?q="),
            "https://duckduckgo.com/?q=cica"
        );
        assert_eq!(resolve_input_ex("", "https://kezdo.hu/", "https://duckduckgo.com/?q="), "https://kezdo.hu/");
    }
}
