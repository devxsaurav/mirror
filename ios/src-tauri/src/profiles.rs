//! Profile picker, PIN and History commands.

use std::collections::HashMap;
use std::sync::Arc;

use mirror_core::db::{
    AppDb, CreatedProfile, DbError, NewProfile, ProfileSession, ProfileState, ProfileSummary,
    WatchProgress,
};
use tauri::{AppHandle, Emitter, Manager, State};
use tauri_plugin_mirror_player::MirrorPlayerExt;

use crate::AppState;

/// Tells the WebView its viewer was locked while the app was away.
const RELOCKED_EVENT: &str = "mirror-profile-relocked";

/// PIN work runs Argon2id, which must stay off the UI thread.
async fn blocking<T: Send + 'static>(
    db: &Arc<AppDb>,
    work: impl FnOnce(&AppDb) -> Result<T, DbError> + Send + 'static,
) -> Result<T, String> {
    let db = Arc::clone(db);
    tokio::task::spawn_blocking(move || work(&db))
        .await
        .map_err(|e| e.to_string())?
        .map_err(|e| e.to_string())
}

#[tauri::command]
pub async fn profile_state(state: State<'_, AppState>) -> Result<ProfileState, String> {
    state.db.profile_state().map_err(|e| e.to_string())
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
        db.update_profile(&id, current_pin.as_deref(), name.as_deref(), avatar_id.as_deref())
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
) -> Result<ProfileSession, String> {
    blocking(&state.db, move |db| db.unlock_profile(&id, pin.as_deref())).await
}

#[tauri::command]
pub async fn recover_profile(
    state: State<'_, AppState>,
    id: String,
    recovery_code: String,
    new_pin: Option<String>,
) -> Result<ProfileSession, String> {
    blocking(&state.db, move |db| {
        db.recover_profile(&id, &recovery_code, new_pin.as_deref())
    })
    .await
}

/// Closes the player before ending the session, so its final position reaches the outgoing viewer.
#[tauri::command]
pub async fn lock_profile(app: AppHandle, state: State<'_, AppState>) -> Result<(), String> {
    if let Err(err) = app.mirror_player().close_async().await {
        tracing::warn!("failed to close player before switching profiles: {err}");
    }
    if let Ok(mut skips) = state.native_skip_session.lock() {
        *skips = None;
    }
    state.presence.clear();
    state.db.lock_session();
    Ok(())
}

/// Runs when iOS makes the app active again. The paused player may still be on screen, where the
/// WebView can't act, so a relock closes it here before the privacy cover lifts.
pub async fn resume_from_background(app: AppHandle) {
    // Native and WebView notifications may overlap while the player is closing.
    static RESUME: tokio::sync::Mutex<()> = tokio::sync::Mutex::const_new(());
    let _resume = RESUME.lock().await;
    let state = app.state::<AppState>();
    if state.presence.foreground(&*state.db) {
        if let Err(err) = app.emit(RELOCKED_EVENT, ()) {
            tracing::warn!("failed to announce the profile relock: {err}");
        }
        if let Err(err) = lock_profile(app.clone(), app.state::<AppState>()).await {
            tracing::warn!("failed to close the player after relocking: {err}");
        }
    }
    if let Err(err) = app.mirror_player().reveal_privacy_cover_async().await {
        tracing::warn!("failed to lift the privacy cover: {err}");
    }
}

/// Returns true when no viewer is unlocked any more.
#[tauri::command]
pub async fn profile_app_foregrounded(
    app: AppHandle,
    state: State<'_, AppState>,
) -> Result<bool, String> {
    // WebView visibility may arrive before didBecomeActive. Whichever wins must also
    // close a paused player before revealing the underlying screen.
    resume_from_background(app).await;
    Ok(state.db.current_session().is_none())
}

#[tauri::command]
pub async fn set_privacy_cover(app: AppHandle, enabled: bool) -> Result<(), String> {
    app.mirror_player()
        .set_privacy_cover_async(enabled)
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
pub async fn preview_profile_image(url: String) -> Result<String, String> {
    mirror_core::profile_images::preview(url).await
}

#[tauri::command]
pub async fn get_history(
    state: State<'_, AppState>,
    limit: u32,
    offset: u32,
) -> Result<Vec<WatchProgress>, String> {
    state
        .db
        .history(limit as _, offset as _)
        .map_err(|e| e.to_string())
}

#[tauri::command]
pub async fn get_title_progress(
    state: State<'_, AppState>,
    ott: String,
    title_id: String,
) -> Result<HashMap<String, WatchProgress>, String> {
    state
        .db
        .title_progress(&ott, &title_id)
        .map_err(|e| e.to_string())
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
        .map_err(|e| e.to_string())?;
    state.recommender.invalidate_shelves_cache();
    Ok(())
}

#[tauri::command]
pub async fn clear_history(state: State<'_, AppState>) -> Result<(), String> {
    state.db.clear_history().map_err(|e| e.to_string())?;
    state.recommender.invalidate_shelves_cache();
    Ok(())
}
