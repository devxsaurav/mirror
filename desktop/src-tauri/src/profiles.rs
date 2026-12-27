//! Tauri bridge for device-local profiles. All rules live in `mirror_core::db`.

use std::collections::HashMap;
use std::sync::Arc;

use mirror_core::db::{
    AppDb, CreatedProfile, DbError, NewProfile, ProfileState, ProfileSummary, WatchProgress,
};
use tauri::{Manager, State};

use crate::AppState;

fn text(e: DbError) -> String {
    e.to_string()
}

/// PIN work is deliberately slow (Argon2id), so it never runs on the async runtime.
async fn blocking<T: Send + 'static>(
    db: &Arc<AppDb>,
    work: impl FnOnce(&AppDb) -> Result<T, DbError> + Send + 'static,
) -> Result<T, String> {
    let db = Arc::clone(db);
    tokio::task::spawn_blocking(move || work(&db))
        .await
        .map_err(|e| e.to_string())?
        .map_err(text)
}

#[tauri::command]
pub async fn profile_state(state: State<'_, AppState>) -> Result<ProfileState, String> {
    state.db.profile_state().map_err(text)
}

#[tauri::command]
pub async fn create_profile(
    state: State<'_, AppState>,
    profile: NewProfile,
) -> Result<CreatedProfile, String> {
    blocking(&state.db, move |db| db.create_profile(&profile)).await
}

#[tauri::command]
pub async fn update_profile(
    state: State<'_, AppState>,
    id: String,
    current_pin: Option<String>,
    name: Option<String>,
    avatar_id: Option<String>,
) -> Result<ProfileSummary, String> {
    blocking(&state.db, move |db| {
        db.update_profile(
            &id,
            current_pin.as_deref(),
            name.as_deref(),
            avatar_id.as_deref(),
        )
    })
    .await
}

#[tauri::command]
pub async fn set_profile_pin(
    state: State<'_, AppState>,
    id: String,
    current_pin: Option<String>,
    new_pin: Option<String>,
    with_recovery_code: bool,
) -> Result<Option<String>, String> {
    blocking(&state.db, move |db| {
        db.set_profile_pin(
            &id,
            current_pin.as_deref(),
            new_pin.as_deref(),
            with_recovery_code,
        )
    })
    .await
}

#[tauri::command]
pub async fn delete_profile(
    state: State<'_, AppState>,
    id: String,
    confirm_name: String,
    current_pin: Option<String>,
) -> Result<(), String> {
    blocking(&state.db, move |db| {
        db.delete_profile(&id, &confirm_name, current_pin.as_deref())
    })
    .await
}

#[tauri::command]
pub async fn unlock_profile(
    state: State<'_, AppState>,
    id: String,
    pin: Option<String>,
) -> Result<(), String> {
    blocking(&state.db, move |db| {
        db.unlock_profile(&id, pin.as_deref()).map(drop)
    })
    .await?;
    state.recommender.invalidate_shelves_cache();
    Ok(())
}

#[tauri::command]
pub async fn recover_profile(
    state: State<'_, AppState>,
    id: String,
    recovery_code: String,
    new_pin: Option<String>,
) -> Result<(), String> {
    blocking(&state.db, move |db| {
        db.recover_profile(&id, &recovery_code, new_pin.as_deref())
            .map(drop)
    })
    .await?;
    state.recommender.invalidate_shelves_cache();
    Ok(())
}

#[tauri::command]
pub async fn lock_session(app: tauri::AppHandle, state: State<'_, AppState>) -> Result<(), String> {
    if let Some(player) = app.get_webview_window("vegaplay") {
        let _ = player.destroy();
    }
    state.db.lock_session();
    state.recommender.invalidate_shelves_cache();
    Ok(())
}

#[tauri::command]
pub async fn app_backgrounded(state: State<'_, AppState>) -> Result<(), String> {
    state.db.app_backgrounded();
    Ok(())
}

#[tauri::command]
pub async fn app_foregrounded(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    playback_active: bool,
) -> Result<bool, String> {
    let locked = state.db.app_foregrounded(playback_active);
    if locked {
        if let Some(player) = app.get_webview_window("vegaplay") {
            let _ = player.destroy();
        }
    }
    Ok(locked)
}

/// Binds later progress saves to the viewer who is unlocked right now.
#[tauri::command]
pub async fn begin_playback(state: State<'_, AppState>) -> Result<String, String> {
    state.db.begin_playback().map_err(text)
}

#[tauri::command]
pub async fn get_history(
    state: State<'_, AppState>,
    limit: usize,
    offset: usize,
) -> Result<Vec<WatchProgress>, String> {
    state.db.history(limit, offset).map_err(text)
}

#[tauri::command]
pub async fn get_title_progress(
    state: State<'_, AppState>,
    ott: String,
    title_id: String,
) -> Result<HashMap<String, WatchProgress>, String> {
    state.db.title_progress(&ott, &title_id).map_err(text)
}

#[tauri::command]
pub async fn remove_from_history(
    state: State<'_, AppState>,
    ott: String,
    title_id: String,
) -> Result<(), String> {
    state
        .db
        .remove_from_history(&ott, &title_id)
        .map_err(text)?;
    state.recommender.invalidate_shelves_cache();
    Ok(())
}

#[tauri::command]
pub async fn clear_history(state: State<'_, AppState>) -> Result<(), String> {
    state.db.clear_history().map_err(text)?;
    state.recommender.invalidate_shelves_cache();
    Ok(())
}

/// Returns a `data:image/jpeg` thumbnail that is stored as the avatar; the link is discarded.
#[tauri::command]
pub async fn preview_avatar(url: String) -> Result<String, String> {
    mirror_core::profile_images::preview(url).await
}
