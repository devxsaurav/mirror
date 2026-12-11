use std::marker::PhantomData;

use serde::de::DeserializeOwned;
use tauri::plugin::PluginApi;
use tauri::{AppHandle, Runtime};

use crate::models::SyncWidgetsRequest;
use crate::{validate_sync_request, Result};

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

    pub fn sync_snapshot(&self, req: SyncWidgetsRequest) -> Result<()> {
        validate_sync_request(&req)?;
        Ok(())
    }

    pub fn reload_all(&self) -> Result<()> {
        Ok(())
    }
}
