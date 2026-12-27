#[cfg(target_os = "ios")]
mod host;
pub mod device_name;
pub mod events_tauri;
pub mod playback_progress;
mod presence;
mod profiles;

use std::collections::{HashMap, HashSet};
use std::path::Path;
use std::sync::{Arc, Mutex};

use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use base64::Engine;
use chrono::Utc;
use serde::{Deserialize, Serialize};
use tauri::{AppHandle, Manager, State};

use mirror_core::anime::{
    parse_episode_id, AnimeProviderInfo, AnimeService, AnimeSkipTimesRequest,
    ExternalSubtitleTrack, MalBatchMapResponse, ResolveAnimePlaybackRequest, SkipRanges,
};
use mirror_core::cache::{CacheStats, ImageCache};
use mirror_core::capabilities::PlatformCapabilities;
use mirror_core::db::{
    AppDb, AppSettings, DownloadRecord, SkipRange, TasteStats, TrackPref, WatchProgress,
    WatchlistItem,
};
use mirror_core::device::DeviceNameProvider;
use mirror_core::discovery::{DiscoveryMode, DiscoveryMovie, DiscoveryService, ImdbTitleKind};
use mirror_core::downloader::{
    DownloadManager, EnqueueDownloadRequest, NoRemuxHlsRemuxer, Remuxer, SESSION_EXPIRED_ERROR,
};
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
    parse_ep_label_numbers, resolve_resume_target_from_db, resolve_series_primary_cta_from_db,
    save_progress_and_spawn_up_next, CachedEpisodeSource, PlaybackLaunchTarget,
    ResolveResumeRequest, ResolveSeriesCtaRequest, ResolvedPlaybackTarget, SeriesPrimaryCta,
};
use tauri_plugin_mirror_player::{
    AudioSwitchFeedbackRequest, MirrorPlayerExt, OpenExternalUrlRequest, PlayerEvent,
    SetSkipRangesRequest,
};

use crate::device_name::IosDeviceNameProvider;
use crate::events_tauri::TauriEventSink;
use crate::playback_progress::{
    build_open_player_request_with_skips, direct_mp4_native_subtitles, is_no_token_player_error,
    merge_native_skip_ranges, persist_native_player_event_with_anime,
    resolve_offline_playback_source, PlayNativeRequest,
};

#[derive(Debug, Clone)]
pub struct ActiveNativeSkipSession {
    pub content_id: String,
    pub session_id: String,
    pub intro_mode: Option<String>,
    pub outro_mode: Option<String>,
    pub manual_skip: Option<SkipRange>,
    pub has_intro: bool,
    pub has_outro: bool,
    pub enriched: bool,
}

fn recover_foreground_proxy(proxy: ProxyState) {
    tauri::async_runtime::spawn(async move {
        if let Err(error) = proxy.recover_listener().await {
            tracing::warn!("{error}");
        }
    });
}

pub struct AppState {
    pub client: Arc<NetMirrorClient>,
    pub anime: Arc<AnimeService>,
    pub db: Arc<AppDb>,
    pub images: Arc<ImageCache>,
    pub proxy: ProxyState,
    pub downloader: Arc<DownloadManager>,
    pub recommender: Arc<Recommender>,
    pub discovery: Arc<DiscoveryService>,
    pub event_sink: Arc<dyn EventSink>,
    pub device_name: Arc<dyn DeviceNameProvider>,
    pub prefetch_inflight: Arc<Mutex<HashSet<String>>>,
    pub up_next_inflight: Arc<Mutex<HashSet<String>>>,
    pub native_skip_session: Arc<Mutex<Option<ActiveNativeSkipSession>>>,
    presence: Arc<presence::PlaybackPresence>,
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

fn interleave_netmirror_results(
    nf: Vec<SearchItem>,
    pv: Vec<SearchItem>,
    hs: Vec<SearchItem>,
) -> Vec<SearchItem> {
    let mut out = Vec::with_capacity(nf.len() + pv.len() + hs.len());
    let mut lists = [nf.into_iter(), pv.into_iter(), hs.into_iter()];
    loop {
        let mut pushed = false;
        for list in &mut lists {
            if let Some(item) = list.next() {
                out.push(item);
                pushed = true;
            }
        }
        if !pushed {
            break;
        }
    }
    out
}

fn combine_all_search_results(
    nf: Result<Vec<SearchItem>, String>,
    pv: Result<Vec<SearchItem>, String>,
    hs: Result<Vec<SearchItem>, String>,
    anime: Result<Vec<SearchItem>, String>,
) -> Result<Vec<SearchItem>, String> {
    let mut any_ok = false;
    let mut errors = Vec::new();
    let mut take = |label: &str, res: Result<Vec<SearchItem>, String>| match res {
        Ok(items) => {
            any_ok = true;
            items
        }
        Err(err) => {
            errors.push(format!("{label}: {err}"));
            Vec::new()
        }
    };

    let nf_items = take("Netflix", nf);
    let pv_items = take("Prime Video", pv);
    let hs_items = take("Hotstar", hs);
    let anime_items = take("Anime", anime);

    if !any_ok {
        return Err(format!(
            "All search services failed ({})",
            errors.join("; ")
        ));
    }

    let netmirror_items = interleave_netmirror_results(nf_items, pv_items, hs_items);
    Ok(interleave_search_results(netmirror_items, anime_items))
}

fn interleave_search_results(
    primary: Vec<SearchItem>,
    secondary: Vec<SearchItem>,
) -> Vec<SearchItem> {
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
        let (nf, pv, hs, anime) = tokio::join!(
            state.client.search(Ott::Nf, q),
            state.client.search(Ott::Pv, q),
            state.client.search(Ott::Hs, q),
            state.anime.search(q),
        );
        return combine_all_search_results(
            nf.map_err(|e| e.to_string()),
            pv.map_err(|e| e.to_string()),
            hs.map_err(|e| e.to_string()),
            anime.map_err(|e| e.to_string()),
        );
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
        return resolve_and_register_anime(&state.anime, &state.proxy, &content_id, None, &[])
            .await;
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
async fn play_native(
    app: AppHandle,
    state: State<'_, AppState>,
    req: PlayNativeRequest,
) -> Result<(), String> {
    let parsed = Ott::from_str_opt(&req.ott).ok_or_else(|| format!("invalid OTT: {}", req.ott))?;
    let offline_id = req
        .offline_download_id
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(ToString::to_string);

    let title_id = if req.title_id.trim().is_empty() {
        req.content_id.clone()
    } else {
        req.title_id.clone()
    };

    // Everything read or saved for this launch belongs to the viewer who started it.
    let session = state
        .db
        .current_session()
        .ok_or("no profile is unlocked")?;
    let db = state.db.for_session(&session).map_err(|e| e.to_string())?;

    // Reconcile resume target from SQLite so stale launch intents never overwrite newer progress.
    let (season_num, episode_num) = parse_ep_label_numbers(&req.ep_label);
    let fallback_still = if !req.backdrop.trim().is_empty() {
        req.backdrop.clone()
    } else {
        req.poster.clone()
    };
    let resume_req = ResolveResumeRequest {
        ott: parsed.as_str().to_string(),
        title_id: title_id.clone(),
        is_restoring_instance: false,
        is_offline: offline_id.is_some(),
        intent_target: PlaybackLaunchTarget {
            content_id: req.content_id.clone(),
            season_id: req.season_id.clone(),
            season_num,
            episode_num,
            episode_title: req.ep_title.clone(),
            still_url: fallback_still.clone(),
            start_position_ms: req.start_ms.max(0),
            is_series: !req.season_id.trim().is_empty() || !req.ep_label.trim().is_empty(),
        },
        saved_state: None,
        fallback_still_url: fallback_still,
    };

    let (content_id, season_id, ep_title, start_ms) = if req.preserve_position {
        (
            req.content_id.clone(),
            req.season_id.clone(),
            req.ep_title.clone(),
            req.start_ms.max(0),
        )
    } else {
        match resolve_resume_target_from_db(&db, &resume_req) {
            Ok(resolved) => (
                if resolved.content_id.trim().is_empty() {
                    req.content_id.clone()
                } else {
                    resolved.content_id
                },
                if resolved.season_id.trim().is_empty() {
                    req.season_id.clone()
                } else {
                    resolved.season_id
                },
                if resolved.episode_title.trim().is_empty() {
                    req.ep_title.clone()
                } else {
                    resolved.episode_title
                },
                resolved.start_position_ms.max(0),
            ),
            Err(_) => (
                req.content_id.clone(),
                req.season_id.clone(),
                req.ep_title.clone(),
                req.start_ms.max(0),
            ),
        }
    };

    let proxy_base = state.proxy.base_url();
    let mut lower_quality_urls: Vec<String> = Vec::new();
    let (stream_url, anime_session_id, anime_inline_skips, direct_subtitles) =
        if let Some(dl_id) = offline_id {
            let rec = state
                .db
                .get_download(&dl_id)
                .map_err(|e| e.to_string())?
                .ok_or_else(|| format!("Offline download not found: {dl_id}"))?;
            if !rec.ott.eq_ignore_ascii_case(&req.ott) || rec.content_id != content_id {
                return Err("Saved media does not match the selected episode or edition".into());
            }
            if rec.status != "completed" {
                return Err("Offline download is not finished yet".to_string());
            }
            if !rec.file_exists {
                return Err("Offline download files are missing on device".to_string());
            }
            let (offline_url, offline_subs) = resolve_offline_playback_source(&proxy_base, &rec);
            (offline_url, None, None, offline_subs)
        } else if parsed.is_anime() {
            let session = resolve_and_register_anime(
                &state.anime,
                &state.proxy,
                &content_id,
                req.provider.as_deref(),
                &req.exclude_providers,
            )
            .await?;
            let direct_subs = direct_mp4_native_subtitles(
                session.mime_type.as_deref(),
                &session.proxy_master_url,
                &session.subtitles,
            );
            lower_quality_urls = session
                .variants
                .iter()
                .filter(|v| v.height < session.height)
                .map(|v| v.url.clone())
                .collect();
            (
                session.proxy_master_url,
                Some(session.session_id),
                session.skip_ranges,
                direct_subs,
            )
        } else {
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
            let (_session_id, proxy_master_url) = state
                .proxy
                .register_session(StreamSession::netmirror(
                    parsed,
                    content_id.clone(),
                    resolved.url,
                    resolved.referer,
                ))
                .await;
            (proxy_master_url, None, None, Vec::new())
        };

    let settings = db.get_settings().unwrap_or_default();
    let track_pref = db
        .get_track_pref(parsed.as_str(), &title_id)
        .ok()
        .flatten();
    let saved_skip_range = state
        .db
        .get_skip_range(parsed.as_str(), &title_id)
        .ok()
        .flatten();

    let mut open_req = build_open_player_request_with_skips(
        &req,
        stream_url,
        content_id.clone(),
        season_id,
        ep_title,
        start_ms,
        &proxy_base,
        track_pref.as_ref(),
        &settings,
        saved_skip_range.as_ref(),
        anime_inline_skips.as_ref(),
    );
    open_req.subtitles = direct_subtitles;
    open_req.lower_quality_urls = lower_quality_urls;

    // Resolving the stream takes a while: don't start it for a viewer who has since left.
    if !state.db.is_session_current(&session) {
        return Err("profile session changed".into());
    }
    let playback_id = db.begin_playback().map_err(|e| e.to_string())?;
    if let Some(context) = open_req.context.as_mut() {
        context.playback_id = playback_id.clone();
    }
    let prev_playback = state.presence.begin(&playback_id);

    let prev_skip_session = state
        .native_skip_session
        .lock()
        .ok()
        .and_then(|g| g.clone());
    if let Ok(mut guard) = state.native_skip_session.lock() {
        if parsed.is_anime() && anime_session_id.is_some() {
            *guard = Some(ActiveNativeSkipSession {
                content_id: content_id.clone(),
                session_id: anime_session_id.unwrap_or_default(),
                intro_mode: open_req.skip_intro_mode.clone(),
                outro_mode: open_req.skip_outro_mode.clone(),
                manual_skip: saved_skip_range,
                has_intro: open_req
                    .skip_ranges
                    .as_ref()
                    .and_then(|r| r.intro.as_ref())
                    .is_some(),
                has_outro: open_req
                    .skip_ranges
                    .as_ref()
                    .and_then(|r| r.outro.as_ref())
                    .is_some(),
                enriched: false,
            });
        } else {
            *guard = None;
        }
    }

    if let Err(err) = app.mirror_player().open_async(open_req).await {
        if let Ok(mut guard) = state.native_skip_session.lock() {
            if guard.as_ref().is_some_and(|s| s.content_id == content_id) {
                *guard = if req.reuse_active_player {
                    prev_skip_session
                } else {
                    None
                };
            }
        }
        db.end_playback(&playback_id);
        if req.reuse_active_player {
            state.presence.restore(prev_playback);
        } else {
            state.presence.clear();
        }
        return Err(err.to_string());
    }

    if !state.db.is_session_current(&session) {
        let _ = app.mirror_player().close_async().await;
        return Err("profile session changed".into());
    }

    Ok(())
}

#[tauri::command]
async fn set_native_audio_switch_feedback(
    app: AppHandle,
    req: AudioSwitchFeedbackRequest,
) -> Result<(), String> {
    app.mirror_player()
        .set_audio_switch_feedback_async(req)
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
    state.proxy.clear_no_token_cooldown().await;
    state.downloader.resume_session_paused().await;
    Ok(build_token_status(&state.db))
}

#[tauri::command]
async fn get_continue_watching(state: State<'_, AppState>) -> Result<Vec<WatchProgress>, String> {
    state.db.continue_watching(24).map_err(|e| e.to_string())
}

#[tauri::command]
async fn save_progress(state: State<'_, AppState>, progress: WatchProgress) -> Result<(), String> {
    let source = Arc::new(CachedEpisodeSource::with_anime(
        Arc::clone(&state.client),
        Arc::clone(&state.db),
        Arc::clone(&state.anime),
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
    let images = Arc::clone(&state.images);
    tokio::task::spawn_blocking(move || images.stats())
        .await
        .map_err(|e| e.to_string())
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
async fn get_system_theme() -> Option<serde_json::Value> {
    None
}

#[tauri::command]
async fn check_for_updates() -> Result<mirror_core::updater::UpdateInfo, String> {
    mirror_core::updater::check_for_ios_updates(env!("CARGO_PKG_VERSION")).await
}

/// Validates external URLs allowed to be handed off from Mirror iOS to Safari or a sideloader.
pub fn validate_ios_external_url(raw: &str) -> Result<url::Url, String> {
    let parsed = url::Url::parse(raw.trim()).map_err(|e| format!("Invalid external URL: {e}"))?;
    let scheme = parsed.scheme().to_ascii_lowercase();
    if !matches!(scheme.as_str(), "https" | "sidestore" | "altstore") {
        return Err(format!("Unsupported URL scheme '{scheme}'"));
    }
    if !parsed.username().is_empty() || parsed.password().is_some() {
        return Err("Refusing URL containing embedded credentials".to_string());
    }
    if scheme == "https" && parsed.host_str().is_none() {
        return Err("HTTPS URL is missing a host".to_string());
    }
    if matches!(scheme.as_str(), "sidestore" | "altstore") {
        let action = parsed.host_str().unwrap_or_default().to_ascii_lowercase();
        if !matches!(action.as_str(), "install" | "source") {
            return Err(format!("Unsupported {scheme}:// action '{action}'"));
        }
        let target_param = parsed
            .query_pairs()
            .find(|(k, _)| k == "url")
            .map(|(_, v)| v.into_owned())
            .filter(|v| !v.trim().is_empty())
            .ok_or_else(|| format!("Missing url parameter in {scheme}://{action} link"))?;
        let nested = url::Url::parse(target_param.trim())
            .map_err(|e| format!("Invalid nested URL in {scheme}://{action}: {e}"))?;
        if !nested.scheme().eq_ignore_ascii_case("https")
            || nested.host_str().is_none()
            || !nested.username().is_empty()
            || nested.password().is_some()
        {
            return Err(format!(
                "Nested url parameter in {scheme}://{action} must be a valid https:// URL"
            ));
        }
    }
    Ok(parsed)
}

/// The page handed to the native web player must be exactly `https://vegaplay.im/…`.
fn validate_vegaplay_url(raw: &str) -> Result<String, String> {
    let url = url::Url::parse(raw).map_err(|e| format!("invalid VegaPlay URL: {e}"))?;
    if url.scheme() != "https"
        || url.host_str() != Some("vegaplay.im")
        || url.port().is_some()
        || !url.username().is_empty()
        || url.password().is_some()
    {
        return Err("VegaPlay URL must be on https://vegaplay.im".into());
    }
    Ok(url.into())
}

#[tauri::command]
async fn vegaplay_open(
    app: AppHandle,
    content_id: String,
) -> Result<(), String> {
    let url = mirror_core::vegaplay::player_url(&content_id)?;
    app.mirror_player()
        .open_vegaplay_async(validate_vegaplay_url(&url)?)
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn open_external_url(app: AppHandle, url: String) -> Result<(), String> {
    let parsed = validate_ios_external_url(&url)?;
    app.mirror_player()
        .open_external_url_async(OpenExternalUrlRequest {
            url: parsed.to_string(),
        })
        .await
        .map_err(|e| e.to_string())
}

/// Rebases a previously stored iOS sandbox path (e.g. from before a 7-day sideload re-sign
/// rotated `/Containers/Data/Application/<UUID>/`) onto the active container's `Downloads` folder.
pub fn rebase_ios_container_path(stored: &str, current_download_dir: &Path) -> Option<String> {
    let trimmed = stored.trim();
    if trimmed.is_empty() {
        return None;
    }
    let current_str = current_download_dir.to_string_lossy();
    let current_base = current_str.trim_end_matches('/');
    if current_base.is_empty()
        || trimmed == current_base
        || trimmed.starts_with(&format!("{current_base}/"))
    {
        return None;
    }
    const MARKER: &str = "/Documents/Downloads";
    let idx = trimmed.find(MARKER)?;
    let suffix = &trimmed[idx + MARKER.len()..];
    let rel = suffix.trim_start_matches('/');
    let rebased = if rel.is_empty() {
        current_base.to_string()
    } else {
        format!("{current_base}/{rel}")
    };
    Some(rebased)
}

/// Reconciles persisted download directory & offline HLS file paths against the active iOS
/// app container on launch so offline libraries survive sideload refreshes and app updates.
fn reconcile_ios_storage_paths(db: &AppDb, current_download_dir: &Path) {
    if let Ok(mut settings) = db.get_settings() {
        if let Some(rebased) =
            rebase_ios_container_path(&settings.download_dir, current_download_dir)
        {
            settings.download_dir = rebased;
            let _ = db.save_settings(&settings);
        }
    }
    if let Ok(downloads) = db.list_downloads() {
        for mut rec in downloads {
            if let Some(rebased) = rebase_ios_container_path(&rec.file_path, current_download_dir) {
                rec.file_path = rebased;
                let _ = db.upsert_download(&rec);
            }
        }
    }
}

/// Marks non-anime downloads that were interrupted by app termination when no NetMirror session
/// token is available on launch so DownloadsView surfaces OTP recovery and `submit_otp` resumes them.
pub fn mark_interrupted_downloads_needing_otp(db: &AppDb, interrupted_ids: &[String]) {
    let now = Utc::now().timestamp();
    for id in interrupted_ids {
        if let Ok(Some(mut rec)) = db.get_download(id) {
            if !rec.ott.eq_ignore_ascii_case("anime")
                && rec.status == "paused"
                && rec.error.trim().is_empty()
            {
                rec.error = SESSION_EXPIRED_ERROR.to_string();
                rec.updated_at = now;
                let _ = db.update_download_if_exists(&rec);
            }
        }
    }
}

/// Returns download IDs that were actively downloading or queued when the app was terminated,
/// excluding manually paused, completed, cancelled, or failed items.
pub fn collect_interrupted_download_ids(downloads: &[DownloadRecord]) -> Vec<String> {
    downloads
        .iter()
        .filter(|d| d.status == "downloading" || d.status == "queued")
        .map(|d| d.id.clone())
        .collect()
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    tracing_subscriber::fmt()
        .with_env_filter(
            tracing_subscriber::EnvFilter::try_from_default_env()
                .unwrap_or_else(|_| "mirror_ios_lib=info,mirror_core=info".into()),
        )
        .init();

    let app = tauri::Builder::default()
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
            reconcile_ios_storage_paths(&db, &default_download_dir);
            let interrupted_downloads: Vec<DownloadRecord> = db
                .list_downloads()
                .unwrap_or_default()
                .into_iter()
                .filter(|d| d.status == "downloading" || d.status == "queued")
                .collect();
            let interrupted_download_ids = collect_interrupted_download_ids(&interrupted_downloads);
            let initial_api_cfg = db.get_settings().map(|s| s.api_config).unwrap_or_default();
            let client = Arc::new(NetMirrorClient::with_api_config(initial_api_cfg));
            let anime = Arc::new(AnimeService::for_client(&client));
            let images_dir = cache_dir.join("images");
            let images = Arc::new(ImageCache::new(
                images_dir,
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
            let discovery = Arc::new(DiscoveryService::new(Arc::clone(&db)));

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

            let up_next_inflight = Arc::new(Mutex::new(HashSet::new()));
            let native_skip_session: Arc<Mutex<Option<ActiveNativeSkipSession>>> =
                Arc::new(Mutex::new(None));

            // Auto-resume downloads that were interrupted by app termination (never manually paused ones)
            let has_token = db.get_token().ok().flatten().is_some();
            let startup_resume_ids: Vec<String> = interrupted_downloads
                .iter()
                .filter(|d| has_token || d.ott.eq_ignore_ascii_case("anime"))
                .map(|d| d.id.clone())
                .collect();
            if !has_token && !interrupted_download_ids.is_empty() {
                mark_interrupted_downloads_needing_otp(&db, &interrupted_download_ids);
            }
            if !startup_resume_ids.is_empty() && !interrupted_download_ids.is_empty() {
                let dl_resume = Arc::clone(&downloader);
                tauri::async_runtime::spawn(async move {
                    for id in startup_resume_ids {
                        if let Err(err) = dl_resume.resume(&id).await {
                            tracing::warn!(
                                "failed to auto-resume interrupted download {id}: {err}"
                            );
                        }
                    }
                });
            }

            // Hook native AVPlayer progress/closed/ended events into core watch_progress + Up Next,
            // enrich anime skip intro/outro ranges once AVPlayer reports media duration, and
            // immediately dismiss AVPlayer on NetMirror NO_TOKEN / 401 / 403 auth errors.
            let db_hook = Arc::clone(&db);
            let client_hook = Arc::clone(&client);
            let anime_hook = Arc::clone(&anime);
            let proxy_hook = proxy.clone();
            let rec_hook = Arc::clone(&recommender);
            let inflight_hook = Arc::clone(&up_next_inflight);
            let skip_session_hook = Arc::clone(&native_skip_session);
            let sink_hook = Arc::clone(&event_sink);
            let app_for_player = app.handle().clone();
            let presence = Arc::new(presence::PlaybackPresence::default());
            let presence_hook = Arc::clone(&presence);
            app.mirror_player().set_event_handler(Arc::new(move |ev| {
                // Late events are saved for whoever started the playback, never the current viewer.
                let owner = ev
                    .playback_id()
                    .and_then(|id| Some((id, db_hook.for_playback(id).ok()?)));
                if let Some((playback_id, owner_db)) = owner {
                    let owner_db = Arc::new(owner_db);
                    let _ = persist_native_player_event_with_anime(
                        &owner_db,
                        &client_hook,
                        Some(&anime_hook),
                        &rec_hook,
                        &inflight_hook,
                        &sink_hook,
                        ev,
                    );
                    if matches!(ev, PlayerEvent::Closed { .. }) {
                        db_hook.end_playback(playback_id);
                    }
                }

                // A replaced session must not touch the skip ranges or player of the current one.
                if !presence_hook.is_current(ev) {
                    return;
                }
                presence_hook.observe(&*db_hook, ev);

                match ev {
                    PlayerEvent::Closed { context, .. } | PlayerEvent::Ended { context, .. } => {
                        if let Ok(mut guard) = skip_session_hook.lock() {
                            if context.is_none()
                                || guard
                                    .as_ref()
                                    .zip(context.as_ref())
                                    .is_some_and(|(s, c)| s.content_id == c.content_id)
                            {
                                *guard = None;
                            }
                        }
                    }
                    PlayerEvent::Progress {
                        context: Some(ctx),
                        event,
                    } if event.duration_ms > 0 && ctx.ott.eq_ignore_ascii_case("anime") => {
                        let maybe_enrich = skip_session_hook.lock().ok().and_then(|mut guard| {
                            let sess = guard.as_mut()?;
                            if sess.enriched || sess.content_id != ctx.content_id {
                                return None;
                            }
                            let intro_enabled = !sess
                                .intro_mode
                                .as_deref()
                                .is_some_and(|m| m.eq_ignore_ascii_case("off"));
                            let outro_enabled = !sess
                                .outro_mode
                                .as_deref()
                                .is_some_and(|m| m.eq_ignore_ascii_case("off"));
                            if (!intro_enabled && !outro_enabled)
                                || (sess.has_intro && sess.has_outro)
                            {
                                sess.enriched = true;
                                return None;
                            }
                            sess.enriched = true;
                            Some((
                                sess.content_id.clone(),
                                sess.session_id.clone(),
                                sess.intro_mode.clone(),
                                sess.outro_mode.clone(),
                                sess.manual_skip.clone(),
                            ))
                        });
                        if let Some((content_id, session_id, intro_mode, outro_mode, manual_skip)) =
                            maybe_enrich
                        {
                            let duration_ms = event.duration_ms;
                            let anime_task = Arc::clone(&anime_hook);
                            let proxy_task = proxy_hook.clone();
                            let skip_guard = Arc::clone(&skip_session_hook);
                            let app_task = app_for_player.clone();
                            tauri::async_runtime::spawn(async move {
                                let proxy_sess = if !session_id.trim().is_empty() {
                                    proxy_task.get_session(&session_id).await
                                } else {
                                    None
                                };
                                let ranges = anime_task
                                    .skip_times(
                                        &content_id,
                                        duration_ms,
                                        proxy_sess.as_ref().and_then(|s| s.provider.as_deref()),
                                        proxy_sess.as_ref().and_then(|s| s.skip_ranges.as_ref()),
                                        proxy_sess.as_ref().and_then(|s| s.chapter_url.as_deref()),
                                        proxy_sess.as_ref().map(|s| s.referer.as_str()),
                                        proxy_sess.as_ref().map(|s| &s.headers),
                                    )
                                    .await;
                                let merged =
                                    merge_native_skip_ranges(manual_skip.as_ref(), Some(&ranges));
                                let still_active = skip_guard
                                    .lock()
                                    .ok()
                                    .and_then(|g| {
                                        g.as_ref().map(|s| {
                                            s.content_id == content_id && s.session_id == session_id
                                        })
                                    })
                                    .unwrap_or(false);
                                if still_active {
                                    if let Some(native_ranges) = merged {
                                        let _ = app_task
                                            .mirror_player()
                                            .set_skip_ranges_async(SetSkipRangesRequest {
                                                intro_mode,
                                                outro_mode,
                                                skip_ranges: Some(native_ranges),
                                            })
                                            .await;
                                    }
                                }
                            });
                        }
                    }
                    _ => {}
                }

                if is_no_token_player_error(ev) {
                    let app_close = app_for_player.clone();
                    tauri::async_runtime::spawn(async move {
                        let _ = app_close.mirror_player().close_async().await;
                    });
                }
            }));

            // Recover the local proxy listener when iOS returns the app to the foreground.
            let foreground_proxy = proxy.clone();
            let app_foreground = app.handle().clone();
            app.mirror_player()
                .set_foreground_handler(Arc::new(move || {
                    recover_foreground_proxy(foreground_proxy.clone());
                    tauri::async_runtime::spawn(profiles::resume_from_background(
                        app_foreground.clone(),
                    ));
                }));
            let presence_background = Arc::clone(&presence);
            let db_background = Arc::clone(&db);
            app.mirror_player()
                .set_background_handler(Arc::new(move || {
                    presence_background.background(&*db_background);
                }));

            let images_warm = Arc::clone(&images);
            let db_prune = Arc::clone(&db);
            tauri::async_runtime::spawn_blocking(move || {
                let _ = images_warm.stats();
                let _ = db_prune.prune_expired_catalog_cache();
            });

            tracing::info!("Mirror iOS initialized on {}", device_name.client_name());

            #[cfg(target_os = "ios")]
            if let Some(id) = host::machine_id().filter(|_| !cfg!(debug_assertions)) {
                let ping = mirror_core::telemetry::Ping::new(
                    &id,
                    "ios",
                    &host::os_version(),
                    env!("CARGO_PKG_VERSION"),
                );
                tauri::async_runtime::spawn(mirror_core::telemetry::run(
                    client.http_client().clone(),
                    Arc::clone(&db),
                    ping,
                ));
            }

            app.manage(AppState {
                client,
                anime,
                db,
                images,
                proxy,
                downloader,
                recommender,
                discovery,
                event_sink,
                device_name,
                prefetch_inflight: Arc::new(Mutex::new(HashSet::new())),
                up_next_inflight,
                native_skip_session,
                presence,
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
            get_discovery_movies,
            get_movie_imdb_rating,
            get_title_cast,
            get_title_imdb_rating,
            resolve_playback,
            list_anime_providers,
            resolve_anime_playback,
            get_anime_skip_times,
            map_mal_ids,
            play_native,
            set_native_audio_switch_feedback,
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
            open_external_url,
            vegaplay_open,
            profiles::profile_state,
            profiles::create_profile,
            profiles::update_profile,
            profiles::set_profile_pin,
            profiles::delete_profile,
            profiles::unlock_profile,
            profiles::recover_profile,
            profiles::lock_profile,
            profiles::profile_app_foregrounded,
            profiles::set_privacy_cover,
            profiles::preview_profile_image,
            profiles::get_history,
            profiles::get_title_progress,
            profiles::remove_from_history,
            profiles::clear_history,
        ])
        .build(tauri::generate_context!())
        .expect("error while building Mirror iOS application");

    app.run(|app_handle, event| {
        // Check the proxy listener on focus gain as a fallback for native foreground
        // notifications. RunEvent::Resumed fires on every tao poll on iOS.
        #[cfg(any(target_os = "ios", target_os = "android"))]
        if matches!(
            event,
            tauri::RunEvent::WindowEvent {
                event: tauri::WindowEvent::Focused(true),
                ..
            }
        ) {
            if let Some(state) = app_handle.try_state::<AppState>() {
                recover_foreground_proxy(state.proxy.clone());
            }
        }
        #[cfg(not(any(target_os = "ios", target_os = "android")))]
        {
            let _ = (app_handle, event);
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn vegaplay_url_is_limited_to_its_https_origin() {
        assert!(validate_vegaplay_url("https://vegaplay.im/movie/tt0111161").is_ok());
        for bad in [
            "http://vegaplay.im/movie/tt0111161",
            "https://vegaplay.im.example.com/",
            "https://www.vegaplay.im/",
            "https://vegaplay.im@example.com/",
            "https://user@vegaplay.im/",
            "https://vegaplay.im:8443/",
            "javascript:alert(1)",
        ] {
            assert!(validate_vegaplay_url(bad).is_err(), "{bad}");
        }
    }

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

    #[test]
    fn rebases_stale_ios_container_download_paths() {
        let current =
            Path::new("/var/mobile/Containers/Data/Application/NEW-UUID/Documents/Downloads");
        let stale_dir = "/var/mobile/Containers/Data/Application/OLD-UUID/Documents/Downloads";
        let stale_file =
            "/var/mobile/Containers/Data/Application/OLD-UUID/Documents/Downloads/Dark [abc123]/master.m3u8";

        assert_eq!(
            rebase_ios_container_path(stale_dir, current).as_deref(),
            Some("/var/mobile/Containers/Data/Application/NEW-UUID/Documents/Downloads")
        );
        assert_eq!(
            rebase_ios_container_path(stale_file, current).as_deref(),
            Some(
                "/var/mobile/Containers/Data/Application/NEW-UUID/Documents/Downloads/Dark [abc123]/master.m3u8"
            )
        );
        assert_eq!(
            rebase_ios_container_path(
                "/var/mobile/Containers/Data/Application/NEW-UUID/Documents/Downloads/Dark [abc123]/master.m3u8",
                current
            ),
            None
        );
        let trailing =
            Path::new("/var/mobile/Containers/Data/Application/NEW-UUID/Documents/Downloads/");
        assert_eq!(
            rebase_ios_container_path(
                "/var/mobile/Containers/Data/Application/NEW-UUID/Documents/Downloads/Dark [abc123]/master.m3u8",
                trailing
            ),
            None
        );
        assert_eq!(
            rebase_ios_container_path(stale_file, trailing).as_deref(),
            Some(
                "/var/mobile/Containers/Data/Application/NEW-UUID/Documents/Downloads/Dark [abc123]/master.m3u8"
            )
        );
    }

    #[test]
    fn marks_only_interrupted_non_anime_downloads_for_otp_when_token_missing() {
        let tmp = std::env::temp_dir().join(format!(
            "mirror-ios-interrupted-otp-{}",
            Utc::now().timestamp_nanos_opt().unwrap_or(1)
        ));
        std::fs::create_dir_all(&tmp).unwrap();
        let db = AppDb::open(&tmp.join("netmirror.db")).unwrap();
        let make = |id: &str, ott: &str, status: &str, error: &str| DownloadRecord {
            id: id.into(),
            ott: ott.into(),
            title_id: "t1".into(),
            content_id: id.into(),
            title: "Dark".into(),
            ep_label: String::new(),
            poster: String::new(),
            quality: "best".into(),
            audio_lang: "en".into(),
            status: status.into(),
            progress: 25.0,
            bytes_written: 1024,
            file_path: String::new(),
            file_exists: false,
            error: error.into(),
            created_at: 1,
            updated_at: 1,
            audio_tracks: Vec::new(),
            subtitle_tracks: Vec::new(),
    ..Default::default()
};
        db.upsert_download(&make("d-interrupted", "nf", "downloading", ""))
            .unwrap();
        db.upsert_download(&make("d-manual", "nf", "paused", ""))
            .unwrap();
        db.upsert_download(&make("d-anime", "anime", "downloading", ""))
            .unwrap();
        db.upsert_download(&make("d-err", "nf", "paused", "Custom error"))
            .unwrap();

        let interrupted = collect_interrupted_download_ids(&db.list_downloads().unwrap());
        assert_eq!(interrupted.len(), 2);
        db.mark_interrupted_downloads_paused().unwrap();
        mark_interrupted_downloads_needing_otp(&db, &interrupted);

        assert_eq!(
            db.get_download("d-interrupted").unwrap().unwrap().error,
            SESSION_EXPIRED_ERROR
        );
        assert_eq!(db.get_download("d-manual").unwrap().unwrap().error, "");
        assert_eq!(db.get_download("d-anime").unwrap().unwrap().error, "");
        assert_eq!(
            db.get_download("d-err").unwrap().unwrap().error,
            "Custom error"
        );
        let _ = std::fs::remove_dir_all(&tmp);
    }

    #[test]
    fn collects_only_interrupted_active_download_ids() {
        let make = |id: &str, status: &str| DownloadRecord {
            id: id.into(),
            ott: "nf".into(),
            title_id: "t1".into(),
            content_id: id.into(),
            title: "Dark".into(),
            ep_label: String::new(),
            poster: String::new(),
            quality: "best".into(),
            audio_lang: "en".into(),
            status: status.into(),
            progress: 10.0,
            bytes_written: 1024,
            file_path: String::new(),
            file_exists: false,
            error: String::new(),
            created_at: 1,
            updated_at: 1,
            audio_tracks: Vec::new(),
            subtitle_tracks: Vec::new(),
    ..Default::default()
};
        let ids = collect_interrupted_download_ids(&[
            make("d1", "downloading"),
            make("d2", "queued"),
            make("d3", "paused"),
            make("d4", "completed"),
            make("d5", "failed"),
        ]);
        assert_eq!(ids, vec!["d1", "d2"]);
    }

    #[test]
    fn validates_ios_external_url_schemes() {
        assert!(validate_ios_external_url(
            "https://github.com/devxsaurav/mirror/releases/tag/ios-v0.2.0"
        )
        .is_ok());
        assert!(validate_ios_external_url(
            "sidestore://install?url=https%3A%2F%2Fgithub.com%2Fdevxsaurav%2Fmirror%2Freleases%2Fdownload%2Fios-v0.2.0%2FMirror-v0.2.0-ios-unsigned.ipa"
        )
        .is_ok());
        assert!(validate_ios_external_url(
            "altstore://source?url=https%3A%2F%2Fraw.githubusercontent.com%2Fdevxsaurav%2Fmirror%2Freleases-meta%2Faltstore-source.json"
        )
        .is_ok());

        assert!(validate_ios_external_url("http://github.com/devxsaurav/mirror").is_err());
        assert!(validate_ios_external_url("file:///etc/passwd").is_err());
        assert!(validate_ios_external_url("javascript:alert(1)").is_err());
        assert!(validate_ios_external_url("https://user:pass@github.com/a").is_err());
        assert!(validate_ios_external_url("sidestore://").is_err());
        assert!(
            validate_ios_external_url("sidestore://unknown?url=https%3A%2F%2Fgithub.com%2Fa")
                .is_err()
        );
        assert!(validate_ios_external_url("sidestore://install").is_err());
        assert!(
            validate_ios_external_url("sidestore://install?url=javascript%3Aalert(1)").is_err()
        );
        assert!(validate_ios_external_url(
            "altstore://source?url=http%3A%2F%2Fexample.com%2Fa.json"
        )
        .is_err());
    }

    #[test]
    fn combine_all_search_results_distinguishes_total_failure_partial_success_and_empty() {
        let item = |ott: &str, id: &str, title: &str| SearchItem {
            id: id.into(),
            ott: ott.into(),
            title: title.into(),
            poster: String::new(),
        };

        // Total failure surfaces an error instead of returning an empty list.
        let total_err = combine_all_search_results(
            Err("nf down".into()),
            Err("pv down".into()),
            Err("hs down".into()),
            Err("anime down".into()),
        )
        .unwrap_err();
        assert!(total_err.contains("All search services failed"));
        assert!(total_err.contains("Netflix: nf down"));
        assert!(total_err.contains("Prime Video: pv down"));
        assert!(total_err.contains("Hotstar: hs down"));
        assert!(total_err.contains("Anime: anime down"));

        // True empty when all services succeed with zero results.
        let empty = combine_all_search_results(
            Ok(Vec::new()),
            Ok(Vec::new()),
            Ok(Vec::new()),
            Ok(Vec::new()),
        )
        .unwrap();
        assert!(empty.is_empty());

        // Partial success with empty successful service still returns Ok([]) rather than total failure.
        let partial_empty = combine_all_search_results(
            Ok(Vec::new()),
            Err("pv down".into()),
            Err("hs down".into()),
            Err("anime down".into()),
        )
        .unwrap();
        assert!(partial_empty.is_empty());

        // Partial success preserves items and interleaving order (NF, PV, HS round-robin, then 3:1 with Anime).
        let partial = combine_all_search_results(
            Ok(vec![item("nf", "n1", "N1"), item("nf", "n2", "N2")]),
            Err("pv down".into()),
            Ok(vec![item("hs", "h1", "H1"), item("hs", "h2", "H2")]),
            Ok(vec![item("anime", "a1", "A1")]),
        )
        .unwrap();
        let ids: Vec<&str> = partial.iter().map(|i| i.id.as_str()).collect();
        assert_eq!(ids, vec!["n1", "h1", "n2", "a1", "h2"]);

        // Single-source anime success when all NetMirror OTTs fail is preserved.
        let anime_only = combine_all_search_results(
            Err("nf down".into()),
            Err("pv down".into()),
            Err("hs down".into()),
            Ok(vec![item("anime", "a1", "A1")]),
        )
        .unwrap();
        assert_eq!(anime_only.len(), 1);
        assert_eq!(anime_only[0].id, "a1");
    }
}
