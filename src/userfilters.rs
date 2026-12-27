//! Felhasználói szűrőszabályok: oldalankénti kivételek (allowlist) és saját
//! kozmetikai szabályok (elemválasztóval elrejtett elemek).
//!
//! Tárolás (`userrules.txt`), soronként:
//! - `exempt=<host>`: az adott hoston (és aldomainjein) a blokkolás + kozmetika szünetel,
//! - `cosmetic=<host>\t<css selector>`: a hoston elrejtendő elem szelektora.

use crate::history::json_escape;
use crate::url::host_of;

const MAX_EXEMPT: usize = 500;
const MAX_COSMETIC: usize = 2000;

#[derive(Clone, Debug, Default)]
pub struct UserRules {
    /// Kivételes hostok (kisbetűs, pont nélkül a végén).
    exempt: Vec<String>,
    /// (host, selector) párok; a host üres = minden oldal.
    cosmetic: Vec<(String, String)>,
}

/// Host normalizálása: kisbetű, séma/útvonal nélkül, pont nélkül a végén.
pub fn normalize_host(input: &str) -> String {
    let t = input.trim();
    let host = if t.contains("://") {
        host_of(t).unwrap_or_default()
    } else {
        t.trim_matches('/').to_ascii_lowercase()
    };
    let host = host.trim_end_matches('.').to_string();
    let ok = !host.is_empty()
        && host.len() <= 253
        && host
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '-' | '_' | ':' | '[' | ']'));
    if ok {
        host
    } else {
        String::new()
    }
}

/// A `host` egyezik-e a szabály `rule` hostjával (pontos vagy aldomain).
fn host_matches(host: &str, rule: &str) -> bool {
    host == rule
        || (host.len() > rule.len()
            && host.ends_with(rule)
            && host.as_bytes()[host.len() - rule.len() - 1] == b'.')
}

/// Szelektor alap ellenőrzése (a zapper és a kézi hozzáadás is ezt használja).
pub fn selector_ok(sel: &str) -> bool {
    let sel = sel.trim();
    if sel.is_empty() || sel.len() > 400 {
        return false;
    }
    if !sel.bytes().all(|b| b >= 0x20 && b != 0x7f) {
        return false;
    }
    if sel.contains('{') || sel.contains('}') || sel.contains("</") {
        return false;
    }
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

impl UserRules {
    pub fn new() -> Self {
        Self::default()
    }

    // ---- oldalankénti kivétel ----

    pub fn is_exempt(&self, host: &str) -> bool {
        let host = host.trim_end_matches('.').to_ascii_lowercase();
        if host.is_empty() {
            return false;
        }
        self.exempt.iter().any(|e| host_matches(&host, e))
    }

    /// Kivétel be- vagy kikapcsolása. Visszaadja, hogy változott-e valami.
    pub fn set_exempt(&mut self, host: &str, exempt: bool) -> bool {
        let host = normalize_host(host);
        if host.is_empty() {
            return false;
        }
        let before = self.exempt.len();
        self.exempt.retain(|e| e != &host);
        if exempt {
            self.exempt.push(host);
            while self.exempt.len() > MAX_EXEMPT {
                self.exempt.remove(0);
            }
        }
        before != self.exempt.len() || !exempt
    }

    pub fn exempt_hosts(&self) -> &[String] {
        &self.exempt
    }

    pub fn exempt_json(&self) -> String {
        let mut out = String::from("[");
        for (i, h) in self.exempt.iter().enumerate() {
            if i > 0 {
                out.push(',');
            }
            out.push('"');
            out.push_str(&json_escape(h));
            out.push('"');
        }
        out.push(']');
        out
    }

    // ---- saját kozmetikai szabályok ----

    pub fn add_cosmetic(&mut self, host: &str, selector: &str) -> bool {
        let sel = selector.trim();
        if !selector_ok(sel) {
            return false;
        }
        let raw = host.trim();
        let host = if raw.is_empty() {
            String::new()
        } else {
            let h = normalize_host(raw);
            if h.is_empty() {
                return false; // érvénytelen host
            }
            h
        };
        // ha az adott hoston már van ilyen, csak frissítünk (nem duplikálunk)
        if let Some(e) = self.cosmetic.iter_mut().find(|(h, s)| h == &host && s == sel) {
            let _ = e;
            return true;
        }
        self.cosmetic.push((host, sel.to_string()));
        while self.cosmetic.len() > MAX_COSMETIC {
            self.cosmetic.remove(0);
        }
        true
    }

    pub fn remove_cosmetic(&mut self, host: &str, selector: &str) -> bool {
        let sel = selector.trim();
        let raw = host.trim();
        let host = if raw.is_empty() {
            String::new()
        } else {
            let h = normalize_host(raw);
            if h.is_empty() {
                return false;
            }
            h
        };
        let before = self.cosmetic.len();
        self.cosmetic.retain(|(h, s)| !(h == &host && s == sel));
        self.cosmetic.len() != before
    }

    /// A hoston érvényes saját szelektorok (az adott host + a fődomain + az általános).
    pub fn cosmetic_for(&self, host: &str) -> Vec<String> {
        let host = host.trim_end_matches('.').to_ascii_lowercase();
        let mut out: Vec<String> = Vec::new();
        for (h, s) in &self.cosmetic {
            if h.is_empty() || host_matches(&host, h) {
                out.push(s.clone());
            }
        }
        out.sort();
        out.dedup();
        out
    }

    /// Pontosan az adott hosthoz felvett szelektorok (JSON tomb).
    pub fn cosmetic_for_json(&self, host: &str) -> String {
        let host = normalize_host(host);
        let mut out = String::from("[");
        let mut first = true;
        for (h, s) in &self.cosmetic {
            if h == &host {
                if !first {
                    out.push(',');
                }
                first = false;
                out.push('"');
                out.push_str(&json_escape(s));
                out.push('"');
            }
        }
        out.push(']');
        out
    }

    /// Az összes saját szabály: `[{"host":"..","selector":".."}]`.
    pub fn all_cosmetic_json(&self) -> String {
        let mut out = String::from("[");
        for (i, (h, s)) in self.cosmetic.iter().enumerate() {
            if i > 0 {
                out.push(',');
            }
            out.push_str("{\"host\":\"");
            out.push_str(&json_escape(h));
            out.push_str("\",\"selector\":\"");
            out.push_str(&json_escape(s));
            out.push_str("\"}");
        }
        out.push(']');
        out
    }

    // ---- tárolás ----

    pub fn to_storage(&self) -> String {
        let mut out = String::new();
        for h in &self.exempt {
            out.push_str("exempt=");
            out.push_str(h);
            out.push('\n');
        }
        for (h, s) in &self.cosmetic {
            out.push_str("cosmetic=");
            out.push_str(h);
            out.push('\t');
            out.push_str(&escape_field(s));
            out.push('\n');
        }
        out
    }

    pub fn from_storage(data: &str) -> Self {
        let mut u = UserRules::new();
        for line in data.lines() {
            let line = line.trim_end_matches(['\r', '\n']);
            if let Some(host) = line.strip_prefix("exempt=") {
                let host = normalize_host(host);
                if !host.is_empty() && !u.exempt.contains(&host) {
                    u.exempt.push(host);
                }
            } else if let Some(rest) = line.strip_prefix("cosmetic=") {
                let (h, s) = match rest.split_once('\t') {
                    Some(x) => x,
                    None => continue,
                };
                let host = if h.trim().is_empty() { String::new() } else { normalize_host(h) };
                if host.is_empty() && !h.trim().is_empty() {
                    continue; // érvénytelen host
                }
                let sel = unescape_field(s);
                if selector_ok(&sel) && !u.cosmetic.iter().any(|(hh, ss)| hh == &host && ss == &sel.trim()) {
                    u.cosmetic.push((host, sel.trim().to_string()));
                }
            }
        }
        if u.exempt.len() > MAX_EXEMPT {
            let excess = u.exempt.len() - MAX_EXEMPT;
            u.exempt.drain(0..excess);
        }
        if u.cosmetic.len() > MAX_COSMETIC {
            let excess = u.cosmetic.len() - MAX_COSMETIC;
            u.cosmetic.drain(0..excess);
        }
        u
    }
}

fn escape_field(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for c in s.chars() {
        match c {
            '\\' => out.push_str("\\\\"),
            '\t' => out.push_str("\\t"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            _ => out.push(c),
        }
    }
    out
}

fn unescape_field(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    let mut chars = s.chars();
    while let Some(c) = chars.next() {
        if c == '\\' {
            match chars.next() {
                Some('t') => out.push('\t'),
                Some('n') => out.push('\n'),
                Some('r') => out.push('\r'),
                Some('\\') => out.push('\\'),
                Some(other) => {
                    out.push('\\');
                    out.push(other);
                }
                None => out.push('\\'),
            }
        } else {
            out.push(c);
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn exempt_host_matches_subdomains() {
        let mut u = UserRules::new();
        assert!(u.set_exempt("Example.com", true));
        assert!(u.is_exempt("example.com"));
        assert!(u.is_exempt("www.example.com"));
        assert!(u.is_exempt("a.b.example.com"));
        assert!(!u.is_exempt("notexample.com"));
        assert!(!u.is_exempt(""));
        assert!(u.set_exempt("https://example.com/x", false));
        assert!(!u.is_exempt("example.com"));
        // ismetelt kikapcsolas nem hibas
        assert!(u.set_exempt("example.com", false));
        assert!(!u.set_exempt("", true));
        assert!(!u.set_exempt("nincs kozom", true));
    }

    #[test]
    fn cosmetic_add_remove_and_match() {
        let mut u = UserRules::new();
        assert!(u.add_cosmetic("site.hu", "div#banner > .ad"));
        assert!(u.add_cosmetic("site.hu", "div#banner > .ad"));
        assert!(!u.add_cosmetic("site.hu", ""));
        assert!(!u.add_cosmetic("site.hu", "div{color:red}"));
        assert!(!u.add_cosmetic("site.hu", "div]]"));
        assert!(!u.add_cosmetic("nincs itt host", ".ok"));
        assert!(u.cosmetic_for("site.hu").contains(&"div#banner > .ad".to_string()));
        assert!(u.cosmetic_for("www.site.hu").contains(&"div#banner > .ad".to_string()));
        assert!(u.cosmetic_for("masik.hu").is_empty());
        assert!(u.remove_cosmetic("site.hu", "div#banner > .ad"));
        assert!(!u.remove_cosmetic("site.hu", "div#banner > .ad"));
        assert!(u.cosmetic_for("site.hu").is_empty());
    }

    #[test]
    fn generic_cosmetic_applies_everywhere() {
        let mut u = UserRules::new();
        assert!(u.add_cosmetic("", ".popup-ad"));
        assert!(u.cosmetic_for("barmi.hu").contains(&".popup-ad".to_string()));
        assert!(u.cosmetic_for("").contains(&".popup-ad".to_string()));
        // szokoz csak hostkent: ures host = altalanos szabaly
        assert!(u.add_cosmetic(" ", ".masodik"));
        assert!(u.cosmetic_for("barmi.hu").contains(&".masodik".to_string()));
        assert!(u.remove_cosmetic("", ".masodik"));
    }

    #[test]
    fn storage_roundtrip_and_json() {
        let mut u = UserRules::new();
        u.set_exempt("telex.hu", true);
        u.add_cosmetic("telex.hu", "div[id=\"banner\"] > span");
        u.add_cosmetic("index.hu", ".hirdetes\\lap");
        let back = UserRules::from_storage(&u.to_storage());
        assert!(back.is_exempt("telex.hu"));
        assert_eq!(back.cosmetic_for("telex.hu"), u.cosmetic_for("telex.hu"));
        assert_eq!(back.cosmetic_for("index.hu"), u.cosmetic_for("index.hu"));
        assert_eq!(u.exempt_json(), "[\"telex.hu\"]");
        assert_eq!(u.cosmetic_for_json("index.hu"), "[\".hirdetes\\\\lap\"]");
        let all = u.all_cosmetic_json();
        assert!(all.contains("{\"host\":\"telex.hu\",\"selector\":\"div[id=\\\"banner\\\"] > span\"}"));
        // hibas sorok kimaradnak
        let bad = UserRules::from_storage("exempt=\ncosmetic=host\tdiv{}\ncosmetic=rossz host\t.ad\nismeretlen=sor\n");
        assert!(bad.exempt.is_empty());
        assert!(bad.cosmetic.is_empty());
    }
}
