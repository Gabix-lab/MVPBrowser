//! Oldal forrasanak megjelenitese: HTML szimbolikus kiemelese sorokra bontva,
//! sorszamozva, egy onallo HTML dokumentumkent (amit a WebView megjelenit).
//!
//! A forrasban minden elem (nyito tag, a hozza tartozo kozvetlen szoveg es a
//! zaro tag) kattinthato: az elemek adatai (tag, attributumok, szoveg, sorok)
//! JSON-kent a dokumentumba vannak agyazva, a kattintast egy beagyazott script
//! kezeli: a kivalasztott elem a forrasban kijelolodik, es a nezet odagordul hozza
//! (nincs kulon informacios ablak/panel).

/// Ennyi karakterig jelenitjuk meg a forrast; afelett csonkolunk.
pub const MAX_CHARS: usize = 400_000;
/// Egy megjelenitett attributum-ertek / szoveg max hossza.
const MAX_VALUE_CHARS: usize = 240;
/// Egy megjelenitett forrassor max karakterhossza. A minimalizalt oldalakon
/// (pl. Google) egyetlen sor tobb tizezer karakter is lehet; ha egyben hagynank,
/// a WebView-nak egy hatalmas, szaz-ezer pixeles sorblokkot kellene kirajzolnia,
/// amitol a keszulek szinte lefagy. Ezert a hosszu sorokat megjelenitesi
/// reszekre vagjuk (a logikai sorszam valtozatlan marad).
const WRAP_COLS: usize = 100;
/// Egy behuzasi szint hany szokoz (a forrasnezet formazasahoz).
const INDENT_COLS: usize = 2;

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum Kind {
    /// Sima szoveg
    Text,
    /// <!-- komment -->
    Comment,
    /// <!DOCTYPE ...>, <?...?>, <![CDATA[...]]>
    Decl,
    /// <, >, </, />, =, szokozok a tagben
    Punct,
    /// tag nev (div, a, ...)
    TagName,
    /// attributum nev (href, class, ...)
    AttrName,
    /// attributum ertek ("..." vagy '...' vagy csupasz)
    AttrValue,
}

fn css_class(kind: Kind) -> &'static str {
    match kind {
        Kind::Text => "t",
        Kind::Comment => "c",
        Kind::Decl => "d",
        Kind::Punct => "p",
        Kind::TagName => "n",
        Kind::AttrName => "a",
        Kind::AttrValue => "v",
    }
}

fn escape_html(s: &str, out: &mut String) {
    for c in s.chars() {
        match c {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            _ => out.push(c),
        }
    }
}

fn starts_with(chars: &[char], at: usize, pat: &str) -> bool {
    let mut i = at;
    for pc in pat.chars() {
        if i >= chars.len() || chars[i] != pc {
            return false;
        }
        i += 1;
    }
    true
}

fn find_from(chars: &[char], from: usize, pat: &str) -> Option<usize> {
    let pat: Vec<char> = pat.chars().collect();
    if from + pat.len() > chars.len() {
        return None;
    }
    (from..=chars.len() - pat.len()).find(|&i| chars[i..i + pat.len()] == pat[..])
}

fn slice(chars: &[char], a: usize, b: usize) -> String {
    chars[a..b.min(chars.len())].iter().collect()
}

fn push(tokens: &mut Vec<(Kind, String)>, kind: Kind, text: &str) {
    if text.is_empty() {
        return;
    }
    // Csak a sima szoveget vonjuk ossze; a markuprészletek kulon tokenek maradnak.
    if kind == Kind::Text {
        if let Some(last) = tokens.last_mut() {
            if last.0 == kind {
                last.1.push_str(text);
                return;
            }
        }
    }
    tokens.push((kind, text.to_string()));
}

fn is_name_char(c: char) -> bool {
    c.is_alphanumeric() || matches!(c, '-' | '_' | ':' | '.')
}

/// Kis-nagybetu fuggetlen "minta keresese" a megadott poziciotol.
fn find_from_ci(chars: &[char], from: usize, pat: &str) -> Option<usize> {
    let pat: Vec<char> = pat.chars().map(|c| c.to_ascii_lowercase()).collect();
    if from + pat.len() > chars.len() {
        return None;
    }
    (from..=chars.len() - pat.len()).find(|&i| {
        chars[i..i + pat.len()]
            .iter()
            .zip(pat.iter())
            .all(|(a, b)| a.to_ascii_lowercase() == *b)
    })
}

/// Nyers szoveget tartalmazo (RCDATA / raw text) elemek: a belsojuk nem HTML.
///
/// A bongeszoben (script bekapcsolva) ezek belseje nem elemkent szamolodik:
/// a <noscript> tartalma nyers szoveg, az <iframe>/<noembed>/<noframes>/<xmp>
/// tartalma szinten, a <template> belseje pedig kulon dokumentumtoredekbe kerul,
/// amit a querySelectorAll('*') nem jar be. Az oldal DOM-jenek szerializalt
/// valtozata (outerHTML) ezek belsejet szo szerint, escape-eles nelkul irja ki,
/// ezert a forras tokenizaloja is nyers szovegkent kell kezelje oket, kulonben
/// a bennuk levo tagek uj elemekkent csusztatnak minden tovabbi sorszamot.
fn is_raw_text_tag(tag: &str) -> bool {
    matches!(
        tag,
        "script" | "style" | "textarea" | "title" | "noscript" | "iframe" | "noembed" | "noframes" | "xmp" | "template" | "plaintext"
    )
}

/// Nyers-szovegu *blokk* elemek: a tartalmuk sajat sorokban, valtozatlanul
/// jelenik meg (a <title> ehhez kepest egy sorban marad, mint barmely rovid elem).
fn is_raw_block_tag(tag: &str) -> bool {
    matches!(
        tag,
        "script" | "style" | "textarea" | "noscript" | "iframe" | "noembed" | "noframes" | "xmp" | "template" | "plaintext"
    )
}

/// Egyszeru HTML tokenizer. Ismeretlen vagy hibas markuphoz text-kent kezel.
fn tokenize(chars: &[char], tokens: &mut Vec<(Kind, String)>) {
    let n = chars.len();
    let mut i = 0;
    while i < n {
        if chars[i] != '<' {
            let start = i;
            while i < n && chars[i] != '<' {
                i += 1;
            }
            push(tokens, Kind::Text, &slice(chars, start, i));
            continue;
        }

        // 1) komment
        if starts_with(chars, i, "<!--") {
            let end = find_from(chars, i + 4, "-->").map(|e| e + 3).unwrap_or(n);
            push(tokens, Kind::Comment, &slice(chars, i, end));
            i = end;
            continue;
        }
        // 2) <!DOCTYPE>, <![CDATA[..]]>, <?xml ..?>
        if i + 1 < n && (chars[i + 1] == '!' || chars[i + 1] == '?') {
            let end = find_from(chars, i + 2, ">").map(|e| e + 1).unwrap_or(n);
            push(tokens, Kind::Decl, &slice(chars, i, end));
            i = end;
            continue;
        }
        // 3) zaro vagy nyito tag
        let mut j = i + 1;
        let closing = j < n && chars[j] == '/';
        if closing {
            j += 1;
        }
        if j >= n || !chars[j].is_ascii_alphabetic() {
            // nem tag (pl. "a < b") -> sima szoveg
            push(tokens, Kind::Text, "<");
            i += 1;
            continue;
        }
        push(tokens, Kind::Punct, &slice(chars, i, j));
        let name_start = j;
        while j < n && is_name_char(chars[j]) {
            j += 1;
        }
        let tag_name = slice(chars, name_start, j).to_ascii_lowercase();
        push(tokens, Kind::TagName, &slice(chars, name_start, j));

        // attributumok
        let mut self_closing = false;
        loop {
            let ws_start = j;
            while j < n && chars[j].is_whitespace() {
                j += 1;
            }
            push(tokens, Kind::Punct, &slice(chars, ws_start, j));
            if j >= n {
                break;
            }
            if chars[j] == '>' {
                push(tokens, Kind::Punct, ">");
                j += 1;
                break;
            }
            if chars[j] == '/' && j + 1 < n && chars[j + 1] == '>' {
                push(tokens, Kind::Punct, "/>");
                self_closing = true;
                j += 2;
                break;
            }
            if chars[j] == '/' {
                push(tokens, Kind::Punct, "/");
                j += 1;
                continue;
            }
            // attributum nev
            if chars[j] == '=' || chars[j] == '"' || chars[j] == '\'' {
                push(tokens, Kind::Punct, &slice(chars, j, j + 1));
                j += 1;
                continue;
            }
            let attr_start = j;
            while j < n && !chars[j].is_whitespace() && !matches!(chars[j], '=' | '>' | '/' | '"' | '\'') {
                j += 1;
            }
            if j == attr_start {
                push(tokens, Kind::Punct, &slice(chars, j, j + 1));
                j += 1;
                continue;
            }
            push(tokens, Kind::AttrName, &slice(chars, attr_start, j));
            // esetleges szokozok majd '='
            let mut k = j;
            while k < n && chars[k].is_whitespace() {
                k += 1;
            }
            if k < n && chars[k] == '=' {
                push(tokens, Kind::Punct, &slice(chars, j, k));
                push(tokens, Kind::Punct, "=");
                j = k + 1;
                while j < n && chars[j].is_whitespace() {
                    j += 1;
                }
                if j < n && (chars[j] == '"' || chars[j] == '\'') {
                    let q = chars[j];
                    let val_start = j;
                    j += 1;
                    while j < n && chars[j] != q {
                        j += 1;
                    }
                    if j < n {
                        j += 1; // zaro idezojel
                    }
                    push(tokens, Kind::AttrValue, &slice(chars, val_start, j));
                } else {
                    let val_start = j;
                    while j < n && !chars[j].is_whitespace() && chars[j] != '>' {
                        j += 1;
                    }
                    push(tokens, Kind::AttrValue, &slice(chars, val_start, j));
                }
            }
        }
        i = j;

        // script/style/textarea/title/noscript/iframe/template/...: a zaro tagig
        // (vagy a dokumentum vegeig) minden nyers szoveg (a benne levo "<div>" nem
        // uj elem, kulonben elcsuszna az elemszamozas)
        if !closing && !self_closing && is_raw_text_tag(&tag_name) {
            if tag_name == "plaintext" {
                // a <plaintext> utan nincs zaro tag: a dokumentum vegeig minden szoveg
                if i < n {
                    push(tokens, Kind::Text, &slice(chars, i, n));
                }
                i = n;
            } else if let Some(pos) = find_from_ci(chars, i, &format!("</{tag_name}")) {
                if pos > i {
                    push(tokens, Kind::Text, &slice(chars, i, pos));
                }
                i = pos;
            }
        }
    }
}

// ---------------------------------------------------------------- elemek

/// A tokenhez tartozo sorinformacio es az elem, amihez tartozik (ha van).
struct Tok {
    kind: Kind,
    text: String,
    line: usize,
    el: Option<usize>,
}

/// Egy HTML elem a forrasban (a megvizsgalas megjelenitett adatai).
struct Element {
    tag: String,
    attrs: Vec<(String, String)>,
    /// kozvetlen gyermek-szoveg (nyers)
    text: String,
    from_line: usize,
    to_line: usize,
    /// a nyito tag utolso soranak szama (ahol a '>' van)
    open_end_line: usize,
    /// a zaro tag elso soranak szama (ahol a '</' van); 0, ha nincs zaro tag
    close_start_line: usize,
    /// van zaro tag (vagy void elem, aminek nem kell)
    closed: bool,
    /// beagyazasi melyseg (a gyoker elemek 0)
    depth: usize,
    /// kozvetlen szuloelem (ha van)
    parent: Option<usize>,
}

impl Element {
    /// Osszehajthato-e: van zaro tagja, es legalabb egy teljesen kozte levo sor.
    fn foldable(&self) -> bool {
        self.close_start_line > 0 && self.close_start_line >= self.open_end_line + 2
    }

    /// Az osszehajtaskor elrejtett sorok szama.
    fn hidden_lines(&self) -> usize {
        if self.foldable() {
            self.close_start_line - self.open_end_line - 1
        } else {
            0
        }
    }
}

const VOID_TAGS: &[&str] = &[
    "area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param", "source", "track", "wbr",
];

/// Soron belul marado (inline) tagek: korejuk nem tordelunk uj sort, hogy a
/// szoveg egyben, olvashatoan maradjon (pl. `<p>Hello <a>link</a> vilag</p>`).
fn is_inline_tag(tag: &str) -> bool {
    matches!(
        tag,
        "a" | "abbr"
            | "b"
            | "bdi"
            | "bdo"
            | "big"
            | "br"
            | "button"
            | "cite"
            | "code"
            | "data"
            | "del"
            | "dfn"
            | "em"
            | "font"
            | "i"
            | "img"
            | "input"
            | "ins"
            | "kbd"
            | "label"
            | "mark"
            | "option"
            | "output"
            | "q"
            | "rp"
            | "rt"
            | "ruby"
            | "s"
            | "samp"
            | "select"
            | "small"
            | "span"
            | "strike"
            | "strong"
            | "sub"
            | "sup"
            | "svg"
            | "time"
            | "tt"
            | "u"
            | "var"
            | "wbr"
    )
}

/// Egy elem tokenjeinek helye a tokenfolyamban (hogy a formazas utani sorokat
/// vissza tudjuk szamolni).
struct ElRange {
    open_start: usize,
    open_end: usize,
    close: Option<(usize, usize)>,
    last_tok: usize,
}

fn strip_quotes(s: &str) -> &str {
    let b = s.as_bytes();
    if b.len() >= 2 && (b[0] == b'"' || b[0] == b'\'') && b[b.len() - 1] == b[0] {
        &s[1..s.len() - 1]
    } else {
        s
    }
}

/// Elemek kinyerese a tokenekbol; kozben minden token megkapja a hozza tartozo
/// elem indexet (nyito tag, kozvetlen szoveg, zaro tag).
fn build_elements(tokens: &mut [Tok]) -> (Vec<Element>, Vec<ElRange>) {
    let mut elements: Vec<Element> = Vec::new();
    let mut ranges: Vec<ElRange> = Vec::new();
    let mut stack: Vec<usize> = Vec::new();
    let mut i = 0;
    while i < tokens.len() {
        let is_open = tokens[i].kind == Kind::Punct && tokens[i].text == "<";
        let is_close = tokens[i].kind == Kind::Punct && tokens[i].text == "</";
        if (is_open || is_close) && i + 1 < tokens.len() && tokens[i + 1].kind == Kind::TagName {
            let tag = tokens[i + 1].text.to_ascii_lowercase();
            // a tag vege: '>' vagy '/>'
            let mut j = i + 1;
            let mut attrs: Vec<(String, String)> = Vec::new();
            let mut self_closing = false;
            let mut cur_name: Option<String> = None;
            while j < tokens.len() {
                let tk = &tokens[j];
                match tk.kind {
                    Kind::AttrName => cur_name = Some(tk.text.clone()),
                    Kind::AttrValue => attrs.push((cur_name.take().unwrap_or_default(), tk.text.clone())),
                    Kind::Punct if tk.text == ">" => break,
                    Kind::Punct if tk.text == "/>" => {
                        self_closing = true;
                        break;
                    }
                    _ => {}
                }
                j += 1;
            }
            let end_tok = j.min(tokens.len() - 1);

            if is_open {
                let id = elements.len();
                let void = self_closing || VOID_TAGS.contains(&tag.as_str());
                elements.push(Element {
                    tag,
                    attrs,
                    text: String::new(),
                    from_line: tokens[i].line,
                    to_line: tokens[i].line,
                    open_end_line: tokens[end_tok].line,
                    close_start_line: 0,
                    closed: void,
                    depth: stack.len(),
                    parent: stack.last().copied(),
                });
                ranges.push(ElRange {
                    open_start: i,
                    open_end: end_tok,
                    close: None,
                    last_tok: end_tok,
                });
                for tk in &mut tokens[i..=end_tok] {
                    tk.el = Some(id);
                }
                if !void {
                    stack.push(id);
                }
            } else if let Some(pos) = stack.iter().rposition(|&e| elements[e].tag == tag) {
                // a kozben lezartlanul maradt belso elemek is itt zarulnak
                while stack.len() > pos {
                    let e = stack.pop().unwrap();
                    elements[e].to_line = tokens[end_tok].line;
                    elements[e].close_start_line = tokens[i].line;
                    elements[e].closed = true;
                    ranges[e].close = Some((i, end_tok));
                    ranges[e].last_tok = end_tok;
                    for tk in &mut tokens[i..=end_tok] {
                        tk.el = Some(e);
                    }
                }
            }
            i = end_tok + 1;
            continue;
        }

        if tokens[i].kind == Kind::Text {
            if let Some(&e) = stack.last() {
                tokens[i].el = Some(e);
                elements[e].text.push_str(&tokens[i].text);
            }
        }
        i += 1;
    }

    let last_line = tokens.last().map(|t| t.line).unwrap_or(1);
    for &e in &stack {
        elements[e].to_line = last_line;
    }
    // a tokenek utolso elofordulasa elem szerint (a zaro tag nelkuli elemekhez)
    for (idx, tk) in tokens.iter().enumerate() {
        if let Some(e) = tk.el {
            if idx > ranges[e].last_tok || ranges[e].close.is_none() {
                ranges[e].last_tok = idx;
            }
        }
    }
    (elements, ranges)
}

fn collapse_ws(s: &str) -> String {
    let mut out = String::new();
    let mut pending_space = false;
    for c in s.chars() {
        if c.is_whitespace() {
            if !out.is_empty() {
                pending_space = true;
            }
        } else {
            if pending_space {
                out.push(' ');
                pending_space = false;
            }
            out.push(c);
        }
    }
    out
}

fn cap_chars(s: &str, max: usize) -> String {
    if s.chars().count() <= max {
        s.to_string()
    } else {
        let mut t: String = s.chars().take(max).collect();
        t.push('…');
        t
    }
}

/// JSON string szoveg, `<` `>` `&` escape-elve, hogy a beagyazott <script> ne torjon el.
fn json_str(s: &str, out: &mut String) {
    out.push('"');
    for c in s.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            '<' => out.push_str("\\u003c"),
            '>' => out.push_str("\\u003e"),
            '&' => out.push_str("\\u0026"),
            c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out.push('"');
}

fn elements_json(elements: &[Element]) -> String {
    let mut out = String::from("[");
    for (i, e) in elements.iter().enumerate() {
        if i > 0 {
            out.push(',');
        }
        out.push_str("{\"tag\":");
        json_str(&e.tag, &mut out);
        out.push_str(",\"attrs\":[");
        for (k, (name, value)) in e.attrs.iter().enumerate() {
            if k > 0 {
                out.push(',');
            }
            out.push('[');
            json_str(&cap_chars(name, 80), &mut out);
            out.push(',');
            json_str(&cap_chars(strip_quotes(value), MAX_VALUE_CHARS), &mut out);
            out.push(']');
        }
        out.push_str("],\"text\":");
        json_str(&cap_chars(&collapse_ws(&e.text), MAX_VALUE_CHARS), &mut out);
        // from/to: az elem elso/utolso sora; oe: a nyito tag vege; cs: a zaro tag
        // kezdete (0 = nincs zaro tag); d: beagyazasi melyseg; fold: osszehajthato
        out.push_str(&format!(
            ",\"from\":{},\"to\":{},\"oe\":{},\"cs\":{},\"d\":{},\"fold\":{},\"hidden\":{},\"closed\":{}}}",
            e.from_line.max(1),
            e.to_line.max(1),
            e.open_end_line.max(1),
            e.close_start_line,
            e.depth,
            e.foldable(),
            e.hidden_lines(),
            e.closed
        ));
    }
    out.push(']');
    out
}

const STYLE: &str = concat!(
    ":root{color-scheme:dark}",
    "body{margin:0;background:#0f1012;color:#e8eaed;font:12.5px/1.55 ui-monospace,SFMono-Regular,Menlo,Consolas,monospace;padding-bottom:44px}",
    // a fejlec es az eszkoztar egyutt tapad a tetejere
    ".top{position:sticky;top:0;z-index:2;background:#1b1c1f}",
    ".hdr{background:#1b1c1f;padding:6px 12px;font:12px/1.4 system-ui,sans-serif;color:#9aa0a6;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}",
    "#tools{display:flex;gap:6px;padding:4px 10px;background:#17181b;border-top:1px solid #2e3034;border-bottom:1px solid #2e3034}",
    ".tb{-webkit-appearance:none;appearance:none;border:1px solid #34373c;background:#232529;color:#c9cdd3;font:11px/1.3 system-ui,sans-serif;padding:3px 10px;border-radius:13px;cursor:pointer;-webkit-tap-highlight-color:rgba(138,180,248,.25)}",
    ".tb:active{background:#2e3238;color:#e8eaed}",
    "pre{margin:0;padding:6px 0 8px;white-space:pre-wrap;overflow-wrap:anywhere;tab-size:2}",
    // fuggő behuzas: a sor szam utan kezdodo kod, es a hosszu sor soft-wrap folytatasa is a kod-oszlopnal kezdodik
    ".ln{display:block;padding-left:3.6em;text-indent:-3.6em;padding-right:10px}",
    ".no{display:inline-block;width:3.6em;box-sizing:border-box;padding-right:.55em;text-align:right;color:#5f6368;text-indent:0;-webkit-user-select:none;user-select:none}",
    ".ln.cont .no{color:#8ab4f8;opacity:.55;font-size:.95em}",
    ".t{color:#e8eaed}.c{color:#7f8c6e}.d{color:#c792ea}.n{color:#8ab4f8}.a{color:#f78c6c}.v{color:#c3e88d}.p{color:#9aa0a6}",
    "span[data-el]{cursor:pointer;-webkit-tap-highlight-color:rgba(138,180,248,.25)}",
    ".sel{background:rgba(138,180,248,.28);border-radius:2px;box-shadow:0 0 0 1px rgba(138,180,248,.55)}",
    // kereses talalatai (soronkenti kiemeles)
    ".ln.hit{background:rgba(255,213,79,.13)}",
    ".ln.hit.cur{background:rgba(255,213,79,.30);box-shadow:inset 3px 0 0 #ffd54f}",
    "#hint{position:fixed;left:0;right:0;bottom:0;z-index:2;padding:8px 14px;background:#1b1c1f;border-top:1px solid #2e3034;color:#9aa0a6;font:12px system-ui,sans-serif;text-align:center}",
    ".hidden{display:none!important}",
    ".fold{display:inline-block;min-width:1.1em;color:#8ab4f8;cursor:pointer;text-align:center;font-weight:700;text-indent:0;-webkit-user-select:none;user-select:none;-webkit-tap-highlight-color:transparent}",
    // osszehajtott elem jeloloje a nyito es zaro tag kozott (<head>…</head>);
    // koppintható (a hajtogatáshoz), mint a fejlesztői eszközökben
    ".foldsum{display:inline-block;color:#9aa0a6;font-size:11px;line-height:1.2;margin:0 .2em;padding:0 5px;border:1px solid #3a3d42;border-radius:9px;text-indent:0;cursor:pointer;-webkit-user-select:none;user-select:none;-webkit-tap-highlight-color:transparent}",
    // az összehajtott elem nyito soran megjelenő zaro tag (a … után)
    ".foldclose{white-space:nowrap}"
);

const SCRIPT: &str = concat!(
    "(function(){",
    "var dataEl=document.getElementById('eldata');",
    "var textEl=document.getElementById('linetext');",
    "var hint=document.getElementById('hint');",
    "var data=[];",
    "try{data=JSON.parse(dataEl.textContent||dataEl.innerText||'[]');}catch(e){data=[];}",
    "var lineTexts=[];",
    "try{lineTexts=JSON.parse(textEl.textContent||textEl.innerText||'[]');}catch(e){lineTexts=[];}",
    "var sel=[];",
    // --- osszehajtas ---
    "var collapsed={};",
    "var hiddenBy={};",
    "var lineEls=Array.prototype.slice.call(document.querySelectorAll('.ln'));",
    "var foldEls=Array.prototype.slice.call(document.querySelectorAll('[data-fold]'));",
    "var sumEls=Array.prototype.slice.call(document.querySelectorAll('[data-sum]'));",
    // A hajtogathato elemek zaro tagja: ha a zaro tag a sajat (csak azt tartalmazo)
    // soran all, akkor osszehajtva a nyito sor vegerere kerul: <head>…</head>.
    // A nyito sor eleji "…" jelolot is a nyito sor vegere tesszuk (a nyito tag utan),
    // mint a fejlesztoi eszkozokben; a zaro sor ilyenkor elrejtodik.
    "var mergesClose={};var closeEls={};var sumById={};",
    "function hideRange(id,info,add){",
    "var end=mergesClose[id]?info.cs:info.cs-1;",
    "for(var l=info.oe+1;l<=end;l++){",
    "if(add){if(!hiddenBy[l]){hiddenBy[l]={};}hiddenBy[l][id]=true;}",
    "else if(hiddenBy[l]){delete hiddenBy[l][id];}",
    "}",
    "}",
    "(function(){",
    "for(var s=0;s<sumEls.length;s++){sumById[sumEls[s].dataset.sum]=sumEls[s];}",
    "for(var f=0;f<foldEls.length;f++){",
    "var fe=foldEls[f];var id=fe.dataset.fold;var info=data[parseInt(id,10)];if(!info){continue;}",
    // a nyito sor utolso megjelenitett sora (a hosszu nyito tag tobb sorba tordelhet)
    "var rows=document.querySelectorAll('.ln[data-line=\"'+info.from+'\"]');var row=rows.length?rows[rows.length-1]:null;",
    "if(!row){continue;}",
    // csak akkor vonhato ossze a zaro tag a nyito sorral, ha a zaro soron csak
    // ennek az elemnek a zaro tagja all (nincs mellette mas elem zaro/nyito tagja)
    "var ok=false;",
    "if(info.cs>0){",
    "var crow=document.querySelector('.ln:not(.cont)[data-line=\"'+info.cs+'\"]');",
    "if(crow){ok=true;var sp=crow.querySelectorAll('span[data-el]');var sawN=false;",
    "for(var i=0;i<sp.length;i++){if(sp[i].dataset.el!==id){ok=false;break;}if(sp[i].classList.contains('n')&&sp[i].textContent.toLowerCase()===String(info.tag).toLowerCase()){sawN=true;}}",
    "if(!sp.length||!sawN){ok=false;}",
    "}",
    "}",
    "mergesClose[id]=ok;",
    "var se=sumById[id];if(!se){continue;}",
    "se.textContent='…';",
    "var box=document.createElement('span');box.className='foldclose';box.style.display='none';",
    "var p1=document.createElement('span');p1.className='p';p1.setAttribute('data-el',id);p1.textContent='</';",
    "var p2=document.createElement('span');p2.className='n';p2.setAttribute('data-el',id);p2.textContent=String(info.tag);",
    "var p3=document.createElement('span');p3.className='p';p3.setAttribute('data-el',id);p3.textContent='>';",
    "box.appendChild(p1);box.appendChild(p2);box.appendChild(p3);",
    "closeEls[id]=box;",
    "row.appendChild(se);row.appendChild(box);",
    "}",
    "})();",
    "function applyFolds(){",
    "for(var i=0;i<lineEls.length;i++){",
    "var ln=lineEls[i];var n=parseInt(ln.dataset.line,10);var h=hiddenBy[n];var hidden=false;",
    "if(h){for(var k in h){if(h[k]){hidden=true;break;}}}",
    "if(hidden){ln.classList.add('hidden');}else{ln.classList.remove('hidden');}",
    "}",
    "for(var f=0;f<foldEls.length;f++){var fe=foldEls[f];fe.textContent=collapsed[parseInt(fe.dataset.fold,10)]?'▸':'▾';}",
    "for(var s=0;s<sumEls.length;s++){var se=sumEls[s];se.style.display=collapsed[parseInt(se.dataset.sum,10)]?'':'none';}",
    "for(var c in closeEls){closeEls[c].style.display=(collapsed[c]&&mergesClose[c])?'':'none';}",
    "}",
    "function setFold(id,isCollapsed){var info=data[id];if(!info||!info.fold){return;}if(isCollapsed){collapsed[id]=true;hideRange(id,info,true);}else{collapsed[id]=false;hideRange(id,info,false);}applyFolds();}",
    "function toggleFold(id){setFold(id,!collapsed[id]);}",
    // minden osszehajthato elem kinyitasa, illetve minden osszehajtasa
    "function expandAll(){hiddenBy={};for(var i=0;i<foldEls.length;i++){var id=parseInt(foldEls[i].dataset.fold,10);collapsed[id]=false;}applyFolds();}",
    "function collapseAll(){hiddenBy={};for(var i=0;i<data.length;i++){var de=data[i];if(de.fold){collapsed[i]=true;hideRange(i,de,true);}}applyFolds();}",
    // alapallapot: az <html> es a <body> nyitva, minden mas hajtogathato resz
    // osszehajtva (a lap szerkezete egy pillantasra lathato, mint a DevToolsban)
    "for(var di=0;di<data.length;di++){var de=data[di];if(de.fold&&de.d>=1&&de.tag!=='body'){collapsed[di]=true;hideRange(di,de,true);}}",
    "applyFolds();",
    // --- kijeloles ---
    "function clearSel(){for(var i=0;i<sel.length;i++){sel[i].classList.remove('sel');}sel=[];}",
    "function scrollToEl(el){try{el.scrollIntoView({block:'center'});}catch(e){try{el.scrollIntoView(true);}catch(e2){}}}",
    // A kijeloles: az elem osszes forras-spanjet megjeloli, majd a nezodo
    // terulet kozepe fele gordit. Nincs kulon informacios ablak/panel.
    "function select(idStr,scroll){",
    "var id=parseInt(idStr,10);var info=data[id];if(!info||isNaN(id)){return false;}",
    "clearSel();",
    "var nodes=document.querySelectorAll('[data-el=\"'+id+'\"]');",
    "for(var i=0;i<nodes.length;i++){nodes[i].classList.add('sel');sel.push(nodes[i]);}",
    "if(hint){var meta=(info.to!==info.from)?('sorok: '+info.from+'–'+info.to):('sor: '+info.from);hint.textContent='Kijelölve: <'+info.tag+'> · '+meta;}",
    "if(scroll&&nodes.length){scrollToEl(nodes[0]);}",
    "return true;",
    "}",
    // --- kereses a forrasban (soronkenti egyeztetes; az osszehajtott reszeket kinyitja) ---
    "var hits=[];var hitIdx=-1;var hitEls=[];var hitMap={};",
    "function clearHits(){for(var i=0;i<hitEls.length;i++){hitEls[i].classList.remove('hit');hitEls[i].classList.remove('cur');}hitEls=[];hitMap={};}",
    "function revealLine(n){for(var c in collapsed){if(collapsed[c]){var ci=parseInt(c,10);var ce=data[ci];if(ce&&n>=ce.oe+1&&n<=(mergesClose[c]?ce.cs:ce.cs-1)){setFold(ci,false);}}}}",
    "function showHit(i,scroll){",
    "for(var k=0;k<hitEls.length;k++){hitEls[k].classList.remove('cur');}",
    "if(!hits.length||i<0||i>=hits.length){return;}",
    "hitIdx=i;var n=hits[i];var first=null;",
    "revealLine(n);",
    "for(var k=0;k<hitEls.length;k++){if(parseInt(hitEls[k].dataset.line,10)===n){hitEls[k].classList.add('cur');if(!first){first=hitEls[k];}}}",
    "if(scroll&&first){scrollToEl(first);}",
    "}",
    "function hitStatus(){return hits.length?((hitIdx+1)+'/'+hits.length):'';}",
    "window.__mvpFind=function(q){",
    "clearHits();hits=[];hitIdx=-1;",
    "q=(q===undefined||q===null)?'':String(q);",
    "if(!q.length){return '';}",
    "var lq=q.toLowerCase();",
    "for(var i=0;i<lineTexts.length;i++){if(String(lineTexts[i]).toLowerCase().indexOf(lq)>=0){hits.push(i+1);}}",
    "if(!hits.length){return '0/0';}",
    "for(var j=0;j<hits.length;j++){hitMap[hits[j]]=true;}",
    "for(var i=0;i<lineEls.length;i++){var n=parseInt(lineEls[i].dataset.line,10);if(hitMap[n]){lineEls[i].classList.add('hit');hitEls.push(lineEls[i]);}}",
    "showHit(0,true);",
    "return hitStatus();",
    "};",
    "window.__mvpFindStep=function(dir){",
    "if(!hits.length){return '';}",
    "dir=dir<0?-1:1;",
    "showHit((hitIdx+dir+hits.length)%hits.length,true);",
    "return hitStatus();",
    "};",
    "window.__mvpFindClose=function(){clearHits();hits=[];hitIdx=-1;return '';};",
    "document.addEventListener('click',function(ev){",
    "var t=ev.target;",
    // osszehajto kapcsolo vagy annak osszefoglalo badge-e (… N sor)
    "var f=t;",
    "while(f&&f.nodeType===1&&!(f.dataset&&((f.dataset.fold!==undefined&&f.dataset.fold!=='')||(f.dataset.sum!==undefined&&f.dataset.sum!=='')))){f=f.parentNode;}",
    "if(f&&f.nodeType===1){toggleFold(parseInt(f.dataset.fold||f.dataset.sum,10));return;}",
    // eszkoztar gombjai (Kibontas, Osszehajtas, Eleje)
    "var a=t;",
    "while(a&&a.nodeType===1&&!(a.dataset&&a.dataset.act)){a=a.parentNode;}",
    "if(a&&a.nodeType===1){var act=a.dataset.act;if(act==='exp'){expandAll();}else if(act==='col'){collapseAll();}else if(act==='top'){if(typeof window.scrollTo==='function'){window.scrollTo(0,0);}}return;}",
    "while(t&&t.nodeType===1&&!(t.dataset&&t.dataset.el!==undefined&&t.dataset.el!=='')){t=t.parentNode;}",
    "if(!t||t.nodeType!==1){return;}",
    "select(t.dataset.el);",
    "});",
    // Kivulrol (az osztott kepernyo oldal-nezetebol) hivhato kijeloles:
    // addig bontja ki a hajtogatott szuloket, ameddig a kijelolt elem lathatova
    // nem valik (a tobbi ag osszehajtva marad), majd kijeloli az elemet es a
    // nezodo teruletre gordit.
    "window.__mvpSelect=function(idStr){",
    "var id=parseInt(idStr,10);var info=data[id];if(!info||isNaN(id)){return false;}",
    "for(var c in collapsed){if(collapsed[c]){var ci=parseInt(c,10);var ce=data[ci];if(ce&&info.from>=ce.oe+1&&info.from<=(mergesClose[c]?ce.cs:ce.cs-1)){setFold(ci,false);}}}",
    "return select(id,true);",
    "};",
    "})();"
);

/// Egy formazott (logikai) sor: behuzas + tokenek.
struct OutLine {
    depth: usize,
    cells: Vec<Cell>,
}

/// Egy token a megjelenitendo sorban (a szinezeshez es az elemhez kotodeshez).
struct Cell {
    kind: Kind,
    text: String,
    el: Option<usize>,
    tok: usize,
}

/// Egy megjelenitett sor: a logikai sor egy legfeljebb WRAP_COLS karakteres
/// szelete. A hosszu sorok folytatasai is ugyanazt a `line` szamot kapjak.
struct Row {
    line: usize,
    /// a sor eleji behuzas szintjei (INDENT_COLS szokoz / szint)
    depth: usize,
    html: String,
    cols: usize,
}

impl Row {
    fn new(line: usize, depth: usize, cols: usize) -> Row {
        Row { line, depth, html: String::new(), cols }
    }
}

/// Az `s` elso `max` karaktere es a maradek (ha van).
fn split_chars(s: &str, max: usize) -> (&str, &str) {
    match s.char_indices().nth(max) {
        Some((idx, _)) => (&s[..idx], &s[idx..]),
        None => (s, ""),
    }
}

fn flush_line(lines: &mut Vec<OutLine>, cur: &mut OutLine) {
    // a sor vegen maradt urelyes feherter (pl. ket blokk kozott) nem kell
    while matches!(cur.cells.last(), Some(c) if c.kind == Kind::Text && c.text.trim().is_empty()) {
        cur.cells.pop();
    }
    if !cur.cells.is_empty() {
        let done = std::mem::replace(cur, OutLine { depth: 0, cells: Vec::new() });
        lines.push(done);
    }
}

fn break_line(lines: &mut Vec<OutLine>, cur: &mut OutLine, depth: usize) {
    flush_line(lines, cur);
    cur.depth = depth;
}

/// Egy tag tokenjei (a `from..=to` tokenek) cellakkal alakulnak.
fn push_tag_cells(cells: &mut Vec<Cell>, tokens: &[Tok], from: usize, to: usize) {
    for t in from..=to {
        let text: String = tokens[t]
            .text
            .chars()
            .map(|c| if c == '\n' || c == '\r' || c == '\t' { ' ' } else { c })
            .collect();
        cells.push(Cell { kind: tokens[t].kind, text, el: tokens[t].el, tok: t });
    }
}

/// Soron beluli szoveg: a fehertereket egyetlen szokozze vonja ossze.
/// Visszaadja: (szoveg, szokozzel kezdodott-e, szokozzel vegzodott-e).
fn compact_inline_text(s: &str) -> (String, bool, bool) {
    let mut out = String::new();
    let mut pending = false;
    for c in s.chars() {
        if c.is_whitespace() {
            pending = true;
        } else {
            if pending && !out.is_empty() {
                out.push(' ');
            }
            pending = false;
            out.push(c);
        }
    }
    let leading = s.chars().next().map(|c| c.is_whitespace()).unwrap_or(false);
    (out, leading, pending)
}

/// Nyers-szovegu elem (script/style/textarea/title) tartalmanak sorai: a kozos
/// sor eleji behuzast levagjuk, hogy a sajat behuzasunkkal nezzen ki jol.
fn dedent_raw(s: &str) -> Vec<String> {
    let mut pieces: Vec<&str> = s.split('\n').map(|p| p.strip_suffix('\r').unwrap_or(p)).collect();
    let mut min_ind = usize::MAX;
    for p in &pieces {
        if !p.trim().is_empty() {
            let ind = p.len() - p.trim_start_matches([' ', '\t']).len();
            if ind < min_ind {
                min_ind = ind;
            }
        }
    }
    if min_ind == usize::MAX {
        min_ind = 0;
    }
    while pieces.first().map(|p| p.trim().is_empty()).unwrap_or(false) {
        pieces.remove(0);
    }
    while pieces.last().map(|p| p.trim().is_empty()).unwrap_or(false) {
        pieces.pop();
    }
    pieces
        .iter()
        .map(|p| {
            if p.trim().is_empty() {
                String::new()
            } else {
                p[min_ind..].trim_end().to_string()
            }
        })
        .collect()
}

fn text_depth(el: Option<usize>, elements: &[Element], expanded: &[bool]) -> usize {
    match el {
        Some(e) => {
            if expanded[e] {
                elements[e].depth + 1
            } else {
                elements[e].depth
            }
        }
        None => 0,
    }
}

/// A tokenfolyam "rendezett" sorokra bontasa: a blokk-szintu tagek sajat sorba
/// kerulnek (a beagyazasnak megfelelo behuzassal), az egy sorban marado elemek
/// (pl. `<p>szoveg <a>link</a></p>`) egyben maradnak.
fn build_layout(tokens: &[Tok], elements: &[Element], ranges: &[ElRange], expanded: &[bool]) -> Vec<OutLine> {
    let n = tokens.len();
    let mut lines: Vec<OutLine> = Vec::new();
    let mut cur = OutLine { depth: 0, cells: Vec::new() };
    let mut depth_ctx = 0usize;
    let mut i = 0usize;
    while i < n {
        let tk = &tokens[i];
        let is_open = tk.kind == Kind::Punct && tk.text == "<";
        let is_close = tk.kind == Kind::Punct && tk.text == "</";
        if (is_open || is_close) && i + 1 < n && tokens[i + 1].kind == Kind::TagName {
            if let Some(e) = tk.el {
                let end = if is_close {
                    ranges[e].close.map(|c| c.1).unwrap_or(i)
                } else {
                    ranges[e].open_end
                };
                let tag = elements[e].tag.as_str();
                let inline = is_inline_tag(tag);
                let parent_inline = elements[e].parent.map(|p| is_inline_tag(&elements[p].tag)).unwrap_or(false);
                if inline {
                    if cur.cells.is_empty() {
                        cur.depth = elements[e].depth;
                    }
                    push_tag_cells(&mut cur.cells, tokens, i, end);
                } else if is_open {
                    let d = elements[e].depth;
                    break_line(&mut lines, &mut cur, d);
                    push_tag_cells(&mut cur.cells, tokens, i, end);
                    if expanded[e] || ranges[e].close.is_none() {
                        // kibontott elem: a nyito tag sajat sorban all
                        flush_line(&mut lines, &mut cur);
                    }
                    depth_ctx = if expanded[e] { d + 1 } else { d };
                } else {
                    if expanded[e] || cur.cells.is_empty() {
                        break_line(&mut lines, &mut cur, elements[e].depth);
                    }
                    push_tag_cells(&mut cur.cells, tokens, i, end);
                    if !parent_inline {
                        flush_line(&mut lines, &mut cur);
                    }
                    depth_ctx = elements[e].depth;
                }
                i = end + 1;
                continue;
            }
        }
        match tk.kind {
            Kind::Text => {
                let raw_owner = tk.el.filter(|&e| is_raw_block_tag(&elements[e].tag));
                if let Some(e) = raw_owner {
                    let d = elements[e].depth + 1;
                    for piece in dedent_raw(&tk.text) {
                        break_line(&mut lines, &mut cur, d);
                        if !piece.is_empty() {
                            cur.cells.push(Cell { kind: Kind::Text, text: piece, el: Some(e), tok: i });
                        }
                        flush_line(&mut lines, &mut cur);
                    }
                } else {
                    let has_nonspace = tk.text.chars().any(|c| !c.is_whitespace());
                    if has_nonspace {
                        let (mut text, leading, trailing) = compact_inline_text(&tk.text);
                        if leading && !cur.cells.is_empty() {
                            text.insert(0, ' ');
                        }
                        if trailing && !text.ends_with(' ') {
                            text.push(' ');
                        }
                        if cur.cells.is_empty() {
                            cur.depth = text_depth(tk.el, elements, expanded);
                        }
                        cur.cells.push(Cell { kind: Kind::Text, text, el: tk.el, tok: i });
                    } else if !cur.cells.is_empty() && tk.text.chars().any(|c| c.is_whitespace()) {
                        // ket inline dolog kozotti szokoz
                        cur.cells.push(Cell { kind: Kind::Text, text: " ".to_string(), el: tk.el, tok: i });
                    }
                }
            }
            _ => {
                // komment, doctype, stb.: sajat sor(ok)
                for piece in tk.text.split('\n') {
                    let p = piece.strip_suffix('\r').unwrap_or(piece);
                    break_line(&mut lines, &mut cur, depth_ctx);
                    if !p.is_empty() {
                        cur.cells.push(Cell { kind: tk.kind, text: p.to_string(), el: tk.el, tok: i });
                    }
                    flush_line(&mut lines, &mut cur);
                }
            }
        }
        i += 1;
    }
    flush_line(&mut lines, &mut cur);
    lines
}

/// A formazott sorokbol megjelenithető sorok (legfeljebb WRAP_COLS vizualis
/// oszlop), a tokenek logikai sorszamai (1-tol) es a sorok sima szovege
/// (a forraskereseshez: logikai soronkent egy szoveg, behuzas nelkul).
fn wrap_rows(lines: &[OutLine], token_count: usize) -> (Vec<Row>, Vec<usize>, usize, Vec<String>) {
    let mut rows: Vec<Row> = Vec::new();
    let mut tok_line = vec![0usize; token_count];
    let mut line_texts: Vec<String> = Vec::with_capacity(lines.len());
    let mut line_no = 0usize;
    for ol in lines {
        line_no += 1;
        let indent = ol.depth * INDENT_COLS;
        let mut cur: Option<Row> = None;
        let mut plain = String::new();
        for cell in &ol.cells {
            plain.push_str(&cell.text);
        }
        line_texts.push(plain);
        for cell in &ol.cells {
            if cell.text.is_empty() {
                continue;
            }
            if cell.tok < tok_line.len() && tok_line[cell.tok] == 0 {
                tok_line[cell.tok] = line_no;
            }
            let class = css_class(cell.kind);
            let mut rest = cell.text.as_str();
            while !rest.is_empty() {
                let need_new = match &cur {
                    None => true,
                    Some(r) => r.cols >= WRAP_COLS,
                };
                if need_new {
                    if let Some(r) = cur.take() {
                        rows.push(r);
                    }
                    cur = Some(Row::new(line_no, ol.depth, indent));
                }
                let row = cur.as_mut().unwrap();
                let room = WRAP_COLS.saturating_sub(row.cols).max(1);
                let (chunk, after) = split_chars(rest, room);
                row.html.push_str("<span class=\"");
                row.html.push_str(class);
                row.html.push('"');
                if let Some(el) = cell.el {
                    row.html.push_str(" data-el=\"");
                    row.html.push_str(&el.to_string());
                    row.html.push('"');
                }
                row.html.push('>');
                escape_html(chunk, &mut row.html);
                row.html.push_str("</span>");
                row.cols += chunk.chars().count();
                rest = after;
            }
        }
        if let Some(r) = cur.take() {
            rows.push(r);
        }
    }
    (rows, tok_line, line_no, line_texts)
}

/// A HTML forras megjelenithetove alakitas: teljes HTML dokumentum a WebView-nak.
/// - `source`: a nyers HTML
/// - `url`: az oldal URL-je (a fejlecben jelenik meg)
pub fn format_source(source: &str, url: &str) -> String {
    let truncated = source.chars().count() > MAX_CHARS;
    let chars: Vec<char> = if truncated {
        source.chars().take(MAX_CHARS).collect()
    } else {
        source.chars().collect()
    };

    let mut raw: Vec<(Kind, String)> = Vec::new();
    tokenize(&chars, &mut raw);

    // sorinformacio hozzaadasa
    let mut tokens: Vec<Tok> = Vec::with_capacity(raw.len());
    let mut line = 1usize;
    for (kind, text) in raw {
        let newlines = text.bytes().filter(|&b| b == b'\n').count();
        tokens.push(Tok { kind, text, line, el: None });
        line += newlines;
    }

    let (mut elements, ranges) = build_elements(&mut tokens);

    // Mely elemek "kibontottak" (tobb sorosak): amelyik blokk-szintu gyermeket
    // vagy nyers-szovegu tartalmat (script/style/...) tartalmaz.
    let mut expanded = vec![false; elements.len()];
    for (idx, e) in elements.iter().enumerate() {
        if is_raw_block_tag(&e.tag) {
            expanded[idx] = true;
            if let Some(p) = e.parent {
                expanded[p] = true;
            }
        } else if let Some(p) = e.parent {
            if !is_inline_tag(&e.tag) {
                expanded[p] = true;
            }
        }
    }

    // Rendezett sorok (behuzas, blokkok kulon sorban), majd megjelenithető
    // sorok: a WRAP_COLS-nal hosszabb reszeket tobb sorra vagjuk, mindegyik
    // ugyanahhoz a logikai sorhoz tartozik (data-line), ezert az osszehajtas es
    // az elem-hozzarendeles konzisztens marad.
    let layout = build_layout(&tokens, &elements, &ranges, &expanded);
    let (mut rows, tok_line, line_count, line_texts) = wrap_rows(&layout, tokens.len());

    // Az elemek sorai a formazott sorokbol (a tokenek uj sorszamai alapjan).
    for (idx, r) in ranges.iter().enumerate() {
        let from = tok_line[r.open_start].max(1);
        let open_end = tok_line[r.open_end].max(1);
        let close_start = r.close.map(|(s, _)| tok_line[s]).unwrap_or(0);
        let to = tok_line[r.last_tok].max(1);
        let e = &mut elements[idx];
        e.from_line = from;
        e.open_end_line = open_end;
        e.close_start_line = if e.closed { close_start } else { 0 };
        e.to_line = to.max(from);
    }

    if truncated {
        // a csonkolas jelzese kulon sorban (nem szamit bele a sorszamokba)
        rows.push(Row {
            line: line_count + 1,
            depth: 0,
            html: "<span class=\"c\">… (a forrás csonkolva: csak az első 400 000 karakter látszik)</span>".to_string(),
            cols: 0,
        });
    }

    let mut out = String::with_capacity(chars.len() * 2 + 8192);
    out.push_str("<!DOCTYPE html><html><head><meta charset=\"utf-8\">");
    out.push_str("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">");
    out.push_str("<style>");
    out.push_str(STYLE);
    out.push_str("</style></head><body>");

    out.push_str("<div class=\"top\"><div class=\"hdr\">Forrás: ");
    escape_html(url, &mut out);
    out.push_str(" · ");
    let shown = if truncated { MAX_CHARS } else { chars.len() };
    out.push_str(&format!("{shown} karakter · {line_count} sor"));
    if truncated {
        out.push_str(" · csonkolva");
    }
    // eszkoztar: minden blokk kinyitasa / minden osszehajtasa / ugras a tetejere
    out.push_str("</div><div id=\"tools\">");
    out.push_str("<button type=\"button\" class=\"tb\" data-act=\"exp\">Kibontás</button>");
    out.push_str("<button type=\"button\" class=\"tb\" data-act=\"col\">Összehajtás</button>");
    out.push_str("<button type=\"button\" class=\"tb\" data-act=\"top\">Eleje</button>");
    out.push_str("</div></div><pre>");

    // osszehajto kapcsolok: minden osszehajthato elem nyito soranak ele
    // (a logikai sor szama 1-tol indul; a csonkolas jelzo sora utan nincs)
    let mut folds_on_line: Vec<Vec<usize>> = vec![Vec::new(); line_count + 1];
    for (id, e) in elements.iter().enumerate() {
        if e.foldable() && e.from_line <= line_count {
            folds_on_line[e.from_line].push(id);
        }
    }

    let mut prev_line = 0usize;
    for row in &rows {
        let continuation = row.line == prev_line;
        prev_line = row.line;
        if continuation {
            // folytato sor: nincs uj sorszam, csak egy nyil jelzi, hogy az elozo sor folytatasa
            out.push_str("<div class=\"ln cont\" data-line=\"");
            out.push_str(&row.line.to_string());
            out.push_str("\"><span class=\"no\">↪</span>");
        } else {
            out.push_str("<div class=\"ln\" data-line=\"");
            out.push_str(&row.line.to_string());
            out.push_str("\"><span class=\"no\">");
            out.push_str(&row.line.to_string());
            out.push_str("</span>");
            for &id in folds_on_line.get(row.line).map(|v| v.as_slice()).unwrap_or(&[]) {
                out.push_str("<span class=\"fold\" data-fold=\"");
                out.push_str(&id.to_string());
                // osszehajtva a nyito sor vegen all (a zaro tag mellett): <head>…</head>
                out.push_str("\" role=\"button\">▾</span><span class=\"foldsum\" data-sum=\"");
                out.push_str(&id.to_string());
                out.push_str("\">…</span>");
            }
        }
        // behuzas (a folytato sorok ugyanugy allnak, mint az elso sor kodja)
        out.push_str(&" ".repeat(row.depth * INDENT_COLS));
        out.push_str(&row.html);
        out.push_str("</div>");
    }
    out.push_str("</pre>");

    out.push_str("<div id=\"hint\">Koppints egy elemre vagy szövegre: a forrás odagördül hozzá</div>");
    // a sorok sima szovege a kereseshez (a megjelenitett, formazott tartalommal egyezik)
    out.push_str("<script id=\"linetext\" type=\"application/json\">[");
    for (i, text) in line_texts.iter().enumerate() {
        if i > 0 {
            out.push(',');
        }
        json_str(text, &mut out);
    }
    out.push_str("]</script>");
    out.push_str("<script id=\"eldata\" type=\"application/json\">");
    out.push_str(&elements_json(&elements));
    out.push_str("</script><script>");
    out.push_str(SCRIPT);
    out.push_str("</script></body></html>");
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn eldata(html: &str) -> String {
        let start = html.find("<script id=\"eldata\" type=\"application/json\">").expect("nincs eldata");
        let rest = &html[start + "<script id=\"eldata\" type=\"application/json\">".len()..];
        let end = rest.find("</script>").expect("nincs eldata vege");
        rest[..end].to_string()
    }

    #[test]
    fn escapes_and_numbers_lines() {
        let html = format_source("<p>a & b</p>\n<div>c</div>", "https://pelda.hu/");
        // a nyers <p> nem szabad, hogy nyers tagkent megjelenjen
        assert!(!html.contains("<p>"));
        assert!(html.contains("&lt;"));
        assert!(html.contains("&amp;"));
        assert!(html.contains("<span class=\"no\">1</span>"));
        assert!(html.contains("<span class=\"no\">2</span>"));
        assert!(!html.contains("<span class=\"no\">3</span>"));
        assert!(html.contains("https://pelda.hu/"));
        assert!(html.contains("2 sor"));
    }

    #[test]
    fn highlights_tags_attributes_and_comments() {
        let html = format_source("<!-- reklam -->\n<a href=\"x.html\" class='y'>link</a>", "https://x.hu/");
        assert!(html.contains("<span class=\"c\">&lt;!-- reklam --&gt;</span>"));
        assert!(html.contains("data-el=\"0\">a</span>"));
        assert!(html.contains("data-el=\"0\">href</span>"));
        assert!(html.contains("data-el=\"0\">&quot;x.html&quot;</span>"));
        assert!(html.contains("data-el=\"0\">class</span>"));
        assert!(html.contains("data-el=\"0\">'y'</span>"));
        assert!(html.contains("<span class=\"t\" data-el=\"0\">link</span>"));
        // a komment nem tartozik elemhez (nem kattinthato): nincs data-el a spanjen
        assert!(!html.contains("data-el=\"0\">&lt;!--"));
    }

    #[test]
    fn handles_doctype_multiline_comment_and_bare_lt() {
        let html = format_source("<!DOCTYPE html>\n<!-- a\nb -->\n1 < 2", "");
        assert!(html.contains("<span class=\"d\">&lt;!DOCTYPE html&gt;</span>"));
        // tobb soros komment: mindket sorban sajat soraban, lezart spannel
        assert!(html.contains("<span class=\"c\">&lt;!-- a</span>"));
        assert!(html.contains("<span class=\"c\">b --&gt;</span>"));
        assert!(html.contains("<span class=\"no\">4</span>"));
        // "1 < 2" sima szoveg marad
        assert!(html.contains("1 &lt; 2"));
    }

    #[test]
    fn truncates_huge_source() {
        let big = "a".repeat(MAX_CHARS + 5000);
        let html = format_source(&big, "https://nagy.hu/");
        assert!(html.contains("csonkolva"));
        assert!(!html.contains(&"a".repeat(MAX_CHARS + 1)));
    }

    #[test]
    fn empty_source_is_still_valid_page() {
        let html = format_source("", "https://ures.hu/");
        assert!(html.starts_with("<!DOCTYPE html>"));
        assert!(html.ends_with("</html>"));
        assert!(html.contains("0 karakter"));
        assert_eq!(eldata(&html), "[]");
    }

    #[test]
    fn elements_get_json_with_attrs_text_and_lines() {
        let html = format_source(
            "<!DOCTYPE html>\n<html>\n<body>\n<h1 id=\"cim\">Helló</h1>\n<a href=\"/x\">link</a>\n</body>\n</html>",
            "https://p.hu/",
        );
        let json = eldata(&html);
        assert!(json.contains("{\"tag\":\"html\",\"attrs\":[],\"text\":\"\",\"from\":2,\"to\":7,\"oe\":2,\"cs\":7,\"d\":0,\"fold\":true,\"hidden\":4,\"closed\":true}"));
        assert!(json.contains("{\"tag\":\"body\",\"attrs\":[],\"text\":\"\",\"from\":3,\"to\":6,\"oe\":3,\"cs\":6,\"d\":1,\"fold\":true,\"hidden\":2,\"closed\":true}"));
        assert!(json.contains("{\"tag\":\"h1\",\"attrs\":[[\"id\",\"cim\"]],\"text\":\"Helló\",\"from\":4,\"to\":4,\"oe\":4,\"cs\":4,\"d\":2,\"fold\":false,\"hidden\":0,\"closed\":true}"));
        assert!(json.contains("{\"tag\":\"a\",\"attrs\":[[\"href\",\"/x\"]],\"text\":\"link\",\"from\":5,\"to\":5,\"oe\":5,\"cs\":5,\"d\":2,\"fold\":false,\"hidden\":0,\"closed\":true}"));
        // a nyito es zaro tag, valamint a szoveg ugyanahhoz az elemhez (h1 = 2. index) tartozik
        assert!(html.contains("<span class=\"n\" data-el=\"2\">h1</span>"));
        assert!(html.contains("<span class=\"t\" data-el=\"2\">Helló</span>"));
        assert!(html.contains("<span class=\"p\" data-el=\"2\">&lt;/</span>"));
        // a <html> (0) es <body> (1) tokenjei nem a h1-hoz tartoznak
        assert!(html.contains("<span class=\"n\" data-el=\"1\">body</span>"));
        assert!(html.contains("<span class=\"n\" data-el=\"0\">html</span>"));
    }

    #[test]
    fn void_and_selfclosing_and_unclosed_elements() {
        let html = format_source("<div><img src=\"a.png\"><br><span/>x</div>", "https://v.hu/");
        let json = eldata(&html);
        // img, br, span: void / onmagaban zaro -> closed true, egysoros
        assert!(json.contains("{\"tag\":\"img\",\"attrs\":[[\"src\",\"a.png\"]],\"text\":\"\",\"from\":1,\"to\":1,\"oe\":1,\"cs\":0,\"d\":1,\"fold\":false,\"hidden\":0,\"closed\":true}"));
        assert!(json.contains("{\"tag\":\"br\",\"attrs\":[],\"text\":\"\",\"from\":1,\"to\":1,\"oe\":1,\"cs\":0,\"d\":1,\"fold\":false,\"hidden\":0,\"closed\":true}"));
        assert!(json.contains("{\"tag\":\"span\",\"attrs\":[],\"text\":\"\",\"from\":1,\"to\":1,\"oe\":1,\"cs\":0,\"d\":1,\"fold\":false,\"hidden\":0,\"closed\":true}"));
        // a div szovege kozvetlenul "x", egy soros -> nem hajthato ossze
        assert!(json.contains("\"tag\":\"div\""));
        assert!(json.contains("\"text\":\"x\",\"from\":1,\"to\":1,\"oe\":1,\"cs\":1,\"d\":0,\"fold\":false,\"hidden\":0,\"closed\":true"));
    }

    #[test]
    fn unclosed_element_is_marked_and_ends_at_last_line() {
        let html = format_source("<div>abc\n<p>def", "");
        let json = eldata(&html);
        // <div>abc sajat sor (1.), a benne levo bekezdet nyito tagja a 3. sor, a szovege a 4.
        assert!(json.contains("{\"tag\":\"div\",\"attrs\":[],\"text\":\"abc\",\"from\":1,\"to\":2,\"oe\":1,\"cs\":0,\"d\":0,\"fold\":false,\"hidden\":0,\"closed\":false}"));
        assert!(json.contains("{\"tag\":\"p\",\"attrs\":[],\"text\":\"def\",\"from\":3,\"to\":4,\"oe\":3,\"cs\":0,\"d\":1,\"fold\":false,\"hidden\":0,\"closed\":false}"));
    }

    #[test]
    fn embedded_data_cannot_break_out_of_script() {
        let html = format_source("<p title=\"</script><b>x</b>\">&lt;script&gt;</p>", "https://s.hu/");
        let json = eldata(&html);
        // a nyers "</script>" nem szerepelhet a JSON-ban
        assert!(!json.contains("</script>"));
        assert!(json.contains("\\u003c/script\\u003e"));
    }

    #[test]
    fn text_is_collapsed_and_capped_in_json() {
        let long = "x".repeat(1000);
        let html = format_source(&format!("<p>  a\n   b  </p><div>{long}</div>"), "");
        let json = eldata(&html);
        assert!(json.contains("\"text\":\"a b\""));
        assert!(json.contains("…\""));
        assert!(!json.contains(&"x".repeat(MAX_VALUE_CHARS + 2)));
    }

    #[test]
    fn page_contains_inspector_ui() {
        let html = format_source("<p>x</p>", "https://p.hu/");
        // nincs kulon informacios panel/ablak, csak a kijeloles es az odagordites
        assert!(!html.contains("id=\"panel\""));
        assert!(!html.contains("id=\"pbody\""));
        assert!(!html.contains("pclose"));
        assert!(!html.contains("closePanel"));
        assert!(html.contains("id=\"hint\""));
        assert!(html.contains("Koppints egy elemre"));
        assert!(html.contains("scrollIntoView"));
        assert!(html.contains("\"closed\":true"));
    }

    #[test]
    fn fold_toggles_only_for_multiline_elements_on_their_opening_line() {
        let src = "<html>\n<body>\n<div>\n<p>egy sor</p>\n</div>\n</body>\n</html>";
        let html = format_source(src, "https://f.hu/");
        let json = eldata(&html);
        // html: 1..7, oe=1, cs=7 -> hajthato, 5 rejtett sor, d=0
        assert!(json.contains("{\"tag\":\"html\",\"attrs\":[],\"text\":\"\",\"from\":1,\"to\":7,\"oe\":1,\"cs\":7,\"d\":0,\"fold\":true,\"hidden\":5,\"closed\":true}"));
        // body: 2..6 -> hajthato, 3 rejtett sor, d=1
        assert!(json.contains("\"tag\":\"body\",\"attrs\":[],\"text\":\"\",\"from\":2,\"to\":6,\"oe\":2,\"cs\":6,\"d\":1,\"fold\":true,\"hidden\":3"));
        // div: 3..5 -> hajthato, 1 rejtett sor, d=2
        assert!(json.contains("\"tag\":\"div\",\"attrs\":[],\"text\":\"\",\"from\":3,\"to\":5,\"oe\":3,\"cs\":5,\"d\":2,\"fold\":true,\"hidden\":1"));
        // p: egy soros -> nem hajthato
        assert!(json.contains("\"tag\":\"p\",\"attrs\":[],\"text\":\"egy sor\",\"from\":4,\"to\":4,\"oe\":4,\"cs\":4,\"d\":3,\"fold\":false,\"hidden\":0"));

        // kapcsolo a nyito soron, a sorszam utan: html = 0, body = 1, div = 2
        let toggle = |id: usize| {
            format!(
                "<span class=\"fold\" data-fold=\"{id}\" role=\"button\">▾</span><span class=\"foldsum\" data-sum=\"{id}\">…</span>"
            )
        };
        assert!(html.contains(&format!("<div class=\"ln\" data-line=\"1\"><span class=\"no\">1</span>{}", toggle(0))));
        assert!(html.contains(&format!("<div class=\"ln\" data-line=\"2\"><span class=\"no\">2</span>{}", toggle(1))));
        assert!(html.contains(&format!("<div class=\"ln\" data-line=\"3\"><span class=\"no\">3</span>{}", toggle(2))));
        // a negyedik soron (a <p>) nincs kapcsolo; a <p> 3. szinten all, ezert 6 szokoz behuzassal
        assert!(html.contains("<div class=\"ln\" data-line=\"4\"><span class=\"no\">4</span>      <span class=\"p\""));
        assert_eq!(html.matches("class=\"fold\"").count(), 3);
    }

    #[test]
    fn script_and_style_content_is_raw_text_not_markup() {
        // a script belsejeben levo "<div>" nem szabad, hogy uj elem legyen (kulonben elcsuszna az elemszamozas)
        let src = "<html>\n<head>\n<script>var a = \"<div>x</div>\"; if (a < b) {}</script>\n<style>.x > .y { color: red }</style>\n</head>\n<body>\n<p>szoveg</p>\n</body>\n</html>";
        let html = format_source(src, "https://js.hu/");
        let json = eldata(&html);
        let tags: Vec<&str> = json
            .split("\"tag\":\"")
            .skip(1)
            .map(|s| s.split('"').next().unwrap())
            .collect();
        assert_eq!(tags, vec!["html", "head", "script", "style", "body", "p"]);
        // a script szovegekent (escape-elve) megjelenik a forrasban is
        assert!(html.contains("var a = &quot;&lt;div&gt;x&lt;/div&gt;&quot;; if (a &lt; b) {}"));
        // a script a <head> kozvetlen gyermeke, zaro taggal zarul (a JSON-ban a < > escape-elve)
        assert!(json.contains(
            "{\"tag\":\"script\",\"attrs\":[],\"text\":\"var a = \\\"\\u003cdiv\\u003ex\\u003c/div\\u003e\\\"; if (a \\u003c b) {}\""
        ));
    }

    #[test]
    fn noscript_iframe_template_xmp_and_plaintext_content_is_raw_text_not_markup() {
        // A bongeszo (script bekapcsolva) az outerHTML-ben szo szerint kiirt
        // noscript/iframe/template/xmp tartalmat nem szamolja elemkent (a noscript
        // belseje nyers szoveg, a template tartalma kulon dokumentumtoredek, az
        // iframe/xmp tartalma szinten nem elem); a forras sem szamolhatja.
        let src = "<html><head><title>x</title></head><body><div><noscript><style>p{display:none}</style><meta http-equiv=\"refresh\" content=\"0;url=/x\"><p>a</p></noscript><iframe><p>tartalek</p></iframe><template><span>sablon</span></template><xmp><b>nyers</b></xmp><p id=\"utolso\">vege</p></div><plaintext><i>mar minden szoveg</i></body></html>";
        let html = format_source(src, "https://n.hu/");
        let json = eldata(&html);
        let tags: Vec<&str> = json
            .split("\"tag\":\"")
            .skip(1)
            .map(|s| s.split('"').next().unwrap())
            .collect();
        assert_eq!(
            tags,
            vec!["html", "head", "title", "body", "div", "noscript", "iframe", "template", "xmp", "p", "plaintext"]
        );
        // az utolso valodi elem a megfelelo sorszamot kapja (nem csuszik el)
        assert!(html.contains("<span class=\"n\" data-el=\"9\">p</span>"));
        // a noscript tartalma latszik a forrasban (escape-elve), a noscript elemhez tartozik
        assert!(html.contains("data-el=\"5\">&lt;style&gt;"));
        // a plaintext utan minden szoveg (a benne levo "</body></html>" is)
        assert!(html.contains("&lt;/body&gt;&lt;/html&gt;"));
    }

    #[test]
    fn select_hook_is_exposed_for_split_view() {
        let html = format_source("<p>x</p>", "");
        assert!(html.contains("window.__mvpSelect=function(idStr){"));
        // a rejtett sorok kibontasa a kijeloles elott (az osszevont zaro sorig is)
        assert!(html.contains("if(ce&&info.from>=ce.oe+1&&info.from<=(mergesClose[c]?ce.cs:ce.cs-1)){setFold(ci,false);}"));
        assert!(html.contains("return select(id,true);"));
        assert!(html.contains("scrollIntoView"));
    }

    #[test]
    fn initial_view_is_compact_and_collapsed_nodes_merge_their_closing_tag() {
        let src = "<html>\n<head>\n<title>Pelda</title>\n<meta charset=\"utf-8\">\n</head>\n<body>\n<div id=\"a\">\n<p>szoveg</p>\n</div>\n<script>var x = 1;</script>\n</body>\n</html>";
        let html = format_source(src, "https://p.hu/");
        // alapallapot: az <html> es a <body> nyitva, minden mas hajtogathato osszehajtva
        assert!(html.contains("if(de.fold&&de.d>=1&&de.tag!=='body'){collapsed[di]=true;hideRange(di,de,true);}"));
        // a zaro tag soranak ellenorzese es a nyito sor vegere tett "…</tag>" (synthetic zaro tag)
        assert!(html.contains("row.appendChild(se);row.appendChild(box);"));
        assert!(html.contains("closeEls[c].style.display=(collapsed[c]&&mergesClose[c])?'':'none';"));
        assert!(html.contains("p1.textContent='</';"));
        assert!(html.contains("p1.setAttribute('data-el',id)"));
        // a zaro sor is elrejtodik, ha a zaro tag osszevonhato a nyito sorral
        assert!(html.contains("var end=mergesClose[id]?info.cs:info.cs-1;"));
        // a "…" jelolo szovege mar csak "…"; a script a betolteskor teszi a nyito
        // sor vegere, a nyito tag utan, a synthetic zaro tag melle
        let row_start = html.find("<div class=\"ln\" data-line=\"2\">").unwrap();
        let row_end = row_start + html[row_start..].find("</div>").unwrap();
        let row = &html[row_start..row_end];
        assert!(row.starts_with("<div class=\"ln\" data-line=\"2\"><span class=\"no\">2</span><span class=\"fold\" data-fold=\"1\" role=\"button\">▾</span><span class=\"foldsum\" data-sum=\"1\">…</span>"));
        assert!(row.contains("data-el=\"1\">head</span>"));
        assert!(!html.contains(" sor</span></span>"));
    }

    #[test]
    fn long_lines_are_wrapped_but_keep_their_line_number() {
        // 250 'x' egy sorban: 3 megjelenitett sor (100 + 100 + 57), mind data-line="1"
        let src = format!("<p>{}</p>\n<div>y</div>", "x".repeat(250));
        let html = format_source(&src, "https://nagy.hu/");
        assert!(html.contains("· 2 sor"));
        assert!(html.contains("<div class=\"ln\" data-line=\"1\">"));
        // a folytato sorok ugyanahhoz a logikai sorhoz tartoznak, sajat sorszam nelkul
        assert_eq!(html.matches("<div class=\"ln cont\" data-line=\"1\">").count(), 2);
        // a kovetkezo logikai sor valtozatlanul a 2. sor
        assert!(html.contains("<div class=\"ln\" data-line=\"2\"><span class=\"no\">2</span>"));

        // a <pre> reszben minden megjelenitett sor legfeljebb WRAP_COLS 'x'-et tartalmaz
        let pre_start = html.find("<pre>").unwrap() + "<pre>".len();
        let pre_end = html.find("</pre>").unwrap();
        let pre = &html[pre_start..pre_end];
        let chunks: Vec<&str> = pre.split("<div class=\"ln").skip(1).collect();
        assert!(chunks.len() >= 4);
        for c in &chunks {
            let xs = c.matches('x').count();
            assert!(xs <= WRAP_COLS, "egy megjelenitett sor tul hosszu: {xs} karakter");
        }
        // a teljes szoveg megmarad
        assert_eq!(pre.matches('x').count(), 250);
        // a folytato sor spanjei is az elemhez (0) tartoznak -> a kijeloles az egesz elemet jeloli
        let cont_row = pre
            .split("<div class=\"ln cont\" data-line=\"1\"><span class=\"no\">↪</span>")
            .nth(1)
            .unwrap();
        assert!(cont_row.starts_with("<span class=\"t\" data-el=\"0\">"));
        // az elemszamozas es a soradatok nem valtoznak
        let json = eldata(&html);
        assert!(json.contains("\"tag\":\"p\""));
        assert!(json.contains("\"from\":1,\"to\":1,\"oe\":1,\"cs\":1,\"d\":0,\"fold\":false,\"hidden\":0,\"closed\":true"));
        assert!(json.contains("\"tag\":\"div\""));
        // a kapcsolok a nyito sor elso megjelenitett sorara kerulnek (nem a folytatasokra)
        let long_src = format!("<html>\n<body>\n<p>{}</p>\n</body>\n</html>", "z".repeat(250));
        let long_html = format_source(&long_src, "https://nagy.hu/");
        assert!(long_html.contains("<div class=\"ln\" data-line=\"1\"><span class=\"no\">1</span><span class=\"fold\" data-fold=\"0\""));
        // html es body is osszehajthato; mindket kapcsolo a nyito sor elso megjelenitett soran
        assert_eq!(long_html.matches("class=\"fold\"").count(), 2);
        // a hosszu <p> folytato sorai ugyanahhoz a (3.) sorhoz tartoznak, a bezaro </p> is ott van
        assert_eq!(long_html.matches("<div class=\"ln cont\" data-line=\"3\">").count(), 2);
        assert!(!long_html.contains("<div class=\"ln cont\" data-line=\"1\">"));
    }

    #[test]
    fn pretty_layout_puts_blocks_on_own_lines_with_indent() {
        // a minimalizalt forras rendezett sorokra esik: minden blokk-tag sajat sorban,
        // a beagyazas szerinti behuzassal; a rovid elemu sorok (title, h1, p inline
        // <a>-val, img) egyben maradnak, es egy soron legfeljebb egy hajtogato kapcsolo van
        let src = "<html><head><title>Pelda</title><meta charset=\"utf-8\"></head><body><h1>Helló</h1><p>Ez egy <a href=\"/x\">link</a> szoveg.</p><img src=\"k.png\"></body></html>";
        let html = format_source(src, "https://p.hu/");
        let pre_start = html.find("<pre>").unwrap() + "<pre>".len();
        let pre_end = html.find("</pre>").unwrap();
        let pre = &html[pre_start..pre_end];
        // soronkent a sorszam (es a hajtogato kapcsolo) utan allo kod szovege
        let mut lines: Vec<String> = Vec::new();
        for r in pre.split("<div class=\"ln").skip(1) {
            if r.starts_with(" cont\"") {
                continue;
            }
            let body = r.splitn(2, "</span>").nth(1).unwrap(); // a .no span utan
            let body = body.split("</div>").next().unwrap();
            // a fold + foldsum spanek eltavolitasa
            let mut b = body.to_string();
            while let Some(i) = b.find("<span class=\"fold\"") {
                let j = b[i..].find("</span>").map(|x| i + x + "</span>".len()).unwrap();
                let j2 = b[j..].find("</span>").map(|x| j + x + "</span>".len()).unwrap_or(j);
                b.replace_range(i..j2, "");
            }
            // a tobbi span tag torlese, az entitasok visszaalakítasa
            let mut text = String::new();
            let mut in_tag = false;
            for c in b.chars() {
                if c == '<' {
                    in_tag = true;
                } else if c == '>' {
                    in_tag = false;
                } else if !in_tag {
                    text.push(c);
                }
            }
            let text = text
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&amp;", "&");
            lines.push(text);
        }
        // a <html> nyitotag elso sora es a tobbi blokk a sajat, behuzott soraban
        assert!(lines[0].starts_with("<html"), "0. sor: {:?}", lines);
        assert_eq!(lines[1], "  <head>");
        assert_eq!(lines[2], "    <title>Pelda</title>");
        assert_eq!(lines[3], "    <meta charset=\"utf-8\">");
        assert_eq!(lines[4], "  </head>");
        assert_eq!(lines[5], "  <body>");
        assert_eq!(lines[6], "    <h1>Helló</h1>");
        assert_eq!(lines[7], "    <p>Ez egy <a href=\"/x\">link</a> szoveg.</p>");
        assert_eq!(lines[8], "    <img src=\"k.png\">");
        assert_eq!(lines[9], "  </body>");
        assert_eq!(lines[10], "</html>");
        assert_eq!(lines.len(), 11, "sorok: {lines:?}");
        // minden sor legfeljebb egy hajtogato kapcsolot tartalmaz
        for chunk in html.split("<div class=\"ln").skip(1) {
            let row = chunk.split("</div>").next().unwrap();
            assert!(row.matches("class=\"fold\"").count() <= 1);
        }
        // html, head, body hajthato; mindharom nyito soran (a fejlec utan) van kapcsolo
        assert_eq!(html.matches("class=\"fold\"").count(), 3);
    }

    #[test]
    fn adjacent_open_close_tags_are_not_foldable() {
        // a nyito es zaro tag kozott nincs teljes sor -> nincs mit elrejteni
        let html = format_source("<div>\n<span></span>\n</div>", "");
        let json = eldata(&html);
        // csak inline tartalom -> az egesz egy sorban marad, egyik elem sem hajthato
        assert!(json.contains("\"tag\":\"div\",\"attrs\":[],\"text\":\"\",\"from\":1,\"to\":1,\"oe\":1,\"cs\":1,\"d\":0,\"fold\":false,\"hidden\":0"));
        assert!(json.contains("\"tag\":\"span\",\"attrs\":[],\"text\":\"\",\"from\":1,\"to\":1,\"oe\":1,\"cs\":1,\"d\":1,\"fold\":false,\"hidden\":0"));
        assert_eq!(html.matches("class=\"fold\"").count(), 0);
    }

    #[test]
    fn search_index_contains_plain_line_text() {
        let src = "<!DOCTYPE html>\n<html lang=\"hu\">\n<body>\n  <p>Helló világ</p>\n  <script>var x = 1; // KÜLÖNLEGES</script>\n</body>\n</html>";
        let html = format_source(src, "https://s.hu/");
        let start = html
            .find("<script id=\"linetext\" type=\"application/json\">")
            .expect("nincs linetext");
        let rest = &html[start + "<script id=\"linetext\" type=\"application/json\">".len()..];
        let end = rest.find("</script>").expect("nincs linetext vege");
        let json = &rest[..end];
        // a nyers "</script>" nem szakithatja el a beagyazott adatot
        assert!(!json.contains("</script>"));
        // a sorok sima szovege a formazott sorokkal azonos szamozassal (a < > & a JSON-ban escape-elve)
        assert!(json.contains("\"\\u003c!DOCTYPE html\\u003e\""));
        assert!(json.contains("\"\\u003cp\\u003eHelló világ\\u003c/p\\u003e\""));
        assert!(json.contains("\"var x = 1; // KÜLÖNLEGES\""));
        // a sorszamok szama egyezik a fejlecben szereplo sorszammal
        let count = json.matches("\",\"").count() + 1;
        assert!(html.contains(&format!("· {count} sor")));
    }

    #[test]
    fn page_has_search_tools_and_clickable_fold_badge() {
        let html = format_source("<html><body><div><p>a</p></div></body></html>", "https://t.hu/");
        // eszkoztar gombok
        assert!(html.contains("data-act=\"exp\">Kibontás</button>"));
        assert!(html.contains("data-act=\"col\">Összehajtás</button>"));
        assert!(html.contains("data-act=\"top\">Eleje</button>"));
        // kereses API
        assert!(html.contains("window.__mvpFind=function(q){"));
        assert!(html.contains("window.__mvpFindStep=function(dir){"));
        assert!(html.contains("window.__mvpFindClose=function(){"));
        assert!(html.contains(".ln.hit.cur{"));
        // az osszefoglalo badge (data-sum) koppintasa is hajtogat
        assert!(html.contains("f.dataset.sum"));
        assert!(html.contains("parseInt(f.dataset.fold||f.dataset.sum,10)"));
    }
}
