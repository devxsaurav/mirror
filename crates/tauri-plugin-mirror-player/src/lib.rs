use std::sync::Arc;

use tauri::{
    plugin::{Builder, TauriPlugin},
    Manager, Runtime,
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn native_open_args_clamps_negative_start_and_drops_blank_optionals() {
        let req = OpenPlayerRequest {
            url: "http://127.0.0.1:12345/hls/abc/master.m3u8".into(),
            start_ms: -500,
            title: "Dark".into(),
            subtitle: "S1 · E1 — Secrets".into(),
            artwork_url: Some("   ".into()),
            preferred_audio_lang: Some("hi".into()),
            preferred_sub_lang: Some("".into()),
            context: None,
        };
        let native = NativeOpenArgs::from(&req);
        assert_eq!(native.start_ms, 0);
        assert_eq!(native.artwork_url, None);
        assert_eq!(native.preferred_audio_lang.as_deref(), Some("hi"));
        assert_eq!(native.preferred_sub_lang, None);
    }

    #[test]
    fn event_payloads_round_trip_camel_case_json() {
        let progress_json =
            r#"{"positionMs":125000,"durationMs":3000000,"playing":true,"reason":"periodic"}"#;
        let parsed: PlayerProgressEvent = serde_json::from_str(progress_json).unwrap();
        assert_eq!(parsed.position_ms, 125_000);
        assert_eq!(parsed.duration_ms, 3_000_000);
        assert!(parsed.playing);
        assert_eq!(parsed.reason, "periodic");

        let err_json = r#"{"message":"HTTP 401","code":"NO_TOKEN","statusCode":401}"#;
        let err: PlayerErrorEvent = serde_json::from_str(err_json).unwrap();
        assert_eq!(err.code.as_deref(), Some("NO_TOKEN"));
        assert_eq!(err.status_code, Some(401));
    }
}
