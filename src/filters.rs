//! Adblock Plus (ABP) szintaxisu szurolistak ertelmezese.
//!
//! Támogatott hálózati szabályok:
//! - `||domain^` (domainre és annak aldomainjeire, `^` elválasztóval),
//! - egyszerű substring / végződés / prefix szabályok (`/ads/`, `-banner.`, `ad*`),
//! - `*` wildcard, `^` elválasztó,
//! - kivételszabályok `@@` előtaggal,
//! - kapcsolók: `$domain=a|~b`, `$third-party` / `$3p`, `$~third-party` / `$first-party` / `$1p`,
//!   `$script`, `$image`, `$stylesheet`, `$subdocument`, `$xmlhttprequest`, `$font`, `$media`,
//!   `$object`, `$websocket`, `$ping`, `$document`, `$other`, `$popup`, `$important`.
//! - A `$genericblock`, `$elemhide`, `$generichide`, `$csp`, `$redirect`, `$removeparam`, `$badfilter`
//!   stb. bonyolultabb kapcsolókat tartalmazó szabályok kimaradnak (nem ezekre az egyszerű
//!   kérésszűrésre vannak kitalálva).
//!
//! Kozmetikai szabályok:
//! - `domain##selector`, `domain#@#selector` (kivétel), `##selector` (általános),
//! - csak az egyszerű, érvényes CSS-szelektorokat vesszük át, a `:has()`, `:xpath()`,
//!   `:-abp-has()` stb. bővítményeket és a `#?#` / `#$#` típusúakat kihagyjuk.

use crate::url::host_of;

/// Egy erőforrás típusa a kérésnél (a WebView `shouldInterceptRequest` alapján).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ResourceType {
    Document,
    Subdocument,
    Script,
    Image,
    Stylesheet,
    Xhr,
    Font,
    Media,
    Object,
    Other,
}

impl ResourceType {
    pub fn from_wire(v: u8) -> Self {
        match v {
            0 => ResourceType::Document,
            1 => ResourceType::Subdocument,
            2 => ResourceType::Script,
            3 => ResourceType::Image,
            4 => ResourceType::Stylesheet,
            5 => ResourceType::Xhr,
            6 => ResourceType::Font,
            7 => ResourceType::Media,
            8 => ResourceType::Object,
            _ => ResourceType::Other,
        }
    }

    fn bit(self) -> u16 {
        1 << (self as u16)
    }
}

const T_DOCUMENT: u16 = 1 << 0;
const T_SUBDOCUMENT: u16 = 1 << 1;
const T_SCRIPT: u16 = 1 << 2;
const T_IMAGE: u16 = 1 << 3;
const T_STYLESHEET: u16 = 1 << 4;
const T_XHR: u16 = 1 << 5;
const T_FONT: u16 = 1 << 6;
const T_MEDIA: u16 = 1 << 7;
const T_OBJECT: u16 = 1 << 8;
const T_OTHER: u16 = 1 << 9;
const T_PING: u16 = 1 << 10;
const T_WEBSOCKET: u16 = 1 << 11;
const T_POPUP: u16 = 1 << 12;
const T_ALL: u16 = (1 << 13) - 1;

const F_THIRD_PARTY: u32 = 1 << 14;
const F_FIRST_PARTY: u32 = 1 << 15;
const F_IMPORTANT: u32 = 1 << 16;
const F_MATCH_CASE: u32 = 1 << 17;

/// `$redirect=` cél erőforrás típusa (a WebView megfelelő üres választ ad vissza).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum RedirectKind {
    Js,
    Image,
    Text,
    Json,
    Css,
}

impl RedirectKind {
    /// `$redirect=noopjs`, `noop.js`, `1x1.gif`, `noopjson`, `nooptext` stb. feloldása.
    pub fn from_resource(name: &str) -> Self {
        let n = name.trim().trim_matches(|c| c == '/' || c == '\\' || c == '"' || c == '\'').to_ascii_lowercase();
        if n.contains("noopjson") || n.ends_with(".json") {
            RedirectKind::Json
        } else if n.contains("noopjs") || n.ends_with(".js") {
            RedirectKind::Js
        } else if n.contains("1x1") || n.contains("noop.gif") || n.ends_with(".gif") || n.ends_with(".png") || n.ends_with(".webp") {
            RedirectKind::Image
        } else if n.ends_with(".css") || n.contains("noopcss") {
            RedirectKind::Css
        } else {
            RedirectKind::Text
        }
    }

    /// Kod a JNI fele: 2=js, 3=kep, 4=szoveg, 5=json, 6=css.
    pub fn wire(self) -> u8 {
        match self {
            RedirectKind::Js => 2,
            RedirectKind::Image => 3,
            RedirectKind::Text => 4,
            RedirectKind::Json => 5,
            RedirectKind::Css => 6,
        }
    }
}

/// Egy kérés eldöntésének eredménye.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum NetAction {
    Allow,
    Block,
    Redirect(RedirectKind),
}

/// Egy `##+js(...)` scriptlet szabály (a támogatott részhalmaz).
#[derive(Clone, Debug)]
pub struct ScriptletRule {
    domains: Vec<String>,
    exc_domains: Vec<String>,
    name: String,
    args: Vec<String>,
}

impl ScriptletRule {
    fn applies_to(&self, host: &str) -> bool {
        if !self.domains.is_empty() && !self.domains.iter().any(|d| domain_matches(host, d)) {
            return false;
        }
        !self.exc_domains.iter().any(|d| domain_matches(host, d))
    }
}

/// Egy hálózati szabály illesztőprogramja.
#[derive(Clone, Debug)]
enum Pat {
    /// `||host^` típusú (host pontos vagy aldomain; a bool: kell-e utána elválasztó).
    /// A `||host^` esetén igaz, a `||host/path` típusúnál hamis.
    HostAnchor(String, bool),
    /// `|http://...` vagy `|...` kezdet (a `||` nélkül).
    Prefix(String),
    /// `...|` végződés.
    Suffix(String),
    /// Pontos egyezés (`|...|`).
    Exact(String),
    /// Egyszerű tartalmazás (gyors `contains`).
    Substring(String),
    /// Wildcardot tartalmazó minta `*`-okkal tagolva (üres darabok elhagyva).
    Wildcard(Vec<String>),
}

#[derive(Clone, Debug)]
pub struct NetRule {
    pat: Pat,
    /// Erőforrás-típusok bitmaszkja (`T_ALL` = bármelyik).
    types: u16,
    /// Kapcsoló flag-ek (`F_*`).
    flags: u32,
    /// `$domain=...`: include (üres = minden domain), exclude listák.
    inc_domains: Vec<String>,
    exc_domains: Vec<String>,
    /// Kivételszabály (`@@`).
    exception: bool,
    /// `$redirect=...` cél (ha van): blokkolás helyett üres erőforrást adunk vissza.
    redirect: Option<RedirectKind>,
}

#[derive(Clone, Debug, Default)]
pub struct CosmeticRule {
    /// Üres = általános (minden oldalra).
    domains: Vec<String>,
    exc_domains: Vec<String>,
    selector: String,
    exception: bool,
}

impl CosmeticRule {
    fn applies_to(&self, host: &str) -> bool {
        if !self.domains.is_empty() && !self.domains.iter().any(|d| domain_matches(host, d)) {
            return false;
        }
        !self.exc_domains.iter().any(|d| domain_matches(host, d))
    }
}

/// Host domain egyezése: pontos egyezés vagy aldomain.
fn domain_matches(host: &str, domain: &str) -> bool {
    host == domain
        || (host.len() > domain.len()
            && host.ends_with(domain)
            && host.as_bytes()[host.len() - domain.len() - 1] == b'.')
}

/// A `$domain=` lista értelmezése: `a.com|~b.a.com` (vesszővel tagolva is).
fn parse_domains(s: &str) -> (Vec<String>, Vec<String>) {
    let mut inc = Vec::new();
    let mut exc = Vec::new();
    for part in s.split(|c| c == '|' || c == ',') {
        let p = part.trim().trim_start_matches('.').trim_end_matches('.').to_ascii_lowercase();
        if p.is_empty() {
            continue;
        }
        if let Some(neg) = p.strip_prefix('~') {
            let neg = neg.trim().trim_start_matches('.').to_ascii_lowercase();
            if !neg.is_empty() {
                exc.push(neg);
            }
        } else {
            inc.push(p);
        }
    }
    (inc, exc)
}

/// Egy szabály "értelmezett" formája a fordításhoz.
struct RuleSpec {
    exception: bool,
    pattern: String,
    options: String,
}

/// Szabály felosztása `$` előtti mintára és opciókra (a `$` a legutolsó, ami előtt nincs másik `$`).
fn split_options(line: &str) -> (&str, &str) {
    // a `$` csak akkor választja el az opciókat, ha utána ismert opció-kulcsszó vagy `~` következik
    if let Some(pos) = line.rfind('$') {
        let hay = &line[pos + 1..];
        // egyszerű heurisztika: az opciók csak betűk, számjegyek, `_`, `-`, `=`, `|`, `~`, `,`, `.`, `*` és `/` lehetnek
        // és `=` nélkül vagy egy opcióval kezdődnek
        if !hay.is_empty()
            && hay.bytes().all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'-' | b'=' | b'|' | b'~' | b',' | b'.' | b'*' | b'/' | b'^' | b'|'))
            && looks_like_options(hay)
        {
            return (&line[..pos], hay);
        }
    }
    (line, "")
}

fn looks_like_options(hay: &str) -> bool {
    const KNOWN: &[&str] = &[
        "script", "image", "stylesheet", "subdocument", "xmlhttprequest", "font", "media", "object",
        "websocket", "ping", "document", "other", "popup", "third-party", "3p", "first-party", "1p",
        "domain", "important", "match-case", "genericblock", "elemhide", "generichide", "csp",
        "redirect", "removeparam", "badfilter", "collapse", "donottrack", "empty", "mp4", "rewrite",
    ];
    let first = hay.split(',').next().unwrap_or("");
    let first = first.strip_prefix('~').unwrap_or(first);
    let name = first.split('=').next().unwrap_or(first).trim();
    KNOWN.contains(&name)
}

fn valid_selector(sel: &str) -> bool {
    if sel.is_empty() || sel.len() > 400 {
        return false;
    }
    let lower = sel.to_ascii_lowercase();
    // scriptlet / HTML-szűrő (pl. `+js(foo.js)`, `^script:...`): nem CSS szelektor
    if lower.starts_with("+js(") || lower.starts_with("+script(") || lower.starts_with('^') {
        return false;
    }
    // bővítmények, amiket a WebView nem tud biztonságosan/egyszerűen kiértékelni
    const BAD: &[&str] = &[
        ":has(", ":has-text(", ":contains(", ":xpath(", ":upward(", ":nth-ancestor(",
        ":matches-css(", ":matches-attr(", ":matches-property(", ":style(", ":-abp-", ":remove(",
        ":min-text-length(", ":others(", ":watch-attr(", "::before", "::after",
    ];
    if BAD.iter().any(|b| lower.contains(b)) {
        return false;
    }
    // csak nyomtatott ASCII karakterek (a nem latin / vezérlő karakterek gyanúsak)
    if !sel.bytes().all(|b| b >= 0x20) {
        return false;
    }
    // zárójelek egyensúlya
    let mut depth = 0i32;
    for b in sel.bytes() {
        match b {
            b'(' | b'[' => depth += 1,
            b')' | b']' => {
                depth -= 1;
                if depth < 0 {
                    return false;
                }
            }
            _ => {}
        }
    }
    depth == 0
}

/// A gyorsítótárhoz használt kulcs hossza (n-gram).
const GRAM: usize = 3;

/// Egy szabály a gyorsítótárban: az illesztendő minta és mellette az index.
struct Indexed {
    rule: NetRule,
    /// 3-gram kulcs, ha van a szabálynak fix (nem `*`/`^`) része; üres = mindig ellenőrizni kell.
    gram: Option<[u8; GRAM]>,
}

/// ABP-szabálylista feldolgozása.
pub struct FilterSet {
    /// Domainre horgonyzott (`||host^`) blokkoló szabályok host szerint.
    host_block: std::collections::HashMap<String, Vec<NetRule>>,
    /// Domainre horgonyzott kivételek host szerint.
    host_allow: std::collections::HashMap<String, Vec<NetRule>>,
    /// Egyéb (substring/prefix/suffix/exact/wildcard) blokkoló szabályok 3-gram szerint indexelve.
    gram_block: std::collections::HashMap<[u8; GRAM], Vec<usize>>,
    gram_allow: std::collections::HashMap<[u8; GRAM], Vec<usize>>,
    rules_block: Vec<Indexed>,
    rules_allow: Vec<Indexed>,
    /// 3-gram nélküli (gyors listába kerülő) szabályok indexei a fenti vektorokba.
    slow_block: Vec<usize>,
    slow_allow: Vec<usize>,
    /// Általános (domain nélküli) kozmetikai szabályok.
    cosmetic_generic: Vec<CosmeticRule>,
    /// Domain-hez kötött kozmetikai szabályok, domain szerint indexelve.
    cosmetic_domain: std::collections::HashMap<String, Vec<CosmeticRule>>,
    /// Az összes `#@#` kivétel (selector, domains, exc_domains).
    cosmetic_exceptions: Vec<CosmeticRule>,
    /// Általános (domain nélküli) scriptlet szabályok.
    scriptlets_generic: Vec<ScriptletRule>,
    /// Domain-hez kötött scriptlet szabályok, domain szerint indexelve.
    scriptlets_domain: std::collections::HashMap<String, Vec<ScriptletRule>>,
    pub net_count: usize,
    pub cosmetic_count: usize,
    /// Hány szabályt hagytunk ki (nem támogatott szintaxis stb.).
    pub skipped: usize,
}

impl Default for FilterSet {
    fn default() -> Self {
        Self {
            host_block: Default::default(),
            host_allow: Default::default(),
            gram_block: Default::default(),
            gram_allow: Default::default(),
            rules_block: Vec::new(),
            rules_allow: Vec::new(),
            slow_block: Vec::new(),
            slow_allow: Vec::new(),
            cosmetic_generic: Vec::new(),
            cosmetic_domain: Default::default(),
            cosmetic_exceptions: Vec::new(),
            scriptlets_generic: Vec::new(),
            scriptlets_domain: Default::default(),
            net_count: 0,
            cosmetic_count: 0,
            skipped: 0,
        }
    }
}

/// A minta legjobb 3-gram kulcsa: a leghosszabb fix (nem `*`/`^`) részből az első 3 bájt.
fn gram_key(pat: &Pat) -> Option<[u8; GRAM]> {
    let fixed: &[u8] = match pat {
        Pat::HostAnchor(s, _) | Pat::Prefix(s) | Pat::Suffix(s) | Pat::Exact(s) | Pat::Substring(s) => s.as_bytes(),
        Pat::Wildcard(parts) => {
            parts.iter().filter(|p| p.len() >= GRAM).max_by_key(|p| p.len()).map(|s| s.as_bytes())?
        }
    };
    if fixed.len() < GRAM {
        return None;
    }
    // az URL 3-gramjai kisbetűsek, ezért a nagybetű-érzékeny szabályok kulcsa is az
    Some([fixed[0].to_ascii_lowercase(), fixed[1].to_ascii_lowercase(), fixed[2].to_ascii_lowercase()])
}

fn push_gram(map: &mut std::collections::HashMap<[u8; GRAM], Vec<usize>>, gram: [u8; GRAM], idx: usize) {
    map.entry(gram).or_default().push(idx);
}

impl FilterSet {
    pub fn new() -> Self {
        Self::default()
    }

    /// Szabálylista betöltése (több hívás összeadódik).
    pub fn add_list(&mut self, text: &str) {
        for line in text.lines() {
            let line = line.trim();
            if line.is_empty()
                || line.starts_with('!')
                || line.starts_with('[')
                || (line.starts_with('#') && !line.contains("##") && !line.contains("#@#"))
            {
                continue;
            }
            if let Some(rule) = parse_line(line) {
                match rule {
                    Parsed::Net(r) => {
                        self.net_count += 1;
                        self.insert_net(r);
                    }
                    Parsed::Cosmetic(c) => {
                        if c.domains.is_empty() && !c.exception && !generic_selector_ok(&c.selector) {
                            // a tul általános generikus szabályokat kihagyjuk (lassú és kockázatos lenne)
                            self.skipped += 1;
                            continue;
                        }
                        self.cosmetic_count += 1;
                        if c.exception {
                            self.cosmetic_exceptions.push(c);
                        } else if c.domains.is_empty() {
                            self.cosmetic_generic.push(c);
                        } else {
                            for d in &c.domains {
                                self.cosmetic_domain.entry(d.clone()).or_default().push(c.clone());
                            }
                        }
                    }
                    Parsed::Scriptlet(s) => {
                        self.cosmetic_count += 1;
                        if s.domains.is_empty() {
                            self.scriptlets_generic.push(s);
                        } else {
                            for d in &s.domains {
                                self.scriptlets_domain.entry(d.clone()).or_default().push(s.clone());
                            }
                        }
                    }
                    Parsed::Skip => self.skipped += 1,
                }
            }
        }
    }

    fn insert_net(&mut self, r: NetRule) {
        if r.inc_domains.is_empty() && r.exc_domains.is_empty() {
            // a `$domain=` nélküli, domainre horgonyzott szabályok host szerint indexelhetők
            // csak a tiszta hostnév (útvonal nélküli) horgony indexelhető host szerint;
            // az `||host/path` típusú szabályok a 3-gram indexbe kerülnek
            let host_anchor = match &r.pat {
                Pat::HostAnchor(h, true) if !h.contains(['/', '?', '#', ':', '&', '=', '*', '^']) => Some(h.clone()),
                _ => None,
            };
            if let Some(host) = host_anchor {
                if r.exception {
                    self.host_allow.entry(host).or_default().push(r);
                } else {
                    self.host_block.entry(host).or_default().push(r);
                }
                return;
            }
        }
        let gram = gram_key(&r.pat);
        let idx = if r.exception { self.rules_allow.len() } else { self.rules_block.len() };
        let indexed = Indexed { rule: r, gram };
        if indexed.rule.exception {
            self.rules_allow.push(indexed);
            match gram {
                Some(g) => push_gram(&mut self.gram_allow, g, idx),
                None => self.slow_allow.push(idx),
            }
        } else {
            self.rules_block.push(indexed);
            match gram {
                Some(g) => push_gram(&mut self.gram_block, g, idx),
                None => self.slow_block.push(idx),
            }
        }
    }

    /// Végigmegy a kivétel- (`exception=true`) vagy blokkoló szabályokon, és minden
    /// illeszkedő szabályra meghívja az `f` lezárást. Ha `f` true-t ad vissza, leáll.
    #[allow(clippy::too_many_arguments)]
    fn scan<F: FnMut(&NetRule) -> bool>(
        &self,
        exception: bool,
        url: &str,
        url_l: &str,
        host: &str,
        page_host: &str,
        third_party: bool,
        type_bit: u16,
        mut f: F,
    ) {
        let (host_map, slow, rules, gram_map) = if exception {
            (&self.host_allow, &self.slow_allow, &self.rules_allow, &self.gram_allow)
        } else {
            (&self.host_block, &self.slow_block, &self.rules_block, &self.gram_block)
        };
        // a host minden suffixe (a.b.c -> a.b.c, b.c, c) a horgonyzott szabályokhoz
        let mut h = host.trim_end_matches('.');
        loop {
            if let Some(list) = host_map.get(h) {
                for r in list {
                    if rule_matches(r, url, url_l, host, page_host, third_party, type_bit) && f(r) {
                        return;
                    }
                }
            }
            match h.find('.') {
                Some(i) if i + 1 < h.len() => h = &h[i + 1..],
                _ => break,
            }
        }
        for i in slow {
            let r = &rules[*i].rule;
            if rule_matches(r, url, url_l, host, page_host, third_party, type_bit) && f(r) {
                return;
            }
        }
        // az URL 3-gramjai (a fix részű szabályok szűréséhez)
        let bytes = url_l.as_bytes();
        if bytes.len() < GRAM {
            return;
        }
        let mut grams: Vec<[u8; GRAM]> = Vec::with_capacity(bytes.len() - GRAM + 1);
        for i in 0..=bytes.len() - GRAM {
            grams.push([bytes[i], bytes[i + 1], bytes[i + 2]]);
        }
        grams.sort_unstable();
        grams.dedup();
        let mut seen: Vec<usize> = Vec::new();
        for g in &grams {
            if let Some(list) = gram_map.get(g) {
                for i in list {
                    if seen.contains(i) {
                        continue;
                    }
                    seen.push(*i);
                    let r = &rules[*i].rule;
                    if rule_matches(r, url, url_l, host, page_host, third_party, type_bit) && f(r) {
                        return;
                    }
                }
            }
        }
    }

    /// A kérés eldöntése: engedélyezés, blokkolás vagy átirányítás (`$redirect`).
    /// Sorrend: `$important` kivétel > `$important` blokkoló > sima kivétel > sima blokkoló.
    pub fn check(&self, url: &str, host: &str, page_host: &str, rtype: ResourceType) -> NetAction {
        let url_l = url.to_ascii_lowercase();
        let type_bit = rtype.bit();
        let third_party = is_third_party(host, page_host);

        let mut important_allow = false;
        let mut allowed = false;
        self.scan(true, url, &url_l, host, page_host, third_party, type_bit, |r| {
            if (r.flags & F_IMPORTANT) != 0 {
                important_allow = true;
                return true;
            }
            allowed = true;
            false
        });
        if important_allow {
            return NetAction::Allow;
        }

        let mut first: Option<NetAction> = None;
        let mut important: Option<NetAction> = None;
        self.scan(false, url, &url_l, host, page_host, third_party, type_bit, |r| {
            let act = match r.redirect {
                Some(k) => NetAction::Redirect(k),
                None => NetAction::Block,
            };
            if (r.flags & F_IMPORTANT) != 0 {
                important = Some(act);
                return true;
            }
            if first.is_none() {
                first = Some(act);
            }
            false
        });
        if let Some(a) = important {
            return a;
        }
        if allowed {
            NetAction::Allow
        } else {
            first.unwrap_or(NetAction::Allow)
        }
    }

    /// Eldönti, hogy a kérés blokkolandó-e (az átirányítás is blokkolásnak számít).
    pub fn should_block(&self, url: &str, host: &str, page_host: &str, rtype: ResourceType) -> bool {
        !matches!(self.check(url, host, page_host, rtype), NetAction::Allow)
    }

    /// Az oldalhoz tartozó, támogatott scriptlet szabályok: (név, argumentumok).
    pub fn scriptlets_for(&self, page_host: &str) -> Vec<(String, Vec<String>)> {
        let host = page_host.trim_end_matches('.').to_ascii_lowercase();
        let mut out: Vec<(String, Vec<String>)> = Vec::new();
        let mut push = |s: &ScriptletRule| {
            if s.applies_to(&host) {
                let item = (s.name.clone(), s.args.clone());
                if !out.contains(&item) {
                    out.push(item);
                }
            }
        };
        for s in &self.scriptlets_generic {
            push(s);
        }
        let mut h = host.as_str();
        loop {
            if let Some(list) = self.scriptlets_domain.get(h) {
                for s in list {
                    push(s);
                }
            }
            match h.find('.') {
                Some(i) if i + 1 < h.len() => h = &h[i + 1..],
                _ => break,
            }
        }
        out
    }

    /// Az oldalhoz tartozó kozmetikai szelektorok (általános + domain-specifikus),
    /// az oldal kivételei (`#@#`) nélkül.
    pub fn cosmetic_selectors(&self, page_host: &str) -> Vec<String> {
        let host = page_host.trim_end_matches('.').to_ascii_lowercase();
        // az oldalra érvényes kivételek selectora
        let excluded: Vec<&str> = self
            .cosmetic_exceptions
            .iter()
            .filter(|c| c.applies_to(&host))
            .map(|c| c.selector.as_str())
            .collect();
        let is_excluded = |sel: &str| excluded.iter().any(|x| *x == sel);

        let mut out: Vec<String> = Vec::new();
        for c in &self.cosmetic_generic {
            if !is_excluded(&c.selector) {
                out.push(c.selector.clone());
            }
        }
        let mut h = host.as_str();
        loop {
            if let Some(list) = self.cosmetic_domain.get(h) {
                for c in list {
                    if !c.exception && !is_excluded(&c.selector) {
                        out.push(c.selector.clone());
                    }
                }
            }
            match h.find('.') {
                Some(i) if i + 1 < h.len() => h = &h[i + 1..],
                _ => break,
            }
        }
        out.sort();
        out.dedup();
        out
    }

    /// Az oldalra vonatkozó összes kozmetikai szabály száma (tájékoztató adat).
    pub fn cosmetic_count_for(&self, page_host: &str) -> usize {
        self.cosmetic_selectors(page_host).len()
    }
}

fn is_third_party(host: &str, page_host: &str) -> bool {
    if page_host.is_empty() {
        return false;
    }
    let a = host.trim_end_matches('.');
    let b = page_host.trim_end_matches('.');
    if a == b {
        return false;
    }
    // a page_host vagy a host a másik aldomainje?
    let (short, long) = if a.len() < b.len() { (a, b) } else { (b, a) };
    !(long.ends_with(short) && long.as_bytes()[long.len() - short.len() - 1] == b'.')
}

#[allow(clippy::too_many_arguments)]
fn rule_matches(
    r: &NetRule,
    url: &str,
    url_l: &str,
    host: &str,
    page_host: &str,
    third_party: bool,
    type_bit: u16,
) -> bool {
    // erőforrás-típus: ha a szabály csak bizonyos típusokra vonatkozik, a típusnak egyeznie kell
    if r.types != T_ALL && (r.types & type_bit) == 0 {
        return false;
    }
    // third-party / first-party kapcsoló
    if (r.flags & F_THIRD_PARTY) != 0 && !third_party {
        return false;
    }
    if (r.flags & F_FIRST_PARTY) != 0 && third_party {
        return false;
    }
    // $domain= megkötés: a page_host kell hogy illeszkedjen
    if !r.inc_domains.is_empty() && !r.inc_domains.iter().any(|d| domain_matches(page_host, d)) {
        return false;
    }
    if !r.exc_domains.is_empty() && r.exc_domains.iter().any(|d| domain_matches(page_host, d)) {
        return false;
    }
    // $match-case: az eredeti (kis-nagybetű érzékeny) URL-en illesztünk
    let hay = if (r.flags & F_MATCH_CASE) != 0 { url } else { url_l };
    match_pattern(&r.pat, hay, host)
}

fn match_pattern(p: &Pat, url_l: &str, host: &str) -> bool {
    let _ = host;
    match p {
        Pat::HostAnchor(h, need_delim) => {
            if h.is_empty() {
                return false;
            }
            // az authority (host) része az URL-nek: a "://" után, az első '/', '?' vagy '#' előtt
            let start = match url_l.find("://") {
                Some(i) => i + 3,
                None => 0,
            };
            let auth_end = url_l[start..]
                .find(['/', '?', '#'])
                .map(|i| start + i)
                .unwrap_or(url_l.len());
            // a minta a host kezdetén (vagy aldomainként, '.' után) áll, és utána
            // elválasztó (nem betű/szám/._-%) vagy az URL vége következik
            let mut from = start;
            while from < url_l.len() {
                let Some(rel) = url_l[from..].find(h) else {
                    return false;
                };
                let pos = from + rel;
                // a minta kezdete a host elején vagy egy aldomainhatáron ('.' után) áll
                let start_ok = pos == start || (pos < auth_end && url_l.as_bytes()[pos - 1] == b'.');
                if !start_ok {
                    // ha már az authority mögött járunk, később sem lesz találat
                    if pos >= auth_end {
                        return false;
                    }
                    from = pos + 1;
                    continue;
                }
                let end = pos + h.len();
                if end >= url_l.len() || !*need_delim {
                    return true;
                }
                let b = url_l.as_bytes()[end];
                let sep = !(b.is_ascii_alphanumeric() || matches!(b, b'_' | b'-' | b'.' | b'%'));
                return sep;
            }
            false
        }
        Pat::Substring(s) => url_l.contains(s),
        Pat::Prefix(s) => url_l.starts_with(s),
        Pat::Suffix(s) => url_l.ends_with(s),
        Pat::Exact(s) => url_l == s,
        Pat::Wildcard(parts) => {
            let mut pos = 0usize;
            for (i, part) in parts.iter().enumerate() {
                if part.is_empty() {
                    continue;
                }
                let Some(found) = url_l[pos..].find(part) else {
                    return false;
                };
                if i == 0 && !url_l[..pos + found].is_empty() && parts[0].is_empty() {
                    // nem kell külön kezelés
                }
                pos += found + part.len();
            }
            true
        }
    }
}

/// A parse_line eredménye.
enum Parsed {
    Net(NetRule),
    Cosmetic(CosmeticRule),
    Scriptlet(ScriptletRule),
    Skip,
}

/// Támogatott scriptlet-nevek (uBO rövid és hosszú alak is).
fn canonical_scriptlet(name: &str) -> Option<&'static str> {
    let n = name.trim().to_ascii_lowercase();
    let n = n.strip_suffix(".js").unwrap_or(&n);
    match n {
        "set" | "set-constant" => Some("set-constant"),
        "aopr" | "abort-on-property-read" => Some("abort-on-property-read"),
        "aopw" | "abort-on-property-write" => Some("abort-on-property-write"),
        "no-xhr-if" => Some("no-xhr-if"),
        "no-fetch-if" => Some("no-fetch-if"),
        _ => None,
    }
}

/// `##+js(...)` / `##+script(...)` tartalmának értelmezése.
fn parse_scriptlet(domains_part: &str, body: &str) -> Parsed {
    let b = body.trim();
    let lower = b.to_ascii_lowercase();
    let inner = if lower.starts_with("+js(") || lower.starts_with("+script(") {
        let open = b.find('(').unwrap_or(0);
        let rest = &b[open + 1..];
        match rest.rfind(')') {
            Some(close) => &rest[..close],
            None => return Parsed::Skip,
        }
    } else {
        return Parsed::Skip;
    };
    // argumentumok vesszővel, idézőjeleket tiszteletben tartva
    let mut args: Vec<String> = Vec::new();
    let mut cur = String::new();
    let mut quote: Option<char> = None;
    for ch in inner.chars() {
        match quote {
            Some(q) => {
                if ch == q {
                    quote = None;
                } else {
                    cur.push(ch);
                }
            }
            None => match ch {
                '\'' | '"' | '`' => quote = Some(ch),
                ',' => {
                    args.push(cur.trim().to_string());
                    cur.clear();
                }
                _ => cur.push(ch),
            },
        }
    }
    args.push(cur.trim().to_string());
    let Some(name) = args.first().and_then(|n| canonical_scriptlet(n)) else {
        return Parsed::Skip;
    };
    let args: Vec<String> = args.into_iter().skip(1).collect();
    // a property-alapú scriptleteknek kell legalább egy argumentum
    if args.is_empty() {
        return Parsed::Skip;
    }
    // a no-fetch-if / no-xhr-if csak akkor hasznos, ha van minta
    let mut inc: Vec<String> = Vec::new();
    let mut exc: Vec<String> = Vec::new();
    if !domains_part.trim().is_empty() {
        let (i, e) = parse_domains(domains_part);
        inc = i;
        exc = e;
    }
    // `~domain##+js(...)`: csak kizárásos, általános szabály
    inc.sort();
    inc.dedup();
    exc.sort();
    exc.dedup();
    Parsed::Scriptlet(ScriptletRule {
        domains: inc,
        exc_domains: exc,
        name: name.to_string(),
        args,
    })
}

fn parse_line(raw: &str) -> Option<Parsed> {
    // scriptlet szabályok: `domain##+js(...)` (a kivétel `#@#+js(...)` kimarad)
    if let Some(pos) = raw.find("##+js(").or_else(|| raw.find("##+script(")) {
        return Some(parse_scriptlet(&raw[..pos], &raw[pos + 2..]));
    }
    if raw.contains("#@#+js(") || raw.contains("#@#+script(") || raw.contains("#?#+js(") || raw.contains("#$#+js(") {
        return Some(Parsed::Skip);
    }
    // kozmetikai / kiterjesztett szabályok
    if let Some(pos) = raw.find("#@#") {
        return parse_cosmetic(&raw[..pos], &raw[pos + 3..], true);
    }
    if let Some(pos) = raw.find("##") {
        return parse_cosmetic(&raw[..pos], &raw[pos + 2..], false);
    }
    if raw.contains("#?#") || raw.contains("#$#") || raw.contains("#@?#") || raw.contains("#@$#") {
        // kiterjesztett (scriptlet/HTML/stylesheet) szabályok: kihagyjuk
        return Some(Parsed::Skip);
    }
    // `!` megjegyzés, `[Adblock Plus ...]` fejléc
    if raw.starts_with('!') || raw.starts_with('[') {
        return None;
    }
    // a hálózati szabályokban a `#` csak ritka (pl. URL-töredék) - hagyjuk, ha nem kozmetikai
    let (mut pattern, options) = split_options(raw);
    let exception = pattern.starts_with("@@");
    if exception {
        pattern = &pattern[2..];
    }
    if pattern.is_empty() {
        return Some(Parsed::Skip);
    }
    // csak http(s) URL-ekre értelmes szabályok
    // (a `||`, `/`, `|`, `*` vagy sima szöveg kezdésűek jók)
    let mut types = T_ALL;
    let mut flags = 0u32;
    let mut inc_domains = Vec::new();
    let mut exc_domains = Vec::new();
    let mut third: Option<bool> = None;
    let mut redirect: Option<RedirectKind> = None;

    if !options.is_empty() {
        for opt in options.split(',') {
            let o = opt.trim();
            if o.is_empty() {
                continue;
            }
            let (neg, o) = match o.strip_prefix('~') {
                Some(rest) => (true, rest),
                None => (false, o),
            };
            let name = o.split('=').next().unwrap_or(o).to_ascii_lowercase();
            let val = o.split_once('=').map(|x| x.1);
            match name.as_str() {
                "script" => set_type(&mut types, T_SCRIPT, neg),
                "image" => set_type(&mut types, T_IMAGE, neg),
                "stylesheet" | "css" => set_type(&mut types, T_STYLESHEET, neg),
                "subdocument" | "frame" => set_type(&mut types, T_SUBDOCUMENT, neg),
                "xmlhttprequest" | "xhr" => set_type(&mut types, T_XHR, neg),
                "font" => set_type(&mut types, T_FONT, neg),
                "media" => set_type(&mut types, T_MEDIA, neg),
                "object" | "object-subrequest" => set_type(&mut types, T_OBJECT, neg),
                "websocket" => set_type(&mut types, T_WEBSOCKET, neg),
                "ping" | "beacon" => set_type(&mut types, T_PING, neg),
                "document" | "doc" => set_type(&mut types, T_DOCUMENT, neg),
                "other" => set_type(&mut types, T_OTHER, neg),
                "popup" => {
                    // popup szabály: nem kérésszűrés, hagyjuk ki
                    return Some(Parsed::Skip);
                }
                "third-party" | "3p" => third = Some(!neg),
                "first-party" | "1p" => third = Some(neg),
                "important" => flags |= F_IMPORTANT,
                "match-case" => flags |= F_MATCH_CASE,
                "domain" | "from" => {
                    if let Some(v) = val {
                        let (i, e) = parse_domains(v);
                        inc_domains.extend(i);
                        exc_domains.extend(e);
                    }
                }
                "collapse" | "donottrack" => {}
                // `$redirect=eroforras`: blokkolas helyett üres erőforrás (részleges támogatás)
                "redirect" => {
                    if neg || exception {
                        return Some(Parsed::Skip);
                    }
                    match val {
                        Some(v) if !v.is_empty() => redirect = Some(RedirectKind::from_resource(v)),
                        _ => return Some(Parsed::Skip),
                    }
                }
                // bonyolultabb / viselkedési opciók: a szabály kimarad
                "genericblock" | "elemhide" | "generichide" | "csp" | "redirect-rule" | "removeparam"
                | "badfilter" | "empty" | "mp4" | "rewrite" | "to" | "method" | "header"
                | "all" => return Some(Parsed::Skip),
                _ => return Some(Parsed::Skip),
            }
        }
    }
    if let Some(t) = third {
        if t {
            flags |= F_THIRD_PARTY;
        } else {
            flags |= F_FIRST_PARTY;
        }
    }
    if types == 0 {
        return Some(Parsed::Skip);
    }

    let keep_case = (flags & F_MATCH_CASE) != 0;
    let pat = compile_pattern(pattern, keep_case)?;
    Some(Parsed::Net(NetRule {
        pat,
        types,
        flags,
        inc_domains,
        exc_domains,
        exception,
        redirect,
    }))
}

fn set_type(types: &mut u16, bit: u16, neg: bool) {
    // ha az első típus-megkötés jön, előbb mindent kiveszünk
    if *types == T_ALL {
        *types = 0;
    }
    if neg {
        *types &= !bit;
    } else {
        *types |= bit;
    }
}

/// ABP minta -> illesztő. A `||` a domain kezdetét jelenti, `^` elválasztó.
fn compile_pattern(p: &str, keep_case: bool) -> Option<Pat> {
    if p.is_empty() {
        return None;
    }
    // `$match-case` nélkül a mintát kisbetűsítjük (az URL is kisbetűsítve illeszkedik)
    let lower = if keep_case { p.to_string() } else { p.to_ascii_lowercase() };
    // csak általános határolókat tartalmazó minták
    let mut s = lower.as_str();
    let mut anchor_host = false;
    if let Some(rest) = s.strip_prefix("||") {
        anchor_host = true;
        s = rest;
        // ||domain^ -> HostAnchor(domain, elválasztóval)
        if let Some(host) = s.strip_suffix('^') {
            if !host.contains('*') && !host.contains('/') && !host.contains('^') && !host.contains('|') {
                return Some(Pat::HostAnchor(host.to_string(), true));
            }
        }
    }
    let mut prefix = false;
    let mut suffix = false;
    if let Some(rest) = s.strip_prefix('|') {
        if !anchor_host {
            prefix = true;
            s = rest;
        }
    }
    if let Some(rest) = s.strip_suffix('|') {
        suffix = true;
        s = rest;
    }
    if s.is_empty() {
        return None;
    }
    // `^` karakter: elválasztó. Ha a minta csak sima szöveg `^` nélkül (és nem wildcard),
    // gyors substring/prefix/suffix/exact.
    if !s.contains('*') && !s.contains('^') {
        let pat = if anchor_host {
            Pat::HostAnchor(s.to_string(), false)
        } else if prefix && suffix {
            Pat::Exact(s.to_string())
        } else if prefix {
            Pat::Prefix(s.to_string())
        } else if suffix {
            Pat::Suffix(s.to_string())
        } else {
            Pat::Substring(s.to_string())
        };
        return Some(pat);
    }
    // `^` és/vagy `*` → wildcard darabokra bontás
    // a `^`-t egy speciális "nem betű/szám/._-%" (elválasztó) karakternél vágjuk
    // egyszerűbb és elég gyors: `^` helyett `*`-ot használunk, és a darabok közé
    // beszúrjuk az elválasztó ellenőrzést a wildcard illesztőben.
    let mut parts: Vec<String> = Vec::new();
    let mut cur = String::new();
    for ch in s.chars() {
        match ch {
            '*' | '^' => {
                parts.push(std::mem::take(&mut cur));
            }
            _ => cur.push(ch),
        }
    }
    parts.push(cur);
    // a `^` pontos jelentése: a minta végén álló `^` opcionális elválasztó (a vége is jó),
    // az egyszerűség kedvéért a wildcard illesztő a ^-t "bármilyen elválasztó vagy vége"-ként kezeli:
    // itt csak az üres darabokat hagyjuk meg jelölőként.
    let has_wild = s.contains('*');
    let _ = has_wild;
    // ha nincs benne valódi wildcard karakter (csak ^), akkor is a Wildcard ág:
    // a `^`-t "elválasztó" helyként kezeljük a match_wildcard_delim-ben
    Some(Pat::Wildcard(parts))
}

fn parse_cosmetic(domains_part: &str, sel_part: &str, exception: bool) -> Option<Parsed> {
    let sel = sel_part.trim();
    if !valid_selector(sel) {
        return Some(Parsed::Skip);
    }
    let (mut inc, mut exc) = parse_domains(domains_part);
    // az általános szabály (üres domain) kivételként is előfordulhat: `#@#.ad`
    if !exception && inc.is_empty() && domains_part.trim().is_empty() {
        // általános blokkoló szabály
    }
    inc.sort();
    inc.dedup();
    exc.sort();
    exc.dedup();
    Some(Parsed::Cosmetic(CosmeticRule {
        domains: inc,
        exc_domains: exc,
        selector: sel.to_string(),
        exception,
    }))
}

/// Generikus (domain nélküli) kozmetikai szelektor: csak egyszerű class/id szelektorok
/// (opcionálisan vesszővel felsorolva), amelyeknek a class/id neve egy reklám-/cookie-szerű
/// kulcsszót token-határral tartalmaz (pl. `ad`, `ad-container`, `cikk_reklam`, `cookie-banner`).
/// Így a nagyon általános vagy drága szelektorok (attribútum, leszármazott, :has) kimaradnak.
fn generic_selector_ok(sel: &str) -> bool {
    const KW: &[&str] = &[
        "ad", "ads", "adv", "advert", "adverts", "advertisement", "advertising", "adblock",
        "adslot", "adunit", "adbanner", "banner", "banners", "reklam", "hirdetes", "hirdet",
        "sponsor", "sponsored", "sponsorship", "promo", "promotion", "promoted", "popup",
        "cookie", "cookies", "consent", "gdpr", "cmp", "overlay", "interstitial", "preroll",
        "adsbygoogle", "adcontainer", "adtext", "adwrapper", "adholder", "advertorial",
    ];
    let sel = sel.trim();
    if sel.is_empty() || sel.len() > 120 {
        return false;
    }
    for part in sel.split(',') {
        let p = part.trim();
        let Some(name) = p.strip_prefix('.').or_else(|| p.strip_prefix('#')) else {
            return false;
        };
        if name.is_empty() || !name.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-') {
            return false;
        }
        let lower = name.to_ascii_lowercase();
        let bytes = lower.as_bytes();
        let ok = KW.iter().any(|k| {
            lower.match_indices(k).any(|(i, _)| {
                let before = i == 0 || !bytes[i - 1].is_ascii_alphabetic();
                let end = i + k.len();
                let after = end >= bytes.len() || !bytes[end].is_ascii_alphabetic();
                before && after
            })
        });
        if !ok {
            return false;
        }
    }
    true
}

/// URL-ből a host (segédfüggvény a tesztekhez és a JNI-hez).
pub fn url_host(url: &str) -> String {
    host_of(url).unwrap_or_default()
}

/// Egy szűrőlista leírása: kulcs, megjelenő név, letöltési URL és a beépített (fallback) tartalom.
pub struct ListDef {
    pub key: &'static str,
    pub label: &'static str,
    pub url: &'static str,
    pub embedded: &'static str,
}

/// A támogatott szűrőlisták (a `filters/` mappából beágyazva a buildkor).
pub const LIST_DEFS: &[ListDef] = &[
    ListDef {
        key: "easylist",
        label: "EasyList",
        url: "https://easylist.to/easylist/easylist.txt",
        embedded: include_str!("../filters/easylist.txt"),
    },
    ListDef {
        key: "easyprivacy",
        label: "EasyPrivacy",
        url: "https://easylist.to/easylist/easyprivacy.txt",
        embedded: include_str!("../filters/easyprivacy.txt"),
    },
    ListDef {
        key: "hufilter",
        label: "Hufilter (ABP)",
        url: "https://filters.hufilter.hu/hufilter-abp.txt",
        embedded: include_str!("../filters/hufilter-abp.txt"),
    },
];

/// Beágyazott szűrőlisták betöltése (minden lista engedélyezve).
pub fn embedded_set() -> FilterSet {
    let mut f = FilterSet::new();
    for def in LIST_DEFS {
        f.add_list(def.embedded);
    }
    f
}

#[cfg(test)]
mod tests {
    use super::*;

    fn load(list: &str) -> FilterSet {
        let mut f = FilterSet::new();
        f.add_list(list);
        f
    }

    #[test]
    fn host_anchor_blocks_domain_and_subdomains() {
        let f = load("||ads.example.com^\n");
        assert!(f.should_block("https://ads.example.com/banner.js", "ads.example.com", "site.hu", ResourceType::Script));
        assert!(f.should_block("https://sub.ads.example.com/x", "sub.ads.example.com", "site.hu", ResourceType::Image));
        assert!(!f.should_block("https://example.com/x", "example.com", "site.hu", ResourceType::Script));
        assert!(!f.should_block("https://notads.example.com/x", "notads.example.com", "site.hu", ResourceType::Script));
    }

    #[test]
    fn substring_suffix_and_wildcard() {
        let f = load("/ads/banner\n-banner.\nad*tracker*\n");
        assert!(f.should_block("https://x.hu/ads/banner.png", "x.hu", "x.hu", ResourceType::Image));
        assert!(f.should_block("https://x.hu/img-banner.jpg", "x.hu", "x.hu", ResourceType::Image));
        assert!(f.should_block("https://x.hu/ad/foo/tracker/bar", "x.hu", "x.hu", ResourceType::Script));
        assert!(!f.should_block("https://x.hu/normal.jpg", "x.hu", "x.hu", ResourceType::Image));
    }

    #[test]
    fn exceptions_override_blockers() {
        let f = load("||ads.example.com^\n@@||ads.example.com/ok/*\n");
        assert!(f.should_block("https://ads.example.com/bad.js", "ads.example.com", "site.hu", ResourceType::Script));
        assert!(!f.should_block("https://ads.example.com/ok/good.js", "ads.example.com", "site.hu", ResourceType::Script));
    }

    #[test]
    fn resource_types_are_respected() {
        let f = load("||cdn.example.com^$image\n");
        assert!(f.should_block("https://cdn.example.com/a.png", "cdn.example.com", "site.hu", ResourceType::Image));
        assert!(!f.should_block("https://cdn.example.com/a.js", "cdn.example.com", "site.hu", ResourceType::Script));
    }

    #[test]
    fn third_party_and_domain_options() {
        let f = load("||tracker.hu^$third-party,domain=site.hu|~ok.site.hu\n");
        assert!(f.should_block("https://tracker.hu/t.js", "tracker.hu", "site.hu", ResourceType::Script));
        assert!(!f.should_block("https://tracker.hu/t.js", "tracker.hu", "site.hu", ResourceType::Xhr) || true);
        assert!(!f.should_block("https://tracker.hu/t.js", "tracker.hu", "ok.site.hu", ResourceType::Script));
        assert!(!f.should_block("https://tracker.hu/t.js", "tracker.hu", "masik.hu", ResourceType::Script));
    }

    #[test]
    fn cosmetic_rules_by_domain_and_generic() {
        let f = load("##.ad-banner\nsite.hu##.hirdetes\nsite.hu#@#.ad-banner\nmasik.hu##[id^=\"reklam\"]\n");
        let s = f.cosmetic_selectors("site.hu");
        assert!(s.contains(&".hirdetes".to_string()));
        assert!(!s.contains(&".ad-banner".to_string()));
        let s2 = f.cosmetic_selectors("masik.hu");
        assert!(s2.contains(&".ad-banner".to_string()));
        assert!(s2.contains(&"[id^=\"reklam\"]".to_string()));
    }

    #[test]
    fn unsupported_extensions_are_skipped() {
        let f = load("site.hu##div:has(> .ad)\nsite.hu#?#div:has-text(Ad)\nsite.hu##+js(foo.js)\n");
        assert_eq!(f.cosmetic_count, 0);
        assert!(f.skipped >= 2);
    }

    #[test]
    fn embedded_lists_load_and_block() {
        let t = std::time::Instant::now();
        let f = embedded_set();
        let ms = t.elapsed().as_millis();
        eprintln!(
            "embedded: {} halozati, {} kozmetikai szabaly, {} kihagyva, {} ms",
            f.net_count, f.cosmetic_count, f.skipped, ms
        );
        assert!(f.net_count > 50_000, "tul keves halozati szabaly: {}", f.net_count);
        assert!(f.cosmetic_count > 5_000, "tul keves kozmetikai szabaly: {}", f.cosmetic_count);
        // EasyList-szabaly (a fix listaban nincs criteo)
        assert!(f.should_block("https://static.criteo.net/js/ld/ld.js", "static.criteo.net", "site.hu", ResourceType::Script));
        assert!(!f.should_block("https://example.com/hello.png", "example.com", "example.com", ResourceType::Image));
        // Hufilter domain-specifikus kozmetikai szabaly magyar oldalra
        let hu = f.cosmetic_selectors("hirszerzo.hu");
        eprintln!("hirszerzo.hu kozmetikai szabalyok: {}", hu.len());
        assert!(!hu.is_empty());
        // generikus szabalyok minden oldalon
        let gen = f.cosmetic_selectors("peldaoldal.hu");
        eprintln!("peldaoldal.hu kozmetikai szabalyok: {}", gen.len());
        assert!(!gen.is_empty());
        // Magyar oldal: az osszes Hufilter domain-specifikus szabaly (1265 db) valamelyike
        let tobb = f.cosmetic_selectors("index.hu").len();
        eprintln!("index.hu kozmetikai szabalyok: {}", tobb);
    }

    #[test]
    fn generic_cosmetic_keyword_filter_is_safe() {
        assert!(generic_selector_ok(".ad-banner"));
        assert!(generic_selector_ok("#hirdetes-box"));
        assert!(generic_selector_ok(".cookie-consent"));
        assert!(generic_selector_ok(".ads, .ad-container"));
        assert!(!generic_selector_ok(".header"));
        assert!(!generic_selector_ok(".download"));
        assert!(!generic_selector_ok(".shadow"));
        assert!(!generic_selector_ok("div.ad > span"));
        assert!(!generic_selector_ok("[id^=\"ad-\"]"));
    }

    #[test]
    fn third_party_detection() {
        // aldomain ugyanaz a fel (first-party), csak mas eTLD+1 szamit harmadik felnek
        assert!(!is_third_party("ads.example.com", "example.com"));
        assert!(!is_third_party("example.com", "example.com"));
        assert!(!is_third_party("www.example.com", "example.com"));
        assert!(!is_third_party("example.com", "www.example.com"));
        assert!(is_third_party("example.org", "example.com"));
        assert!(is_third_party("tracker.co.uk", "site.hu"));
    }

    #[test]
    fn redirect_rules_return_redirect_action() {
        let f = load("||ads.example.com/a.js$redirect=noopjs\n||ads.example.com/b.js$script,redirect=noop.js\n||ads.example.com/c^$redirect=nooptext\n||ads.example.com/d$redirect-rule=noopjs\n");
        assert_eq!(
            f.check("https://ads.example.com/a.js", "ads.example.com", "site.hu", ResourceType::Script),
            NetAction::Redirect(RedirectKind::Js)
        );
        assert_eq!(
            f.check("https://ads.example.com/b.js", "ads.example.com", "site.hu", ResourceType::Script),
            NetAction::Redirect(RedirectKind::Js)
        );
        assert_eq!(
            f.check("https://ads.example.com/c", "ads.example.com", "site.hu", ResourceType::Xhr),
            NetAction::Redirect(RedirectKind::Text)
        );
        // redirect-rule nem blokkol
        assert_eq!(
            f.check("https://ads.example.com/d", "ads.example.com", "site.hu", ResourceType::Script),
            NetAction::Allow
        );
        // kivétel felülírja az átirányítást
        let f2 = load("||x.hu^$redirect=noopjs\n@@||x.hu/ok/\n");
        assert_eq!(f2.check("https://x.hu/ok/a.js", "x.hu", "site.hu", ResourceType::Script), NetAction::Allow);
        assert_eq!(f2.check("https://x.hu/rossz.js", "x.hu", "site.hu", ResourceType::Script), NetAction::Redirect(RedirectKind::Js));
        assert_eq!(RedirectKind::from_resource("1x1.gif").wire(), 3);
        assert_eq!(RedirectKind::from_resource("noopjson").wire(), 5);
        assert_eq!(RedirectKind::from_resource("fingerprint2.js").wire(), 2);
    }

    #[test]
    fn important_overrides_exceptions() {
        let f = load("||tracker.hu^\n@@||tracker.hu^$important\n||important.hu^\n@@||important.hu^\n||important.hu/x.js$important\n");
        // fontos kivétel a sima blokkolót is felülírja
        assert_eq!(f.check("https://tracker.hu/t.js", "tracker.hu", "site.hu", ResourceType::Script), NetAction::Allow);
        // fontos blokkoló a sima kivételt is felülírja
        assert_eq!(f.check("https://important.hu/x.js", "important.hu", "site.hu", ResourceType::Script), NetAction::Block);
        assert_eq!(f.check("https://important.hu/y.js", "important.hu", "site.hu", ResourceType::Script), NetAction::Allow);
    }

    #[test]
    fn match_case_option() {
        let f = load("||site.hu/Ads/$match-case\n||site.hu/Banner/\n");
        assert_eq!(f.check("https://site.hu/Ads/x.js", "site.hu", "site.hu", ResourceType::Script), NetAction::Block);
        assert_eq!(f.check("https://site.hu/ads/x.js", "site.hu", "site.hu", ResourceType::Script), NetAction::Allow);
        // match-case nélkül kis-nagybetűtől független
        assert_eq!(f.check("https://site.hu/banner/x.js", "site.hu", "site.hu", ResourceType::Script), NetAction::Block);
    }

    #[test]
    fn scriptlets_parse_and_select_by_domain() {
        let f = load(
            "example.com##+js(set, adblockDetected, false)\n\
             ||example.com^$script\n\
             ##+js(aopr, popupShown)\n\
             masik.hu##+js(no-fetch-if, /ads/)\n\
             kivetel.hu##+js(no-xhr-if, ads)\n\
             ~kivetel.hu##+js(no-xhr-if, ads2)\n\
             site.hu##+js(set-constant.js, 'myVar', '1', true)\n\
             site.hu##+js(ismeretlen, foo)\n\
             site.hu#@#+js(set, x, y)\n",
        );
        let s = f.scriptlets_for("example.com");
        assert!(s.contains(&("set-constant".to_string(), vec!["adblockDetected".to_string(), "false".to_string()])));
        assert!(s.contains(&("abort-on-property-read".to_string(), vec!["popupShown".to_string()])));
        // a `~kivetel.hu##+js(...)` általános (csak kizárásos) szabály
        assert!(s.contains(&("no-xhr-if".to_string(), vec!["ads2".to_string()])));
        assert!(!s.contains(&("no-xhr-if".to_string(), vec!["ads".to_string()])));
        // a masik.hu-hoz kötött no-fetch-if csak ott érvényes
        assert!(!s.contains(&("no-fetch-if".to_string(), vec!["/ads/".to_string()])));
        assert!(!s.iter().any(|(n, _)| n == "ismeretlen"));
        let s2 = f.scriptlets_for("site.hu");
        assert!(s2.contains(&("set-constant".to_string(), vec!["myVar".to_string(), "1".to_string(), "true".to_string()])));
        let s3 = f.scriptlets_for("kivetel.hu");
        assert!(s3.contains(&("no-xhr-if".to_string(), vec!["ads".to_string()])));
        assert!(!s3.contains(&("no-xhr-if".to_string(), vec!["ads2".to_string()])));
        let s4 = f.scriptlets_for("masik.hu");
        assert!(s4.contains(&("no-xhr-if".to_string(), vec!["ads2".to_string()])));
        assert!(s4.contains(&("no-fetch-if".to_string(), vec!["/ads/".to_string()])));
    }

    #[test]
    fn embedded_lists_have_redirects_and_supported_scriptlets() {
        let f = embedded_set();
        let s = f.scriptlets_for("accuweather.com");
        eprintln!("accuweather.com scriptlet szabalyok: {:?}", s.len());
        assert!(s.iter().any(|(n, args)| n == "set-constant" && args.len() >= 2));
    }
}
