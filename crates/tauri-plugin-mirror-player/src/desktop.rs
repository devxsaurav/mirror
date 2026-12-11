use std::sync::{Arc, Mutex};

use serde::de::DeserializeOwned;
use tauri::plugin::PluginApi;
use tauri::{AppHandle, Emitter, Runtime};

use crate::models::*;
use crate::{Error, PlayerEventHandler, Result};

pub fn init<R: Runtime, C: DeserializeOwned>(
    app: &AppHandle<R>,
    _api: PluginApi<R, C>,
) -> Result<MirrorPlayer<R>> {
    Ok(MirrorPlayer {
        app: app.clone(),
        active_context: Arc::new(Mutex::new(None)),
        event_handler: Arc::new(Mutex::new(None)),
    })
}

/// Non-mobile stub implementation of `MirrorPlayer` so workspace builds, clippy,
/// and unit tests run on Linux/macOS/Windows hosts.
pub struct MirrorPlayer<R: Runtime> {
    app: AppHandle<R>,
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
        if let Ok(mut guard) = self.active_context.lock() {
            *guard = req.context;
        }
        Err(Error::Unsupported)
    }

    pub fn close(&self) -> Result<()> {
        if let Ok(mut guard) = self.active_context.lock() {
            *guard = None;
        }
        Ok(())
    }

    pub fn dispatch_event(&self, event: PlayerEvent) {
        emit_and_notify(&self.app, &self.event_handler, &self.active_context, event);
    }
}

pub(crate) fn emit_and_notify<R: Runtime>(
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
