use std::sync::Mutex;

use souvlaki::{MediaControlEvent, MediaControls, MediaMetadata, MediaPlayback, PlatformConfig};
use tauri::{AppHandle, Emitter};

pub struct OsMediaControls {
    controls: Mutex<Option<MediaControls>>,
}

impl OsMediaControls {
    pub fn init(app: AppHandle) -> Self {
        #[cfg(target_os = "windows")]
        let hwnd = {
            use tauri::Manager;
            app.get_webview_window("main")
                .and_then(|w| w.hwnd().ok())
                .map(|h| h.0 as *mut std::ffi::c_void)
        };
        #[cfg(not(target_os = "windows"))]
        let hwnd = None;

        let config = PlatformConfig {
            dbus_name: "com_netmirror_desktop",
            display_name: "Mirror",
            hwnd,
        };

        let controls = match MediaControls::new(config) {
            Ok(mut ctrl) => {
                let app_clone = app.clone();
                if let Err(e) = ctrl.attach(move |event: MediaControlEvent| {
                    let action = match event {
                        MediaControlEvent::Play => Some("play"),
                        MediaControlEvent::Pause => Some("pause"),
                        MediaControlEvent::Toggle => Some("toggle"),
                        MediaControlEvent::Next => Some("next"),
                        MediaControlEvent::Previous => Some("previous"),
                        MediaControlEvent::Stop => Some("stop"),
                        _ => None,
                    };
                    if let Some(act) = action {
                        let _ = app_clone.emit("os-media-control", act);
                    }
                }) {
                    tracing::warn!("media controls attach failed: {e:?}");
                }
                Some(ctrl)
            }
            Err(e) => {
                tracing::warn!("media controls unavailable: {e:?}");
                None
            }
        };

        Self {
            controls: Mutex::new(controls),
        }
    }

    pub fn update(&self, title: &str, subtitle: &str, playing: bool) {
        if let Ok(mut guard) = self.controls.lock() {
            if let Some(ctrl) = guard.as_mut() {
                let _ = ctrl.set_metadata(MediaMetadata {
                    title: Some(title),
                    album: if subtitle.is_empty() {
                        Some("Mirror")
                    } else {
                        Some(subtitle)
                    },
                    artist: Some("Mirror"),
                    ..Default::default()
                });
                let playback = if playing {
                    MediaPlayback::Playing { progress: None }
                } else {
                    MediaPlayback::Paused { progress: None }
                };
                let _ = ctrl.set_playback(playback);
            }
        }
    }

    pub fn clear(&self) {
        if let Ok(mut guard) = self.controls.lock() {
            if let Some(ctrl) = guard.as_mut() {
                let _ = ctrl.set_playback(MediaPlayback::Stopped);
            }
        }
    }
}
