//! Elozmenyek tarolasa, szerializalas (TSV fajlba) es JSON (Java fele).

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Entry {
    pub url: String,
    pub title: String,
    /// Unix idobelyeg masodpercben.
    pub time: i64,
}

pub struct History {
    pub entries: Vec<Entry>,
    pub cap: usize,
}

impl History {
    pub fn new() -> Self {
        Self { entries: Vec::new(), cap: 300 }
    }

    /// Bejegyzes rogzitese. Ha az URL mar szerepel, frissul (a lista vege a legujabb).
    pub fn record(&mut self, url: &str, title: &str, time: i64) {
        let url = url.trim();
        if url.is_empty() || url == "about:blank" || url.starts_with("data:") || url.starts_with("javascript:") {
            return;
        }
        let title = title.trim();
        if let Some(existing) = self.entries.iter_mut().find(|e| e.url == url) {
            if !title.is_empty() && title != "about:blank" {
                existing.title = title.to_string();
            }
            existing.time = time;
            let entry = existing.clone();
            self.entries.retain(|e| e.url != url);
            self.entries.push(entry);
            return;
        }
        self.entries.push(Entry { url: url.to_string(), title: title.to_string(), time });
        while self.entries.len() > self.cap {
            self.entries.remove(0);
        }
    }

    pub fn clear(&mut self) {
        self.entries.clear();
    }

    /// Egy bejegyzes torlese URL szerint. Visszaadja, hogy tortent-e valtozas.
    pub fn remove(&mut self, url: &str) -> bool {
        let url = url.trim();
        let before = self.entries.len();
        self.entries.retain(|e| e.url != url);
        self.entries.len() != before
    }

    /// Az adott idobelyeggel (másodperc) vagy annal kesobb rogzitett bejegyzesek torlese.
    /// Visszaadja, hogy tortent-e valtozas.
    pub fn clear_since(&mut self, since: i64) -> bool {
        let before = self.entries.len();
        self.entries.retain(|e| e.time < since);
        self.entries.len() != before
    }

    /// Fajlba iras: soronkent `url \t cim \t ido`, tabulator es ujsor escape-elve.
    pub fn to_storage(&self) -> String {
        let mut out = String::new();
        for e in &self.entries {
            out.push_str(&escape_field(&e.url));
            out.push('\t');
            out.push_str(&escape_field(&e.title));
            out.push('\t');
            out.push_str(&e.time.to_string());
            out.push('\n');
        }
        out
    }

    pub fn from_storage(data: &str) -> Self {
        let mut h = History::new();
        for line in data.lines() {
            let mut parts = line.splitn(3, '\t');
            let (Some(url), Some(title), Some(time)) = (parts.next(), parts.next(), parts.next()) else {
                continue;
            };
            let Ok(time) = time.trim().parse::<i64>() else {
                continue;
            };
            let url = unescape_field(url);
            if url.is_empty() {
                continue;
            }
            h.entries.push(Entry { url, title: unescape_field(title), time });
        }
        if h.entries.len() > h.cap {
            let excess = h.entries.len() - h.cap;
            h.entries.drain(0..excess);
        }
        h
    }

    /// JSON tomb a legujabb bejegyzesektol a legregyebbig: [{"url":..,"title":..,"time":..}]
    pub fn to_json(&self) -> String {
        let mut out = String::from("[");
        for (i, e) in self.entries.iter().rev().enumerate() {
            if i > 0 {
                out.push(',');
            }
            out.push_str("{\"url\":\"");
            out.push_str(&json_escape(&e.url));
            out.push_str("\",\"title\":\"");
            out.push_str(&json_escape(&e.title));
            out.push_str("\",\"time\":");
            out.push_str(&e.time.to_string());
            out.push('}');
        }
        out.push(']');
        out
    }
}

impl Default for History {
    fn default() -> Self {
        Self::new()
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

pub(crate) fn json_escape(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for c in s.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn records_and_dedupes() {
        let mut h = History::new();
        h.record("https://a.hu/", "A", 10);
        h.record("https://b.hu/", "B", 20);
        h.record("https://a.hu/", "A uj cim", 30);
        assert_eq!(h.entries.len(), 2);
        assert_eq!(h.entries.last().unwrap().url, "https://a.hu/");
        assert_eq!(h.entries.last().unwrap().title, "A uj cim");
        assert_eq!(h.entries[0].url, "https://b.hu/");
    }

    #[test]
    fn ignores_non_pages_and_respects_cap() {
        let mut h = History::new();
        h.record("about:blank", "x", 1);
        h.record("", "x", 1);
        h.record("data:text/html,x", "x", 1);
        assert!(h.entries.is_empty());
        h.cap = 3;
        for i in 0..5 {
            h.record(&format!("https://old.hu/{i}"), "Oldal", i);
        }
        assert_eq!(h.entries.len(), 3);
        assert_eq!(h.entries[0].url, "https://old.hu/2");
        assert_eq!(h.entries[2].url, "https://old.hu/4");
    }

    #[test]
    fn storage_roundtrip_with_special_chars() {
        let mut h = History::new();
        h.record("https://a.hu/kereses?q=a%09b", "Cim\tszokozzal\nsorral \\ es \"idezet\"", 123);
        h.record("https://b.hu/", "", 456);
        let restored = History::from_storage(&h.to_storage());
        assert_eq!(restored.entries, h.entries);
    }

    #[test]
    fn removes_single_entry_by_url() {
        let mut h = History::new();
        h.record("https://a.hu/", "A", 10);
        h.record("https://b.hu/", "B", 20);
        assert!(h.remove("https://a.hu/"));
        assert!(!h.remove("https://a.hu/"));
        assert_eq!(h.entries.len(), 1);
        assert_eq!(h.entries[0].url, "https://b.hu/");
    }

    #[test]
    fn clears_entries_since_cutoff() {
        let mut h = History::new();
        h.record("https://old.hu/", "Old", 100);
        h.record("https://new.hu/", "New", 300);
        assert!(h.clear_since(200));
        assert_eq!(h.entries.len(), 1);
        assert_eq!(h.entries[0].url, "https://old.hu/");
        assert!(!h.clear_since(200));
        // a hatarertek (pontosan a cut-off idopont) is torlodik
        h.record("https://edge.hu/", "Edge", 500);
        assert!(h.clear_since(500));
        assert_eq!(h.entries.len(), 1);
    }

    #[test]
    fn json_is_newest_first_and_escaped() {
        let mut h = History::new();
        h.record("https://a.hu/", "A \"cim\"", 10);
        h.record("https://b.hu/", "B", 20);
        assert_eq!(
            h.to_json(),
            r#"[{"url":"https://b.hu/","title":"B","time":20},{"url":"https://a.hu/","title":"A \"cim\"","time":10}]"#
        );
    }
}
