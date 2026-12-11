use std::sync::{Arc, Mutex};

use serde::de::DeserializeOwned;
#[cfg(target_os = "ios")]
use serde::Serialize;
#[cfg(target_os = "ios")]
use tauri::ipc::{Channel as IpcChannel, InvokeResponseBody};
use tauri::plugin::{PluginApi, PluginHandle};
use tauri::{AppHandle, Runtime};

use crate::models::*;
#[cfg(target_os = "ios")]
use crate::{emit_and_notify, parse_native_event_with_context};
use crate::{Error, PlayerEventHandler, Result};

#[cfg(target_os = "ios")]
tauri::ios_plugin_binding!(init_plugin_mirror_player);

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

    let player = MirrorPlayer {
        app: app.clone(),
        handle,
        active_context,
        event_handler,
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
    #[cfg_attr(not(target_os = "ios"), allow(dead_code))]
    app: AppHandle<R>,
    handle: PluginHandle<R>,
    active_context: Arc<Mutex<Option<PlaybackProgressContext>>>,
    event_handler: Arc<Mutex<Option<PlayerEventHandler>>>,
}

impl<R: Runtime> MirrorPlayer<R> {
    pub fn set_event_handler(&self, handler: PlayerEventHandler) {
        if let Ok(mut guard) = self.event_handler.lock() {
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
        let native_args = NativeOpenArgs::from(&req);
        if let Ok(mut guard) = self.active_context.lock() {
            *guard = req.context;
        }
        if let Err(err) = self.handle.run_mobile_plugin::<()>("open", native_args) {
            if let Ok(mut guard) = self.active_context.lock() {
                *guard = None;
            }
            return Err(err.into());
        }
        Ok(())
    }

    pub fn close(&self) -> Result<()> {
        self.handle.run_mobile_plugin::<()>("close", ())?;
        if let Ok(mut guard) = self.active_context.lock() {
            *guard = None;
        }
        Ok(())
    }

    #[cfg(target_os = "ios")]
    fn register_native_listeners(&self) -> Result<()> {
        for event_name in ["progress", "ended", "error", "closed"] {
            self.register_listener(event_name)?;
        }
        Ok(())
    }

    #[cfg(target_os = "ios")]
    fn register_listener(&self, event_name: &'static str) -> Result<()> {
        let app = self.app.clone();
        let active_context = Arc::clone(&self.active_context);
        let event_handler = Arc::clone(&self.event_handler);

        let channel = IpcChannel::new(move |body| {
            if let InvokeResponseBody::Json(raw) = body {
                if let Some(event) =
                    parse_native_event_with_context(event_name, &raw, &active_context)
                {
                    emit_and_notify(&app, &event_handler, &active_context, event);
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
