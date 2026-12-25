use std::collections::{HashMap, HashSet};
use std::future::Future;
use std::pin::Pin;
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, Instant};

use base64::engine::general_purpose::{STANDARD, STANDARD_NO_PAD};
use base64::Engine;
use regex::Regex;
use reqwest::header::{HeaderMap, HeaderName, HeaderValue, ACCEPT, USER_AGENT};
use reqwest::{Client, Method};
use serde::de::DeserializeOwned;
use serde::Deserialize;
use url::Url;

use super::http::{
    get_json, get_with_cookies, post_form, post_json, read_bounded_body, request_bytes,
    request_bytes_timeout, USER_AGENT_STR,
};
use super::matching::{
    base64_decode_loose, capture_first, decode_json_argument, decode_url_fragment_hls, dice_score,
    hls_from_html, html_attr, matches_media, meta_content, normalize_search_words, normalized,
    parse_embedded_object, plain, unique_match, Candidate,
};
use super::skip::{json_skip_number, SkipFields};
use super::types::{
    absolute_url, audio_from_name, deserialize_null_default, endpoint, is_hls, is_mp4, language_code, origin_with_slash,
    stream_mime, subtitle_mime, subtitle_mime_from_url, valid_url, AnimeError, AnimeStream,
    AnimeSubtitle, AudioEdition, Media, SkipRanges, SkipSegment, StreamVariant, WireId, MIME_HLS, MIME_MP4,
};

pub type BoxFuture<'a, T> = Pin<Box<dyn Future<Output = T> + Send + 'a>>;

/// Stream provider adapter resolving a canonical AniList release, 1-based episode, and audio edition.
/// Adapters must reject ambiguous title matches and HTML/embed-only responses.
pub trait AnimeProvider: Send + Sync {
    fn name(&self) -> &str;
    fn label(&self) -> &str;
    fn supports_sub(&self) -> bool {
        true
    }
    fn supports_dub(&self) -> bool {
        true
    }
    fn is_configured(&self) -> bool {
        true
    }
    fn resolve<'a>(
        &'a self,
        media: &'a Media,
        episode: i32,
        audio: AudioEdition,
    ) -> BoxFuture<'a, Result<AnimeStream, AnimeError>>;

    /// Every distinct stream the source offers, for downloads that can afford to compare.
    fn candidates<'a>(
        &'a self,
        media: &'a Media,
        episode: i32,
        audio: AudioEdition,
    ) -> BoxFuture<'a, Result<Vec<AnimeStream>, AnimeError>> {
        Box::pin(async move { Ok(vec![self.resolve(media, episode, audio).await?]) })
    }

    fn fetch_episode_skips<'a>(
        &'a self,
        _mal_id: i32,
        _episode: i32,
    ) -> BoxFuture<'a, SkipRanges> {
        Box::pin(async { SkipRanges::default() })
    }
}

#[derive(Debug, Clone, Default, Deserialize)]
pub struct ApiSubtitle {
    #[serde(default, deserialize_with = "deserialize_null_default")]
    pub url: String,
    #[serde(default, deserialize_with = "deserialize_null_default")]
    pub src: String,
    #[serde(default, deserialize_with = "deserialize_null_default")]
    pub file: String,
    #[serde(default, deserialize_with = "deserialize_null_default")]
    pub label: String,
    #[serde(default, deserialize_with = "deserialize_null_default")]
    pub language: String,
    #[serde(default, deserialize_with = "deserialize_null_default")]
    pub lang: String,
    #[serde(default, deserialize_with = "deserialize_null_default")]
    pub srclang: String,
    #[serde(default, deserialize_with = "deserialize_null_default")]
    pub format: String,
    #[serde(default, deserialize_with = "deserialize_null_default")]
    pub default: bool,
}

pub fn convert_api_subtitles(input: Vec<ApiSubtitle>) -> Vec<AnimeSubtitle> {
    let mut out = Vec::new();
    for s in input {
        let u = if !s.url.is_empty() {
            s.url
        } else if !s.src.is_empty() {
            s.src
        } else {
            s.file
        };
        if !valid_url(&u) {
            continue;
        }
        let lang = if !s.language.is_empty() {
            s.language
        } else if !s.srclang.is_empty() {
            s.srclang
        } else {
            s.lang
        };
        let mime = if !s.format.is_empty() {
            subtitle_mime(&s.format)
        } else {
            subtitle_mime_from_url(&u)
        };
        out.push(AnimeSubtitle {
            url: u,
            label: s.label,
            language: lang,
            mime_type: mime.to_string(),
            default: s.default,
        });
    }
    out
}

fn build_url(base: &str, segments: &[&str], query: &[(&str, &str)]) -> Result<String, AnimeError> {
    let mut u = Url::parse(base.trim_end_matches('/'))
        .map_err(|e| AnimeError::Upstream(format!("invalid provider base URL: {e}")))?;
    {
        let Ok(mut path) = u.path_segments_mut() else {
            return Err(AnimeError::Upstream("provider URL cannot be a base".into()));
        };
        path.pop_if_empty();
        for seg in segments {
            let trimmed = seg.trim_matches('/');
            if !trimmed.is_empty() {
                path.push(trimmed);
            }
        }
    }
    if !query.is_empty() {
        let mut qp = u.query_pairs_mut();
        for (k, v) in query {
            qp.append_pair(k, v);
        }
    }
    Ok(u.to_string())
}

fn build_endpoint_query(base: &str, path: &str, query: &[(&str, &str)]) -> Result<String, AnimeError> {
    let mut u = Url::parse(&endpoint(base, path))
        .map_err(|e| AnimeError::Upstream(format!("invalid provider URL: {e}")))?;
    if !query.is_empty() {
        let mut qp = u.query_pairs_mut();
        for (k, v) in query {
            qp.append_pair(k, v);
        }
    }
    Ok(u.to_string())
}

fn headers_with_referer(referer: &str) -> HashMap<String, String> {
    let mut h = HashMap::new();
    if !referer.is_empty() {
        h.insert("Referer".to_string(), referer.to_string());
    }
    h
}

fn re_anchor_block() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?is)<a\b[^>]*>.*?</a>").expect("valid anchor regex"))
}

fn re_anchor_open() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?is)<a\b[^>]*>").expect("valid anchor open regex"))
}

fn re_h3() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?is)<h3[^>]*>(.*?)</h3>").expect("valid h3 regex"))
}

fn re_h2() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?is)<h2[^>]*>(.*?)</h2>").expect("valid h2 regex"))
}

fn re_strong() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?is)<strong[^>]*>(.*?)</strong>").expect("valid strong regex"))
}

fn re_watch_slug() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"/watch/([^/?#]+)").expect("valid watch slug regex"))
}

fn re_series_slug() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"/series/([^/?#]+)").expect("valid series slug regex"))
}

fn re_trailing_digits() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"-(\d+)$").expect("valid trailing digits regex"))
}

fn re_end_number() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?:^|\s)(\d+)\s*$").expect("valid end number regex"))
}

// ---------------------------------------------------------------------------
// 1. ReAnime (optional configured API adapter)
// ---------------------------------------------------------------------------

pub struct ReAnimeProvider {
    mappings: Mutex<HashMap<i32, (Instant, Arc<serde_json::Value>)>>,
    name: &'static str,
    label: &'static str,
    base: String,
    http: Client,
}

impl ReAnimeProvider {
    pub fn direct(base: &str, name: &'static str, label: &'static str, http: Client) -> Self {
        Self { name, label, ..Self::new(base, http) }
    }

    async fn paths(&self, id: i32, episode: i32, audio: &str) -> Result<Vec<String>, AnimeError> {
        if self.name == "reanime" {
            return Ok(vec![format!("/anime/{id}/{episode}/{audio}")]);
        }
        if self.name != "miruro" {
            let name = self.name;
            return Ok(vec![format!("/watch/{name}/{id}/{audio}/{name}-{episode}")]);
        }
        let cached = self.mappings.lock().unwrap().get(&id).cloned();
        let data = match cached {
            Some((at, value)) if at.elapsed() < Duration::from_secs(300) => value,
            _ => {
                let target = endpoint(&self.base, &format!("/episodes/{id}"));
                let value: serde_json::Value = get_json(&self.http, &target).await?;
                if value["mappings"]["anilistId"] != id || !value["providers"].is_object() {
                    return Err(AnimeError::Unavailable("Miruro mapping mismatch".into()));
                }
                let data = Arc::new(value);
                let mut cache = self.mappings.lock().unwrap();
                if cache.len() >= 32 { cache.clear(); }
                cache.insert(id, (Instant::now(), data.clone()));
                data
            }
        };
        let mut paths = Vec::new();
        let safe = |s: &str| !s.is_empty() && s.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_');
        for (key, provider) in data["providers"].as_object().unwrap() {
            if !safe(key) { continue; }
            let prefix = format!("watch/{key}/{id}/{audio}/");
            let Some(entries) = provider["episodes"][audio].as_array() else { continue };
            for item in entries {
                let Some(path) = item["id"].as_str() else { continue };
                if item["number"].as_f64() == Some(episode as f64) && path.strip_prefix(&prefix).is_some_and(safe) {
                    paths.push(format!("/{path}"));
                    break;
                }
            }
            if paths.len() == 4 { break; }
        }
        Ok(paths)
    }

    fn no_source(&self) -> AnimeError {
        AnimeError::Unavailable(format!("{}: no playable source", self.label))
    }

    async fn watch_paths(
        &self,
        media: &Media,
        episode: i32,
        audio: AudioEdition,
    ) -> Result<Vec<String>, AnimeError> {
        if self.base.trim().is_empty() {
            return Err(AnimeError::Unavailable(
                "ReAnime API URL is not configured".into(),
            ));
        }
        self.paths(media.id, episode, audio.as_str()).await
    }

    /// Fetches one watch route and returns its playable streams, best stated quality first.
    async fn streams(
        &self,
        path: &str,
        media: &Media,
        episode: i32,
        audio: AudioEdition,
    ) -> Result<Vec<AnimeStream>, AnimeError> {
        #[derive(Deserialize)]
        struct StreamItem {
            #[serde(default)]
            quality: serde_json::Value,
            #[serde(flatten)]
            skips: SkipFields,
            #[serde(default, deserialize_with = "deserialize_null_default")]
            url: String,
            #[serde(default, rename = "type", deserialize_with = "deserialize_null_default")]
            kind: String,
            #[serde(default, deserialize_with = "deserialize_null_default")]
            referer: String,
            #[serde(default, deserialize_with = "deserialize_null_default")]
            headers: HashMap<String, String>,
        }
        #[derive(Deserialize)]
        struct Resp {
            #[serde(rename = "anilistId")]
            id: Option<i32>,
            episode: Option<f64>,
            #[serde(flatten)]
            skips: SkipFields,
            #[serde(default, deserialize_with = "deserialize_null_default")]
            audio: String,
            #[serde(default, deserialize_with = "deserialize_null_default")]
            streams: Vec<StreamItem>,
            #[serde(default, deserialize_with = "deserialize_null_default")]
            subtitles: Vec<ApiSubtitle>,
        }

        let mut out: Resp = get_json(&self.http, &endpoint(&self.base, path)).await?;
        if (!out.audio.is_empty() && out.audio != audio.as_str())
            || out.id.is_some_and(|id| id != media.id)
            || out.episode.is_some_and(|n| n != episode as f64)
        {
            return Ok(Vec::new());
        }
        let height = |s: &StreamItem| {
            s.quality
                .as_str()
                .and_then(|q| q.trim_end_matches('p').parse::<u32>().ok())
                .unwrap_or_default()
        };
        out.streams.sort_by_key(|s| std::cmp::Reverse(height(s)));
        let outer_skips = out.skips.to_ranges();
        let subs = convert_api_subtitles(out.subtitles);
        let mut found = Vec::new();
        for mut item in out.streams {
            if self.name != "reanime" {
                item.headers.retain(|k, _| {
                    k.eq_ignore_ascii_case("origin") || k.eq_ignore_ascii_case("user-agent")
                });
            }
            let mime = stream_mime(&item.kind, &item.url);
            if mime.is_empty() || !valid_url(&item.url) {
                continue;
            }
            found.push(AnimeStream {
                height: height(&item),
                referer: if item.referer.is_empty() && self.name == "reanime" {
                    "https://flixcloud.cc/".to_string()
                } else {
                    item.referer
                },
                url: item.url,
                headers: item.headers,
                mime_type: mime.to_string(),
                subtitles: subs.clone(),
                skip_ranges: item.skips.to_ranges().fill(outer_skips.clone()),
                provider: self.name().to_string(),
                ..Default::default()
            });
        }
        Ok(found)
    }

    pub fn new(base: impl Into<String>, http: Client) -> Self {
        Self {
            base: base.into(),
            mappings: Mutex::default(),
            name: "reanime",
            label: "ReAnime",
            http,
        }
    }
}

impl AnimeProvider for ReAnimeProvider {
    fn name(&self) -> &str {
        self.name
    }

    fn label(&self) -> &str {
        self.label
    }

    fn is_configured(&self) -> bool {
        !self.base.trim().is_empty()
    }

    fn resolve<'a>(
        &'a self,
        media: &'a Media,
        episode: i32,
        audio: AudioEdition,
    ) -> BoxFuture<'a, Result<AnimeStream, AnimeError>> {
        Box::pin(async move {
            for path in self.watch_paths(media, episode, audio).await? {
                match self.streams(&path, media, episode, audio).await {
                    Ok(mut found) if !found.is_empty() => return Ok(found.swap_remove(0)),
                    Err(e) if self.name == "reanime" => return Err(e),
                    Err(e) => tracing::debug!("{}: {e}", self.name),
                    Ok(_) => {}
                }
            }
            Err(self.no_source())
        })
    }

    fn candidates<'a>(
        &'a self,
        media: &'a Media,
        episode: i32,
        audio: AudioEdition,
    ) -> BoxFuture<'a, Result<Vec<AnimeStream>, AnimeError>> {
        Box::pin(async move {
            let paths = self.watch_paths(media, episode, audio).await?;
            let found = futures_util::future::join_all(
                paths
                    .iter()
                    .map(|path| self.streams(path, media, episode, audio)),
            )
            .await;
            // The first entries of each server are the ones it recommends; the rest are mirrors.
            let streams: Vec<AnimeStream> = found
                .into_iter()
                .flatten()
                .flat_map(|s| s.into_iter().take(2))
                .collect();
            if streams.is_empty() {
                return Err(self.no_source());
            }
            Ok(streams)
        })
    }
}

// ---------------------------------------------------------------------------
// 2. AniKoto API adapter (optional configured JSON API)
// ---------------------------------------------------------------------------

pub struct AniKotoApiProvider {
    base: String,
    http: Client,
}

impl AniKotoApiProvider {
    pub fn new(base: impl Into<String>, http: Client) -> Self {
        Self {
            base: base.into(),
            http,
        }
    }

    async fn get_envelope<T: DeserializeOwned>(&self, url: &str) -> Result<T, AnimeError> {
        #[derive(Deserialize)]
        struct Env {
            #[serde(default)]
            success: Option<bool>,
            #[serde(default)]
            results: Option<serde_json::Value>,
        }
        let env: Env = get_json(&self.http, url).await?;
        if env.success == Some(false) {
            return Err(AnimeError::Unavailable("AniKoto request failed".into()));
        }
        let results = env
            .results
            .filter(|v| !v.is_null())
            .ok_or_else(|| AnimeError::Unavailable("AniKoto missing results".into()))?;
        serde_json::from_value(results)
            .map_err(|e| AnimeError::Upstream(format!("AniKoto decode: {e}")))
    }
}

impl AnimeProvider for AniKotoApiProvider {
    fn name(&self) -> &str {
        "anikoto-api"
    }

    fn label(&self) -> &str {
        "AniKoto API"
    }

    fn is_configured(&self) -> bool {
        !self.base.trim().is_empty()
    }

    fn resolve<'a>(
        &'a self,
        media: &'a Media,
        episode: i32,
        audio: AudioEdition,
    ) -> BoxFuture<'a, Result<AnimeStream, AnimeError>> {
        Box::pin(async move {
            if self.base.trim().is_empty() {
                return Err(AnimeError::Unavailable(
                    "AniKoto API URL is not configured".into(),
                ));
            }
            let mut candidates = Vec::new();
            let mut seen_queries = HashSet::new();
            for q in media.titles().into_iter().take(2) {
                let key = normalized(&q);
                if key.is_empty() || !seen_queries.insert(key) {
                    continue;
                }
                #[derive(Deserialize)]
                struct SearchEntry {
                    #[serde(default)]
                    slug: String,
                    #[serde(default)]
                    title: String,
                    #[serde(default, rename = "japaneseTitle")]
                    japanese_title: String,
                }
                #[derive(Deserialize)]
                struct SearchResp {
                    #[serde(default)]
                    data: Vec<SearchEntry>,
                }
                let url = build_endpoint_query(&self.base, "/search", &[("keyword", &q)])?;
                let search: SearchResp = self.get_envelope(&url).await?;
                for entry in search.data {
                    let root_slug = entry.slug.split('/').next().unwrap_or("").to_string();
                    candidates.push(Candidate {
                        id: root_slug,
                        titles: vec![entry.title, entry.japanese_title],
                    });
                }
            }
            let slug = unique_match(media, &candidates)
                .map_err(|_| AnimeError::Unavailable("AniKoto: no exact match".into()))?;

            #[derive(Deserialize)]
            struct EpEntry {
                #[serde(default)]
                episode_no: WireId,
                #[serde(default)]
                server_ids: String,
                #[serde(default)]
                mal_id: WireId,
            }
            #[derive(Deserialize)]
            struct EpResp {
                #[serde(default)]
                episodes: Vec<EpEntry>,
            }
            let ep_url = build_url(&self.base, &["episodes", &slug], &[])?;
            let eps: EpResp = self.get_envelope(&ep_url).await?;
            let mut server_ids = String::new();
            for entry in eps.episodes {
                if entry.episode_no.0 == episode.to_string() {
                    if !entry.mal_id.0.is_empty()
                        && media.mal_id() > 0
                        && entry.mal_id.0 != media.mal_id().to_string()
                    {
                        return Err(AnimeError::Unavailable(
                            "AniKoto: MAL identity mismatch".into(),
                        ));
                    }
                    server_ids = entry.server_ids;
                    break;
                }
            }
            if server_ids.is_empty() {
                return Err(AnimeError::Unavailable("AniKoto: episode unavailable".into()));
            }

            #[derive(Deserialize)]
            struct ServerEntry {
                #[serde(default, rename = "type")]
                kind: String,
                #[serde(default)]
                link_id: WireId,
            }
            let srv_url = build_endpoint_query(&self.base, "/servers", &[("ids", &server_ids)])?;
            let servers: Vec<ServerEntry> = self.get_envelope(&srv_url).await?;
            for server in servers {
                if server.kind != audio.as_str() || server.link_id.0.is_empty() {
                    continue;
                }
                #[derive(Deserialize)]
                struct Resolved {
                    #[serde(flatten)]
                    skips: SkipFields,
                    #[serde(default)]
                    url: String,
                    #[serde(default, rename = "type")]
                    kind: String,
                    #[serde(default, rename = "embedUrl")]
                    embed_url: String,
                    #[serde(default)]
                    referer: String,
                    #[serde(default)]
                    headers: HashMap<String, String>,
                    #[serde(default)]
                    subtitles: Vec<ApiSubtitle>,
                }
                let res_url = build_endpoint_query(
                    &self.base,
                    "/stream/resolve",
                    &[("id", &server.link_id.0), ("slug", &slug)],
                )?;
                let Ok(v) = self.get_envelope::<Resolved>(&res_url).await else {
                    continue;
                };
                let mime = stream_mime(&v.kind, &v.url);
                if !valid_url(&v.url) || mime.is_empty() {
                    continue;
                }
                let referer = if !v.referer.is_empty() {
                    v.referer
                } else if valid_url(&v.embed_url) {
                    origin_with_slash(&v.embed_url)
                } else {
                    String::new()
                };
                return Ok(AnimeStream {
                    url: v.url,
                    referer,
                    headers: v.headers,
                    mime_type: mime.to_string(),
                    subtitles: convert_api_subtitles(v.subtitles),
                    skip_ranges: v.skips.to_ranges(),
                    chapter_url: None,
                    provider: self.name().to_string(),
                    failed_providers: Vec::new(),
                    ..Default::default()
                });
            }

            Err(AnimeError::Unavailable(format!(
                "AniKoto: no playable {} source",
                audio.as_str()
            )))
        })
    }
}

// ---------------------------------------------------------------------------
// 3. Direct HTML Scrapers: AnimeGG, AniNeko, AniZone
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ScraperKind {
    AnimeGG,
    AniNeko,
    AniZone,
}

impl ScraperKind {
    pub fn as_str(self) -> &'static str {
        match self {
            ScraperKind::AnimeGG => "animegg",
            ScraperKind::AniNeko => "anineko",
            ScraperKind::AniZone => "anizone",
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            ScraperKind::AnimeGG => "AnimeGG",
            ScraperKind::AniNeko => "AniNeko",
            ScraperKind::AniZone => "AniZone",
        }
    }
}

struct CachedMatch {
    slug: String,
    until: Instant,
}

struct CachedHtml {
    body: String,
    until: Instant,
}

pub struct ScraperProvider {
    kind: ScraperKind,
    base: String,
    http: Client,
    matches: Mutex<HashMap<i32, CachedMatch>>,
    pages: Mutex<HashMap<String, CachedHtml>>,
}

impl ScraperProvider {
    pub fn new(kind: ScraperKind, base: impl Into<String>, http: Client) -> Self {
        Self {
            kind,
            base: base.into(),
            http,
            matches: Mutex::new(HashMap::new()),
            pages: Mutex::new(HashMap::new()),
        }
    }

    async fn fetch(&self, target_or_path: &str, referer: &str) -> Result<String, AnimeError> {
        let target = if valid_url(target_or_path) {
            target_or_path.to_string()
        } else {
            endpoint(&self.base, target_or_path)
        };

        let cacheable = self.kind == ScraperKind::AnimeGG && target_or_path.contains("/series/");
        if cacheable {
            if let Ok(guard) = self.pages.lock() {
                if let Some(entry) = guard.get(&target) {
                    if Instant::now() < entry.until {
                        return Ok(entry.body.clone());
                    }
                }
            }
        }

        let hdrs = headers_with_referer(referer);
        let bytes = request_bytes(&self.http, Method::GET, &target, None, Some(&hdrs)).await?;
        let text = String::from_utf8_lossy(&bytes).into_owned();

        if cacheable && text.contains("anm_det_pop") {
            if let Ok(mut guard) = self.pages.lock() {
                if guard.len() > 100 {
                    guard.clear();
                }
                guard.insert(
                    target,
                    CachedHtml {
                        body: text.clone(),
                        until: Instant::now() + Duration::from_secs(600),
                    },
                );
            }
        }
        Ok(text)
    }

    async fn match_slug(&self, media: &Media) -> Result<String, AnimeError> {
        if let Ok(guard) = self.matches.lock() {
            if let Some(entry) = guard.get(&media.id) {
                if Instant::now() < entry.until {
                    return Ok(entry.slug.clone());
                }
            }
        }

        let mut queries = Vec::new();
        let display_name = media.name();
        if let Some(short) = display_name
            .split([':', '-'])
            .next()
            .map(str::trim)
            .filter(|s| s.chars().count() >= 4)
        {
            queries.push(short.to_string());
        }
        queries.extend(media.titles());

        let mut seen_queries = HashSet::new();
        let mut all_candidates = Vec::new();
        let referer = format!("{}/", self.base.trim_end_matches('/'));

        for q in queries.into_iter().take(4) {
            if q.is_empty() || !seen_queries.insert(q.clone()) {
                continue;
            }
            let search_url = match self.kind {
                ScraperKind::AnimeGG => build_endpoint_query(&self.base, "/search/", &[("q", &q)])?,
                ScraperKind::AniZone => {
                    build_endpoint_query(&self.base, "/anime", &[("search", &q)])?
                }
                ScraperKind::AniNeko => {
                    build_endpoint_query(&self.base, "/browser", &[("keyword", &q)])?
                }
            };
            let page = self.fetch(&search_url, &referer).await?;

            if self.kind == ScraperKind::AniZone {
                #[derive(Deserialize)]
                struct ZoneItem {
                    #[serde(default)]
                    slug: String,
                    #[serde(default)]
                    main_title: String,
                    #[serde(default)]
                    title_list: HashMap<String, String>,
                    #[serde(default)]
                    start_year: i32,
                }
                let items: Vec<ZoneItem> = decode_json_argument(&page, r"items\s*:\s*")?;
                for item in items {
                    if item.start_year > 0 && media.year() > 0 && item.start_year != media.year() {
                        continue;
                    }
                    let mut names = vec![item.main_title];
                    names.extend(item.title_list.into_values());
                    all_candidates.push(Candidate {
                        id: item.slug,
                        titles: names,
                    });
                }
            } else {
                let (slug_re, primary_re) = match self.kind {
                    ScraperKind::AnimeGG => (re_series_slug(), re_strong()),
                    _ => (re_watch_slug(), re_h3()),
                };
                for mat in re_anchor_block().find_iter(&page) {
                    let block = mat.as_str();
                    let href = html_attr(block, "href");
                    let slug = capture_first(slug_re, &href);
                    if slug.is_empty() {
                        continue;
                    }
                    let mut name = plain(&capture_first(primary_re, block));
                    if name.is_empty() {
                        name = plain(&capture_first(re_h2(), block));
                    }
                    if name.is_empty() {
                        name = html_attr(block, "title");
                    }
                    if name.is_empty() {
                        name = plain(block);
                    }
                    all_candidates.push(Candidate {
                        id: slug,
                        titles: vec![name],
                    });
                }
            }
        }

        let slug = unique_match(media, &all_candidates).map_err(|_| {
            AnimeError::Unavailable(format!("{}: no unambiguous match", self.kind.as_str()))
        })?;

        if let Ok(mut guard) = self.matches.lock() {
            if guard.len() > 1000 {
                guard.clear();
            }
            guard.insert(
                media.id,
                CachedMatch {
                    slug: slug.clone(),
                    until: Instant::now() + Duration::from_secs(3600),
                },
            );
        }
        Ok(slug)
    }

    async fn resolve_neko(
        &self,
        slug: &str,
        episode: i32,
        audio: AudioEdition,
    ) -> Result<AnimeStream, AnimeError> {
        static PANEL_RE: OnceLock<Regex> = OnceLock::new();
        static DATA_VIDEO_RE: OnceLock<Regex> = OnceLock::new();
        let panel_re = PANEL_RE.get_or_init(|| {
            Regex::new(r#"(?is)<div\b[^>]*class=["'][^"']*nv-server-grid[^"']*["'][^>]*>"#)
                .expect("valid panel regex")
        });
        let data_video_re = DATA_VIDEO_RE.get_or_init(|| {
            Regex::new(r#"(?i)data-video=["']([^"']+)["']"#).expect("valid data-video regex")
        });

        let ep_seg = format!("ep-{episode}");
        let watch_url = build_url(&self.base, &["watch", slug, &ep_seg], &[])?;
        let referer = build_url(&self.base, &["watch", slug], &[])?;
        let page = self.fetch(&watch_url, &referer).await?;
        let base_ref = format!("{}/", self.base.trim_end_matches('/'));

        let panels: Vec<(usize, usize)> = panel_re
            .find_iter(&page)
            .map(|m| (m.start(), m.end()))
            .collect();

        for (i, &(start, body_start)) in panels.iter().enumerate() {
            let tag = &page[start..body_start];
            let kind = if html_attr(tag, "data-id")
                .to_ascii_lowercase()
                .contains("dub")
            {
                AudioEdition::Dub
            } else {
                AudioEdition::Sub
            };
            if kind != audio {
                continue;
            }
            let end = panels.get(i + 1).map(|(s, _)| *s).unwrap_or(page.len());
            let slice = &page[body_start..end];
            for caps in data_video_re.captures_iter(slice) {
                let embed = absolute_url(&self.base, &caps[1]);
                if !valid_url(&embed) {
                    continue;
                }
                let Ok(body) = self.fetch(&embed, &base_ref).await else {
                    continue;
                };
                let hls = hls_from_html(&body);
                if valid_url(&hls) {
                    return Ok(AnimeStream {
                        url: hls,
                        referer: origin_with_slash(&embed),
                        headers: HashMap::new(),
                        mime_type: MIME_HLS.to_string(),
                        subtitles: Vec::new(),
                        skip_ranges: SkipRanges::default(),
                        chapter_url: None,
                        provider: self.name().to_string(),
                        failed_providers: Vec::new(),
                        ..Default::default()
                    });
                }
            }
        }
        Err(AnimeError::Unavailable(format!(
            "AniNeko: no playable {} episode",
            audio.as_str()
        )))
    }

    async fn resolve_gg(
        &self,
        slug: &str,
        episode: i32,
        audio: AudioEdition,
    ) -> Result<AnimeStream, AnimeError> {
        static LI_RE: OnceLock<Regex> = OnceLock::new();
        static ANM_TAG_RE: OnceLock<Regex> = OnceLock::new();
        static TAB_RE: OnceLock<Regex> = OnceLock::new();
        static VS_RE: OnceLock<Regex> = OnceLock::new();
        static KEY_RE: OnceLock<Regex> = OnceLock::new();
        static VAL_RE: OnceLock<Regex> = OnceLock::new();

        let li_re = LI_RE.get_or_init(|| Regex::new(r"(?is)<li\b[^>]*>.*?</li>").unwrap());
        let anm_tag_re = ANM_TAG_RE.get_or_init(|| {
            Regex::new(r#"(?is)(<a\b[^>]*class=["'][^"']*anm_det_pop[^"']*["'][^>]*>)"#).unwrap()
        });
        let tab_re = TAB_RE.get_or_init(|| {
            Regex::new(r#"(?is)<a\b[^>]*data-toggle=["']tab["'][^>]*>"#).unwrap()
        });
        let vs_re = VS_RE.get_or_init(|| {
            Regex::new(r"(?s)var\s+videoSources\s*=\s*(\[.*?\]);").unwrap()
        });
        let key_re =
            KEY_RE.get_or_init(|| Regex::new(r"([{,]\s*)([A-Za-z_][A-Za-z0-9_]*)\s*:").unwrap());
        let val_re = VAL_RE.get_or_init(|| Regex::new(r":\s*'([^']*)'").unwrap());

        let series_url = build_url(&self.base, &["series", slug], &[])?;
        let page = self.fetch(&series_url, &self.base).await?;
        let want_btn = match audio {
            AudioEdition::Sub => "btn-subbed",
            AudioEdition::Dub => "btn-dubbed",
        };

        let mut ep_path = String::new();
        for mat in li_re.find_iter(&page) {
            let block = mat.as_str();
            if !block.contains("anm_det_pop") {
                continue;
            }
            let strong = plain(&capture_first(re_strong(), block));
            let num: i32 = capture_first(re_end_number(), &strong).parse().unwrap_or(0);
            if num != episode || !block.contains(want_btn) {
                continue;
            }
            let tag = capture_first(anm_tag_re, block);
            ep_path = html_attr(&tag, "href");
            break;
        }
        if ep_path.is_empty() {
            return Err(AnimeError::Unavailable(
                "AnimeGG: episode unavailable".into(),
            ));
        }

        let ep_url = absolute_url(&self.base, &ep_path);
        let ep_page = self.fetch(&ep_url, &self.base).await?;
        let base_ref = format!("{}/", self.base.trim_end_matches('/'));

        for mat in tab_re.find_iter(&ep_page) {
            let tag = mat.as_str();
            let version = if html_attr(tag, "data-version")
                .to_ascii_lowercase()
                .starts_with("dub")
            {
                AudioEdition::Dub
            } else {
                AudioEdition::Sub
            };
            if version != audio {
                continue;
            }
            let id = html_attr(tag, "data-id");
            if id.is_empty() {
                continue;
            }
            let embed_url = build_url(&self.base, &["embed", &id], &[])?;
            let Ok(body) = self.fetch(&embed_url, &self.base).await else {
                continue;
            };
            let raw = capture_first(vs_re, &body);
            if raw.is_empty() {
                continue;
            }
            let quoted_keys = key_re.replace_all(&raw, r#"${1}"${2}":"#);
            let json_text = val_re.replace_all(&quoted_keys, r#": "${1}""#);

            #[derive(Deserialize)]
            struct Source {
                #[serde(default)]
                file: String,
                #[serde(default)]
                label: String,
            }
            let Ok(sources) = serde_json::from_str::<Vec<Source>>(&json_text) else {
                continue;
            };
            // The page lists one file per quality, lowest first.
            let mut variants: Vec<StreamVariant> = sources
                .into_iter()
                .filter(|src| !src.file.is_empty())
                .map(|src| StreamVariant {
                    height: crate::tracks::parse_quality_height(&src.label).unwrap_or(0),
                    url: absolute_url(&self.base, &src.file),
                })
                .filter(|v| valid_url(&v.url))
                .collect();
            variants.sort_by_key(|v| std::cmp::Reverse(v.height));
            let Some(best) = variants.first().cloned() else {
                continue;
            };
            let mime = if best.url.contains(".m3u8") {
                MIME_HLS
            } else {
                MIME_MP4
            };
            return Ok(AnimeStream {
                url: best.url,
                height: best.height,
                referer: base_ref,
                mime_type: mime.to_string(),
                provider: self.name().to_string(),
                variants,
                ..Default::default()
            });
        }
        Err(AnimeError::Unavailable(
            "AnimeGG: no playable source".into(),
        ))
    }

    async fn resolve_zone(&self, slug: &str, episode: i32) -> Result<AnimeStream, AnimeError> {
        let ep_str = episode.to_string();
        let watch_url = build_url(&self.base, &["anime", slug, &ep_str], &[])?;
        let referer = build_url(&self.base, &["anime", slug], &[])?;
        let page = self.fetch(&watch_url, &referer).await?;

        #[derive(Deserialize)]
        struct ZoneSub {
            #[serde(default)]
            file: String,
            #[serde(default)]
            title: String,
            #[serde(default)]
            language: String,
            #[serde(default)]
            format: String,
            #[serde(default)]
            default: bool,
        }
        #[derive(Deserialize)]
        struct ZonePlayer {
            #[serde(default)]
            chapter: String,
            #[serde(default)]
            src: String,
            #[serde(default)]
            subtitles: Vec<ZoneSub>,
        }

        let player: ZonePlayer = decode_json_argument(&page, r"vidstackPlayer\s*\(\s*")?;
        if player.src.is_empty() {
            return Err(AnimeError::Unavailable("AniZone: missing HLS".into()));
        }
        let stream_url = absolute_url(&self.base, &player.src);
        let chapter_url = if !player.chapter.is_empty() {
            let abs = absolute_url(&self.base, &player.chapter);
            valid_url(&abs).then_some(abs)
        } else {
            None
        };
        let mut subs = Vec::new();
        for sub in player.subtitles {
            if sub.file.is_empty() {
                continue;
            }
            let sub_url = absolute_url(&self.base, &sub.file);
            if valid_url(&sub_url) {
                subs.push(AnimeSubtitle {
                    url: sub_url,
                    label: sub.title,
                    language: sub.language,
                    mime_type: subtitle_mime(&sub.format).to_string(),
                    default: sub.default,
                });
            }
        }

        Ok(AnimeStream {
            url: stream_url,
            referer: watch_url,
            headers: HashMap::new(),
            mime_type: MIME_HLS.to_string(),
            subtitles: subs,
            skip_ranges: SkipRanges::default(),
            chapter_url,
            provider: self.name().to_string(),
            failed_providers: Vec::new(),
            ..Default::default()
        })
    }
}

impl AnimeProvider for ScraperProvider {
    fn name(&self) -> &str {
        self.kind.as_str()
    }

    fn label(&self) -> &str {
        self.kind.label()
    }

    fn supports_dub(&self) -> bool {
        self.kind != ScraperKind::AniZone
    }

    fn resolve<'a>(
        &'a self,
        media: &'a Media,
        episode: i32,
        audio: AudioEdition,
    ) -> BoxFuture<'a, Result<AnimeStream, AnimeError>> {
        Box::pin(async move {
            if self.kind == ScraperKind::AniZone && audio == AudioEdition::Dub {
                return Err(AnimeError::Unavailable("AniZone has no dub".into()));
            }
            let slug = self.match_slug(media).await?;
            match self.kind {
                ScraperKind::AniNeko => self.resolve_neko(&slug, episode, audio).await,
                ScraperKind::AnimeGG => self.resolve_gg(&slug, episode, audio).await,
                ScraperKind::AniZone => self.resolve_zone(&slug, episode).await,
            }
        })
    }
}

// ---------------------------------------------------------------------------
// 4. Reference Providers (ported from projector-remote / Anivexa flows)
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ReferenceKind {
    AniKoto,
    AniBD,
    Senshi,
    Kaa,
    AnimeDunya,
    AniDBApp,
    AnimeNoSub,
    AnimeOnsen,
    AniWaves,
}

impl ReferenceKind {
    pub fn as_str(self) -> &'static str {
        match self {
            ReferenceKind::AniKoto => "anikoto",
            ReferenceKind::AniBD => "anibd",
            ReferenceKind::Senshi => "senshi",
            ReferenceKind::Kaa => "kaa",
            ReferenceKind::AnimeDunya => "animedunya",
            ReferenceKind::AniDBApp => "anidbapp",
            ReferenceKind::AnimeNoSub => "animenosub",
            ReferenceKind::AnimeOnsen => "animeonsen",
            ReferenceKind::AniWaves => "aniwaves",
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            ReferenceKind::AniKoto => "AniKoto",
            ReferenceKind::AniBD => "AniBD",
            ReferenceKind::Senshi => "Senshi",
            ReferenceKind::Kaa => "KickAssAnime",
            ReferenceKind::AnimeDunya => "AnimeDunya",
            ReferenceKind::AniDBApp => "AniDB.app",
            ReferenceKind::AnimeNoSub => "AnimeNoSub",
            ReferenceKind::AnimeOnsen => "AnimeOnsen",
            ReferenceKind::AniWaves => "AniWaves",
        }
    }

    pub fn supports_dub(self) -> bool {
        !matches!(self, ReferenceKind::AnimeDunya | ReferenceKind::AnimeOnsen)
    }
}

#[derive(Clone)]
struct AnimeOnsenSession {
    token: String,
    api_origin: String,
    search_origin: String,
    search_token: String,
}

pub struct ReferenceProvider {
    kind: ReferenceKind,
    base: String,
    secondary: String,
    http: Client,
    onsen_session: Mutex<Option<AnimeOnsenSession>>,
}

impl ReferenceProvider {
    pub fn new(
        kind: ReferenceKind,
        base: impl Into<String>,
        secondary: impl Into<String>,
        http: Client,
    ) -> Self {
        Self {
            kind,
            base: base.into(),
            secondary: secondary.into(),
            http,
            onsen_session: Mutex::new(None),
        }
    }

    async fn ajax_value(&self, url: &str, referer: &str) -> Result<serde_json::Value, AnimeError> {
        let mut hdrs = HashMap::new();
        hdrs.insert("Referer".to_string(), referer.to_string());
        hdrs.insert("X-Requested-With".to_string(), "XMLHttpRequest".to_string());
        hdrs.insert(
            "Accept".to_string(),
            "application/json, text/javascript, */*; q=0.01".to_string(),
        );
        let bytes = request_bytes(&self.http, Method::GET, url, None, Some(&hdrs)).await?;
        let raw: serde_json::Value = serde_json::from_slice(&bytes)
            .map_err(|e| AnimeError::Upstream(format!("ajax decode: {e}")))?;
        if let Some(res) = raw.get("result") {
            Ok(res.clone())
        } else {
            Ok(raw)
        }
    }

    async fn ajax_string(&self, url: &str, referer: &str) -> Result<String, AnimeError> {
        let val = self.ajax_value(url, referer).await?;
        val.as_str()
            .map(ToString::to_string)
            .ok_or_else(|| AnimeError::Upstream("ajax expected string result".into()))
    }

    async fn ajax_json<T: DeserializeOwned>(&self, url: &str, referer: &str) -> Result<T, AnimeError> {
        let val = self.ajax_value(url, referer).await?;
        if let Some(text) = val.as_str() {
            serde_json::from_str(text)
                .map_err(|e| AnimeError::Upstream(format!("ajax string json decode: {e}")))
        } else {
            serde_json::from_value(val)
                .map_err(|e| AnimeError::Upstream(format!("ajax payload decode: {e}")))
        }
    }

    async fn direct_or_embed(&self, raw: &str, referer: &str) -> Option<AnimeStream> {
        if !valid_url(raw) {
            return None;
        }
        if is_hls(raw) || is_mp4(raw) {
            return Some(AnimeStream {
                url: raw.to_string(),
                referer: referer.to_string(),
                headers: HashMap::new(),
                mime_type: stream_mime("", raw).to_string(),
                subtitles: Vec::new(),
                skip_ranges: SkipRanges::default(),
                chapter_url: None,
                provider: self.name().to_string(),
                failed_providers: Vec::new(),
                ..Default::default()
            });
        }
        if let Some(direct) = decode_url_fragment_hls(raw) {
            return Some(AnimeStream {
                url: direct,
                referer: referer.to_string(),
                headers: HashMap::new(),
                mime_type: MIME_HLS.to_string(),
                subtitles: Vec::new(),
                skip_ranges: SkipRanges::default(),
                chapter_url: None,
                provider: self.name().to_string(),
                failed_providers: Vec::new(),
                ..Default::default()
            });
        }
        let hdrs = headers_with_referer(referer);
        let bytes = request_bytes(&self.http, Method::GET, raw, None, Some(&hdrs))
            .await
            .ok()?;
        let page = String::from_utf8_lossy(&bytes);
        let hls = hls_from_html(&page);
        if valid_url(&hls) {
            return Some(AnimeStream {
                url: hls,
                referer: origin_with_slash(raw),
                headers: HashMap::new(),
                mime_type: MIME_HLS.to_string(),
                subtitles: Vec::new(),
                skip_ranges: SkipRanges::default(),
                chapter_url: None,
                provider: self.name().to_string(),
                failed_providers: Vec::new(),
                ..Default::default()
            });
        }
        None
    }

    async fn resolve_anikoto(
        &self,
        media: &Media,
        episode: i32,
        audio: AudioEdition,
    ) -> Result<AnimeStream, AnimeError> {
        static DATA_ID_RE: OnceLock<Regex> = OnceLock::new();
        static EP_A_RE: OnceLock<Regex> = OnceLock::new();
        static GROUP_RE: OnceLock<Regex> = OnceLock::new();
        static LI_LINK_RE: OnceLock<Regex> = OnceLock::new();

        let data_id_re = DATA_ID_RE.get_or_init(|| Regex::new(r#"data-id=["'](\d+)["']"#).unwrap());
        let ep_a_re =
            EP_A_RE.get_or_init(|| Regex::new(r#"(?is)<a\b[^>]*data-id=["'][^"']*["'][^>]*>"#).unwrap());
        let group_re = GROUP_RE.get_or_init(|| {
            Regex::new(r#"(?is)<div\b[^>]*data-type=["']([^"']+)["'][^>]*>.*?</ul>\s*</div>"#)
                .unwrap()
        });
        let li_link_re = LI_LINK_RE.get_or_init(|| {
            Regex::new(r#"(?is)<li\b[^>]*data-link-id=["'][^"']+["'][^>]*>.*?</li>"#).unwrap()
        });

        let base_ref = format!("{}/", self.base.trim_end_matches('/'));
        let hdrs = headers_with_referer(&base_ref);
        let mut candidates = Vec::new();
        let mut seen_queries = HashSet::new();

        for query in media.titles().into_iter().take(5) {
            let key = normalized(&query);
            if key.is_empty() || !seen_queries.insert(key) {
                continue;
            }
            let Ok(url) = build_endpoint_query(&self.base, "/filter", &[("keyword", &query)]) else {
                continue;
            };
            let Ok(bytes) = request_bytes(&self.http, Method::GET, &url, None, Some(&hdrs)).await
            else {
                continue;
            };
            let page = String::from_utf8_lossy(&bytes);
            for mat in re_anchor_block().find_iter(&page) {
                let block = mat.as_str();
                let Some(tag_mat) = re_anchor_open().find(block) else {
                    continue;
                };
                let tag = tag_mat.as_str();
                if !html_attr(tag, "class")
                    .to_ascii_lowercase()
                    .contains("d-title")
                {
                    continue;
                }
                let slug = capture_first(re_watch_slug(), &html_attr(tag, "href"));
                if slug.is_empty() {
                    continue;
                }
                candidates.push(Candidate {
                    id: slug,
                    titles: vec![plain(block), html_attr(tag, "data-jp")],
                });
            }
        }

        let slug = unique_match(media, &candidates)
            .map_err(|e| AnimeError::Unavailable(format!("AniKoto: {e}")))?;

        let show_url = build_url(&self.base, &["watch", &slug], &[])?;
        let show_bytes = request_bytes(&self.http, Method::GET, &show_url, None, Some(&hdrs)).await?;
        let show_page = String::from_utf8_lossy(&show_bytes);
        let show_id = capture_first(data_id_re, &show_page);
        if show_id.is_empty() {
            return Err(AnimeError::Unavailable("AniKoto show ID missing".into()));
        }

        let ep_list_url = build_url(&self.base, &["ajax", "episode", "list", &show_id], &[])?;
        let episode_html = self.ajax_string(&ep_list_url, &show_url).await?;

        let mut ep_ids = String::new();
        let mut ep_mal = String::new();
        for mat in ep_a_re.find_iter(&episode_html) {
            let tag = mat.as_str();
            let num_str = html_attr(tag, "data-num");
            if num_str.parse::<i32>().ok() == Some(episode) {
                ep_ids = html_attr(tag, "data-ids");
                ep_mal = html_attr(tag, "data-mal");
                break;
            }
        }
        if ep_ids.is_empty() {
            return Err(AnimeError::Unavailable(format!(
                "AniKoto: episode {episode} unavailable"
            )));
        }
        if !ep_mal.is_empty() && media.mal_id() > 0 && ep_mal != media.mal_id().to_string() {
            return Err(AnimeError::Unavailable(
                "AniKoto: MAL identity mismatch".into(),
            ));
        }

        let srv_list_url =
            build_endpoint_query(&self.base, "/ajax/server/list", &[("servers", &ep_ids)])?;
        let server_html = self.ajax_string(&srv_list_url, &base_ref).await?;

        let mut links: Vec<String> = Vec::new();
        for caps in group_re.captures_iter(&server_html) {
            let gtype = &caps[1];
            if gtype != audio.as_str() && !(audio == AudioEdition::Sub && gtype == "hsub") {
                continue;
            }
            for li_mat in li_link_re.find_iter(&caps[0]) {
                let li = li_mat.as_str();
                let id = html_attr(li, "data-link-id");
                let name_lower = plain(li).to_ascii_lowercase();
                if !id.is_empty() && !name_lower.contains("download") && !name_lower.contains("kiwi")
                {
                    links.push(id);
                }
            }
        }

        for link_id in links {
            #[derive(Deserialize)]
            struct Resolved {
                #[serde(flatten)]
                skips: SkipFields,
                #[serde(default)]
                url: String,
            }
            let resolved = if valid_url(&link_id) {
                Resolved {
                    skips: SkipFields::default(),
                    url: link_id,
                }
            } else {
                let Ok(url) =
                    build_endpoint_query(&self.base, "/ajax/server", &[("get", &link_id)])
                else {
                    continue;
                };
                match self.ajax_json::<Resolved>(&url, &base_ref).await {
                    Ok(r) => r,
                    Err(_) => continue,
                }
            };
            if let Some(mut stream) = self.direct_or_embed(&resolved.url, &base_ref).await {
                stream.skip_ranges = resolved.skips.to_ranges();
                return Ok(stream);
            }
        }

        Err(AnimeError::Unavailable(format!(
            "AniKoto: no direct {} HLS/MP4 source",
            audio.as_str()
        )))
    }

    async fn resolve_aniwaves(
        &self,
        media: &Media,
        episode: i32,
        audio: AudioEdition,
    ) -> Result<AnimeStream, AnimeError> {
        static SLUG_RE: OnceLock<Regex> = OnceLock::new();
        static EP_TAG_RE: OnceLock<Regex> = OnceLock::new();
        static MARKER_RE: OnceLock<Regex> = OnceLock::new();
        static LI_RE: OnceLock<Regex> = OnceLock::new();

        let slug_re = SLUG_RE.get_or_init(|| Regex::new(r"/watch/([a-z0-9-]+)").unwrap());
        let ep_tag_re =
            EP_TAG_RE.get_or_init(|| Regex::new(r#"(?is)<a\b[^>]*data-num=["'][^"']+["'][^>]*>"#).unwrap());
        let marker_re = MARKER_RE
            .get_or_init(|| Regex::new(r#"(?is)<div\b[^>]*data-type=["']([^"']+)["'][^>]*>"#).unwrap());
        let li_re = LI_RE.get_or_init(|| {
            Regex::new(r#"(?is)<li\b[^>]*data-link-id=["'][^"']+["'][^>]*>.*?</li>"#).unwrap()
        });

        let base_ref = format!("{}/", self.base.trim_end_matches('/'));
        let hdrs = headers_with_referer(&base_ref);
        let mut candidates = Vec::new();
        let mut seen_queries = HashSet::new();

        for query in media.titles().into_iter().take(8) {
            let key = normalized(&query);
            if key.is_empty() || !seen_queries.insert(key) {
                continue;
            }
            let Ok(url) = build_endpoint_query(&self.base, "/filter", &[("keyword", &query)]) else {
                continue;
            };
            let Ok(bytes) = request_bytes(&self.http, Method::GET, &url, None, Some(&hdrs)).await
            else {
                continue;
            };
            let page = String::from_utf8_lossy(&bytes);
            for mat in re_anchor_block().find_iter(&page) {
                let block = mat.as_str();
                let Some(tag_mat) = re_anchor_open().find(block) else {
                    continue;
                };
                let tag = tag_mat.as_str();
                if !html_attr(tag, "class")
                    .to_ascii_lowercase()
                    .contains("d-title")
                {
                    continue;
                }
                let slug = capture_first(slug_re, &html_attr(tag, "href"));
                if slug.is_empty() || capture_first(re_trailing_digits(), &slug).is_empty() {
                    continue;
                }
                candidates.push(Candidate {
                    id: slug,
                    titles: vec![plain(block), html_attr(tag, "data-jp")],
                });
            }
        }

        let slug = unique_match(media, &candidates)
            .map_err(|e| AnimeError::Unavailable(format!("AniWaves: {e}")))?;
        let site_id = capture_first(re_trailing_digits(), &slug);
        let watch_url = build_url(&self.base, &["watch", &slug], &[])?;
        let ep_list_url =
            build_url(&self.base, &["ajax", "episode", "list", &site_id], &[("vrf", "")])?;
        let episode_html = self.ajax_string(&ep_list_url, &watch_url).await?;

        let mut ep_ids = String::new();
        let mut ep_source = String::new();
        for mat in ep_tag_re.find_iter(&episode_html) {
            let tag = mat.as_str();
            if html_attr(tag, "data-num") == episode.to_string()
                && !html_attr(tag, "data-ids").is_empty()
            {
                let matches_audio = match audio {
                    AudioEdition::Sub => html_attr(tag, "data-sub") == "1",
                    AudioEdition::Dub => html_attr(tag, "data-dub") == "1",
                };
                if matches_audio {
                    ep_ids = html_attr(tag, "data-ids");
                    ep_source = html_attr(tag, "data-slug");
                    break;
                }
            }
        }
        if ep_ids.is_empty() {
            return Err(AnimeError::Unavailable(
                "AniWaves: episode unavailable".into(),
            ));
        }

        let referer = format!("{watch_url}/ep-{ep_source}");
        let srv_url = build_endpoint_query(
            &self.base,
            "/ajax/server/list",
            &[("servers", &site_id), ("eps", &ep_source)],
        )?;
        let servers_html = self.ajax_string(&srv_url, &referer).await?;

        let markers: Vec<(usize, String)> = marker_re
            .captures_iter(&servers_html)
            .filter_map(|c| Some((c.get(0)?.start(), c.get(1)?.as_str().to_string())))
            .collect();

        for (i, (start, dtype)) in markers.iter().enumerate() {
            if dtype != audio.as_str() {
                continue;
            }
            let end = markers
                .get(i + 1)
                .map(|(s, _)| *s)
                .unwrap_or(servers_html.len());
            let group_html = &servers_html[*start..end];
            for li_mat in li_re.find_iter(group_html) {
                let link_id = html_attr(li_mat.as_str(), "data-link-id");
                if link_id.is_empty() {
                    continue;
                }
                #[derive(Deserialize)]
                struct Source {
                    #[serde(flatten)]
                    skips: SkipFields,
                    #[serde(default)]
                    url: String,
                }
                let Ok(src_url) = build_endpoint_query(
                    &self.base,
                    "/ajax/sources",
                    &[("id", &link_id), ("asi", "0"), ("autoPlay", "0")],
                ) else {
                    continue;
                };
                let Ok(source) = self.ajax_json::<Source>(&src_url, &referer).await else {
                    continue;
                };
                if let Some(mut stream) = self.direct_or_embed(&source.url, &referer).await {
                    stream.skip_ranges = source.skips.to_ranges();
                    return Ok(stream);
                }
            }
        }

        Err(AnimeError::Unavailable(format!(
            "AniWaves: no direct {} HLS/MP4 source",
            audio.as_str()
        )))
    }

    async fn resolve_anibd(
        &self,
        media: &Media,
        episode: i32,
        audio: AudioEdition,
    ) -> Result<AnimeStream, AnimeError> {
        static VIDEO_URL_RE: OnceLock<Regex> = OnceLock::new();
        let video_re = VIDEO_URL_RE
            .get_or_init(|| Regex::new(r#"(?i)videoUrl\s*:\s*["']([^"']+)["']"#).unwrap());

        #[derive(Deserialize)]
        struct ServerData {
            #[serde(default)]
            name: String,
            #[serde(default)]
            slug: String,
            #[serde(default)]
            link: String,
        }
        #[derive(Deserialize)]
        struct ServerGroup {
            #[serde(default)]
            server_name: String,
            #[serde(default)]
            server_data: Vec<ServerData>,
        }
        #[derive(Deserialize)]
        struct PlayerItem {
            #[serde(default)]
            link: String,
        }

        let id_str = media.id.to_string();
        let api_url = build_endpoint_query(&self.base, "/api2.php", &[("epid", &id_str)])?;
        let groups: Vec<ServerGroup> = get_json(&self.http, &api_url).await?;

        for group in groups {
            if audio_from_name(&group.server_name) != audio {
                continue;
            }
            for item in group.server_data {
                let n = if !item.name.is_empty() {
                    &item.name
                } else {
                    &item.slug
                };
                if *n != episode.to_string() || item.link.is_empty() {
                    continue;
                }
                let Ok(link_url) =
                    build_endpoint_query(&self.base, "/apilink.php", &[("data", &item.link)])
                else {
                    continue;
                };
                let Ok(players) = get_json::<Vec<PlayerItem>>(&self.http, &link_url).await else {
                    continue;
                };
                for player in players {
                    if !valid_url(&player.link) {
                        continue;
                    }
                    let ref_origin = origin_with_slash(&player.link);
                    let hdrs = headers_with_referer(&ref_origin);
                    let Ok(bytes) =
                        request_bytes(&self.http, Method::GET, &player.link, None, Some(&hdrs))
                            .await
                    else {
                        continue;
                    };
                    let page = String::from_utf8_lossy(&bytes);
                    let hls = absolute_url(&ref_origin, &capture_first(video_re, &page));
                    if is_hls(&hls) {
                        return Ok(AnimeStream {
                            url: hls,
                            referer: ref_origin,
                            headers: HashMap::new(),
                            mime_type: MIME_HLS.to_string(),
                            subtitles: Vec::new(),
                            skip_ranges: SkipRanges::default(),
                            chapter_url: None,
                            provider: self.name().to_string(),
                            failed_providers: Vec::new(),
                            ..Default::default()
                        });
                    }
                }
            }
        }

        Err(AnimeError::Unavailable(format!(
            "AniBD: no direct {} stream for episode {episode}",
            audio.as_str()
        )))
    }

    async fn resolve_animedunya(
        &self,
        media: &Media,
        episode: i32,
        audio: AudioEdition,
    ) -> Result<AnimeStream, AnimeError> {
        static FALLBACK_SRC_RE: OnceLock<Regex> = OnceLock::new();
        let fallback_re =
            FALLBACK_SRC_RE.get_or_init(|| Regex::new(r#""source"\s*:\s*"([^"\\]+)"#).unwrap());

        if audio == AudioEdition::Dub {
            return Err(AnimeError::Unavailable(
                "AnimeDunya only provides subtitled audio".into(),
            ));
        }
        let mal_id = media.mal_id();
        if mal_id < 1 {
            return Err(AnimeError::Unavailable(
                "AnimeDunya: AniList title has no MAL mapping".into(),
            ));
        }
        let base_ref = format!("{}/", self.base.trim_end_matches('/'));
        let hdrs = headers_with_referer(&base_ref);
        let url = endpoint(&self.base, &format!("/en/play/{mal_id}/{episode}"));
        let bytes = request_bytes(&self.http, Method::GET, &url, None, Some(&hdrs)).await?;
        let page = String::from_utf8_lossy(&bytes);

        let Some(raw_obj) = parse_embedded_object(&page, r#"\\?"stream\\?"\s*:\s*"#) else {
            return Err(AnimeError::Unavailable(
                "AnimeDunya: stream data missing".into(),
            ));
        };

        #[derive(Deserialize, Default)]
        struct DunyaSub {
            #[serde(default)]
            src: String,
            #[serde(default)]
            url: String,
            #[serde(default)]
            label: String,
            #[serde(default)]
            srclang: String,
            #[serde(default)]
            default: bool,
        }
        #[derive(Deserialize, Default)]
        struct DunyaData {
            #[serde(default)]
            source: String,
            #[serde(default)]
            subtitles: Vec<DunyaSub>,
        }

        let mut data = serde_json::from_str::<DunyaData>(&raw_obj).unwrap_or_default();
        if data.source.is_empty() {
            data.source = capture_first(fallback_re, &page);
        }
        if !is_hls(&data.source) && !is_mp4(&data.source) {
            return Err(AnimeError::Unavailable(
                "AnimeDunya: no direct stream".into(),
            ));
        }

        let mut subs = Vec::new();
        for sub in data.subtitles {
            let u = if !sub.src.is_empty() { sub.src } else { sub.url };
            if valid_url(&u) {
                subs.push(AnimeSubtitle {
                    mime_type: subtitle_mime_from_url(&u).to_string(),
                    url: u,
                    label: sub.label,
                    language: sub.srclang,
                    default: sub.default,
                });
            }
        }

        Ok(AnimeStream {
            mime_type: stream_mime("", &data.source).to_string(),
            url: data.source,
            referer: base_ref,
            headers: HashMap::new(),
            subtitles: subs,
            skip_ranges: SkipRanges::default(),
            chapter_url: None,
            provider: self.name().to_string(),
            failed_providers: Vec::new(),
            ..Default::default()
        })
    }

    async fn resolve_senshi(
        &self,
        media: &Media,
        episode: i32,
        audio: AudioEdition,
    ) -> Result<AnimeStream, AnimeError> {
        let mal_id = media.mal_id();
        if mal_id < 1 {
            return Err(AnimeError::Unavailable(
                "Senshi: AniList title has no MAL mapping".into(),
            ));
        }

        #[derive(Deserialize)]
        struct EmbedItem {
            #[serde(default)]
            status: String,
            #[serde(default)]
            remote_source_id: String,
        }
        #[derive(Deserialize)]
        struct SourceMeta {
            #[serde(default)]
            src: String,
            #[serde(default)]
            audio: String,
        }
        #[derive(Deserialize)]
        struct TrackItem {
            #[serde(default)]
            url: String,
            #[serde(default)]
            vtt_url: String,
            #[serde(default)]
            label: String,
            #[serde(default)]
            default: bool,
        }
        #[derive(Deserialize)]
        struct SourceResp {
            #[serde(default)]
            source: Option<SourceMeta>,
            #[serde(default)]
            tracks: Vec<TrackItem>,
        }

        let embeds_url = endpoint(&self.base, &format!("/episode-embeds/{mal_id}/{episode}"));
        let embeds: Vec<EmbedItem> = get_json(&self.http, &embeds_url).await?;
        let source_base = if self.secondary.trim().is_empty() {
            "https://s.vidcloud.se"
        } else {
            self.secondary.as_str()
        };
        let base_ref = format!("{}/", self.base.trim_end_matches('/'));

        for embed in embeds {
            if audio_from_name(&embed.status) != audio || embed.remote_source_id.is_empty() {
                continue;
            }
            let Ok(src_url) =
                build_endpoint_query(source_base, "/_v1/sources", &[("id", &embed.remote_source_id)])
            else {
                continue;
            };
            let Ok(sources) = get_json::<Vec<SourceResp>>(&self.http, &src_url).await else {
                continue;
            };
            for item in sources {
                let Some(src) = item.source else {
                    continue;
                };
                if !valid_url(&src.src)
                    || (!src.audio.is_empty()
                        && src.audio != "both"
                        && src.audio != audio.as_str())
                {
                    continue;
                }
                let mime = stream_mime("", &src.src);
                if mime.is_empty() {
                    continue;
                }
                let mut subs = Vec::new();
                for track in item.tracks {
                    let sub_url = if !track.vtt_url.is_empty() {
                        track.vtt_url
                    } else {
                        track.url
                    };
                    if valid_url(&sub_url) && !track.label.eq_ignore_ascii_case("chapter") {
                        subs.push(AnimeSubtitle {
                            url: sub_url,
                            language: language_code(&track.label),
                            label: track.label,
                            mime_type: "text/vtt".to_string(),
                            default: track.default,
                        });
                    }
                }
                return Ok(AnimeStream {
                    url: src.src,
                    referer: base_ref,
                    headers: HashMap::new(),
                    mime_type: mime.to_string(),
                    subtitles: subs,
                    skip_ranges: SkipRanges::default(),
                    chapter_url: None,
                    provider: self.name().to_string(),
                    failed_providers: Vec::new(),
                    ..Default::default()
                });
            }
        }

        Err(AnimeError::Unavailable(format!(
            "Senshi: no direct {} stream for episode {episode}",
            audio.as_str()
        )))
    }

    async fn resolve_kaa(
        &self,
        media: &Media,
        episode: i32,
        audio: AudioEdition,
    ) -> Result<AnimeStream, AnimeError> {
        static MOVIE_EP_RE: OnceLock<Regex> = OnceLock::new();
        let movie_ep_re =
            MOVIE_EP_RE.get_or_init(|| Regex::new(r"/ep-(\d+-[a-f0-9]+)$").unwrap());

        #[derive(Clone, Default, Deserialize)]
        struct KaaCandidate {
            #[serde(default)]
            slug: String,
            #[serde(default)]
            title: String,
            #[serde(default)]
            title_en: String,
            #[serde(default, rename = "type")]
            kind: String,
            #[serde(default)]
            year: i32,
            #[serde(default)]
            locales: Vec<String>,
        }
        #[derive(Deserialize)]
        struct SearchResp {
            #[serde(default)]
            result: Vec<KaaCandidate>,
        }

        let titles = media.titles();
        let mut seen_queries = HashSet::new();
        let mut seen_slugs = HashSet::new();
        let mut best: Option<KaaCandidate> = None;
        let mut best_score = 0.0_f64;
        let mut second_score = 0.0_f64;

        for raw in titles.iter().take(4) {
            let cleaned = normalize_search_words(raw);
            let words: Vec<&str> = cleaned.split_whitespace().collect();
            let queries: Vec<String> = if words.len() > 3 {
                vec![words[..2].join(" "), words[..3].join(" ")]
            } else {
                vec![cleaned]
            };
            for q in queries {
                if q.chars().count() < 3 || !seen_queries.insert(normalized(&q)) {
                    continue;
                }
                let url = endpoint(&self.base, "/api/fsearch");
                let body = serde_json::json!({ "page": 1, "query": q });
                let Ok(res) = post_json::<_, SearchResp>(&self.http, &url, &body, None).await
                else {
                    continue;
                };
                for cand in res.result {
                    if cand.slug.is_empty() || !seen_slugs.insert(cand.slug.clone()) {
                        continue;
                    }
                    let title = if !cand.title_en.is_empty() {
                        &cand.title_en
                    } else {
                        &cand.title
                    };
                    let mut score = dice_score(&titles, title);
                    if media.year() > 0 && cand.year > 0 {
                        match (media.year() - cand.year).abs() {
                            0 => score = (score * 1.2).min(1.0),
                            1 => score *= 0.8,
                            _ => score *= 0.5,
                        }
                    }
                    let is_movie = cand.kind.eq_ignore_ascii_case("movie");
                    if (media.format_str() == "MOVIE") != is_movie {
                        score *= 0.25;
                    }
                    if score > best_score {
                        second_score = best_score;
                        best_score = score;
                        best = Some(cand);
                    } else if score > second_score {
                        second_score = score;
                    }
                }
            }
        }

        let Some(best_cand) = best else {
            return Err(AnimeError::Unavailable(
                "KAA: no unambiguous title match".into(),
            ));
        };
        if best_score < 0.6 || (second_score > 0.0 && best_score - second_score < 0.08) {
            return Err(AnimeError::Unavailable(
                "KAA: no unambiguous title match".into(),
            ));
        }

        #[derive(Deserialize)]
        struct ShowInfo {
            #[serde(default)]
            locales: Vec<String>,
            #[serde(default, rename = "type")]
            kind: String,
            #[serde(default)]
            watch_uri: String,
        }
        let show_url = build_url(&self.base, &["api", "show", &best_cand.slug], &[])?;
        let info: ShowInfo = get_json(&self.http, &show_url).await?;
        if audio == AudioEdition::Dub
            && !info.locales.iter().any(|l| l == "en-US")
            && !best_cand.locales.iter().any(|l| l == "en-US")
        {
            return Err(AnimeError::Unavailable("KAA has no English dub".into()));
        }

        #[derive(Deserialize)]
        struct EpItem {
            #[serde(default)]
            episode_number: i32,
            #[serde(default)]
            slug: String,
        }
        #[derive(Deserialize)]
        struct PageItem {
            #[serde(default)]
            eps: Vec<i32>,
        }
        #[derive(Deserialize)]
        struct FirstEps {
            #[serde(default)]
            result: Vec<EpItem>,
            #[serde(default)]
            pages: Vec<PageItem>,
        }
        #[derive(Deserialize)]
        struct NextEps {
            #[serde(default)]
            result: Vec<EpItem>,
        }

        let eps_url = build_url(
            &self.base,
            &["api", "show", &best_cand.slug, "episodes"],
            &[("ep", "1"), ("lang", "ja-JP")],
        )?;
        let first: FirstEps = get_json(&self.http, &eps_url).await?;

        let find_slug = |items: &[EpItem]| -> Option<String> {
            items
                .iter()
                .find(|it| it.episode_number == episode && !it.slug.is_empty())
                .map(|it| format!("ep-{episode}-{}", it.slug))
        };

        let mut episode_slug = find_slug(&first.result).unwrap_or_default();
        if episode_slug.is_empty() {
            for page in first.pages {
                let Some(&first_ep) = page.eps.first() else {
                    continue;
                };
                if episode < first_ep {
                    continue;
                }
                let ep_param = first_ep.to_string();
                let Ok(page_url) = build_url(
                    &self.base,
                    &["api", "show", &best_cand.slug, "episodes"],
                    &[("ep", &ep_param), ("lang", "ja-JP")],
                ) else {
                    continue;
                };
                if let Ok(next) = get_json::<NextEps>(&self.http, &page_url).await {
                    if let Some(found) = find_slug(&next.result) {
                        episode_slug = found;
                        break;
                    }
                }
            }
        }
        if episode_slug.is_empty() && info.kind.eq_ignore_ascii_case("movie") {
            episode_slug = capture_first(movie_ep_re, &info.watch_uri);
        }
        if episode_slug.is_empty() {
            return Err(AnimeError::Unavailable(format!(
                "KAA episode {episode} is unavailable"
            )));
        }

        #[derive(Deserialize)]
        struct ServerItem {
            #[serde(default)]
            src: String,
        }
        #[derive(Deserialize)]
        struct ServersResp {
            #[serde(default)]
            servers: Vec<ServerItem>,
        }
        let srv_url = build_url(
            &self.base,
            &["api", "show", &best_cand.slug, "episode", &episode_slug],
            &[],
        )?;
        let servers: ServersResp = get_json(&self.http, &srv_url).await?;

        for srv in servers.servers {
            let Ok(u) = Url::parse(&srv.src) else {
                continue;
            };
            let Some(id) = u
                .query_pairs()
                .find(|(k, _)| k == "id")
                .map(|(_, v)| v.into_owned())
                .filter(|v| !v.is_empty())
            else {
                continue;
            };
            let hls = build_url("https://hls.krussdomi.com", &["manifest", &id, "master.m3u8"], &[])?;
            let mut headers = HashMap::new();
            headers.insert("Referer".to_string(), "https://krussdomi.com/".to_string());
            return Ok(AnimeStream {
                url: hls,
                referer: "https://krussdomi.com/".to_string(),
                headers,
                mime_type: MIME_HLS.to_string(),
                subtitles: Vec::new(),
                skip_ranges: SkipRanges::default(),
                chapter_url: None,
                provider: self.name().to_string(),
                failed_providers: Vec::new(),
                ..Default::default()
            });
        }

        Err(AnimeError::Unavailable(format!(
            "KAA has no direct stream for episode {episode}"
        )))
    }

    async fn resolve_anidbapp(
        &self,
        media: &Media,
        episode: i32,
        audio: AudioEdition,
    ) -> Result<AnimeStream, AnimeError> {
        static ITEM_RE: OnceLock<Regex> = OnceLock::new();
        static SLUG_RE: OnceLock<Regex> = OnceLock::new();
        static AL_RE: OnceLock<Regex> = OnceLock::new();
        static MAL_RE: OnceLock<Regex> = OnceLock::new();

        let item_re =
            ITEM_RE.get_or_init(|| Regex::new(r"(?is)<a\b[^>]*data-search-item[^>]*>.*?</a>").unwrap());
        let slug_re = SLUG_RE.get_or_init(|| Regex::new(r"^/anime/([^/?#]+)").unwrap());
        let al_re =
            AL_RE.get_or_init(|| Regex::new(r"(?i)https?://(?:www\.)?anilist\.co/anime/(\d+)").unwrap());
        let mal_re = MAL_RE
            .get_or_init(|| Regex::new(r"(?i)https?://(?:www\.)?myanimelist\.net/anime/(\d+)").unwrap());

        let home_ref = endpoint(&self.base, "/home");
        let hdrs = headers_with_referer(&home_ref);
        let mut seen_queries = HashSet::new();
        let mut candidate_slugs = Vec::new();
        let mut seen_slugs = HashSet::new();

        for title in media.titles() {
            let short = title
                .split_whitespace()
                .take(4)
                .collect::<Vec<_>>()
                .join(" ");
            for q in [title, short] {
                let key = normalized(&q);
                if q.is_empty() || key.is_empty() || !seen_queries.insert(key) {
                    continue;
                }
                let Ok(url) =
                    build_endpoint_query(&self.base, "/search/suggestions", &[("q", &q)])
                else {
                    continue;
                };
                let Ok(bytes) =
                    request_bytes(&self.http, Method::GET, &url, None, Some(&hdrs)).await
                else {
                    continue;
                };
                let page = String::from_utf8_lossy(&bytes);
                for mat in item_re.find_iter(&page) {
                    let mut href = html_attr(mat.as_str(), "href");
                    if let Ok(parsed) = Url::parse(&href) {
                        href = parsed.path().to_string();
                    }
                    let slug = capture_first(slug_re, &href);
                    if !slug.is_empty() && seen_slugs.insert(slug.clone()) {
                        candidate_slugs.push(slug);
                    }
                }
            }
        }

        let mut selected = String::new();
        for slug in candidate_slugs {
            let Ok(url) = build_url(&self.base, &["anime", &slug], &[]) else {
                continue;
            };
            let Ok(bytes) = request_bytes(&self.http, Method::GET, &url, None, Some(&hdrs)).await
            else {
                continue;
            };
            let html = String::from_utf8_lossy(&bytes);
            let al_id = capture_first(al_re, &html);
            let mal_id = capture_first(mal_re, &html);
            let id_matches = al_id == media.id.to_string()
                || (al_id.is_empty() && media.mal_id() > 0 && mal_id == media.mal_id().to_string());
            if id_matches {
                if !selected.is_empty() && selected != slug {
                    return Err(AnimeError::Unavailable(
                        "AniDB.app: ambiguous external ID match".into(),
                    ));
                }
                selected = slug;
            }
        }
        if selected.is_empty() {
            return Err(AnimeError::Unavailable(
                "AniDB.app: no AniList/MAL identity match".into(),
            ));
        }

        let site_id: i32 = capture_first(re_trailing_digits(), &selected)
            .parse()
            .unwrap_or(0);
        if site_id < 1 {
            return Err(AnimeError::Unavailable("AniDB.app: invalid site ID".into()));
        }

        #[derive(Deserialize)]
        struct EpMeta {
            #[serde(default)]
            id: i32,
        }
        #[derive(Deserialize)]
        struct EpsResp {
            #[serde(default)]
            episodes: HashMap<String, EpMeta>,
        }
        let eps_url = endpoint(
            &self.base,
            &format!("/api/frontend/anime/{site_id}/episodes"),
        );
        let eps: EpsResp = get_json(&self.http, &eps_url).await?;
        let (_, source_ep) = episode_offset(&eps.episodes, media.aired(), episode);
        if source_ep < 1 {
            return Err(AnimeError::Unavailable(format!(
                "AniDB.app: episode {episode} unavailable"
            )));
        }
        let Some(selected_ep) = eps.episodes.get(&source_ep.to_string()).filter(|e| e.id > 0)
        else {
            return Err(AnimeError::Unavailable(
                "AniDB.app: episode metadata missing".into(),
            ));
        };

        #[derive(Deserialize)]
        struct LangItem {
            #[serde(default)]
            code: String,
            #[serde(default)]
            name: String,
            #[serde(default)]
            embed_url: String,
        }
        #[derive(Deserialize)]
        struct LangsResp {
            #[serde(default)]
            languages: Vec<LangItem>,
        }
        let langs_url = endpoint(
            &self.base,
            &format!("/api/frontend/episode/{}/languages", selected_ep.id),
        );
        let langs: LangsResp = get_json(&self.http, &langs_url).await?;

        let want: &[&str] = match audio {
            AudioEdition::Sub => &["sub", "jpn", "ja", "japanese"],
            AudioEdition::Dub => &["dub", "eng", "en", "english"],
        };
        let base_ref = format!("{}/", self.base.trim_end_matches('/'));
        let embed_hdrs = headers_with_referer(&base_ref);

        for lang in langs.languages {
            let code_l = lang.code.to_ascii_lowercase();
            let name_l = lang.name.to_ascii_lowercase();
            if (!want.contains(&code_l.as_str()) && !want.contains(&name_l.as_str()))
                || !valid_url(&lang.embed_url)
            {
                continue;
            }
            let Ok(bytes) =
                request_bytes(&self.http, Method::GET, &lang.embed_url, None, Some(&embed_hdrs))
                    .await
            else {
                continue;
            };
            let page = String::from_utf8_lossy(&bytes);
            let hls = hls_from_html(&page);
            if valid_url(&hls) {
                return Ok(AnimeStream {
                    url: hls,
                    referer: origin_with_slash(&lang.embed_url),
                    headers: HashMap::new(),
                    mime_type: MIME_HLS.to_string(),
                    subtitles: Vec::new(),
                    skip_ranges: SkipRanges::default(),
                    chapter_url: None,
                    provider: self.name().to_string(),
                    failed_providers: Vec::new(),
                    ..Default::default()
                });
            }
        }

        Err(AnimeError::Unavailable(format!(
            "AniDB.app: no direct {} stream for episode {episode}",
            audio.as_str()
        )))
    }

    async fn resolve_animenosub(
        &self,
        media: &Media,
        episode: i32,
        audio: AudioEdition,
    ) -> Result<AnimeStream, AnimeError> {
        static SLUG_RE: OnceLock<Regex> = OnceLock::new();
        static LI_RE: OnceLock<Regex> = OnceLock::new();
        static EPL_NUM_RE: OnceLock<Regex> = OnceLock::new();
        static HREF_RE: OnceLock<Regex> = OnceLock::new();
        static ABS_HREF_RE: OnceLock<Regex> = OnceLock::new();
        static OPT_RE: OnceLock<Regex> = OnceLock::new();
        static SRC_RE: OnceLock<Regex> = OnceLock::new();

        let slug_re = SLUG_RE.get_or_init(|| Regex::new(r"/anime/([^/?#]+)/?$").unwrap());
        let li_re =
            LI_RE.get_or_init(|| Regex::new(r#"(?is)<li\b[^>]*data-index="\d+"[^>]*>.*?</li>"#).unwrap());
        let epl_num_re = EPL_NUM_RE
            .get_or_init(|| Regex::new(r#"(?is)<div\s+class=["']epl-num["'][^>]*>([^<]+)"#).unwrap());
        let href_re = HREF_RE.get_or_init(|| Regex::new(r#"(?is)<a\s+href=["']([^"']+)"#).unwrap());
        let abs_href_re =
            ABS_HREF_RE.get_or_init(|| Regex::new(r#"(?is)<a\s+href=["'](https?://[^"']+)"#).unwrap());
        let opt_re = OPT_RE
            .get_or_init(|| Regex::new(r#"(?is)<option\s+value=["']([A-Za-z0-9+/=]+)["'][^>]*>"#).unwrap());
        let src_re = SRC_RE.get_or_init(|| Regex::new(r#"(?is)src=["']([^"']+)"#).unwrap());

        let base_ref = format!("{}/", self.base.trim_end_matches('/'));
        let ajax_url = endpoint(&self.base, "/wp-admin/admin-ajax.php");
        let mut matched_slugs = HashSet::new();

        #[derive(Deserialize)]
        struct PostItem {
            #[serde(default)]
            post_link: String,
            #[serde(default)]
            post_title: String,
        }
        #[derive(Deserialize)]
        struct AnimeGroup {
            #[serde(default)]
            all: Vec<PostItem>,
        }
        #[derive(Deserialize)]
        struct SearchResp {
            #[serde(default)]
            anime: Vec<AnimeGroup>,
        }

        for query in media.titles().into_iter().take(5) {
            if query.trim().is_empty() {
                continue;
            }
            let form_body = url::form_urlencoded::Serializer::new(String::new())
                .append_pair("action", "ts_ac_do_search")
                .append_pair("ts_ac_query", &query)
                .finish();
            let Ok(bytes) = post_form(&self.http, &ajax_url, &form_body, &base_ref).await else {
                continue;
            };
            let Ok(resp) = serde_json::from_slice::<SearchResp>(&bytes) else {
                continue;
            };
            for group in resp.anime {
                for item in group.all {
                    let slug = capture_first(slug_re, &item.post_link);
                    if !slug.is_empty()
                        && !normalized(&item.post_title).is_empty()
                        && matches_media(media, &[item.post_title])
                    {
                        matched_slugs.insert(slug);
                    }
                }
            }
        }

        if matched_slugs.len() != 1 {
            return Err(AnimeError::Unavailable(
                "AnimeNoSub: no unique exact title match".into(),
            ));
        }
        let slug = matched_slugs.into_iter().next().unwrap();
        let show_url = format!("{}/", build_url(&self.base, &["anime", &slug], &[])?);
        let hdrs = headers_with_referer(&base_ref);
        let page_bytes = request_bytes(&self.http, Method::GET, &show_url, None, Some(&hdrs)).await?;
        let page_text = String::from_utf8_lossy(&page_bytes);

        for mat in li_re.find_iter(&page_text) {
            let item = mat.as_str();
            let num: i32 = plain(&capture_first(epl_num_re, item))
                .parse()
                .unwrap_or(0);
            let raw_href = capture_first(href_re, item).to_ascii_lowercase();
            let is_dub = raw_href.contains("-dub");
            if num != episode || is_dub != (audio == AudioEdition::Dub) {
                continue;
            }
            let ep_url = capture_first(abs_href_re, item);
            if ep_url.is_empty() {
                continue;
            }
            let Ok(ep_bytes) =
                request_bytes(&self.http, Method::GET, &ep_url, None, Some(&hdrs)).await
            else {
                continue;
            };
            let ep_page = String::from_utf8_lossy(&ep_bytes);
            for caps in opt_re.captures_iter(&ep_page) {
                let Ok(decoded) = base64_decode_loose(&caps[1]) else {
                    continue;
                };
                let embed = capture_first(src_re, &decoded);
                if !valid_url(&embed) {
                    continue;
                }
                let Ok(stream_bytes) =
                    request_bytes(&self.http, Method::GET, &embed, None, Some(&hdrs)).await
                else {
                    continue;
                };
                let stream_page = String::from_utf8_lossy(&stream_bytes);
                let hls = hls_from_html(&stream_page);
                if valid_url(&hls) {
                    return Ok(AnimeStream {
                        url: hls,
                        referer: origin_with_slash(&embed),
                        headers: HashMap::new(),
                        mime_type: MIME_HLS.to_string(),
                        subtitles: Vec::new(),
                        skip_ranges: SkipRanges::default(),
                        chapter_url: None,
                        provider: self.name().to_string(),
                        failed_providers: Vec::new(),
                        ..Default::default()
                    });
                }
            }
        }

        Err(AnimeError::Unavailable(format!(
            "AnimeNoSub: direct {} stream not found for episode {episode}",
            audio.as_str()
        )))
    }

    async fn onsen_session(&self, force: bool) -> Result<AnimeOnsenSession, AnimeError> {
        {
            if let Ok(mut guard) = self.onsen_session.lock() {
                if force {
                    *guard = None;
                }
                if let Some(existing) = guard.as_ref() {
                    return Ok(existing.clone());
                }
            }
        }

        let target = format!("{}/", self.base.trim_end_matches('/'));
        let (body, cookies) = get_with_cookies(&self.http, &target).await?;
        let raw_cookie = cookies
            .get("ao.session")
            .filter(|v| !v.is_empty())
            .ok_or_else(|| AnimeError::Unavailable("AnimeOnsen session cookie missing".into()))?;

        // Percent-decode cookie value before base64 decoding.
        let unescaped = url::form_urlencoded::parse(format!("k={raw_cookie}").as_bytes())
            .next()
            .map(|(_, v)| v.into_owned())
            .unwrap_or_else(|| raw_cookie.clone());
        let mut decoded = STANDARD
            .decode(unescaped.trim())
            .or_else(|_| STANDARD_NO_PAD.decode(unescaped.trim()))
            .map_err(|_| AnimeError::Unavailable("AnimeOnsen session token invalid".into()))?;
        if decoded.is_empty() {
            return Err(AnimeError::Unavailable(
                "AnimeOnsen session token empty".into(),
            ));
        }
        for b in &mut decoded {
            *b = b.wrapping_add(1);
        }
        let token = String::from_utf8(decoded)
            .map_err(|_| AnimeError::Unavailable("AnimeOnsen session token invalid utf8".into()))?;

        let html = String::from_utf8_lossy(&body);
        let api_origin_raw = meta_content(&html, "ao-api-origin");
        let search_origin_raw = meta_content(&html, "ao-search-origin");
        let search_token = meta_content(&html, "ao-search-token");
        if api_origin_raw.is_empty() || search_origin_raw.is_empty() || search_token.is_empty() {
            return Err(AnimeError::Unavailable(
                "AnimeOnsen session metadata missing".into(),
            ));
        }
        let api_origin = origin_with_slash(&api_origin_raw)
            .trim_end_matches('/')
            .to_string();
        let search_origin = origin_with_slash(&search_origin_raw)
            .trim_end_matches('/')
            .to_string();
        if api_origin.is_empty() || search_origin.is_empty() {
            return Err(AnimeError::Unavailable(
                "AnimeOnsen origin invalid".into(),
            ));
        }

        let session = AnimeOnsenSession {
            token,
            api_origin,
            search_origin,
            search_token,
        };
        if let Ok(mut guard) = self.onsen_session.lock() {
            *guard = Some(session.clone());
        }
        Ok(session)
    }

    async fn onsen_request<T: DeserializeOwned>(
        &self,
        target: &str,
        mut headers: HashMap<String, String>,
        body: Option<Vec<u8>>,
    ) -> Result<T, AnimeError> {
        let method = if body.is_some() {
            Method::POST
        } else {
            Method::GET
        };
        for attempt in 0..2 {
            let mut hdr_map = HeaderMap::new();
            hdr_map.insert(USER_AGENT, HeaderValue::from_static(USER_AGENT_STR));
            hdr_map.insert(
                ACCEPT,
                HeaderValue::from_static("application/json, text/plain, */*"),
            );
            for (k, v) in &headers {
                if let (Ok(name), Ok(val)) = (
                    HeaderName::from_bytes(k.as_bytes()),
                    HeaderValue::from_str(v),
                ) {
                    hdr_map.insert(name, val);
                }
            }
            let mut req = self
                .http
                .request(method.clone(), target)
                .timeout(Duration::from_secs(8))
                .headers(hdr_map);
            if let Some(ref b) = body {
                req = req.body(b.clone());
            }
            let mut res = req
                .send()
                .await
                .map_err(|e| AnimeError::Upstream(e.to_string()))?;
            let status = res.status().as_u16();
            if (status == 401 || status == 403) && attempt == 0 {
                let refreshed = self.onsen_session(true).await?;
                let bearer = if target.contains("/multi-search") {
                    refreshed.search_token
                } else {
                    refreshed.token
                };
                headers.insert("Authorization".to_string(), format!("Bearer {bearer}"));
                continue;
            }
            if !(200..300).contains(&status) {
                return Err(AnimeError::UpstreamStatus(status));
            }
            let bytes = read_bounded_body(&mut res).await?;
            return serde_json::from_slice(&bytes)
                .map_err(|e| AnimeError::Upstream(format!("AnimeOnsen decode: {e}")));
        }
        Err(AnimeError::Unavailable(
            "AnimeOnsen authorization retry failed".into(),
        ))
    }

    async fn resolve_animeonsen(
        &self,
        media: &Media,
        episode: i32,
        audio: AudioEdition,
    ) -> Result<AnimeStream, AnimeError> {
        if audio != AudioEdition::Sub {
            return Err(AnimeError::Unavailable(
                "AnimeOnsen only provides subtitled audio".into(),
            ));
        }
        let session = self.onsen_session(false).await?;
        let base_origin = self.base.trim_end_matches('/');
        let base_ref = format!("{base_origin}/");

        let titles = media.titles();
        let mut seen_queries = HashSet::new();
        let mut candidates: HashMap<String, serde_json::Map<String, serde_json::Value>> =
            HashMap::new();

        for title in titles.iter().take(8) {
            let norm_q = normalize_search_words(title);
            for query in [title.as_str(), norm_q.as_str()] {
                let key = normalized(query);
                if key.is_empty() || !seen_queries.insert(key) {
                    continue;
                }
                let payload = serde_json::json!({
                    "queries": [{ "indexUid": "content", "q": query, "limit": 20 }]
                });
                let body = serde_json::to_vec(&payload).unwrap_or_default();
                let mut hdrs = HashMap::new();
                hdrs.insert(
                    "Authorization".to_string(),
                    format!("Bearer {}", session.search_token),
                );
                hdrs.insert("Origin".to_string(), base_origin.to_string());
                hdrs.insert("Referer".to_string(), base_ref.clone());
                hdrs.insert("Content-Type".to_string(), "application/json".to_string());

                #[derive(Deserialize)]
                struct SearchGroup {
                    #[serde(default)]
                    hits: Vec<serde_json::Map<String, serde_json::Value>>,
                }
                #[derive(Deserialize)]
                struct SearchResp {
                    #[serde(default)]
                    results: Vec<SearchGroup>,
                }
                let target = format!("{}/multi-search", session.search_origin);
                let Ok(res) = self
                    .onsen_request::<SearchResp>(&target, hdrs, Some(body))
                    .await
                else {
                    continue;
                };
                for group in res.results {
                    for hit in group.hits {
                        let id = hit
                            .get("content_id")
                            .and_then(|v| match v {
                                serde_json::Value::String(s) => Some(s.clone()),
                                serde_json::Value::Number(n) => Some(n.to_string()),
                                _ => None,
                            })
                            .unwrap_or_default();
                        if !id.is_empty() {
                            candidates.insert(id, hit);
                        }
                    }
                }
            }
        }

        let mut valid: Vec<(String, f64)> = Vec::new();
        for (id, hit) in candidates {
            #[derive(Deserialize)]
            struct VideoMeta {
                #[serde(default)]
                mal_id: i32,
                #[serde(default)]
                total_episodes: i32,
                #[serde(default)]
                is_movie: bool,
            }
            #[derive(Deserialize)]
            struct VideoProbe {
                #[serde(default)]
                metadata: Option<VideoMeta>,
            }
            let Ok(probe_url) = build_url(&session.api_origin, &["v4", "content", &id, "video", "1"], &[])
            else {
                continue;
            };
            let mut hdrs = HashMap::new();
            hdrs.insert(
                "Authorization".to_string(),
                format!("Bearer {}", session.token),
            );
            hdrs.insert("Origin".to_string(), base_origin.to_string());
            hdrs.insert("Referer".to_string(), base_ref.clone());
            let Ok(probe) = self.onsen_request::<VideoProbe>(&probe_url, hdrs, None).await else {
                continue;
            };
            let Some(meta) = probe.metadata else {
                continue;
            };
            if (media.format_str() == "MOVIE") != meta.is_movie {
                continue;
            }
            if media.mal_id() > 0 && meta.mal_id != media.mal_id() {
                continue;
            }
            let cand_title = hit
                .get("content_title_en")
                .and_then(|v| v.as_str())
                .filter(|s| !s.is_empty())
                .or_else(|| hit.get("content_title").and_then(|v| v.as_str()))
                .unwrap_or("");
            let mut score = dice_score(&titles, cand_title);
            if meta.total_episodes > 0 && media.aired() > 1 {
                let ratio = (meta.total_episodes.min(media.aired()) as f64)
                    / (meta.total_episodes.max(media.aired()) as f64);
                score = score * 0.8 + ratio * 0.2;
            }
            valid.push((id, score));
        }

        if valid.is_empty() {
            return Err(AnimeError::Unavailable(
                "AnimeOnsen: no identity-verified title match".into(),
            ));
        }
        valid.sort_by(|a, b| b.1.partial_cmp(&a.1).unwrap_or(std::cmp::Ordering::Equal));
        if media.mal_id() == 0
            && (valid[0].1 < 0.82 || (valid.len() > 1 && valid[0].1 - valid[1].1 < 0.08))
        {
            return Err(AnimeError::Unavailable(
                "AnimeOnsen: ambiguous title match".into(),
            ));
        }
        let chosen_id = &valid[0].0;

        let mut api_hdrs = HashMap::new();
        api_hdrs.insert(
            "Authorization".to_string(),
            format!("Bearer {}", session.token),
        );
        api_hdrs.insert("Origin".to_string(), base_origin.to_string());
        api_hdrs.insert("Referer".to_string(), base_ref.clone());

        let eps_url = build_url(&session.api_origin, &["v4", "content", chosen_id, "episodes"], &[])?;
        let episodes: HashMap<String, serde_json::Value> =
            self.onsen_request(&eps_url, api_hdrs.clone(), None).await?;
        let ep_key = episode.to_string();
        if !episodes.contains_key(&ep_key) {
            return Err(AnimeError::Unavailable(format!(
                "AnimeOnsen episode {episode} unavailable"
            )));
        }

        #[derive(Deserialize)]
        struct VideoUri {
            #[serde(default)]
            stream: String,
            #[serde(default)]
            subtitles: HashMap<String, String>,
        }
        #[derive(Deserialize)]
        struct VideoMetadata {
            #[serde(default)]
            episode: serde_json::Value,
            #[serde(default)]
            subtitles: HashMap<String, String>,
        }
        #[derive(Deserialize)]
        struct VideoResp {
            #[serde(default)]
            uri: Option<VideoUri>,
            #[serde(default)]
            metadata: Option<VideoMetadata>,
        }

        let vid_url = build_url(
            &session.api_origin,
            &["v4", "content", chosen_id, "video", &ep_key],
            &[],
        )?;
        let video: VideoResp = self.onsen_request(&vid_url, api_hdrs, None).await?;
        let uri = video
            .uri
            .ok_or_else(|| AnimeError::Unavailable("AnimeOnsen missing video URI".into()))?;
        if !is_hls(&uri.stream) && !is_mp4(&uri.stream) {
            return Err(AnimeError::Unavailable(
                "AnimeOnsen returned a non-HLS/MP4 stream".into(),
            ));
        }

        let mut stream_headers = HashMap::new();
        stream_headers.insert(
            "Authorization".to_string(),
            format!("Bearer {}", session.token),
        );

        let mut skip_ranges = SkipRanges::default();
        let mut sub_labels: HashMap<String, String> = HashMap::new();
        if let Some(meta) = video.metadata {
            sub_labels = meta.subtitles;
            if let Some(items) = meta.episode.as_array() {
                for item in items {
                    let start = json_skip_number(item.get("skipIntro_s"));
                    let end = json_skip_number(item.get("skipIntro_e"));
                    if let Some(seg) = SkipSegment::from_seconds(start, end, "provider") {
                        skip_ranges.intro = Some(seg);
                        break;
                    }
                }
            }
        }

        let mut subs = Vec::new();
        for (code, raw_url) in uri.subtitles {
            if !valid_url(&raw_url) {
                continue;
            }
            let label = sub_labels
                .get(&code)
                .filter(|s| !s.is_empty())
                .cloned()
                .unwrap_or_else(|| code.clone());
            subs.push(AnimeSubtitle {
                url: raw_url,
                label,
                default: code == "en-US",
                language: code,
                mime_type: "text/vtt".to_string(),
            });
        }

        Ok(AnimeStream {
            mime_type: stream_mime("", &uri.stream).to_string(),
            url: uri.stream,
            referer: base_ref,
            headers: stream_headers,
            subtitles: subs,
            skip_ranges,
            chapter_url: None,
            provider: self.name().to_string(),
            failed_providers: Vec::new(),
            ..Default::default()
        })
    }
}

pub fn episode_offset<T>(items: &HashMap<String, T>, expected: i32, requested: i32) -> (i32, i32) {
    if requested < 1 || (expected > 0 && requested > expected) {
        return (0, 0);
    }
    if items.contains_key(&requested.to_string()) {
        return (0, requested);
    }
    if expected < 1 {
        return (0, 0);
    }
    let mut min_num = 0i32;
    let mut max_num = 0i32;
    for raw in items.keys() {
        let Ok(n) = raw.parse::<i32>() else {
            continue;
        };
        if n < 1 {
            continue;
        }
        if min_num == 0 || n < min_num {
            min_num = n;
        }
        if n > max_num {
            max_num = n;
        }
    }
    if min_num > 1 && max_num - min_num + 1 >= expected {
        let source_num = requested + min_num - 1;
        if items.contains_key(&source_num.to_string()) {
            return (min_num - 1, source_num);
        }
    }
    (0, 0)
}

impl AnimeProvider for ReferenceProvider {
    fn name(&self) -> &str {
        self.kind.as_str()
    }

    fn label(&self) -> &str {
        self.kind.label()
    }

    fn supports_dub(&self) -> bool {
        self.kind.supports_dub()
    }

    fn resolve<'a>(
        &'a self,
        media: &'a Media,
        episode: i32,
        audio: AudioEdition,
    ) -> BoxFuture<'a, Result<AnimeStream, AnimeError>> {
        Box::pin(async move {
            match self.kind {
                ReferenceKind::AniKoto => self.resolve_anikoto(media, episode, audio).await,
                ReferenceKind::AniBD => self.resolve_anibd(media, episode, audio).await,
                ReferenceKind::Senshi => self.resolve_senshi(media, episode, audio).await,
                ReferenceKind::Kaa => self.resolve_kaa(media, episode, audio).await,
                ReferenceKind::AnimeDunya => self.resolve_animedunya(media, episode, audio).await,
                ReferenceKind::AniDBApp => self.resolve_anidbapp(media, episode, audio).await,
                ReferenceKind::AnimeNoSub => self.resolve_animenosub(media, episode, audio).await,
                ReferenceKind::AnimeOnsen => self.resolve_animeonsen(media, episode, audio).await,
                ReferenceKind::AniWaves => self.resolve_aniwaves(media, episode, audio).await,
            }
        })
    }

    fn fetch_episode_skips<'a>(&'a self, mal_id: i32, episode: i32) -> BoxFuture<'a, SkipRanges> {
        Box::pin(async move {
            if self.kind != ReferenceKind::Senshi || mal_id < 1 {
                return SkipRanges::default();
            }
            #[derive(Deserialize)]
            struct EpSkip {
                #[serde(flatten)]
                skips: SkipFields,
                #[serde(default)]
                ep_id: WireId,
            }
            let url = endpoint(&self.base, &format!("/episodes/{mal_id}"));
            let Ok(bytes) = request_bytes_timeout(
                &self.http,
                Method::GET,
                &url,
                None,
                None,
                Duration::from_secs(2),
            )
            .await
            else {
                return SkipRanges::default();
            };
            let Ok(episodes) = serde_json::from_slice::<Vec<EpSkip>>(&bytes) else {
                return SkipRanges::default();
            };
            for item in episodes {
                if item.ep_id.0 == episode.to_string() {
                    return item.skips.to_ranges();
                }
            }
            SkipRanges::default()
        })
    }
}
