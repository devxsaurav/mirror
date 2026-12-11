use std::collections::HashSet;
use std::sync::{Arc, Mutex};

use chrono::Utc;
use mirror_core::db::{AppDb, WatchProgress};
use mirror_core::events::EventSink;
use mirror_core::netmirror::NetMirrorClient;
use mirror_core::recommend::Recommender;
use mirror_core::resume::{save_progress_and_spawn_up_next, CachedEpisodeSource};
use mirror_core::tracks::is_completed_ms;
use tauri_plugin_mirror_player::{PlaybackProgressContext, PlayerEvent};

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

/// Maps any `PlayerEvent` that carries playback progress (`Progress` or `Ended`) to a
/// `WatchProgress` record ready for `save_progress_and_spawn_up_next`.
pub fn watch_progress_from_player_event(event: &PlayerEvent, now_sec: i64) -> Option<WatchProgress> {
    match event {
        PlayerEvent::Progress {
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
/// matching desktop's `save_progress` command semantics.
pub fn persist_native_player_event(
    db: &Arc<AppDb>,
    client: &Arc<NetMirrorClient>,
    recommender: &Arc<Recommender>,
    up_next_inflight: &Arc<Mutex<HashSet<String>>>,
    event_sink: &Arc<dyn EventSink>,
    event: &PlayerEvent,
) {
    let Some(progress) = watch_progress_from_player_event(event, Utc::now().timestamp()) else {
        return;
    };

    let source = Arc::new(CachedEpisodeSource::new(
        Arc::clone(client),
        Arc::clone(db),
    ));
    match save_progress_and_spawn_up_next(
        Arc::clone(db),
        source,
        Arc::clone(up_next_inflight),
        Some(Arc::clone(event_sink)),
        &progress,
    ) {
        Ok(_) => recommender.invalidate_shelves_cache(),
        Err(e) => tracing::warn!("failed to persist native player progress: {e}"),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use mirror_core::events::NoopEventSink;
    use tauri_plugin_mirror_player::{PlayerEndedEvent, PlayerProgressEvent};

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

    #[tokio::test]
    async fn persists_progress_into_sqlite_via_core_resume_pipeline() {
        let db = Arc::new(AppDb::open_in_memory().unwrap());
        let client = Arc::new(NetMirrorClient::new());
        let tmp = std::env::temp_dir().join(format!(
            "mirror-ios-rec-test-{}",
            Utc::now().timestamp_nanos_opt().unwrap_or(1)
        ));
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

        let _ = std::fs::remove_dir_all(&tmp);
    }
}
