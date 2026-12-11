//! Shared HLS manifest parsing, variant selection, URI rewriting, local VOD playlist
//! generation, and SRT->VTT subtitle conversion used by both `proxy` and `downloader`.

use std::sync::OnceLock;

use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use base64::Engine;
use regex::Regex;
use url::Url;

pub fn encode_proxy_url(url: &str) -> String {
    URL_SAFE_NO_PAD.encode(url.as_bytes())
}

pub fn decode_proxy_url(b64: &str) -> Option<String> {
    let bytes = URL_SAFE_NO_PAD.decode(b64).ok()?;
    String::from_utf8(bytes).ok()
}

pub fn resolve_rel_url(base: Option<&Url>, raw: &str) -> String {
    if raw.starts_with("http://") || raw.starts_with("https://") {
        return raw.to_string();
    }
    if let Some(b) = base {
        if let Ok(joined) = b.join(raw) {
            return joined.to_string();
        }
    }
    raw.to_string()
}

fn uri_regex() -> &'static Regex {
    static URI_RE: OnceLock<Regex> = OnceLock::new();
    URI_RE.get_or_init(|| Regex::new(r#"URI="([^"]+)""#).expect("valid URI regex"))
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
    let base = Url::parse(master_base_url).ok();

    // Direct media playlist (already contains #EXTINF segments)
    if master_text.contains("#EXTINF:") && !master_text.contains("#EXT-X-STREAM-INF:") {
        return Some(SelectedHlsVariants {
            video_url: master_base_url.to_string(),
            audio_url: None,
        });
    }

    static LANG_RE: OnceLock<Regex> = OnceLock::new();
    static NAME_RE: OnceLock<Regex> = OnceLock::new();
    static BW_RE: OnceLock<Regex> = OnceLock::new();
    static RES_RE: OnceLock<Regex> = OnceLock::new();

    let uri_re = uri_regex();
    let lang_re = LANG_RE.get_or_init(|| Regex::new(r#"LANGUAGE="([^"]+)""#).expect("valid regex"));
    let name_re = NAME_RE.get_or_init(|| Regex::new(r#"NAME="([^"]+)""#).expect("valid regex"));
    let bw_re = BW_RE.get_or_init(|| Regex::new(r"BANDWIDTH=(\d+)").expect("valid regex"));
    let res_re = RES_RE.get_or_init(|| Regex::new(r"RESOLUTION=(\d+)x(\d+)").expect("valid regex"));

    let mut audio_tracks: Vec<(String, String, bool, String)> = Vec::new();
    let mut video_variants: Vec<(u64, u64, String)> = Vec::new();

    let lines: Vec<&str> = master_text.lines().map(str::trim).collect();
    let mut i = 0;
    while i < lines.len() {
        let line = lines[i];
        if line.starts_with("#EXT-X-MEDIA:") && line.contains("TYPE=AUDIO") {
            if let Some(uri_cap) = uri_re.captures(line) {
                let uri = resolve_rel_url(base.as_ref(), &uri_cap[1]);
                let lang = lang_re
                    .captures(line)
                    .map(|c| c[1].to_lowercase())
                    .unwrap_or_default();
                let name = name_re
                    .captures(line)
                    .map(|c| c[1].to_lowercase())
                    .unwrap_or_default();
                let is_default = line.contains("DEFAULT=YES");
                audio_tracks.push((lang, name, is_default, uri));
            }
        } else if line.starts_with("#EXT-X-STREAM-INF:") {
            let bw: u64 = bw_re
                .captures(line)
                .and_then(|c| c[1].parse().ok())
                .unwrap_or(0);
            let height: u64 = res_re
                .captures(line)
                .and_then(|c| c[2].parse().ok())
                .unwrap_or(0);
            // Next non-empty non-comment line is the variant URL
            let mut j = i + 1;
            while j < lines.len() {
                if !lines[j].is_empty() && !lines[j].starts_with('#') {
                    video_variants.push((height, bw, resolve_rel_url(base.as_ref(), lines[j])));
                    i = j;
                    break;
                }
                j += 1;
            }
        }
        i += 1;
    }

    video_variants.sort_by(|a, b| b.0.cmp(&a.0).then_with(|| b.1.cmp(&a.1)));
    let video_url = video_variants.first()?.2.clone();

    let pref = preferred_audio_lang.trim().to_lowercase();
    let audio_url = if audio_tracks.is_empty() {
        None
    } else if !pref.is_empty() {
        audio_tracks
            .iter()
            .find(|(lang, name, _, _)| matches_lang(lang, name, &pref))
            .or_else(|| audio_tracks.iter().find(|(_, _, def, _)| *def))
            .or_else(|| audio_tracks.first())
            .map(|t| t.3.clone())
    } else {
        audio_tracks
            .iter()
            .find(|(_, _, def, _)| *def)
            .or_else(|| audio_tracks.first())
            .map(|t| t.3.clone())
    };

    Some(SelectedHlsVariants {
        video_url,
        audio_url,
    })
}

/// Parses media segment URLs and their `#EXTINF` durations (in seconds, defaulting to 6.0).
pub fn parse_media_segments_with_durations(playlist: &str, base_url: &str) -> Vec<(f64, String)> {
    let base = Url::parse(base_url).ok();
    let mut out = Vec::new();
    let mut pending_dur: f64 = 6.0;
    for line in playlist.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() {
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
        out.push((pending_dur, abs));
        pending_dur = 6.0;
    }
    out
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
    let target_dur = segments
        .iter()
        .map(|(d, _)| d.ceil().max(1.0) as u64)
        .max()
        .unwrap_or(6);
    let mut out = format!(
        "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXT-X-TARGETDURATION:{target_dur}\n#EXT-X-MEDIA-SEQUENCE:0\n"
    );
    for (dur, filename) in segments {
        out.push_str(&format!("#EXTINF:{dur:.3},\n{filename}\n"));
    }
    out.push_str("#EXT-X-ENDLIST\n");
    out
}

/// Generates a local master playlist (`master.m3u8`) referencing `video.m3u8` and optional `audio.m3u8`.
pub fn build_local_master_playlist(has_separate_audio: bool, audio_lang: &str) -> String {
    let mut out = String::from("#EXTM3U\n#EXT-X-VERSION:3\n");
    if has_separate_audio {
        let lang = if audio_lang.trim().is_empty() {
            "und"
        } else {
            audio_lang.trim()
        };
        out.push_str(&format!(
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"audio\",NAME=\"{lang}\",LANGUAGE=\"{lang}\",DEFAULT=YES,AUTOSELECT=YES,URI=\"audio.m3u8\"\n"
        ));
        out.push_str("#EXT-X-STREAM-INF:BANDWIDTH=2000000,AUDIO=\"audio\"\nvideo.m3u8\n");
    } else {
        out.push_str("#EXT-X-STREAM-INF:BANDWIDTH=2000000\nvideo.m3u8\n");
    }
    out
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
}
