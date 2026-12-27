mod vegaplay;
#[cfg(desktop)]
#[cfg(desktop)]
mod host;
pub mod deps;
pub mod device_name;
#[cfg(desktop)]
pub mod discord;
pub mod events_tauri;
pub mod profiles;
#[cfg(desktop)]
pub mod media_controls;
#[cfg(desktop)]
pub mod player_mpv;
#[cfg(desktop)]
pub mod remux_ffmpeg;
pub mod theme;
pub mod updater;

use std::collections::{HashMap, HashSet};
use std::sync::{Arc, Mutex};

use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use base64::Engine;
use chrono::Utc;
use serde::Serialize;
use tauri::{AppHandle, Manager, State};

use mirror_core::anime::{
    parse_episode_id, AnimeProviderInfo, AnimeService, AnimeSkipTimesRequest,
    ExternalSubtitleTrack, MalBatchMapResponse, ResolveAnimePlaybackRequest, SkipRanges,
};
use mirror_core::cache::{CacheStats, ImageCache};
use mirror_core::cast::{
    CastControlRequest, CastPairingPayload, CastPlayRequest, CastProbeResponse, CastSnapshot,
    DesktopCastManager, SavedTvDevice, DEFAULT_PORT as CAST_DEFAULT_PORT,
};
use mirror_core::db::{
    AppDb, AppSettings, DownloadRecord, SkipRange, TasteStats, TrackPref, WatchProgress,
    WatchlistItem,
};
use mirror_core::discovery::{DiscoveryMode, DiscoveryMovie, DiscoveryService, ImdbTitleKind};
use mirror_core::downloader::{DownloadManager, EnqueueDownloadRequest, Remuxer};
use mirror_core::events::EventSink;
use mirror_core::metadata::{fetch_tmdb_metadata, EnrichedMetadata};
use mirror_core::netmirror::{
    token_issued_at, EpisodePage, Home, NetMirrorClient, NetMirrorError, Ott, SearchItem,
    TitleDetail, TokenStatus,
};
use mirror_core::tracks::starting_height;
use mirror_core::proxy::{
    PlayableVariant,
    start_proxy_server_with_config, ProxyConfig, ProxyExternalSubtitle, ProxyState, StreamSession,
};
use mirror_core::recommend::embedder::SemanticModelStatus;
use mirror_core::recommend::{
    DiscoverShelf, Recommender, TitleRecommendRequest, TitleRecommendationsResponse,
};
use mirror_core::resume::{
    resolve_resume_target_from_db, resolve_series_primary_cta_from_db,
    save_progress_and_spawn_up_next, CachedEpisodeSource, ResolveResumeRequest,
    ResolveSeriesCtaRequest, ResolvedPlaybackTarget, SeriesPrimaryCta,
};

use crate::device_name::DesktopDeviceNameProvider;
use crate::events_tauri::TauriEventSink;

#[cfg(desktop)]
use crate::deps::{inspect_dependencies, DependencyStatus};
#[cfg(desktop)]
use crate::discord::DiscordManager;
#[cfg(desktop)]
use crate::media_controls::OsMediaControls;
#[cfg(desktop)]
use crate::player_mpv::{MpvLaunchRequest, MpvManager};
#[cfg(desktop)]
use crate::remux_ffmpeg::FfmpegRemuxer;

#[cfg(not(desktop))]
#[derive(Debug, Clone, Serialize, serde::Deserialize)]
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

#[cfg(not(desktop))]
fn inspect_dependencies() -> DependencyStatus {
    DependencyStatus {
        platform: std::env::consts::OS.to_string(),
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

#[cfg(not(desktop))]
#[derive(Debug, Clone, Serialize, serde::Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MpvLaunchRequest {
    pub url: String,
}

pub struct AppState {
    pub client: Arc<NetMirrorClient>,
    pub anime: Arc<AnimeService>,
    pub db: Arc<AppDb>,
    pub images: Arc<ImageCache>,
    pub proxy: ProxyState,
    #[cfg(desktop)]
    pub mpv: Arc<MpvManager>,
    pub downloader: Arc<DownloadManager>,
    #[cfg(desktop)]
    pub media_controls: Arc<OsMediaControls>,
    #[cfg(desktop)]
    pub discord: Arc<DiscordManager>,
    pub recommender: Arc<Recommender>,
    pub discovery: Arc<DiscoveryService>,
    pub pending_update: Arc<updater::PendingUpdateState>,
    pub cast: Arc<DesktopCastManager>,
    pub event_sink: Arc<dyn EventSink>,
    pub prefetch_inflight: Arc<Mutex<HashSet<String>>>,
    pub up_next_inflight: Arc<Mutex<HashSet<String>>>,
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
    #[serde(skip_serializing_if = "Option::is_none")]
    pub mime_type: Option<String>,
    #[serde(default, skip_serializing_if = "HashMap::is_empty")]
    pub headers: HashMap<String, String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub subtitles: Vec<ExternalSubtitleTrack>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub provider: Option<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub available_providers: Vec<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub failed_providers: Vec<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub skip_ranges: Option<SkipRanges>,
    /// Quality `proxy_master_url` starts with, when the source offers separate files.
    #[serde(default, skip_serializing_if = "is_zero")]
    pub height: u32,
    /// The same video at every available quality, highest first.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub variants: Vec<PlayableVariant>,
}

fn is_zero(n: &u32) -> bool {
    *n == 0
}

async fn resolve_and_register_anime(
    anime: &AnimeService,
    proxy: &ProxyState,
    content_id: &str,
    provider: Option<&str>,
    exclude_providers: &[String],
) -> Result<PlaybackSession, String> {
    let (_, _, ep_num) = parse_episode_id(content_id).map_err(|e| e.to_string())?;
    let (media, mut stream) = anime
        .resolve_with_options(content_id, provider, exclude_providers)
        .await
        .map_err(|e| e.to_string())?;
    // Separate files can't adapt on their own, so start at what the connection can carry.
    let heights: Vec<u32> = stream.variants.iter().map(|v| v.height).collect();
    if let Some(h) = starting_height(&heights, proxy.speed.bits_per_sec()) {
        stream.select_variant(Some(h));
    }

    let proxy_ext_subs: Vec<ProxyExternalSubtitle> = stream
        .subtitles
        .iter()
        .map(|s| ProxyExternalSubtitle {
            url: s.url.clone(),
            label: s.label.clone(),
            language: s.language.clone(),
            mime_type: s.mime_type.clone(),
            is_default: s.default,
        })
        .collect();
    let inline_skips = (!stream.skip_ranges.is_empty()).then_some(stream.skip_ranges.clone());

    let (session_id, proxy_master_url) = proxy
        .register_session(StreamSession {
            ott: Ott::Anime,
            content_id: content_id.to_string(),
            master_url: stream.url.clone(),
            referer: stream.referer.clone(),
            headers: stream.headers.clone(),
            mime_type: stream.mime_type.clone(),
            external_subtitles: proxy_ext_subs,
            provider: Some(stream.provider.clone()),
            chapter_url: stream.chapter_url.clone(),
            skip_ranges: inline_skips.clone(),
            variants: stream.variants.clone(),
        })
        .await;
    let variants = proxy.variant_urls(&session_id, &stream.variants);

    let subtitles: Vec<ExternalSubtitleTrack> = stream
        .subtitles
        .into_iter()
        .map(|s| ExternalSubtitleTrack {
            url: proxy.proxy_subtitle_url(&session_id, &s.url),
            direct_url: s.url,
            label: s.label,
            language: s.language,
            mime_type: "text/vtt".to_string(),
            default: s.default,
        })
        .collect();

    let available_providers: Vec<String> = anime
        .providers_info()
        .into_iter()
        .filter(|p| p.configured)
        .map(|p| p.name)
        .collect();

    Ok(PlaybackSession {
        session_id,
        proxy_master_url,
        direct_url: stream.url,
        referer: stream.referer,
        title: media.name(),
        ep: format!("Episode {ep_num}"),
        ep_title: format!("Episode {ep_num}"),
        mime_type: Some(stream.mime_type),
        headers: stream.headers,
        subtitles,
        provider: Some(stream.provider),
        available_providers,
        failed_providers: stream.failed_providers,
        skip_ranges: inline_skips,
        height: stream.height,
        variants,
    })
}

fn interleave_search_results(primary: Vec<SearchItem>, secondary: Vec<SearchItem>) -> Vec<SearchItem> {
    let mut out = Vec::with_capacity(primary.len() + secondary.len());
    let mut a = primary.into_iter();
    let mut b = secondary.into_iter();
    loop {
        let mut pushed = false;
        for _ in 0..3 {
            if let Some(item) = a.next() {
                out.push(item);
                pushed = true;
            }
        }
        if let Some(item) = b.next() {
            out.push(item);
            pushed = true;
        }
        if !pushed {
            break;
        }
    }
    out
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

#[tauri::command]
fn platform_capabilities() -> mirror_core::capabilities::PlatformCapabilities {
    mirror_core::capabilities::PlatformCapabilities::desktop()
}

#[tauri::command]
async fn get_bootstrap(state: State<'_, AppState>) -> Result<BootstrapInfo, String> {
    let settings = state.db.get_settings().map_err(|e| e.to_string())?;
    let images = Arc::clone(&state.images);
    let (dependencies, cache_stats) =
        tokio::task::spawn_blocking(move || (inspect_dependencies(), images.stats()))
            .await
            .map_err(|e| e.to_string())?;
    Ok(BootstrapInfo {
        current_version: env!("CARGO_PKG_VERSION").to_string(),
        proxy_base_url: state.proxy.base_url(),
        token_status: build_token_status(&state.db),
        settings,
        mpv_available: dependencies.mpv_available,
        ffmpeg_available: dependencies.ffmpeg_available,
        embedded_codecs_ready: dependencies.embedded_codecs_ready,
        dependencies,
        cache_stats,
    })
}

#[tauri::command]
async fn check_dependencies() -> Result<DependencyStatus, String> {
    tokio::task::spawn_blocking(inspect_dependencies)
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn install_ffmpeg(
    app: AppHandle,
    state: State<'_, AppState>,
) -> Result<DependencyStatus, String> {
    #[cfg(desktop)]
    {
        deps::install_ffmpeg(&app, &state.client).await
    }
    #[cfg(not(desktop))]
    {
        let _ = (app, state);
        Err("ffmpeg auto-install is not supported on this platform".to_string())
    }
}

#[tauri::command]
async fn install_mpv(app: AppHandle) -> Result<DependencyStatus, String> {
    #[cfg(desktop)]
    {
        deps::install_mpv(&app).await
    }
    #[cfg(not(desktop))]
    {
        let _ = app;
        Err("mpv is not supported on this platform".to_string())
    }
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
    let home = if parsed.is_anime() {
        state.anime.home().await.map_err(|e| e.to_string())?
    } else {
        state.client.home(parsed).await.map_err(|e| e.to_string())?
    };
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
        let (netmirror_items, anime_items) =
            tokio::join!(state.client.search_all(q), state.anime.search(q));
        return Ok(interleave_search_results(
            netmirror_items,
            anime_items.unwrap_or_default(),
        ));
    }
    let parsed = Ott::from_str_opt(&ott).ok_or_else(|| format!("invalid OTT: {ott}"))?;
    if parsed.is_anime() {
        return state.anime.search(q).await.map_err(|e| e.to_string());
    }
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
            let fresh = if parsed.is_anime() {
                state.anime.title(&id).await.map_err(|e| e.to_string())?
            } else {
                state
                    .client
                    .title(parsed, &id)
                    .await
                    .map_err(|e| e.to_string())?
            };
            if let Ok(json) = serde_json::to_string(&fresh) {
                let _ = state.db.set_catalog_cache(&cache_key, &json, 1800);
            }
            fresh
        }
    } else {
        let fresh = if parsed.is_anime() {
            state.anime.title(&id).await.map_err(|e| e.to_string())?
        } else {
            state
                .client
                .title(parsed, &id)
                .await
                .map_err(|e| e.to_string())?
        };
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
    let anime = Arc::clone(&state.anime);
    let db = Arc::clone(&state.db);
    let inflight = Arc::clone(&state.prefetch_inflight);
    tokio::spawn(async move {
        let fetched = if parsed.is_anime() {
            anime.title(&id).await.ok()
        } else {
            client.title(parsed, &id).await.ok()
        };
        if let Some(detail) = fetched {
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
    if parsed.is_anime() {
        return state
            .anime
            .season(&season_id, page)
            .await
            .map_err(|e| e.to_string());
    }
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
async fn get_discovery_movies(
    state: State<'_, AppState>,
    mode: DiscoveryMode,
    genre: Option<String>,
    force_refresh: Option<bool>,
) -> Result<Vec<DiscoveryMovie>, String> {
    state
        .discovery
        .get_discovery_movies(mode, genre.as_deref(), force_refresh.unwrap_or(false))
        .await
}

#[tauri::command]
async fn get_movie_imdb_rating(
    state: State<'_, AppState>,
    title: String,
    year: String,
) -> Result<Option<f64>, String> {
    Ok(state.discovery.get_movie_imdb_rating(&title, &year).await)
}

#[tauri::command]
async fn get_title_cast(
    state: State<'_, AppState>,
    title: String,
    year: String,
    kind: String,
) -> Result<Vec<mirror_core::discovery::CastMember>, String> {
    let Some(kind) = ImdbTitleKind::from_str_opt(&kind) else {
        return Ok(vec![]);
    };
    Ok(state.discovery.title_cast(&title, &year, kind).await)
}

#[tauri::command]
async fn get_title_imdb_rating(
    state: State<'_, AppState>,
    title: String,
    year: String,
    kind: String,
) -> Result<Option<f64>, String> {
    let Some(parsed_kind) = ImdbTitleKind::from_str_opt(&kind) else {
        return Ok(None);
    };
    Ok(state
        .discovery
        .get_title_imdb_rating(&title, &year, parsed_kind)
        .await)
}

#[tauri::command]
async fn resolve_playback(
    state: State<'_, AppState>,
    ott: String,
    content_id: String,
) -> Result<PlaybackSession, String> {
    let parsed = Ott::from_str_opt(&ott).ok_or_else(|| format!("invalid OTT: {ott}"))?;
    if parsed.is_anime() {
        return resolve_and_register_anime(&state.anime, &state.proxy, &content_id, None, &[]).await;
    }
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
        .register_session(StreamSession::netmirror(
            parsed,
            content_id,
            resolved.url.clone(),
            resolved.referer.clone(),
        ))
        .await;

    Ok(PlaybackSession {
        session_id,
        proxy_master_url,
        direct_url: resolved.url,
        referer: resolved.referer,
        title: resolved.title,
        ep: resolved.ep,
        ep_title: resolved.ep_title,
        mime_type: None,
        headers: HashMap::new(),
        subtitles: Vec::new(),
        provider: None,
        available_providers: Vec::new(),
        failed_providers: Vec::new(),
        skip_ranges: None,
        height: 0,
        variants: Vec::new(),
    })
}

#[tauri::command]
async fn list_anime_providers(
    state: State<'_, AppState>,
) -> Result<Vec<AnimeProviderInfo>, String> {
    Ok(state.anime.providers_info())
}

#[tauri::command]
async fn resolve_anime_playback(
    state: State<'_, AppState>,
    req: ResolveAnimePlaybackRequest,
) -> Result<PlaybackSession, String> {
    resolve_and_register_anime(
        &state.anime,
        &state.proxy,
        &req.content_id,
        req.provider.as_deref(),
        &req.exclude_providers,
    )
    .await
}

#[tauri::command]
async fn get_anime_skip_times(
    state: State<'_, AppState>,
    req: AnimeSkipTimesRequest,
) -> Result<SkipRanges, String> {
    let sess = match req.session_id.as_deref().filter(|s| !s.trim().is_empty()) {
        Some(id) => state.proxy.get_session(id).await,
        None => None,
    };
    let ranges = state
        .anime
        .skip_times(
            &req.content_id,
            req.duration_ms,
            sess.as_ref().and_then(|s| s.provider.as_deref()),
            sess.as_ref().and_then(|s| s.skip_ranges.as_ref()),
            sess.as_ref().and_then(|s| s.chapter_url.as_deref()),
            sess.as_ref().map(|s| s.referer.as_str()),
            sess.as_ref().map(|s| &s.headers),
        )
        .await;
    Ok(ranges)
}

#[tauri::command]
async fn map_mal_ids(
    state: State<'_, AppState>,
    mal_ids: Vec<i32>,
) -> Result<MalBatchMapResponse, String> {
    state
        .anime
        .map_mal_ids(&mal_ids)
        .await
        .map_err(|e| e.to_string())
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
    state.cast.on_desktop_token_updated();
    state.downloader.resume_session_paused().await;
    Ok(build_token_status(&state.db))
}

#[tauri::command]
async fn get_continue_watching(state: State<'_, AppState>) -> Result<Vec<WatchProgress>, String> {
    state.db.continue_watching(24).map_err(|e| e.to_string())
}

#[tauri::command]
async fn save_progress(
    state: State<'_, AppState>,
    progress: WatchProgress,
    playback_id: String,
) -> Result<(), String> {
    let db = Arc::new(state.db.for_playback(&playback_id).map_err(|e| e.to_string())?);
    let source = Arc::new(CachedEpisodeSource::with_anime(
        Arc::clone(&state.client),
        Arc::clone(&db),
        Arc::clone(&state.anime),
    ));
    save_progress_and_spawn_up_next(
        db,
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
async fn add_watchlist(state: State<'_, AppState>, item: WatchlistItem) -> Result<bool, String> {
    state.db.add_watchlist(&item).map_err(|e| e.to_string())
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
async fn play_in_mpv(
    app: AppHandle,
    state: State<'_, AppState>,
    req: MpvLaunchRequest,
) -> Result<(), String> {
    #[cfg(desktop)]
    {
        state
            .mpv
            .launch(
                app,
                Arc::clone(&state.db),
                Arc::clone(&state.client),
                Arc::clone(&state.anime),
                Arc::clone(&state.up_next_inflight),
                Arc::clone(&state.event_sink),
                req,
            )
            .await
    }
    #[cfg(not(desktop))]
    {
        let _ = (app, state, req);
        Err("mpv playback is not supported on this platform".to_string())
    }
}

#[tauri::command]
async fn stop_mpv(state: State<'_, AppState>) -> Result<(), String> {
    #[cfg(desktop)]
    {
        state.mpv.stop().await;
    }
    #[cfg(not(desktop))]
    {
        let _ = state;
    }
    Ok(())
}

#[tauri::command]
async fn update_os_media(
    state: State<'_, AppState>,
    title: String,
    subtitle: String,
    playing: bool,
) -> Result<(), String> {
    #[cfg(desktop)]
    {
        state.media_controls.update(&title, &subtitle, playing);
    }
    #[cfg(not(desktop))]
    {
        let _ = (state, title, subtitle, playing);
    }
    Ok(())
}

#[tauri::command]
async fn clear_os_media(state: State<'_, AppState>) -> Result<(), String> {
    #[cfg(desktop)]
    {
        state.media_controls.clear();
    }
    #[cfg(not(desktop))]
    {
        let _ = state;
    }
    Ok(())
}

#[tauri::command]
fn discord_sync(
    state: State<'_, AppState>,
    activity: Option<serde_json::Value>,
    enabled: bool,
    client_id: Option<String>,
) -> Result<String, String> {
    #[cfg(desktop)]
    {
        state.discord.sync(activity, enabled, client_id)
    }
    #[cfg(not(desktop))]
    {
        let _ = (state, activity, enabled, client_id);
        Ok("disabled".to_string())
    }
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
async fn probe_download(
    state: State<'_, AppState>,
    ott: String,
    content_id: String,
    provider: Option<String>,
) -> Result<mirror_core::downloader::DownloadProbe, String> {
    state
        .downloader
        .probe(&ott, &content_id, provider.as_deref())
        .await
}

/// Moves a queued download to the front of the queue.
#[tauri::command]
async fn prioritize_download(state: State<'_, AppState>, id: String) -> Result<bool, String> {
    Ok(state.downloader.prioritize(&id))
}

#[tauri::command]
async fn redownload(state: State<'_, AppState>, id: String) -> Result<DownloadRecord, String> {
    state.downloader.redownload(&id).await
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
    state
        .downloader
        .set_max_concurrent(settings.max_concurrent_downloads);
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
    state.discovery.clear_cache();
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
async fn get_system_theme() -> Option<theme::SystemTheme> {
    theme::load_system_theme()
}

#[tauri::command]
async fn check_for_updates() -> Result<updater::UpdateInfo, String> {
    updater::check_for_updates(env!("CARGO_PKG_VERSION")).await
}

#[tauri::command]
async fn download_app_update(
    app: AppHandle,
    state: State<'_, AppState>,
    latest_version: String,
    download_url: String,
    file_name: String,
    expected_sha256: Option<String>,
) -> Result<updater::InstalledUpdate, String> {
    let base_dir = updater::resolve_updates_dir(&app);
    updater::download_and_install_update(
        &app,
        &state.pending_update,
        env!("CARGO_PKG_VERSION"),
        &latest_version,
        &download_url,
        &file_name,
        expected_sha256.as_deref(),
        base_dir,
    )
    .await
}

#[tauri::command]
async fn restart_app_for_update(app: AppHandle, state: State<'_, AppState>) -> Result<(), String> {
    updater::restart_to_apply_update(&app, &state.pending_update)
}

#[tauri::command]
async fn open_downloaded_update(
    app: AppHandle,
    file_path: String,
    open_folder: bool,
) -> Result<(), String> {
    let updates_dir = updater::resolve_updates_dir(&app);
    updater::open_downloaded_update(&updates_dir, &file_path, open_folder)
}

pub fn validate_external_https_url(raw: &str) -> Result<url::Url, String> {
    let parsed = url::Url::parse(raw.trim()).map_err(|e| format!("Invalid external URL: {e}"))?;
    if !parsed.scheme().eq_ignore_ascii_case("https") {
        return Err("Only https:// external URLs are allowed".to_string());
    }
    if parsed.host_str().is_none() {
        return Err("External URL is missing a host".to_string());
    }
    if !parsed.username().is_empty() || parsed.password().is_some() {
        return Err("Refusing external URL containing embedded credentials".to_string());
    }
    Ok(parsed)
}

#[tauri::command]
async fn open_external_url(url: String) -> Result<(), String> {
    let parsed = validate_external_https_url(&url)?;
    let target = parsed.as_str();

    #[cfg(target_os = "macos")]
    {
        std::process::Command::new("/usr/bin/open")
            .arg(target)
            .spawn()
            .map_err(|e| format!("Failed to open browser: {e}"))?;
        Ok(())
    }

    #[cfg(target_os = "linux")]
    {
        std::process::Command::new("xdg-open")
            .arg(target)
            .spawn()
            .map_err(|e| format!("Failed to open browser: {e}"))?;
        Ok(())
    }

    #[cfg(target_os = "windows")]
    {
        std::process::Command::new("rundll32")
            .args(["url.dll,FileProtocolHandler", target])
            .spawn()
            .map_err(|e| format!("Failed to open browser: {e}"))?;
        Ok(())
    }

    #[cfg(not(any(target_os = "macos", target_os = "linux", target_os = "windows")))]
    {
        let _ = target;
        Err("Opening external URLs is not supported on this platform".to_string())
    }
}

#[tauri::command]
async fn cast_get_state(state: State<'_, AppState>) -> Result<CastSnapshot, String> {
    Ok(state.cast.snapshot())
}

#[tauri::command]
async fn cast_start_discovery(state: State<'_, AppState>) -> Result<(), String> {
    state.cast.start_discovery();
    Ok(())
}

#[tauri::command]
async fn cast_stop_discovery(state: State<'_, AppState>) -> Result<(), String> {
    state.cast.stop_discovery();
    Ok(())
}

#[tauri::command]
async fn cast_start_subnet_scan(state: State<'_, AppState>) -> Result<(), String> {
    state.cast.start_subnet_scan();
    Ok(())
}

#[tauri::command]
async fn cast_stop_subnet_scan(state: State<'_, AppState>) -> Result<(), String> {
    state.cast.stop_subnet_scan();
    Ok(())
}

#[tauri::command]
async fn cast_set_remote_active(state: State<'_, AppState>, active: bool) -> Result<(), String> {
    state.cast.set_remote_drawer_active(active);
    Ok(())
}

#[tauri::command]
async fn cast_probe_tv(
    state: State<'_, AppState>,
    host: String,
    port: Option<u16>,
) -> Result<CastProbeResponse, String> {
    state
        .cast
        .probe_tv(&host, port.unwrap_or(CAST_DEFAULT_PORT))
        .await
}

#[tauri::command]
async fn cast_parse_pairing_link(
    state: State<'_, AppState>,
    raw: String,
) -> Result<CastPairingPayload, String> {
    state.cast.parse_pairing_link(&raw)
}

#[tauri::command]
async fn cast_pair_tv(
    state: State<'_, AppState>,
    host: String,
    port: Option<u16>,
    pin: String,
) -> Result<SavedTvDevice, String> {
    state
        .cast
        .pair_tv(&host, port.unwrap_or(CAST_DEFAULT_PORT), &pin)
        .await
}

#[tauri::command]
async fn cast_pair_from_payload(
    state: State<'_, AppState>,
    payload: CastPairingPayload,
    pin_override: Option<String>,
) -> Result<SavedTvDevice, String> {
    state
        .cast
        .pair_from_payload(&payload, pin_override.as_deref())
        .await
}

#[tauri::command]
async fn cast_select_tv(
    state: State<'_, AppState>,
    device_id: String,
) -> Result<SavedTvDevice, String> {
    state.cast.select_saved_tv(&device_id).await
}

#[tauri::command]
async fn cast_disconnect_tv(state: State<'_, AppState>) -> Result<(), String> {
    state.cast.disconnect_tv();
    Ok(())
}

#[tauri::command]
async fn cast_forget_tv(state: State<'_, AppState>, device_id: String) -> Result<(), String> {
    state.cast.forget_tv(&device_id);
    Ok(())
}

#[tauri::command]
async fn cast_refresh_status(state: State<'_, AppState>) -> Result<CastSnapshot, String> {
    state.cast.refresh_status().await;
    Ok(state.cast.snapshot())
}

#[tauri::command]
async fn cast_clear_error(state: State<'_, AppState>) -> Result<(), String> {
    state.cast.clear_error_status();
    Ok(())
}

#[tauri::command]
async fn cast_play(state: State<'_, AppState>, req: CastPlayRequest) -> Result<(), String> {
    state.cast.cast_play(req).await
}

#[tauri::command]
async fn cast_control(state: State<'_, AppState>, cmd: CastControlRequest) -> Result<(), String> {
    state.cast.send_control(cmd).await
}

#[tauri::command]
async fn cast_sync_token(state: State<'_, AppState>) -> Result<(), String> {
    state.cast.sync_token_to_tv().await
}

#[cfg(target_os = "macos")]
fn build_macos_menu(app: &AppHandle) -> tauri::Result<tauri::menu::Menu<tauri::Wry>> {
    use tauri::menu::{AboutMetadataBuilder, MenuBuilder, MenuItemBuilder, SubmenuBuilder};

    let about_meta = AboutMetadataBuilder::new()
        .name(Some("Mirror"))
        .version(Some(env!("CARGO_PKG_VERSION")))
        .build();
    let settings_item = MenuItemBuilder::with_id("open-settings", "Settings…")
        .accelerator("CmdOrCtrl+,")
        .build(app)?;

    let app_menu = SubmenuBuilder::new(app, "Mirror")
        .about(Some(about_meta))
        .separator()
        .item(&settings_item)
        .separator()
        .services()
        .separator()
        .hide()
        .hide_others()
        .show_all()
        .separator()
        .quit()
        .build()?;

    let file_menu = SubmenuBuilder::new(app, "File").close_window().build()?;

    let edit_menu = SubmenuBuilder::new(app, "Edit")
        .undo()
        .redo()
        .separator()
        .cut()
        .copy()
        .paste()
        .select_all()
        .build()?;

    let view_menu = SubmenuBuilder::new(app, "View").fullscreen().build()?;

    let window_menu = SubmenuBuilder::new(app, "Window")
        .minimize()
        .maximize()
        .separator()
        .close_window()
        .build()?;
    let _ = window_menu.set_as_windows_menu_for_nsapp();

    MenuBuilder::new(app)
        .items(&[&app_menu, &file_menu, &edit_menu, &view_menu, &window_menu])
        .build()
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    tracing_subscriber::fmt()
        .with_env_filter(
            tracing_subscriber::EnvFilter::try_from_default_env()
                .unwrap_or_else(|_| "net_mirror_rust_lib=info,mirror_core=info".into()),
        )
        .init();

    let builder = tauri::Builder::default().setup(|app| {
        #[cfg(target_os = "macos")]
        {
            let menu = build_macos_menu(app.handle())?;
            app.set_menu(menu)?;
        }
        let data_dir = app
            .path()
            .app_data_dir()
            .unwrap_or_else(|_| std::env::temp_dir().join("netmirror-desktop"));
        let cache_dir = app
            .path()
            .app_cache_dir()
            .unwrap_or_else(|_| std::env::temp_dir().join("netmirror-cache"));
        let default_download_dir = app
            .path()
            .video_dir()
            .ok()
            .or_else(|| app.path().download_dir().ok())
            .unwrap_or_else(|| data_dir.clone())
            .join("Mirror");

        let db = Arc::new(
            AppDb::open(&data_dir.join("netmirror.db"))
                .expect("failed to open sqlite database")
                .with_default_download_dir(default_download_dir.to_string_lossy().to_string()),
        );
        let initial_api_cfg = db.get_settings().map(|s| s.api_config).unwrap_or_default();
        let client = Arc::new(NetMirrorClient::with_api_config(initial_api_cfg));
        let anime = Arc::new(AnimeService::for_client(&client));
        let images = Arc::new(ImageCache::new(
            cache_dir.join("images"),
            client.stream_client().clone(),
        ));

        let mut proxy_cfg = ProxyConfig::default().with_allowed_origins([
            "tauri://localhost",
            "http://tauri.localhost",
            "https://tauri.localhost",
        ]);
        if let Ok(dev_host) = std::env::var("TAURI_DEV_HOST") {
            proxy_cfg = proxy_cfg.with_dev_host(&dev_host);
        }

        let event_sink: Arc<dyn EventSink> = Arc::new(TauriEventSink::new(app.handle().clone()));
        let recommender = Arc::new(Recommender::new(
            Arc::clone(&client),
            Arc::clone(&db),
            &data_dir,
        ));
        let discovery = Arc::new(DiscoveryService::new(Arc::clone(&db)));

        let (proxy, cast) = tauri::async_runtime::block_on(async {
            let proxy = start_proxy_server_with_config(
                Arc::clone(&client),
                Arc::clone(&db),
                Arc::clone(&images),
                proxy_cfg,
            )
            .await
            .expect("failed to start local proxy server");

            let cast = DesktopCastManager::new(
                Arc::clone(&db),
                Some(Arc::clone(&event_sink)),
                Some(Arc::clone(&recommender)),
                Arc::new(DesktopDeviceNameProvider),
            );
            (proxy, cast)
        });

        #[cfg(desktop)]
        let remuxer: Arc<dyn Remuxer> = Arc::new(FfmpegRemuxer);
        #[cfg(not(desktop))]
        let remuxer: Arc<dyn Remuxer> = Arc::new(mirror_core::downloader::NoRemuxHlsRemuxer);

        let downloader = Arc::new(
            DownloadManager::new(
                Arc::clone(&db),
                Arc::clone(&client),
                proxy.clone(),
                remuxer,
                Arc::clone(&event_sink),
            )
            .with_anime(Arc::clone(&anime)),
        );

        #[cfg(desktop)]
        let mpv = Arc::new(MpvManager::new());
        #[cfg(desktop)]
        let media_controls = Arc::new(OsMediaControls::init(app.handle().clone()));
        #[cfg(desktop)]
        let discord = Arc::new(DiscordManager::init(app.handle().clone()));

        // Warm image cache stats & prune expired SQLite cache rows off the startup critical path
        let images_warm = Arc::clone(&images);
        let db_prune = Arc::clone(&db);
        tauri::async_runtime::spawn_blocking(move || {
            let _ = images_warm.stats();
            let _ = db_prune.prune_expired_catalog_cache();
        });

        // Watch live desktop theme & Liquid Glass state on Linux (no-op on Windows/macOS)
        theme::spawn_theme_watcher(app.handle().clone());

        #[cfg(desktop)]
        if let Some(id) = host::machine_id().filter(|_| !cfg!(debug_assertions)) {
            let ping = mirror_core::telemetry::Ping::new(
                &id,
                host::PLATFORM,
                &host::os_version(),
                env!("CARGO_PKG_VERSION"),
            );
            tauri::async_runtime::spawn(mirror_core::telemetry::run(
                client.http_client().clone(),
                Arc::clone(&db),
                ping,
            ));
        }

        let pending_update = Arc::new(updater::PendingUpdateState::default());

        app.manage(AppState {
            client,
            anime,
            db,
            images,
            proxy,
            #[cfg(desktop)]
            mpv,
            downloader,
            #[cfg(desktop)]
            media_controls,
            #[cfg(desktop)]
            discord,
            recommender,
            discovery,
            pending_update,
            cast,
            event_sink,
            prefetch_inflight: Arc::new(Mutex::new(HashSet::new())),
            up_next_inflight: Arc::new(Mutex::new(HashSet::new())),
        });

        Ok(())
    });

    #[cfg(target_os = "macos")]
    let builder = builder
        .on_menu_event(|app, event| {
            use tauri::Emitter;
            if event.id() == "open-settings" {
                if let Some(win) = app.get_webview_window("main") {
                    let _ = win.unminimize();
                    let _ = win.show();
                    let _ = win.set_focus();
                }
                let _ = app.emit("open-settings", ());
            }
        })
        .on_window_event(|window, event| {
            use tauri::Emitter;
            if window.label() == "main" {
                if let tauri::WindowEvent::CloseRequested { api, .. } = event {
                    // Standard macOS behavior: Cmd+W / close button hides the window
                    // while keeping the app alive in the Dock for instant reopen.
                    api.prevent_close();
                    let _ = window.emit("window-hidden", ());
                    let _ = window.hide();
                }
            }
        });

    fn commands() -> impl Fn(tauri::ipc::Invoke<tauri::Wry>) -> bool + Send + Sync + 'static {
        tauri::generate_handler![
            vegaplay::vegaplay_open,
            profiles::profile_state,
            profiles::create_profile,
            profiles::update_profile,
            profiles::set_profile_pin,
            profiles::delete_profile,
            profiles::unlock_profile,
            profiles::recover_profile,
            profiles::lock_session,
            profiles::app_backgrounded,
            profiles::app_foregrounded,
            profiles::begin_playback,
            profiles::get_history,
            profiles::get_title_progress,
            profiles::remove_from_history,
            profiles::clear_history,
            profiles::preview_avatar,
            platform_capabilities,
            get_bootstrap,
            get_home,
            search_catalog,
            get_title,
            prefetch_title,
            get_season,
            get_enriched_metadata,
            get_discovery_movies,
            get_movie_imdb_rating,
            get_title_cast,
            get_title_imdb_rating,
            resolve_playback,
            list_anime_providers,
            resolve_anime_playback,
            get_anime_skip_times,
            map_mal_ids,
            get_otp_image,
            submit_otp,
            get_continue_watching,
            save_progress,
            resolve_resume_target,
            resolve_series_primary_cta,
            remove_continue_watching,
            get_watchlist,
            add_watchlist,
            toggle_watchlist,
            save_track_pref,
            save_skip_range,
            register_external_subtitle,
            play_in_mpv,
            stop_mpv,
            update_os_media,
            clear_os_media,
            discord_sync,
            list_downloads,
            enqueue_download,
            enqueue_downloads_batch,
            probe_download,
            prioritize_download,
            redownload,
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
            install_ffmpeg,
            install_mpv,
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
            check_for_updates,
            download_app_update,
            restart_app_for_update,
            open_downloaded_update,
            open_external_url,
            cast_get_state,
            cast_start_discovery,
            cast_stop_discovery,
            cast_start_subnet_scan,
            cast_stop_subnet_scan,
            cast_set_remote_active,
            cast_probe_tv,
            cast_parse_pairing_link,
            cast_pair_tv,
            cast_pair_from_payload,
            cast_select_tv,
            cast_disconnect_tv,
            cast_forget_tv,
            cast_refresh_status,
            cast_clear_error,
            cast_play,
            cast_control,
            cast_sync_token,
        ]
    }
    let commands = commands();
    builder
        .on_window_event(|window, event| {
            if window.label() == "main" && matches!(event, tauri::WindowEvent::CloseRequested { .. }) {
                if let Some(player) = window.get_webview_window("vegaplay") {
                    let _ = player.destroy();
                }
            }
        })
        .invoke_handler(move |invoke| {
            // Never expose application commands to the remote player.
            invoke.message.webview().label() == "main" && commands(invoke)
        })
        .build(tauri::generate_context!())
        .expect("error while building NetMirror desktop application")
        .run(|app_handle, event| {
            #[cfg(target_os = "macos")]
            if let tauri::RunEvent::Reopen {
                has_visible_windows,
                ..
            } = &event
            {
                if !has_visible_windows {
                    if let Some(win) = app_handle.get_webview_window("main") {
                        let _ = win.unminimize();
                        let _ = win.show();
                        let _ = win.set_focus();
                    }
                }
            }

            if let tauri::RunEvent::Exit = event {
                if let Some(state) = app_handle.try_state::<AppState>() {
                    state.cast.flush_active_progress();
                    state.cast.stop_discovery();
                    #[cfg(desktop)]
                    tauri::async_runtime::block_on(state.mpv.stop());
                    #[cfg(desktop)]
                    tauri::async_runtime::block_on(state.discord.shutdown());
                    updater::apply_pending_on_exit(&state.pending_update);
                }
            }
        });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_validate_external_https_url() {
        assert!(validate_external_https_url(
            "https://github.com/devxsaurav/mirror/releases/tag/v0.3.4"
        )
        .is_ok());
        assert!(validate_external_https_url("http://github.com/devxsaurav/mirror").is_err());
        assert!(validate_external_https_url("file:///etc/passwd").is_err());
        assert!(validate_external_https_url("javascript:alert(1)").is_err());
        assert!(validate_external_https_url("https://user:pass@github.com/").is_err());
    }
}
