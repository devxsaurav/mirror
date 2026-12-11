use std::sync::{Arc, Mutex};

use serde::{de::DeserializeOwned, Serialize};
use tauri::ipc::{Channel as IpcChannel, InvokeResponseBody};
use tauri::plugin::{PluginApi, PluginHandle};
use tauri::{AppHandle, Emitter, Runtime};

use crate::models::*;
use crate::{Error, PlayerEventHandler, Result};

#[cfg(target_os = "ios")]
tauri::ios_plugin_binding!(init_plugin_mirror_player);

#[derive(Serialize)]
struct RegisterListenerArgs {
    event: &'static str,
    handler: IpcChannel,
}

pub fn init<R: Runtime, C: DeserializeOwned>(
    app: &AppHandle<R>,
    api: PluginApi<R, C>,
) -> Result<MirrorPlayer<R>> {
    #[cfg(target_os = "ios")]
    let handle = api.register_ios_plugin(init_plugin_mirror_player)?;
    #[cfg(not(target_os = "ios"))]
    let handle = {
        let _ = api;
        return Err(Error::Unsupported);
    };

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

/// Mobile (iOS) native AVPlayer bridge.
pub struct MirrorPlayer<R: Runtime> {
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
        self.handle
            .run_mobile_plugin::<()>("open", native_args)
            .map_err(Into::into)
    }

    pub fn close(&self) -> Result<()> {
        self.handle
            .run_mobile_plugin::<()>("close", ())
            .map_err(Into::into)
    }

    fn register_native_listeners(&self) -> Result<()> {
        self.register_listener::<PlayerProgressEvent, _>("progress", |ctx, ev| {
            PlayerEvent::Progress {
                context: ctx,
                event: ev,
            }
        })?;
        self.register_listener::<PlayerEndedEvent, _>("ended", |ctx, ev| PlayerEvent::Ended {
            context: ctx,
            event: ev,
        })?;
        self.register_listener::<PlayerErrorEvent, _>("error", |ctx, ev| PlayerEvent::Error {
            context: ctx,
            event: ev,
        })?;
        self.register_listener::<PlayerClosedEvent, _>("closed", |ctx, ev| PlayerEvent::Closed {
            context: ctx,
            event: ev,
        })?;
        Ok(())
    }

    fn register_listener<T, F>(&self, event_name: &'static str, map_event: F) -> Result<()>
    where
        T: DeserializeOwned + 'static,
        F: Fn(Option<PlaybackProgressContext>, T) -> PlayerEvent + Send + Sync + 'static,
    {
        let app = self.app.clone();
        let active_context = Arc::clone(&self.active_context);
        let event_handler = Arc::clone(&self.event_handler);

        let channel = IpcChannel::new(move |body| {
            if let InvokeResponseBody::Json(raw) = body {
                match serde_json::from_str::<T>(&raw) {
                    Ok(parsed) => {
                        let ctx = active_context.lock().ok().and_then(|g| g.clone());
                        let mapped = map_event(ctx, parsed);
                        emit_and_notify(&app, &event_handler, &active_context, mapped);
                    }
                    Err(e) => {
                        tracing::warn!(
                            "tauri-plugin-mirror-player: failed to parse `{event_name}` event: {e}"
                        );
                    }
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

fn emit_and_notify<R: Runtime>(
    app: &AppHandle<R>,
    handler_slot: &Arc<Mutex<Option<PlayerEventHandler>>>,
    active_context: &Arc<Mutex<Option<PlaybackProgressContext>>>,
    event: PlayerEvent,
) {
    match &event {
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
    }

    let handler = handler_slot.lock().ok().and_then(|g| g.clone());
    if let Some(cb) = handler {
        cb(&event);
    }

    if matches!(event, PlayerEvent::Closed { .. }) {
        if let Ok(mut guard) = active_context.lock() {
            *guard = None;
        }
    }
}
