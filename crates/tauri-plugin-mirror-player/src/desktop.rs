use std::sync::{Arc, Mutex};

use serde::de::DeserializeOwned;
use tauri::plugin::PluginApi;
use tauri::{AppHandle, Runtime};

use crate::models::*;
use crate::{
    emit_and_notify, validate_open_external_url_request, Error, ForegroundHandler,
    PlayerEventHandler, Result,
};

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

    pub fn set_background_handler(&self, _handler: ForegroundHandler) {}

    pub fn set_foreground_handler(&self, _handler: ForegroundHandler) {}

    pub fn open_external_url(&self, req: OpenExternalUrlRequest) -> Result<()> {
        validate_open_external_url_request(&req)?;
        Ok(())
    }

    pub async fn open_external_url_async(&self, req: OpenExternalUrlRequest) -> Result<()> {
        self.open_external_url(req)
    }

    pub async fn open_vegaplay_async(&self, _url: String) -> Result<()> {
        Err(Error::Unsupported)
    }

    pub async fn set_privacy_cover_async(&self, _enabled: bool) -> Result<()> {
        Ok(())
    }

    pub async fn reveal_privacy_cover_async(&self) -> Result<()> {
        Ok(())
    }

    pub fn active_context(&self) -> Option<PlaybackProgressContext> {
        self.active_context.lock().ok().and_then(|g| g.clone())
    }

    pub fn open(&self, req: OpenPlayerRequest) -> Result<()> {
        if req.url.trim().is_empty() {
            return Err(Error::InvalidRequest("stream URL must not be empty".into()));
        }
        Err(Error::Unsupported)
    }

    pub async fn open_async(&self, req: OpenPlayerRequest) -> Result<()> {
        self.open(req)
    }

    pub fn close(&self) -> Result<()> {
        if let Ok(mut guard) = self.active_context.lock() {
            *guard = None;
        }
        Ok(())
    }

    pub async fn close_async(&self) -> Result<()> {
        self.close()
    }

    pub fn set_skip_ranges(&self, _req: SetSkipRangesRequest) -> Result<()> {
        Ok(())
    }

    pub async fn set_skip_ranges_async(&self, req: SetSkipRangesRequest) -> Result<()> {
        self.set_skip_ranges(req)
    }

    pub fn set_audio_switch_feedback(&self, _req: AudioSwitchFeedbackRequest) -> Result<()> {
        Ok(())
    }

    pub async fn set_audio_switch_feedback_async(
        &self,
        req: AudioSwitchFeedbackRequest,
    ) -> Result<()> {
        self.set_audio_switch_feedback(req)
    }

    pub fn dispatch_event(&self, event: PlayerEvent) {
        emit_and_notify(&self.app, &self.event_handler, &self.active_context, event);
    }
}
