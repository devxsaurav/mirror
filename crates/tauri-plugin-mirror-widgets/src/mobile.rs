use std::sync::{Arc, Mutex};

use serde::de::DeserializeOwned;
#[cfg(target_os = "ios")]
use serde::Serialize;
#[cfg(target_os = "ios")]
use tauri::ipc::{Channel as IpcChannel, InvokeResponseBody};
use tauri::plugin::{PluginApi, PluginHandle};
use tauri::{AppHandle, Runtime};

use crate::models::{OpenExternalUrlRequest, SyncWidgetsRequest};
#[cfg(target_os = "ios")]
use crate::parse_lifecycle_event;
use crate::{
    validate_open_external_url_request, validate_sync_request, Result, WidgetLifecycleHandler,
};

#[cfg(target_os = "ios")]
tauri::ios_plugin_binding!(init_plugin_mirror_widgets);

#[cfg(target_os = "ios")]
#[derive(Serialize)]
struct RegisterListenerArgs {
    event: &'static str,
    handler: IpcChannel,
}

#[cfg(target_os = "ios")]
pub fn init<R: Runtime, C: DeserializeOwned>(
    _app: &AppHandle<R>,
    api: PluginApi<R, C>,
) -> Result<MirrorWidgets<R>> {
    let handle = api.register_ios_plugin(init_plugin_mirror_widgets)?;
    let widgets = MirrorWidgets {
        handle: Some(handle),
        lifecycle_handler: Arc::new(Mutex::new(None)),
    };
    widgets.register_lifecycle_listener()?;
    Ok(widgets)
}

#[cfg(not(target_os = "ios"))]
pub fn init<R: Runtime, C: DeserializeOwned>(
    _app: &AppHandle<R>,
    _api: PluginApi<R, C>,
) -> Result<MirrorWidgets<R>> {
    Ok(MirrorWidgets {
        handle: None,
        lifecycle_handler: Arc::new(Mutex::new(None)),
    })
}

/// Mobile (iOS) WidgetKit App Group bridge.
pub struct MirrorWidgets<R: Runtime> {
    handle: Option<PluginHandle<R>>,
    lifecycle_handler: Arc<Mutex<Option<WidgetLifecycleHandler>>>,
}

impl<R: Runtime> MirrorWidgets<R> {
    pub fn set_lifecycle_handler(&self, handler: WidgetLifecycleHandler) {
        if let Ok(mut guard) = self.lifecycle_handler.lock() {
            *guard = Some(handler);
        }
    }

    #[cfg(target_os = "ios")]
    fn register_lifecycle_listener(&self) -> Result<()> {
        let Some(handle) = &self.handle else {
            return Ok(());
        };
        let lifecycle_handler = Arc::clone(&self.lifecycle_handler);
        let channel = IpcChannel::new(move |body| {
            if let InvokeResponseBody::Json(raw) = body {
                if let Some(event) = parse_lifecycle_event(&raw) {
                    let cb = lifecycle_handler.lock().ok().and_then(|g| g.clone());
                    if let Some(handler) = cb {
                        tauri::async_runtime::spawn(async move {
                            handler(event);
                        });
                    }
                }
            }
            Ok(())
        });
        handle
            .run_mobile_plugin::<()>(
                "registerListener",
                RegisterListenerArgs {
                    event: "lifecycle",
                    handler: channel,
                },
            )
            .map_err(Into::into)
    }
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
