//! Kezi ellenorzeshez: HTML forrast olvas a bemenetrol (vagy az elso argumentumbol
//! allomanyt), es kiirja a "Oldal forrasa" kepernyo altal megjelenitett HTML-t.
//!
//!     cargo run --example dump_source -- https://pelda.hu/ < oldal.html > forras.html

use std::io::{Read, Write};

fn main() {
    let mut args = std::env::args().skip(1);
    let first = args.next();
    let (url, html) = match first {
        Some(arg) if !arg.contains("://") => {
            let path = arg;
            let url = args.next().unwrap_or_default();
            (url, std::fs::read_to_string(path).unwrap_or_default())
        }
        Some(url) => {
            let mut s = String::new();
            let _ = std::io::stdin().read_to_string(&mut s);
            (url, s)
        }
        None => (String::new(), String::new()),
    };
    let out = browser_core::source::format_source(&html, &url);
    let _ = std::io::stdout().write_all(out.as_bytes());
}
