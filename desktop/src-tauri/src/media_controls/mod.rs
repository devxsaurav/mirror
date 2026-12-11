use std::sync::{Arc, Mutex};

use souvlaki::{MediaControlEvent, MediaControls, MediaMetadata, MediaPlayback, PlatformConfig};
use tauri::{AppHandle, Emitter};

pub struct OsMediaControls {
    controls: Arc<Mutex<Option<MediaControls>>>,
    #[cfg(target_os = "macos")]
    app: AppHandle,
}

impl OsMediaControls {
    pub fn init(app: AppHandle) -> Self {
        // Windows SMTC requires an HWND; macOS (MPNowPlayingInfoCenter/MPRemoteCommandCenter)
        // and Linux (MPRIS D-Bus) do not use a window handle.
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
            controls: Arc::new(Mutex::new(controls)),
            #[cfg(target_os = "macos")]
            app,
        }
    }

    pub fn update(&self, title: &str, subtitle: &str, playing: bool) {
        let apply = |controls: &Mutex<Option<MediaControls>>,
                     title: &str,
                     subtitle: &str,
                     playing: bool| {
            if let Ok(mut guard) = controls.lock() {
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
        };

        #[cfg(target_os = "macos")]
        {
            let controls = Arc::clone(&self.controls);
            let title = title.to_string();
            let subtitle = subtitle.to_string();
            let _ = self.app.run_on_main_thread(move || {
                apply(&controls, &title, &subtitle, playing);
            });
        }
        #[cfg(not(target_os = "macos"))]
        {
            apply(&self.controls, title, subtitle, playing);
        }
    }

    pub fn clear(&self) {
        let apply = |controls: &Mutex<Option<MediaControls>>| {
            if let Ok(mut guard) = controls.lock() {
                if let Some(ctrl) = guard.as_mut() {
                    #[cfg(target_os = "macos")]
                    let _ = ctrl.set_metadata(MediaMetadata::default());
                    let _ = ctrl.set_playback(MediaPlayback::Stopped);
                }
            }
        };

        #[cfg(target_os = "macos")]
        {
            let controls = Arc::clone(&self.controls);
            let _ = self.app.run_on_main_thread(move || {
                apply(&controls);
            });
        }
        #[cfg(not(target_os = "macos"))]
        {
            apply(&self.controls);
        }
    }
}
