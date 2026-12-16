use std::collections::HashSet;
use std::sync::Arc;
use std::time::Duration;

use serde::{Deserialize, Serialize};
use serde_json::Value;

use crate::db::AppDb;

pub(crate) const CINEMETA_BASE: &str = "https://v3-cinemeta.strem.io";
const WIKI_API: &str = "https://en.wikipedia.org/w/api.php";
const WIKIDATA_SPARQL: &str = "https://query.wikidata.org/sparql";
pub(crate) const PUBLIC_UA: &str =
    "MirrorDesktop/0.1 (local media recommender; contact@mirror.local)";

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct CandidateMeta {
    pub imdb_id: String,
    pub kind: String, // "movie" | "series"
    pub title: String,
    pub year: String,
    pub genres: Vec<String>,
    pub cast: Vec<String>,
    pub directors: Vec<String>,
    pub writers: Vec<String>,
    pub country: String,
    pub imdb_rating: f64,
    pub awards_score: f64,
    pub awards_text: String,
    pub description: String,
    pub wiki_plot: String,
    pub wiki_reception: String,
    pub studio: String,
    pub popularity: f64,
    pub poster: String,
    pub runtime: String,
}

pub fn normalize_title(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    let mut last_space = true;
    for ch in raw.chars() {
        if ch.is_alphanumeric() {
            for lc in ch.to_lowercase() {
                out.push(lc);
            }
            last_space = false;
        } else if !last_space {
            out.push(' ');
            last_space = true;
        }
    }
    out.trim().to_string()
}

pub fn parse_year_num(raw: &str) -> Option<i32> {
    let bytes = raw.as_bytes();
    if bytes.len() < 4 {
        return None;
    }
    for i in 0..=bytes.len() - 4 {
        if bytes[i..i + 4].iter().all(|b| b.is_ascii_digit()) {
            if let Ok(y) = std::str::from_utf8(&bytes[i..i + 4])
                .unwrap_or("")
                .parse::<i32>()
            {
                if (1900..=2035).contains(&y) {
                    return Some(y);
                }
            }
        }
    }
    None
}

pub fn parse_awards_score(awards: &str) -> f64 {
    if awards.trim().is_empty() {
        return 0.0;
    }
    let lower = awards.to_lowercase();
    let mut wins = 0.0_f64;
    let mut noms = 0.0_f64;
    let tokens: Vec<&str> = lower.split_whitespace().collect();
    for i in 0..tokens.len() {
        if let Ok(n) = tokens[i]
            .trim_matches(|c: char| !c.is_ascii_digit())
            .parse::<f64>()
        {
            let next = tokens.get(i + 1).copied().unwrap_or("");
            if next.starts_with("win") || next.starts_with("oscar") {
                wins += n;
            } else if next.starts_with("nomination") {
                noms += n;
            }
        }
    }
    let oscar_bonus = if lower.contains("oscar") || lower.contains("academy award") {
        0.25
    } else {
        0.0
    };
    let raw = (wins * 1.5 + noms * 0.45).ln_1p() / 4.8 + oscar_bonus;
    raw.clamp(0.0, 1.0)
}

fn parse_cinemeta_item(v: &Value, default_kind: &str) -> Option<CandidateMeta> {
    let imdb_id = v
        .get("imdb_id")
        .or_else(|| v.get("id"))
        .and_then(|x| x.as_str())
        .unwrap_or("")
        .trim()
        .to_string();
    let title = v
        .get("name")
        .and_then(|x| x.as_str())
        .unwrap_or("")
        .trim()
        .to_string();
    if imdb_id.is_empty() || title.is_empty() {
        return None;
    }

    let kind = match v
        .get("type")
        .and_then(|x| x.as_str())
        .unwrap_or(default_kind)
    {
        "series" => "series".to_string(),
        _ => "movie".to_string(),
    };

    let year = v
        .get("year")
        .or_else(|| v.get("releaseInfo"))
        .and_then(|x| {
            x.as_str()
                .map(String::from)
                .or_else(|| x.as_i64().map(|n| n.to_string()))
        })
        .unwrap_or_default();

    let genres = parse_str_array(v.get("genres").or_else(|| v.get("genre")));
    let cast = parse_str_array(v.get("cast"));
    let directors = parse_str_array(v.get("director"));
    let writers = parse_str_array(v.get("writer"));

    let imdb_rating = v
        .get("imdbRating")
        .and_then(|x| {
            x.as_f64()
                .or_else(|| x.as_str().and_then(|s| s.parse::<f64>().ok()))
        })
        .unwrap_or(0.0);

    let awards_text = v
        .get("awards")
        .and_then(|x| x.as_str())
        .unwrap_or("")
        .to_string();
    let awards_score = parse_awards_score(&awards_text);

    let popularity = v
        .pointer("/popularities/moviedb")
        .and_then(|x| x.as_f64())
        .or_else(|| v.get("popularity").and_then(|x| x.as_f64()))
        .unwrap_or(0.0);

    Some(CandidateMeta {
        imdb_id,
        kind,
        title,
        year,
        genres,
        cast,
        directors,
        writers,
        country: v
            .get("country")
            .and_then(|x| x.as_str())
            .unwrap_or("")
            .to_string(),
        imdb_rating,
        awards_score,
        awards_text,
        description: v
            .get("description")
            .and_then(|x| x.as_str())
            .unwrap_or("")
            .to_string(),
        wiki_plot: String::new(),
        wiki_reception: String::new(),
        studio: String::new(),
        popularity,
        poster: v
            .get("poster")
            .and_then(|x| x.as_str())
            .unwrap_or("")
            .to_string(),
        runtime: v
            .get("runtime")
            .and_then(|x| x.as_str())
            .unwrap_or("")
            .to_string(),
    })
}

pub(crate) fn parse_str_array(v: Option<&Value>) -> Vec<String> {
    match v {
        Some(Value::Array(arr)) => arr
            .iter()
            .filter_map(|item| item.as_str().map(|s| s.trim().to_string()))
            .filter(|s| !s.is_empty())
            .collect(),
        Some(Value::String(s)) => s
            .split(',')
            .map(|p| p.trim().to_string())
            .filter(|p| !p.is_empty())
            .collect(),
        _ => Vec::new(),
    }
}

pub async fn fetch_cinemeta_meta(
    http: &reqwest::Client,
    db: &Arc<AppDb>,
    kind: &str,
    imdb_id: &str,
) -> Option<CandidateMeta> {
    let cm_kind = if kind == "series" { "series" } else { "movie" };
    let cache_key = format!("cm_meta:{cm_kind}:{imdb_id}");
    if let Ok(Some(raw)) = db.get_catalog_cache(&cache_key) {
        if let Ok(parsed) = serde_json::from_str::<CandidateMeta>(&raw) {
            return Some(parsed);
        }
    }

    let url = format!("{CINEMETA_BASE}/meta/{cm_kind}/{imdb_id}.json");
    let resp = http
        .get(&url)
        .timeout(Duration::from_secs(5))
        .send()
        .await
        .ok()?;
    if !resp.status().is_success() {
        return None;
    }
    let val: Value = resp.json().await.ok()?;
    let meta_val = val.get("meta")?;
    let parsed = parse_cinemeta_item(meta_val, cm_kind)?;
    if let Ok(json) = serde_json::to_string(&parsed) {
        let _ = db.set_catalog_cache(&cache_key, &json, 7 * 86_400);
    }
    Some(parsed)
}

pub async fn search_cinemeta_best(
    http: &reqwest::Client,
    db: &Arc<AppDb>,
    title: &str,
    year: &str,
    kind: &str,
) -> Option<CandidateMeta> {
    let cm_kind = if kind == "series" { "series" } else { "movie" };
    let norm = normalize_title(title);
    if norm.is_empty() {
        return None;
    }
    let cache_key = format!("cm_anchor:{cm_kind}:{norm}:{}", year.trim());
    if let Ok(Some(raw)) = db.get_catalog_cache(&cache_key) {
        if let Ok(parsed) = serde_json::from_str::<CandidateMeta>(&raw) {
            return Some(parsed);
        }
    }

    let encoded: String = url::form_urlencoded::byte_serialize(title.trim().as_bytes()).collect();
    let url = format!("{CINEMETA_BASE}/catalog/{cm_kind}/top/search={encoded}.json");
    let resp = http
        .get(&url)
        .timeout(Duration::from_secs(5))
        .send()
        .await
        .ok()?;
    if !resp.status().is_success() {
        return None;
    }
    let val: Value = resp.json().await.ok()?;
    let metas = val.get("metas")?.as_array()?;
    let target_year = parse_year_num(year);

    let mut best_id: Option<String> = None;
    let mut best_score = f64::NEG_INFINITY;

    for (idx, item) in metas.iter().take(15).enumerate() {
        let Some(cand) = parse_cinemeta_item(item, cm_kind) else {
            continue;
        };
        let c_norm = normalize_title(&cand.title);
        let mut s = 0.0;
        if c_norm == norm {
            s += 10.0;
        } else if c_norm.starts_with(&norm) || norm.starts_with(&c_norm) {
            s += 5.5;
        } else {
            let t_words: HashSet<&str> = norm.split_whitespace().collect();
            let c_words: HashSet<&str> = c_norm.split_whitespace().collect();
            let overlap = t_words.intersection(&c_words).count() as f64;
            let union = t_words.union(&c_words).count().max(1) as f64;
            s += (overlap / union) * 6.0;
        }

        if let (Some(ty), Some(cy)) = (target_year, parse_year_num(&cand.year)) {
            let diff = (ty - cy).abs();
            if diff == 0 {
                s += 6.0;
            } else if diff == 1 {
                // Festival vs theatrical release year (e.g., Talk to Me 2022/2023)
                s += 4.2;
            } else if diff == 2 {
                s += 1.0;
            } else {
                s -= (diff.min(20) as f64) * 0.45;
            }
        }
        s -= (idx as f64) * 0.15;

        if s > best_score {
            best_score = s;
            best_id = Some(cand.imdb_id);
        }
    }

    let imdb_id = best_id?;
    let full = fetch_cinemeta_meta(http, db, cm_kind, &imdb_id).await?;
    if let Ok(json) = serde_json::to_string(&full) {
        let _ = db.set_catalog_cache(&cache_key, &json, 7 * 86_400);
    }
    Some(full)
}

pub fn map_to_cinemeta_genre(raw: &str) -> Option<&'static str> {
    let l = raw.to_lowercase();
    if l.contains("horror") {
        Some("Horror")
    } else if l.contains("thriller") || l.contains("suspense") {
        Some("Thriller")
    } else if l.contains("sci-fi") || l.contains("science fiction") || l.contains("scifi") {
        Some("Sci-Fi")
    } else if l.contains("action") {
        Some("Action")
    } else if l.contains("adventure") {
        Some("Adventure")
    } else if l.contains("comedy") {
        Some("Comedy")
    } else if l.contains("crime") {
        Some("Crime")
    } else if l.contains("mystery") {
        Some("Mystery")
    } else if l.contains("drama") {
        Some("Drama")
    } else if l.contains("romance") {
        Some("Romance")
    } else if l.contains("fantasy") {
        Some("Fantasy")
    } else if l.contains("animation") || l.contains("anime") {
        Some("Animation")
    } else if l.contains("documentary") {
        Some("Documentary")
    } else if l.contains("family") {
        Some("Family")
    } else if l.contains("biography") || l.contains("biopic") {
        Some("Biography")
    } else if l.contains("history") {
        Some("History")
    } else if l.contains("war") {
        Some("War")
    } else if l.contains("western") {
        Some("Western")
    } else {
        None
    }
}

pub async fn fetch_cinemeta_genre_catalog(
    http: &reqwest::Client,
    db: &Arc<AppDb>,
    kind: &str,
    catalog: &str, // "top" | "imdbRating"
    genre: &str,
    skip: usize,
) -> Vec<CandidateMeta> {
    let cm_kind = if kind == "series" { "series" } else { "movie" };
    let cache_key = format!("cm_cat_v2:{cm_kind}:{catalog}:{genre}:{skip}");
    if let Ok(Some(raw)) = db.get_catalog_cache(&cache_key) {
        if let Ok(parsed) = serde_json::from_str::<Vec<CandidateMeta>>(&raw) {
            return parsed;
        }
    }

    let encoded_genre: String = url::form_urlencoded::byte_serialize(genre.as_bytes()).collect();
    let url = if skip > 0 {
        format!(
            "{CINEMETA_BASE}/catalog/{cm_kind}/{catalog}/genre={encoded_genre}&skip={skip}.json"
        )
    } else {
        format!("{CINEMETA_BASE}/catalog/{cm_kind}/{catalog}/genre={encoded_genre}.json")
    };
    let resp = match http.get(&url).timeout(Duration::from_secs(5)).send().await {
        Ok(r) if r.status().is_success() => r,
        _ => return Vec::new(),
    };
    let val: Value = match resp.json().await {
        Ok(v) => v,
        Err(_) => return Vec::new(),
    };
    let current_year = chrono::Utc::now()
        .format("%Y")
        .to_string()
        .parse::<i32>()
        .unwrap_or(2026);
    let items: Vec<CandidateMeta> = val
        .get("metas")
        .and_then(|m| m.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|v| parse_cinemeta_item(v, cm_kind))
                // Skip unreleased/future titles with no IMDb rating yet
                .filter(|m| match parse_year_num(&m.year) {
                    Some(y) if y > current_year => false,
                    Some(y) if y == current_year && m.imdb_rating <= 0.0 => false,
                    _ => true,
                })
                .collect()
        })
        .unwrap_or_default();

    if !items.is_empty() {
        if let Ok(json) = serde_json::to_string(&items) {
            let _ = db.set_catalog_cache(&cache_key, &json, 86_400);
        }
    }
    items
}

/// Fetches multiple pages of a Cinemeta genre catalog concurrently (top + imdbRating, skip 0/48/96)
/// so we get real released hits & classics instead of only unreleased hype titles.
pub async fn fetch_cinemeta_genre_deep(
    http: &reqwest::Client,
    db: &Arc<AppDb>,
    kind: &str,
    genre: &str,
) -> Vec<CandidateMeta> {
    let (t0, t48, t96, r48, r96) = tokio::join!(
        fetch_cinemeta_genre_catalog(http, db, kind, "top", genre, 0),
        fetch_cinemeta_genre_catalog(http, db, kind, "top", genre, 48),
        fetch_cinemeta_genre_catalog(http, db, kind, "top", genre, 96),
        fetch_cinemeta_genre_catalog(http, db, kind, "imdbRating", genre, 48),
        fetch_cinemeta_genre_catalog(http, db, kind, "imdbRating", genre, 96),
    );
    let mut out = Vec::with_capacity(t0.len() + t48.len() + t96.len() + r48.len() + r96.len());
    out.extend(t0);
    out.extend(t48);
    out.extend(t96);
    out.extend(r48);
    out.extend(r96);
    out
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
struct WikiExtractCache {
    plot: String,
    reception: String,
}

/// Keyless single-round-trip Wikipedia extract fetcher for Plot + Critical Response/Reception text.
pub async fn fetch_wikipedia_sections(
    http: &reqwest::Client,
    db: &Arc<AppDb>,
    title: &str,
    year: &str,
    kind: &str,
) -> (String, String) {
    let norm = normalize_title(title);
    if norm.is_empty() {
        return (String::new(), String::new());
    }
    let cache_key = format!("wiki_sec:{kind}:{norm}:{}", year.trim());
    if let Ok(Some(raw)) = db.get_catalog_cache(&cache_key) {
        if let Ok(cached) = serde_json::from_str::<WikiExtractCache>(&raw) {
            return (cached.plot, cached.reception);
        }
    }

    let media_hint = if kind == "series" {
        "TV series"
    } else {
        "film"
    };
    let search_q = if !year.trim().is_empty() {
        format!("{} {} {}", title.trim(), year.trim(), media_hint)
    } else {
        format!("{} {}", title.trim(), media_hint)
    };

    // Single HTTP round-trip combining search + plain-text extracts via generator=search
    let resp = http
        .get(WIKI_API)
        .header(reqwest::header::USER_AGENT, PUBLIC_UA)
        .query(&[
            ("action", "query"),
            ("generator", "search"),
            ("gsrsearch", search_q.as_str()),
            ("gsrlimit", "3"),
            ("prop", "extracts"),
            ("explaintext", "1"),
            ("exlimit", "3"),
            ("format", "json"),
        ])
        .timeout(Duration::from_millis(3500))
        .send()
        .await;

    let extract = match resp {
        Ok(r) if r.status().is_success() => r
            .json::<Value>()
            .await
            .ok()
            .and_then(|v| {
                let pages = v.pointer("/query/pages")?.as_object()?;
                let mut candidates: Vec<(i64, &str, &str)> = pages
                    .values()
                    .filter_map(|p| {
                        let t = p.get("title")?.as_str()?;
                        let ex = p.get("extract").and_then(|e| e.as_str()).unwrap_or("");
                        let idx = p.get("index").and_then(|i| i.as_i64()).unwrap_or(99);
                        Some((idx, t, ex))
                    })
                    .collect();
                candidates.sort_by_key(|(idx, _, _)| *idx);
                candidates
                    .iter()
                    .find(|(_, t, _)| normalize_title(t).contains(&norm))
                    .or_else(|| candidates.first())
                    .map(|(_, _, ex)| (*ex).to_string())
            })
            .unwrap_or_default(),
        _ => String::new(),
    };

    let (plot, reception) = split_wikipedia_extract(&extract);
    let entry = WikiExtractCache {
        plot: plot.clone(),
        reception: reception.clone(),
    };
    if let Ok(json) = serde_json::to_string(&entry) {
        let ttl = if plot.is_empty() && reception.is_empty() {
            3 * 86_400
        } else {
            30 * 86_400
        };
        let _ = db.set_catalog_cache(&cache_key, &json, ttl);
    }
    (plot, reception)
}

pub fn split_wikipedia_extract(extract: &str) -> (String, String) {
    if extract.trim().is_empty() {
        return (String::new(), String::new());
    }
    let mut intro = String::new();
    let mut plot = String::new();
    let mut reception = String::new();
    let mut current = "intro";

    for line in extract.lines() {
        let trimmed = line.trim();
        if trimmed.starts_with("==") && trimmed.ends_with("==") {
            let heading = trimmed.trim_matches('=').trim().to_lowercase();
            if heading.contains("plot")
                || heading.contains("premise")
                || heading.contains("synopsis")
            {
                current = "plot";
            } else if heading.contains("reception") || heading.contains("critical") {
                current = "reception";
            } else {
                current = "other";
            }
            continue;
        }
        if trimmed.is_empty() {
            continue;
        }
        match current {
            "intro" if intro.len() < 900 => {
                if !intro.is_empty() {
                    intro.push(' ');
                }
                intro.push_str(trimmed);
            }
            "plot" if plot.len() < 1600 => {
                if !plot.is_empty() {
                    plot.push(' ');
                }
                plot.push_str(trimmed);
            }
            "reception" if reception.len() < 1600 => {
                if !reception.is_empty() {
                    reception.push(' ');
                }
                reception.push_str(trimmed);
            }
            _ => {}
        }
    }

    let final_plot = if plot.is_empty() {
        intro.clone()
    } else {
        format!("{intro} {plot}")
    };
    (
        truncate_chars(&final_plot, 1800),
        truncate_chars(&reception, 1600),
    )
}

fn truncate_chars(s: &str, max_chars: usize) -> String {
    if s.chars().count() <= max_chars {
        return s.to_string();
    }
    s.chars().take(max_chars).collect()
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
pub struct WikidataNeighbors {
    pub studio: String,
    pub neighbor_imdb_ids: Vec<String>,
}

/// Best-effort keyless Wikidata 1-hop graph query (same director, studio, or cast).
pub async fn fetch_wikidata_neighbors(
    http: &reqwest::Client,
    db: &Arc<AppDb>,
    imdb_id: &str,
) -> WikidataNeighbors {
    if imdb_id.trim().is_empty() {
        return WikidataNeighbors::default();
    }
    let cache_key = format!("wd_nbr:{imdb_id}");
    if let Ok(Some(raw)) = db.get_catalog_cache(&cache_key) {
        if let Ok(parsed) = serde_json::from_str::<WikidataNeighbors>(&raw) {
            return parsed;
        }
    }

    let safe_id: String = imdb_id
        .chars()
        .filter(|c| c.is_ascii_alphanumeric())
        .collect();
    if safe_id.is_empty() {
        return WikidataNeighbors::default();
    }

    let sparql = format!(
        r#"
        SELECT DISTINCT ?otherImdb ?studioLabel ?sitelinks WHERE {{
          ?item wdt:P345 "{safe_id}".
          OPTIONAL {{
            ?item wdt:P272 ?studio.
            ?studio rdfs:label ?studioLabel.
            FILTER(LANG(?studioLabel) = "en")
          }}
          {{
            ?item wdt:P57 ?dir.
            ?other wdt:P57 ?dir.
          }} UNION {{
            ?item wdt:P272 ?prod.
            ?other wdt:P272 ?prod.
          }} UNION {{
            ?item wdt:P161 ?actor.
            ?other wdt:P161 ?actor.
          }}
          ?other wdt:P345 ?otherImdb.
          FILTER(?other != ?item)
          ?other wikibase:sitelinks ?sitelinks.
        }}
        ORDER BY DESC(?sitelinks)
        LIMIT 24
        "#
    );

    let resp = http
        .get(WIKIDATA_SPARQL)
        .header(reqwest::header::USER_AGENT, PUBLIC_UA)
        .header(reqwest::header::ACCEPT, "application/sparql-results+json")
        .query(&[("query", sparql.as_str())])
        .timeout(Duration::from_millis(2500))
        .send()
        .await;

    let mut result = WikidataNeighbors::default();
    if let Ok(r) = resp {
        if r.status().is_success() {
            if let Ok(val) = r.json::<Value>().await {
                if let Some(bindings) = val.pointer("/results/bindings").and_then(|v| v.as_array())
                {
                    let mut seen = HashSet::new();
                    for row in bindings {
                        if result.studio.is_empty() {
                            if let Some(st) =
                                row.pointer("/studioLabel/value").and_then(|v| v.as_str())
                            {
                                result.studio = st.to_string();
                            }
                        }
                        if let Some(id) = row.pointer("/otherImdb/value").and_then(|v| v.as_str()) {
                            if id.starts_with("tt") && id != safe_id && seen.insert(id.to_string())
                            {
                                result.neighbor_imdb_ids.push(id.to_string());
                            }
                        }
                    }
                }
            }
        }
    }

    if let Ok(json) = serde_json::to_string(&result) {
        let _ = db.set_catalog_cache(&cache_key, &json, 7 * 86_400);
    }
    result
}
