pub mod device_name;
pub mod events_tauri;
pub mod playback_progress;

use std::collections::{HashMap, HashSet};
use std::sync::{Arc, Mutex};

use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use base64::Engine;
use chrono::Utc;
use serde::{Deserialize, Serialize};
use tauri::{Manager, State};

use mirror_core::cache::{CacheStats, ImageCache};
use mirror_core::capabilities::PlatformCapabilities;
use mirror_core::db::{
    AppDb, AppSettings, DownloadRecord, SkipRange, TasteStats, TrackPref, WatchProgress,
    WatchlistItem,
};
use mirror_core::device::DeviceNameProvider;
use mirror_core::downloader::{
    DownloadManager, EnqueueDownloadRequest, NoRemuxHlsRemuxer, Remuxer,
};
use mirror_core::events::EventSink;
use mirror_core::metadata::{fetch_tmdb_metadata, EnrichedMetadata};
use mirror_core::netmirror::{
    token_issued_at, EpisodePage, Home, NetMirrorClient, NetMirrorError, Ott, SearchItem,
    TitleDetail, TokenStatus,
};
use mirror_core::proxy::{start_proxy_server_with_config, ProxyConfig, ProxyState, StreamSession};
use mirror_core::recommend::embedder::SemanticModelStatus;
use mirror_core::recommend::{
    DiscoverShelf, Recommender, TitleRecommendRequest, TitleRecommendationsResponse,
};
use mirror_core::resume::{
    resolve_resume_target_from_db, resolve_series_primary_cta_from_db,
    save_progress_and_spawn_up_next, CachedEpisodeSource, ResolveResumeRequest,
    ResolveSeriesCtaRequest, ResolvedPlaybackTarget, SeriesPrimaryCta,
};
use tauri_plugin_mirror_player::MirrorPlayerExt;

use crate::device_name::IosDeviceNameProvider;
use crate::events_tauri::TauriEventSink;
use crate::playback_progress::persist_native_player_event;

pub struct AppState {
    pub client: Arc<NetMirrorClient>,
    pub db: Arc<AppDb>,
    pub images: Arc<ImageCache>,
    pub proxy: ProxyState,
    pub downloader: Arc<DownloadManager>,
    pub recommender: Arc<Recommender>,
    pub event_sink: Arc<dyn EventSink>,
    pub device_name: Arc<dyn DeviceNameProvider>,
    pub prefetch_inflight: Arc<Mutex<HashSet<String>>>,
    pub up_next_inflight: Arc<Mutex<HashSet<String>>>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DependencyStatus {
    pub platform: String,
    pub ffmpeg_available: bool,
    pub ffmpeg_path: Option<String>,
    pub mpv_available: bool,
    pub mpv_path: Option<String>,
    pub embedded_codecs_ready: bool,
    pub can_auto_install_ffmpeg: bool,
    pub can_auto_install_mpv: bool,
    pub managed_bin_dir: String,
}

fn ios_dependency_status() -> DependencyStatus {
    DependencyStatus {
        platform: "ios".to_string(),
        ffmpeg_available: false,
        ffmpeg_path: None,
        mpv_available: false,
        mpv_path: None,
        embedded_codecs_ready: true,
        can_auto_install_ffmpeg: false,
        can_auto_install_mpv: false,
        managed_bin_dir: String::new(),
    }
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct BootstrapInfo {
    pub current_version: String,
    pub proxy_base_url: String,
    pub token_status: TokenStatus,
    pub settings: AppSettings,
    pub mpv_available: bool,
    pub ffmpeg_available: bool,
    pub embedded_codecs_ready: bool,
    pub dependencies: DependencyStatus,
    pub cache_stats: CacheStats,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TitleBundle {
    pub detail: TitleDetail,
    pub progress: HashMap<String, WatchProgress>,
    pub in_watchlist: bool,
    pub track_pref: Option<TrackPref>,
    pub skip_range: Option<SkipRange>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PlaybackSession {
    pub session_id: String,
    pub proxy_master_url: String,
    pub direct_url: String,
    pub referer: String,
    pub title: String,
    pub ep: String,
    pub ep_title: String,
}

fn build_token_status(db: &AppDb) -> TokenStatus {
    match db.get_token().ok().flatten() {
        Some(tok) => {
            let issued = token_issued_at(&tok);
            let age_hours = issued.map(|ts| {
                let now = Utc::now().timestamp();
                ((now - ts).max(0) as f64) / 3600.0
            });
            TokenStatus {
                has_token: true,
                issued_at: issued,
                age_hours,
            }
        }
        None => TokenStatus {
            has_token: false,
            issued_at: None,
            age_hours: None,
        },
    }
}

/// Returns the capability matrix for the iOS shell so `@mirror/client` and shared UI
/// hide desktop-only features (cast, mpv, ffmpeg auto-install, in-app auto-updater).
pub fn ios_platform_capabilities() -> PlatformCapabilities {
    PlatformCapabilities::ios()
}

#[tauri::command]
async fn platform_capabilities() -> PlatformCapabilities {
    ios_platform_capabilities()
}

#[tauri::command]
async fn get_bootstrap(state: State<'_, AppState>) -> Result<BootstrapInfo, String> {
    let settings = state.db.get_settings().map_err(|e| e.to_string())?;
    let images = Arc::clone(&state.images);
    let cache_stats = tokio::task::spawn_blocking(move || images.stats())
        .await
        .map_err(|e| e.to_string())?;
    let dependencies = ios_dependency_status();
    Ok(BootstrapInfo {
        current_version: env!("CARGO_PKG_VERSION").to_string(),
        proxy_base_url: state.proxy.base_url(),
        token_status: build_token_status(&state.db),
        settings,
        mpv_available: false,
        ffmpeg_available: false,
        embedded_codecs_ready: true,
        dependencies,
        cache_stats,
    })
}

#[tauri::command]
async fn check_dependencies() -> Result<DependencyStatus, String> {
    Ok(ios_dependency_status())
}

#[tauri::command]
async fn get_home(
    state: State<'_, AppState>,
    ott: String,
    force_refresh: Option<bool>,
) -> Result<Home, String> {
    let parsed = Ott::from_str_opt(&ott).ok_or_else(|| format!("invalid OTT: {ott}"))?;
    let cache_key = format!("home:{}", parsed.as_str());
    if !force_refresh.unwrap_or(false) {
        if let Ok(Some(raw)) = state.db.get_catalog_cache(&cache_key) {
            if let Ok(home) = serde_json::from_str::<Home>(&raw) {
                return Ok(home);
            }
        }
    }
    let home = state.client.home(parsed).await.map_err(|e| e.to_string())?;
    if let Ok(json) = serde_json::to_string(&home) {
        let _ = state.db.set_catalog_cache(&cache_key, &json, 900);
    }
    Ok(home)
}

#[tauri::command]
async fn search_catalog(
    state: State<'_, AppState>,
    ott: String,
    query: String,
) -> Result<Vec<SearchItem>, String> {
    let q = query.trim();
    if q.is_empty() {
        return Ok(Vec::new());
    }
    if ott == "all" {
        return Ok(state.client.search_all(q).await);
    }
    let parsed = Ott::from_str_opt(&ott).ok_or_else(|| format!("invalid OTT: {ott}"))?;
    state
        .client
        .search(parsed, q)
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn get_title(
    state: State<'_, AppState>,
    ott: String,
    id: String,
) -> Result<TitleBundle, String> {
    let parsed = Ott::from_str_opt(&ott).ok_or_else(|| format!("invalid OTT: {ott}"))?;
    let cache_key = format!("title:{}:{}", parsed.as_str(), id);

    let detail = if let Ok(Some(raw)) = state.db.get_catalog_cache(&cache_key) {
        if let Ok(d) = serde_json::from_str::<TitleDetail>(&raw) {
            d
        } else {
            let fresh = state
                .client
                .title(parsed, &id)
                .await
                .map_err(|e| e.to_string())?;
            if let Ok(json) = serde_json::to_string(&fresh) {
                let _ = state.db.set_catalog_cache(&cache_key, &json, 1800);
            }
            fresh
        }
    } else {
        let fresh = state
            .client
            .title(parsed, &id)
            .await
            .map_err(|e| e.to_string())?;
        if let Ok(json) = serde_json::to_string(&fresh) {
            let _ = state.db.set_catalog_cache(&cache_key, &json, 1800);
        }
        fresh
    };

    let progress = state
        .db
        .title_progress(parsed.as_str(), &detail.id)
        .unwrap_or_default();
    let in_watchlist = state
        .db
        .is_in_watchlist(parsed.as_str(), &detail.id)
        .unwrap_or(false);
    let track_pref = state
        .db
        .get_track_pref(parsed.as_str(), &detail.id)
        .ok()
        .flatten();
    let skip_range = state
        .db
        .get_skip_range(parsed.as_str(), &detail.id)
        .ok()
        .flatten();

    Ok(TitleBundle {
        detail,
        progress,
        in_watchlist,
        track_pref,
        skip_range,
    })
}

#[tauri::command]
async fn prefetch_title(state: State<'_, AppState>, ott: String, id: String) -> Result<(), String> {
    let Some(parsed) = Ott::from_str_opt(&ott) else {
        return Ok(());
    };
    let cache_key = format!("title:{}:{}", parsed.as_str(), id);
    if state
        .db
        .get_catalog_cache(&cache_key)
        .ok()
        .flatten()
        .is_some()
    {
        return Ok(());
    }
    if let Ok(mut guard) = state.prefetch_inflight.lock() {
        if !guard.insert(cache_key.clone()) {
            return Ok(());
        }
    }
    let client = Arc::clone(&state.client);
    let db = Arc::clone(&state.db);
    let inflight = Arc::clone(&state.prefetch_inflight);
    tokio::spawn(async move {
        if let Ok(detail) = client.title(parsed, &id).await {
            if let Ok(json) = serde_json::to_string(&detail) {
                let _ = db.set_catalog_cache(&cache_key, &json, 1800);
            }
        }
        if let Ok(mut guard) = inflight.lock() {
            guard.remove(&cache_key);
        }
    });
    Ok(())
}

#[tauri::command]
async fn get_season(
    state: State<'_, AppState>,
    ott: String,
    season_id: String,
    page: i32,
) -> Result<EpisodePage, String> {
    let parsed = Ott::from_str_opt(&ott).ok_or_else(|| format!("invalid OTT: {ott}"))?;
    state
        .client
        .season(parsed, &season_id, page)
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn get_enriched_metadata(
    state: State<'_, AppState>,
    title: String,
    year: String,
    kind: String,
) -> Result<Option<EnrichedMetadata>, String> {
    let settings = state.db.get_settings().unwrap_or_default();
    fetch_tmdb_metadata(
        state.client.http_client(),
        &state.db,
        &settings.tmdb_api_key,
        &title,
        &year,
        &kind,
    )
    .await
}

#[tauri::command]
async fn resolve_playback(
    state: State<'_, AppState>,
    ott: String,
    content_id: String,
) -> Result<PlaybackSession, String> {
    let parsed = Ott::from_str_opt(&ott).ok_or_else(|| format!("invalid OTT: {ott}"))?;
    let token = state
        .db
        .get_token()
        .map_err(|e| e.to_string())?
        .ok_or_else(|| "NO_TOKEN".to_string())?;

    let resolved = state
        .client
        .resolve(parsed, &content_id, &token)
        .await
        .map_err(|e| match e {
            NetMirrorError::NoToken => "NO_TOKEN".to_string(),
            other => other.to_string(),
        })?;

    let (session_id, proxy_master_url) = state
        .proxy
        .register_session(StreamSession {
            ott: parsed,
            content_id,
            master_url: resolved.url.clone(),
            referer: resolved.referer.clone(),
        })
        .await;

    Ok(PlaybackSession {
        session_id,
        proxy_master_url,
        direct_url: resolved.url,
        referer: resolved.referer,
        title: resolved.title,
        ep: resolved.ep,
        ep_title: resolved.ep_title,
    })
}

#[tauri::command]
async fn get_otp_image(state: State<'_, AppState>) -> Result<String, String> {
    let img_url = state.client.otp_image().await.map_err(|e| e.to_string())?;
    let encoded = URL_SAFE_NO_PAD.encode(img_url.as_bytes());
    Ok(format!(
        "{}/img?u={}&nocache=1",
        state.proxy.base_url(),
        encoded
    ))
}

#[tauri::command]
async fn submit_otp(state: State<'_, AppState>, code: String) -> Result<TokenStatus, String> {
    let tok = state
        .client
        .otp_login(&code)
        .await
        .map_err(|e| e.to_string())?;
    state.db.set_token(&tok).map_err(|e| e.to_string())?;
    state.downloader.resume_session_paused().await;
    Ok(build_token_status(&state.db))
}

#[tauri::command]
async fn get_continue_watching(state: State<'_, AppState>) -> Result<Vec<WatchProgress>, String> {
    state.db.continue_watching(24).map_err(|e| e.to_string())
}

#[tauri::command]
async fn save_progress(state: State<'_, AppState>, progress: WatchProgress) -> Result<(), String> {
    let source = Arc::new(CachedEpisodeSource::new(
        Arc::clone(&state.client),
        Arc::clone(&state.db),
    ));
    save_progress_and_spawn_up_next(
        Arc::clone(&state.db),
        source,
        Arc::clone(&state.up_next_inflight),
        Some(Arc::clone(&state.event_sink)),
        &progress,
    )
    .map_err(|e| e.to_string())?;
    state.recommender.invalidate_shelves_cache();
    Ok(())
}

#[tauri::command]
async fn resolve_resume_target(
    state: State<'_, AppState>,
    req: ResolveResumeRequest,
) -> Result<ResolvedPlaybackTarget, String> {
    resolve_resume_target_from_db(&state.db, &req).map_err(|e| e.to_string())
}

#[tauri::command]
async fn resolve_series_primary_cta(
    state: State<'_, AppState>,
    req: ResolveSeriesCtaRequest,
) -> Result<Option<SeriesPrimaryCta>, String> {
    resolve_series_primary_cta_from_db(&state.db, &req).map_err(|e| e.to_string())
}

#[tauri::command]
async fn remove_continue_watching(
    state: State<'_, AppState>,
    ott: String,
    title_id: String,
) -> Result<(), String> {
    state
        .db
        .remove_continue_watching(&ott, &title_id)
        .map_err(|e| e.to_string())?;
    state.recommender.invalidate_shelves_cache();
    Ok(())
}

#[tauri::command]
async fn get_watchlist(state: State<'_, AppState>) -> Result<Vec<WatchlistItem>, String> {
    state.db.list_watchlist().map_err(|e| e.to_string())
}

#[tauri::command]
async fn toggle_watchlist(state: State<'_, AppState>, item: WatchlistItem) -> Result<bool, String> {
    state.db.toggle_watchlist(&item).map_err(|e| e.to_string())
}

#[tauri::command]
async fn save_track_pref(state: State<'_, AppState>, pref: TrackPref) -> Result<(), String> {
    state.db.save_track_pref(&pref).map_err(|e| e.to_string())
}

#[tauri::command]
async fn save_skip_range(state: State<'_, AppState>, range: SkipRange) -> Result<(), String> {
    state.db.save_skip_range(&range).map_err(|e| e.to_string())
}

#[tauri::command]
async fn register_external_subtitle(
    state: State<'_, AppState>,
    content: String,
    is_srt: bool,
) -> Result<String, String> {
    Ok(state.proxy.register_local_subtitle(content, is_srt).await)
}

#[tauri::command]
async fn list_downloads(state: State<'_, AppState>) -> Result<Vec<DownloadRecord>, String> {
    state.db.list_downloads().map_err(|e| e.to_string())
}

#[tauri::command]
async fn enqueue_download(
    state: State<'_, AppState>,
    req: EnqueueDownloadRequest,
) -> Result<DownloadRecord, String> {
    state.downloader.enqueue(req).await
}

#[tauri::command]
async fn enqueue_downloads_batch(
    state: State<'_, AppState>,
    requests: Vec<EnqueueDownloadRequest>,
) -> Result<Vec<DownloadRecord>, String> {
    state.downloader.enqueue_batch(requests).await
}

#[tauri::command]
async fn pause_download(state: State<'_, AppState>, id: String) -> Result<(), String> {
    state.downloader.pause(&id).await
}

#[tauri::command]
async fn resume_download(state: State<'_, AppState>, id: String) -> Result<DownloadRecord, String> {
    state.downloader.resume(&id).await
}

#[tauri::command]
async fn cancel_download(state: State<'_, AppState>, id: String) -> Result<(), String> {
    state.downloader.cancel(&id).await;
    Ok(())
}

#[tauri::command]
async fn delete_download(
    state: State<'_, AppState>,
    id: String,
    delete_file: bool,
) -> Result<(), String> {
    state.downloader.delete(&id, delete_file).await
}

#[tauri::command]
async fn get_settings(state: State<'_, AppState>) -> Result<AppSettings, String> {
    state.db.get_settings().map_err(|e| e.to_string())
}

#[tauri::command]
async fn save_settings(state: State<'_, AppState>, settings: AppSettings) -> Result<(), String> {
    state
        .db
        .save_settings(&settings)
        .map_err(|e| e.to_string())?;
    state
        .client
        .update_api_config(settings.api_config.normalized());
    Ok(())
}

#[tauri::command]
async fn get_cache_stats(state: State<'_, AppState>) -> Result<CacheStats, String> {
    Ok(state.images.stats())
}

#[tauri::command]
async fn clear_caches(state: State<'_, AppState>) -> Result<CacheStats, String> {
    state.images.clear()?;
    state.db.clear_catalog_cache().map_err(|e| e.to_string())?;
    state.recommender.invalidate_all_caches();
    Ok(state.images.stats())
}

#[tauri::command]
async fn check_connectivity(state: State<'_, AppState>) -> Result<bool, String> {
    let base_url = state.client.base_url();
    let resp = tokio::time::timeout(
        std::time::Duration::from_secs(3),
        state.client.http_client().head(base_url).send(),
    )
    .await;
    Ok(matches!(resp, Ok(Ok(_))))
}

#[tauri::command]
async fn get_title_recommendations(
    state: State<'_, AppState>,
    req: TitleRecommendRequest,
) -> Result<TitleRecommendationsResponse, String> {
    state.recommender.recommend_for_title(req).await
}

#[tauri::command]
async fn get_saved_title_ratings(
    state: State<'_, AppState>,
    ott: String,
    title_id: String,
) -> Result<HashMap<String, i32>, String> {
    state
        .db
        .get_title_aspect_ratings(&ott, &title_id)
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn reset_title_ratings(
    state: State<'_, AppState>,
    ott: String,
    title_id: String,
) -> Result<(), String> {
    state.recommender.clear_title_ratings(&ott, &title_id)
}

#[tauri::command]
async fn dismiss_recommendation(
    state: State<'_, AppState>,
    imdb_id: String,
    title: String,
    ott: String,
    title_id: String,
    top_aspect: String,
) -> Result<(), String> {
    state
        .recommender
        .dismiss_title(&imdb_id, &title, &ott, &title_id, &top_aspect)
}

#[tauri::command]
async fn record_recommendation_open(
    state: State<'_, AppState>,
    imdb_id: String,
    ott: String,
    title_id: String,
    top_aspect: String,
) -> Result<(), String> {
    state
        .recommender
        .record_open_feedback(&imdb_id, &ott, &title_id, &top_aspect)
}

#[tauri::command]
async fn get_discover_shelves(state: State<'_, AppState>) -> Result<Vec<DiscoverShelf>, String> {
    state.recommender.discover_shelves().await
}

#[tauri::command]
async fn get_taste_stats(state: State<'_, AppState>) -> Result<TasteStats, String> {
    state.recommender.taste_stats()
}

#[tauri::command]
async fn clear_taste_history(state: State<'_, AppState>) -> Result<TasteStats, String> {
    state.recommender.clear_taste_history()
}

#[tauri::command]
async fn get_semantic_model_status(
    state: State<'_, AppState>,
) -> Result<SemanticModelStatus, String> {
    Ok(state.recommender.semantic_model_status())
}

#[tauri::command]
async fn download_semantic_model(
    state: State<'_, AppState>,
) -> Result<SemanticModelStatus, String> {
    state.recommender.download_semantic_model().await
}

#[tauri::command]
async fn get_system_theme() -> Option<serde_json::Value> {
    None
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    tracing_subscriber::fmt()
        .with_env_filter(
            tracing_subscriber::EnvFilter::try_from_default_env()
                .unwrap_or_else(|_| "mirror_ios_lib=info,mirror_core=info".into()),
        )
        .init();

    tauri::Builder::default()
        .plugin(tauri_plugin_mirror_player::init())
        .setup(|app| {
            let data_dir = app
                .path()
                .app_data_dir()
                .unwrap_or_else(|_| std::env::temp_dir().join("mirror-ios-data"));
            let cache_dir = app
                .path()
                .app_cache_dir()
                .unwrap_or_else(|_| std::env::temp_dir().join("mirror-ios-cache"));
            let default_download_dir = app
                .path()
                .document_dir()
                .ok()
                .unwrap_or_else(|| data_dir.clone())
                .join("Downloads");

            let db = Arc::new(
                AppDb::open(&data_dir.join("netmirror.db"))
                    .expect("failed to open sqlite database")
                    .with_default_download_dir(default_download_dir.to_string_lossy().to_string()),
            );
            let initial_api_cfg = db.get_settings().map(|s| s.api_config).unwrap_or_default();
            let client = Arc::new(NetMirrorClient::with_api_config(initial_api_cfg));
            let images = Arc::new(ImageCache::new(
                cache_dir.join("images"),
                client.stream_client().clone(),
            ));

            let event_sink: Arc<dyn EventSink> =
                Arc::new(TauriEventSink::new(app.handle().clone()));
            let device_name: Arc<dyn DeviceNameProvider> = Arc::new(IosDeviceNameProvider);

            let mut proxy_cfg = ProxyConfig::default()
                .with_allowed_origins([
                    "tauri://localhost",
                    "http://tauri.localhost",
                    "https://tauri.localhost",
                    "http://localhost:1422",
                    "http://127.0.0.1:1422",
                ])
                .with_event_sink(Arc::clone(&event_sink));
            if let Ok(dev_host) = std::env::var("TAURI_DEV_HOST") {
                proxy_cfg = proxy_cfg.with_dev_host(&dev_host);
            }

            let recommender = Arc::new(Recommender::new(
                Arc::clone(&client),
                Arc::clone(&db),
                &data_dir,
            ));

            let proxy = tauri::async_runtime::block_on(async {
                start_proxy_server_with_config(
                    Arc::clone(&client),
                    Arc::clone(&db),
                    Arc::clone(&images),
                    proxy_cfg,
                )
                .await
                .expect("failed to start local proxy server")
            });

            let remuxer: Arc<dyn Remuxer> = Arc::new(NoRemuxHlsRemuxer);
            let downloader = Arc::new(DownloadManager::new(
                Arc::clone(&db),
                Arc::clone(&client),
                proxy.clone(),
                remuxer,
                Arc::clone(&event_sink),
            ));

            let up_next_inflight = Arc::new(Mutex::new(HashSet::new()));

            // Hook native AVPlayer progress & ended events directly into core watch_progress + Up Next
            let db_hook = Arc::clone(&db);
            let client_hook = Arc::clone(&client);
            let rec_hook = Arc::clone(&recommender);
            let inflight_hook = Arc::clone(&up_next_inflight);
            let sink_hook = Arc::clone(&event_sink);
            app.mirror_player().set_event_handler(Arc::new(move |ev| {
                persist_native_player_event(
                    &db_hook,
                    &client_hook,
                    &rec_hook,
                    &inflight_hook,
                    &sink_hook,
                    ev,
                );
            }));

            let images_warm = Arc::clone(&images);
            let db_prune = Arc::clone(&db);
            tauri::async_runtime::spawn_blocking(move || {
                let _ = images_warm.stats();
                let _ = db_prune.prune_expired_catalog_cache();
            });

            tracing::info!("Mirror iOS initialized on {}", device_name.client_name());

            app.manage(AppState {
                client,
                db,
                images,
                proxy,
                downloader,
                recommender,
                event_sink,
                device_name,
                prefetch_inflight: Arc::new(Mutex::new(HashSet::new())),
                up_next_inflight,
            });

            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            platform_capabilities,
            get_bootstrap,
            get_home,
            search_catalog,
            get_title,
            prefetch_title,
            get_season,
            get_enriched_metadata,
            resolve_playback,
            get_otp_image,
            submit_otp,
            get_continue_watching,
            save_progress,
            resolve_resume_target,
            resolve_series_primary_cta,
            remove_continue_watching,
            get_watchlist,
            toggle_watchlist,
            save_track_pref,
            save_skip_range,
            register_external_subtitle,
            list_downloads,
            enqueue_download,
            enqueue_downloads_batch,
            pause_download,
            resume_download,
            cancel_download,
            delete_download,
            get_settings,
            save_settings,
            get_cache_stats,
            clear_caches,
            check_connectivity,
            check_dependencies,
            get_title_recommendations,
            get_saved_title_ratings,
            reset_title_ratings,
            dismiss_recommendation,
            record_recommendation_open,
            get_discover_shelves,
            get_taste_stats,
            clear_taste_history,
            get_semantic_model_status,
            download_semantic_model,
            get_system_theme,
        ])
        .run(tauri::generate_context!())
        .expect("error while running Mirror iOS application");
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ios_capabilities_match_sideload_contract() {
        let caps = ios_platform_capabilities();
        assert_eq!(caps.platform, "ios");
        assert!(!caps.cast);
        assert!(!caps.mpv);
        assert!(caps.native_player);
        assert!(caps.downloads);
        assert_eq!(caps.download_mode, "hls-segments");
        assert!(!caps.auto_update);
        assert!(!caps.ffmpeg_install);
        assert!(caps.pip);
        assert!(caps.airplay);
        assert!(caps.background_audio);
    }

    #[test]
    fn ios_dependency_status_reports_no_ffmpeg_or_mpv() {
        let deps = ios_dependency_status();
        assert_eq!(deps.platform, "ios");
        assert!(!deps.ffmpeg_available);
        assert!(!deps.mpv_available);
        assert!(deps.embedded_codecs_ready);
        assert!(!deps.can_auto_install_ffmpeg);
        assert!(!deps.can_auto_install_mpv);
    }
}
