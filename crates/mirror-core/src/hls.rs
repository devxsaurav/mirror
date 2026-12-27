//! Shared HLS manifest parsing, variant selection, URI rewriting, local VOD playlist
//! generation, and SRT->VTT subtitle conversion used by both `proxy` and `downloader`.

use std::sync::OnceLock;

use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use base64::Engine;
use regex::Regex;
use url::Url;

use crate::netmirror::Ott;

pub fn encode_proxy_url(url: &str) -> String {
    URL_SAFE_NO_PAD.encode(url.as_bytes())
}

pub fn decode_proxy_url(b64: &str) -> Option<String> {
    let bytes = URL_SAFE_NO_PAD.decode(b64).ok()?;
    String::from_utf8(bytes).ok()
}

pub fn resolve_rel_url(base: Option<&Url>, raw: &str) -> String {
    let trimmed = raw.trim();
    let encoded_rel = trimmed
        .replace('[', "%5B")
        .replace(']', "%5D")
        .replace(' ', "%20");
    if encoded_rel.starts_with("http://") || encoded_rel.starts_with("https://") {
        return encoded_rel;
    }
    if let Some(b) = base {
        if let Ok(joined) = b.join(&encoded_rel) {
            return joined.to_string();
        }
    }
    encoded_rel
}

fn attr_regex() -> &'static Regex {
    static ATTR_RE: OnceLock<Regex> = OnceLock::new();
    ATTR_RE.get_or_init(|| Regex::new(r#"([A-Z0-9-]+)=("([^"]*)"|([^,]*))"#).expect("valid attr regex"))
}

fn parse_hls_attributes(raw: &str) -> std::collections::HashMap<String, String> {
    let mut map = std::collections::HashMap::new();
    for caps in attr_regex().captures_iter(raw) {
        let key = caps[1].to_string();
        let val = if let Some(quoted) = caps.get(3) {
            quoted.as_str().to_string()
        } else if let Some(bare) = caps.get(4) {
            bare.as_str().to_string()
        } else {
            String::new()
        };
        map.insert(key, val);
    }
    map
}

fn uri_regex() -> &'static Regex {
    static URI_RE: OnceLock<Regex> = OnceLock::new();
    URI_RE.get_or_init(|| Regex::new(r#"URI="([^"]+)""#).expect("valid URI regex"))
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct HlsMediaTrack {
    pub group_id: String,
    pub lang: String,
    pub name: String,
    pub is_default: bool,
    pub autoselect: bool,
    pub forced: bool,
    pub url: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ParsedHlsMaster {
    pub video_url: String,
    /// Height of the selected variant; 0 when the playlist doesn't say.
    pub video_height: u32,
    pub audio_tracks: Vec<HlsMediaTrack>,
    pub subtitle_tracks: Vec<HlsMediaTrack>,
}

/// Parses an HLS master playlist and returns the highest-resolution video variant along with
/// ALL available audio renditions (reordered so the preferred or default track is first)
/// and ALL available subtitle tracks.
pub fn parse_hls_master(
    master_text: &str,
    master_base_url: &str,
    preferred_audio_lang: &str,
) -> Option<ParsedHlsMaster> {
    parse_hls_master_for_quality(master_text, master_base_url, preferred_audio_lang, "")
}

/// Parses an HLS master playlist and selects the video variant matching `preferred_quality`
/// (e.g. `"480p"`, `"720p"`, `"1080p"`, `"best"`), using effective tier height so letterboxed
/// cinema streams (`1920x816`) and portrait streams (`720x1280`) match standard tiers.
pub fn parse_hls_master_for_quality(
    master_text: &str,
    master_base_url: &str,
    preferred_audio_lang: &str,
    preferred_quality: &str,
) -> Option<ParsedHlsMaster> {
    parse_hls_master_with_options(
        master_text,
        master_base_url,
        preferred_audio_lang,
        preferred_quality,
        |lang, name, pref| crate::tracks::matches_language(Some(lang), Some(name), pref),
    )
}

/// Same as `parse_hls_master` with a custom language matcher predicate `(lang, name, preferred) -> bool`.
pub fn parse_hls_master_with_matcher<F>(
    master_text: &str,
    master_base_url: &str,
    preferred_audio_lang: &str,
    matches_lang: F,
) -> Option<ParsedHlsMaster>
where
    F: Fn(&str, &str, &str) -> bool,
{
    parse_hls_master_with_options(
        master_text,
        master_base_url,
        preferred_audio_lang,
        "",
        matches_lang,
    )
}

/// Same as `parse_hls_master_for_quality` with a custom language matcher predicate
/// `(lang, name, preferred) -> bool`.
pub fn parse_hls_master_with_options<F>(
    master_text: &str,
    master_base_url: &str,
    preferred_audio_lang: &str,
    preferred_quality: &str,
    matches_lang: F,
) -> Option<ParsedHlsMaster>
where
    F: Fn(&str, &str, &str) -> bool,
{
    let base_encoded = master_base_url
        .trim()
        .replace('[', "%5B")
        .replace(']', "%5D")
        .replace(' ', "%20");
    let base = Url::parse(&base_encoded).ok();

    // Direct media playlist (already contains #EXTINF segments)
    if master_text.contains("#EXTINF:") && !master_text.contains("#EXT-X-STREAM-INF:") {
        return Some(ParsedHlsMaster {
            video_url: master_base_url.to_string(),
            video_height: 0,
            audio_tracks: Vec::new(),
            subtitle_tracks: Vec::new(),
        });
    }

    static RES_RE: OnceLock<Regex> = OnceLock::new();
    let res_re = RES_RE.get_or_init(|| Regex::new(r"(\d+)x(\d+)").expect("valid regex"));

    struct VideoVariant {
        eff_height: u32,
        raw_height: u32,
        bandwidth: u64,
        audio_group: String,
        sub_group: String,
        url: String,
    }

    let mut all_audio: Vec<HlsMediaTrack> = Vec::new();
    let mut all_subs: Vec<HlsMediaTrack> = Vec::new();
    let mut video_variants: Vec<VideoVariant> = Vec::new();

    let lines: Vec<&str> = master_text.lines().map(str::trim).collect();
    let mut i = 0;
    while i < lines.len() {
        let line = lines[i];
        if let Some(rest) = line.strip_prefix("#EXT-X-MEDIA:") {
            let attrs = parse_hls_attributes(rest);
            let media_type = attrs.get("TYPE").map(|s| s.to_ascii_uppercase());
            if let Some(raw_uri) = attrs.get("URI").map(|s| s.trim()).filter(|s| !s.is_empty()) {
                let url = resolve_rel_url(base.as_ref(), raw_uri);
                let group_id = attrs.get("GROUP-ID").cloned().unwrap_or_default();
                let lang = attrs.get("LANGUAGE").map(|s| s.trim().to_string()).unwrap_or_default();
                let raw_name = attrs.get("NAME").map(|s| s.as_str());
                let name = crate::tracks::clean_track_label(
                    raw_name,
                    if lang.is_empty() { None } else { Some(lang.as_str()) },
                );
                let is_default = attrs
                    .get("DEFAULT")
                    .is_some_and(|v| v.eq_ignore_ascii_case("YES"));
                let autoselect = attrs
                    .get("AUTOSELECT")
                    .is_some_and(|v| v.eq_ignore_ascii_case("YES"));
                let forced = attrs
                    .get("FORCED")
                    .is_some_and(|v| v.eq_ignore_ascii_case("YES"));

                let track = HlsMediaTrack {
                    group_id,
                    lang,
                    name,
                    is_default,
                    autoselect,
                    forced,
                    url,
                };
                match media_type.as_deref() {
                    Some("AUDIO") => all_audio.push(track),
                    Some("SUBTITLES") => all_subs.push(track),
                    _ => {}
                }
            }
        } else if let Some(rest) = line.strip_prefix("#EXT-X-STREAM-INF:") {
            let attrs = parse_hls_attributes(rest);
            let bw: u64 = attrs
                .get("BANDWIDTH")
                .and_then(|v| v.parse().ok())
                .unwrap_or(0);
            let (width, raw_height): (u32, u32) = attrs
                .get("RESOLUTION")
                .and_then(|v| res_re.captures(v))
                .map(|c| {
                    (
                        c[1].parse().unwrap_or(0),
                        c[2].parse().unwrap_or(0),
                    )
                })
                .unwrap_or((0, 0));
            let eff_height = crate::tracks::effective_quality_height(width, raw_height);
            let audio_group = attrs.get("AUDIO").cloned().unwrap_or_default();
            let sub_group = attrs.get("SUBTITLES").cloned().unwrap_or_default();
            let mut j = i + 1;
            while j < lines.len() {
                if !lines[j].is_empty() && !lines[j].starts_with('#') {
                    video_variants.push(VideoVariant {
                        eff_height,
                        raw_height,
                        bandwidth: bw,
                        audio_group,
                        sub_group,
                        url: resolve_rel_url(base.as_ref(), lines[j]),
                    });
                    i = j;
                    break;
                }
                j += 1;
            }
        }
        i += 1;
    }

    video_variants.sort_by(|a, b| {
        b.eff_height
            .cmp(&a.eff_height)
            .then_with(|| b.bandwidth.cmp(&a.bandwidth))
            .then_with(|| b.raw_height.cmp(&a.raw_height))
    });
    let target_height = crate::tracks::parse_quality_height(preferred_quality);
    let best_video = if let Some(target) = target_height {
        // Prefer exact effective tier, then highest tier <= target, then closest tier > target,
        // falling back to the highest-bandwidth variant when no variant declares RESOLUTION.
        video_variants
            .iter()
            .find(|v| v.eff_height == target)
            .or_else(|| {
                video_variants
                    .iter()
                    .find(|v| v.eff_height > 0 && v.eff_height <= target)
            })
            .or_else(|| {
                let min_diff = video_variants
                    .iter()
                    .filter(|v| v.eff_height > 0)
                    .map(|v| v.eff_height.abs_diff(target))
                    .min();
                min_diff.and_then(|diff| {
                    video_variants
                        .iter()
                        .find(|v| v.eff_height > 0 && v.eff_height.abs_diff(target) == diff)
                })
            })
            .or_else(|| video_variants.first())?
    } else {
        video_variants.first()?
    };
    let video_url = best_video.url.clone();
    let video_height = best_video.eff_height;
    let audio_group = &best_video.audio_group;
    let sub_group = &best_video.sub_group;

    // Filter audio renditions to the selected variant's AUDIO group if present, else keep all.
    let mut audio_tracks: Vec<HlsMediaTrack> = if !audio_group.is_empty()
        && all_audio.iter().any(|t| t.group_id == *audio_group)
    {
        all_audio
            .into_iter()
            .filter(|t| t.group_id == *audio_group)
            .collect()
    } else {
        all_audio
    };
    dedup_tracks_by_url(&mut audio_tracks);

    // Promote the preferred audio language (or playlist DEFAULT, or index 0) to index 0 as default.
    if !audio_tracks.is_empty() {
        let pref = preferred_audio_lang.trim();
        let default_idx = if !pref.is_empty() {
            audio_tracks
                .iter()
                .position(|t| matches_lang(&t.lang, &t.name, pref))
                .or_else(|| audio_tracks.iter().position(|t| t.is_default))
                .unwrap_or(0)
        } else {
            audio_tracks.iter().position(|t| t.is_default).unwrap_or(0)
        };
        if default_idx > 0 {
            let preferred = audio_tracks.remove(default_idx);
            audio_tracks.insert(0, preferred);
        }
        for (idx, t) in audio_tracks.iter_mut().enumerate() {
            t.is_default = idx == 0;
        }
    }

    // Filter subtitle tracks to the selected variant's SUBTITLES group if present, else keep all.
    let mut subtitle_tracks: Vec<HlsMediaTrack> = if !sub_group.is_empty()
        && all_subs.iter().any(|t| t.group_id == *sub_group)
    {
        all_subs
            .into_iter()
            .filter(|t| t.group_id == *sub_group)
            .collect()
    } else {
        all_subs
    };
    dedup_tracks_by_url(&mut subtitle_tracks);

    Some(ParsedHlsMaster {
        video_url,
        video_height,
        audio_tracks,
        subtitle_tracks,
    })
}

fn dedup_tracks_by_url(tracks: &mut Vec<HlsMediaTrack>) {
    let mut seen = std::collections::HashSet::new();
    tracks.retain(|t| seen.insert(t.url.clone()));
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SelectedHlsVariants {
    pub video_url: String,
    pub audio_url: Option<String>,
}

/// Parses an HLS master playlist and selects the highest-resolution video stream
/// plus the audio rendition matching `preferred_audio_lang` (using ISO-639-2→1
/// normalization and numeric-prefix stripping) or DEFAULT / first.
pub fn select_hls_variants(
    master_text: &str,
    master_base_url: &str,
    preferred_audio_lang: &str,
) -> Option<SelectedHlsVariants> {
    select_hls_variants_with_matcher(
        master_text,
        master_base_url,
        preferred_audio_lang,
        |lang, name, pref| crate::tracks::matches_language(Some(lang), Some(name), pref),
    )
}

/// Same as `select_hls_variants` with a custom language matcher predicate `(lang, name, preferred) -> bool`.
pub fn select_hls_variants_with_matcher<F>(
    master_text: &str,
    master_base_url: &str,
    preferred_audio_lang: &str,
    matches_lang: F,
) -> Option<SelectedHlsVariants>
where
    F: Fn(&str, &str, &str) -> bool,
{
    let parsed = parse_hls_master_with_matcher(
        master_text,
        master_base_url,
        preferred_audio_lang,
        matches_lang,
    )?;
    Some(SelectedHlsVariants {
        video_url: parsed.video_url,
        audio_url: parsed.audio_tracks.into_iter().next().map(|t| t.url),
    })
}

/// Parses media segment URLs and their `#EXTINF` durations (in seconds, defaulting to 6.0).
pub fn parse_media_segments_with_durations(playlist: &str, base_url: &str) -> Vec<(f64, String)> {
    parse_hls_media_playlist(playlist, base_url)
        .segments
        .into_iter()
        .map(|s| (s.duration_sec, s.url))
        .collect()
}

#[derive(Debug, Clone, PartialEq)]
pub struct ParsedHlsSegment {
    pub duration_sec: f64,
    pub url: String,
    pub discontinuity_before: bool,
    /// AES-128 key covering this segment, when encrypted.
    pub key: Option<HlsSegmentKey>,
}

/// `METHOD=AES-128` key reference with its IV already resolved (explicit, or media sequence).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct HlsSegmentKey {
    pub uri: String,
    pub iv: [u8; 16],
}

/// Parses an explicit `IV=0x…` attribute, falling back to the media sequence number (RFC 8216 §5.2).
fn resolve_segment_iv(raw: Option<&str>, sequence: u64) -> Option<[u8; 16]> {
    let Some(raw) = raw.map(str::trim).filter(|s| !s.is_empty()) else {
        return Some(u128::from(sequence).to_be_bytes());
    };
    let hex = raw.strip_prefix("0x").or_else(|| raw.strip_prefix("0X"))?;
    if hex.is_empty() || hex.len() > 32 {
        return None;
    }
    u128::from_str_radix(hex, 16).ok().map(u128::to_be_bytes)
}

#[derive(Debug, Clone, PartialEq)]
pub struct ParsedMediaPlaylist {
    pub media_sequence: u64,
    pub target_duration: u64,
    pub init_map_url: Option<String>,
    pub has_byterange: bool,
    pub has_encrypted_key: bool,
    /// Encryption other than plain AES-128 (SAMPLE-AES, DRM key formats, malformed keys).
    pub has_unsupported_key: bool,
    /// Key covering the initialization segment, when it is encrypted.
    pub init_map_key: Option<HlsSegmentKey>,
    pub segments: Vec<ParsedHlsSegment>,
}

impl ParsedMediaPlaylist {
    /// Returns true when the playlist uses encryption methods other than `NONE`.
    pub fn is_encrypted(&self) -> bool {
        self.has_encrypted_key
    }
}

/// Parses an HLS media playlist, properly handling URL-encoded base URLs, `#EXT-X-KEY:METHOD=NONE`,
/// `#EXT-X-MAP:` initialization segments, `#EXT-X-BYTERANGE:`, `#EXT-X-MEDIA-SEQUENCE:`, and
/// `#EXT-X-DISCONTINUITY`.
pub fn parse_hls_media_playlist(playlist: &str, base_url: &str) -> ParsedMediaPlaylist {
    let base_encoded = base_url
        .trim()
        .replace('[', "%5B")
        .replace(']', "%5D")
        .replace(' ', "%20");
    let base = Url::parse(&base_encoded).ok();

    let mut media_sequence: u64 = 0;
    let mut target_duration: u64 = 0;
    let mut init_map_url: Option<String> = None;
    let mut has_byterange = false;
    let mut has_encrypted_key = false;
    let mut has_unsupported_key = false;
    let mut current_key: Option<(String, Option<String>)> = None;
    let mut init_map_key = None;
    let mut pending_dur: f64 = 6.0;
    let mut pending_discontinuity = false;
    let mut segments = Vec::new();

    for line in playlist.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() {
            continue;
        }
        if let Some(rest) = trimmed.strip_prefix("#EXT-X-MEDIA-SEQUENCE:") {
            if let Ok(seq) = rest.trim().parse::<u64>() {
                media_sequence = seq;
            }
            continue;
        }
        if let Some(rest) = trimmed.strip_prefix("#EXT-X-TARGETDURATION:") {
            if let Ok(d) = rest.trim().parse::<f64>() {
                if d.is_finite() && d > 0.0 {
                    target_duration = d.ceil().max(1.0) as u64;
                }
            }
            continue;
        }
        if let Some(rest) = trimmed.strip_prefix("#EXT-X-KEY:") {
            let attrs = parse_hls_attributes(rest);
            let method = attrs
                .get("METHOD")
                .map(|m| m.trim().to_ascii_uppercase())
                .unwrap_or_default();
            current_key = None;
            if !method.is_empty() && method != "NONE" {
                has_encrypted_key = true;
                let identity = attrs
                    .get("KEYFORMAT")
                    .is_none_or(|f| f.trim().eq_ignore_ascii_case("identity"));
                let uri = attrs.get("URI").map(|u| u.trim()).unwrap_or_default();
                let iv = attrs.get("IV").cloned();
                if method == "AES-128"
                    && identity
                    && !uri.is_empty()
                    && resolve_segment_iv(iv.as_deref(), 0).is_some()
                {
                    current_key = Some((resolve_rel_url(base.as_ref(), uri), iv));
                } else {
                    has_unsupported_key = true;
                }
            }
            continue;
        }
        if let Some(rest) = trimmed.strip_prefix("#EXT-X-MAP:") {
            let attrs = parse_hls_attributes(rest);
            if attrs.contains_key("BYTERANGE") {
                has_byterange = true;
            }
            if let Some(raw_uri) = attrs.get("URI").map(|s| s.trim()).filter(|s| !s.is_empty()) {
                if init_map_url.is_none() {
                    init_map_url = Some(resolve_rel_url(base.as_ref(), raw_uri));
                    init_map_key = current_key.as_ref().and_then(|(uri, iv)| {
                        Some(HlsSegmentKey {
                            uri: uri.clone(),
                            iv: resolve_segment_iv(iv.as_deref(), media_sequence)?,
                        })
                    });
                }
            }
            continue;
        }
        if trimmed.starts_with("#EXT-X-BYTERANGE:") {
            has_byterange = true;
            continue;
        }
        if trimmed.starts_with("#EXT-X-DISCONTINUITY") {
            pending_discontinuity = true;
            continue;
        }
        if let Some(rest) = trimmed.strip_prefix("#EXTINF:") {
            let num_part = rest.split(',').next().unwrap_or("").trim();
            if let Ok(d) = num_part.parse::<f64>() {
                if d.is_finite() && d > 0.0 {
                    pending_dur = d;
                }
            }
            continue;
        }
        if trimmed.starts_with('#') {
            continue;
        }
        let abs = resolve_rel_url(base.as_ref(), trimmed);
        let sequence = media_sequence + segments.len() as u64;
        let key = current_key.as_ref().and_then(|(uri, iv)| {
            Some(HlsSegmentKey {
                uri: uri.clone(),
                iv: resolve_segment_iv(iv.as_deref(), sequence)?,
            })
        });
        segments.push(ParsedHlsSegment {
            duration_sec: pending_dur,
            url: abs,
            discontinuity_before: pending_discontinuity,
            key,
        });
        pending_dur = 6.0;
        pending_discontinuity = false;
    }

    if target_duration == 0 {
        target_duration = segments
            .iter()
            .map(|s| s.duration_sec.ceil().max(1.0) as u64)
            .max()
            .unwrap_or(6);
    }

    ParsedMediaPlaylist {
        media_sequence,
        target_duration,
        init_map_url,
        has_byterange,
        has_encrypted_key,
        has_unsupported_key,
        init_map_key,
        segments,
    }
}

pub fn parse_media_segments(playlist: &str, base_url: &str) -> Vec<String> {
    parse_media_segments_with_durations(playlist, base_url)
        .into_iter()
        .map(|(_, url)| url)
        .collect()
}

pub fn find_candidate_variants_for_segment(
    master_text: &str,
    master_url: &str,
    segment_path: &str,
) -> Vec<String> {
    let seg_dir = segment_path
        .rsplit_once('/')
        .map(|(dir, _)| dir)
        .unwrap_or("");
    let Ok(base) = Url::parse(master_url) else {
        return Vec::new();
    };
    let uri_re = uri_regex();

    let mut exact_dir = Vec::new();
    let mut others = Vec::new();
    for line in master_text.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() {
            continue;
        }
        let candidate = if trimmed.starts_with('#') {
            uri_re
                .captures(trimmed)
                .and_then(|c| c.get(1))
                .and_then(|m| base.join(m.as_str()).ok())
        } else {
            base.join(trimmed).ok()
        };
        if let Some(resolved) = candidate {
            let url_str = resolved.to_string();
            if !url_str.contains(".m3u8") {
                continue;
            }
            let var_dir = resolved
                .path()
                .rsplit_once('/')
                .map(|(d, _)| d)
                .unwrap_or("");
            if !seg_dir.is_empty() && var_dir == seg_dir {
                exact_dir.push(url_str);
            } else {
                others.push(url_str);
            }
        }
    }
    exact_dir.extend(others);
    exact_dir
}

pub fn find_matching_variant(
    master_text: &str,
    master_url: &str,
    old_target: &str,
) -> Option<String> {
    let old_path = Url::parse(old_target).ok()?.path().to_string();
    let base = Url::parse(master_url).ok()?;
    let uri_re = uri_regex();

    for line in master_text.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() {
            continue;
        }
        if trimmed.starts_with('#') {
            if let Some(caps) = uri_re.captures(trimmed) {
                if let Some(m) = caps.get(1) {
                    if let Ok(resolved) = base.join(m.as_str()) {
                        if resolved.path() == old_path {
                            return Some(resolved.to_string());
                        }
                    }
                }
            }
        } else if let Ok(resolved) = base.join(trimmed) {
            if resolved.path() == old_path {
                return Some(resolved.to_string());
            }
        }
    }
    None
}

pub fn rewrite_m3u8(
    content: &str,
    base_url_str: &str,
    proxy_base: &str,
    session_id: &str,
    is_master: bool,
) -> String {
    let uri_re = uri_regex();
    let base = Url::parse(base_url_str).ok();
    let has_default_audio = is_master
        && content
            .lines()
            .any(|l| l.contains("TYPE=AUDIO") && l.contains("DEFAULT=YES"));
    let mut promoted_first_audio = false;

    let mut out = String::with_capacity(content.len() + 1024);
    for line in content.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() {
            out.push('\n');
            continue;
        }
        if trimmed.starts_with('#') {
            if trimmed.contains("URI=\"") {
                let is_sub_tag = trimmed.contains("TYPE=SUBTITLES");
                let mut line_str = trimmed.to_string();
                if is_master
                    && !has_default_audio
                    && !promoted_first_audio
                    && line_str.contains("TYPE=AUDIO")
                {
                    promoted_first_audio = true;
                    if line_str.contains("DEFAULT=NO") {
                        line_str = line_str.replacen("DEFAULT=NO", "DEFAULT=YES", 1);
                    } else if !line_str.contains("DEFAULT=") {
                        line_str = line_str.replacen("TYPE=AUDIO", "TYPE=AUDIO,DEFAULT=YES", 1);
                    }
                    if line_str.contains("AUTOSELECT=NO") {
                        line_str = line_str.replacen("AUTOSELECT=NO", "AUTOSELECT=YES", 1);
                    } else if !line_str.contains("AUTOSELECT=") {
                        line_str =
                            line_str.replacen("DEFAULT=YES", "DEFAULT=YES,AUTOSELECT=YES", 1);
                    }
                }
                let replaced = uri_re.replace_all(&line_str, |caps: &regex::Captures<'_>| {
                    let raw = &caps[1];
                    let abs = resolve_rel_url(base.as_ref(), raw);
                    let route = if abs.contains(".m3u8") {
                        "manifest.m3u8"
                    } else if is_sub_tag || abs.contains(".vtt") {
                        "sub.vtt"
                    } else {
                        "seg.ts"
                    };
                    format!(
                        r#"URI="{proxy_base}/hls/{session_id}/{route}?u={}""#,
                        encode_proxy_url(&abs)
                    )
                });
                out.push_str(&replaced);
            } else {
                out.push_str(trimmed);
            }
            out.push('\n');
        } else {
            let abs = resolve_rel_url(base.as_ref(), trimmed);
            let route = if is_master || abs.contains(".m3u8") {
                "manifest.m3u8"
            } else if abs.contains(".vtt") {
                "sub.vtt"
            } else {
                "seg.ts"
            };
            out.push_str(&format!(
                "{proxy_base}/hls/{session_id}/{route}?u={}\n",
                encode_proxy_url(&abs)
            ));
        }
    }
    out
}

/// Rewrites relative URIs inside a local offline `.m3u8` playlist to point at `{prefix}/{rel}`.
pub fn rewrite_local_m3u8(content: &str, prefix: &str) -> String {
    let uri_re = uri_regex();
    let clean_prefix = prefix.trim_end_matches('/');
    let mut out = String::with_capacity(content.len() + 256);
    for line in content.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() {
            out.push('\n');
            continue;
        }
        if trimmed.starts_with('#') {
            if trimmed.contains("URI=\"") {
                let replaced = uri_re.replace_all(trimmed, |caps: &regex::Captures<'_>| {
                    let raw = caps[1].trim_start_matches('/');
                    if raw.starts_with("http://") || raw.starts_with("https://") {
                        format!(r#"URI="{raw}""#)
                    } else {
                        format!(r#"URI="{clean_prefix}/{raw}""#)
                    }
                });
                out.push_str(&replaced);
            } else {
                out.push_str(trimmed);
            }
            out.push('\n');
        } else if trimmed.starts_with("http://") || trimmed.starts_with("https://") {
            out.push_str(trimmed);
            out.push('\n');
        } else {
            let rel = trimmed.trim_start_matches('/');
            out.push_str(&format!("{clean_prefix}/{rel}\n"));
        }
    }
    out
}

/// Generates a local VOD media playlist (`video.m3u8` / `audio.m3u8`) for no-remux offline HLS folders.
pub fn build_local_media_playlist(segments: &[(f64, String)]) -> String {
    build_local_media_playlist_with_options(segments, None, 0)
}

/// Generates a local VOD media playlist with optional fMP4 `#EXT-X-MAP:` init segment and
/// starting media sequence number. Uses HLS version 7 when an init map is present.
pub fn build_local_media_playlist_with_options(
    segments: &[(f64, String)],
    init_map_name: Option<&str>,
    media_sequence: u64,
) -> String {
    let target_dur = segments
        .iter()
        .map(|(d, _)| d.ceil().max(1.0) as u64)
        .max()
        .unwrap_or(6);
    let version = if init_map_name.is_some_and(|s| !s.trim().is_empty()) {
        7
    } else {
        3
    };
    let mut out = format!(
        "#EXTM3U\n#EXT-X-VERSION:{version}\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXT-X-TARGETDURATION:{target_dur}\n#EXT-X-MEDIA-SEQUENCE:{media_sequence}\n"
    );
    if let Some(init_name) = init_map_name.map(str::trim).filter(|s| !s.is_empty()) {
        out.push_str(&format!(
            "#EXT-X-MAP:URI=\"{}\"\n",
            escape_hls_quoted(init_name)
        ));
    }
    for (dur, filename) in segments {
        out.push_str(&format!("#EXTINF:{dur:.3},\n{filename}\n"));
    }
    out.push_str("#EXT-X-ENDLIST\n");
    out
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LocalAudioPlaylistEntry {
    pub lang: String,
    pub name: String,
    pub is_default: bool,
    pub playlist_name: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LocalSubtitlePlaylistEntry {
    pub lang: String,
    pub name: String,
    pub is_default: bool,
    pub forced: bool,
    pub playlist_name: String,
}

fn escape_hls_quoted(raw: &str) -> String {
    raw.replace('"', "'").replace(['\r', '\n'], " ")
}

fn unique_hls_name(raw_name: &str, seen: &mut std::collections::HashSet<String>) -> String {
    let base = escape_hls_quoted(raw_name);
    if seen.insert(base.clone()) {
        return base;
    }
    let mut suffix = 2usize;
    loop {
        let candidate = format!("{base} ({suffix})");
        if seen.insert(candidate.clone()) {
            return candidate;
        }
        suffix += 1;
    }
}

/// Generates a local VOD subtitle playlist (`sub_0.m3u8`) referencing a single WebVTT file.
pub fn build_local_subtitle_playlist(total_duration_sec: f64, vtt_filename: &str) -> String {
    let dur = if total_duration_sec.is_finite() && total_duration_sec > 0.0 {
        total_duration_sec
    } else {
        6.0
    };
    let target_dur = dur.ceil().max(1.0) as u64;
    format!(
        "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXT-X-TARGETDURATION:{target_dur}\n#EXT-X-MEDIA-SEQUENCE:0\n#EXTINF:{dur:.3},\n{vtt_filename}\n#EXT-X-ENDLIST\n"
    )
}

/// Generates a local master playlist (`master.m3u8`) referencing `video.m3u8`, all local audio
/// renditions (`audio_0.m3u8`, ...), and all local subtitle renditions (`sub_0.m3u8`, ...).
pub fn build_local_master_playlist_multi(
    audio_entries: &[LocalAudioPlaylistEntry],
    subtitle_entries: &[LocalSubtitlePlaylistEntry],
) -> String {
    let mut out = String::from("#EXTM3U\n#EXT-X-VERSION:3\n");
    let has_audio = !audio_entries.is_empty();
    let has_subs = !subtitle_entries.is_empty();

    let default_audio_idx = audio_entries.iter().position(|a| a.is_default).unwrap_or(0);
    let mut seen_audio_names = std::collections::HashSet::new();
    for (idx, audio) in audio_entries.iter().enumerate() {
        let lang = if audio.lang.trim().is_empty() {
            "und"
        } else {
            audio.lang.trim()
        };
        let raw_name = if audio.name.trim().is_empty() {
            lang
        } else {
            audio.name.trim()
        };
        let name = unique_hls_name(raw_name, &mut seen_audio_names);
        let is_default = idx == default_audio_idx;
        out.push_str(&format!(
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"audio\",NAME=\"{name}\",LANGUAGE=\"{}\",DEFAULT={},AUTOSELECT=YES,URI=\"{}\"\n",
            escape_hls_quoted(lang),
            if is_default { "YES" } else { "NO" },
            escape_hls_quoted(&audio.playlist_name),
        ));
    }

    let default_sub_idx = subtitle_entries.iter().position(|s| s.is_default);
    let mut seen_sub_names = std::collections::HashSet::new();
    for (idx, sub) in subtitle_entries.iter().enumerate() {
        let lang = if sub.lang.trim().is_empty() {
            "und"
        } else {
            sub.lang.trim()
        };
        let raw_name = if sub.name.trim().is_empty() {
            lang
        } else {
            sub.name.trim()
        };
        let name = unique_hls_name(raw_name, &mut seen_sub_names);
        let is_default = default_sub_idx == Some(idx);
        out.push_str(&format!(
            "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subs\",NAME=\"{name}\",LANGUAGE=\"{}\",DEFAULT={},AUTOSELECT=YES,FORCED={},URI=\"{}\"\n",
            escape_hls_quoted(lang),
            if is_default { "YES" } else { "NO" },
            if sub.forced { "YES" } else { "NO" },
            escape_hls_quoted(&sub.playlist_name),
        ));
    }

    let mut stream_attrs = vec!["BANDWIDTH=2000000".to_string()];
    if has_audio {
        stream_attrs.push("AUDIO=\"audio\"".to_string());
    }
    if has_subs {
        stream_attrs.push("SUBTITLES=\"subs\"".to_string());
    }
    out.push_str(&format!(
        "#EXT-X-STREAM-INF:{}\nvideo.m3u8\n",
        stream_attrs.join(",")
    ));
    out
}

/// Generates a local master playlist (`master.m3u8`) referencing `video.m3u8` and optional `audio.m3u8`.
pub fn build_local_master_playlist(has_separate_audio: bool, audio_lang: &str) -> String {
    if has_separate_audio {
        let lang = if audio_lang.trim().is_empty() {
            "und"
        } else {
            audio_lang.trim()
        };
        build_local_master_playlist_multi(
            &[LocalAudioPlaylistEntry {
                lang: lang.to_string(),
                name: lang.to_string(),
                is_default: true,
                playlist_name: "audio.m3u8".to_string(),
            }],
            &[],
        )
    } else {
        build_local_master_playlist_multi(&[], &[])
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum SubtitlePlaylistContent {
    /// Upstream URL returned WebVTT or SRT text directly.
    Direct(String),
    /// Upstream URL returned an HLS media playlist listing subtitle segment URLs.
    Segments(Vec<String>),
}

/// Distinguishes a direct `.vtt`/`.srt` subtitle document from an HLS subtitle `.m3u8` playlist.
pub fn parse_subtitle_playlist_content(body: &str, base_url: &str) -> SubtitlePlaylistContent {
    let trimmed = body.trim_start_matches('\u{feff}').trim();
    if trimmed.starts_with("WEBVTT")
        || trimmed.starts_with("[Script Info]")
        || trimmed.starts_with("Dialogue:")
        || trimmed.contains("\nDialogue:")
        || (!trimmed.starts_with("#EXTM3U") && trimmed.contains("-->"))
    {
        return SubtitlePlaylistContent::Direct(trimmed.to_string());
    }
    let segs = parse_media_segments(trimmed, base_url);
    SubtitlePlaylistContent::Segments(segs)
}

/// Normalizes and merges one or more WebVTT or SRT documents/segments into a single valid WebVTT
/// string, stripping duplicate `WEBVTT` headers and skipping empty segments.
pub fn merge_webvtt_contents(parts: &[String]) -> String {
    let mut blocks: Vec<String> = Vec::new();
    let mut seen_blocks: std::collections::HashSet<String> = std::collections::HashSet::new();

    for raw in parts {
        let cleaned = raw.trim_start_matches('\u{feff}');
        if cleaned.trim().is_empty() {
            continue;
        }
        let vtt = normalize_subtitle_to_vtt(cleaned)
            .replace("\r\n", "\n")
            .replace('\r', "\n");

        // Split into blank-line-separated blocks, skipping header / NOTE / STYLE blocks.
        let mut current = Vec::new();
        let mut flush = |lines: &mut Vec<String>| {
            if lines.is_empty() {
                return;
            }
            let block = lines.join("\n");
            lines.clear();
            let first = block.lines().next().unwrap_or("").trim();
            if first.starts_with("WEBVTT")
                || first.starts_with("NOTE")
                || first.starts_with("STYLE")
                || first.starts_with("REGION")
                || first.starts_with("X-TIMESTAMP-MAP")
            {
                return;
            }
            if !block.contains("-->") {
                return;
            }
            if seen_blocks.insert(block.clone()) {
                blocks.push(block);
            }
        };

        for line in vtt.lines() {
            let trimmed_end = line.trim_end();
            if trimmed_end.trim().is_empty() {
                flush(&mut current);
            } else {
                current.push(trimmed_end.to_string());
            }
        }
        flush(&mut current);
    }

    if blocks.is_empty() {
        return String::new();
    }
    format!("WEBVTT\n\n{}\n", blocks.join("\n\n"))
}

/// Converts standard SubRip (.srt) text to WebVTT (.vtt) for in-app playback.
pub fn srt_to_vtt(srt: &str) -> String {
    static TIME_RE: OnceLock<Regex> = OnceLock::new();
    let re = TIME_RE.get_or_init(|| {
        Regex::new(r"(\d{2}:\d{2}:\d{2}),(\d{3})\s*-->\s*(\d{2}:\d{2}:\d{2}),(\d{3})")
            .expect("valid regex")
    });
    let normalized = srt
        .trim_start_matches('\u{feff}')
        .replace("\r\n", "\n")
        .replace('\r', "\n");
    let converted = re.replace_all(&normalized, "$1.$2 --> $3.$4");
    format!("WEBVTT\n\n{converted}")
}

/// Converts SubStation Alpha (.ass / .ssa) dialogue events to WebVTT (.vtt).
pub fn ass_to_vtt(ass: &str) -> String {
    static TAG_RE: OnceLock<Regex> = OnceLock::new();
    let tag_re = TAG_RE.get_or_init(|| Regex::new(r"\{[^}]*\}").expect("valid ass tag regex"));

    let normalized = ass
        .trim_start_matches('\u{feff}')
        .replace("\r\n", "\n")
        .replace('\r', "\n");
    let mut cues: Vec<String> = Vec::new();
    let mut start_idx: usize = 1;
    let mut end_idx: usize = 2;
    let mut text_idx: usize = 9;
    let mut in_events = false;

    for raw_line in normalized.lines() {
        let line = raw_line.trim();
        if line.starts_with('[') && line.ends_with(']') {
            in_events = line.eq_ignore_ascii_case("[Events]");
            continue;
        }
        if !in_events {
            if let Some(rest) = line.strip_prefix("Dialogue:") {
                if let Some(cue) = parse_ass_dialogue(rest, start_idx, end_idx, text_idx, tag_re) {
                    cues.push(cue);
                }
            }
            continue;
        }
        if let Some(rest) = line.strip_prefix("Format:") {
            let fields: Vec<String> = rest
                .split(',')
                .map(|f| f.trim().to_ascii_lowercase())
                .collect();
            if let Some(i) = fields.iter().position(|f| f == "start") {
                start_idx = i;
            }
            if let Some(i) = fields.iter().position(|f| f == "end") {
                end_idx = i;
            }
            if let Some(i) = fields.iter().position(|f| f == "text") {
                text_idx = i;
            }
        } else if let Some(rest) = line.strip_prefix("Dialogue:") {
            if let Some(cue) = parse_ass_dialogue(rest, start_idx, end_idx, text_idx, tag_re) {
                cues.push(cue);
            }
        }
    }

    if cues.is_empty() {
        return "WEBVTT\n\n".to_string();
    }
    format!("WEBVTT\n\n{}\n", cues.join("\n\n"))
}

fn parse_ass_dialogue(
    rest: &str,
    start_idx: usize,
    end_idx: usize,
    text_idx: usize,
    tag_re: &Regex,
) -> Option<String> {
    let parts: Vec<&str> = rest.splitn(text_idx + 1, ',').collect();
    let start = format_ass_time(parts.get(start_idx)?.trim())?;
    let end = format_ass_time(parts.get(end_idx)?.trim())?;
    let raw_text = parts.get(text_idx)?.trim();
    let cleaned = tag_re
        .replace_all(raw_text, "")
        .replace(r"\N", "\n")
        .replace(r"\n", "\n")
        .replace(r"\h", " ");
    let text = cleaned.trim().lines()
        .filter(|line| !line.trim().is_empty())
        .collect::<Vec<_>>().join("\n");
    if text.is_empty() {
        return None;
    }
    Some(format!("{start} --> {end}\n{text}"))
}

fn format_ass_time(raw: &str) -> Option<String> {
    // ASS timestamp: H:MM:SS.cc (centiseconds)
    let mut parts = raw.split(':');
    let hours: u32 = parts.next()?.trim().parse().ok()?;
    let mins: u32 = parts.next()?.trim().parse().ok()?;
    let sec_part = parts.next()?.trim();
    let (secs_s, frac_s) = sec_part.split_once('.').unwrap_or((sec_part, "00"));
    let secs: u32 = secs_s.parse().ok()?;
    if !frac_s.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    let ms: u32 = match frac_s.len() {
        0 => 0,
        1 => frac_s.parse::<u32>().ok()? * 100,
        2 => frac_s.parse::<u32>().ok()? * 10,
        _ => frac_s.get(..3)?.parse::<u32>().ok()?,
    };
    Some(format!("{hours:02}:{mins:02}:{secs:02}.{ms:03}"))
}

/// Converts raw WebVTT, SRT, or ASS/SSA subtitle text into normalized WebVTT.
pub fn normalize_subtitle_to_vtt(raw: &str) -> String {
    let clean = raw.trim_start_matches('\u{feff}');
    let trimmed = clean.trim_start();
    if trimmed.starts_with("WEBVTT") {
        clean.to_string()
    } else if trimmed.starts_with("[Script Info]")
        || trimmed.contains("\nDialogue:")
        || trimmed.starts_with("Dialogue:")
    {
        ass_to_vtt(clean)
    } else {
        srt_to_vtt(clean)
    }
}

/// NetMirror's subtitle files run this far behind the speech, measured across Netflix, Prime
/// and Hotstar titles in several languages. Anime subtitles come from elsewhere and are on time.
pub const NETMIRROR_SUBTITLE_LAG_MS: i64 = 800;

/// NetMirror's segments start at 1.4 s on the MPEG-TS clock, not 0. The subtitle files don't say
/// so, and players that follow the HLS spec then show every cue 1.4 s early.
pub const NETMIRROR_STREAM_START_MS: i64 = 1_400;

/// Lines NetMirror WebVTT up with the speech: takes out the file's lag and pins cue times to the
/// start of the stream. Anime and unknown sources are returned unchanged.
pub fn align_subtitle_vtt(ott: Option<Ott>, vtt: String) -> String {
    match ott {
        Some(Ott::Nf | Ott::Pv | Ott::Hs) => {}
        Some(Ott::Anime | Ott::Vega) | None => return vtt,
    }
    let has_map = vtt.contains("X-TIMESTAMP-MAP");
    let mut out = String::with_capacity(vtt.len() + 64);
    for (idx, line) in vtt.lines().enumerate() {
        match shift_cue_timing(line, -NETMIRROR_SUBTITLE_LAG_MS) {
            Some(shifted) => out.push_str(&shifted),
            None => out.push_str(line),
        }
        out.push('\n');
        if idx == 0 && !has_map {
            out.push_str(&format!(
                "X-TIMESTAMP-MAP=MPEGTS:{},LOCAL:00:00:00.000\n",
                NETMIRROR_STREAM_START_MS * 90
            ));
        }
    }
    out
}

/// Moves a `start --> end [settings]` line by `delta_ms`, never before zero. `None` for any
/// other line.
fn shift_cue_timing(line: &str, delta_ms: i64) -> Option<String> {
    let (start, rest) = line.split_once("-->")?;
    let rest = rest.trim_start();
    let (end, settings) = rest
        .split_once(char::is_whitespace)
        .unwrap_or((rest.trim_end(), ""));
    let start = (parse_vtt_time_ms(start.trim())? + delta_ms).max(0);
    let end = (parse_vtt_time_ms(end)? + delta_ms).max(0);
    let mut out = format!("{} --> {}", format_vtt_time(start), format_vtt_time(end));
    if !settings.trim().is_empty() {
        out.push(' ');
        out.push_str(settings.trim());
    }
    Some(out)
}

/// Parses `[hh:]mm:ss.mmm`.
fn parse_vtt_time_ms(raw: &str) -> Option<i64> {
    let (clock, millis) = raw.split_once('.')?;
    if millis.len() != 3 {
        return None;
    }
    let mut secs = 0i64;
    let parts: Vec<&str> = clock.split(':').collect();
    if !(2..=3).contains(&parts.len()) {
        return None;
    }
    for part in parts {
        secs = secs * 60 + i64::from(part.parse::<u32>().ok()?);
    }
    Some(secs * 1000 + i64::from(millis.parse::<u32>().ok()?))
}

fn format_vtt_time(ms: i64) -> String {
    let secs = ms / 1000;
    format!(
        "{:02}:{:02}:{:02}.{:03}",
        secs / 3600,
        secs / 60 % 60,
        secs % 60,
        ms % 1000
    )
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct HlsExternalSubtitle {
    pub label: String,
    pub language: String,
    pub is_default: bool,
}

/// Generates a single-segment VOD WebVTT subtitle playlist for proxied external anime subtitles
/// so iOS AVPlayer (and other native HLS players) expose external tracks in the native picker.
pub fn build_external_subtitle_playlist(proxy_sub_url: &str) -> String {
    format!(
        "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXT-X-TARGETDURATION:7200\n#EXT-X-MEDIA-SEQUENCE:0\n#EXTINF:7200.000,\n{proxy_sub_url}\n#EXT-X-ENDLIST\n"
    )
}

/// Injects external subtitle tracks into an already-rewritten HLS playlist so native players
/// (such as iOS AVPlayer) surface them automatically alongside video renditions.
///
/// - If `rewritten_m3u8` is a media playlist (`#EXTINF:` without `#EXT-X-STREAM-INF:`), wraps it
///   in a synthetic master playlist referencing `/hls/{session_id}/media-variant.m3u8`.
/// - If `rewritten_m3u8` is already a master playlist without `TYPE=SUBTITLES`, appends
///   `#EXT-X-MEDIA:TYPE=SUBTITLES` lines and attaches `SUBTITLES="ext-subs"` to variants that
///   do not declare a `SUBTITLES=` attribute.
pub fn inject_external_subtitles_into_m3u8(
    rewritten_m3u8: &str,
    proxy_base: &str,
    session_id: &str,
    subtitles: &[HlsExternalSubtitle],
) -> String {
    if subtitles.is_empty() {
        return rewritten_m3u8.to_string();
    }
    let clean_base = proxy_base.trim_end_matches('/');
    let mut media_lines = String::new();
    let default_idx = subtitles.iter().position(|s| s.is_default);
    let mut seen_names = std::collections::HashSet::new();

    for (idx, sub) in subtitles.iter().enumerate() {
        let lang = if sub.language.trim().is_empty() {
            "und"
        } else {
            sub.language.trim()
        };
        let raw_name = if sub.label.trim().is_empty() {
            lang
        } else {
            sub.label.trim()
        };
        let name = unique_hls_name(raw_name, &mut seen_names);
        let is_default = default_idx == Some(idx);
        media_lines.push_str(&format!(
            "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"ext-subs\",NAME=\"{name}\",LANGUAGE=\"{}\",DEFAULT={},AUTOSELECT=YES,URI=\"{clean_base}/hls/{session_id}/ext-sub/{idx}.m3u8\"\n",
            escape_hls_quoted(lang),
            if is_default { "YES" } else { "NO" },
        ));
    }

    let is_media_playlist = rewritten_m3u8.contains("#EXTINF:")
        && !rewritten_m3u8.contains("#EXT-X-STREAM-INF:");
    if is_media_playlist {
        return format!(
            "#EXTM3U\n#EXT-X-VERSION:3\n{media_lines}#EXT-X-STREAM-INF:BANDWIDTH=4000000,SUBTITLES=\"ext-subs\"\n{clean_base}/hls/{session_id}/media-variant.m3u8\n"
        );
    }

    if rewritten_m3u8.contains("TYPE=SUBTITLES") {
        return rewritten_m3u8.to_string();
    }

    let mut out = String::with_capacity(rewritten_m3u8.len() + media_lines.len() + 128);
    let mut inserted_media = false;
    for line in rewritten_m3u8.lines() {
        let trimmed = line.trim();
        if trimmed.starts_with("#EXT-X-STREAM-INF:") && !trimmed.contains("SUBTITLES=") {
            out.push_str(trimmed);
            out.push_str(",SUBTITLES=\"ext-subs\"\n");
            continue;
        }
        out.push_str(line);
        out.push('\n');
        if !inserted_media && trimmed == "#EXTM3U" {
            out.push_str(&media_lines);
            inserted_media = true;
        }
    }
    if !inserted_media {
        return format!("#EXTM3U\n{media_lines}{out}");
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_rewrite_m3u8_master_and_disguised_segments() {
        let master = "#EXTM3U\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",NAME=\"Hindi\",DEFAULT=NO,URI=\"a/0/a.m3u8?in=tok\"\n\
#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subs\",NAME=\"English\",URI=\"https://pv.subscdn.top/subs/1/en.m3u8\"\n\
#EXT-X-STREAM-INF:BANDWIDTH=1000000,RESOLUTION=1920x816\n\
1080p/1080p.m3u8?in=tok\n";
        let out = rewrite_m3u8(
            master,
            "https://s12.freecdn39.top/files/123/master.m3u8?in=tok",
            "http://127.0.0.1:9999",
            "sess1",
            true,
        );
        assert!(out.contains("http://127.0.0.1:9999/hls/sess1/manifest.m3u8?u="));
        assert!(out.contains("DEFAULT=YES,AUTOSELECT=YES"));
        assert!(!out.contains("a/0/a.m3u8"));

        let variant =
            "#EXTM3U\n#EXTINF:6.0,\nseg001.woff2?in=tok\n#EXTINF:6.0,\nseg002.jpg?in=tok\n";
        let vout = rewrite_m3u8(
            variant,
            "https://s12.freecdn39.top/files/123/1080p/1080p.m3u8?in=tok",
            "http://127.0.0.1:9999",
            "sess1",
            false,
        );
        assert!(vout.contains("http://127.0.0.1:9999/hls/sess1/seg.ts?u="));
        assert!(!vout.contains("seg001.woff2"));
    }

    #[test]
    fn test_srt_to_vtt() {
        let srt = "1\r\n00:00:01,500 --> 00:00:04,250\r\nHello world!\r\n";
        let vtt = srt_to_vtt(srt);
        assert!(vtt.starts_with("WEBVTT\n\n"));
        assert!(vtt.contains("00:00:01.500 --> 00:00:04.250"));
    }

    #[test]
    fn test_select_hls_variants_picks_highest_res_and_preferred_audio() {
        let master = "#EXTM3U\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",LANGUAGE=\"eng\",NAME=\"1. English\",DEFAULT=YES,URI=\"a/0/0.m3u8\"\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",LANGUAGE=\"hin\",NAME=\"2. Hindi\",DEFAULT=NO,URI=\"a/1/1.m3u8\"\n\
#EXT-X-STREAM-INF:BANDWIDTH=600000,AUDIO=\"aac\",RESOLUTION=1280x720\n\
720p/720p.m3u8\n\
#EXT-X-STREAM-INF:BANDWIDTH=1200000,AUDIO=\"aac\",RESOLUTION=1920x1080\n\
1080p/1080p.m3u8\n";
        let picked =
            select_hls_variants(master, "https://cdn.example/files/1/master.m3u8", "hi").unwrap();
        assert_eq!(
            picked.video_url,
            "https://cdn.example/files/1/1080p/1080p.m3u8"
        );
        assert_eq!(
            picked.audio_url.as_deref(),
            Some("https://cdn.example/files/1/a/1/1.m3u8")
        );

        let segs = parse_media_segments(
            "#EXTM3U\n#EXTINF:5.0,\n000.woff2\n#EXTINF:5.0,\n001.jpg\n",
            "https://cdn.example/files/1/1080p/1080p.m3u8",
        );
        assert_eq!(segs.len(), 2);
        assert_eq!(segs[0], "https://cdn.example/files/1/1080p/000.woff2");
    }

    #[test]
    fn test_select_hls_variants_normalizes_iso639_2_and_strips_prefixes() {
        let master = "#EXTM3U\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",LANGUAGE=\"eng\",NAME=\"1. English\",DEFAULT=YES,URI=\"a/0/0.m3u8\"\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",LANGUAGE=\"jpn\",NAME=\"2. Japanese\",DEFAULT=NO,URI=\"a/1/1.m3u8\"\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",LANGUAGE=\"spa\",NAME=\"3. Spanish\",DEFAULT=NO,URI=\"a/2/2.m3u8\"\n\
#EXT-X-STREAM-INF:BANDWIDTH=1200000,AUDIO=\"aac\",RESOLUTION=1920x1080\n\
1080p/1080p.m3u8\n";
        let ja =
            select_hls_variants(master, "https://cdn.example/files/1/master.m3u8", "ja").unwrap();
        assert_eq!(
            ja.audio_url.as_deref(),
            Some("https://cdn.example/files/1/a/1/1.m3u8")
        );

        let es = select_hls_variants(master, "https://cdn.example/files/1/master.m3u8", "Spanish")
            .unwrap();
        assert_eq!(
            es.audio_url.as_deref(),
            Some("https://cdn.example/files/1/a/2/2.m3u8")
        );
    }

    #[test]
    fn test_local_hls_playlists_and_rewrite() {
        let media =
            build_local_media_playlist(&[(4.5, "v_00000.ts".into()), (6.2, "v_00001.ts".into())]);
        assert!(media.contains("#EXT-X-TARGETDURATION:7"));
        assert!(media.contains("#EXTINF:4.500,\nv_00000.ts"));
        assert!(media.ends_with("#EXT-X-ENDLIST\n"));

        let master = build_local_master_playlist(true, "en");
        let rewritten = rewrite_local_m3u8(&master, "http://127.0.0.1:9999/offline/dl1");
        assert!(rewritten.contains(r#"URI="http://127.0.0.1:9999/offline/dl1/audio.m3u8""#));
        assert!(rewritten.contains("http://127.0.0.1:9999/offline/dl1/video.m3u8\n"));
    }

    #[test]
    fn test_rewrite_m3u8_promotes_audio_without_duplicate_autoselect() {
        let cases = [
            "#EXTM3U\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",NAME=\"English\",DEFAULT=NO,AUTOSELECT=YES,URI=\"a/0/a.m3u8\"\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",NAME=\"Hindi\",DEFAULT=NO,AUTOSELECT=NO,URI=\"a/1/a.m3u8\"\n",
            "#EXTM3U\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",NAME=\"English\",DEFAULT=NO,AUTOSELECT=NO,URI=\"a/0/a.m3u8\"\n",
            "#EXTM3U\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",NAME=\"English\",AUTOSELECT=YES,URI=\"a/0/a.m3u8\"\n",
            "#EXTM3U\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",NAME=\"English\",AUTOSELECT=NO,URI=\"a/0/a.m3u8\"\n",
            "#EXTM3U\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",NAME=\"English\",URI=\"a/0/a.m3u8\"\n",
        ];

        for master in cases {
            let out = rewrite_m3u8(
                master,
                "https://cdn.example/files/1/master.m3u8",
                "http://127.0.0.1:9999",
                "sess1",
                true,
            );
            let first_audio = out
                .lines()
                .find(|l| l.contains("TYPE=AUDIO"))
                .expect("first audio line");
            assert_eq!(first_audio.matches("DEFAULT=").count(), 1, "{first_audio}");
            assert!(first_audio.contains("DEFAULT=YES"), "{first_audio}");
            assert_eq!(
                first_audio.matches("AUTOSELECT=").count(),
                1,
                "{first_audio}"
            );
            assert!(first_audio.contains("AUTOSELECT=YES"), "{first_audio}");
        }
    }

    #[test]
    fn test_parse_hls_master_selects_all_audio_and_subtitles() {
        let master = "#EXTM3U\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",LANGUAGE=\"eng\",NAME=\"1. English\",DEFAULT=YES,AUTOSELECT=YES,URI=\"a/en.m3u8\"\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",LANGUAGE=\"hin\",NAME=\"2. Hindi\",DEFAULT=NO,AUTOSELECT=YES,URI=\"a/hi.m3u8\"\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",LANGUAGE=\"tam\",NAME=\"3. Tamil\",DEFAULT=NO,AUTOSELECT=YES,URI=\"a/ta.m3u8\"\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",LANGUAGE=\"tam\",NAME=\"3. Tamil Dup\",DEFAULT=NO,URI=\"a/ta.m3u8\"\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"other\",LANGUAGE=\"fra\",NAME=\"French\",DEFAULT=NO,URI=\"a/fr.m3u8\"\n\
#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subs\",LANGUAGE=\"en-US.[CC]\",NAME=\"1. English [CC]\",DEFAULT=YES,AUTOSELECT=YES,URI=\"subs/en.[CC].m3u8\"\n\
#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subs\",LANGUAGE=\"hin\",NAME=\"2. Hindi\",DEFAULT=NO,AUTOSELECT=YES,URI=\"subs/hi.vtt\"\n\
#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subs\",LANGUAGE=\"spa\",NAME=\"3. Spanish\",DEFAULT=NO,FORCED=YES,URI=\"subs/es.m3u8\"\n\
#EXT-X-STREAM-INF:BANDWIDTH=600000,AUDIO=\"aac\",SUBTITLES=\"subs\",RESOLUTION=1280x720\n\
720p/720p.m3u8\n\
#EXT-X-STREAM-INF:BANDWIDTH=1800000,AUDIO=\"aac\",SUBTITLES=\"subs\",RESOLUTION=1920x1080\n\
1080p/1080p.m3u8\n";

        let parsed =
            parse_hls_master(master, "https://cdn.example/files/1/master.m3u8", "hi").unwrap();
        assert_eq!(
            parsed.video_url,
            "https://cdn.example/files/1/1080p/1080p.m3u8"
        );
        // All 3 unique audio tracks in "aac" group, with preferred "hi" promoted to index 0
        assert_eq!(parsed.audio_tracks.len(), 3);
        assert_eq!(parsed.audio_tracks[0].name, "Hindi");
        assert!(parsed.audio_tracks[0].is_default);
        assert_eq!(parsed.audio_tracks[1].name, "English");
        assert!(!parsed.audio_tracks[1].is_default);
        assert_eq!(parsed.audio_tracks[2].name, "Tamil");
        assert!(!parsed.audio_tracks[2].is_default);

        // All 3 subtitle tracks preserved with cleaned labels and encoded bracketed URLs
        assert_eq!(parsed.subtitle_tracks.len(), 3);
        assert_eq!(parsed.subtitle_tracks[0].name, "English [CC]");
        assert_eq!(
            parsed.subtitle_tracks[0].url,
            "https://cdn.example/files/1/subs/en.%5BCC%5D.m3u8"
        );
        assert!(parsed.subtitle_tracks[0].is_default);
        assert_eq!(parsed.subtitle_tracks[1].name, "Hindi");
        assert!(parsed.subtitle_tracks[2].forced);
    }

    #[test]
    fn test_parse_hls_master_for_quality_selects_tier_cinema_portrait_and_groups() {
        let base = "https://cdn.example/files/1/master.m3u8";
        let master = "#EXTM3U\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac-low\",LANGUAGE=\"eng\",NAME=\"English Low\",DEFAULT=YES,URI=\"a/low/en.m3u8\"\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac-low\",LANGUAGE=\"hin\",NAME=\"Hindi Low\",DEFAULT=NO,URI=\"a/low/hi.m3u8\"\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac-high\",LANGUAGE=\"eng\",NAME=\"English High\",DEFAULT=YES,URI=\"a/high/en.m3u8\"\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac-high\",LANGUAGE=\"hin\",NAME=\"Hindi High\",DEFAULT=NO,URI=\"a/high/hi.m3u8\"\n\
#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subs-low\",LANGUAGE=\"en\",NAME=\"English Low\",DEFAULT=YES,URI=\"s/low/en.vtt\"\n\
#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subs-high\",LANGUAGE=\"en\",NAME=\"English High\",DEFAULT=YES,URI=\"s/high/en.vtt\"\n\
#EXT-X-STREAM-INF:BANDWIDTH=600000,AUDIO=\"aac-low\",SUBTITLES=\"subs-low\",RESOLUTION=854x360\n\
480p/index.m3u8\n\
#EXT-X-STREAM-INF:BANDWIDTH=1200000,AUDIO=\"aac-low\",SUBTITLES=\"subs-low\",RESOLUTION=1280x544\n\
720p_low/index.m3u8\n\
#EXT-X-STREAM-INF:BANDWIDTH=1800000,AUDIO=\"aac-low\",SUBTITLES=\"subs-low\",RESOLUTION=1280x544\n\
720p_high/index.m3u8\n\
#EXT-X-STREAM-INF:BANDWIDTH=3200000,AUDIO=\"aac-high\",SUBTITLES=\"subs-high\",RESOLUTION=1920x816\n\
1080p/index.m3u8\n";

        let p480 = parse_hls_master_for_quality(master, base, "hi", "480p").unwrap();
        assert_eq!(p480.video_url, "https://cdn.example/files/1/480p/index.m3u8");
        assert_eq!(p480.audio_tracks[0].name, "Hindi Low");
        assert!(p480.audio_tracks[0].is_default);
        assert_eq!(p480.subtitle_tracks[0].name, "English Low");

        let p720 = parse_hls_master_for_quality(master, base, "hin", "720p").unwrap();
        assert_eq!(p720.video_url, "https://cdn.example/files/1/720p_high/index.m3u8");
        assert_eq!(p720.audio_tracks[0].name, "Hindi Low");
        assert!(p720.audio_tracks[0].is_default);

        let p1080 = parse_hls_master_for_quality(master, base, "en", "1080p").unwrap();
        assert_eq!(p1080.video_url, "https://cdn.example/files/1/1080p/index.m3u8");
        assert_eq!(p1080.audio_tracks[0].name, "English High");
        assert_eq!(p1080.subtitle_tracks[0].name, "English High");

        // Legacy / best / unknown fall back to highest effective tier
        for legacy in ["best", "", "auto", "HD"] {
            let best = parse_hls_master_for_quality(master, base, "en", legacy).unwrap();
            assert_eq!(
                best.video_url,
                "https://cdn.example/files/1/1080p/index.m3u8",
                "legacy quality={legacy:?}"
            );
        }

        // Between tiers chooses highest <= target
        let p540 = parse_hls_master_for_quality(master, base, "en", "540p").unwrap();
        assert_eq!(p540.video_url, "https://cdn.example/files/1/480p/index.m3u8");

        // Target below all variants chooses closest above target
        let p360 = parse_hls_master_for_quality(master, base, "en", "360p").unwrap();
        assert_eq!(p360.video_url, "https://cdn.example/files/1/480p/index.m3u8");

        // Portrait streams match effective tier
        let portrait = "#EXTM3U\n\
#EXT-X-STREAM-INF:BANDWIDTH=1000000,RESOLUTION=720x1280\n\
720p.m3u8\n\
#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1080x1920\n\
1080p.m3u8\n";
        assert_eq!(
            parse_hls_master_for_quality(portrait, base, "", "720p")
                .unwrap()
                .video_url,
            "https://cdn.example/files/1/720p.m3u8"
        );

        // No RESOLUTION metadata falls back to highest bandwidth
        let no_res = "#EXTM3U\n\
#EXT-X-STREAM-INF:BANDWIDTH=600000\n\
low.m3u8\n\
#EXT-X-STREAM-INF:BANDWIDTH=2200000\n\
high.m3u8\n";
        assert_eq!(
            parse_hls_master_for_quality(no_res, base, "", "480p")
                .unwrap()
                .video_url,
            "https://cdn.example/files/1/high.m3u8"
        );
    }

    #[test]
    fn test_merge_webvtt_contents_and_subtitle_playlist_parsing() {
        let playlist = "#EXTM3U\n#EXTINF:6.0,\nseg0.vtt\n#EXTINF:6.0,\nseg1.vtt\n#EXT-X-ENDLIST\n";
        assert_eq!(
            parse_subtitle_playlist_content(playlist, "https://cdn.example/subs/en.m3u8"),
            SubtitlePlaylistContent::Segments(vec![
                "https://cdn.example/subs/seg0.vtt".to_string(),
                "https://cdn.example/subs/seg1.vtt".to_string(),
            ])
        );

        let direct_vtt = "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nHi\n";
        assert!(matches!(
            parse_subtitle_playlist_content(direct_vtt, "https://cdn.example/subs/en.vtt"),
            SubtitlePlaylistContent::Direct(_)
        ));

        let direct_ass = "[Script Info]\n[Events]\nDialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,ASS cue\n";
        assert!(matches!(
            parse_subtitle_playlist_content(direct_ass, "https://cdn.example/subs/en.ass"),
            SubtitlePlaylistContent::Direct(_)
        ));

        let merged = merge_webvtt_contents(&[
            "WEBVTT\n\nNOTE comment\n\n00:00:01.000 --> 00:00:03.000\nFirst line\n".to_string(),
            "WEBVTT\n\n00:00:01.000 --> 00:00:03.000\nFirst line\n\n00:00:04.000 --> 00:00:06.000\nSecond line\n".to_string(),
            "1\r\n00:00:07,500 --> 00:00:09,250\r\nThird SRT cue\r\n".to_string(),
            "[Script Info]\n[Events]\nDialogue: 0,0:00:10.00,0:00:12.50,Default,,0,0,0,,{\\i1}Fourth ASS cue{\\i0}\n".to_string(),
        ]);
        assert!(merged.starts_with("WEBVTT\n\n"));
        assert_eq!(merged.matches("WEBVTT").count(), 1);
        assert_eq!(merged.matches("First line").count(), 1);
        assert!(merged.contains("00:00:04.000 --> 00:00:06.000\nSecond line"));
        assert!(merged.contains("00:00:07.500 --> 00:00:09.250\nThird SRT cue"));
        assert!(merged.contains("00:00:10.000 --> 00:00:12.500\nFourth ASS cue"));
    }

    #[test]
    fn test_build_local_master_playlist_multi_audio_and_subtitles() {
        let master = build_local_master_playlist_multi(
            &[
                LocalAudioPlaylistEntry {
                    lang: "en".into(),
                    name: "English".into(),
                    is_default: true,
                    playlist_name: "audio_0.m3u8".into(),
                },
                LocalAudioPlaylistEntry {
                    lang: "hi".into(),
                    name: "Hindi".into(),
                    is_default: false,
                    playlist_name: "audio_1.m3u8".into(),
                },
            ],
            &[LocalSubtitlePlaylistEntry {
                lang: "en".into(),
                name: "English".into(),
                is_default: true,
                forced: false,
                playlist_name: "sub_0.m3u8".into(),
            }],
        );
        assert!(master.contains("URI=\"audio_0.m3u8\""));
        assert!(master.contains("URI=\"audio_1.m3u8\""));
        assert!(master.contains("URI=\"sub_0.m3u8\""));
        assert!(master.contains("AUDIO=\"audio\",SUBTITLES=\"subs\""));

        let sub_m3u8 = build_local_subtitle_playlist(120.5, "sub_0.vtt");
        assert!(sub_m3u8.contains("#EXT-X-TARGETDURATION:121"));
        assert!(sub_m3u8.contains("#EXTINF:120.500,\nsub_0.vtt"));
    }

    #[test]
    fn test_build_local_master_playlist_deduplicates_names_and_single_default() {
        let master = build_local_master_playlist_multi(
            &[
                LocalAudioPlaylistEntry {
                    lang: "en".into(),
                    name: "English".into(),
                    is_default: true,
                    playlist_name: "audio_0.m3u8".into(),
                },
                LocalAudioPlaylistEntry {
                    lang: "en".into(),
                    name: "English".into(),
                    is_default: true,
                    playlist_name: "audio_1.m3u8".into(),
                },
            ],
            &[
                LocalSubtitlePlaylistEntry {
                    lang: "en".into(),
                    name: "English".into(),
                    is_default: true,
                    forced: false,
                    playlist_name: "sub_0.m3u8".into(),
                },
                LocalSubtitlePlaylistEntry {
                    lang: "en".into(),
                    name: "English".into(),
                    is_default: true,
                    forced: false,
                    playlist_name: "sub_1.m3u8".into(),
                },
            ],
        );
        assert!(master.contains("NAME=\"English\",LANGUAGE=\"en\",DEFAULT=YES,AUTOSELECT=YES,URI=\"audio_0.m3u8\""));
        assert!(master.contains("NAME=\"English (2)\",LANGUAGE=\"en\",DEFAULT=NO,AUTOSELECT=YES,URI=\"audio_1.m3u8\""));
        assert!(master.contains("NAME=\"English\",LANGUAGE=\"en\",DEFAULT=YES,AUTOSELECT=YES,FORCED=NO,URI=\"sub_0.m3u8\""));
        assert!(master.contains("NAME=\"English (2)\",LANGUAGE=\"en\",DEFAULT=NO,AUTOSELECT=YES,FORCED=NO,URI=\"sub_1.m3u8\""));
    }

    #[test]
    fn test_ass_to_vtt_and_external_subtitle_m3u8_injection() {
        assert_eq!(format_ass_time("0:00:01.12é"), None);
        let ass = "[Script Info]\nTitle: Anime\n\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\nDialogue: 0,0:00:01.50,0:00:04.25,Default,,0,0,0,,{\\i1}Hello{\\i0}\\N\\NWorld\n";
        let vtt = normalize_subtitle_to_vtt(ass);
        assert!(vtt.starts_with("WEBVTT\n\n"));
        assert!(vtt.contains("00:00:01.500 --> 00:00:04.250\nHello\nWorld"));

        let media_only = "#EXTM3U\n#EXTINF:6.0,\nhttp://127.0.0.1:9999/hls/s1/seg.ts?u=abc\n";
        let wrapped = inject_external_subtitles_into_m3u8(
            media_only,
            "http://127.0.0.1:9999",
            "s1",
            &[HlsExternalSubtitle {
                label: "English".into(),
                language: "en".into(),
                is_default: true,
            }],
        );
        assert!(wrapped.contains("TYPE=SUBTITLES,GROUP-ID=\"ext-subs\",NAME=\"English\",LANGUAGE=\"en\",DEFAULT=YES"));
        assert!(wrapped.contains("http://127.0.0.1:9999/hls/s1/ext-sub/0.m3u8"));
        assert!(wrapped.contains("http://127.0.0.1:9999/hls/s1/media-variant.m3u8"));
    }

    #[test]
    fn test_parse_hls_media_playlist_handles_method_none_fmp4_and_bracketed_base() {
        let none_and_fmp4 = "#EXTM3U\n\
#EXT-X-VERSION:7\n\
#EXT-X-TARGETDURATION:6\n\
#EXT-X-MEDIA-SEQUENCE:10\n\
#EXT-X-KEY:METHOD=NONE\n\
#EXT-X-MAP:URI=\"init.mp4\"\n\
#EXTINF:5.500,\n\
seg_000.m4s\n\
#EXTINF:6.000,\n\
seg_001.m4s\n\
#EXT-X-ENDLIST\n";
        let parsed = parse_hls_media_playlist(
            none_and_fmp4,
            "https://cdn.example/show [s1]/1080p/index.m3u8",
        );
        assert!(!parsed.is_encrypted());
        assert!(!parsed.has_byterange);
        assert_eq!(parsed.media_sequence, 10);
        assert_eq!(parsed.target_duration, 6);
        assert_eq!(
            parsed.init_map_url.as_deref(),
            Some("https://cdn.example/show%20%5Bs1%5D/1080p/init.mp4")
        );
        assert_eq!(parsed.segments.len(), 2);
        assert_eq!(
            parsed.segments[0].url,
            "https://cdn.example/show%20%5Bs1%5D/1080p/seg_000.m4s"
        );

        let local_fmp4 = build_local_media_playlist_with_options(
            &[(5.5, "v_00000.m4s".into())],
            Some("v_init.mp4"),
            10,
        );
        assert!(local_fmp4.contains("#EXT-X-VERSION:7"));
        assert!(local_fmp4.contains("#EXT-X-MEDIA-SEQUENCE:10"));
        assert!(local_fmp4.contains("#EXT-X-MAP:URI=\"v_init.mp4\""));
        let rewritten = rewrite_local_m3u8(&local_fmp4, "http://127.0.0.1:9999/offline/dl1");
        assert!(rewritten.contains("#EXT-X-MAP:URI=\"http://127.0.0.1:9999/offline/dl1/v_init.mp4\""));
        assert!(rewritten.contains("http://127.0.0.1:9999/offline/dl1/v_00000.m4s"));

        let encrypted = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n#EXTINF:5.0,\nseg0.ts\n";
        assert!(parse_hls_media_playlist(encrypted, "https://cdn.example/v.m3u8").is_encrypted());

        let byterange = "#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\",BYTERANGE=\"720@0\"\n#EXTINF:5.0,\nseg0.m4s\n";
        assert!(parse_hls_media_playlist(byterange, "https://cdn.example/v.m3u8").has_byterange);
    }

    #[test]
    fn netmirror_subtitles_are_moved_onto_the_speech_and_anime_is_left_alone() {
        let raw = "WEBVTT\n\n1\n00:00:00.300 --> 00:00:02.000\nFirst --> not a cue\n\n\
                   59:59.900 --> 01:00:01.000 line:90% align:center\nSecond\n";
        let vtt = align_subtitle_vtt(Some(Ott::Nf), raw.to_string());
        assert_eq!(
            vtt,
            "WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:126000,LOCAL:00:00:00.000\n\n1\n\
             00:00:00.000 --> 00:00:01.200\nFirst --> not a cue\n\n\
             00:59:59.100 --> 01:00:00.200 line:90% align:center\nSecond\n"
        );
        for ott in [Some(Ott::Anime), None] {
            assert_eq!(align_subtitle_vtt(ott, raw.to_string()), raw);
        }
        // A file that states its own mapping keeps it.
        let mapped = "WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:900000,LOCAL:00:00:00.000\n\n00:05.000 --> 00:06.000\nHi\n";
        let vtt = align_subtitle_vtt(Some(Ott::Hs), mapped.to_string());
        assert_eq!(vtt.matches("X-TIMESTAMP-MAP").count(), 1);
        assert!(vtt.contains("MPEGTS:900000"));
        assert!(vtt.contains("00:00:04.200 --> 00:00:05.200"));
    }
}
