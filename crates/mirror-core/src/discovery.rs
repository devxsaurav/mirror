use std::collections::{HashMap, HashSet};
use std::sync::{Arc, RwLock};
use std::time::Duration;

use chrono::{Datelike, NaiveDate, Utc};
use reqwest::header::{ACCEPT, USER_AGENT};
use serde::{Deserialize, Serialize};
use serde_json::Value;

use crate::db::AppDb;
use crate::recommend::sources::{
    map_to_cinemeta_genre, normalize_title, parse_str_array, CINEMETA_BASE, PUBLIC_UA,
};

mod credits;
pub use credits::CastMember;

/// Canonical Cinemeta movie genres exposed for discovery filters (excludes `"All"` and adult genres).
pub const DISCOVERY_GENRES: &[&str] = &[
    "Action",
    "Adventure",
    "Animation",
    "Biography",
    "Comedy",
    "Crime",
    "Documentary",
    "Drama",
    "Family",
    "Fantasy",
    "History",
    "Horror",
    "Mystery",
    "Romance",
    "Sci-Fi",
    "Thriller",
    "War",
    "Western",
];

const MIN_TOP_RATED_IMDB: f64 = 7.0;
const MAX_DISCOVERY_ITEMS: usize = 60;
const MIN_TRENDING_BEFORE_FALLBACK: usize = 20;
const MIN_TOP_RATED_BEFORE_FALLBACK: usize = 24;
const FULL_FEED_THRESHOLD: usize = 24;
const FALLBACK_SKIP: usize = 48;
const MAX_SEARCH_CANDIDATES: usize = 50;
const MAX_SPARSE_META_FOLLOWUPS: usize = 4;
const MAX_RESPONSE_BYTES: usize = 4 * 1024 * 1024;
const REQUEST_TIMEOUT: Duration = Duration::from_secs(6);

const DISCOVERY_FRESH_TTL_SEC: i64 = 30 * 60;
const DISCOVERY_STALE_TTL_SEC: i64 = 7 * 86_400;
const IMDB_HIT_FRESH_TTL_SEC: i64 = 7 * 86_400;
const IMDB_MISS_FRESH_TTL_SEC: i64 = 6 * 3_600;
const IMDB_STALE_TTL_SEC: i64 = 30 * 86_400;

const MAX_DISCOVERY_MEM_ENTRIES: usize = 64;
const MAX_IMDB_MEM_ENTRIES: usize = 512;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum DiscoveryMode {
    Trending,
    TopRated,
}

impl DiscoveryMode {
    fn cache_tag(self) -> &'static str {
        match self {
            DiscoveryMode::Trending => "trending",
            DiscoveryMode::TopRated => "topRated",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DiscoveryMovie {
    pub imdb_id: String,
    pub title: String,
    pub year: String,
    pub poster: String,
    pub genres: Vec<String>,
    pub imdb_rating: Option<f64>,
    pub overview: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
struct TimedCacheEnvelope<T> {
    fetched_at: i64,
    value: T,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum GenreSelection {
    All,
    Canonical(&'static str),
    Unsupported,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum ImdbTitleKind {
    Movie,
    Series,
}

impl ImdbTitleKind {
    pub fn as_str(self) -> &'static str {
        match self {
            ImdbTitleKind::Movie => "movie",
            ImdbTitleKind::Series => "series",
        }
    }

    pub fn from_str_opt(raw: &str) -> Option<Self> {
        match raw.trim().to_ascii_lowercase().as_str() {
            "movie" => Some(ImdbTitleKind::Movie),
            "series" => Some(ImdbTitleKind::Series),
            _ => None,
        }
    }
}

#[derive(Debug, Clone)]
struct SearchCandidate {
    imdb_id: String,
    imdb_rating: Option<f64>,
    matched_year: bool,
}

#[derive(Debug, Default)]
struct SearchPartition {
    exact_year: Vec<SearchCandidate>,
    missing_year: Vec<SearchCandidate>,
}

#[derive(Debug, Clone, Copy, PartialEq)]
enum MetaVerification {
    NoMatch,
    Matched(Option<f64>),
}

/// Keyless global movie discovery and IMDb rating resolver backed by Cinemeta.
///
/// Uses a dedicated credential-free HTTP client (no NetMirror usertoken, TMDB API key,
/// cookies, or provider headers) and caches results in memory + SQLite with stale-on-failure.
pub struct DiscoveryService {
    http: reqwest::Client,
    db: Arc<AppDb>,
    base_url: String,
    discovery_cache: RwLock<HashMap<String, TimedCacheEnvelope<Vec<DiscoveryMovie>>>>,
    imdb_cache: RwLock<HashMap<String, TimedCacheEnvelope<Option<f64>>>>,
}

impl DiscoveryService {
    pub fn new(db: Arc<AppDb>) -> Self {
        Self::with_base_url(db, CINEMETA_BASE)
    }

    pub fn with_base_url(db: Arc<AppDb>, base_url: impl Into<String>) -> Self {
        let http = reqwest::Client::builder()
            .connect_timeout(Duration::from_secs(5))
            .timeout(Duration::from_secs(8))
            .pool_max_idle_per_host(4)
            .redirect(reqwest::redirect::Policy::limited(3))
            .build()
            .expect("reqwest discovery client");

        Self {
            http,
            db,
            base_url: base_url.into().trim_end_matches('/').to_string(),
            discovery_cache: RwLock::new(HashMap::new()),
            imdb_cache: RwLock::new(HashMap::new()),
        }
    }

    pub fn clear_cache(&self) {
        if let Ok(mut guard) = self.discovery_cache.write() {
            guard.clear();
        }
        if let Ok(mut guard) = self.imdb_cache.write() {
            guard.clear();
        }
    }

    pub async fn get_discovery_movies(
        &self,
        mode: DiscoveryMode,
        genre: Option<&str>,
        force_refresh: bool,
    ) -> Result<Vec<DiscoveryMovie>, String> {
        let now = Utc::now();
        self.get_discovery_movies_at(mode, genre, force_refresh, now.date_naive(), now.timestamp())
            .await
    }

    pub async fn get_movie_imdb_rating(&self, title: &str, year: &str) -> Option<f64> {
        self.get_title_imdb_rating(title, year, ImdbTitleKind::Movie)
            .await
    }

    pub async fn get_title_imdb_rating(
        &self,
        title: &str,
        year: &str,
        kind: ImdbTitleKind,
    ) -> Option<f64> {
        let now = Utc::now();
        self.get_title_imdb_rating_at(title, year, kind, now.date_naive(), now.timestamp())
            .await
    }

    async fn get_discovery_movies_at(
        &self,
        mode: DiscoveryMode,
        genre: Option<&str>,
        force_refresh: bool,
        today: NaiveDate,
        now_ts: i64,
    ) -> Result<Vec<DiscoveryMovie>, String> {
        let selected_genre = match normalize_discovery_genre(genre) {
            GenreSelection::All => None,
            GenreSelection::Canonical(g) => Some(g),
            GenreSelection::Unsupported => return Ok(Vec::new()),
        };

        let cache_key = format!(
            "discovery:v1:{}:{}",
            mode.cache_tag(),
            selected_genre.unwrap_or("all")
        );

        let mut stale_fallback: Option<Vec<DiscoveryMovie>> = None;

        if let Ok(guard) = self.discovery_cache.read() {
            if let Some(env) = guard.get(&cache_key) {
                if !force_refresh && is_fresh(env.fetched_at, now_ts, DISCOVERY_FRESH_TTL_SEC) {
                    return Ok(env.value.clone());
                }
                stale_fallback = Some(env.value.clone());
            }
        }

        if let Ok(Some((raw, _))) = self.db.get_catalog_cache_with_stale(&cache_key) {
            if let Ok(env) = serde_json::from_str::<TimedCacheEnvelope<Vec<DiscoveryMovie>>>(&raw) {
                if !force_refresh && is_fresh(env.fetched_at, now_ts, DISCOVERY_FRESH_TTL_SEC) {
                    self.store_discovery_mem(&cache_key, env.clone(), now_ts);
                    return Ok(env.value);
                }
                if stale_fallback.is_none() {
                    stale_fallback = Some(env.value);
                }
            }
        }

        let fetched = match mode {
            DiscoveryMode::Trending => self.fetch_trending(selected_genre, today).await,
            DiscoveryMode::TopRated => self.fetch_top_rated(selected_genre, today).await,
        };

        match fetched {
            Ok(movies) => {
                let env = TimedCacheEnvelope {
                    fetched_at: now_ts,
                    value: movies.clone(),
                };
                self.store_discovery_mem(&cache_key, env.clone(), now_ts);
                if let Ok(json) = serde_json::to_string(&env) {
                    let _ = self
                        .db
                        .set_catalog_cache(&cache_key, &json, DISCOVERY_STALE_TTL_SEC);
                }
                Ok(movies)
            }
            Err(err) => {
                if let Some(stale) = stale_fallback {
                    return Ok(stale);
                }
                Err(err)
            }
        }
    }

    #[cfg(test)]
    async fn get_movie_imdb_rating_at(
        &self,
        title: &str,
        year: &str,
        today: NaiveDate,
        now_ts: i64,
    ) -> Option<f64> {
        self.get_title_imdb_rating_at(title, year, ImdbTitleKind::Movie, today, now_ts)
            .await
    }

    async fn get_title_imdb_rating_at(
        &self,
        title: &str,
        year: &str,
        kind: ImdbTitleKind,
        today: NaiveDate,
        now_ts: i64,
    ) -> Option<f64> {
        let norm_title = normalize_title(title);
        let target_year = parse_strict_title_year(year, kind)?;
        if norm_title.is_empty() || target_year > today.year() {
            return None;
        }

        let cache_key = imdb_rating_cache_key(kind, &norm_title, target_year);
        let mut stale_fallback: Option<Option<f64>> = None;

        if let Ok(guard) = self.imdb_cache.read() {
            if let Some(env) = guard.get(&cache_key) {
                if is_fresh(env.fetched_at, now_ts, imdb_ttl_for(env.value)) {
                    return env.value;
                }
                stale_fallback = Some(env.value);
            }
        }

        if let Ok(Some((raw, _))) = self.db.get_catalog_cache_with_stale(&cache_key) {
            if let Ok(env) = serde_json::from_str::<TimedCacheEnvelope<Option<f64>>>(&raw) {
                if is_fresh(env.fetched_at, now_ts, imdb_ttl_for(env.value)) {
                    self.store_imdb_mem(&cache_key, env.clone(), now_ts);
                    return env.value;
                }
                if stale_fallback.is_none() {
                    stale_fallback = Some(env.value);
                }
            }
        }

        match self
            .fetch_strict_title_imdb_rating(title.trim(), &norm_title, target_year, kind, today)
            .await
        {
            Ok(resolved) => {
                let env = TimedCacheEnvelope {
                    fetched_at: now_ts,
                    value: resolved,
                };
                self.store_imdb_mem(&cache_key, env.clone(), now_ts);
                if let Ok(json) = serde_json::to_string(&env) {
                    let _ = self
                        .db
                        .set_catalog_cache(&cache_key, &json, IMDB_STALE_TTL_SEC);
                }
                resolved
            }
            Err(_) => stale_fallback.flatten(),
        }
    }

    async fn fetch_trending(
        &self,
        genre: Option<&str>,
        today: NaiveDate,
    ) -> Result<Vec<DiscoveryMovie>, String> {
        let primary_url = build_catalog_url(&self.base_url, "top", genre, 0);
        let (raw_count, mut movies) = self.fetch_catalog_page(&primary_url, genre, today).await?;

        // Bounded second page only when a full Cinemeta page had many unreleased/adult items stripped.
        if raw_count >= FULL_FEED_THRESHOLD && movies.len() < MIN_TRENDING_BEFORE_FALLBACK {
            let fallback_url = build_catalog_url(&self.base_url, "top", genre, FALLBACK_SKIP);
            if let Ok((_, extra)) = self.fetch_catalog_page(&fallback_url, genre, today).await {
                movies.extend(extra);
            }
        }

        let mut deduped = merge_dedup_movies(movies);
        deduped.truncate(MAX_DISCOVERY_ITEMS);
        Ok(deduped)
    }

    async fn fetch_top_rated(
        &self,
        genre: Option<&str>,
        today: NaiveDate,
    ) -> Result<Vec<DiscoveryMovie>, String> {
        let top_url = build_catalog_url(&self.base_url, "top", genre, 0);
        let rated_url = build_catalog_url(&self.base_url, "imdbRating", genre, 0);

        let (top_res, rated_res) = tokio::join!(
            self.fetch_catalog_page(&top_url, genre, today),
            self.fetch_catalog_page(&rated_url, genre, today),
        );

        let mut raw_max = 0usize;
        let mut combined = Vec::new();
        let mut any_ok = false;
        let mut last_err = String::new();

        match top_res {
            Ok((raw_n, items)) => {
                any_ok = true;
                raw_max = raw_max.max(raw_n);
                combined.extend(items);
            }
            Err(e) => last_err = e,
        }
        match rated_res {
            Ok((raw_n, items)) => {
                any_ok = true;
                raw_max = raw_max.max(raw_n);
                combined.extend(items);
            }
            Err(e) => {
                if last_err.is_empty() {
                    last_err = e;
                }
            }
        }

        if !any_ok {
            return Err(last_err);
        }

        let mut merged = merge_dedup_movies(combined);
        let qualified_count = merged
            .iter()
            .filter(|m| m.imdb_rating.is_some_and(|r| r >= MIN_TOP_RATED_IMDB))
            .count();

        if raw_max >= FULL_FEED_THRESHOLD && qualified_count < MIN_TOP_RATED_BEFORE_FALLBACK {
            let extra_url = build_catalog_url(&self.base_url, "imdbRating", genre, FALLBACK_SKIP);
            if let Ok((_, extra)) = self.fetch_catalog_page(&extra_url, genre, today).await {
                merged.extend(extra);
                merged = merge_dedup_movies(merged);
            }
        }

        let mut ranked: Vec<(usize, DiscoveryMovie)> = merged
            .into_iter()
            .enumerate()
            .filter(|(_, m)| m.imdb_rating.is_some_and(|r| r >= MIN_TOP_RATED_IMDB))
            .collect();

        ranked.sort_by(|(idx_a, a), (idx_b, b)| {
            let ra = a.imdb_rating.unwrap_or(0.0);
            let rb = b.imdb_rating.unwrap_or(0.0);
            rb.total_cmp(&ra)
                .then_with(|| idx_a.cmp(idx_b))
                .then_with(|| a.imdb_id.cmp(&b.imdb_id))
        });

        let mut out: Vec<DiscoveryMovie> = ranked.into_iter().map(|(_, m)| m).collect();
        out.truncate(MAX_DISCOVERY_ITEMS);
        Ok(out)
    }

    async fn fetch_catalog_page(
        &self,
        url: &str,
        genre: Option<&str>,
        today: NaiveDate,
    ) -> Result<(usize, Vec<DiscoveryMovie>), String> {
        let val = self.fetch_json_bounded(url).await?;
        let metas = val
            .get("metas")
            .and_then(|m| m.as_array())
            .ok_or_else(|| "Cinemeta catalog missing metas array".to_string())?;
        let raw_count = metas.len();
        let items = metas
            .iter()
            .filter_map(|item| parse_discovery_movie(item, today))
            .filter(|movie| match genre {
                Some(selected) => movie.genres.iter().any(|g| g.eq_ignore_ascii_case(selected)),
                None => true,
            })
            .collect();
        Ok((raw_count, items))
    }

    async fn fetch_strict_title_imdb_rating(
        &self,
        raw_title: &str,
        norm_title: &str,
        target_year: i32,
        kind: ImdbTitleKind,
        today: NaiveDate,
    ) -> Result<Option<f64>, String> {
        let encoded = encode_path_value(raw_title);
        let search_url = format!(
            "{}/catalog/{}/top/search={encoded}.json",
            self.base_url,
            kind.as_str()
        );
        let val = self.fetch_json_bounded(&search_url).await?;
        let metas = val
            .get("metas")
            .and_then(|m| m.as_array())
            .ok_or_else(|| "Cinemeta search missing metas array".to_string())?;

        let partition =
            collect_strict_search_candidates(metas, kind, norm_title, target_year, today);

        if partition.exact_year.len() > 1 {
            return Ok(None);
        }
        if partition.exact_year.is_empty() && partition.missing_year.is_empty() {
            return Ok(None);
        }
        if partition.missing_year.len() > MAX_SPARSE_META_FOLLOWUPS {
            return Ok(None);
        }

        if partition.missing_year.is_empty() {
            let unique = &partition.exact_year[0];
            if let Some(rating) = unique.imdb_rating {
                return Ok(Some(rating));
            }
            return match self
                .fetch_verified_meta_candidate(
                    &unique.imdb_id,
                    kind,
                    norm_title,
                    target_year,
                    today,
                    false,
                )
                .await?
            {
                MetaVerification::Matched(rating) => Ok(rating),
                MetaVerification::NoMatch => Ok(None),
            };
        }

        // Bounded follow-up to `/meta/{kind}/{id}.json` when search results omit year metadata.
        let mut verified_matches: Vec<(&str, Option<f64>, bool)> = Vec::new();
        if let Some(unique) = partition.exact_year.first() {
            verified_matches.push((unique.imdb_id.as_str(), unique.imdb_rating, false));
        }

        for cand in &partition.missing_year {
            if let MetaVerification::Matched(meta_rating) = self
                .fetch_verified_meta_candidate(
                    &cand.imdb_id,
                    kind,
                    norm_title,
                    target_year,
                    today,
                    true,
                )
                .await?
            {
                verified_matches.push((
                    cand.imdb_id.as_str(),
                    meta_rating.or(cand.imdb_rating),
                    true,
                ));
                if verified_matches.len() > 1 {
                    return Ok(None);
                }
            }
        }

        if verified_matches.len() != 1 {
            return Ok(None);
        }

        let (imdb_id, rating, meta_fetched) = verified_matches[0];
        if let Some(score) = rating {
            return Ok(Some(score));
        }
        if meta_fetched {
            return Ok(None);
        }

        match self
            .fetch_verified_meta_candidate(imdb_id, kind, norm_title, target_year, today, false)
            .await?
        {
            MetaVerification::Matched(meta_rating) => Ok(meta_rating),
            MetaVerification::NoMatch => Ok(None),
        }
    }

    async fn fetch_verified_meta_candidate(
        &self,
        imdb_id: &str,
        kind: ImdbTitleKind,
        norm_title: &str,
        target_year: i32,
        today: NaiveDate,
        require_year_in_meta: bool,
    ) -> Result<MetaVerification, String> {
        let encoded_id = encode_path_value(imdb_id);
        let meta_url = format!("{}/meta/{}/{encoded_id}.json", self.base_url, kind.as_str());
        let meta_val = self.fetch_json_bounded(&meta_url).await?;
        let Some(meta) = meta_val.get("meta") else {
            return Ok(MetaVerification::NoMatch);
        };

        let returned_id = meta
            .get("imdb_id")
            .or_else(|| meta.get("id"))
            .and_then(Value::as_str)
            .map(str::trim);
        if !returned_id.is_some_and(|id| id.eq_ignore_ascii_case(imdb_id)) {
            return Ok(MetaVerification::NoMatch);
        }

        Ok(verify_meta_candidate(
            meta,
            kind,
            norm_title,
            target_year,
            today,
            require_year_in_meta,
        ))
    }

    async fn fetch_json_bounded(&self, url: &str) -> Result<Value, String> {
        let mut resp = self
            .http
            .get(url)
            .header(USER_AGENT, if url.starts_with("https://query.wikidata.org/") {
                "Miraal/1.0 (https://github.com/devxsaurav/mirror)"
            } else {
                PUBLIC_UA
            })
            .header(ACCEPT, "application/json")
            .timeout(REQUEST_TIMEOUT)
            .send()
            .await
            .map_err(|e| format!("discovery HTTP error: {e}"))?;

        if !resp.status().is_success() {
            return Err(format!("discovery upstream HTTP {}", resp.status().as_u16()));
        }

        let mut buf = Vec::new();
        while let Some(chunk) = resp
            .chunk()
            .await
            .map_err(|e| format!("discovery body read error: {e}"))?
        {
            if buf.len().saturating_add(chunk.len()) > MAX_RESPONSE_BYTES {
                return Err("discovery upstream response exceeded size limit".to_string());
            }
            buf.extend_from_slice(&chunk);
        }

        serde_json::from_slice(&buf).map_err(|e| format!("discovery JSON decode error: {e}"))
    }

    fn store_discovery_mem(
        &self,
        key: &str,
        env: TimedCacheEnvelope<Vec<DiscoveryMovie>>,
        now_ts: i64,
    ) {
        if let Ok(mut guard) = self.discovery_cache.write() {
            if !guard.contains_key(key) && guard.len() >= MAX_DISCOVERY_MEM_ENTRIES {
                guard.retain(|_, v| is_fresh(v.fetched_at, now_ts, DISCOVERY_FRESH_TTL_SEC));
                if guard.len() >= MAX_DISCOVERY_MEM_ENTRIES {
                    if let Some(oldest) = guard
                        .iter()
                        .min_by_key(|(_, v)| v.fetched_at)
                        .map(|(k, _)| k.clone())
                    {
                        guard.remove(&oldest);
                    }
                }
            }
            guard.insert(key.to_string(), env);
        }
    }

    fn store_imdb_mem(&self, key: &str, env: TimedCacheEnvelope<Option<f64>>, now_ts: i64) {
        if let Ok(mut guard) = self.imdb_cache.write() {
            if !guard.contains_key(key) && guard.len() >= MAX_IMDB_MEM_ENTRIES {
                guard.retain(|_, v| is_fresh(v.fetched_at, now_ts, imdb_ttl_for(v.value)));
                if guard.len() >= MAX_IMDB_MEM_ENTRIES {
                    if let Some(oldest) = guard
                        .iter()
                        .min_by_key(|(_, v)| v.fetched_at)
                        .map(|(k, _)| k.clone())
                    {
                        guard.remove(&oldest);
                    }
                }
            }
            guard.insert(key.to_string(), env);
        }
    }
}

fn is_fresh(fetched_at: i64, now_ts: i64, ttl_sec: i64) -> bool {
    now_ts >= fetched_at && (now_ts - fetched_at) < ttl_sec
}

fn imdb_ttl_for(value: Option<f64>) -> i64 {
    if value.is_some() {
        IMDB_HIT_FRESH_TTL_SEC
    } else {
        IMDB_MISS_FRESH_TTL_SEC
    }
}

fn imdb_rating_cache_key(kind: ImdbTitleKind, norm_title: &str, target_year: i32) -> String {
    format!("imdb_rating:v2:{}:{norm_title}:{target_year}", kind.as_str())
}

fn encode_path_value(raw: &str) -> String {
    url::form_urlencoded::byte_serialize(raw.as_bytes())
        .collect::<String>()
        .replace('+', "%20")
}

fn build_catalog_url(base_url: &str, catalog: &str, genre: Option<&str>, skip: usize) -> String {
    match (genre, skip) {
        (None, 0) => format!("{base_url}/catalog/movie/{catalog}.json"),
        (None, s) => format!("{base_url}/catalog/movie/{catalog}/skip={s}.json"),
        (Some(g), 0) => {
            let encoded = encode_path_value(g);
            format!("{base_url}/catalog/movie/{catalog}/genre={encoded}.json")
        }
        (Some(g), s) => {
            let encoded = encode_path_value(g);
            format!("{base_url}/catalog/movie/{catalog}/genre={encoded}&skip={s}.json")
        }
    }
}

fn normalize_discovery_genre(raw: Option<&str>) -> GenreSelection {
    let Some(raw) = raw else {
        return GenreSelection::All;
    };
    let trimmed = raw.trim();
    if trimmed.is_empty() || trimmed.eq_ignore_ascii_case("all") {
        return GenreSelection::All;
    }
    if is_adult_genre(trimmed) {
        return GenreSelection::Unsupported;
    }
    if let Some(&canonical) = DISCOVERY_GENRES
        .iter()
        .find(|g| g.eq_ignore_ascii_case(trimmed))
    {
        return GenreSelection::Canonical(canonical);
    }
    if let Some(mapped) = map_to_cinemeta_genre(trimmed) {
        if let Some(&canonical) = DISCOVERY_GENRES
            .iter()
            .find(|g| g.eq_ignore_ascii_case(mapped))
        {
            return GenreSelection::Canonical(canonical);
        }
    }
    GenreSelection::Unsupported
}

/// Validates an explicit numeric IMDb rating (`1.0..=10.0`, finite).
pub fn validate_imdb_rating(val: f64) -> Option<f64> {
    if val.is_finite() && (1.0..=10.0).contains(&val) {
        Some(val)
    } else {
        None
    }
}

/// Parses a strictly numeric IMDb rating string (e.g. `"8.4"`, `"7"`, `"10.0"`).
/// Rejects non-numeric strings, exponents, signs, maturity ratings, and out-of-range values.
pub fn parse_imdb_rating_str(raw: &str) -> Option<f64> {
    let s = raw.trim();
    if s.is_empty() {
        return None;
    }
    let mut dot_count = 0usize;
    let mut digit_count = 0usize;
    for b in s.bytes() {
        if b.is_ascii_digit() {
            digit_count += 1;
        } else if b == b'.' {
            dot_count += 1;
            if dot_count > 1 {
                return None;
            }
        } else {
            return None;
        }
    }
    if digit_count == 0 {
        return None;
    }
    s.parse::<f64>().ok().and_then(validate_imdb_rating)
}

/// Extracts and validates an explicit `imdbRating` JSON value (number or numeric string).
pub fn parse_valid_imdb_rating(v: Option<&Value>) -> Option<f64> {
    match v {
        Some(Value::Number(n)) => n.as_f64().and_then(validate_imdb_rating),
        Some(Value::String(s)) => parse_imdb_rating_str(s),
        _ => None,
    }
}

/// Parses an explicit provider IMDb score string such as `"8"`, `"8.4"`, `"8.4/10"`,
/// `"IMDb 8.4 / 10"`, or `"IMDb: 9.5"`. Rejects zero placeholders, maturity labels,
/// percentages, IMDb IDs (`tt...`), non-IMDb prefixes (`"TMDB 7.9"`), and out-of-range values.
pub fn parse_explicit_imdb_rating_text(raw: &str) -> Option<f64> {
    let mut s = raw.trim();
    if s.is_empty() {
        return None;
    }
    if s.is_char_boundary(4) && s[..4].eq_ignore_ascii_case("imdb") {
        let after = &s[4..];
        if after.is_empty()
            || after.starts_with(':')
            || after.starts_with(char::is_whitespace)
        {
            s = after.trim_start();
            if let Some(stripped) = s.strip_prefix(':') {
                s = stripped.trim_start();
            }
        } else {
            return None;
        }
    }
    if let Some((num_part, denom_part)) = s.split_once('/') {
        let denom = denom_part.trim();
        let valid_denom = if denom == "10" {
            true
        } else if let Some(frac) = denom.strip_prefix("10.") {
            !frac.is_empty() && frac.bytes().all(|b| b == b'0')
        } else {
            false
        };
        if !valid_denom {
            return None;
        }
        s = num_part.trim();
    }
    parse_imdb_rating_str(s)
}

fn parse_iso_date(raw: &str) -> Option<NaiveDate> {
    let s = raw.trim();
    if s.len() >= 10 && s.is_char_boundary(10) {
        NaiveDate::parse_from_str(&s[..10], "%Y-%m-%d").ok()
    } else {
        None
    }
}

/// Parses a single unambiguous 4-digit movie release year (`1888..=2100`) from `"YYYY"` or ISO `"YYYY-MM-DD..."`.
pub fn parse_strict_year(raw: &str) -> Option<i32> {
    let s = raw.trim();
    if s.len() == 4 && s.bytes().all(|b| b.is_ascii_digit()) {
        return s
            .parse::<i32>()
            .ok()
            .filter(|y| (1888..=2100).contains(y));
    }
    parse_iso_date(s)
        .map(|d| d.year())
        .filter(|y| (1888..=2100).contains(y))
}

/// Parses a 4-digit premiere/start year (`1888..=2100`) from a series year or range.
///
/// Accepts single years (`"2008"`), ISO dates (`"2008-01-20"`), open-ended ranges
/// (`"2016-"`, `"2016–"`, `"2016 - Present"`), and closed ranges (`"2008-2013"`, `"2008–2013"`)
/// where `end_year >= start_year`. Rejects malformed or inverted ranges.
pub fn parse_series_start_year(raw: &str) -> Option<i32> {
    let s = raw.trim();
    if let Some(y) = parse_strict_year(s) {
        return Some(y);
    }

    let bytes = s.as_bytes();
    if bytes.len() < 4 || !bytes[..4].iter().all(|b| b.is_ascii_digit()) {
        return None;
    }
    let start_year = s[..4]
        .parse::<i32>()
        .ok()
        .filter(|y| (1888..=2100).contains(y))?;

    let rest = s[4..].trim_start();
    let after_dash = rest
        .strip_prefix('-')
        .or_else(|| rest.strip_prefix('\u{2013}'))
        .or_else(|| rest.strip_prefix('\u{2014}'))
        .or_else(|| rest.strip_prefix('\u{2212}'))?
        .trim();

    if after_dash.is_empty()
        || after_dash.eq_ignore_ascii_case("present")
        || after_dash.eq_ignore_ascii_case("ongoing")
        || after_dash.eq_ignore_ascii_case("now")
    {
        return Some(start_year);
    }

    if after_dash.len() == 4 && after_dash.bytes().all(|b| b.is_ascii_digit()) {
        let end_year = after_dash
            .parse::<i32>()
            .ok()
            .filter(|y| (1888..=2100).contains(y))?;
        if end_year >= start_year {
            return Some(start_year);
        }
    }

    None
}

pub fn parse_strict_title_year(raw: &str, kind: ImdbTitleKind) -> Option<i32> {
    match kind {
        ImdbTitleKind::Movie => parse_strict_year(raw),
        ImdbTitleKind::Series => parse_series_start_year(raw),
    }
}

fn extract_release_date(v: &Value) -> Option<NaiveDate> {
    ["released", "releaseDate", "release_date"]
        .iter()
        .find_map(|key| v.get(*key).and_then(|x| x.as_str()).and_then(parse_iso_date))
}

fn extract_strict_title_year(v: &Value, kind: ImdbTitleKind) -> Option<i32> {
    for key in ["year", "releaseInfo", "released", "releaseDate", "release_date"] {
        if let Some(field) = v.get(key) {
            let parsed = match field {
                Value::Number(n) => n
                    .as_i64()
                    .and_then(|y| i32::try_from(y).ok())
                    .filter(|y| (1888..=2100).contains(y)),
                Value::String(s) => parse_strict_title_year(s, kind),
                _ => None,
            };
            if parsed.is_some() {
                return parsed;
            }
        }
    }
    None
}

fn contains_future_year_token(raw: &str, current_year: i32) -> bool {
    let bytes = raw.as_bytes();
    if bytes.len() < 4 {
        return false;
    }
    let mut i = 0;
    while i + 4 <= bytes.len() {
        if bytes[i..i + 4].iter().all(|b| b.is_ascii_digit()) {
            let prev_digit = i > 0 && bytes[i - 1].is_ascii_digit();
            let next_digit = i + 4 < bytes.len() && bytes[i + 4].is_ascii_digit();
            if !prev_digit && !next_digit {
                if let Ok(s) = std::str::from_utf8(&bytes[i..i + 4]) {
                    if let Ok(y) = s.parse::<i32>() {
                        if (1888..=2100).contains(&y) && y > current_year {
                            return true;
                        }
                    }
                }
            }
            i += 4;
        } else {
            i += 1;
        }
    }
    false
}

fn is_adult_genre(raw: &str) -> bool {
    matches!(
        raw.trim().to_ascii_lowercase().as_str(),
        "adult" | "erotica" | "erotic" | "porn" | "pornography" | "xxx" | "hentai" | "nsfw"
    )
}

fn is_adult_certification(raw: &str) -> bool {
    matches!(
        raw.trim().to_ascii_lowercase().as_str(),
        "x" | "xxx" | "nc-17" | "nc17" | "adult" | "18+ adult" | "unrated adult"
    )
}

fn is_truthy_flag(v: Option<&Value>) -> bool {
    match v {
        Some(Value::Bool(b)) => *b,
        Some(Value::Number(n)) => n.as_i64() == Some(1),
        Some(Value::String(s)) => {
            let t = s.trim();
            t.eq_ignore_ascii_case("true") || t == "1"
        }
        _ => false,
    }
}

fn is_adult_item(v: &Value, genres: &[String]) -> bool {
    if is_truthy_flag(v.get("adult")) || is_truthy_flag(v.pointer("/behaviorHints/adult")) {
        return true;
    }
    if genres.iter().any(|g| is_adult_genre(g)) {
        return true;
    }
    ["certification", "rated", "ageRating", "contentRating", "mpaa"]
        .iter()
        .any(|key| {
            v.get(*key)
                .and_then(|x| x.as_str())
                .is_some_and(is_adult_certification)
        })
}

fn is_unreleased_status(raw: &str) -> bool {
    matches!(
        raw.trim().to_ascii_lowercase().as_str(),
        "upcoming"
            | "unreleased"
            | "in production"
            | "post production"
            | "pre-production"
            | "pre production"
            | "planned"
            | "rumored"
            | "announced"
            | "filming"
            | "canceled"
            | "cancelled"
            | "tba"
            | "tbd"
    )
}

fn matches_title_kind(v: &Value, kind: ImdbTitleKind) -> bool {
    match v.get("type").and_then(|x| x.as_str()).map(str::trim) {
        None | Some("") => true,
        Some(t) => t.eq_ignore_ascii_case(kind.as_str()),
    }
}

fn is_explicitly_future_or_unreleased(
    v: &Value,
    kind: ImdbTitleKind,
    parsed_year: Option<i32>,
    release_date: Option<NaiveDate>,
    today: NaiveDate,
) -> bool {
    if v.get("status")
        .and_then(|x| x.as_str())
        .is_some_and(is_unreleased_status)
    {
        return true;
    }
    for key in ["year", "releaseInfo"] {
        if let Some(s) = v.get(key).and_then(|x| x.as_str()) {
            if is_unreleased_status(s) {
                return true;
            }
            let check_tokens = match kind {
                ImdbTitleKind::Movie => true,
                ImdbTitleKind::Series => parse_series_start_year(s).is_none(),
            };
            if check_tokens && contains_future_year_token(s, today.year()) {
                return true;
            }
        }
    }
    if release_date.is_some_and(|rd| rd > today) {
        return true;
    }
    if parsed_year.is_some_and(|y| y > today.year()) {
        return true;
    }
    false
}

fn is_future_or_unreleased_for_discovery(
    v: &Value,
    parsed_year: Option<i32>,
    release_date: Option<NaiveDate>,
    imdb_rating: Option<f64>,
    today: NaiveDate,
) -> bool {
    if is_explicitly_future_or_unreleased(v, ImdbTitleKind::Movie, parsed_year, release_date, today)
    {
        return true;
    }
    match parsed_year {
        Some(y) if y == today.year() => {
            let released_on_or_before_today = release_date.is_some_and(|rd| rd <= today);
            !released_on_or_before_today && imdb_rating.is_none()
        }
        None => !release_date.is_some_and(|rd| rd <= today),
        Some(_) => false,
    }
}

fn dedup_genres(raw: Vec<String>) -> Vec<String> {
    let mut seen = HashSet::new();
    let mut out = Vec::with_capacity(raw.len());
    for g in raw {
        let key = g.to_ascii_lowercase();
        if seen.insert(key) {
            out.push(g);
        }
    }
    out
}

fn valid_imdb_id(id: &str) -> bool {
    id.strip_prefix("tt").is_some_and(|digits| {
        (7..=12).contains(&digits.len()) && digits.bytes().all(|b| b.is_ascii_digit())
    })
}

fn parse_discovery_movie(v: &Value, today: NaiveDate) -> Option<DiscoveryMovie> {
    if !matches_title_kind(v, ImdbTitleKind::Movie) {
        return None;
    }

    let imdb_id = v
        .get("imdb_id")
        .or_else(|| v.get("id"))
        .and_then(|x| x.as_str())
        .unwrap_or("")
        .trim()
        .to_string();
    let title = v
        .get("name")
        .or_else(|| v.get("title"))
        .and_then(|x| x.as_str())
        .unwrap_or("")
        .trim()
        .to_string();
    if !valid_imdb_id(&imdb_id) || title.is_empty() {
        return None;
    }

    let genres = dedup_genres(parse_str_array(v.get("genres").or_else(|| v.get("genre"))));
    if is_adult_item(v, &genres) {
        return None;
    }

    let imdb_rating = parse_valid_imdb_rating(v.get("imdbRating"));
    let parsed_year = extract_strict_title_year(v, ImdbTitleKind::Movie);
    let release_date = extract_release_date(v);

    if is_future_or_unreleased_for_discovery(v, parsed_year, release_date, imdb_rating, today) {
        return None;
    }

    let year = parsed_year
        .or_else(|| release_date.map(|d| d.year()))
        .map(|y| y.to_string())
        .unwrap_or_default();

    let poster = v
        .get("poster")
        .and_then(|x| x.as_str())
        .unwrap_or("")
        .trim()
        .to_string();
    let overview = v
        .get("description")
        .and_then(|x| x.as_str())
        .unwrap_or("")
        .trim()
        .to_string();

    Some(DiscoveryMovie {
        imdb_id,
        title,
        year,
        poster,
        genres,
        imdb_rating,
        overview,
    })
}

fn merge_dedup_movies(items: Vec<DiscoveryMovie>) -> Vec<DiscoveryMovie> {
    let mut out: Vec<DiscoveryMovie> = Vec::with_capacity(items.len());
    let mut seen: HashMap<String, usize> = HashMap::with_capacity(items.len());

    for item in items {
        let key = item.imdb_id.to_ascii_lowercase();
        if let Some(&idx) = seen.get(&key) {
            let existing = &mut out[idx];
            if existing.imdb_rating.is_none() && item.imdb_rating.is_some() {
                existing.imdb_rating = item.imdb_rating;
            }
            if existing.poster.is_empty() && !item.poster.is_empty() {
                existing.poster = item.poster;
            }
            if existing.overview.is_empty() && !item.overview.is_empty() {
                existing.overview = item.overview;
            }
            if existing.genres.is_empty() && !item.genres.is_empty() {
                existing.genres = item.genres;
            }
            if existing.year.is_empty() && !item.year.is_empty() {
                existing.year = item.year;
            }
        } else {
            seen.insert(key, out.len());
            out.push(item);
        }
    }

    out
}

fn collect_strict_search_candidates(
    metas: &[Value],
    kind: ImdbTitleKind,
    norm_title: &str,
    target_year: i32,
    today: NaiveDate,
) -> SearchPartition {
    let mut by_id: HashMap<String, SearchCandidate> = HashMap::new();
    let mut order: Vec<String> = Vec::new();
    let mut rejected_ids: HashSet<String> = HashSet::new();

    for item in metas.iter().take(MAX_SEARCH_CANDIDATES) {
        if !matches_title_kind(item, kind) {
            continue;
        }
        let imdb_id = item
            .get("imdb_id")
            .or_else(|| item.get("id"))
            .and_then(|x| x.as_str())
            .unwrap_or("")
            .trim();
        let title = item
            .get("name")
            .or_else(|| item.get("title"))
            .and_then(|x| x.as_str())
            .unwrap_or("")
            .trim();
        if !valid_imdb_id(imdb_id) || title.is_empty() {
            continue;
        }
        if normalize_title(title) != norm_title {
            continue;
        }

        let key = imdb_id.to_ascii_lowercase();
        let genres = parse_str_array(item.get("genres").or_else(|| item.get("genre")));
        if is_adult_item(item, &genres) {
            rejected_ids.insert(key.clone());
            by_id.remove(&key);
            continue;
        }

        let cand_year = extract_strict_title_year(item, kind);
        let release_date = extract_release_date(item);
        if is_explicitly_future_or_unreleased(item, kind, cand_year, release_date, today) {
            rejected_ids.insert(key.clone());
            by_id.remove(&key);
            continue;
        }

        let matched_year = match cand_year {
            Some(y) if y != target_year => {
                rejected_ids.insert(key.clone());
                by_id.remove(&key);
                continue;
            }
            Some(_) => true,
            None => false,
        };

        if rejected_ids.contains(&key) {
            continue;
        }

        let rating = parse_valid_imdb_rating(item.get("imdbRating"));
        if let Some(existing) = by_id.get_mut(&key) {
            existing.matched_year |= matched_year;
            if existing.imdb_rating.is_none() && rating.is_some() {
                existing.imdb_rating = rating;
            }
        } else {
            order.push(key.clone());
            by_id.insert(
                key,
                SearchCandidate {
                    imdb_id: imdb_id.to_string(),
                    imdb_rating: rating,
                    matched_year,
                },
            );
        }
    }

    let mut partition = SearchPartition::default();
    for key in order {
        if let Some(cand) = by_id.remove(&key) {
            if cand.matched_year {
                partition.exact_year.push(cand);
            } else {
                partition.missing_year.push(cand);
            }
        }
    }
    partition
}

fn verify_meta_candidate(
    meta: &Value,
    kind: ImdbTitleKind,
    norm_title: &str,
    target_year: i32,
    today: NaiveDate,
    require_year_in_meta: bool,
) -> MetaVerification {
    if !matches_title_kind(meta, kind) {
        return MetaVerification::NoMatch;
    }
    let genres = parse_str_array(meta.get("genres").or_else(|| meta.get("genre")));
    if is_adult_item(meta, &genres) {
        return MetaVerification::NoMatch;
    }
    if let Some(title) = meta
        .get("name")
        .or_else(|| meta.get("title"))
        .and_then(|x| x.as_str())
    {
        if !title.trim().is_empty() && normalize_title(title) != norm_title {
            return MetaVerification::NoMatch;
        }
    }
    let meta_year = extract_strict_title_year(meta, kind);
    match meta_year {
        Some(y) if y != target_year => return MetaVerification::NoMatch,
        None if require_year_in_meta => return MetaVerification::NoMatch,
        _ => {}
    }
    let release_date = extract_release_date(meta);
    if is_explicitly_future_or_unreleased(meta, kind, meta_year, release_date, today) {
        return MetaVerification::NoMatch;
    }
    MetaVerification::Matched(parse_valid_imdb_rating(meta.get("imdbRating")))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};

    use axum::http::{HeaderMap, StatusCode, Uri};
    use axum::response::IntoResponse;
    use axum::Router;
    use serde_json::json;

    async fn spawn_mock_cinemeta(router: Router) -> String {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        tokio::spawn(async move {
            let _ = axum::serve(listener, router).await;
        });
        format!("http://127.0.0.1:{port}")
    }

    fn test_today() -> NaiveDate {
        NaiveDate::from_ymd_opt(2026, 6, 15).unwrap()
    }

    #[test]
    fn validates_numeric_imdb_ratings_strictly() {
        assert_eq!(parse_valid_imdb_rating(Some(&json!(8.7))), Some(8.7));
        assert_eq!(parse_valid_imdb_rating(Some(&json!(" 7.0 "))), Some(7.0));
        assert_eq!(parse_valid_imdb_rating(Some(&json!("10"))), Some(10.0));
        assert_eq!(parse_valid_imdb_rating(Some(&json!("1.0"))), Some(1.0));

        // Rejects zero, negative, out-of-range, scientific notation, maturity/other labels.
        assert_eq!(parse_valid_imdb_rating(Some(&json!(0.0))), None);
        assert_eq!(parse_valid_imdb_rating(Some(&json!("0"))), None);
        assert_eq!(parse_valid_imdb_rating(Some(&json!(-2.5))), None);
        assert_eq!(parse_valid_imdb_rating(Some(&json!(10.1))), None);
        assert_eq!(parse_valid_imdb_rating(Some(&json!("1e1"))), None);
        assert_eq!(parse_valid_imdb_rating(Some(&json!("8.4/10"))), None);
        assert_eq!(parse_valid_imdb_rating(Some(&json!("PG-13"))), None);
        assert_eq!(parse_valid_imdb_rating(Some(&json!("N/A"))), None);
        assert_eq!(parse_valid_imdb_rating(Some(&json!(""))), None);
        assert_eq!(parse_valid_imdb_rating(Some(&json!(null))), None);
        assert_eq!(parse_valid_imdb_rating(None), None);
    }

    #[test]
    fn discovery_genres_excludes_all_and_adult() {
        assert!(!DISCOVERY_GENRES.is_empty());
        assert!(!DISCOVERY_GENRES.iter().any(|g| g.eq_ignore_ascii_case("all")));
        assert!(!DISCOVERY_GENRES.iter().any(|g| is_adult_genre(g)));
        assert_eq!(
            normalize_discovery_genre(None),
            GenreSelection::All
        );
        assert_eq!(
            normalize_discovery_genre(Some("All")),
            GenreSelection::All
        );
        assert_eq!(
            normalize_discovery_genre(Some("action")),
            GenreSelection::Canonical("Action")
        );
        assert_eq!(
            normalize_discovery_genre(Some("Adult")),
            GenreSelection::Unsupported
        );
        assert_eq!(
            normalize_discovery_genre(Some("NotAGenre")),
            GenreSelection::Unsupported
        );
    }

    #[test]
    fn hides_future_unreleased_adult_and_non_movie_items() {
        let today = test_today();

        // Future year
        assert!(parse_discovery_movie(
            &json!({"id": "tt1000001", "type": "movie", "name": "Future Film", "year": "2027", "imdbRating": "8.5"}),
            today
        )
        .is_none());

        // Future release date within current year
        assert!(parse_discovery_movie(
            &json!({"id": "tt1000002", "type": "movie", "name": "December Release", "year": "2026", "released": "2026-12-25T00:00:00.000Z", "imdbRating": "8.0"}),
            today
        )
        .is_none());

        // Current year without past release date and without IMDb rating
        assert!(parse_discovery_movie(
            &json!({"id": "tt1000003", "type": "movie", "name": "Unrated 2026", "year": "2026"}),
            today
        )
        .is_none());

        // Current year confirmed released before today
        let released_2026 = parse_discovery_movie(
            &json!({"id": "tt1000004", "type": "movie", "name": "Spring Hit", "year": "2026", "released": "2026-03-10T00:00:00.000Z", "rating": "9.9"}),
            today,
        )
        .expect("released 2026 movie should be included");
        // Must NOT confuse generic `rating` field with `imdbRating`
        assert_eq!(released_2026.imdb_rating, None);

        // Unreleased status
        assert!(parse_discovery_movie(
            &json!({"id": "tt1000005", "type": "movie", "name": "In Prod", "year": "2025", "status": "Post Production", "imdbRating": "7.5"}),
            today
        )
        .is_none());

        // Adult flag / genre / certification
        assert!(parse_discovery_movie(
            &json!({"id": "tt1000006", "type": "movie", "name": "Adult Flag", "year": "2024", "adult": true, "imdbRating": "7.5"}),
            today
        )
        .is_none());
        assert!(parse_discovery_movie(
            &json!({"id": "tt1000007", "type": "movie", "name": "Adult Genre", "year": "2024", "genres": ["Drama", "Adult"], "imdbRating": "7.5"}),
            today
        )
        .is_none());
        assert!(parse_discovery_movie(
            &json!({"id": "tt1000008", "type": "movie", "name": "Adult Cert", "year": "2024", "certification": "NC-17", "imdbRating": "7.5"}),
            today
        )
        .is_none());

        // Series excluded
        assert!(parse_discovery_movie(
            &json!({"id": "tt1000009", "type": "series", "name": "A Show", "year": "2024", "imdbRating": "9.0"}),
            today
        )
        .is_none());
    }

    #[tokio::test]
    async fn trending_uses_top_endpoints_dedups_and_sends_no_credentials() {
        let requests = Arc::new(AtomicUsize::new(0));
        let req_clone = Arc::clone(&requests);

        let router = Router::new().fallback(move |uri: Uri, headers: HeaderMap| {
            let req_clone = Arc::clone(&req_clone);
            async move {
                req_clone.fetch_add(1, Ordering::SeqCst);
                assert!(headers.get("authorization").is_none());
                assert!(headers.get("cookie").is_none());
                assert!(headers.get("usertoken").is_none());
                assert!(headers.get("x-requested-with").is_none());
                assert!(headers.get("ott").is_none());

                match uri.path() {
                    "/catalog/movie/top.json" => (
                        StatusCode::OK,
                        json!({
                            "metas": [
                                {"id": "tt0133093", "type": "movie", "name": "The Matrix", "releaseInfo": "1999", "poster": "https://img/m.jpg", "genres": ["Action", "Sci-Fi"], "imdbRating": "8.7", "description": "Red pill."},
                                {"id": "tt0133093", "type": "movie", "name": "The Matrix", "releaseInfo": "1999", "poster": "https://img/m2.jpg", "genres": ["Action"], "imdbRating": "8.7"},
                                {"id": "tt9999991", "type": "movie", "name": "Future Movie", "year": "2028", "imdbRating": "9.1"},
                                {"id": "tt9999992", "type": "movie", "name": "Adult Movie", "year": "2024", "genres": ["Adult"], "imdbRating": "8.2"},
                                {"id": "tt0000003", "type": "movie", "name": "Pop Low Rated", "year": "2023", "imdbRating": "6.2", "description": "Still trending."}
                            ]
                        })
                        .to_string(),
                    )
                        .into_response(),
                    "/catalog/movie/top/genre=Action.json" => (
                        StatusCode::OK,
                        json!({
                            "metas": [
                                {"id": "tt0000099", "type": "movie", "name": "Off genre", "year": "2001", "genres": ["Drama"], "imdbRating": "9.1"},
                                {"id": "tt0468569", "type": "movie", "name": "The Dark Knight", "year": "2008", "genres": ["Action", "Crime"], "imdbRating": "9.0", "description": "Gotham."}
                            ]
                        })
                        .to_string(),
                    )
                        .into_response(),
                    _ => StatusCode::NOT_FOUND.into_response(),
                }
            }
        });

        let base = spawn_mock_cinemeta(router).await;
        let db = Arc::new(AppDb::open_in_memory().unwrap());
        let svc = DiscoveryService::with_base_url(db, base);

        let all = svc
            .get_discovery_movies_at(DiscoveryMode::Trending, None, false, test_today(), 1_700_000_000)
            .await
            .unwrap();
        assert_eq!(all.len(), 2);
        assert_eq!(all[0].imdb_id, "tt0133093");
        assert_eq!(all[0].imdb_rating, Some(8.7));
        assert_eq!(all[1].imdb_id, "tt0000003");
        assert_eq!(all[1].imdb_rating, Some(6.2));
        assert_eq!(requests.load(Ordering::SeqCst), 1);

        // Fresh TTL cache hit avoids network
        let all_cached = svc
            .get_discovery_movies_at(
                DiscoveryMode::Trending,
                None,
                false,
                test_today(),
                1_700_000_000 + 60,
            )
            .await
            .unwrap();
        assert_eq!(all_cached, all);
        assert_eq!(requests.load(Ordering::SeqCst), 1);

        // Genre endpoint
        let action = svc
            .get_discovery_movies_at(
                DiscoveryMode::Trending,
                Some("Action"),
                false,
                test_today(),
                1_700_000_000,
            )
            .await
            .unwrap();
        assert_eq!(action.len(), 1);
        assert_eq!(action[0].imdb_id, "tt0468569");
        assert_eq!(requests.load(Ordering::SeqCst), 2);

        let refreshed = svc
            .get_discovery_movies_at(DiscoveryMode::Trending, None, true, test_today(), 1_700_000_061)
            .await
            .unwrap();
        assert_eq!(refreshed, all);
        assert_eq!(requests.load(Ordering::SeqCst), 3);
    }

    #[tokio::test]
    async fn top_rated_merges_popular_and_unsorted_imdb_feeds_filters_ge_7_and_sorts_desc() {
        let router = Router::new().fallback(|uri: Uri| async move {
            match uri.path() {
                "/catalog/movie/top.json" => (
                    StatusCode::OK,
                    json!({
                        "metas": [
                            {"id": "tt0000010", "type": "movie", "name": "Popular 7.0", "year": "2024", "imdbRating": "7.0", "description": "Boundary."},
                            {"id": "tt0000011", "type": "movie", "name": "Popular 6.9", "year": "2024", "imdbRating": "6.9"},
                            {"id": "tt0000012", "type": "movie", "name": "Missing Rating In Top", "year": "2022", "description": "Filled from imdbRating feed."}
                        ]
                    })
                    .to_string(),
                )
                    .into_response(),
                "/catalog/movie/imdbRating.json" => (
                    StatusCode::OK,
                    json!({
                        "metas": [
                            {"id": "tt0000013", "type": "movie", "name": "Featured Lower First", "year": "2019", "imdbRating": "7.8"},
                            {"id": "tt0000014", "type": "movie", "name": "Featured Highest Second", "year": "1994", "imdbRating": "9.3"},
                            {"id": "tt0000012", "type": "movie", "name": "Missing Rating In Top", "year": "2022", "imdbRating": "8.4"},
                            {"id": "tt0000015", "type": "movie", "name": "Bad Rating", "year": "2020", "imdbRating": "N/A"}
                        ]
                    })
                    .to_string(),
                )
                    .into_response(),
                _ => StatusCode::NOT_FOUND.into_response(),
            }
        });

        let base = spawn_mock_cinemeta(router).await;
        let db = Arc::new(AppDb::open_in_memory().unwrap());
        let svc = DiscoveryService::with_base_url(db, base);

        let top_rated = svc
            .get_discovery_movies_at(DiscoveryMode::TopRated, None, false, test_today(), 1_700_000_000)
            .await
            .unwrap();

        let ids: Vec<&str> = top_rated.iter().map(|m| m.imdb_id.as_str()).collect();
        assert_eq!(ids, vec!["tt0000014", "tt0000012", "tt0000013", "tt0000010"]);
        assert_eq!(top_rated[0].imdb_rating, Some(9.3));
        assert_eq!(top_rated[1].imdb_rating, Some(8.4));
        assert_eq!(top_rated[1].overview, "Filled from imdbRating feed.");
        assert_eq!(top_rated[2].imdb_rating, Some(7.8));
        assert_eq!(top_rated[3].imdb_rating, Some(7.0));
    }

    #[tokio::test]
    async fn discovery_returns_stale_cache_when_upstream_fails_after_ttl() {
        let fail = Arc::new(AtomicBool::new(false));
        let fail_clone = Arc::clone(&fail);

        let router = Router::new().fallback(move || {
            let fail_clone = Arc::clone(&fail_clone);
            async move {
                if fail_clone.load(Ordering::SeqCst) {
                    return StatusCode::SERVICE_UNAVAILABLE.into_response();
                }
                (
                    StatusCode::OK,
                    json!({
                        "metas": [
                            {"id": "tt1375666", "type": "movie", "name": "Inception", "year": "2010", "imdbRating": "8.8"}
                        ]
                    })
                    .to_string(),
                )
                    .into_response()
            }
        });

        let base = spawn_mock_cinemeta(router).await;
        let db = Arc::new(AppDb::open_in_memory().unwrap());
        let svc = DiscoveryService::with_base_url(Arc::clone(&db), base.clone());

        let initial = svc
            .get_discovery_movies_at(DiscoveryMode::Trending, None, false, test_today(), 1_700_000_000)
            .await
            .unwrap();
        assert_eq!(initial.len(), 1);

        // Expire TTL and fail upstream -> returns stale from memory
        fail.store(true, Ordering::SeqCst);
        let stale_mem = svc
            .get_discovery_movies_at(
                DiscoveryMode::Trending,
                None,
                false,
                test_today(),
                1_700_000_000 + DISCOVERY_FRESH_TTL_SEC + 10,
            )
            .await
            .unwrap();
        assert_eq!(stale_mem, initial);

        // New service instance (cold memory, warm SQLite) -> still returns stale from SQLite
        let svc_restarted = DiscoveryService::with_base_url(db, base);
        let stale_db = svc_restarted
            .get_discovery_movies_at(
                DiscoveryMode::Trending,
                None,
                false,
                test_today(),
                1_700_000_000 + DISCOVERY_FRESH_TTL_SEC + 20,
            )
            .await
            .unwrap();
        assert_eq!(stale_db, initial);
    }

    #[tokio::test]
    async fn movie_imdb_rating_enforces_strict_unique_title_and_year_matching() {
        let requests = Arc::new(AtomicUsize::new(0));
        let fail = Arc::new(AtomicBool::new(false));
        let req_clone = Arc::clone(&requests);
        let fail_clone = Arc::clone(&fail);

        let router = Router::new().fallback(move |uri: Uri| {
            let req_clone = Arc::clone(&req_clone);
            let fail_clone = Arc::clone(&fail_clone);
            async move {
                req_clone.fetch_add(1, Ordering::SeqCst);
                if fail_clone.load(Ordering::SeqCst) {
                    return StatusCode::BAD_GATEWAY.into_response();
                }
                match uri.path() {
                    "/catalog/movie/top/search=Inception.json" => (
                        StatusCode::OK,
                        json!({
                            "metas": [
                                {"id": "tt1375666", "type": "movie", "name": "Inception", "year": "2010", "imdbRating": "8.8"},
                                {"id": "tt1375666", "type": "movie", "name": "Inception", "year": "2010", "imdbRating": "8.8"},
                                {"id": "tt9999111", "type": "series", "name": "Inception", "year": "2010", "imdbRating": "5.0"},
                                {"id": "tt1790736", "type": "movie", "name": "Inception: The Cobol Job", "year": "2010", "imdbRating": "7.8"}
                            ]
                        })
                        .to_string(),
                    )
                        .into_response(),
                    "/catalog/movie/top/search=The%20Gift.json" => (
                        StatusCode::OK,
                        json!({
                            "metas": [
                                {"id": "tt4178092", "type": "movie", "name": "The Gift", "year": "2015", "imdbRating": "7.0"},
                                {"id": "tt4999999", "type": "movie", "name": "The Gift", "year": "2015"}
                            ]
                        })
                        .to_string(),
                    )
                        .into_response(),
                    "/catalog/movie/top/search=Dune.json" => (
                        StatusCode::OK,
                        json!({
                            "metas": [
                                {"id": "tt0087182", "type": "movie", "name": "Dune", "year": "1984", "imdbRating": "6.3"}
                            ]
                        })
                        .to_string(),
                    )
                        .into_response(),
                    "/catalog/movie/top/search=Sparse%20Film.json" => (
                        StatusCode::OK,
                        json!({
                            "metas": [
                                {"id": "tt2222222", "type": "movie", "name": "Sparse Film", "year": "2024"}
                            ]
                        })
                        .to_string(),
                    )
                        .into_response(),
                    "/meta/movie/tt2222222.json" => (
                        StatusCode::OK,
                        json!({
                            "meta": {"id": "tt2222222", "type": "movie", "name": "Sparse Film", "year": "2024", "imdbRating": "7.9"}
                        })
                        .to_string(),
                    )
                        .into_response(),
                    _ => StatusCode::NOT_FOUND.into_response(),
                }
            }
        });

        let base = spawn_mock_cinemeta(router).await;
        let db = Arc::new(AppDb::open_in_memory().unwrap());
        let svc = DiscoveryService::with_base_url(db, base);

        // Missing year makes zero requests and returns None
        assert_eq!(
            svc.get_movie_imdb_rating_at("Inception", "", test_today(), 1_700_000_000)
                .await,
            None
        );
        assert_eq!(requests.load(Ordering::SeqCst), 0);

        // Unique movie match (dedups same imdb_id and ignores series + non-exact title)
        assert_eq!(
            svc.get_movie_imdb_rating_at("  Inception ", "2010", test_today(), 1_700_000_000)
                .await,
            Some(8.8)
        );
        assert_eq!(requests.load(Ordering::SeqCst), 1);

        // Ambiguous (two distinct imdb_ids with same title + year) returns None
        assert_eq!(
            svc.get_movie_imdb_rating_at("The Gift", "2015", test_today(), 1_700_000_000)
                .await,
            None
        );

        // Strict year mismatch (1984 != 2021) returns None
        assert_eq!(
            svc.get_movie_imdb_rating_at("Dune", "2021", test_today(), 1_700_000_000)
                .await,
            None
        );

        // Unique match missing inline imdbRating resolves via bounded single /meta lookup
        assert_eq!(
            svc.get_movie_imdb_rating_at("Sparse Film", "2024", test_today(), 1_700_000_000)
                .await,
            Some(7.9)
        );

        // Stale-on-failure after TTL expires
        fail.store(true, Ordering::SeqCst);
        assert_eq!(
            svc.get_movie_imdb_rating_at(
                "Inception",
                "2010",
                test_today(),
                1_700_000_000 + IMDB_HIT_FRESH_TTL_SEC + 10
            )
            .await,
            Some(8.8)
        );
    }

    #[test]
    fn parses_series_year_ranges_and_explicit_imdb_rating_text_strictly() {
        assert_eq!(parse_series_start_year("2008"), Some(2008));
        assert_eq!(parse_series_start_year("2008-01-20"), Some(2008));
        assert_eq!(parse_series_start_year("2008-2013"), Some(2008));
        assert_eq!(parse_series_start_year("2008\u{2013}2013"), Some(2008));
        assert_eq!(parse_series_start_year("2008 \u{2014} 2013"), Some(2008));
        assert_eq!(parse_series_start_year("2016-"), Some(2016));
        assert_eq!(parse_series_start_year("2016\u{2013}"), Some(2016));
        assert_eq!(parse_series_start_year("2016 - Present"), Some(2016));
        assert_eq!(parse_series_start_year("2016\u{2013}ongoing"), Some(2016));
        assert_eq!(parse_series_start_year("2008-2008"), Some(2008));

        // Rejects inverted ranges, malformed text, and series ranges on movies
        assert_eq!(parse_series_start_year("2013-2008"), None);
        assert_eq!(parse_series_start_year("2008/2013"), None);
        assert_eq!(parse_series_start_year("PG-13"), None);
        assert_eq!(parse_series_start_year(""), None);
        assert_eq!(
            parse_strict_title_year("2008\u{2013}2013", ImdbTitleKind::Movie),
            None
        );
        assert_eq!(
            parse_strict_title_year("2008\u{2013}2013", ImdbTitleKind::Series),
            Some(2008)
        );

        // Explicit provider IMDb text parsing
        assert_eq!(parse_explicit_imdb_rating_text("8"), Some(8.0));
        assert_eq!(parse_explicit_imdb_rating_text("8.4/10"), Some(8.4));
        assert_eq!(parse_explicit_imdb_rating_text("IMDb 8.4 / 10"), Some(8.4));
        assert_eq!(parse_explicit_imdb_rating_text("IMDb: 9.5/10.0"), Some(9.5));
        assert_eq!(parse_explicit_imdb_rating_text("0"), None);
        assert_eq!(parse_explicit_imdb_rating_text("0.0"), None);
        assert_eq!(parse_explicit_imdb_rating_text("PG-13"), None);
        assert_eq!(parse_explicit_imdb_rating_text("U/A 16+"), None);
        assert_eq!(parse_explicit_imdb_rating_text("TV-MA"), None);
        assert_eq!(parse_explicit_imdb_rating_text("95%"), None);
        assert_eq!(parse_explicit_imdb_rating_text("TMDB 7.9"), None);
        assert_eq!(parse_explicit_imdb_rating_text("tt0903747"), None);
        assert_eq!(parse_explicit_imdb_rating_text("\u{2605} 8.7"), None);
    }

    #[tokio::test]
    async fn series_imdb_rating_handles_ranges_sparse_meta_and_separate_type_cache_keys() {
        let requests = Arc::new(AtomicUsize::new(0));
        let req_clone = Arc::clone(&requests);

        let router = Router::new().fallback(move |uri: Uri, headers: HeaderMap| {
            let req_clone = Arc::clone(&req_clone);
            async move {
                req_clone.fetch_add(1, Ordering::SeqCst);
                assert!(headers.get("authorization").is_none());
                assert!(headers.get("cookie").is_none());
                assert!(headers.get("usertoken").is_none());
                assert!(headers.get("x-requested-with").is_none());
                assert!(headers.get("ott").is_none());

                match uri.path() {
                    "/catalog/series/top/search=Breaking%20Bad.json" => (
                        StatusCode::OK,
                        json!({
                            "metas": [
                                {"id": "tt9999001", "type": "movie", "name": "Breaking Bad", "year": "2008", "imdbRating": "4.0"},
                                {"id": "tt0903747", "type": "series", "name": "Breaking Bad", "releaseInfo": "2008\u{2013}2013"}
                            ]
                        })
                        .to_string(),
                    )
                        .into_response(),
                    "/meta/series/tt0903747.json" => (
                        StatusCode::OK,
                        json!({
                            "meta": {
                                "id": "tt0903747",
                                "type": "series",
                                "name": "Breaking Bad",
                                "releaseInfo": "2008\u{2013}2013",
                                "imdbRating": "9.5"
                            }
                        })
                        .to_string(),
                    )
                        .into_response(),
                    "/catalog/series/top/search=Severance.json" => (
                        StatusCode::OK,
                        json!({
                            "metas": [
                                {"id": "tt11280740", "type": "series", "name": "Severance", "releaseInfo": "2022\u{2013}2027", "imdbRating": "8.7"}
                            ]
                        })
                        .to_string(),
                    )
                        .into_response(),
                    "/catalog/movie/top/search=Fargo.json" => (
                        StatusCode::OK,
                        json!({
                            "metas": [
                                {"id": "tt8000001", "type": "movie", "name": "Fargo", "year": "2014", "imdbRating": "6.1"}
                            ]
                        })
                        .to_string(),
                    )
                        .into_response(),
                    "/catalog/series/top/search=Fargo.json" => (
                        StatusCode::OK,
                        json!({
                            "metas": [
                                {"id": "tt2802850", "type": "series", "name": "Fargo", "releaseInfo": "2014\u{2013}", "imdbRating": "8.9"}
                            ]
                        })
                        .to_string(),
                    )
                        .into_response(),
                    _ => StatusCode::NOT_FOUND.into_response(),
                }
            }
        });

        let base = spawn_mock_cinemeta(router).await;
        let db = Arc::new(AppDb::open_in_memory().unwrap());
        let svc = DiscoveryService::with_base_url(db, base);

        // Series range matches start year 2008, ignores movie distractor, follows up /meta/series
        assert_eq!(
            svc.get_title_imdb_rating_at(
                "Breaking Bad",
                "2008\u{2013}2013",
                ImdbTitleKind::Series,
                test_today(),
                1_700_000_000,
            )
            .await,
            Some(9.5)
        );
        assert_eq!(requests.load(Ordering::SeqCst), 2);

        // Re-querying with plain start year "2008" hits the same normalized series cache key
        assert_eq!(
            svc.get_title_imdb_rating_at(
                "Breaking Bad",
                "2008",
                ImdbTitleKind::Series,
                test_today(),
                1_700_000_060,
            )
            .await,
            Some(9.5)
        );
        assert_eq!(requests.load(Ordering::SeqCst), 2);

        // Ongoing series with future end year (2022–2027, today=2026) is allowed
        assert_eq!(
            svc.get_title_imdb_rating_at(
                "Severance",
                "2022\u{2013}2027",
                ImdbTitleKind::Series,
                test_today(),
                1_700_000_000,
            )
            .await,
            Some(8.7)
        );

        // Future start year makes zero requests and returns None
        let before_future = requests.load(Ordering::SeqCst);
        assert_eq!(
            svc.get_title_imdb_rating_at(
                "Future Show",
                "2027\u{2013}2028",
                ImdbTitleKind::Series,
                test_today(),
                1_700_000_000,
            )
            .await,
            None
        );
        assert_eq!(requests.load(Ordering::SeqCst), before_future);

        // Movie and series sharing the same title and start year keep separate cache keys
        assert_eq!(
            svc.get_title_imdb_rating_at(
                "Fargo",
                "2014",
                ImdbTitleKind::Movie,
                test_today(),
                1_700_000_000,
            )
            .await,
            Some(6.1)
        );
        assert_eq!(
            svc.get_title_imdb_rating_at(
                "Fargo",
                "2014\u{2013}",
                ImdbTitleKind::Series,
                test_today(),
                1_700_000_000,
            )
            .await,
            Some(8.9)
        );
        let after_both = requests.load(Ordering::SeqCst);
        // Cached hits stay strictly separated by type
        assert_eq!(
            svc.get_title_imdb_rating_at(
                "Fargo",
                "2014",
                ImdbTitleKind::Movie,
                test_today(),
                1_700_000_060,
            )
            .await,
            Some(6.1)
        );
        assert_eq!(
            svc.get_title_imdb_rating_at(
                "Fargo",
                "2014",
                ImdbTitleKind::Series,
                test_today(),
                1_700_000_060,
            )
            .await,
            Some(8.9)
        );
        assert_eq!(requests.load(Ordering::SeqCst), after_both);
    }

    #[tokio::test]
    async fn sparse_search_missing_year_verifies_via_bounded_meta_followup_and_rejects_ambiguity() {
        let router = Router::new().fallback(|uri: Uri| async move {
            match uri.path() {
                "/catalog/movie/top/search=The%20Matrix.json" => (
                    StatusCode::OK,
                    json!({
                        "metas": [
                            {"id": "tt0133093", "type": "movie", "name": "The Matrix"}
                        ]
                    })
                    .to_string(),
                )
                    .into_response(),
                "/meta/movie/tt0133093.json" => (
                    StatusCode::OK,
                    json!({
                        "meta": {"id": "tt0133093", "type": "movie", "name": "The Matrix", "releaseInfo": "1999", "imdbRating": "8.7"}
                    })
                    .to_string(),
                )
                    .into_response(),
                "/catalog/movie/top/search=Dune.json" => (
                    StatusCode::OK,
                    json!({
                        "metas": [
                            {"id": "tt0087182", "type": "movie", "name": "Dune"},
                            {"id": "tt1160419", "type": "movie", "name": "Dune"}
                        ]
                    })
                    .to_string(),
                )
                    .into_response(),
                "/meta/movie/tt0087182.json" => (
                    StatusCode::OK,
                    json!({
                        "meta": {"id": "tt0087182", "type": "movie", "name": "Dune", "year": "1984", "imdbRating": "6.3"}
                    })
                    .to_string(),
                )
                    .into_response(),
                "/meta/movie/tt1160419.json" => (
                    StatusCode::OK,
                    json!({
                        "meta": {"id": "tt1160419", "type": "movie", "name": "Dune", "year": "2021", "imdbRating": "8.0"}
                    })
                    .to_string(),
                )
                    .into_response(),
                "/catalog/series/top/search=Double.json" => (
                    StatusCode::OK,
                    json!({
                        "metas": [
                            {"id": "tt7000001", "type": "series", "name": "Double"},
                            {"id": "tt7000002", "type": "series", "name": "Double"}
                        ]
                    })
                    .to_string(),
                )
                    .into_response(),
                "/meta/series/tt7000001.json" => (
                    StatusCode::OK,
                    json!({
                        "meta": {"id": "tt7000001", "type": "series", "name": "Double", "releaseInfo": "2020\u{2013}2022", "imdbRating": "7.5"}
                    })
                    .to_string(),
                )
                    .into_response(),
                "/meta/series/tt7000002.json" => (
                    StatusCode::OK,
                    json!({
                        "meta": {"id": "tt7000002", "type": "series", "name": "Double", "releaseInfo": "2020\u{2013}", "imdbRating": "8.1"}
                    })
                    .to_string(),
                )
                    .into_response(),
                _ => StatusCode::NOT_FOUND.into_response(),
            }
        });

        let base = spawn_mock_cinemeta(router).await;
        let db = Arc::new(AppDb::open_in_memory().unwrap());
        let svc = DiscoveryService::with_base_url(db, base);

        assert_eq!(
            svc.get_title_imdb_rating_at(
                "The Matrix",
                "1999",
                ImdbTitleKind::Movie,
                test_today(),
                1_700_000_000,
            )
            .await,
            Some(8.7)
        );
        assert_eq!(
            svc.get_title_imdb_rating_at(
                "Dune",
                "2021",
                ImdbTitleKind::Movie,
                test_today(),
                1_700_000_000,
            )
            .await,
            Some(8.0)
        );
        assert_eq!(
            svc.get_title_imdb_rating_at(
                "Dune",
                "1984",
                ImdbTitleKind::Movie,
                test_today(),
                1_700_000_000,
            )
            .await,
            Some(6.3)
        );
        // Two distinct series matching the same title + start year after meta follow-up -> ambiguous -> None
        assert_eq!(
            svc.get_title_imdb_rating_at(
                "Double",
                "2020",
                ImdbTitleKind::Series,
                test_today(),
                1_700_000_000,
            )
            .await,
            None
        );
    }
}
