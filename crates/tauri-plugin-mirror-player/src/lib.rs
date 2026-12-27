use std::sync::{Arc, Mutex};

use tauri::{
    plugin::{Builder, TauriPlugin},
    AppHandle, Emitter, Manager, Runtime,
};

pub use error::{Error, Result};
pub use models::*;

#[cfg(desktop)]
mod desktop;
#[cfg(mobile)]
mod mobile;

mod commands;
mod error;
mod models;

#[cfg(desktop)]
pub use desktop::MirrorPlayer;
#[cfg(mobile)]
pub use mobile::MirrorPlayer;

pub type PlayerEventHandler = Arc<dyn Fn(&PlayerEvent) + Send + Sync + 'static>;
pub type ForegroundHandler = Arc<dyn Fn() + Send + Sync + 'static>;

pub(crate) fn validate_open_external_url_request(req: &OpenExternalUrlRequest) -> Result<()> {
    let trimmed = req.url.trim();
    if trimmed.is_empty() {
        return Err(Error::InvalidRequest(
            "external URL must not be empty".into(),
        ));
    }
    let lower = trimmed.to_ascii_lowercase();
    let allowed = lower.starts_with("https://")
        || lower.starts_with("sidestore://")
        || lower.starts_with("altstore://");
    if !allowed {
        return Err(Error::InvalidRequest(
            "only https://, sidestore://, and altstore:// URLs are allowed".into(),
        ));
    }
    Ok(())
}

/// Extensions to [`tauri::App`], [`tauri::AppHandle`], and [`tauri::Window`] to access the
/// native Mirror player APIs.
pub trait MirrorPlayerExt<R: Runtime> {
    fn mirror_player(&self) -> &MirrorPlayer<R>;
}

impl<R: Runtime, T: Manager<R>> MirrorPlayerExt<R> for T {
    fn mirror_player(&self) -> &MirrorPlayer<R> {
        self.state::<MirrorPlayer<R>>().inner()
    }
}

/// Initializes the `mirror-player` Tauri plugin.
pub fn init<R: Runtime>() -> TauriPlugin<R> {
    Builder::new("mirror-player")
        .invoke_handler(tauri::generate_handler![commands::open, commands::close])
        .setup(|app, api| {
            #[cfg(mobile)]
            let player = mobile::init(app, api)?;
            #[cfg(desktop)]
            let player = desktop::init(app, api)?;
            app.manage(player);
            Ok(())
        })
        .build()
}

#[cfg_attr(not(any(target_os = "ios", test)), allow(dead_code))]
pub(crate) fn parse_native_event_with_context(
    event_name: &str,
    raw_json: &str,
    active_context: &Arc<Mutex<Option<PlaybackProgressContext>>>,
) -> Option<PlayerEvent> {
    let ctx = active_context.lock().ok().and_then(|g| g.clone());
    match PlayerEvent::from_native_json(event_name, raw_json, ctx) {
        Ok(event) => Some(event),
        Err(err) => {
            tracing::warn!(
                "tauri-plugin-mirror-player: failed to parse `{event_name}` event: {err}"
            );
            None
        }
    }
}

pub(crate) fn dispatch_event_in_order<F>(
    handler_slot: &Arc<Mutex<Option<PlayerEventHandler>>>,
    active_context: &Arc<Mutex<Option<PlaybackProgressContext>>>,
    event: PlayerEvent,
    emit: F,
) where
    F: FnOnce(&PlayerEvent),
{
    if let PlayerEvent::Closed { ref context, .. } = event {
        if let Ok(mut guard) = active_context.lock() {
            if context.is_none() || guard.as_ref() == context.as_ref() {
                *guard = None;
            }
        }
    }

    let handler = handler_slot.lock().ok().and_then(|g| g.clone());
    if let Some(cb) = handler {
        cb(&event);
    }

    emit(&event);
}

pub(crate) fn emit_and_notify<R: Runtime>(
    app: &AppHandle<R>,
    handler_slot: &Arc<Mutex<Option<PlayerEventHandler>>>,
    active_context: &Arc<Mutex<Option<PlaybackProgressContext>>>,
    event: PlayerEvent,
) {
    dispatch_event_in_order(handler_slot, active_context, event, |ev| match ev {
        PlayerEvent::Progress { event: payload, .. } => {
            let _ = app.emit(EVENT_PLAYER_PROGRESS, payload);
        }
        PlayerEvent::Ended { event: payload, .. } => {
            let _ = app.emit(EVENT_PLAYER_ENDED, payload);
        }
        PlayerEvent::Error { event: payload, .. } => {
            let _ = app.emit(EVENT_PLAYER_ERROR, payload);
        }
        PlayerEvent::Closed { event: payload, .. } => {
            let _ = app.emit(EVENT_PLAYER_CLOSED, payload);
        }
        PlayerEvent::AudioSwitch { event: payload, .. } => {
            let _ = app.emit(EVENT_PLAYER_AUDIO_SWITCH, payload);
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample_context() -> PlaybackProgressContext {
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
    fn open_player_request_and_context_round_trip_camel_case_json() {
        let req = OpenPlayerRequest {
            url: "http://127.0.0.1:12345/hls/abc/master.m3u8".into(),
            start_ms: 42_500,
            title: "Dark".into(),
            subtitle: "S1 E1 — Secrets".into(),
            artwork_url: Some("http://127.0.0.1:12345/img?u=abc".into()),
            preferred_audio_lang: Some("de".into()),
            preferred_sub_lang: Some("en".into()),
            skip_intro_mode: Some("manual".into()),
            skip_outro_mode: Some("auto".into()),
            skip_ranges: Some(NativeSkipRanges {
                intro: Some(NativeSkipSegment {
                    start_ms: 5_000,
                    end_ms: 95_000,
                    source: Some("aniskip".into()),
                }),
                outro: None,
            }),
            subtitles: vec![NativeSubtitleTrack {
                url: "http://127.0.0.1:12345/hls/abc/sub.vtt?u=ZW4".into(),
                label: "English".into(),
                language: "en".into(),
                mime_type: Some("text/vtt".into()),
                default: true,
            }],
            lower_quality_urls: Vec::new(),
            anime_audio_edition: Some("dub".into()),
            reuse_active_player: true,
            context: Some(sample_context()),
        };

        let value = serde_json::to_value(&req).unwrap();
        assert_eq!(value["startMs"], 42_500);
        assert_eq!(value["artworkUrl"], "http://127.0.0.1:12345/img?u=abc");
        assert_eq!(value["preferredAudioLang"], "de");
        assert_eq!(value["preferredSubLang"], "en");
        assert_eq!(value["animeAudioEdition"], "dub");
        assert_eq!(value["reuseActivePlayer"], true);
        assert_eq!(value["subtitles"][0]["label"], "English");
        assert_eq!(value["subtitles"][0]["default"], true);
        assert_eq!(value["context"]["titleId"], "show-1");
        assert_eq!(value["context"]["contentId"], "ep-1");
        assert_eq!(value["context"]["seasonId"], "s1");
        assert_eq!(value["context"]["epLabel"], "S1 E1");
        assert_eq!(value["context"]["epTitle"], "Secrets");

        let round_tripped: OpenPlayerRequest = serde_json::from_value(value).unwrap();
        assert_eq!(round_tripped, req);
    }

    #[test]
    fn open_player_request_deserializes_minimal_payload_with_defaults() {
        let raw = r#"{"url":"http://127.0.0.1:9999/master.m3u8","title":"Movie"}"#;
        let parsed: OpenPlayerRequest = serde_json::from_str(raw).unwrap();
        assert_eq!(parsed.url, "http://127.0.0.1:9999/master.m3u8");
        assert_eq!(parsed.start_ms, 0);
        assert_eq!(parsed.title, "Movie");
        assert_eq!(parsed.subtitle, "");
        assert_eq!(parsed.artwork_url, None);
        assert_eq!(parsed.preferred_audio_lang, None);
        assert_eq!(parsed.preferred_sub_lang, None);
        assert_eq!(parsed.skip_intro_mode, None);
        assert_eq!(parsed.skip_outro_mode, None);
        assert_eq!(parsed.skip_ranges, None);
        assert!(parsed.subtitles.is_empty());
        assert_eq!(parsed.anime_audio_edition, None);
        assert!(!parsed.reuse_active_player);
        assert_eq!(parsed.context, None);

        let with_null_subs: OpenPlayerRequest = serde_json::from_str(
            r#"{"url":"http://127.0.0.1:9999/media/s1","title":"Anime","subtitles":null}"#,
        )
        .unwrap();
        assert!(with_null_subs.subtitles.is_empty());
    }

    #[test]
    fn native_open_args_clamps_negative_start_trims_and_omits_blank_optionals() {
        let req = OpenPlayerRequest {
            url: "  http://127.0.0.1:12345/hls/abc/master.m3u8  ".into(),
            start_ms: -500,
            title: "Dark".into(),
            subtitle: "S1 · E1 — Secrets".into(),
            artwork_url: Some("   ".into()),
            preferred_audio_lang: Some(" hi ".into()),
            preferred_sub_lang: Some("".into()),
            skip_intro_mode: Some(" auto ".into()),
            skip_outro_mode: Some("   ".into()),
            skip_ranges: Some(NativeSkipRanges {
                intro: Some(NativeSkipSegment {
                    start_ms: 10_000,
                    end_ms: 95_000,
                    source: Some("provider".into()),
                }),
                outro: Some(NativeSkipSegment {
                    start_ms: 50_000,
                    end_ms: 50_200,
                    source: None,
                }),
            }),
            subtitles: Vec::new(),
            lower_quality_urls: Vec::new(),
            anime_audio_edition: Some(" DUB ".into()),
            reuse_active_player: false,
            context: Some(sample_context()),
        };
        let native = NativeOpenArgs::from(&req);
        assert_eq!(native.url, "http://127.0.0.1:12345/hls/abc/master.m3u8");
        assert_eq!(native.start_ms, 0);
        assert_eq!(native.artwork_url, None);
        assert_eq!(native.preferred_audio_lang.as_deref(), Some("hi"));
        assert_eq!(native.preferred_sub_lang, None);
        assert_eq!(native.ott.as_deref(), Some("nf"));
        assert_eq!(native.anime_audio_edition.as_deref(), Some("dub"));
        assert!(!native.reuse_active_player);
        assert_eq!(native.skip_intro_mode.as_deref(), Some("auto"));
        assert_eq!(native.skip_outro_mode, None);
        assert_eq!(
            native.skip_ranges.as_ref().and_then(|r| r.intro.as_ref()).map(|s| (s.start_ms, s.end_ms)),
            Some((10_000, 95_000))
        );
        assert_eq!(native.skip_ranges.as_ref().and_then(|r| r.outro.as_ref()), None);

        let json = serde_json::to_value(&native).unwrap();
        let obj = json.as_object().unwrap();
        assert_eq!(obj.get("startMs").and_then(|v| v.as_i64()), Some(0));
        assert_eq!(
            obj.get("preferredAudioLang").and_then(|v| v.as_str()),
            Some("hi")
        );
        assert_eq!(obj.get("ott").and_then(|v| v.as_str()), Some("nf"));
        assert_eq!(
            obj.get("animeAudioEdition").and_then(|v| v.as_str()),
            Some("dub")
        );
        assert!(!obj.contains_key("reuseActivePlayer"));
        assert_eq!(obj.get("skipIntroMode").and_then(|v| v.as_str()), Some("auto"));
        assert!(!obj.contains_key("artworkUrl"));
        assert!(!obj.contains_key("preferredSubLang"));
        assert!(!obj.contains_key("skipOutroMode"));
        assert!(!obj.contains_key("subtitles"));
        assert!(!obj.contains_key("context"));
    }

    #[test]
    fn native_open_args_normalizes_and_deduplicates_external_subtitles() {
        let req = OpenPlayerRequest {
            url: "http://127.0.0.1:12345/media/sess-mp4".into(),
            start_ms: 0,
            title: "Cowboy Bebop".into(),
            subtitle: "S1 E1".into(),
            artwork_url: None,
            preferred_audio_lang: None,
            preferred_sub_lang: Some("en".into()),
            skip_intro_mode: None,
            skip_outro_mode: None,
            skip_ranges: None,
            subtitles: vec![
                NativeSubtitleTrack {
                    url: "   ".into(),
                    label: "Blank".into(),
                    language: "en".into(),
                    mime_type: None,
                    default: false,
                },
                NativeSubtitleTrack {
                    url: " http://127.0.0.1:12345/hls/sess-mp4/sub.vtt?u=en ".into(),
                    label: " English ".into(),
                    language: " en ".into(),
                    mime_type: Some(" text/vtt ".into()),
                    default: true,
                },
                NativeSubtitleTrack {
                    url: "http://127.0.0.1:12345/hls/sess-mp4/sub.vtt?u=en".into(),
                    label: "Duplicate English".into(),
                    language: "en".into(),
                    mime_type: Some("text/vtt".into()),
                    default: false,
                },
                NativeSubtitleTrack {
                    url: "http://127.0.0.1:12345/hls/sess-mp4/sub.vtt?u=es".into(),
                    label: "Spanish".into(),
                    language: "es".into(),
                    mime_type: Some("   ".into()),
                    default: false,
                },
            ],
            lower_quality_urls: Vec::new(),
            anime_audio_edition: Some("sub".into()),
            reuse_active_player: false,
            context: None,
        };

        let native = NativeOpenArgs::from(&req);
        assert_eq!(native.subtitles.len(), 2);
        assert_eq!(
            native.subtitles[0],
            NativeSubtitleTrack {
                url: "http://127.0.0.1:12345/hls/sess-mp4/sub.vtt?u=en".into(),
                label: "English".into(),
                language: "en".into(),
                mime_type: Some("text/vtt".into()),
                default: true,
            }
        );
        assert_eq!(native.subtitles[1].label, "Spanish");
        assert_eq!(native.subtitles[1].mime_type, None);

        let json = serde_json::to_value(&native).unwrap();
        assert_eq!(json["subtitles"].as_array().unwrap().len(), 2);
    }

    #[test]
    fn event_payloads_round_trip_camel_case_json_and_support_minimal_shapes() {
        let progress_json =
            r#"{"positionMs":125000,"durationMs":3000000,"playing":true,"reason":"periodic"}"#;
        let parsed: PlayerProgressEvent = serde_json::from_str(progress_json).unwrap();
        assert_eq!(parsed.position_ms, 125_000);
        assert_eq!(parsed.duration_ms, 3_000_000);
        assert!(parsed.playing);
        assert_eq!(parsed.reason, "periodic");

        let minimal_progress: PlayerProgressEvent =
            serde_json::from_str(r#"{"positionMs":1000,"durationMs":2000}"#).unwrap();
        assert_eq!(minimal_progress.position_ms, 1_000);
        assert_eq!(minimal_progress.duration_ms, 2_000);
        assert!(!minimal_progress.playing);
        assert_eq!(minimal_progress.reason, "");

        let empty_ended: PlayerEndedEvent = serde_json::from_str("{}").unwrap();
        assert_eq!(empty_ended.position_ms, 0);
        assert_eq!(empty_ended.duration_ms, 0);

        let err_401: PlayerErrorEvent =
            serde_json::from_str(r#"{"message":"HTTP 401","code":"NO_TOKEN","statusCode":401}"#)
                .unwrap();
        assert_eq!(err_401.code.as_deref(), Some("NO_TOKEN"));
        assert_eq!(err_401.status_code, Some(401));

        let err_403: PlayerErrorEvent =
            serde_json::from_str(r#"{"message":"HTTP 403","code":"NO_TOKEN","statusCode":403}"#)
                .unwrap();
        assert_eq!(err_403.code.as_deref(), Some("NO_TOKEN"));
        assert_eq!(err_403.status_code, Some(403));

        let minimal_err: PlayerErrorEvent =
            serde_json::from_str(r#"{"message":"Network error"}"#).unwrap();
        assert_eq!(minimal_err.message, "Network error");
        assert_eq!(minimal_err.code, None);
        assert_eq!(minimal_err.status_code, None);

        let closed: PlayerClosedEvent =
            serde_json::from_str(r#"{"positionMs":64000,"durationMs":120000}"#).unwrap();
        assert_eq!(closed.position_ms, 64_000);
        assert_eq!(closed.duration_ms, 120_000);
    }

    #[test]
    fn parse_native_event_with_context_handles_all_event_types_and_invalid_inputs() {
        let ctx = sample_context();
        let slot = Arc::new(Mutex::new(Some(ctx.clone())));

        let prog = parse_native_event_with_context(
            "progress",
            r#"{"positionMs":15000,"durationMs":60000,"playing":false,"reason":"background"}"#,
            &slot,
        )
        .unwrap();
        assert_eq!(
            prog,
            PlayerEvent::Progress {
                context: Some(ctx.clone()),
                event: PlayerProgressEvent {
                    position_ms: 15_000,
                    duration_ms: 60_000,
                    playing: false,
                    picture_in_picture: false,
                    reason: "background".into(),
                },
            }
        );

        let ended = parse_native_event_with_context(
            "ended",
            r#"{"positionMs":60000,"durationMs":60000}"#,
            &slot,
        )
        .unwrap();
        assert_eq!(
            ended,
            PlayerEvent::Ended {
                context: Some(ctx.clone()),
                event: PlayerEndedEvent {
                    position_ms: 60_000,
                    duration_ms: 60_000,
                },
            }
        );

        let err = parse_native_event_with_context(
            "error",
            r#"{"message":"Expired","code":"NO_TOKEN","statusCode":403}"#,
            &slot,
        )
        .unwrap();
        assert_eq!(
            err,
            PlayerEvent::Error {
                context: Some(ctx.clone()),
                event: PlayerErrorEvent {
                    message: "Expired".into(),
                    code: Some("NO_TOKEN".into()),
                    status_code: Some(403),
                },
            }
        );

        let closed = parse_native_event_with_context(
            "closed",
            r#"{"positionMs":15000,"durationMs":60000}"#,
            &slot,
        )
        .unwrap();
        assert_eq!(
            closed,
            PlayerEvent::Closed {
                context: Some(ctx.clone()),
                event: PlayerClosedEvent {
                    position_ms: 15_000,
                    duration_ms: 60_000,
                },
            }
        );

        let audio_switch = parse_native_event_with_context(
            "audioSwitch",
            r#"{"audioEdition":"dub","positionMs":312000,"durationMs":1440000}"#,
            &slot,
        )
        .unwrap();
        assert_eq!(
            audio_switch,
            PlayerEvent::AudioSwitch {
                context: Some(ctx),
                event: PlayerAudioSwitchEvent {
                    audio_edition: "dub".into(),
                    position_ms: 312_000,
                    duration_ms: 1_440_000,
                },
            }
        );

        assert!(parse_native_event_with_context("progress", "{not-json", &slot).is_none());
        assert!(parse_native_event_with_context("unknown", "{}", &slot).is_none());
    }

    #[test]
    fn error_serializes_as_message_string() {
        assert_eq!(
            serde_json::to_string(&Error::Unsupported).unwrap(),
            r#""native AVPlayer plugin is only supported on iOS""#
        );
        assert_eq!(
            serde_json::to_string(&Error::InvalidRequest("bad url".into())).unwrap(),
            r#""bad url""#
        );
    }

    #[test]
    fn dispatch_event_in_order_runs_handler_before_emit_and_protects_newer_context() {
        let ctx_a = sample_context();
        let mut ctx_b = sample_context();
        ctx_b.content_id = "ep-2".into();

        let active_context = Arc::new(Mutex::new(Some(ctx_a.clone())));
        let log: Arc<Mutex<Vec<&'static str>>> = Arc::new(Mutex::new(Vec::new()));
        let log_for_handler = Arc::clone(&log);

        let handler_slot: Arc<Mutex<Option<PlayerEventHandler>>> = Arc::new(Mutex::new(Some(
            Arc::new(move |_ev| {
                log_for_handler.lock().unwrap().push("handler");
            }),
        )));

        let closed_a = PlayerEvent::Closed {
            context: Some(ctx_a.clone()),
            event: PlayerClosedEvent {
                position_ms: 45_000,
                duration_ms: 120_000,
            },
        };
        dispatch_event_in_order(&handler_slot, &active_context, closed_a, |_ev| {
            log.lock().unwrap().push("emit");
        });

        assert_eq!(*log.lock().unwrap(), vec!["handler", "emit"]);
        assert_eq!(*active_context.lock().unwrap(), None);

        // Stale Closed(A) must not clear newly opened session B.
        *active_context.lock().unwrap() = Some(ctx_b.clone());
        let stale_closed_a = PlayerEvent::Closed {
            context: Some(ctx_a),
            event: PlayerClosedEvent {
                position_ms: 45_000,
                duration_ms: 120_000,
            },
        };
        dispatch_event_in_order(&handler_slot, &active_context, stale_closed_a, |_ev| {});
        assert_eq!(*active_context.lock().unwrap(), Some(ctx_b));
    }

    #[tokio::test]
    async fn unbounded_channel_pipeline_runs_handler_inside_tokio_in_fifo_order() {
        let (tx, mut rx) = tokio::sync::mpsc::unbounded_channel::<PlayerEvent>();
        let active_context = Arc::new(Mutex::new(Some(sample_context())));
        let order: Arc<Mutex<Vec<String>>> = Arc::new(Mutex::new(Vec::new()));
        let order_for_handler = Arc::clone(&order);

        let handler_slot: Arc<Mutex<Option<PlayerEventHandler>>> = Arc::new(Mutex::new(Some(
            Arc::new(move |ev| {
                let tag = match ev {
                    PlayerEvent::Progress { .. } => "progress",
                    PlayerEvent::Ended { .. } => "ended",
                    PlayerEvent::Closed { .. } => "closed",
                    PlayerEvent::Error { .. } => "error",
                    PlayerEvent::AudioSwitch { .. } => "audio_switch",
                };
                order_for_handler
                    .lock()
                    .unwrap()
                    .push(format!("handler:{tag}"));
                // Verify tokio::spawn works safely inside the worker task.
                let spawned_handle = tokio::spawn(async move { tag });
                drop(spawned_handle);
            }),
        )));

        let worker_order = Arc::clone(&order);
        let worker_ctx = Arc::clone(&active_context);
        let worker = tokio::spawn(async move {
            while let Some(ev) = rx.recv().await {
                let emit_order = Arc::clone(&worker_order);
                dispatch_event_in_order(&handler_slot, &worker_ctx, ev, |e| {
                    let tag = match e {
                        PlayerEvent::Progress { .. } => "progress",
                        PlayerEvent::Ended { .. } => "ended",
                        PlayerEvent::Closed { .. } => "closed",
                        PlayerEvent::Error { .. } => "error",
                        PlayerEvent::AudioSwitch { .. } => "audio_switch",
                    };
                    emit_order.lock().unwrap().push(format!("emit:{tag}"));
                });
            }
        });

        // Simulate iOS main thread (non-Tokio thread) sending parsed native events.
        let sender_ctx = Arc::clone(&active_context);
        std::thread::spawn(move || {
            let p = parse_native_event_with_context(
                "progress",
                r#"{"positionMs":60000,"durationMs":60000,"playing":false,"reason":"ended"}"#,
                &sender_ctx,
            )
            .unwrap();
            let e = parse_native_event_with_context(
                "ended",
                r#"{"positionMs":60000,"durationMs":60000}"#,
                &sender_ctx,
            )
            .unwrap();
            let c = parse_native_event_with_context(
                "closed",
                r#"{"positionMs":60000,"durationMs":60000}"#,
                &sender_ctx,
            )
            .unwrap();
            tx.send(p).unwrap();
            tx.send(e).unwrap();
            tx.send(c).unwrap();
        })
        .join()
        .unwrap();

        worker.await.unwrap();
        assert_eq!(
            *order.lock().unwrap(),
            vec![
                "handler:progress",
                "emit:progress",
                "handler:ended",
                "emit:ended",
                "handler:closed",
                "emit:closed",
            ]
        );
        assert_eq!(*active_context.lock().unwrap(), None);
    }

    #[test]
    fn audio_switch_event_preserves_active_context_and_feedback_normalizes() {
        let ctx = sample_context();
        let active_context = Arc::new(Mutex::new(Some(ctx.clone())));
        let handler_slot: Arc<Mutex<Option<PlayerEventHandler>>> = Arc::new(Mutex::new(None));
        let mut emitted = false;

        let ev = PlayerEvent::AudioSwitch {
            context: Some(ctx.clone()),
            event: PlayerAudioSwitchEvent {
                audio_edition: "dub".into(),
                position_ms: 480_000,
                duration_ms: 1_440_000,
            },
        };
        dispatch_event_in_order(&handler_slot, &active_context, ev, |_| {
            emitted = true;
        });

        assert!(emitted);
        assert_eq!(*active_context.lock().unwrap(), Some(ctx));

        let feedback = AudioSwitchFeedbackRequest {
            audio_edition: Some(" SUB ".into()),
            error_message: Some("  English dub unavailable  ".into()),
        }
        .normalized();
        assert_eq!(feedback.audio_edition.as_deref(), Some("sub"));
        assert_eq!(
            feedback.error_message.as_deref(),
            Some("English dub unavailable")
        );

        let invalid = AudioSwitchFeedbackRequest {
            audio_edition: Some("jp".into()),
            error_message: Some("   ".into()),
        }
        .normalized();
        assert_eq!(invalid.audio_edition, None);
        assert_eq!(invalid.error_message, None);
    }

    #[test]
    fn validates_external_url_schemes_for_ios_handoff() {
        assert!(validate_open_external_url_request(&OpenExternalUrlRequest {
            url: "https://github.com/devxsaurav/mirror/releases".into(),
        })
        .is_ok());
        assert!(validate_open_external_url_request(&OpenExternalUrlRequest {
            url: "sidestore://source?url=https%3A%2F%2Fraw.githubusercontent.com%2Fdevxsaurav%2Fmirror%2Freleases-meta%2Faltstore-source.json".into(),
        })
        .is_ok());
        assert!(validate_open_external_url_request(&OpenExternalUrlRequest {
            url: "altstore://install?url=https%3A%2F%2Fgithub.com%2Fdevxsaurav%2Fmirror%2Freleases%2Fdownload%2Fv0.5.2%2FMirror.ipa".into(),
        })
        .is_ok());
        assert!(validate_open_external_url_request(&OpenExternalUrlRequest {
            url: "   ".into(),
        })
        .is_err());
        assert!(validate_open_external_url_request(&OpenExternalUrlRequest {
            url: "http://example.com".into(),
        })
        .is_err());
        assert!(validate_open_external_url_request(&OpenExternalUrlRequest {
            url: "javascript:alert(1)".into(),
        })
        .is_err());
    }
}
