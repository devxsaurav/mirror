use tauri::{AppHandle, Runtime};

use crate::models::SyncWidgetsRequest;
use crate::{MirrorWidgetsExt, Result};

#[tauri::command]
pub(crate) async fn sync_snapshot<R: Runtime>(
    app: AppHandle<R>,
    payload: SyncWidgetsRequest,
) -> Result<()> {
    app.mirror_widgets().sync_snapshot_async(payload).await
}

#[tauri::command]
pub(crate) async fn reload_all<R: Runtime>(app: AppHandle<R>) -> Result<()> {
    app.mirror_widgets().reload_all_async().await
}
