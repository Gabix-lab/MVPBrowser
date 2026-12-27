//! Konyvjelzok tarolasa, szerializalas (TSV fajlba) es JSON (Java fele).

use crate::history::json_escape;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Bookmark {
    pub url: String,
    pub title: String,
    /// Unix idobelyeg masodpercben.
    pub time: i64,
}

pub struct Bookmarks {
    pub entries: Vec<Bookmark>,
    pub cap: usize,
}

impl Bookmarks {
    pub fn new() -> Self {
        Self { entries: Vec::new(), cap: 500 }
    }

    /// Konyvjelzo hozzaadasa. Ha az URL mar szerepel, a cime frissul (nem duplikalodik).
    pub fn add(&mut self, url: &str, title: &str, time: i64) {
        let url = url.trim();
        if url.is_empty() || url == "about:blank" || url.starts_with("data:") || url.starts_with("javascript:") {
            return;
        }
        let title = title.trim();
        if let Some(existing) = self.entries.iter_mut().find(|e| e.url == url) {
            if !title.is_empty() {
                existing.title = title.to_string();
            }
            existing.time = time;
            return;
        }
        self.entries.push(Bookmark { url: url.to_string(), title: title.to_string(), time });
        while self.entries.len() > self.cap {
            self.entries.remove(0);
        }
    }

    pub fn remove(&mut self, url: &str) -> bool {
        let url = url.trim();
        let before = self.entries.len();
        self.entries.retain(|e| e.url != url);
        self.entries.len() != before
    }

    pub fn contains(&self, url: &str) -> bool {
        let url = url.trim();
        self.entries.iter().any(|e| e.url == url)
    }

    pub fn clear(&mut self) {
        self.entries.clear();
    }

    /// Fajlba iras: soronkent `idobelyeg \t url \t cim` (a cim escape-elve).
    pub fn to_storage(&self) -> String {
        let mut out = String::new();
        for e in &self.entries {
            out.push_str(&e.time.to_string());
            out.push('\t');
            out.push_str(&escape_field(&e.url));
            out.push('\t');
            out.push_str(&escape_field(&e.title));
            out.push('\n');
        }
        out
    }

    pub fn from_storage(data: &str) -> Self {
        let mut b = Bookmarks::new();
        for line in data.lines() {
            let mut parts = line.splitn(3, '\t');
            let (Some(time), Some(url), Some(title)) = (parts.next(), parts.next(), parts.next()) else {
                continue;
            };
            let Ok(time) = time.trim().parse::<i64>() else {
                continue;
            };
            let url = unescape_field(url);
            if url.is_empty() {
                continue;
            }
            b.entries.push(Bookmark { url, title: unescape_field(title), time });
        }
        if b.entries.len() > b.cap {
            let excess = b.entries.len() - b.cap;
            b.entries.drain(0..excess);
        }
        b
    }

    /// JSON tomb a legujabb konyvjelzotol a legregyebbig: [{"url":..,"title":..,"time":..}]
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

impl Default for Bookmarks {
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn add_dedupes_and_removes() {
        let mut b = Bookmarks::new();
        b.add("https://a.hu/", "A", 10);
        b.add("https://b.hu/", "B", 20);
        b.add("https://a.hu/", "A uj", 30);
        assert_eq!(b.entries.len(), 2);
        assert!(b.contains("https://a.hu/"));
        assert!(b.entries[0].title == "A uj");
        assert!(b.remove("https://a.hu/"));
        assert!(!b.contains("https://a.hu/"));
        assert!(!b.remove("https://a.hu/"));
    }

    #[test]
    fn ignores_bad_urls() {
        let mut b = Bookmarks::new();
        b.add("", "x", 1);
        b.add("javascript:alert(1)", "x", 1);
        b.add("about:blank", "x", 1);
        assert!(b.entries.is_empty());
    }

    #[test]
    fn storage_roundtrip_and_json() {
        let mut b = Bookmarks::new();
        b.add("https://a.hu/kereses?q=1", "Cim\tszokoz\nsor", 123);
        b.add("https://b.hu/", "B \"idezet\"", 456);
        let back = Bookmarks::from_storage(&b.to_storage());
        assert_eq!(back.entries, b.entries);
        let j = b.to_json();
        assert!(j.starts_with("[{\"url\":\"https://b.hu/\",\"title\":\"B \\\"idezet\\\"\",\"time\":456},"));
    }

    #[test]
    fn cap_is_respected() {
        let mut b = Bookmarks::new();
        b.cap = 2;
        for i in 0..4 {
            b.add(&format!("https://{i}.hu/"), "x", i);
        }
        assert_eq!(b.entries.len(), 2);
        assert!(b.contains("https://3.hu/"));
        assert!(!b.contains("https://0.hu/"));
    }
}
