use std::collections::HashSet;
use std::sync::{Arc, Mutex};

use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use base64::Engine;
use chrono::Utc;
use mirror_core::db::{AppDb, AppSettings, TrackPref, WatchProgress};
use mirror_core::events::EventSink;
use mirror_core::netmirror::NetMirrorClient;
use mirror_core::recommend::Recommender;
use mirror_core::resume::{save_progress_and_spawn_up_next, CachedEpisodeSource};
use mirror_core::tracks::is_completed_ms;
use serde::{Deserialize, Serialize};
use tauri_plugin_mirror_player::{OpenPlayerRequest, PlaybackProgressContext, PlayerEvent};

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
}

/// Returns the local proxy master playlist URL for a no-remux offline HLS download.
pub fn build_offline_hls_url(proxy_base_url: &str, download_id: &str) -> String {
    let base = proxy_base_url.trim_end_matches('/');
    format!("{base}/offline/{download_id}/master.m3u8")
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

    OpenPlayerRequest {
        url: stream_url,
        start_ms: resolved_start_ms.max(0),
        title: req.title.clone(),
        subtitle: format_native_subtitle(&req.ep_label, &resolved_ep_title),
        artwork_url,
        preferred_audio_lang: audio_lang,
        preferred_sub_lang: sub_lang,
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
        }),
    }
}

/// Returns true when a native player error indicates an expired or missing NetMirror token
/// (`code == "NO_TOKEN"` or HTTP `401` / `403`), signalling that AVPlayer should close and
/// prompt OTP verification.
pub fn is_no_token_player_error(event: &PlayerEvent) -> bool {
    match event {
        PlayerEvent::Error { event: ev, .. } => {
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
        } => map_native_progress(ctx, ev.position_ms, ev.duration_ms, false, now_sec),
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

    let source = Arc::new(CachedEpisodeSource::new(Arc::clone(client), Arc::clone(db)));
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
        PlayerClosedEvent, PlayerEndedEvent, PlayerErrorEvent, PlayerProgressEvent,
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
}
