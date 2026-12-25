use std::collections::HashMap;
use std::fmt;

use serde::{Deserialize, Deserializer, Serialize};
use thiserror::Error;
use url::Url;

pub const MIME_HLS: &str = "application/x-mpegURL";
pub const MIME_MP4: &str = "video/mp4";

#[derive(Debug, Error)]
pub enum AnimeError {
    #[error("{0}")]
    InvalidArgument(String),
    #[error("anime title not found: {0}")]
    NotFound(String),
    #[error("anime: providers timed out for episode {0}")]
    Timeout(i32),
    #[error("{0}")]
    Unavailable(String),
    #[error("upstream HTTP {0}")]
    UpstreamStatus(u16),
    #[error("{0}")]
    Upstream(String),
}

impl AnimeError {
    pub fn is_timeout(&self) -> bool {
        matches!(self, AnimeError::Timeout(_))
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum AudioEdition {
    Sub,
    Dub,
}

impl AudioEdition {
    pub fn as_str(self) -> &'static str {
        match self {
            AudioEdition::Sub => "sub",
            AudioEdition::Dub => "dub",
        }
    }

    pub fn parse(raw: &str) -> Option<Self> {
        match raw.trim() {
            "sub" => Some(AudioEdition::Sub),
            "dub" => Some(AudioEdition::Dub),
            _ => None,
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            AudioEdition::Sub => "Subtitled",
            AudioEdition::Dub => "English dub",
        }
    }
}

impl fmt::Display for AudioEdition {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.as_str())
    }
}

/// Parses a canonical positive decimal AniList title ID (`"1"`, `"101921"`).
pub fn parse_title_id(raw: &str) -> Result<i32, AnimeError> {
    let (id, _, _) = parse_canonical_id(raw, 1)?;
    Ok(id)
}

/// Parses a canonical anime season ID (`"<anilist_id>:<sub|dub>"`).
pub fn parse_season_id(raw: &str) -> Result<(i32, AudioEdition), AnimeError> {
    let (id, audio, _) = parse_canonical_id(raw, 2)?;
    Ok((id, audio))
}

/// Parses a canonical anime episode/content ID (`"<anilist_id>:<sub|dub>:<episode>"`).
pub fn parse_episode_id(raw: &str) -> Result<(i32, AudioEdition, i32), AnimeError> {
    parse_canonical_id(raw, 3)
}

fn parse_canonical_id(raw: &str, expected_parts: usize) -> Result<(i32, AudioEdition, i32), AnimeError> {
    let parts: Vec<&str> = raw.split(':').collect();
    if parts.len() != expected_parts {
        return Err(AnimeError::InvalidArgument(format!(
            "invalid anime ID: {raw}"
        )));
    }
    let id_str = parts[0];
    if id_str.is_empty() || !id_str.bytes().all(|b| b.is_ascii_digit()) {
        return Err(AnimeError::InvalidArgument("invalid AniList ID".into()));
    }
    let id: i32 = id_str
        .parse()
        .map_err(|_| AnimeError::InvalidArgument("invalid AniList ID".into()))?;
    if id < 1 {
        return Err(AnimeError::InvalidArgument("invalid AniList ID".into()));
    }

    let mut audio = AudioEdition::Sub;
    let mut ep = 1i32;

    if expected_parts > 1 {
        audio = AudioEdition::parse(parts[1])
            .ok_or_else(|| AnimeError::InvalidArgument("invalid anime audio".into()))?;
    }
    if expected_parts > 2 {
        let ep_str = parts[2];
        if ep_str.is_empty() || !ep_str.bytes().all(|b| b.is_ascii_digit()) {
            return Err(AnimeError::InvalidArgument("invalid anime episode".into()));
        }
        ep = ep_str
            .parse()
            .map_err(|_| AnimeError::InvalidArgument("invalid anime episode".into()))?;
        if ep < 1 {
            return Err(AnimeError::InvalidArgument("invalid anime episode".into()));
        }
    }

    Ok((id, audio, ep))
}

/// Accepts JSON strings, integers, floats, or null as a string ID (mirrors Go `wireID`).
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct WireId(pub String);

impl<'de> Deserialize<'de> for WireId {
    fn deserialize<D>(deserializer: D) -> Result<Self, D::Error>
    where
        D: Deserializer<'de>,
    {
        let value = serde_json::Value::deserialize(deserializer)?;
        let text = match value {
            serde_json::Value::Null => String::new(),
            serde_json::Value::String(s) => s,
            serde_json::Value::Number(n) => n.to_string(),
            serde_json::Value::Bool(b) => b.to_string(),
            _ => String::new(),
        };
        Ok(WireId(text))
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MediaTitle {
    #[serde(default)]
    pub english: Option<String>,
    #[serde(default)]
    pub romaji: Option<String>,
    #[serde(default)]
    pub native: Option<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MediaCoverImage {
    #[serde(default)]
    pub extra_large: Option<String>,
    #[serde(default)]
    pub large: Option<String>,
    #[serde(default)]
    pub medium: Option<String>,
}

impl MediaCoverImage {
    /// Returns the highest-quality valid poster URL available (`extraLarge` -> `large` -> `medium`).
    pub fn best(&self) -> String {
        select_best_artwork(&[
            self.extra_large.as_deref(),
            self.large.as_deref(),
            self.medium.as_deref(),
        ])
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MediaStartDate {
    #[serde(default)]
    pub year: Option<i32>,
    #[serde(default)]
    pub month: Option<i32>,
    #[serde(default)]
    pub day: Option<i32>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MediaRelationNode {
    #[serde(default)]
    pub id: i32,
    #[serde(default, rename = "type")]
    pub media_type: Option<String>,
    #[serde(default)]
    pub format: Option<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MediaRelationEdge {
    #[serde(default)]
    pub relation_type: Option<String>,
    #[serde(default)]
    pub node: Option<MediaRelationNode>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MediaRelations {
    #[serde(default)]
    pub edges: Vec<MediaRelationEdge>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct NextAiringEpisode {
    #[serde(default)]
    pub episode: i32,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Media {
    #[serde(default)]
    pub id: i32,
    #[serde(default)]
    pub id_mal: Option<i32>,
    #[serde(default)]
    pub title: MediaTitle,
    #[serde(default)]
    pub synonyms: Vec<String>,
    #[serde(default)]
    pub description: Option<String>,
    #[serde(default)]
    pub cover_image: MediaCoverImage,
    #[serde(default)]
    pub banner_image: Option<String>,
    #[serde(default)]
    pub format: Option<String>,
    #[serde(default)]
    pub status: Option<String>,
    #[serde(default)]
    pub episodes: Option<i32>,
    #[serde(default)]
    pub duration: Option<i32>,
    #[serde(default)]
    pub average_score: Option<i32>,
    #[serde(default)]
    pub genres: Vec<String>,
    #[serde(default)]
    pub start_date: MediaStartDate,
    #[serde(default)]
    pub relations: MediaRelations,
    #[serde(default)]
    pub next_airing_episode: Option<NextAiringEpisode>,
}

impl Media {
    pub fn name(&self) -> String {
        if let Some(en) = self.title.english.as_deref().filter(|s| !s.is_empty()) {
            return en.to_string();
        }
        if let Some(ro) = self.title.romaji.as_deref().filter(|s| !s.is_empty()) {
            return ro.to_string();
        }
        self.title.native.clone().unwrap_or_default()
    }

    pub fn titles(&self) -> Vec<String> {
        let mut out = Vec::with_capacity(3 + self.synonyms.len());
        out.push(self.title.romaji.clone().unwrap_or_default());
        out.push(self.title.english.clone().unwrap_or_default());
        out.push(self.title.native.clone().unwrap_or_default());
        out.extend(self.synonyms.iter().cloned());
        out
    }

    pub fn banner_url(&self) -> Option<String> {
        let banner = self.banner_image.as_deref()?.trim();
        if !banner.is_empty() && valid_url(banner) {
            Some(banner.to_string())
        } else {
            None
        }
    }

    pub fn image(&self) -> String {
        select_best_artwork(&[
            self.banner_image.as_deref(),
            self.cover_image.extra_large.as_deref(),
            self.cover_image.large.as_deref(),
            self.cover_image.medium.as_deref(),
        ])
    }

    pub fn poster(&self) -> String {
        self.cover_image.best()
    }

    pub fn mal_id(&self) -> i32 {
        self.id_mal.unwrap_or(0)
    }

    pub fn year(&self) -> i32 {
        self.start_date.year.unwrap_or(0)
    }

    pub fn format_str(&self) -> &str {
        self.format.as_deref().unwrap_or("")
    }

    pub fn status_str(&self) -> &str {
        self.status.as_deref().unwrap_or("")
    }

    pub fn duration_mins(&self) -> i32 {
        self.duration.unwrap_or(0)
    }

    pub fn average_score_val(&self) -> i32 {
        self.average_score.unwrap_or(0)
    }

    /// Number of released (aired) episodes according to AniList metadata.
    pub fn aired(&self) -> i32 {
        if self.status_str() == "NOT_YET_RELEASED" {
            return 0;
        }
        if let Some(next) = &self.next_airing_episode {
            return (next.episode - 1).max(0);
        }
        self.episodes.unwrap_or(0).max(0)
    }
}

pub fn format_score(score: i32) -> String {
    if score <= 0 {
        return String::new();
    }
    format!("{:.1} / 10", (score as f64) / 10.0)
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SkipSegment {
    pub start_ms: i64,
    pub end_ms: i64,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub source: String,
}

impl SkipSegment {
    pub fn from_seconds(start: f64, end: f64, source: &str) -> Option<Self> {
        if !start.is_finite()
            || !end.is_finite()
            || start < 0.0
            || end <= start
            || end > 24.0 * 60.0 * 60.0
        {
            return None;
        }
        let start_ms = (start * 1000.0).round() as i64;
        let end_ms = (end * 1000.0).round() as i64;
        if end_ms <= start_ms {
            return None;
        }
        Some(Self {
            start_ms,
            end_ms,
            source: source.to_string(),
        })
    }
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SkipRanges {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub intro: Option<SkipSegment>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub outro: Option<SkipSegment>,
}

impl SkipRanges {
    pub fn is_empty(&self) -> bool {
        self.intro.is_none() && self.outro.is_none()
    }

    pub fn for_duration(&self, duration_ms: i64) -> Self {
        let valid = |seg: &Option<SkipSegment>| -> Option<SkipSegment> {
            let s = seg.as_ref()?;
            if s.start_ms < 0 || s.end_ms <= s.start_ms {
                return None;
            }
            if duration_ms > 0 && s.end_ms > duration_ms {
                return None;
            }
            Some(s.clone())
        };
        Self {
            intro: valid(&self.intro),
            outro: valid(&self.outro),
        }
    }

    pub fn fill(mut self, other: Self) -> Self {
        if self.intro.is_none() {
            self.intro = other.intro;
        }
        if self.outro.is_none() {
            self.outro = other.outro;
        }
        self
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AnimeSubtitle {
    pub url: String,
    pub label: String,
    pub language: String,
    pub mime_type: String,
    pub default: bool,
}

#[derive(Debug, Clone, Default)]
pub struct AnimeStream {
    pub url: String,
    pub referer: String,
    pub headers: HashMap<String, String>,
    pub mime_type: String,
    pub subtitles: Vec<AnimeSubtitle>,
    pub skip_ranges: SkipRanges,
    pub chapter_url: Option<String>,
    pub provider: String,
    pub failed_providers: Vec<String>,
    /// Video height when the source states it; 0 otherwise.
    pub height: u32,
    /// Fixed-quality files offered next to `url` (MP4 sources), best first.
    pub variants: Vec<StreamVariant>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct StreamVariant {
    pub height: u32,
    pub url: String,
}

impl AnimeStream {
    /// Switches `url` to the variant that best matches `target` (highest when `None`).
    pub fn select_variant(&mut self, target: Option<u32>) {
        let best = self
            .variants
            .iter()
            .max_by_key(|v| crate::tracks::quality_rank(v.height, target));
        if let Some(v) = best {
            self.url = v.url.clone();
            self.height = v.height;
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AnimeProviderInfo {
    pub name: String,
    pub label: String,
    pub supports_sub: bool,
    pub supports_dub: bool,
    pub configured: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ExternalSubtitleTrack {
    pub url: String,
    pub direct_url: String,
    pub label: String,
    pub language: String,
    pub mime_type: String,
    pub default: bool,
}

pub(crate) fn deserialize_null_default<'de, D, T>(deserializer: D) -> Result<T, D::Error>
where
    T: Default + Deserialize<'de>,
    D: Deserializer<'de>,
{
    Ok(Option::<T>::deserialize(deserializer)?.unwrap_or_default())
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ResolveAnimePlaybackRequest {
    pub content_id: String,
    #[serde(default)]
    pub provider: Option<String>,
    #[serde(default, deserialize_with = "deserialize_null_default")]
    pub exclude_providers: Vec<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AnimeSkipTimesRequest {
    pub content_id: String,
    pub duration_ms: i64,
    #[serde(default)]
    pub session_id: Option<String>,
}

#[derive(Debug, Clone)]
pub struct AnimeConfig {
    pub anilist_url: String,
    pub search_url: String,
    pub episodes_url: String,
    pub aniskip_url: String,
    pub anineko_url: String,
    pub anikoto_url: String,
    pub anikoto_api_url: String,
    pub reanime_url: String,
    pub anizone_url: String,
    pub animegg_url: String,
    pub anibd_url: String,
    pub senshi_url: String,
    pub senshi_secondary_url: String,
    pub kaa_url: String,
    pub animedunya_url: String,
    pub anidbapp_url: String,
    pub animenosub_url: String,
    pub animeonsen_url: String,
    pub aniwaves_url: String,
}

impl Default for AnimeConfig {
    fn default() -> Self {
        Self {
            anilist_url: "https://graphql.anilist.co".into(),
            search_url: "https://kitsu.io/api/edge/anime".into(),
            episodes_url: "https://api.ani.zip/mappings".into(),
            aniskip_url: "https://api.aniskip.com/v2/skip-times".into(),
            anineko_url: "https://anineko.to".into(),
            anikoto_url: "https://anikototv.to".into(),
            anikoto_api_url: std::env::var("MIRROR_ANIKOTO_API_URL").unwrap_or_default(),
            reanime_url: std::env::var("MIRROR_REANIME_URL").unwrap_or_default(),
            anizone_url: "https://anizone.to".into(),
            animegg_url: "https://www.animegg.org".into(),
            anibd_url: "https://epeng.animeapps.top".into(),
            senshi_url: "https://senshi.to".into(),
            senshi_secondary_url: "https://s.vidcloud.se".into(),
            kaa_url: "https://kaa.lt".into(),
            animedunya_url: "https://anime-dunya.com".into(),
            anidbapp_url: "https://anidb.app".into(),
            animenosub_url: "https://animenosub.to".into(),
            animeonsen_url: "https://www.animeonsen.xyz".into(),
            aniwaves_url: "https://aniwaves.ru".into(),
        }
    }
}

pub fn valid_url(raw: &str) -> bool {
    let Ok(u) = Url::parse(raw.trim()) else {
        return false;
    };
    matches!(u.scheme(), "http" | "https")
        && u.host_str().is_some_and(|h| !h.is_empty())
        && u.username().is_empty()
        && u.password().is_none()
}

pub(crate) fn select_best_artwork(candidates: &[Option<&str>]) -> String {
    candidates
        .iter()
        .flatten()
        .map(|s| s.trim())
        .find(|s| !s.is_empty() && valid_url(s))
        .map(ToString::to_string)
        .unwrap_or_default()
}

pub fn is_hls(raw: &str) -> bool {
    if !valid_url(raw) {
        return false;
    }
    Url::parse(raw.trim())
        .ok()
        .is_some_and(|u| u.path().to_ascii_lowercase().ends_with(".m3u8"))
}

pub fn is_mp4(raw: &str) -> bool {
    if !valid_url(raw) {
        return false;
    }
    Url::parse(raw.trim())
        .ok()
        .is_some_and(|u| u.path().to_ascii_lowercase().ends_with(".mp4"))
}

pub fn stream_mime(kind: &str, raw: &str) -> &'static str {
    match kind.trim().to_ascii_lowercase().as_str() {
        "hls" | "m3u8" => return MIME_HLS,
        "mp4" => return MIME_MP4,
        "embed" => return "",
        _ => {}
    }
    if let Ok(u) = Url::parse(raw.trim()) {
        let lower = u.path().to_ascii_lowercase();
        if lower.ends_with(".m3u8") {
            return MIME_HLS;
        }
        if lower.ends_with(".mp4") {
            return MIME_MP4;
        }
    }
    ""
}

pub fn subtitle_mime(format: &str) -> &'static str {
    match format.trim().to_ascii_lowercase().as_str() {
        "srt" => "application/x-subrip",
        "ass" | "ssa" => "text/x-ssa",
        _ => "text/vtt",
    }
}

pub fn subtitle_mime_from_url(raw: &str) -> &'static str {
    let Ok(u) = Url::parse(raw.trim()) else {
        return "text/vtt";
    };
    let ext = u
        .path()
        .rsplit_once('.')
        .map(|(_, e)| e)
        .unwrap_or("");
    subtitle_mime(ext)
}

pub fn endpoint(base: &str, path: &str) -> String {
    format!("{}{}", base.trim_end_matches('/'), path)
}

pub fn origin_with_slash(raw_url: &str) -> String {
    let Ok(u) = Url::parse(raw_url.trim()) else {
        return String::new();
    };
    let Some(host) = u.host_str() else {
        return String::new();
    };
    match u.port() {
        Some(port) => format!("{}://{}:{}/", u.scheme(), host, port),
        None => format!("{}://{}/", u.scheme(), host),
    }
}

pub fn origin_no_slash(raw_url: &str) -> String {
    origin_with_slash(raw_url).trim_end_matches('/').to_string()
}

pub fn audio_from_name(name: &str) -> AudioEdition {
    if name.to_ascii_lowercase().contains("dub") {
        AudioEdition::Dub
    } else {
        AudioEdition::Sub
    }
}

pub fn language_code(label: &str) -> String {
    let Some(first) = label.split_whitespace().next() else {
        return String::new();
    };
    let lower = first.to_ascii_lowercase();
    if lower == "english" {
        return "en".to_string();
    }
    let chars: Vec<char> = lower.chars().collect();
    if chars.len() > 2 {
        chars[..2].iter().collect()
    } else {
        lower
    }
}

/// Joins a possibly relative or backslash-escaped URL onto `base`.
pub fn absolute_url(base: &str, raw: &str) -> String {
    let unescaped = crate::anime::matching::unescape_html(&raw.replace(r"\/", "/"));
    let trimmed = unescaped.trim();
    if trimmed.is_empty() {
        return String::new();
    }
    if let Ok(abs) = Url::parse(trimmed) {
        return abs.to_string();
    }
    let Ok(base_url) = Url::parse(base.trim()) else {
        return String::new();
    };
    base_url
        .join(trimmed)
        .map(|u| u.to_string())
        .unwrap_or_default()
}
