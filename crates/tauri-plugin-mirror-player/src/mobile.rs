use std::sync::{Arc, Mutex};

use serde::de::DeserializeOwned;
#[cfg(target_os = "ios")]
use serde::Serialize;
#[cfg(target_os = "ios")]
use tauri::ipc::{Channel as IpcChannel, InvokeResponseBody};
use tauri::plugin::{PluginApi, PluginHandle};
use tauri::{AppHandle, Runtime};
#[cfg(target_os = "ios")]
use tokio::sync::mpsc::{unbounded_channel, UnboundedSender};

use crate::models::*;
#[cfg(target_os = "ios")]
use crate::{emit_and_notify, parse_native_event_with_context};
use crate::{
    validate_open_external_url_request, Error, ForegroundHandler, PlayerEventHandler, Result,
};

#[cfg(target_os = "ios")]
tauri::ios_plugin_binding!(init_plugin_mirror_player);

#[cfg(target_os = "ios")]
#[derive(Serialize)]
struct OpenVegaPlayArgs {
    url: String,
}

#[cfg(target_os = "ios")]
#[derive(Serialize)]
struct PrivacyCoverArgs {
    enabled: bool,
}

#[cfg(target_os = "ios")]
#[derive(Serialize)]
struct RegisterListenerArgs {
    event: &'static str,
    handler: IpcChannel,
}

#[cfg(target_os = "ios")]
pub fn init<R: Runtime, C: DeserializeOwned>(
    app: &AppHandle<R>,
    api: PluginApi<R, C>,
) -> Result<MirrorPlayer<R>> {
    let handle = api.register_ios_plugin(init_plugin_mirror_player)?;
    let active_context: Arc<Mutex<Option<PlaybackProgressContext>>> = Arc::new(Mutex::new(None));
    let event_handler: Arc<Mutex<Option<PlayerEventHandler>>> = Arc::new(Mutex::new(None));
    let foreground_handler: Arc<Mutex<Option<ForegroundHandler>>> = Arc::new(Mutex::new(None));
    let background_handler: Arc<Mutex<Option<ForegroundHandler>>> = Arc::new(Mutex::new(None));
    let (event_tx, mut event_rx) = unbounded_channel::<PlayerEvent>();

    // Drain native AVPlayer events on a single ordered Tokio task so:
    // 1. iOS main-thread `IpcChannel` callbacks stay non-blocking and never re-enter FFI.
    // 2. Registered handlers run inside Tauri's Tokio runtime (so `tokio::spawn` works).
    // 3. Persistence in `event_handler` always completes before `mirror-player-*` is emitted to JS.
    let worker_app = app.clone();
    let worker_handler = Arc::clone(&event_handler);
    let worker_context = Arc::clone(&active_context);
    tauri::async_runtime::spawn(async move {
        while let Some(event) = event_rx.recv().await {
            emit_and_notify(&worker_app, &worker_handler, &worker_context, event);
        }
    });

    let player = MirrorPlayer {
        app: app.clone(),
        handle,
        active_context,
        event_handler,
        foreground_handler,
        background_handler,
        event_tx,
    };

    player.register_native_listeners()?;
    Ok(player)
}

#[cfg(not(target_os = "ios"))]
pub fn init<R: Runtime, C: DeserializeOwned>(
    _app: &AppHandle<R>,
    _api: PluginApi<R, C>,
) -> Result<MirrorPlayer<R>> {
    Err(Error::Unsupported)
}

/// Mobile (iOS) native AVPlayer bridge.
pub struct MirrorPlayer<R: Runtime> {
    #[allow(dead_code)]
    app: AppHandle<R>,
    handle: PluginHandle<R>,
    active_context: Arc<Mutex<Option<PlaybackProgressContext>>>,
    event_handler: Arc<Mutex<Option<PlayerEventHandler>>>,
    foreground_handler: Arc<Mutex<Option<ForegroundHandler>>>,
    background_handler: Arc<Mutex<Option<ForegroundHandler>>>,
    #[cfg(target_os = "ios")]
    event_tx: UnboundedSender<PlayerEvent>,
}

impl<R: Runtime> MirrorPlayer<R> {
    pub fn set_event_handler(&self, handler: PlayerEventHandler) {
        if let Ok(mut guard) = self.event_handler.lock() {
            *guard = Some(handler);
        }
    }

    pub fn set_foreground_handler(&self, handler: ForegroundHandler) {
        if let Ok(mut guard) = self.foreground_handler.lock() {
            *guard = Some(handler);
        }
    }

    pub fn open_external_url(&self, req: OpenExternalUrlRequest) -> Result<()> {
        validate_open_external_url_request(&req)?;
        #[cfg(target_os = "ios")]
        {
            self.handle
                .run_mobile_plugin::<()>("openExternalUrl", req)?;
        }
        Ok(())
    }

    pub async fn open_external_url_async(&self, req: OpenExternalUrlRequest) -> Result<()> {
        validate_open_external_url_request(&req)?;
        #[cfg(target_os = "ios")]
        {
            self.handle
                .run_mobile_plugin_async::<()>("openExternalUrl", req)
                .await?;
        }
        Ok(())
    }

    /// Presents the isolated vegaplay.im web player. `close_async` dismisses it too.
    pub async fn open_vegaplay_async(&self, url: String) -> Result<()> {
        #[cfg(target_os = "ios")]
        {
            self.handle
                .run_mobile_plugin_async::<()>("openVegaPlay", OpenVegaPlayArgs { url })
                .await?;
            Ok(())
        }
        #[cfg(not(target_os = "ios"))]
        {
            let _ = url;
            Err(Error::Unsupported)
        }
    }

    pub async fn set_privacy_cover_async(&self, enabled: bool) -> Result<()> {
        #[cfg(target_os = "ios")]
        self.handle
            .run_mobile_plugin_async::<()>("setPrivacyCover", PrivacyCoverArgs { enabled })
            .await?;
        #[cfg(not(target_os = "ios"))]
        let _ = enabled;
        Ok(())
    }

    pub async fn reveal_privacy_cover_async(&self) -> Result<()> {
        #[cfg(target_os = "ios")]
        self.handle
            .run_mobile_plugin_async::<()>("revealPrivacyCover", ())
            .await?;
        Ok(())
    }

    /// Runs inline on the native callback: iOS may suspend the process right afterwards, and the
    /// time away has to start now.
    pub fn set_background_handler(&self, handler: ForegroundHandler) {
        if let Ok(mut guard) = self.background_handler.lock() {
            *guard = Some(handler);
        }
    }

    pub fn active_context(&self) -> Option<PlaybackProgressContext> {
        self.active_context.lock().ok().and_then(|g| g.clone())
    }

    pub fn open(&self, req: OpenPlayerRequest) -> Result<()> {
        if req.url.trim().is_empty() {
            return Err(Error::InvalidRequest("stream URL must not be empty".into()));
        }
        let reuse_active_player = req.reuse_active_player;
        let native_args = NativeOpenArgs::from(&req);
        let context = req.context;
        let prev_context = self.active_context();
        if let Ok(mut guard) = self.active_context.lock() {
            *guard = context.clone();
        }
        if let Err(err) = self.handle.run_mobile_plugin::<()>("open", native_args) {
            if let Ok(mut guard) = self.active_context.lock() {
                if *guard == context {
                    *guard = if reuse_active_player {
                        prev_context
                    } else {
                        None
                    };
                }
            }
            return Err(err.into());
        }
        Ok(())
    }

    pub async fn open_async(&self, req: OpenPlayerRequest) -> Result<()> {
        if req.url.trim().is_empty() {
            return Err(Error::InvalidRequest("stream URL must not be empty".into()));
        }
        let reuse_active_player = req.reuse_active_player;
        let native_args = NativeOpenArgs::from(&req);
        let context = req.context;
        let prev_context = self.active_context();
        {
            if let Ok(mut guard) = self.active_context.lock() {
                *guard = context.clone();
            }
        }
        if let Err(err) = self
            .handle
            .run_mobile_plugin_async::<()>("open", native_args)
            .await
        {
            if let Ok(mut guard) = self.active_context.lock() {
                if *guard == context {
                    *guard = if reuse_active_player {
                        prev_context
                    } else {
                        None
                    };
                }
            }
            return Err(err.into());
        }
        Ok(())
    }

    pub fn close(&self) -> Result<()> {
        let prev_context = self.active_context();
        self.handle.run_mobile_plugin::<()>("close", ())?;
        if let Ok(mut guard) = self.active_context.lock() {
            if *guard == prev_context {
                *guard = None;
            }
        }
        Ok(())
    }

    pub async fn close_async(&self) -> Result<()> {
        let prev_context = self.active_context();
        self.handle.run_mobile_plugin_async::<()>("close", ()).await?;
        if let Ok(mut guard) = self.active_context.lock() {
            if *guard == prev_context {
                *guard = None;
            }
        }
        Ok(())
    }

    pub fn set_skip_ranges(&self, req: SetSkipRangesRequest) -> Result<()> {
        let normalized = SetSkipRangesRequest {
            intro_mode: req
                .intro_mode
                .as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(ToOwned::to_owned),
            outro_mode: req
                .outro_mode
                .as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(ToOwned::to_owned),
            skip_ranges: req
                .skip_ranges
                .as_ref()
                .and_then(NativeSkipRanges::normalized),
        };
        self.handle
            .run_mobile_plugin::<()>("setSkipRanges", normalized)?;
        Ok(())
    }

    pub async fn set_skip_ranges_async(&self, req: SetSkipRangesRequest) -> Result<()> {
        let normalized = SetSkipRangesRequest {
            intro_mode: req
                .intro_mode
                .as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(ToOwned::to_owned),
            outro_mode: req
                .outro_mode
                .as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(ToOwned::to_owned),
            skip_ranges: req
                .skip_ranges
                .as_ref()
                .and_then(NativeSkipRanges::normalized),
        };
        self.handle
            .run_mobile_plugin_async::<()>("setSkipRanges", normalized)
            .await?;
        Ok(())
    }

    pub fn set_audio_switch_feedback(&self, req: AudioSwitchFeedbackRequest) -> Result<()> {
        self.handle
            .run_mobile_plugin::<()>("setAudioSwitchFeedback", req.normalized())?;
        Ok(())
    }

    pub async fn set_audio_switch_feedback_async(
        &self,
        req: AudioSwitchFeedbackRequest,
    ) -> Result<()> {
        self.handle
            .run_mobile_plugin_async::<()>("setAudioSwitchFeedback", req.normalized())
            .await?;
        Ok(())
    }

    #[cfg(target_os = "ios")]
    fn register_native_listeners(&self) -> Result<()> {
        for event_name in ["progress", "ended", "error", "closed", "audioSwitch"] {
            self.register_listener(event_name)?;
        }
        self.register_foreground_listener()?;
        self.register_background_listener()?;
        Ok(())
    }

    #[cfg(target_os = "ios")]
    fn register_foreground_listener(&self) -> Result<()> {
        let foreground_handler = Arc::clone(&self.foreground_handler);
        let channel = IpcChannel::new(move |_| {
            let cb = foreground_handler.lock().ok().and_then(|g| g.clone());
            if let Some(cb) = cb {
                tauri::async_runtime::spawn(async move {
                    cb();
                });
            }
            Ok(())
        });

        self.handle
            .run_mobile_plugin::<()>(
                "registerListener",
                RegisterListenerArgs {
                    event: "didBecomeActive",
                    handler: channel,
                },
            )
            .map_err(Into::into)
    }

    #[cfg(target_os = "ios")]
    fn register_background_listener(&self) -> Result<()> {
        let background_handler = Arc::clone(&self.background_handler);
        let channel = IpcChannel::new(move |_| {
            let cb = background_handler.lock().ok().and_then(|g| g.clone());
            if let Some(cb) = cb {
                cb();
            }
            Ok(())
        });

        self.handle
            .run_mobile_plugin::<()>(
                "registerListener",
                RegisterListenerArgs {
                    event: "didEnterBackground",
                    handler: channel,
                },
            )
            .map_err(Into::into)
    }

    #[cfg(target_os = "ios")]
    fn register_listener(&self, event_name: &'static str) -> Result<()> {
        let active_context = Arc::clone(&self.active_context);
        let event_tx = self.event_tx.clone();

        let channel = IpcChannel::new(move |body| {
            if let InvokeResponseBody::Json(raw) = body {
                if let Some(event) =
                    parse_native_event_with_context(event_name, &raw, &active_context)
                {
                    let _ = event_tx.send(event);
                }
            }
            Ok(())
        });

        self.handle
            .run_mobile_plugin::<()>(
                "registerListener",
                RegisterListenerArgs {
                    event: event_name,
                    handler: channel,
                },
            )
            .map_err(Into::into)
    }
}
