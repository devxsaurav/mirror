use serde::de::DeserializeOwned;
use tauri::plugin::{PluginApi, PluginHandle};
use tauri::{AppHandle, Runtime};

use crate::models::{OpenExternalUrlRequest, SyncWidgetsRequest};
use crate::{validate_open_external_url_request, validate_sync_request, Result};

#[cfg(target_os = "ios")]
tauri::ios_plugin_binding!(init_plugin_mirror_widgets);

#[cfg(target_os = "ios")]
pub fn init<R: Runtime, C: DeserializeOwned>(
    _app: &AppHandle<R>,
    api: PluginApi<R, C>,
) -> Result<MirrorWidgets<R>> {
    let handle = api.register_ios_plugin(init_plugin_mirror_widgets)?;
    Ok(MirrorWidgets {
        handle: Some(handle),
    })
}

#[cfg(not(target_os = "ios"))]
pub fn init<R: Runtime, C: DeserializeOwned>(
    _app: &AppHandle<R>,
    _api: PluginApi<R, C>,
) -> Result<MirrorWidgets<R>> {
    Ok(MirrorWidgets { handle: None })
}

/// Mobile (iOS) WidgetKit App Group bridge.
pub struct MirrorWidgets<R: Runtime> {
    handle: Option<PluginHandle<R>>,
}

impl<R: Runtime> MirrorWidgets<R> {
    pub fn sync_snapshot(&self, req: SyncWidgetsRequest) -> Result<()> {
        validate_sync_request(&req)?;
        if let Some(handle) = &self.handle {
            handle.run_mobile_plugin::<()>("syncSnapshot", req)?;
        }
        Ok(())
    }

    pub async fn sync_snapshot_async(&self, req: SyncWidgetsRequest) -> Result<()> {
        validate_sync_request(&req)?;
        if let Some(handle) = &self.handle {
            handle
                .run_mobile_plugin_async::<()>("syncSnapshot", req)
                .await?;
        }
        Ok(())
    }

    pub fn reload_all(&self) -> Result<()> {
        if let Some(handle) = &self.handle {
            handle.run_mobile_plugin::<()>("reloadAll", ())?;
        }
        Ok(())
    }

    pub async fn reload_all_async(&self) -> Result<()> {
        if let Some(handle) = &self.handle {
            handle.run_mobile_plugin_async::<()>("reloadAll", ()).await?;
        }
        Ok(())
    }

    pub fn open_external_url(&self, req: OpenExternalUrlRequest) -> Result<()> {
        validate_open_external_url_request(&req)?;
        if let Some(handle) = &self.handle {
            handle.run_mobile_plugin::<()>("openExternalUrl", req)?;
        }
        Ok(())
    }

    pub async fn open_external_url_async(&self, req: OpenExternalUrlRequest) -> Result<()> {
        validate_open_external_url_request(&req)?;
        if let Some(handle) = &self.handle {
            handle
                .run_mobile_plugin_async::<()>("openExternalUrl", req)
                .await?;
        }
        Ok(())
    }
}
