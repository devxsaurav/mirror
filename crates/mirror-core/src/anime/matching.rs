use std::collections::HashMap;
use std::sync::OnceLock;

use base64::engine::general_purpose::{STANDARD, STANDARD_NO_PAD};
use base64::Engine;
use regex::Regex;
use serde::de::DeserializeOwned;

use super::types::{is_hls, AnimeError, Media};

fn html_tag_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"<[^>]*>").expect("valid html tag regex"))
}

fn hls_html_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r#"(?i)["'](https?://[^"'\s]+\.m3u8[^"'\s]*)["']"#)
            .expect("valid hls html regex")
    })
}

/// Decodes common HTML entities (named + decimal/hex numeric references).
pub fn unescape_html(input: &str) -> String {
    if !input.contains('&') {
        return input.to_string();
    }
    let mut out = String::with_capacity(input.len());
    let bytes = input.as_bytes();
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'&' {
            if let Some(rel_semi) = input[i..].find(';') {
                let semi = i + rel_semi;
                if rel_semi <= 12 {
                    let entity = &input[i + 1..semi];
                    let decoded = match entity {
                        "amp" => Some("&".to_string()),
                        "lt" => Some("<".to_string()),
                        "gt" => Some(">".to_string()),
                        "quot" => Some("\"".to_string()),
                        "apos" => Some("'".to_string()),
                        "nbsp" => Some(" ".to_string()),
                        "ndash" => Some("\u{2013}".to_string()),
                        "mdash" => Some("\u{2014}".to_string()),
                        "rsquo" => Some("\u{2019}".to_string()),
                        "lsquo" => Some("\u{2018}".to_string()),
                        "rdquo" => Some("\u{201D}".to_string()),
                        "ldquo" => Some("\u{201C}".to_string()),
                        "hellip" => Some("\u{2026}".to_string()),
                        s if s.starts_with("#x") || s.starts_with("#X") => {
                            u32::from_str_radix(&s[2..], 16)
                                .ok()
                                .and_then(char::from_u32)
                                .map(|c| c.to_string())
                        }
                        s if s.starts_with('#') => s[1..]
                            .parse::<u32>()
                            .ok()
                            .and_then(char::from_u32)
                            .map(|c| c.to_string()),
                        _ => None,
                    };
                    if let Some(rep) = decoded {
                        out.push_str(&rep);
                        i = semi + 1;
                        continue;
                    }
                }
            }
        }
        let ch = input[i..].chars().next().unwrap();
        out.push(ch);
        i += ch.len_utf8();
    }
    out
}

/// Strips HTML tags, decodes HTML entities, and trims surrounding whitespace.
pub fn plain(s: &str) -> String {
    let stripped = html_tag_re().replace_all(s, " ");
    unescape_html(&stripped).split_whitespace().collect::<Vec<_>>().join(" ")
}

/// Normalizes a title for strict release matching.
/// Preserves `?` and `!` (including full-width `？` / `！`) so distinct seasons such as
/// `Kaguya-sama?` and `K-On!!` are never conflated while ignoring cosmetic punctuation.
pub fn normalized(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for ch in plain(s).chars() {
        match ch {
            '？' => out.push('?'),
            '！' => out.push('!'),
            '?' | '!' => out.push(ch),
            c if c.is_alphanumeric() => {
                for lc in c.to_lowercase() {
                    out.push(lc);
                }
            }
            _ => {}
        }
    }
    out
}

/// Exact normalized alias match. Intentionally prefers a missed match over playing a sequel,
/// recap, movie, or different season. Never pick the first search result blindly.
pub fn matches_media(media: &Media, names: &[String]) -> bool {
    let media_norms: Vec<String> = media
        .titles()
        .into_iter()
        .map(|t| normalized(&t))
        .filter(|n| !n.is_empty())
        .collect();
    if media_norms.is_empty() {
        return false;
    }
    for name in names {
        let cand = normalized(name);
        if cand.is_empty() {
            continue;
        }
        if media_norms.iter().any(|m| m == &cand) {
            return true;
        }
    }
    false
}

#[derive(Debug, Clone)]
pub struct Candidate {
    pub id: String,
    pub titles: Vec<String>,
}

/// Requires an exact normalized match that resolves to a single unique candidate ID.
pub fn unique_match(media: &Media, candidates: &[Candidate]) -> Result<String, AnimeError> {
    let mut found = String::new();
    for c in candidates {
        if !c.id.is_empty() && matches_media(media, &c.titles) {
            if !found.is_empty() && found != c.id {
                return Err(AnimeError::Unavailable("ambiguous anime match".into()));
            }
            found = c.id.clone();
        }
    }
    if found.is_empty() {
        return Err(AnimeError::Unavailable("no exact anime title match".into()));
    }
    Ok(found)
}

/// Sørensen-Dice character bigram similarity against all canonical titles of a release.
pub fn dice_score(titles: &[String], candidate: &str) -> f64 {
    let b_str = normalized(candidate);
    if b_str.is_empty() {
        return 0.0;
    }
    let b_chars: Vec<char> = b_str.chars().collect();
    let mut best = 0.0_f64;

    for title in titles {
        let a_str = normalized(title);
        if a_str.is_empty() {
            continue;
        }
        if a_str == b_str {
            return 1.0;
        }
        let a_chars: Vec<char> = a_str.chars().collect();
        if a_chars.len() < 2 || b_chars.len() < 2 {
            continue;
        }
        let mut pairs: HashMap<(char, char), usize> = HashMap::new();
        for w in a_chars.windows(2) {
            *pairs.entry((w[0], w[1])).or_insert(0) += 1;
        }
        let mut hits = 0usize;
        for w in b_chars.windows(2) {
            if let Some(count) = pairs.get_mut(&(w[0], w[1])) {
                if *count > 0 {
                    hits += 1;
                    *count -= 1;
                }
            }
        }
        let denom = (a_chars.len() - 1) + (b_chars.len() - 1);
        if denom > 0 {
            let score = (2 * hits) as f64 / (denom as f64);
            if score > best {
                best = score;
            }
        }
    }
    best
}

/// Extracts an HTML attribute value (case-insensitive name, single or double quoted).
pub fn html_attr(tag: &str, name: &str) -> String {
    let pattern = format!(
        r#"(?i)(?:^|\s){}\s*=\s*(?:"([^"]*)"|'([^']*)')"#,
        regex::escape(name)
    );
    let Ok(re) = Regex::new(&pattern) else {
        return String::new();
    };
    let Some(caps) = re.captures(tag) else {
        return String::new();
    };
    let raw = caps
        .get(1)
        .or_else(|| caps.get(2))
        .map(|m| m.as_str())
        .unwrap_or("");
    unescape_html(raw)
}

pub fn capture_first(re: &Regex, body: &str) -> String {
    re.captures(body)
        .and_then(|c| c.get(1))
        .map(|m| m.as_str().to_string())
        .unwrap_or_default()
}

pub fn hls_from_html(page: &str) -> String {
    let cleaned = page.replace(r"\/", "/");
    let raw = capture_first(hls_html_re(), &cleaned);
    unescape_html(&raw)
}

/// Decodes a Laravel-emitted `JSON.parse('...')` string argument safely without executing JS.
pub fn decode_json_argument<T: DeserializeOwned>(
    page: &str,
    prefix_regex: &str,
) -> Result<T, AnimeError> {
    let unescaped = unescape_html(page);
    let pattern = format!(r"(?is){prefix_regex}JSON\.parse\('((?:[^'\\]|\\.)*)'\)");
    let re = Regex::new(&pattern)
        .map_err(|e| AnimeError::Upstream(format!("invalid json arg regex: {e}")))?;
    let raw = capture_first(&re, &unescaped);
    if raw.is_empty() {
        return Err(AnimeError::Unavailable("missing JSON payload".into()));
    }
    let normalized = raw.replace(r"\'", "'").replace('"', r#"\""#);
    let quoted = format!(r#""{normalized}""#);
    let decoded: String = serde_json::from_str(&quoted)
        .map_err(|e| AnimeError::Upstream(format!("json string decode: {e}")))?;
    serde_json::from_str(&decoded)
        .map_err(|e| AnimeError::Upstream(format!("json payload decode: {e}")))
}

/// Extracts a balanced JSON object/array following `prefix_regex` in HTML/script text.
pub fn parse_embedded_object(input: &str, prefix_regex: &str) -> Option<String> {
    let re = Regex::new(prefix_regex).ok()?;
    let mat = re.find(input)?;
    let bytes = input.as_bytes();
    let mut start = mat.end();
    while start < bytes.len() && bytes[start] != b'{' && bytes[start] != b'[' {
        start += 1;
    }
    if start >= bytes.len() {
        return None;
    }
    let open = bytes[start];
    let close = if open == b'[' { b']' } else { b'}' };
    let mut depth = 0i32;
    let mut quote: u8 = 0;
    let mut escaped = false;

    for (idx, &ch) in bytes.iter().enumerate().skip(start) {
        if quote != 0 {
            if escaped {
                escaped = false;
            } else if ch == b'\\' {
                escaped = true;
            } else if ch == quote {
                quote = 0;
            }
            continue;
        }
        if ch == b'"' || ch == b'\'' {
            quote = ch;
        } else if ch == open {
            depth += 1;
        } else if ch == close {
            depth -= 1;
            if depth == 0 {
                let slice = &input[start..=idx];
                let unescaped = slice.replace(r"\u0026", "&").replace(r#"\""#, "\"");
                return Some(unescaped);
            }
        }
    }
    None
}

pub fn base64_decode_loose(raw: &str) -> Result<String, AnimeError> {
    let trimmed = raw.trim();
    let bytes = STANDARD
        .decode(trimmed)
        .or_else(|_| STANDARD_NO_PAD.decode(trimmed))
        .map_err(|e| AnimeError::Upstream(format!("base64 decode: {e}")))?;
    String::from_utf8(bytes).map_err(|e| AnimeError::Upstream(format!("utf8 decode: {e}")))
}

pub fn decode_url_fragment_hls(raw: &str) -> Option<String> {
    let (_, frag) = raw.split_once('#')?;
    let decoded = base64_decode_loose(frag).ok()?;
    if is_hls(&decoded) {
        Some(decoded)
    } else {
        None
    }
}

pub fn meta_content(page: &str, name: &str) -> String {
    static META_RE: OnceLock<Regex> = OnceLock::new();
    let re = META_RE.get_or_init(|| Regex::new(r"(?is)<meta\b[^>]*>").expect("valid meta regex"));
    for mat in re.find_iter(page) {
        let tag = mat.as_str();
        if html_attr(tag, "name").eq_ignore_ascii_case(name) {
            return html_attr(tag, "content");
        }
    }
    String::new()
}

pub fn normalize_search_words(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    let mut prev_space = true;
    for ch in raw.chars() {
        if ch.is_alphanumeric() {
            for lc in ch.to_lowercase() {
                out.push(lc);
            }
            prev_space = false;
        } else if !prev_space {
            out.push(' ');
            prev_space = true;
        }
    }
    out.trim().to_string()
}
