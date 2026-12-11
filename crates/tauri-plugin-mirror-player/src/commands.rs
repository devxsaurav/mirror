use tauri::{AppHandle, Runtime};

use crate::models::OpenPlayerRequest;
use crate::{MirrorPlayerExt, Result};

#[tauri::command]
pub(crate) async fn open<R: Runtime>(app: AppHandle<R>, payload: OpenPlayerRequest) -> Result<()> {
    app.mirror_player().open_async(payload).await
}

#[tauri::command]
pub(crate) async fn close<R: Runtime>(app: AppHandle<R>) -> Result<()> {
    app.mirror_player().close_async().await
}
