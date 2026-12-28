//! Bemenet (keresoszo vagy URL) feloldasa bongeszheto URL-le.

/// Kereses URL-elotag. Google.
pub const SEARCH_PREFIX: &str = "https://www.google.com/search?q=";

/// Alapertelmezett kezdolap, ha a beallitas ures.
pub const DEFAULT_HOME: &str = "https://www.google.com/";

/// A beirt szovegbol bongeszheto URL-t csinal.
/// - Ures bemenet -> a megadott kezdolap.
/// - Van mar scheme -> valtozatlan.
/// - Szokozt tartalmaz -> kereses.
/// - Host-szeru (pelda.hu, localhost:8080, 192.168.1.1) -> https:// elotaggal.
/// - Minden mas -> kereses.
pub fn resolve_input(input: &str, homepage: &str) -> String {
    resolve_input_with_search(input, homepage, SEARCH_PREFIX)
}

/// Mint a `resolve_input`, de a keresoszo URL-elotag (kereso motor) megadhato.
/// Ures / tul rovid elotag eseten a Google marad.
pub fn resolve_input_with_search(input: &str, homepage: &str, search_prefix: &str) -> String {
    let prefix = if search_prefix.trim().is_empty() { SEARCH_PREFIX } else { search_prefix.trim() };
    let t = input.trim();
    if t.is_empty() {
        return if homepage.trim().is_empty() { DEFAULT_HOME } else { homepage.trim() }.to_string();
    }

    let lower = t.to_ascii_lowercase();
    for scheme in ["http://", "https://", "about:", "file:", "content://", "data:", "javascript:"] {
        if lower.starts_with(scheme) {
            return t.to_string();
        }
    }

    if t.chars().any(|c| c.is_whitespace()) {
        return search_with(t, prefix);
    }

    // authority = az elso '/', '?' vagy '#' elotti resz
    let host_end = t.find(['/', '?', '#']).unwrap_or(t.len());
    let authority = &t[..host_end];
    let hostport = match authority.rfind('@') {
        Some(i) => &authority[i + 1..],
        None => authority,
    };

    if is_host_like(strip_port(hostport)) {
        format!("https://{t}")
    } else {
        search_with(t, prefix)
    }
}

/// Keresesi URL epitese a kereses URL-elotaggal, szazalek-kodolt query-vel.
pub fn search(query: &str) -> String {
    search_with(query, SEARCH_PREFIX)
}

/// Keresesi URL a megadott elotaggal (pl. Bing, DuckDuckGo).
pub fn search_with(query: &str, prefix: &str) -> String {
    format!("{prefix}{}", encode_query(query.trim()))
}

/// IP(literal) vagy tartomanynev kinyerese egy teljes URL-bol, kisbetuvel, port nelkul.
/// Pl. "https://Ads.Example.com:8443/x?y=1" -> Some("ads.example.com")
pub fn host_of(url: &str) -> Option<String> {
    let rest = match url.find("://") {
        Some(i) => &url[i + 3..],
        None => return None,
    };
    let end = rest.find(['/', '?', '#']).unwrap_or(rest.len());
    let authority = &rest[..end];
    let hostport = match authority.rfind('@') {
        Some(i) => &authority[i + 1..],
        None => authority,
    };
    let host = strip_port(hostport).trim_end_matches('.').to_ascii_lowercase();
    if host.is_empty() {
        None
    } else {
        Some(host)
    }
}

fn strip_port(hostport: &str) -> &str {
    if let Some(stripped) = hostport.strip_prefix('[') {
        // IPv6 literal: [::1]:8080
        return match stripped.find(']') {
            Some(i) => &stripped[..i],
            None => stripped,
        };
    }
    match hostport.rfind(':') {
        Some(i) if hostport[i + 1..].chars().all(|c| c.is_ascii_digit()) && i + 1 < hostport.len() => {
            &hostport[..i]
        }
        _ => hostport,
    }
}

fn is_host_like(host: &str) -> bool {
    if host.is_empty() || host.len() > 253 {
        return false;
    }
    if host.eq_ignore_ascii_case("localhost") {
        return true;
    }
    if is_ipv4(host) {
        return true;
    }
    if host.contains(':') && host.chars().all(|c| c.is_ascii_hexdigit() || c == ':') {
        return true; // IPv6
    }

    // Tartomanynev: legalabb ket cimke, az utolso (TLD) legalabb 2 betu.
    let labels: Vec<&str> = host.split('.').collect();
    if labels.len() < 2 {
        return false;
    }
    for label in &labels {
        if label.is_empty() || label.len() > 63 {
            return false;
        }
        if label.starts_with('-') || label.ends_with('-') {
            return false;
        }
        if !label.chars().all(|c| c.is_alphanumeric() || c == '-') {
            return false;
        }
    }
    let tld = labels[labels.len() - 1];
    tld.chars().count() >= 2 && tld.chars().all(|c| c.is_alphabetic())
}

fn is_ipv4(host: &str) -> bool {
    let parts: Vec<&str> = host.split('.').collect();
    parts.len() == 4
        && parts
            .iter()
            .all(|p| !p.is_empty() && p.len() <= 3 && p.chars().all(|c| c.is_ascii_digit()) && p.parse::<u16>().map(|n| n <= 255).unwrap_or(false))
}

/// application/x-www-form-urlencoded stilusu kodolas (%20 a szokoz).
fn encode_query(s: &str) -> String {
    let mut out = String::with_capacity(s.len() * 2);
    for b in s.bytes() {
        match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => out.push(b as char),
            _ => out.push_str(&format!("%{b:02X}")),
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    const HOME: &str = "https://www.google.com/";

    #[test]
    fn empty_input_goes_home() {
        assert_eq!(resolve_input("", HOME), HOME);
        assert_eq!(resolve_input("   ", HOME), HOME);
    }

    #[test]
    fn keeps_existing_scheme() {
        assert_eq!(resolve_input("http://example.com/a?b=1", HOME), "http://example.com/a?b=1");
        assert_eq!(resolve_input("https://example.com", HOME), "https://example.com");
        assert_eq!(resolve_input("about:blank", HOME), "about:blank");
        assert_eq!(resolve_input("HTTPS://Example.com", HOME), "HTTPS://Example.com");
        assert_eq!(
            resolve_input("content://com.android.providers.downloads.documents/document/42", HOME),
            "content://com.android.providers.downloads.documents/document/42"
        );
        assert_eq!(resolve_input("file:///sdcard/Download/oldal.html", HOME), "file:///sdcard/Download/oldal.html");
    }

    #[test]
    fn adds_https_to_domains() {
        assert_eq!(resolve_input("example.com", HOME), "https://example.com");
        assert_eq!(resolve_input("  index.hu/politika  ", HOME), "https://index.hu/politika");
        assert_eq!(resolve_input("localhost:8080/test", HOME), "https://localhost:8080/test");
        assert_eq!(resolve_input("192.168.1.1", HOME), "https://192.168.1.1");
        assert_eq!(resolve_input("sub.domain.co.uk/x", HOME), "https://sub.domain.co.uk/x");
    }

    #[test]
    fn searches_everything_else() {
        assert_eq!(
            resolve_input("rust bongeszo", HOME),
            "https://www.google.com/search?q=rust%20bongeszo"
        );
        assert_eq!(resolve_input("rust", HOME), "https://www.google.com/search?q=rust");
        assert_eq!(resolve_input("3.14", HOME), "https://www.google.com/search?q=3.14");
        assert_eq!(
            resolve_input("c++ & mi\u{e1}rt?", HOME),
            "https://www.google.com/search?q=c%2B%2B%20%26%20mi%C3%A1rt%3F"
        );
    }

    #[test]
    fn host_extraction() {
        assert_eq!(host_of("https://Ads.Example.com:8443/x?y=1").as_deref(), Some("ads.example.com"));
        assert_eq!(host_of("http://user:pw@doubleclick.net/ad").as_deref(), Some("doubleclick.net"));
        assert_eq!(host_of("https://[::1]:8080/").as_deref(), Some("::1"));
        assert_eq!(host_of("about:blank"), None);
    }

    #[test]
    fn custom_search_prefix_and_default_home() {
        let bing = "https://www.bing.com/search?q=";
        assert_eq!(
            resolve_input_with_search("rust bongeszo", "https://pelda.hu/", bing),
            "https://www.bing.com/search?q=rust%20bongeszo"
        );
        assert_eq!(
            resolve_input_with_search("3.14", "https://pelda.hu/", bing),
            "https://www.bing.com/search?q=3.14"
        );
        // ures elotag -> Google
        assert_eq!(
            resolve_input_with_search("rust", HOME, "  "),
            "https://www.google.com/search?q=rust"
        );
        // ures kezdolap -> alapertelmezett
        assert_eq!(resolve_input_with_search("", "", bing), DEFAULT_HOME);
        assert_eq!(resolve_input_with_search("  ", "https://pelda.hu/", bing), "https://pelda.hu/");
    }
}
