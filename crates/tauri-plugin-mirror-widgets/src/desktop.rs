use std::marker::PhantomData;

use serde::de::DeserializeOwned;
use tauri::plugin::PluginApi;
use tauri::{AppHandle, Runtime};

use crate::models::{OpenExternalUrlRequest, SyncWidgetsRequest};
use crate::{
    validate_open_external_url_request, validate_sync_request, Result, WidgetLifecycleHandler,
};

pub fn init<R: Runtime, C: DeserializeOwned>(
    _app: &AppHandle<R>,
    _api: PluginApi<R, C>,
) -> Result<MirrorWidgets<R>> {
    Ok(MirrorWidgets::new())
}

/// Non-mobile no-op stub implementation of `MirrorWidgets` so workspace builds,
/// clippy, and unit tests run cleanly on Linux/macOS/Windows hosts.
pub struct MirrorWidgets<R> {
    _marker: PhantomData<fn() -> R>,
}

impl<R> Default for MirrorWidgets<R> {
    fn default() -> Self {
        Self::new()
    }
}

impl<R> MirrorWidgets<R> {
    pub fn new() -> Self {
        Self {
            _marker: PhantomData,
        }
    }

    pub fn set_lifecycle_handler(&self, _handler: WidgetLifecycleHandler) {}

    pub fn sync_snapshot(&self, req: SyncWidgetsRequest) -> Result<()> {
        validate_sync_request(&req)?;
        Ok(())
    }

    pub async fn sync_snapshot_async(&self, req: SyncWidgetsRequest) -> Result<()> {
        self.sync_snapshot(req)
    }

    pub fn reload_all(&self) -> Result<()> {
        Ok(())
    }

    pub async fn reload_all_async(&self) -> Result<()> {
        self.reload_all()
    }

    pub fn open_external_url(&self, req: OpenExternalUrlRequest) -> Result<()> {
        validate_open_external_url_request(&req)?;
        Ok(())
    }

    pub async fn open_external_url_async(&self, req: OpenExternalUrlRequest) -> Result<()> {
        self.open_external_url(req)
    }
}
