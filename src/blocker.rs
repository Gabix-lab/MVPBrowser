//! Hirdetes- es kovetoszerver-blokkolas.
//!
//! Ket reteget hasznal:
//! 1. Beepitett, kis fix hostlista (`RULES`) - mindig azonnal elerheto.
//! 2. Nagy ABP-szabaly listak (EasyList, EasyPrivacy, Hufilter) a `filters` modulbol.
//!    A listak a `data_dir/filters/<kulcs>.txt` fajlokbol (ha vannak es ervenyesek),
//!    egyebkent a beagyazott (buildkori) peldanybol epulnek fel; a felhasznalo
//!    listankent ki- es bekapcsolhatja oket. A felso szinten levo betoltes hatterszalban
//!    tortenik (`configure`), az ujratoltes (`reload`) szinkron.
//!
//! A kozmetikai szabalyokbol, a tamogatott scriptletekbol es a cookie-sav kezelo
//! szabalybol oldalankent generalunk egy kis JS-t (`page_script`), amit a bongeszo
//! JavaScriptbol injektal a lapba.

use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, RwLock};
use std::time::{SystemTime, UNIX_EPOCH};

use crate::filters::{FilterSet, NetAction, RedirectKind, ResourceType, LIST_DEFS};
use crate::history::json_escape;
use crate::url::host_of;

/// Ismert hirdeto / analitikai / tracker hostok (fix alap-lista, mindig aktiv).
/// Egy szabaly akkor talal, ha a keresett host pontosan egyezik vele, vagy annak aldomainje.
const RULES: &[&str] = &[
    // Google hirdetesek / analytics
    "doubleclick.net",
    "googlesyndication.com",
    "googleadservices.com",
    "googletagservices.com",
    "googletagmanager.com",
    "google-analytics.com",
    "adservice.google.com",
    "2mdn.net",
    "app-measurement.com",
    // Facebook / Twitter / LinkedIn trackerek
    "connect.facebook.net",
    "an.facebook.com",
    "pixel.facebook.com",
    "ads-twitter.com",
    "analytics.twitter.com",
    "ads.linkedin.com",
    "snap.licdn.com",
    // Nagyobb hirdetesi halozatok / SSP / DSP
    "adnxs.com",
    "adsrvr.org",
    "pubmatic.com",
    "rubiconproject.com",
    "openx.net",
    "casalemedia.com",
    "contextweb.com",
    "indexww.com",
    "mathtag.com",
    "adform.net",
    "smartadserver.com",
    "teads.tv",
    "spotxchange.com",
    "springserve.com",
    "3lift.com",
    "sharethrough.com",
    "districtm.io",
    "yieldmo.com",
    "zedo.com",
    "advertising.com",
    "amazon-adsystem.com",
    // DMP / meres
    "scorecardresearch.com",
    "quantserve.com",
    "comscore.com",
    "krxd.net",
    "bluekai.com",
    "demdex.net",
    "omtrdc.net",
    "everesttech.net",
    "adsafeprotected.com",
    "moatads.com",
    // Kattintas-csalas / tartalomajanlo
    "taboola.com",
    "outbrain.com",
    "revcontent.com",
    "mgid.com",
    // Mobil app hirdetesek
    "applovin.com",
    "applvn.com",
    "unityads.unity3d.com",
    "unityads.unity.com",
    "adjust.com",
    "appsflyer.com",
    "kochava.com",
    "chartboost.com",
    "vungle.com",
    "inmobi.com",
    "mopub.com",
    "startapp.com",
    "appnext.com",
    "ironsrc.com",
    "supersonicads.com",
    "tapjoy.com",
    "fyber.com",
    "adcolony.com",
];

// ---------------------------------------------------------------- listak allapota

#[derive(Clone, Default)]
struct ListConfig {
    dir: Option<PathBuf>,
    enabled: [bool; 3],
}

impl ListConfig {
    fn default_config() -> Self {
        Self { dir: None, enabled: [true, true, true] }
    }
}

#[derive(Clone, Debug)]
struct ListInfo {
    enabled: bool,
    /// Van-e ervenyes, letoltott lista a lemezen.
    from_disk: bool,
    /// A letoltott lista modositasi ideje (Unix masodperc).
    updated: Option<i64>,
    /// Az aktiv (engedelyezett) tartalombol szarmazo szabalyok / kihagyott sorok / meret.
    net: usize,
    cosmetic: usize,
    skipped: usize,
    bytes: usize,
}

static LISTS: RwLock<Option<Arc<FilterSet>>> = RwLock::new(None);
static LIST_INFO: Mutex<Vec<ListInfo>> = Mutex::new(Vec::new());
static CONFIG: Mutex<Option<ListConfig>> = Mutex::new(None);

fn now_secs() -> i64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_secs() as i64).unwrap_or(0)
}

/// Egy letoltott szurolista alap ellenorzoje (ures / hibaoldal / tul rovid tartalom kiszurese).
pub fn valid_list_text(text: &str) -> bool {
    let t = text.trim_start();
    if t.is_empty() || t.starts_with('<') || t.starts_with('{') || t.starts_with('[') && !t.to_ascii_lowercase().starts_with("[adblock") {
        return false;
    }
    if text.len() < 2048 {
        return false;
    }
    let mut rules = 0usize;
    for line in text.lines() {
        let l = line.trim();
        if l.is_empty() || l.starts_with('!') || l.starts_with('[') {
            continue;
        }
        if l.contains("##") || l.contains("#@#") || l.contains("||") || l.contains('$') || l.starts_with('/') {
            rules += 1;
            if rules >= 20 {
                return true;
            }
        }
    }
    false
}

fn read_disk_list(dir: &Path, key: &str) -> Option<(String, i64)> {
    let p = dir.join(format!("{key}.txt"));
    let meta = std::fs::metadata(&p).ok()?;
    let text = std::fs::read_to_string(&p).ok()?;
    if !valid_list_text(&text) {
        return None;
    }
    let mtime = meta
        .modified()
        .ok()
        .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
        .map(|d| d.as_secs() as i64)
        .unwrap_or_else(now_secs);
    Some((text, mtime))
}

fn build_lists(cfg: &ListConfig) -> (FilterSet, Vec<ListInfo>) {
    let mut f = FilterSet::new();
    let mut info = Vec::with_capacity(LIST_DEFS.len());
    let filters_dir = cfg.dir.as_ref().map(|d| d.join("filters"));
    for (i, def) in LIST_DEFS.iter().enumerate() {
        let enabled = cfg.enabled.get(i).copied().unwrap_or(true);
        let disk = filters_dir.as_deref().and_then(|d| read_disk_list(d, def.key));
        let (from_disk, updated, text): (bool, Option<i64>, &str) = match disk {
            Some((ref t, mtime)) => (true, Some(mtime), if enabled { t.as_str() } else { "" }),
            None => (false, None, if enabled { def.embedded } else { "" }),
        };
        let before_net = f.net_count;
        let before_cos = f.cosmetic_count;
        let before_skip = f.skipped;
        if !text.is_empty() {
            f.add_list(text);
        }
        let net = f.net_count - before_net;
        let cosmetic = f.cosmetic_count - before_cos;
        let skipped = f.skipped - before_skip;
        let bytes = if !text.is_empty() { text.len() } else { 0 };
        info.push(ListInfo { enabled, from_disk, updated, net, cosmetic, skipped, bytes });
    }
    (f, info)
}

fn config_snapshot() -> ListConfig {
    CONFIG.lock().unwrap_or_else(|p| p.into_inner()).clone().unwrap_or_else(ListConfig::default_config)
}

fn reload_from_config() {
    let cfg = config_snapshot();
    let (set, info) = build_lists(&cfg);
    if let Ok(mut g) = LISTS.write() {
        *g = Some(Arc::new(set));
    }
    *LIST_INFO.lock().unwrap_or_else(|p| p.into_inner()) = info;
}

/// A szurolistak konfiguralasa (adatkonyvtar + listankenti kapcsolok).
/// Az elso hivasnal a betoltes hatterszalban indul, hogy az app indulasa gyors maradjon.
pub fn configure(dir: Option<PathBuf>, enabled: [bool; 3]) {
    let first = {
        let mut c = CONFIG.lock().unwrap_or_else(|p| p.into_inner());
        let was_none = c.is_none();
        *c = Some(ListConfig { dir, enabled });
        was_none
    };
    let loaded = LISTS.read().map(|g| g.is_some()).unwrap_or(false);
    if first && !loaded {
        let _ = std::thread::Builder::new().name("filter-load".into()).spawn(reload_from_config);
    } else {
        reload_from_config();
    }
}

/// A listak ujratoltese a jelenlegi konfiguracioval (pl. letoltes vagy kapcsolas utan).
pub fn reload() {
    reload_from_config();
}

/// Befejezodott-e a nagy listak betoltese.
pub fn lists_loaded() -> bool {
    LISTS.read().map(|g| g.is_some()).unwrap_or(false)
}

/// A betoltott nagy listak szama (halozati, kozmetikai); (0, 0) ha meg nincs kesz.
pub fn lists_counts() -> (usize, usize) {
    match LISTS.read() {
        Ok(g) => match g.as_ref() {
            Some(f) => (f.net_count, f.cosmetic_count),
            None => (0, 0),
        },
        Err(_) => (0, 0),
    }
}

fn json_opt_time(t: Option<i64>) -> String {
    match t {
        Some(v) => v.to_string(),
        None => "0".to_string(),
    }
}

/// A szurolistak allapota JSON-ban a beallitas kepernyohoz:
/// `[{"key","label","url","enabled","fromDisk","updated","net","cosmetic","skipped","bytes","loading"}]`
pub fn lists_json() -> String {
    let info = LIST_INFO.lock().unwrap_or_else(|p| p.into_inner()).clone();
    let cfg = config_snapshot();
    let loading = !lists_loaded();
    let mut out = String::from("[");
    for (i, def) in LIST_DEFS.iter().enumerate() {
        if i > 0 {
            out.push(',');
        }
        let li = info.get(i).cloned();
        let enabled = li.as_ref().map(|x| x.enabled).unwrap_or_else(|| cfg.enabled.get(i).copied().unwrap_or(true));
        out.push_str("{\"key\":\"");
        out.push_str(&json_escape(def.key));
        out.push_str("\",\"label\":\"");
        out.push_str(&json_escape(def.label));
        out.push_str("\",\"url\":\"");
        out.push_str(&json_escape(def.url));
        out.push_str("\",\"enabled\":");
        out.push_str(if enabled { "true" } else { "false" });
        out.push_str(",\"fromDisk\":");
        out.push_str(if li.as_ref().map(|x| x.from_disk).unwrap_or(false) { "true" } else { "false" });
        out.push_str(",\"updated\":");
        out.push_str(&json_opt_time(li.as_ref().and_then(|x| x.updated)));
        out.push_str(",\"net\":");
        out.push_str(&li.as_ref().map(|x| x.net).unwrap_or(0).to_string());
        out.push_str(",\"cosmetic\":");
        out.push_str(&li.as_ref().map(|x| x.cosmetic).unwrap_or(0).to_string());
        out.push_str(",\"skipped\":");
        out.push_str(&li.as_ref().map(|x| x.skipped).unwrap_or(0).to_string());
        out.push_str(",\"bytes\":");
        out.push_str(&li.as_ref().map(|x| x.bytes).unwrap_or(0).to_string());
        out.push_str(",\"loading\":");
        out.push_str(if loading { "true" } else { "false" });
        out.push('}');
    }
    out.push(']');
    out
}

/// Egy szurolista be- vagy kikapcsolasa. Visszaadja, hogy volt-e ilyen lista.
pub fn set_list_enabled(key: &str, enabled: bool) -> bool {
    let idx = LIST_DEFS.iter().position(|d| d.key == key);
    let Some(idx) = idx else {
        return false;
    };
    {
        let mut c = CONFIG.lock().unwrap_or_else(|p| p.into_inner());
        let cfg = c.get_or_insert_with(ListConfig::default_config);
        cfg.enabled[idx] = enabled;
    }
    reload_from_config();
    true
}

// ---------------------------------------------------------------- blokkolo

pub struct Blocker {
    pub enabled: bool,
    pub blocked: u64,
}

impl Blocker {
    pub fn new() -> Self {
        Self { enabled: true, blocked: 0 }
    }

    /// Eldonti, hogy az adott URL blokkolando-e (csak a fix alap-lista alapjan).
    /// A fo keret (main frame) oldalakat soha nem blokkolunk.
    pub fn should_block(&mut self, url: &str, main_frame: bool) -> bool {
        if !self.enabled || main_frame {
            return false;
        }
        if !url.starts_with("http://") && !url.starts_with("https://") {
            return false;
        }
        let Some(host) = host_of(url) else {
            return false;
        };
        if is_listed(&host) {
            self.blocked += 1;
            true
        } else {
            false
        }
    }

    /// Teljes döntés: a fix alap-lista + a betoltott ABP-szabaly listak, eroforras-tipussal.
    /// A `page_host` az oldal hostja (a `$domain=` es a harmadik fel / elso fel donteshez).
    pub fn decide_request(&mut self, url: &str, page_host: &str, rtype: ResourceType) -> NetAction {
        if !self.enabled || rtype == ResourceType::Document {
            return NetAction::Allow;
        }
        if !url.starts_with("http://") && !url.starts_with("https://") {
            return NetAction::Allow;
        }
        let Some(host) = host_of(url) else {
            return NetAction::Allow;
        };
        if is_listed(&host) {
            self.blocked += 1;
            return NetAction::Block;
        }
        // a FilterSet pillanatkepet (Arc) hasznaljuk, hogy a hatterszalas ujratoltes ne blokkoljon
        let fs = LISTS.read().ok().and_then(|g| g.clone());
        if let Some(fs) = fs {
            let ph = page_host.trim().trim_end_matches('.').to_ascii_lowercase();
            let action = fs.check(url, &host, &ph, rtype);
            if !matches!(action, NetAction::Allow) {
                self.blocked += 1;
            }
            return action;
        }
        NetAction::Allow
    }

    /// Teljes blokkolas (az átirányítás is blokkolásnak számít).
    pub fn should_block_request(&mut self, url: &str, page_host: &str, rtype: ResourceType) -> bool {
        !matches!(self.decide_request(url, page_host, rtype), NetAction::Allow)
    }
}

impl Default for Blocker {
    fn default() -> Self {
        Self::new()
    }
}

/// Host illesztese a beepitett fix listara (pontos egyezes vagy aldomain).
pub fn is_listed(host: &str) -> bool {
    let host = host.trim_end_matches('.').to_ascii_lowercase();
    RULES.iter().any(|rule| {
        host == *rule || (host.len() > rule.len() && host.ends_with(rule) && host.as_bytes()[host.len() - rule.len() - 1] == b'.')
    })
}

/// A `$redirect` kodja a JNI fele (0 = nem blokkolt, 1 = blokk, 2.. = atiranyitas tipusa).
pub fn redirect_wire(kind: RedirectKind) -> u8 {
    kind.wire()
}

// ---------------------------------------------------------------- JS segedek

/// JS string-literal (biztonsagos escape).
fn js_string(s: &str) -> String {
    let mut out = String::with_capacity(s.len() + 2);
    out.push('"');
    for ch in s.chars() {
        match ch {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '<' => out.push_str("\\u003c"),
            '>' => out.push_str("\\u003e"),
            c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out.push('"');
    out
}

fn js_array(items: &[String]) -> String {
    let mut out = String::from("[");
    for (i, s) in items.iter().enumerate() {
        if i > 0 {
            out.push(',');
        }
        out.push_str(&js_string(s));
    }
    out.push(']');
    out
}

// ---------------------------------------------------------------- scriptlet-ek

/// Tulajdonsag-utvonal felbontasa: `a.b.c` -> (["a","b"], "c").
fn prop_parts(prop: &str) -> Option<(Vec<String>, String)> {
    let p = prop.trim();
    let p = p.strip_prefix("window.").unwrap_or(p);
    if p.is_empty() || p.len() > 200 {
        return None;
    }
    let mut segs: Vec<String> = p.split('.').map(|s| s.trim().to_string()).collect();
    if segs.iter().any(|s| s.is_empty() || s.len() > 100) {
        return None;
    }
    let last = segs.pop()?;
    Some((segs, last))
}

/// `set-constant` ertek literal.
fn js_value(v: &str) -> String {
    let t = v.trim();
    match t {
        "" | "undefined" => "undefined".to_string(),
        "false" => "false".to_string(),
        "true" => "true".to_string(),
        "null" => "null".to_string(),
        "noopFunc" => "(function(){})".to_string(),
        "noopData" | "noopDataObj" | "emptyObj" => "({})".to_string(),
        "noopPromise" | "noopResolve" => "Promise.resolve()".to_string(),
        "emptyArr" => "[]".to_string(),
        "emptyStr" => "\"\"".to_string(),
        other => {
            if (other.starts_with('\'') && other.ends_with('\'') && other.len() >= 2)
                || (other.starts_with('"') && other.ends_with('"') && other.len() >= 2)
            {
                return js_string(&other[1..other.len() - 1]);
            }
            if other.len() <= 24
                && other.chars().all(|c| c.is_ascii_digit() || matches!(c, '.' | '-' | '+' | 'e' | 'E'))
                && other.chars().any(|c| c.is_ascii_digit())
                && other.parse::<f64>().is_ok()
            {
                return other.to_string();
            }
            js_string(other)
        }
    }
}

/// A tulajdonsag-utvonalon a szulo objektumig lepo JS elotag.
fn chain_head(out: &mut String, arr: &[String], last: &str) -> bool {
    if arr.is_empty() && last.is_empty() {
        return false;
    }
    out.push_str("var p=");
    out.push_str(&js_array(arr));
    out.push_str(",k=");
    out.push_str(&js_string(last));
    out.push_str(";var o=window;for(var i=0;i<p.length&&o!=null;i++){try{o=o[p[i]];}catch(e){o=null;}}if(o==null)return;");
    true
}

/// Egy scriptlet szabalybol JS reszletet keszit; `None`, ha nem tamogatott / hibas.
fn scriptlet_snippet(name: &str, args: &[String]) -> Option<String> {
    match name {
        "set-constant" => {
            let (arr, last) = prop_parts(args.first()?)?;
            let val = js_value(args.get(1).map(|s| s.as_str()).unwrap_or(""));
            let mut js = String::new();
            if !chain_head(&mut js, &arr, &last) {
                return None;
            }
            js.push_str("var v=");
            js.push_str(&val);
            js.push_str(";try{var d=Object.getOwnPropertyDescriptor(o,k);if(d&&!d.configurable)return;Object.defineProperty(o,k,{get:function(){return v;},set:function(){},configurable:true});}catch(e){}");
            Some(wrap_scriptlet(&js))
        }
        "abort-on-property-read" => {
            let (arr, last) = prop_parts(args.first()?)?;
            let mut js = String::new();
            if !chain_head(&mut js, &arr, &last) {
                return None;
            }
            js.push_str("var f=function(){throw new ReferenceError(k+\" is not defined\");};try{Object.defineProperty(o,k,{get:f,set:f,configurable:false});}catch(e){}");
            Some(wrap_scriptlet(&js))
        }
        "abort-on-property-write" => {
            let (arr, last) = prop_parts(args.first()?)?;
            let mut js = String::new();
            if !chain_head(&mut js, &arr, &last) {
                return None;
            }
            js.push_str("var v;try{v=o[k];}catch(e){}var f=function(){throw new ReferenceError(k+\" is not defined\");};try{Object.defineProperty(o,k,{get:function(){return v;},set:f,configurable:true});}catch(e){}");
            Some(wrap_scriptlet(&js))
        }
        "no-xhr-if" | "no-fetch-if" => {
            let mut srcs: Vec<String> = Vec::new();
            for a in args {
                if let Some(src) = pattern_to_js_regex(a) {
                    if !srcs.is_empty() && srcs.contains(&src) {
                        continue;
                    }
                    srcs.push(src);
                }
            }
            if srcs.is_empty() {
                return None;
            }
            let mut regs = String::from("var R=[");
            for (i, src) in srcs.iter().enumerate() {
                if i > 0 {
                    regs.push(',');
                }
                regs.push_str("new RegExp(");
                regs.push_str(&js_string(src));
                regs.push_str(",\"i\")");
            }
            regs.push_str("];var T=function(u){u=String(u==null?\"\":u);for(var i=0;i<R.length;i++){try{if(R[i].test(u))return true;}catch(e){}}return false;};");
            let mut js = String::new();
            js.push_str(&regs);
            if name == "no-xhr-if" {
                js.push_str("var X=window.XMLHttpRequest;if(!X||!X.prototype||X.prototype.__mvpNx)return;X.prototype.__mvpNx=true;var op=X.prototype.open,se=X.prototype.send;X.prototype.open=function(m,u){try{this.__mvpU=u;}catch(e){}return op.apply(this,arguments);};X.prototype.send=function(){var s=this;try{if(T(this.__mvpU)){setTimeout(function(){try{var e;try{e=new ProgressEvent(\"error\");}catch(x){e=document.createEvent(\"Event\");e.initEvent(\"error\",false,false);}if(typeof s.onerror===\"function\"){try{s.onerror(e);}catch(x){}}s.dispatchEvent(e);}catch(x){}},0);return;}}catch(e){}return se.apply(this,arguments);};");
            } else {
                js.push_str("var F=window.fetch;if(typeof F!==\"function\"||F.__mvpNf)return;var W=function(){var a=arguments,u=a[0];try{if(u&&typeof u===\"object\"&&u.url)u=u.url;}catch(e){}if(T(u)){return Promise.reject(new TypeError(\"Failed to fetch\"));}return F.apply(window,a);};W.__mvpNf=true;try{window.fetch=W;}catch(e){}");
            }
            Some(wrap_scriptlet(&js))
        }
        _ => None,
    }
}

fn wrap_scriptlet(body: &str) -> String {
    format!("(function(){{try{{{body}}}catch(e){{}}}})();")
}

/// Egy `no-xhr-if` / `no-fetch-if` argumentumbol JS RegExp forras.
/// - `/regex/flags` -> a regex tartalma (+ i/m/s flag),
/// - `||host^` / `*` / `^` -> ABP-szeru minta regexként,
/// - minden mas -> egyszeru (kis-nagybetu fuggetlen) reszstring.
fn pattern_to_js_regex(p: &str) -> Option<String> {
    let p = p.trim();
    if p.is_empty() {
        return None;
    }
    // /regex/flags
    if p.starts_with('/') && p.len() >= 3 {
        if let Some(last) = p.rfind('/') {
            if last > 0 {
                let body = &p[1..last];
                let flags = &p[last + 1..];
                if !body.is_empty() && !body.contains('/') && flags.chars().all(|c| matches!(c, 'i' | 'm' | 's')) {
                    let mut f = String::from("i");
                    if flags.contains('m') {
                        f.push('m');
                    }
                    if flags.contains('s') {
                        f.push('s');
                    }
                    let _ = f;
                    return Some(format!("(?:{body})"));
                }
            }
        }
    }
    // csak "method:post" tipusu feltetel: nem tamogatott
    let lower = p.to_ascii_lowercase();
    if lower.starts_with("method:") || lower.starts_with("~method:") {
        return None;
    }
    let (mut s, end_anchor) = match p.strip_suffix('|') {
        Some(rest) => (rest, true),
        None => (p, false),
    };
    let mut re = String::new();
    if let Some(rest) = s.strip_prefix("||") {
        re.push_str("^(?:[a-z][a-z0-9+.-]*:)?//(?:[^/?#]+\\.)?");
        s = rest;
    } else if let Some(rest) = s.strip_prefix('|') {
        re.push('^');
        s = rest;
    }
    for ch in s.chars() {
        match ch {
            '*' => re.push_str(".*"),
            '^' => re.push_str("(?:[^A-Za-z0-9_.%-]|$)"),
            // a pont az ABP-mintaban literal, ezert regexben is escape-elni kell
            c if c.is_ascii_alphanumeric() || matches!(c, '_' | '-' | '~' | '%') => re.push(c),
            c => {
                re.push('\\');
                re.push(c);
            }
        }
    }
    if end_anchor {
        re.push('$');
    }
    if re.is_empty() {
        None
    } else {
        Some(re)
    }
}

// ---------------------------------------------------------------- cookie-sav kezelo

/// A "csak a szukseges sütiket fogadom el / Elutasitom" tipusu gombok szoveg-mintai.
const REJECT_RE: &str = "(?:^|[^a-z])(elutas[ií]t(?:om|ás|asa|ása)?|nem fogadom el|nem j[aá]rulok hozz[aá]|visszautas[ií]t(?:om|ás|ása)?|csak a sz[uü]ks[eé]ges(?:eket)?(?: fogadom el)?|csak alapvet[oő](?:eket)?|reject(?: all)?|decline(?: all)?|deny(?: all)?|refuse(?: all)?|disagree|only essential|essential only|strictly necessary only|do not (?:accept|consent|sell)|don'?t (?:accept|consent))";
const ACCEPT_RE: &str = "(?:^|[^a-z])(elfogadom|elfogad(?:ás|asa)?|hozz[aá]j[aá]rulok|rendben|accept(?: all)?|allow(?: all)?|agree|i agree|got it|ok,? (?:got it|i agree))";

/// A cookie-sav kezelő JS: a "Elfogadom / Elutasitom" gombok automatikus kivalasztasa.
/// Elobb az elutasito gombot keresi (magyar mintak elore), es csak akkor nyul az
/// elfogadohoz, ha az lathato, kattintható, es cookie/hozzajarulas/fixed konteneben van.
/// Ha a szoveg egy ilyen gomb szovege (pl. valodi tartalom), nem kattint.
fn cookie_banner_js() -> String {
    let mut js = String::from("(function(){try{");
    js.push_str("if(window.__mvpCookie)return;window.__mvpCookie=true;");
    js.push_str("var R=new RegExp(");
    js.push_str(&js_string(REJECT_RE));
    js.push_str(",'i'),A=new RegExp(");
    js.push_str(&js_string(ACCEPT_RE));
    js.push_str(",'i');");
    // a sajat segedfuggvenyek
    js.push_str("function vis(e){try{if(!e||!e.getBoundingClientRect)return false;var r=e.getBoundingClientRect();if(r.width<8||r.height<8)return false;var s=getComputedStyle(e);if(s.display==='none'||s.visibility==='hidden'||parseFloat(s.opacity||'1')<0.05)return false;return true;}catch(x){return false;}}");
    js.push_str("function txt(e){try{return (e.innerText||e.textContent||'').replace(/\\s+/g,' ').trim();}catch(x){return '';}}");
    js.push_str("function clickable(e){try{if(!vis(e))return false;if(e.disabled)return false;if(e.getAttribute&&e.getAttribute('aria-disabled')==='true')return false;var l=e.tagName;if(l!=='BUTTON'&&l!=='A'&&l!=='INPUT'&&e.getAttribute('role')!=='button')return false;var im=e.getAttribute('onclick')||'';if(/location|redirect|login|signin|google|facebook|download|pay|buy|cart/i.test(im))return false;return true;}catch(x){return false;}}");
    js.push_str("function cands(re){var out=[];try{var all=document.querySelectorAll('button,a,[role=\"button\"],input[type=\"button\"],input[type=\"submit\"]');for(var i=0;i<all.length;i++){var e=all[i];if(!clickable(e))continue;var t=txt(e)||(e.value||'');if(!t||t.length>46)continue;if(re.test(t))out.push(e);}}catch(x){}return out;}");
    // konténer ellenorzes az elfogadashoz
    js.push_str("function bannerFor(e){try{var n=e;for(var d=0;d<9&&n&&n!==document.body&&n!==document.documentElement;d++,n=n.parentElement){if(!vis(n))continue;var s=getComputedStyle(n);var pos=(s.position||'')+' '+(s.zIndex||'');var r=n.getBoundingClientRect();var fixed=(s.position==='fixed'||s.position==='sticky');var cls=((typeof n.className==='string')?n.className:'')+' '+(n.id||'');var attr=((n.getAttribute&&n.getAttribute('role'))||'')+' '+((n.getAttribute&&n.getAttribute('aria-label'))||'');var blob=cls+' '+attr+' '+s.backgroundColor+' '+(s.boxShadow||'')+' '+(s.borderRadius||'');var ctx=/cookie|consent|gdpr|privacy|banner|notice|sz[üu]ti?s|[aá]ltal[aá]nos adatv[eé]d/i.test(cls+' '+attr);var txts=(txt(n)||'').toLowerCase();var hasCtx=/cookie|s[üu]ti|consent|hozz[aá]j[aá]rul|adatv[eé]d|privacy|gdpr/.test(txts);var modal=/dialog/i.test((n.getAttribute&&n.getAttribute('role'))||'');if(ctx&&hasCtx&&r.width>=120)return true;if((fixed||modal)&&(hasCtx||parseInt(s.zIndex||'0',10)>50)){if(blob.indexOf('rgb(0, 0, 0) rgb')<0&&s.backgroundColor!=='rgba(0, 0, 0, 0)')return true;if(fixed&&hasCtx)return true;}}return false;}catch(x){return false;}}");
    js.push_str("function run(){try{var rs=cands(R);if(rs.length){var best=null;for(var i=0;i<rs.length;i++){var p=rs[i],bi=i;for(var d=0;d<6&&p.parentElement;d++){p=p.parentElement;if(txt(p).toLowerCase().indexOf('cookie')>=0||txt(p).toLowerCase().indexOf('s'+String.fromCharCode(252)+'ti')>=0){bi+=10;break;}}if(!best||bi>best[0])best=[bi,rs[i]];}try{best[1].click();}catch(x){}return true;}return false;}catch(x){return false;}}");
    js.push_str("function tryAccept(){try{var as=cands(A);for(var i=0;i<as.length;i++){if(i>0)return false;if(bannerFor(as[i])){try{as[i].click();}catch(x){}return true;}}return false;}catch(x){return false;}}");
    // 1) rogton, 2) az oldal betoltese utan nehanszor
    js.push_str("var stage=0;function tick(){try{if(stage===0){if(run()){stage=2;return;}}if(stage===1){if(tryAccept()){stage=2;return;}}}catch(x){}if(stage<2){stage=stage===0?1:2;}}");
    js.push_str("tick();var n=0;var iv=setInterval(function(){try{if(stage>=2||++n>8){clearInterval(iv);return;}tick();}catch(x){clearInterval(iv);}},900);");
    js.push_str("}catch(e){}})();");
    js
}

// ---------------------------------------------------------------- oldal script

/// Az oldalhoz tartozo injektalando JS: kozmetikai CSS + sajat szelektorok +
/// scriptlet-ek + cookie-sav kezelo. Nem blokkolja a lapot, csak a megjelenitest es a viselkedest.
pub fn page_script(page_host: &str, blocking: bool, cookie_banners: bool, user_selectors: &[String]) -> String {
    let host = page_host.trim().trim_end_matches('.').to_ascii_lowercase();
    if host.is_empty() {
        return String::new();
    }
    let fs = LISTS.read().ok().and_then(|g| g.clone());
    let mut parts: Vec<String> = Vec::new();

    // 1) kozmetikai szelektorok (CSS)
    let mut sels: Vec<String> = Vec::new();
    if blocking {
        if let Some(fs) = &fs {
            sels.extend(fs.cosmetic_selectors(&host));
        }
    }
    for s in user_selectors {
        let s = s.trim();
        if !s.is_empty() && !sels.iter().any(|x| x == s) {
            sels.push(s.to_string());
        }
    }
    if !sels.is_empty() {
        let css = format!("{} {{display:none !important;}}", sels.join(","));
        let mut js = String::from("(function(){try{var id='__mvp_cosmetic';var e=document.getElementById(id);if(!e){e=document.createElement('style');e.id=id;(document.head||document.documentElement).appendChild(e);}e.textContent=");
        js.push_str(&js_string(&css));
        js.push_str(";}catch(x){}})();");
        parts.push(js);
    }

    // 2) scriptlet-ek (csak ha a blokkolas aktiv)
    if blocking {
        if let Some(fs) = &fs {
            let rules = fs.scriptlets_for(&host);
            let mut done: Vec<(String, Vec<String>)> = Vec::new();
            for (name, args) in rules {
                if done.iter().any(|(n, a)| n == &name && a == &args) {
                    continue;
                }
                done.push((name.clone(), args.clone()));
                if let Some(snippet) = scriptlet_snippet(&name, &args) {
                    parts.push(snippet);
                }
            }
        }
    }

    // 3) cookie-sav kezelo
    if cookie_banners {
        parts.push(cookie_banner_js());
    }

    parts.join("")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn blocks_known_trackers() {
        let mut b = Blocker::new();
        assert!(b.should_block("https://ad.doubleclick.net/ddm/ad?x=1", false));
        assert!(b.should_block("https://www.googletagmanager.com/gtm.js", false));
        assert!(b.should_block("https://CONNECT.facebook.net/en_US/sdk.js", false));
        assert!(b.should_block("https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js", false));
        assert_eq!(b.blocked, 4);
    }

    #[test]
    fn does_not_block_normal_sites_or_main_frame() {
        let mut b = Blocker::new();
        assert!(!b.should_block("https://example.com/", false));
        assert!(!b.should_block("https://notdoubleclick.net/", false));
        assert!(!b.should_block("https://index.hu/", true));
        // fo keretet akkor sem blokkoljuk, ha egyebkent listas host
        assert!(!b.should_block("https://doubleclick.net/", true));
        assert!(!b.should_block("data:text/html,hello", false));
        assert_eq!(b.blocked, 0);
    }

    #[test]
    fn respects_enabled_flag() {
        let mut b = Blocker::new();
        b.enabled = false;
        assert!(!b.should_block("https://ad.doubleclick.net/x", false));
    }

    #[test]
    fn rules_are_clean() {
        for r in RULES {
            assert_eq!(*r, r.to_ascii_lowercase(), "nagybetus szabaly: {r}");
            assert!(!r.starts_with('.') && !r.ends_with('.'), "pontos szabaly kell: {r}");
            assert!(!r.contains("://"), "csak host: {r}");
        }
    }

    #[test]
    fn request_blocking_with_type_and_page() {
        let mut b = Blocker::new();
        // fo keret (Document) soha
        assert_eq!(b.decide_request("https://ad.doubleclick.net/x", "site.hu", ResourceType::Document), NetAction::Allow);
        // ismert host aleroforas
        assert_eq!(b.decide_request("https://ad.doubleclick.net/x.js", "site.hu", ResourceType::Script), NetAction::Block);
        // normal oldal
        assert_eq!(b.decide_request("https://example.com/a.png", "example.com", ResourceType::Image), NetAction::Allow);
        assert_eq!(b.blocked, 1);
        assert!(b.should_block_request("https://ad.doubleclick.net/x.js", "site.hu", ResourceType::Script));
    }

    #[test]
    fn js_string_escapes() {
        let s = js_string("a\"b\\c</style>");
        assert_eq!(s, "\"a\\\"b\\\\c\\u003c/style\\u003e\"");
    }

    #[test]
    fn list_validation_rejects_garbage() {
        assert!(!valid_list_text(""));
        assert!(!valid_list_text("<html><body>404</body></html>"));
        assert!(!valid_list_text("{\"error\":\"not found\"}"));
        assert!(!valid_list_text("||ads.example.com^\n"));
        let mut good = String::from("[Adblock Plus 2.0]\n! Title: test\n");
        for i in 0..120 {
            good.push_str(&format!("||tracker{i}.example.com^\n"));
        }
        assert!(valid_list_text(&good));
        // csak komment / ures sorok: nem ervenyes lista
        let mut comments = String::from("! csak komment\n");
        for _ in 0..400 {
            comments.push_str("! meg egy sor\n");
        }
        assert!(!valid_list_text(&comments));
    }

    #[test]
    fn list_config_enable_disable_and_reload() {
        // minden lista be, majd az EasyList ki
        configure(None, [true, true, true]);
        reload();
        assert!(lists_loaded());
        let (net_all, cos_all) = lists_counts();
        assert!(net_all > 50_000, "net_all={net_all}");
        let json = lists_json();
        assert!(json.contains("\"key\":\"easylist\""));
        assert!(json.contains("\"fromDisk\":false"));
        assert!(json.contains("\"loading\":false"));
        assert!(json.contains("https://easylist.to/easylist/easylist.txt"));
        assert!(set_list_enabled("easylist", false));
        assert!(!set_list_enabled("nincsilyen", true));
        let (net_off, cos_off) = lists_counts();
        assert!(net_off < net_all, "kikapcsolt EasyList utan kevesebb szabaly kell: {net_off} < {net_all}");
        assert!(cos_off < cos_all);
        let json2 = lists_json();
        assert!(json2.contains("\"key\":\"easylist\",\"label\":\"EasyList\",\"url\":\"https://easylist.to/easylist/easylist.txt\",\"enabled\":false"));
        // vissza
        assert!(set_list_enabled("easylist", true));
        assert_eq!(lists_counts(), (net_all, cos_all));
    }

    #[test]
    fn page_script_composes_parts() {
        configure(None, [true, true, true]);
        reload();
        let s = page_script("accuweather.com", true, false, &[String::from(".sajat-reklam")]);
        assert!(s.contains("__mvp_cosmetic"));
        assert!(s.contains(".sajat-reklam"));
        assert!(s.contains("Object.defineProperty"));
        assert!(!s.contains("__mvpCookie"));
        // blokkolas ki: csak a sajat szelektor marad (meg cookie-sav, ha be van kapcsolva)
        let s2 = page_script("accuweather.com", false, true, &[String::from(".sajat-reklam")]);
        assert!(s2.contains(".sajat-reklam"));
        assert!(!s2.contains("Object.defineProperty"));
        assert!(s2.contains("__mvpCookie"));
        // ismeretlen oldal: csak a sajat + cookie
        let s3 = page_script("peldaoldal.hu", true, false, &[]);
        assert!(s3.is_empty() || s3.contains("__mvp_cosmetic"));
        // ures host: semmi
        assert!(page_script("", true, true, &[String::from(".x")]).is_empty());
    }

    #[test]
    fn scriptlet_snippets_are_generated() {
        let s = scriptlet_snippet("set-constant", &["Navigator.prototype.globalPrivacyControl".into(), "false".into()]).unwrap();
        assert!(s.contains("var p=[\"Navigator\",\"prototype\"],k=\"globalPrivacyControl\""));
        assert!(s.contains("var v=false"));
        let s = scriptlet_snippet("abort-on-property-read", &["popupShown".into()]).unwrap();
        assert!(s.contains("ReferenceError"));
        let s = scriptlet_snippet("abort-on-property-write", &["a.b".into()]).unwrap();
        assert!(s.contains("var p=[\"a\"],k=\"b\""));
        let s = scriptlet_snippet("no-fetch-if", &["/ads/".into(), "||tracker.hu^".into()]).unwrap();
        assert!(s.contains("window.fetch=W"));
        assert!(s.contains("new RegExp(\"(?:ads)\",\"i\")"));
        // a RegExp forras JS stringkent van beagyazva, ezert a backslash duplazodik
        assert!(s.contains("tracker\\\\.hu"));
        assert!(s.contains("RegExp(\"^(?:[a-z]"));
        let s = scriptlet_snippet("no-xhr-if", &["/\\/ad\\//".into()]).unwrap();
        assert!(s.contains("XMLHttpRequest"));
        // nem tamogatott / hibas
        assert!(scriptlet_snippet("ismeretlen", &["x".into()]).is_none());
        assert!(scriptlet_snippet("set-constant", &[]).is_none());
        assert!(scriptlet_snippet("no-xhr-if", &["method:post".into()]).is_none());
    }

    #[test]
    fn pattern_conversion() {
        assert_eq!(pattern_to_js_regex("/ads/").as_deref(), Some("(?:ads)"));
        assert_eq!(pattern_to_js_regex("/ads/banner.js").as_deref(), Some("\\/ads\\/banner\\.js"));
        assert_eq!(pattern_to_js_regex("||ads.example.com^").as_deref(), Some("^(?:[a-z][a-z0-9+.-]*:)?//(?:[^/?#]+\\.)?ads\\.example\\.com(?:[^A-Za-z0-9_.%-]|$)"));
        assert_eq!(pattern_to_js_regex("*/ads/*").as_deref(), Some(".*\\/ads\\/.*"));
        assert_eq!(pattern_to_js_regex("pelda.hu").as_deref(), Some("pelda\\.hu"));
        assert_eq!(pattern_to_js_regex("method:post"), None);
        assert_eq!(pattern_to_js_regex("  "), None);
    }

    #[test]
    fn cookie_js_has_reject_first_and_accept_guard() {
        let js = cookie_banner_js();
        assert!(js.contains("__mvpCookie"));
        assert!(js.to_lowercase().contains("elutas"));
        assert!(js.contains("reject"));
        assert!(js.contains("accept"));
        assert!(js.contains("bannerFor"));
        // a két minta kulonallo regexkent szerepel
        assert!(js.contains("var R=new RegExp("));
        assert!(js.contains("var A=new RegExp(") || js.contains(",A=new RegExp("));
        // a JS aposztrófot/quote-ot megfeleloen escape-eltuk
        assert!(!js.contains("\\u0000"));
    }

    #[test]
    fn redirect_wire_codes() {
        assert_eq!(redirect_wire(RedirectKind::Js), 2);
        assert_eq!(redirect_wire(RedirectKind::Image), 3);
        assert_eq!(redirect_wire(RedirectKind::Text), 4);
        assert_eq!(redirect_wire(RedirectKind::Json), 5);
        assert_eq!(redirect_wire(RedirectKind::Css), 6);
    }
}
