use std::collections::HashSet;
use std::sync::{Arc, Mutex};

use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use base64::Engine;
use chrono::Utc;
use mirror_core::anime::{
    parse_episode_id, parse_season_id, AnimeService, ExternalSubtitleTrack,
    SkipRanges as AnimeSkipRanges,
};
use mirror_core::db::{AppDb, AppSettings, DownloadRecord, SkipRange, TrackPref, WatchProgress};
use mirror_core::events::EventSink;
use mirror_core::netmirror::NetMirrorClient;
use mirror_core::recommend::Recommender;
use mirror_core::resume::{save_progress_and_spawn_up_next, CachedEpisodeSource};
use mirror_core::tracks::is_completed_ms;
use serde::{Deserialize, Deserializer, Serialize};
use tauri_plugin_mirror_player::{
    NativeSkipRanges, NativeSkipSegment, NativeSubtitleTrack, OpenPlayerRequest,
    PlaybackProgressContext, PlayerEvent,
};

fn deserialize_null_default<'de, D, T>(deserializer: D) -> Result<T, D::Error>
where
    T: Default + Deserialize<'de>,
    D: Deserializer<'de>,
{
    Ok(Option::<T>::deserialize(deserializer)?.unwrap_or_default())
}

/// Request payload for the `play_native` Tauri command, allowing the Rust shell to resolve
/// resume position, online/offline proxy URLs, track preferences, and launch AVPlayer.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PlayNativeRequest {
    pub ott: String,
    pub title_id: String,
    pub content_id: String,
    #[serde(default)]
    pub season_id: String,
    pub title: String,
    #[serde(default)]
    pub ep_label: String,
    #[serde(default)]
    pub ep_title: String,
    #[serde(default)]
    pub poster: String,
    #[serde(default)]
    pub backdrop: String,
    #[serde(default)]
    pub start_ms: i64,
    #[serde(default)]
    pub offline_download_id: Option<String>,
    #[serde(default)]
    pub preferred_audio_lang: Option<String>,
    #[serde(default)]
    pub preferred_sub_lang: Option<String>,
    #[serde(default)]
    pub provider: Option<String>,
    #[serde(default, deserialize_with = "deserialize_null_default")]
    pub exclude_providers: Vec<String>,
    #[serde(default)]
    pub skip_intro_mode: Option<String>,
    #[serde(default)]
    pub skip_outro_mode: Option<String>,
    #[serde(default)]
    pub preserve_position: bool,
    #[serde(default)]
    pub reuse_active_player: bool,
}

/// Extracts the canonical anime audio edition (`"sub"` or `"dub"`) for native AVPlayer controls.
pub fn extract_anime_audio_edition(
    ott: &str,
    content_id: &str,
    season_id: &str,
) -> Option<String> {
    if !ott.eq_ignore_ascii_case("anime") {
        return None;
    }
    if let Ok((_, audio, _)) = parse_episode_id(content_id) {
        return Some(audio.as_str().to_string());
    }
    if let Ok((_, audio)) = parse_season_id(season_id) {
        return Some(audio.as_str().to_string());
    }
    None
}

/// Returns true when a resolved playback session uses direct progressive MP4 delivery
/// (where HLS `#EXT-X-MEDIA:TYPE=SUBTITLES` injection does not apply).
pub fn is_direct_mp4_stream(mime_type: Option<&str>, stream_url: &str) -> bool {
    if let Some(mime) = mime_type.map(str::trim).filter(|s| !s.is_empty()) {
        let lower = mime.to_ascii_lowercase();
        if lower.contains("mpegurl") || lower.contains("hls") {
            return false;
        }
        if lower == "video/mp4" || lower.starts_with("video/mp4;") {
            return true;
        }
    }
    let lower_url = stream_url.trim().to_ascii_lowercase();
    if lower_url.contains(".m3u8") || lower_url.contains("/master.m3u8") {
        return false;
    }
    let path_only = lower_url.split(['?', '#']).next().unwrap_or(&lower_url);
    path_only.contains("/media/") || path_only.ends_with(".mp4") || path_only.ends_with(".m4v")
}

/// Maps proxied normalized WebVTT external subtitle tracks for direct MP4 streams into
/// `NativeSubtitleTrack` entries for native iOS AVPlayer playback. Always returns an empty
/// list for HLS streams so the existing HLS subtitle injection path remains unchanged.
pub fn direct_mp4_native_subtitles(
    mime_type: Option<&str>,
    stream_url: &str,
    subtitles: &[ExternalSubtitleTrack],
) -> Vec<NativeSubtitleTrack> {
    if subtitles.is_empty() || !is_direct_mp4_stream(mime_type, stream_url) {
        return Vec::new();
    }
    subtitles
        .iter()
        .filter_map(|sub| {
            let url = sub.url.trim();
            if url.is_empty() {
                return None;
            }
            let mime = sub.mime_type.trim();
            Some(NativeSubtitleTrack {
                url: url.to_string(),
                label: sub.label.trim().to_string(),
                language: sub.language.trim().to_string(),
                mime_type: Some(if mime.is_empty() {
                    "text/vtt".to_string()
                } else {
                    mime.to_string()
                }),
                default: sub.default,
            })
        })
        .collect()
}

/// Returns the local proxy master playlist URL for a no-remux offline HLS download.
pub fn build_offline_hls_url(proxy_base_url: &str, download_id: &str) -> String {
    let base = proxy_base_url.trim_end_matches('/');
    format!("{base}/offline/{download_id}/master.m3u8")
}

/// Resolves the local proxy stream URL and any sidecar WebVTT subtitles for a completed
/// offline download (HLS folder or direct progressive MP4).
pub fn resolve_offline_playback_source(
    proxy_base_url: &str,
    rec: &DownloadRecord,
) -> (String, Vec<NativeSubtitleTrack>) {
    let base = proxy_base_url.trim_end_matches('/');
    if rec.file_path.to_ascii_lowercase().ends_with(".m3u8") {
        return (build_offline_hls_url(base, &rec.id), Vec::new());
    }
    let url = format!("{base}/offline/{}", rec.id);
    let subs = rec
        .subtitle_tracks
        .iter()
        .filter(|s| !s.id.trim().is_empty())
        .map(|s| NativeSubtitleTrack {
            url: format!("{base}/offline/{}/sub/{}.vtt", rec.id, s.id),
            label: if s.name.trim().is_empty() {
                s.lang.clone()
            } else {
                s.name.clone()
            },
            language: s.lang.clone(),
            mime_type: Some("text/vtt".to_string()),
            default: s.is_default,
        })
        .collect();
    (url, subs)
}

/// Builds a proxied `/img?u=<b64>` artwork URL for Lock Screen / Now Playing metadata.
pub fn build_artwork_proxy_url(proxy_base_url: &str, raw_url: &str) -> Option<String> {
    let trimmed = raw_url.trim();
    if trimmed.is_empty() {
        return None;
    }
    let base = proxy_base_url.trim_end_matches('/');
    if base.is_empty() {
        return Some(trimmed.to_string());
    }
    let encoded = URL_SAFE_NO_PAD.encode(trimmed.as_bytes());
    Some(format!("{base}/img?u={encoded}"))
}

/// Formats a subtitle string (`"S1 E1 — Secrets"`) from episode label and episode title.
pub fn format_native_subtitle(ep_label: &str, ep_title: &str) -> String {
    let label = ep_label.trim();
    let title = ep_title.trim();
    match (label.is_empty(), title.is_empty()) {
        (true, true) => String::new(),
        (false, true) => label.to_string(),
        (true, false) => title.to_string(),
        (false, false) => format!("{label} — {title}"),
    }
}

fn normalize_skip_mode(raw: Option<&str>) -> Option<String> {
    let trimmed = raw?.trim().to_ascii_lowercase();
    match trimmed.as_str() {
        "manual" | "auto" | "off" => Some(trimmed),
        _ => None,
    }
}

/// Resolves the intro/outro skip modes forwarded to the native AVPlayer skipper.
pub fn resolve_native_skip_modes(
    req: &PlayNativeRequest,
    settings: &AppSettings,
) -> (Option<String>, Option<String>) {
    if req.ott.eq_ignore_ascii_case("anime") {
        let intro_mode = normalize_skip_mode(req.skip_intro_mode.as_deref())
            .or_else(|| normalize_skip_mode(Some(settings.anime_skip_intro.as_str())))
            .or_else(|| Some("manual".to_string()));
        let outro_mode = normalize_skip_mode(req.skip_outro_mode.as_deref())
            .or_else(|| normalize_skip_mode(Some(settings.anime_skip_outro.as_str())))
            .or_else(|| Some("manual".to_string()));
        (intro_mode, outro_mode)
    } else {
        let intro_mode = Some(if settings.skip_intro { "manual" } else { "off" }.to_string());
        let outro_mode = Some("off".to_string());
        (intro_mode, outro_mode)
    }
}

/// Merges a user-saved manual `SkipRange` (highest precedence for intro) with
/// anime provider / chapter / AniSkip `SkipRanges` into normalized native AVPlayer skip ranges.
pub fn merge_native_skip_ranges(
    manual: Option<&SkipRange>,
    anime: Option<&AnimeSkipRanges>,
) -> Option<NativeSkipRanges> {
    let manual_intro = manual.and_then(|r| {
        if r.intro_start.is_finite()
            && r.intro_end.is_finite()
            && r.intro_start >= 0.0
            && r.intro_end > r.intro_start + 1.0
        {
            Some(NativeSkipSegment {
                start_ms: (r.intro_start * 1000.0).round() as i64,
                end_ms: (r.intro_end * 1000.0).round() as i64,
                source: Some("manual".to_string()),
            })
        } else {
            None
        }
    });

    let anime_intro = anime.and_then(|r| r.intro.as_ref()).map(|seg| NativeSkipSegment {
        start_ms: seg.start_ms,
        end_ms: seg.end_ms,
        source: (!seg.source.trim().is_empty()).then(|| seg.source.clone()),
    });

    let anime_outro = anime.and_then(|r| r.outro.as_ref()).map(|seg| NativeSkipSegment {
        start_ms: seg.start_ms,
        end_ms: seg.end_ms,
        source: (!seg.source.trim().is_empty()).then(|| seg.source.clone()),
    });

    NativeSkipRanges {
        intro: manual_intro.or(anime_intro),
        outro: anime_outro,
    }
    .normalized()
}

/// Builds the plugin `OpenPlayerRequest` from a `PlayNativeRequest`, resolved proxy/offline
/// stream URL, reconciled resume start timestamp, and saved track/app preferences.
#[allow(clippy::too_many_arguments)]
pub fn build_open_player_request(
    req: &PlayNativeRequest,
    stream_url: String,
    resolved_content_id: String,
    resolved_season_id: String,
    resolved_ep_title: String,
    resolved_start_ms: i64,
    proxy_base_url: &str,
    track_pref: Option<&TrackPref>,
    settings: &AppSettings,
) -> OpenPlayerRequest {
    build_open_player_request_with_skips(
        req,
        stream_url,
        resolved_content_id,
        resolved_season_id,
        resolved_ep_title,
        resolved_start_ms,
        proxy_base_url,
        track_pref,
        settings,
        None,
        None,
    )
}

/// Builds the plugin `OpenPlayerRequest`, including resolved skip intro/outro modes and
/// any initial manual or provider-inline skip ranges.
#[allow(clippy::too_many_arguments)]
pub fn build_open_player_request_with_skips(
    req: &PlayNativeRequest,
    stream_url: String,
    resolved_content_id: String,
    resolved_season_id: String,
    resolved_ep_title: String,
    resolved_start_ms: i64,
    proxy_base_url: &str,
    track_pref: Option<&TrackPref>,
    settings: &AppSettings,
    saved_skip_range: Option<&SkipRange>,
    inline_skip_ranges: Option<&AnimeSkipRanges>,
) -> OpenPlayerRequest {
    let audio_lang = req
        .preferred_audio_lang
        .as_deref()
        .filter(|s| !s.trim().is_empty())
        .or_else(|| {
            track_pref
                .and_then(|p| p.audio_lang.as_deref())
                .filter(|s| !s.trim().is_empty())
        })
        .or_else(|| {
            let s = settings.default_audio_lang.trim();
            (!s.is_empty()).then_some(s)
        })
        .map(ToString::to_string);

    let sub_lang = req
        .preferred_sub_lang
        .as_deref()
        .filter(|s| !s.trim().is_empty())
        .or_else(|| {
            track_pref
                .and_then(|p| p.sub_lang.as_deref())
                .filter(|s| !s.trim().is_empty())
        })
        .or_else(|| {
            let s = settings.default_sub_lang.trim();
            (!s.is_empty()).then_some(s)
        })
        .map(ToString::to_string);

    let artwork_raw = if !req.poster.trim().is_empty() {
        req.poster.as_str()
    } else {
        req.backdrop.as_str()
    };
    let artwork_url = build_artwork_proxy_url(proxy_base_url, artwork_raw);

    let title_id = if req.title_id.trim().is_empty() {
        resolved_content_id.clone()
    } else {
        req.title_id.clone()
    };

    let (skip_intro_mode, skip_outro_mode) = resolve_native_skip_modes(req, settings);
    let skip_ranges = merge_native_skip_ranges(saved_skip_range, inline_skip_ranges);
    let anime_audio_edition =
        extract_anime_audio_edition(&req.ott, &resolved_content_id, &resolved_season_id);

    OpenPlayerRequest {
        url: stream_url,
        start_ms: resolved_start_ms.max(0),
        title: req.title.clone(),
        subtitle: format_native_subtitle(&req.ep_label, &resolved_ep_title),
        artwork_url,
        preferred_audio_lang: audio_lang,
        preferred_sub_lang: sub_lang,
        skip_intro_mode,
        skip_outro_mode,
        skip_ranges,
        subtitles: Vec::new(),
        lower_quality_urls: Vec::new(),
        anime_audio_edition,
        reuse_active_player: req.reuse_active_player,
        context: Some(PlaybackProgressContext {
            ott: req.ott.clone(),
            title_id,
            content_id: resolved_content_id,
            season_id: resolved_season_id,
            title: req.title.clone(),
            ep_label: req.ep_label.clone(),
            ep_title: resolved_ep_title,
            poster: req.poster.clone(),
            backdrop: req.backdrop.clone(),
            playback_id: String::new(),
        }),
    }
}

/// Returns true when a native player error indicates an expired or missing NetMirror token
/// (`code == "NO_TOKEN"` or HTTP `401` / `403`), signalling that AVPlayer should close and
/// prompt OTP verification. Keyless anime streams never require a NetMirror token.
pub fn is_no_token_player_error(event: &PlayerEvent) -> bool {
    match event {
        PlayerEvent::Error { context, event: ev } => {
            if context
                .as_ref()
                .is_some_and(|ctx| ctx.ott.eq_ignore_ascii_case("anime"))
            {
                return false;
            }
            ev.code
                .as_deref()
                .is_some_and(|c| c.eq_ignore_ascii_case("NO_TOKEN"))
                || matches!(ev.status_code, Some(401 | 403))
        }
        _ => false,
    }
}

/// Converts a native player position update and its launch context into a `WatchProgress` row.
/// Returns `None` if required identifiers are missing or if a premature 0ms event arrives before
/// playback has actually advanced (preventing accidental clobbering of saved resume timestamps).
pub fn map_native_progress(
    ctx: &PlaybackProgressContext,
    position_ms: i64,
    duration_ms: i64,
    force_completed: bool,
    now_sec: i64,
) -> Option<WatchProgress> {
    if ctx.ott.trim().is_empty() || ctx.content_id.trim().is_empty() {
        return None;
    }

    let pos_ms = position_ms.max(0);
    let dur_ms = duration_ms.max(0);
    let completed = force_completed || is_completed_ms(pos_ms, dur_ms);

    if pos_ms == 0 && !completed {
        return None;
    }

    let effective_pos_ms = if force_completed && dur_ms > 0 {
        pos_ms.max(dur_ms)
    } else {
        pos_ms
    };

    Some(WatchProgress {
        ott: ctx.ott.clone(),
        content_id: ctx.content_id.clone(),
        title_id: if ctx.title_id.trim().is_empty() {
            ctx.content_id.clone()
        } else {
            ctx.title_id.clone()
        },
        season_id: ctx.season_id.clone(),
        title: ctx.title.clone(),
        ep_label: ctx.ep_label.clone(),
        ep_title: ctx.ep_title.clone(),
        poster: ctx.poster.clone(),
        backdrop: ctx.backdrop.clone(),
        position_sec: (effective_pos_ms as f64) / 1000.0,
        duration_sec: (dur_ms as f64) / 1000.0,
        position_ms: effective_pos_ms,
        duration_ms: dur_ms,
        completed,
        updated_at: now_sec,
        next_content_id: String::new(),
        next_season_id: String::new(),
        next_season_num: 0,
        next_episode_num: 0,
        next_episode_title: String::new(),
        next_still_url: String::new(),
        series_finished: false,
    })
}

/// Maps any `PlayerEvent` that carries playback progress (`Progress`, `Closed`, or `Ended`) to a
/// `WatchProgress` record ready for `save_progress_and_spawn_up_next`.
pub fn watch_progress_from_player_event(
    event: &PlayerEvent,
    now_sec: i64,
) -> Option<WatchProgress> {
    match event {
        PlayerEvent::Progress {
            context: Some(ctx),
            event: ev,
        } => {
            if ev.reason.eq_ignore_ascii_case("ready") {
                None
            } else {
                map_native_progress(ctx, ev.position_ms, ev.duration_ms, false, now_sec)
            }
        }
        PlayerEvent::Closed {
            context: Some(ctx),
            event: ev,
        } => map_native_progress(ctx, ev.position_ms, ev.duration_ms, false, now_sec),
        PlayerEvent::Ended {
            context: Some(ctx),
            event: ev,
        } => map_native_progress(ctx, ev.position_ms, ev.duration_ms, true, now_sec),
        _ => None,
    }
}

/// Persists native player progress to SQLite and triggers background Up Next resolution,
/// matching desktop's `save_progress` command semantics. Returns `true` when progress was persisted.
pub fn persist_native_player_event(
    db: &Arc<AppDb>,
    client: &Arc<NetMirrorClient>,
    recommender: &Arc<Recommender>,
    up_next_inflight: &Arc<Mutex<HashSet<String>>>,
    event_sink: &Arc<dyn EventSink>,
    event: &PlayerEvent,
) -> bool {
    persist_native_player_event_with_anime(
        db,
        client,
        None,
        recommender,
        up_next_inflight,
        event_sink,
        event,
    )
}

/// Same as `persist_native_player_event`, routing `ott == "anime"` Up Next lookups through `AnimeService`.
pub fn persist_native_player_event_with_anime(
    db: &Arc<AppDb>,
    client: &Arc<NetMirrorClient>,
    anime: Option<&Arc<AnimeService>>,
    recommender: &Arc<Recommender>,
    up_next_inflight: &Arc<Mutex<HashSet<String>>>,
    event_sink: &Arc<dyn EventSink>,
    event: &PlayerEvent,
) -> bool {
    let Some(progress) = watch_progress_from_player_event(event, Utc::now().timestamp()) else {
        return false;
    };

    if let PlayerEvent::Closed { event: ev, .. } = event {
        if ev.duration_ms <= 0 {
            if ev.position_ms <= 0 {
                return false;
            }
            if db
                .get_progress(&progress.ott, &progress.content_id)
                .ok()
                .flatten()
                .is_some_and(|existing| existing.completed)
            {
                return false;
            }
        }
    }

    let source = match anime {
        Some(a) => Arc::new(CachedEpisodeSource::with_anime(
            Arc::clone(client),
            Arc::clone(db),
            Arc::clone(a),
        )),
        None => Arc::new(CachedEpisodeSource::new(Arc::clone(client), Arc::clone(db))),
    };
    match save_progress_and_spawn_up_next(
        Arc::clone(db),
        source,
        Arc::clone(up_next_inflight),
        Some(Arc::clone(event_sink)),
        &progress,
    ) {
        Ok(_) => {
            recommender.invalidate_shelves_cache();
            true
        }
        Err(e) => {
            tracing::warn!("failed to persist native player progress: {e}");
            false
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use mirror_core::events::NoopEventSink;
    use tauri_plugin_mirror_player::{
        PlayerAudioSwitchEvent, PlayerClosedEvent, PlayerEndedEvent, PlayerErrorEvent,
        PlayerProgressEvent,
    };

    fn sample_series_ctx() -> PlaybackProgressContext {
        PlaybackProgressContext {
            ott: "nf".into(),
            title_id: "show-1".into(),
            content_id: "ep-1".into(),
            season_id: "s1".into(),
            title: "Dark".into(),
            ep_label: "S1 E1".into(),
            ep_title: "Secrets".into(),
            poster: "https://cdn.example/p.jpg".into(),
            backdrop: "https://cdn.example/b.jpg".into(),
            playback_id: String::new(),
        }
    }

    #[test]
    fn maps_in_progress_event_to_watch_progress_with_ms_and_sec() {
        let ev = PlayerEvent::Progress {
            context: Some(sample_series_ctx()),
            event: PlayerProgressEvent {
                position_ms: 125_500,
                duration_ms: 3_000_000,
                playing: true,
                picture_in_picture: false,
                reason: "periodic".into(),
            },
        };
        let mapped = watch_progress_from_player_event(&ev, 1_700_000_000).expect("mapped row");
        assert_eq!(mapped.ott, "nf");
        assert_eq!(mapped.title_id, "show-1");
        assert_eq!(mapped.content_id, "ep-1");
        assert_eq!(mapped.position_ms, 125_500);
        assert_eq!(mapped.duration_ms, 3_000_000);
        assert!((mapped.position_sec - 125.5).abs() < 1e-6);
        assert!(!mapped.completed);
    }

    #[test]
    fn maps_closed_event_to_watch_progress_and_guards_zero_ms() {
        let closed = PlayerEvent::Closed {
            context: Some(sample_series_ctx()),
            event: PlayerClosedEvent {
                position_ms: 412_000,
                duration_ms: 3_000_000,
            },
        };
        let mapped = watch_progress_from_player_event(&closed, 1_700_000_000).expect("closed row");
        assert_eq!(mapped.position_ms, 412_000);
        assert_eq!(mapped.duration_ms, 3_000_000);
        assert!(!mapped.completed);

        let premature_close = PlayerEvent::Closed {
            context: Some(sample_series_ctx()),
            event: PlayerClosedEvent {
                position_ms: 0,
                duration_ms: 3_000_000,
            },
        };
        assert!(watch_progress_from_player_event(&premature_close, 1_700_000_000).is_none());
    }

    #[test]
    fn ignores_premature_zero_ms_progress_before_seek() {
        let ev = PlayerEvent::Progress {
            context: Some(sample_series_ctx()),
            event: PlayerProgressEvent {
                position_ms: 0,
                duration_ms: 3_000_000,
                playing: false,
                picture_in_picture: false,
                reason: "pause".into(),
            },
        };
        assert!(watch_progress_from_player_event(&ev, 1_700_000_000).is_none());
    }

    #[test]
    fn marks_ended_and_near_end_events_completed() {
        let near_end = PlayerEvent::Progress {
            context: Some(sample_series_ctx()),
            event: PlayerProgressEvent {
                position_ms: 2_980_000,
                duration_ms: 3_000_000,
                playing: true,
                picture_in_picture: false,
                reason: "periodic".into(),
            },
        };
        let row = watch_progress_from_player_event(&near_end, 1_700_000_000).unwrap();
        assert!(row.completed);

        let ended = PlayerEvent::Ended {
            context: Some(sample_series_ctx()),
            event: PlayerEndedEvent {
                position_ms: 2_900_000,
                duration_ms: 3_000_000,
            },
        };
        let end_row = watch_progress_from_player_event(&ended, 1_700_000_000).unwrap();
        assert!(end_row.completed);
        assert_eq!(end_row.position_ms, 3_000_000);
    }

    #[test]
    fn detects_no_token_errors_and_never_maps_error_to_progress() {
        let no_token_code = PlayerEvent::Error {
            context: Some(sample_series_ctx()),
            event: PlayerErrorEvent {
                message: "Unauthorized".into(),
                code: Some("NO_TOKEN".into()),
                status_code: Some(401),
            },
        };
        assert!(is_no_token_player_error(&no_token_code));
        assert!(watch_progress_from_player_event(&no_token_code, 1_700_000_000).is_none());

        let forbidden_status = PlayerEvent::Error {
            context: None,
            event: PlayerErrorEvent {
                message: "HTTP 403".into(),
                code: None,
                status_code: Some(403),
            },
        };
        assert!(is_no_token_player_error(&forbidden_status));

        let network_err = PlayerEvent::Error {
            context: None,
            event: PlayerErrorEvent {
                message: "Timed out".into(),
                code: Some("NETWORK".into()),
                status_code: Some(504),
            },
        };
        assert!(!is_no_token_player_error(&network_err));
    }

    #[test]
    fn builds_open_player_request_with_track_pref_precedence_and_proxied_artwork() {
        let req = PlayNativeRequest {
            ott: "nf".into(),
            title_id: "show-1".into(),
            content_id: "ep-1".into(),
            season_id: "s1".into(),
            title: "Dark".into(),
            ep_label: "S1 E1".into(),
            ep_title: "Secrets".into(),
            poster: "https://cdn.example/p.jpg".into(),
            backdrop: "https://cdn.example/b.jpg".into(),
            start_ms: 5000,
            offline_download_id: None,
            preferred_audio_lang: None,
            preferred_sub_lang: Some("off".into()),
            provider: None,
            exclude_providers: Vec::new(),
            skip_intro_mode: None,
            skip_outro_mode: None,
            preserve_position: false,
            reuse_active_player: false,
        };
        let track_pref = TrackPref {
            ott: "nf".into(),
            title_id: "show-1".into(),
            audio_lang: Some("de".into()),
            sub_lang: Some("en".into()),
            sub_offset_ms: 0,
        };
        let settings = AppSettings {
            default_audio_lang: "hi".into(),
            default_sub_lang: "en".into(),
            ..AppSettings::default()
        };

        let open_req = build_open_player_request(
            &req,
            build_offline_hls_url("http://127.0.0.1:41234/", "dl-1"),
            "ep-1".into(),
            "s1".into(),
            "Secrets".into(),
            125_000,
            "http://127.0.0.1:41234",
            Some(&track_pref),
            &settings,
        );

        assert_eq!(
            open_req.url,
            "http://127.0.0.1:41234/offline/dl-1/master.m3u8"
        );
        assert_eq!(open_req.start_ms, 125_000);
        assert_eq!(open_req.title, "Dark");
        assert_eq!(open_req.subtitle, "S1 E1 — Secrets");
        assert_eq!(open_req.preferred_audio_lang.as_deref(), Some("de"));
        assert_eq!(open_req.preferred_sub_lang.as_deref(), Some("off"));
        assert!(open_req
            .artwork_url
            .as_deref()
            .is_some_and(|u| u.starts_with("http://127.0.0.1:41234/img?u=")));
        assert_eq!(open_req.context.as_ref().unwrap().content_id, "ep-1");
    }

    #[tokio::test]
    async fn persists_progress_and_closed_into_sqlite_via_core_resume_pipeline() {
        let tmp = std::env::temp_dir().join(format!(
            "mirror-ios-rec-test-{}",
            Utc::now().timestamp_nanos_opt().unwrap_or(1)
        ));
        std::fs::create_dir_all(&tmp).unwrap();
        let db = Arc::new(AppDb::open(&tmp.join("netmirror.db")).unwrap());
        let client = Arc::new(NetMirrorClient::new());
        let recommender = Arc::new(Recommender::new(Arc::clone(&client), Arc::clone(&db), &tmp));
        let inflight = Arc::new(Mutex::new(HashSet::new()));
        let sink: Arc<dyn EventSink> = Arc::new(NoopEventSink);

        let ev = PlayerEvent::Progress {
            context: Some(sample_series_ctx()),
            event: PlayerProgressEvent {
                position_ms: 90_000,
                duration_ms: 1_800_000,
                playing: true,
                picture_in_picture: false,
                reason: "periodic".into(),
            },
        };
        persist_native_player_event(&db, &client, &recommender, &inflight, &sink, &ev);

        let saved = db.get_progress("nf", "ep-1").unwrap().expect("saved row");
        assert_eq!(saved.position_ms, 90_000);
        assert_eq!(saved.duration_ms, 1_800_000);
        assert!(!saved.completed);

        let closed = PlayerEvent::Closed {
            context: Some(sample_series_ctx()),
            event: PlayerClosedEvent {
                position_ms: 240_000,
                duration_ms: 1_800_000,
            },
        };
        persist_native_player_event(&db, &client, &recommender, &inflight, &sink, &closed);

        let after_close = db.get_progress("nf", "ep-1").unwrap().expect("closed row");
        assert_eq!(after_close.position_ms, 240_000);
        assert!(!after_close.completed);

        let ended = PlayerEvent::Ended {
            context: Some(sample_series_ctx()),
            event: PlayerEndedEvent {
                position_ms: 1_795_000,
                duration_ms: 1_800_000,
            },
        };
        persist_native_player_event(&db, &client, &recommender, &inflight, &sink, &ended);

        let after_end = db.get_progress("nf", "ep-1").unwrap().expect("ended row");
        assert!(after_end.completed);
        assert_eq!(after_end.position_ms, 1_800_000);

        // Subsequent Closed with duration_ms == 0 (e.g. AVPlayer teardown after end) must not
        // overwrite the completed state or wipe Up Next metadata.
        let closed_zero_dur = PlayerEvent::Closed {
            context: Some(sample_series_ctx()),
            event: PlayerClosedEvent {
                position_ms: 1_800_000,
                duration_ms: 0,
            },
        };
        assert!(!persist_native_player_event(
            &db,
            &client,
            &recommender,
            &inflight,
            &sink,
            &closed_zero_dur,
        ));
        let after_zero_dur_close = db.get_progress("nf", "ep-1").unwrap().expect("still completed");
        assert!(after_zero_dur_close.completed);
        assert_eq!(after_zero_dur_close.position_ms, 1_800_000);
        assert_eq!(after_zero_dur_close.duration_ms, 1_800_000);

        let closed_zero_both = PlayerEvent::Closed {
            context: Some(sample_series_ctx()),
            event: PlayerClosedEvent {
                position_ms: 0,
                duration_ms: 0,
            },
        };
        assert!(!persist_native_player_event(
            &db,
            &client,
            &recommender,
            &inflight,
            &sink,
            &closed_zero_both,
        ));
        let after_zero_both_close = db.get_progress("nf", "ep-1").unwrap().expect("still completed");
        assert!(after_zero_both_close.completed);

        let _ = std::fs::remove_dir_all(&tmp);
    }

    #[test]
    fn builds_anime_open_player_request_with_skip_modes_and_manual_precedence() {
        let req = PlayNativeRequest {
            ott: "anime".into(),
            title_id: "1".into(),
            content_id: "1:sub:1".into(),
            season_id: "1:sub".into(),
            title: "Cowboy Bebop".into(),
            ep_label: "S1 E1".into(),
            ep_title: "Asteroid Blues".into(),
            poster: "https://s4.anilist.co/file/anilistcdn/media/anime/cover/large/1.jpg".into(),
            backdrop: String::new(),
            start_ms: 0,
            offline_download_id: None,
            preferred_audio_lang: None,
            preferred_sub_lang: None,
            provider: None,
            exclude_providers: Vec::new(),
            skip_intro_mode: Some("auto".into()),
            skip_outro_mode: None,
            preserve_position: true,
            reuse_active_player: true,
        };
        let settings = AppSettings {
            anime_skip_intro: "manual".into(),
            anime_skip_outro: "manual".into(),
            ..AppSettings::default()
        };
        let manual = SkipRange {
            ott: "anime".into(),
            title_id: "1".into(),
            intro_start: 10.0,
            intro_end: 95.0,
        };
        let inline = AnimeSkipRanges {
            intro: Some(mirror_core::anime::SkipSegment {
                start_ms: 5_000,
                end_ms: 90_000,
                source: "provider".into(),
            }),
            outro: Some(mirror_core::anime::SkipSegment {
                start_ms: 1_320_000,
                end_ms: 1_410_000,
                source: "provider".into(),
            }),
        };

        let open_req = build_open_player_request_with_skips(
            &req,
            "http://127.0.0.1:41234/hls/s1/master.m3u8".into(),
            "1:sub:1".into(),
            "1:sub".into(),
            "Asteroid Blues".into(),
            0,
            "http://127.0.0.1:41234",
            None,
            &settings,
            Some(&manual),
            Some(&inline),
        );

        assert_eq!(open_req.skip_intro_mode.as_deref(), Some("auto"));
        assert_eq!(open_req.skip_outro_mode.as_deref(), Some("manual"));
        assert_eq!(open_req.anime_audio_edition.as_deref(), Some("sub"));
        assert!(open_req.reuse_active_player);
        let ranges = open_req.skip_ranges.expect("skip ranges present");
        let intro = ranges.intro.expect("manual intro wins");
        assert_eq!(intro.start_ms, 10_000);
        assert_eq!(intro.end_ms, 95_000);
        assert_eq!(intro.source.as_deref(), Some("manual"));
        let outro = ranges.outro.expect("inline outro preserved");
        assert_eq!(outro.start_ms, 1_320_000);
        assert_eq!(outro.end_ms, 1_410_000);

        // Anime 401/403 must never be treated as a NetMirror NO_TOKEN error.
        let anime_err = PlayerEvent::Error {
            context: open_req.context.clone(),
            event: PlayerErrorEvent {
                message: "HTTP 403".into(),
                code: Some("NO_TOKEN".into()),
                status_code: Some(403),
            },
        };
        assert!(!is_no_token_player_error(&anime_err));

        // Ready-duration notification carries durationMs for skip enrichment without saving DB progress.
        let ready_ev = PlayerEvent::Progress {
            context: open_req.context,
            event: PlayerProgressEvent {
                position_ms: 120_000,
                duration_ms: 1_440_000,
                playing: true,
                picture_in_picture: false,
                reason: "ready".into(),
            },
        };
        assert!(watch_progress_from_player_event(&ready_ev, 1_700_000_000).is_none());

        assert_eq!(
            extract_anime_audio_edition("anime", "21:dub:1011", "21:sub").as_deref(),
            Some("dub")
        );
        assert_eq!(
            extract_anime_audio_edition("anime", "invalid", "21:sub").as_deref(),
            Some("sub")
        );
        assert_eq!(extract_anime_audio_edition("nf", "21:dub:1011", "21:dub"), None);

        let audio_switch_ev = PlayerEvent::AudioSwitch {
            context: Some(PlaybackProgressContext {
                ott: "anime".into(),
                title_id: "21".into(),
                content_id: "21:sub:1011".into(),
                season_id: "21:sub".into(),
                title: "One Piece".into(),
                ep_label: "S1 E1011".into(),
                ep_title: "It's Not Okay!".into(),
                poster: String::new(),
                backdrop: String::new(),
                playback_id: String::new(),
            }),
            event: PlayerAudioSwitchEvent {
                audio_edition: "dub".into(),
                position_ms: 522_000,
                duration_ms: 1_440_000,
            },
        };
        assert!(!is_no_token_player_error(&audio_switch_ev));
        assert!(watch_progress_from_player_event(&audio_switch_ev, 1_700_000_000).is_none());
    }

    #[test]
    fn direct_mp4_native_subtitles_reuses_proxied_vtt_and_leaves_hls_unchanged() {
        let tracks = vec![
            ExternalSubtitleTrack {
                url: "http://127.0.0.1:41234/hls/sess-1/sub.vtt?u=ZW4".into(),
                direct_url: "https://cdn.example/en.srt".into(),
                label: "English".into(),
                language: "en".into(),
                mime_type: "text/vtt".into(),
                default: true,
            },
            ExternalSubtitleTrack {
                url: "http://127.0.0.1:41234/hls/sess-1/sub.vtt?u=ZXM".into(),
                direct_url: "https://cdn.example/es.ass".into(),
                label: "Spanish".into(),
                language: "es".into(),
                mime_type: String::new(),
                default: false,
            },
            ExternalSubtitleTrack {
                url: "   ".into(),
                direct_url: String::new(),
                label: "Empty".into(),
                language: "und".into(),
                mime_type: "text/vtt".into(),
                default: false,
            },
        ];

        let mp4_subs = direct_mp4_native_subtitles(
            Some("video/mp4"),
            "http://127.0.0.1:41234/media/sess-1",
            &tracks,
        );
        assert_eq!(mp4_subs.len(), 2);
        assert_eq!(
            mp4_subs[0].url,
            "http://127.0.0.1:41234/hls/sess-1/sub.vtt?u=ZW4"
        );
        assert_eq!(mp4_subs[0].label, "English");
        assert_eq!(mp4_subs[0].language, "en");
        assert_eq!(mp4_subs[0].mime_type.as_deref(), Some("text/vtt"));
        assert!(mp4_subs[0].default);
        assert_eq!(mp4_subs[1].mime_type.as_deref(), Some("text/vtt"));
        assert!(!mp4_subs[1].default);

        // URL-based detection also works when mime_type is absent.
        let mp4_from_url = direct_mp4_native_subtitles(
            None,
            "http://127.0.0.1:41234/media/sess-1",
            &tracks,
        );
        assert_eq!(mp4_from_url.len(), 2);

        // HLS path must not receive sidecar native subtitles (handled by HLS master injection).
        assert!(direct_mp4_native_subtitles(
            Some("application/x-mpegURL"),
            "http://127.0.0.1:41234/hls/sess-1/master.m3u8",
            &tracks,
        )
        .is_empty());
        assert!(direct_mp4_native_subtitles(
            None,
            "http://127.0.0.1:41234/hls/sess-1/master.m3u8",
            &tracks,
        )
        .is_empty());
    }

    #[test]
    fn resolves_offline_hls_and_mp4_playback_sources() {
        let base_rec = |file_path: &str, subs: Vec<mirror_core::db::DownloadedSubtitleTrack>| {
            DownloadRecord {
                id: "dl-anime".into(),
                ott: "anime".into(),
                title_id: "21".into(),
                content_id: "21:sub:1".into(),
                title: "One Piece".into(),
                ep_label: "S1 E1".into(),
                poster: String::new(),
                quality: "best".into(),
                audio_lang: "sub".into(),
                status: "completed".into(),
                progress: 100.0,
                bytes_written: 1024,
                file_path: file_path.into(),
                file_exists: true,
                error: String::new(),
                created_at: 1,
                updated_at: 1,
                audio_tracks: Vec::new(),
                subtitle_tracks: subs,
    ..Default::default()
}
        };

        let sub = mirror_core::db::DownloadedSubtitleTrack {
            id: "sub_en".into(),
            lang: "en".into(),
            name: "English".into(),
            is_default: true,
            forced: false,
            file_path: "sub_en.vtt".into(),
        };

        let (hls_url, hls_subs) = resolve_offline_playback_source(
            "http://127.0.0.1:41234/",
            &base_rec("/Documents/Downloads/One Piece/master.m3u8", vec![sub.clone()]),
        );
        assert_eq!(hls_url, "http://127.0.0.1:41234/offline/dl-anime/master.m3u8");
        assert!(hls_subs.is_empty());

        let (mp4_url, mp4_subs) = resolve_offline_playback_source(
            "http://127.0.0.1:41234/",
            &base_rec("/Documents/Downloads/One Piece.mp4", vec![sub]),
        );
        assert_eq!(mp4_url, "http://127.0.0.1:41234/offline/dl-anime");
        assert_eq!(mp4_subs.len(), 1);
        assert_eq!(
            mp4_subs[0].url,
            "http://127.0.0.1:41234/offline/dl-anime/sub/sub_en.vtt"
        );
        assert_eq!(mp4_subs[0].label, "English");
        assert_eq!(mp4_subs[0].mime_type.as_deref(), Some("text/vtt"));
        assert!(mp4_subs[0].default);
    }
}
