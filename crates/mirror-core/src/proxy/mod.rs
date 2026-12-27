use std::collections::HashMap;
use std::net::IpAddr;
use std::path::{Component, Path as FsPath, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;
use std::time::{Duration, Instant};

use axum::body::Body;
use axum::extract::{Path, Query, State};
use axum::http::{header, HeaderMap, HeaderValue, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::routing::get;
use axum::Router;
use bytes::Bytes;
use futures_util::StreamExt;
use reqwest::header::{REFERER, USER_AGENT};
use serde::{Deserialize, Serialize};
use tokio::io::{AsyncReadExt, AsyncSeekExt};
use tokio::sync::{Mutex, RwLock};
use tower_http::cors::{AllowOrigin, Any, CorsLayer};
use url::Url;
use uuid::Uuid;

use crate::anime::media_cache::{Hit, MediaCache, MAX_SEGMENT};
use crate::anime::{SkipRanges, StreamVariant};
use crate::cache::ImageCache;
use crate::db::AppDb;
use crate::downloader::sidecar_subs_dir_for;
use crate::events::{emit_typed, EventSink};
use crate::hls::{
    align_subtitle_vtt, build_external_subtitle_playlist, decode_proxy_url, encode_proxy_url,
    find_candidate_variants_for_segment, find_matching_variant,
    inject_external_subtitles_into_m3u8, normalize_subtitle_to_vtt, resolve_rel_url,
    rewrite_local_m3u8, rewrite_m3u8, srt_to_vtt, HlsExternalSubtitle,
};
use crate::netmirror::{NetMirrorClient, NetMirrorError, Ott};

/// Event emitted when the local HLS proxy receives `RefreshError::NoToken` while refreshing
/// a stream session or segment URL (e.g. so native players like AVPlayer can close and prompt OTP).
pub const EVENT_PROXY_NO_TOKEN: &str = "proxy-no-token";

const STREAM_UA: &str = "Mozilla/5.0 (X11; Linux x86_64; rv:130.0) Gecko/20100101 Firefox/130.0";
const NO_TOKEN_COOLDOWN: Duration = Duration::from_secs(3);
const IMAGE_PROXY_TIMEOUT: Duration = Duration::from_secs(10);
const SEGMENT_REFRESH_TIMEOUT: Duration = Duration::from_secs(15);
const MAX_REFRESH_VARIANT_SCANS: usize = 4;

#[derive(Clone)]
pub struct ProxyConfig {
    pub allowed_origins: Vec<String>,
    pub event_sink: Option<Arc<dyn EventSink>>,
}

impl std::fmt::Debug for ProxyConfig {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("ProxyConfig")
            .field("allowed_origins", &self.allowed_origins)
            .field("has_event_sink", &self.event_sink.is_some())
            .finish()
    }
}

impl Default for ProxyConfig {
    fn default() -> Self {
        Self {
            allowed_origins: vec![
                "http://localhost:1420".to_string(),
                "http://127.0.0.1:1420".to_string(),
                "http://localhost:5173".to_string(),
                "http://127.0.0.1:5173".to_string(),
            ],
            event_sink: None,
        }
    }
}

impl ProxyConfig {
    pub fn with_allowed_origins<I, S>(mut self, origins: I) -> Self
    where
        I: IntoIterator<Item = S>,
        S: Into<String>,
    {
        for origin in origins {
            let s = origin.into();
            if !s.is_empty() && !self.allowed_origins.contains(&s) {
                self.allowed_origins.push(s);
            }
        }
        self
    }

    /// Adds a dev host origin (e.g. from `TAURI_DEV_HOST`) for mobile/remote dev servers.
    pub fn with_dev_host(mut self, host: &str) -> Self {
        let clean = host.trim();
        if !clean.is_empty() {
            for port in [1420u16, 1422u16, 5173u16] {
                let origin = format!("http://{clean}:{port}");
                if !self.allowed_origins.contains(&origin) {
                    self.allowed_origins.push(origin);
                }
            }
        }
        self
    }

    /// Attaches an optional event sink so proxy auth failures (`NO_TOKEN`) can notify the host shell.
    pub fn with_event_sink(mut self, sink: Arc<dyn EventSink>) -> Self {
        self.event_sink = Some(sink);
        self
    }
}

#[derive(Debug, Clone)]
pub struct ProxyExternalSubtitle {
    pub url: String,
    pub label: String,
    pub language: String,
    pub mime_type: String,
    pub is_default: bool,
}

#[derive(Debug, Clone)]
pub struct StreamSession {
    pub ott: Ott,
    pub content_id: String,
    pub master_url: String,
    pub referer: String,
    pub headers: HashMap<String, String>,
    pub mime_type: String,
    pub external_subtitles: Vec<ProxyExternalSubtitle>,
    pub provider: Option<String>,
    pub chapter_url: Option<String>,
    pub skip_ranges: Option<SkipRanges>,
    /// Same video as separate files, one per quality. `master_url` is the one to start with.
    pub variants: Vec<StreamVariant>,
}

impl StreamSession {
    pub fn netmirror(ott: Ott, content_id: String, master_url: String, referer: String) -> Self {
        Self {
            ott,
            content_id,
            master_url,
            referer,
            headers: HashMap::new(),
            mime_type: crate::anime::MIME_HLS.to_string(),
            external_subtitles: Vec::new(),
            provider: None,
            chapter_url: None,
            skip_ranges: None,
            variants: Vec::new(),
        }
    }
}

/// Recent download speed, measured from what the player actually streams.
#[derive(Clone, Default)]
pub struct SpeedMeter(Arc<AtomicU64>);

impl SpeedMeter {
    /// Only the start of a response is timed: later on the player reads at its own pace.
    const SAMPLE_BYTES: u64 = 2 * 1024 * 1024;
    const MIN_SAMPLE_BYTES: u64 = 512 * 1024;

    /// Bits per second, or `None` before anything has been streamed.
    pub fn bits_per_sec(&self) -> Option<u64> {
        Some(self.0.load(Ordering::Relaxed)).filter(|b| *b > 0)
    }

    fn record(&self, bytes: u64, elapsed: Duration) {
        if bytes < Self::MIN_SAMPLE_BYTES {
            return;
        }
        let bps = (bytes as f64 * 8.0 / elapsed.as_secs_f64().max(0.001)) as u64;
        let next = match self.bits_per_sec() {
            Some(old) => (old * 6 + bps * 4) / 10,
            None => bps,
        };
        self.0.store(next.max(1), Ordering::Relaxed);
    }

    fn measure<S, E>(&self, body: S) -> impl futures_util::Stream<Item = Result<Bytes, E>>
    where
        S: futures_util::Stream<Item = Result<Bytes, E>>,
    {
        let meter = self.clone();
        let mut started: Option<Instant> = None;
        let mut bytes = 0u64;
        let mut done = false;
        body.inspect(move |chunk| {
            let Ok(chunk) = chunk else { return };
            if done {
                return;
            }
            let Some(start) = started else {
                started = Some(Instant::now());
                return;
            };
            bytes += chunk.len() as u64;
            if bytes >= Self::SAMPLE_BYTES {
                done = true;
                meter.record(bytes, start.elapsed());
            }
        })
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PlayableVariant {
    pub height: u32,
    pub url: String,
}

type RefreshedSegmentsMap = HashMap<String, (u64, HashMap<String, String>)>;

#[derive(Clone)]
pub struct ProxyState {
    pub client: Arc<NetMirrorClient>,
    pub db: Arc<AppDb>,
    pub images: Arc<ImageCache>,
    pub sessions: Arc<RwLock<HashMap<String, (StreamSession, u64)>>>,
    pub refreshed_segments: Arc<RwLock<RefreshedSegmentsMap>>,
    pub refresh_lock: Arc<Mutex<()>>,
    no_token_at: Arc<Mutex<Option<Instant>>>,
    pub local_subs: Arc<RwLock<HashMap<String, (String, u64)>>>,
    pub event_sink: Option<Arc<dyn EventSink>>,
    pub speed: SpeedMeter,
    seq: Arc<AtomicU64>,
    pub port: u16,
    listener: Option<Arc<Mutex<LocalListener>>>,
}

struct LocalListener {
    router: Router,
    task: tokio::task::JoinHandle<()>,
    health_url: String,
}

fn serve_local(socket: tokio::net::TcpListener, router: Router) -> tokio::task::JoinHandle<()> {
    tokio::spawn(async move {
        if let Err(error) = axum::serve(socket, router).await {
            tracing::error!("local proxy server stopped: {error}");
        }
    })
}

impl ProxyState {
    /// A suspended socket may stop accepting even while the server task is alive.
    /// Keep the original port so existing AVPlayer and WebView URLs stay valid.
    pub async fn recover_listener(&self) -> Result<(), String> {
        let Some(listener) = &self.listener else {
            return Ok(());
        };
        let Ok(mut server) = listener.try_lock() else {
            return Ok(());
        };
        let probe = reqwest::Client::builder()
            .no_proxy()
            .redirect(reqwest::redirect::Policy::none())
            .timeout(Duration::from_secs(2))
            .build()
            .map_err(|e| e.to_string())?;
        if !server.task.is_finished() {
            for _ in 0..2 {
                if probe
                    .get(&server.health_url)
                    .send()
                    .await
                    .is_ok_and(|r| r.status() == StatusCode::NO_CONTENT)
                {
                    return Ok(());
                }
            }
        }
        server.task.abort();
        if !server.task.is_finished() {
            let _ = (&mut server.task).await;
        }
        let socket = tokio::net::TcpListener::bind(("127.0.0.1", self.port))
            .await
            .map_err(|e| format!("local proxy restart failed: {e}"))?;
        server.task = serve_local(socket, server.router.clone());
        Ok(())
    }

    pub fn base_url(&self) -> String {
        format!("http://127.0.0.1:{}", self.port)
    }

    fn emit_no_token(&self, session_id: &str) {
        if let Some(sink) = &self.event_sink {
            emit_typed(
                sink.as_ref(),
                EVENT_PROXY_NO_TOKEN,
                &serde_json::json!({
                    "sessionId": session_id,
                    "reason": "NO_TOKEN",
                }),
            );
        }
    }

    pub async fn clear_no_token_cooldown(&self) {
        *self.no_token_at.lock().await = None;
    }

    pub async fn register_session(&self, session: StreamSession) -> (String, String) {
        let id = Uuid::new_v4().to_string();
        let is_mp4 = session.mime_type.eq_ignore_ascii_case("video/mp4");
        let seq = self.seq.fetch_add(1, Ordering::Relaxed);
        let mut evicted_ids = Vec::new();
        {
            let mut guard = self.sessions.write().await;
            if guard.len() >= 64 {
                let mut entries: Vec<(String, u64)> =
                    guard.iter().map(|(k, (_, ts))| (k.clone(), *ts)).collect();
                entries.sort_by_key(|(_, ts)| *ts);
                for (old_k, _) in entries.into_iter().take(16) {
                    guard.remove(&old_k);
                    evicted_ids.push(old_k);
                }
            }
            guard.insert(id.clone(), (session, seq));
        }
        if !evicted_ids.is_empty() {
            let mut seg_cache = self.refreshed_segments.write().await;
            for old_k in evicted_ids {
                seg_cache.remove(&old_k);
            }
        }
        self.clear_no_token_cooldown().await;
        let local_entry = if is_mp4 {
            format!("{}/media/{}", self.base_url(), id)
        } else {
            format!("{}/hls/{}/master.m3u8", self.base_url(), id)
        };
        (id, local_entry)
    }

    /// Local URLs for the other qualities of a fixed-quality session, highest first.
    pub fn variant_urls(&self, session_id: &str, variants: &[StreamVariant]) -> Vec<PlayableVariant> {
        variants
            .iter()
            .map(|v| PlayableVariant {
                height: v.height,
                url: format!("{}/media/{session_id}?h={}", self.base_url(), v.height),
            })
            .collect()
    }

    pub async fn get_session(&self, session_id: &str) -> Option<StreamSession> {
        self.sessions
            .read()
            .await
            .get(session_id)
            .map(|(s, _)| s.clone())
    }

    pub fn proxy_subtitle_url(&self, session_id: &str, upstream_url: &str) -> String {
        format!(
            "{}/hls/{session_id}/sub.vtt?u={}",
            self.base_url(),
            encode_proxy_url(upstream_url)
        )
    }

    pub async fn register_local_subtitle(&self, content: String, is_srt: bool) -> String {
        let vtt = if is_srt {
            srt_to_vtt(&content)
        } else {
            content
        };
        let id = Uuid::new_v4().to_string();
        let seq = self.seq.fetch_add(1, Ordering::Relaxed);
        {
            let mut guard = self.local_subs.write().await;
            if guard.len() >= 32 {
                let mut entries: Vec<(String, u64)> =
                    guard.iter().map(|(k, (_, ts))| (k.clone(), *ts)).collect();
                entries.sort_by_key(|(_, ts)| *ts);
                for (old_k, _) in entries.into_iter().take(8) {
                    guard.remove(&old_k);
                }
            }
            guard.insert(id.clone(), (vtt, seq));
        }
        format!("{}/local-sub/{}.vtt", self.base_url(), id)
    }
}

pub async fn start_proxy_server(
    client: Arc<NetMirrorClient>,
    db: Arc<AppDb>,
    images: Arc<ImageCache>,
) -> Result<ProxyState, String> {
    start_proxy_server_with_config(client, db, images, ProxyConfig::default()).await
}

pub async fn start_proxy_server_with_config(
    client: Arc<NetMirrorClient>,
    db: Arc<AppDb>,
    images: Arc<ImageCache>,
    config: ProxyConfig,
) -> Result<ProxyState, String> {
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0")
        .await
        .map_err(|e| format!("failed to bind local proxy: {e}"))?;
    let port = listener
        .local_addr()
        .map_err(|e| format!("local_addr error: {e}"))?
        .port();

    let mut state = ProxyState {
        listener: None,
        client,
        db,
        images,
        sessions: Arc::new(RwLock::new(HashMap::new())),
        refreshed_segments: Arc::new(RwLock::new(HashMap::new())),
        refresh_lock: Arc::new(Mutex::new(())),
        no_token_at: Arc::new(Mutex::new(None)),
        local_subs: Arc::new(RwLock::new(HashMap::new())),
        event_sink: config.event_sink.clone(),
        speed: SpeedMeter::default(),
        seq: Arc::new(AtomicU64::new(1)),
        port,
    };

    let allowed_origins: Vec<HeaderValue> = config
        .allowed_origins
        .iter()
        .filter_map(|o| HeaderValue::from_str(o).ok())
        .collect();
    let cors = CorsLayer::new()
        .allow_origin(AllowOrigin::list(allowed_origins))
        .allow_methods(Any)
        .allow_headers(Any);

    let health_path = format!("/health/{}", Uuid::new_v4());
    let app = Router::new()
        .route(&health_path, get(|| async { StatusCode::NO_CONTENT }))
        .route("/hls/{session_id}/master.m3u8", get(handle_master))
        .route(
            "/hls/{session_id}/media-variant.m3u8",
            get(handle_media_variant),
        )
        .route(
            "/hls/{session_id}/ext-sub/{sub_idx}",
            get(handle_external_subtitle_playlist),
        )
        .route("/hls/{session_id}/manifest.m3u8", get(handle_manifest))
        .route("/hls/{session_id}/manifest", get(handle_manifest))
        .route("/hls/{session_id}/seg.ts", get(handle_segment))
        .route("/hls/{session_id}/seg", get(handle_segment))
        .route("/hls/{session_id}/sub.vtt", get(handle_subtitle))
        .route("/hls/{session_id}/sub", get(handle_subtitle))
        .route("/media/{session_id}", get(handle_direct_media))
        .route("/local-sub/{sub_id}", get(handle_local_subtitle))
        .route("/img", get(handle_image))
        .route("/offline/{download_id}", get(handle_offline_file))
        .route(
            "/offline/{download_id}/sub/{sub_id}",
            get(handle_offline_subtitle),
        )
        .route(
            "/offline/{download_id}/{*asset}",
            get(handle_offline_hls_asset),
        )
        .layer(cors)
        .with_state(state.clone());

    // Only the host owns the supervisor. Router state has no reference back to it.
    state.listener = Some(Arc::new(Mutex::new(LocalListener {
        health_url: format!("{}{health_path}", state.base_url()),
        task: serve_local(listener, app.clone()),
        router: app,
    })));

    Ok(state)
}

#[derive(Deserialize)]
struct MediaQuery {
    /// Height of the variant to serve; the session's starting file when omitted.
    #[serde(default)]
    h: Option<u32>,
}

#[derive(Deserialize)]
struct UrlQuery {
    u: String,
    #[serde(default)]
    nocache: Option<u8>,
}

async fn handle_master(
    State(state): State<ProxyState>,
    Path(session_id): Path<String>,
) -> Response {
    let Some((mut sess, _)) = state.sessions.read().await.get(&session_id).cloned() else {
        return (StatusCode::NOT_FOUND, "unknown stream session").into_response();
    };

    let mut fetched = fetch_playlist(
        &state.client,
        sess.ott.is_anime(),
        &sess.master_url,
        &sess.referer,
        &sess.headers,
    )
    .await;
    if !sess.ott.is_anime()
        && matches!(
            fetched,
            Err((
                StatusCode::FORBIDDEN | StatusCode::GONE | StatusCode::UNAUTHORIZED,
                _
            ))
        )
    {
        match try_refresh_session(&state, &session_id, &sess).await {
            Ok(refreshed) => {
                sess = refreshed;
                fetched = fetch_text_with_headers(
                    &state.client,
                    &sess.master_url,
                    &sess.referer,
                    &sess.headers,
                )
                .await;
            }
            Err(RefreshError::NoToken) => {
                state.emit_no_token(&session_id);
                return (StatusCode::UNAUTHORIZED, "NO_TOKEN").into_response();
            }
            Err(RefreshError::NoTokenThrottled) => {
                return (StatusCode::UNAUTHORIZED, "NO_TOKEN").into_response();
            }
            Err(RefreshError::Failed) => {}
        }
    }

    match fetched {
        Ok((text, final_url)) => {
            let is_media_playlist =
                text.contains("#EXTINF:") && !text.contains("#EXT-X-STREAM-INF:");
            let rewritten = rewrite_m3u8(
                &text,
                &final_url,
                &state.base_url(),
                &session_id,
                !is_media_playlist,
            );
            let final_m3u8 = if !sess.external_subtitles.is_empty() {
                let ext_subs: Vec<HlsExternalSubtitle> = sess
                    .external_subtitles
                    .iter()
                    .map(|s| HlsExternalSubtitle {
                        label: s.label.clone(),
                        language: s.language.clone(),
                        is_default: s.is_default,
                    })
                    .collect();
                inject_external_subtitles_into_m3u8(
                    &rewritten,
                    &state.base_url(),
                    &session_id,
                    &ext_subs,
                )
            } else {
                rewritten
            };
            (
                StatusCode::OK,
                [
                    (header::CONTENT_TYPE, "application/vnd.apple.mpegurl"),
                    (header::CACHE_CONTROL, "no-store"),
                ],
                final_m3u8,
            )
                .into_response()
        }
        Err((code, msg)) => (code, msg).into_response(),
    }
}

async fn handle_media_variant(
    State(state): State<ProxyState>,
    Path(session_id): Path<String>,
) -> Response {
    let Some((sess, _)) = state.sessions.read().await.get(&session_id).cloned() else {
        return (StatusCode::NOT_FOUND, "unknown stream session").into_response();
    };
    match fetch_text_with_headers(
        &state.client,
        &sess.master_url,
        &sess.referer,
        &sess.headers,
    )
    .await
    {
        Ok((text, final_url)) => {
            let rewritten = rewrite_m3u8(&text, &final_url, &state.base_url(), &session_id, false);
            (
                StatusCode::OK,
                [
                    (header::CONTENT_TYPE, "application/vnd.apple.mpegurl"),
                    (header::CACHE_CONTROL, "no-store"),
                ],
                rewritten,
            )
                .into_response()
        }
        Err((code, msg)) => (code, msg).into_response(),
    }
}

async fn handle_external_subtitle_playlist(
    State(state): State<ProxyState>,
    Path((session_id, sub_idx)): Path<(String, String)>,
) -> Response {
    let Some((sess, _)) = state.sessions.read().await.get(&session_id).cloned() else {
        return (StatusCode::NOT_FOUND, "unknown stream session").into_response();
    };
    let clean = sub_idx.trim_end_matches(".m3u8");
    let Ok(idx) = clean.parse::<usize>() else {
        return (StatusCode::BAD_REQUEST, "invalid subtitle index").into_response();
    };
    let Some(sub) = sess.external_subtitles.get(idx) else {
        return (StatusCode::NOT_FOUND, "subtitle track not found").into_response();
    };
    let sub_url = state.proxy_subtitle_url(&session_id, &sub.url);
    let playlist = build_external_subtitle_playlist(&sub_url);
    (
        StatusCode::OK,
        [
            (header::CONTENT_TYPE, "application/vnd.apple.mpegurl"),
            (header::CACHE_CONTROL, "no-store"),
        ],
        playlist,
    )
        .into_response()
}

async fn handle_direct_media(
    State(state): State<ProxyState>,
    Path(session_id): Path<String>,
    Query(q): Query<MediaQuery>,
    req_headers: HeaderMap,
) -> Response {
    let Some((sess, _)) = state.sessions.read().await.get(&session_id).cloned() else {
        return (StatusCode::NOT_FOUND, "unknown stream session").into_response();
    };

    let source = q
        .h
        .and_then(|h| sess.variants.iter().find(|v| v.height == h))
        .map_or(&sess.master_url, |v| &v.url);
    let mut req = state.client.stream_client().get(source);
    req = apply_session_headers(req, &sess.referer, &sess.headers);
    if let Some(range) = req_headers.get(header::RANGE).and_then(|v| v.to_str().ok()) {
        req = req.header(reqwest::header::RANGE, range);
    }

    let resp = match req.send().await {
        Ok(r) => r,
        Err(e) => {
            return (StatusCode::BAD_GATEWAY, format!("media proxy error: {e}")).into_response()
        }
    };

    let status = StatusCode::from_u16(resp.status().as_u16()).unwrap_or(StatusCode::BAD_GATEWAY);
    if !status.is_success() && status != StatusCode::PARTIAL_CONTENT {
        return (status, "upstream media error").into_response();
    }

    let ct = resp
        .headers()
        .get(reqwest::header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .filter(|v| !v.trim().is_empty())
        .unwrap_or("video/mp4")
        .to_string();
    let content_len = resp
        .headers()
        .get(reqwest::header::CONTENT_LENGTH)
        .and_then(|v| v.to_str().ok())
        .map(ToString::to_string);
    let content_range = resp
        .headers()
        .get(reqwest::header::CONTENT_RANGE)
        .and_then(|v| v.to_str().ok())
        .map(ToString::to_string);
    let accept_ranges = resp
        .headers()
        .get(reqwest::header::ACCEPT_RANGES)
        .and_then(|v| v.to_str().ok())
        .unwrap_or("bytes")
        .to_string();

    let mut builder = Response::builder()
        .status(status)
        .header(header::CONTENT_TYPE, ct)
        .header(header::ACCEPT_RANGES, accept_ranges)
        .header(header::CACHE_CONTROL, "no-store");
    if let Some(len) = content_len {
        builder = builder.header(header::CONTENT_LENGTH, len);
    }
    if let Some(cr) = content_range {
        builder = builder.header(header::CONTENT_RANGE, cr);
    }

    let activity = sess.ott.is_anime().then(|| state.client.anime_cache.clone());
    let stream = state.speed.measure(resp.bytes_stream()).inspect(move |chunk| {
        if let (Some(cache), Ok(_)) = (&activity, chunk) {
            cache.playing();
        }
    });
    builder
        .body(Body::from_stream(stream))
        .unwrap_or_else(|_| (StatusCode::INTERNAL_SERVER_ERROR, "media body error").into_response())
}

async fn handle_manifest(
    State(state): State<ProxyState>,
    Path(session_id): Path<String>,
    Query(q): Query<UrlQuery>,
) -> Response {
    let Some(target) = decode_proxy_url(&q.u) else {
        return (StatusCode::BAD_REQUEST, "invalid url encoding").into_response();
    };
    let Some((sess, _)) = state.sessions.read().await.get(&session_id).cloned() else {
        return (StatusCode::NOT_FOUND, "unknown stream session").into_response();
    };

    match fetch_playlist(
        &state.client,
        sess.ott.is_anime(),
        &target,
        &sess.referer,
        &sess.headers,
    )
    .await
    {
        Ok((text, final_url)) => {
            let rewritten = rewrite_m3u8(&text, &final_url, &state.base_url(), &session_id, false);
            (
                StatusCode::OK,
                [
                    (header::CONTENT_TYPE, "application/vnd.apple.mpegurl"),
                    (header::CACHE_CONTROL, "no-store"),
                ],
                rewritten,
            )
                .into_response()
        }
        Err((StatusCode::FORBIDDEN | StatusCode::GONE | StatusCode::UNAUTHORIZED, _))
            if !sess.ott.is_anime() =>
        {
            match try_refresh_session(&state, &session_id, &sess).await {
                Ok(refreshed) => {
                    if let Ok((master_text, master_final)) = fetch_text_with_headers(
                        &state.client,
                        &refreshed.master_url,
                        &refreshed.referer,
                        &refreshed.headers,
                    )
                    .await
                    {
                        if let Some(matched_url) =
                            find_matching_variant(&master_text, &master_final, &target)
                        {
                            if let Ok((text, final_url)) = fetch_text_with_headers(
                                &state.client,
                                &matched_url,
                                &refreshed.referer,
                                &refreshed.headers,
                            )
                            .await
                            {
                                let rewritten = rewrite_m3u8(
                                    &text,
                                    &final_url,
                                    &state.base_url(),
                                    &session_id,
                                    false,
                                );
                                return (
                                    StatusCode::OK,
                                    [
                                        (header::CONTENT_TYPE, "application/vnd.apple.mpegurl"),
                                        (header::CACHE_CONTROL, "no-store"),
                                    ],
                                    rewritten,
                                )
                                    .into_response();
                            }
                        }
                    }
                }
                Err(RefreshError::NoToken) => {
                    state.emit_no_token(&session_id);
                    return (StatusCode::UNAUTHORIZED, "NO_TOKEN").into_response();
                }
                Err(RefreshError::NoTokenThrottled) => {
                    return (StatusCode::UNAUTHORIZED, "NO_TOKEN").into_response();
                }
                Err(RefreshError::Failed) => {}
            }
            (
                StatusCode::BAD_GATEWAY,
                "stream token expired and refresh failed",
            )
                .into_response()
        }
        Err((code, msg)) => (code, msg).into_response(),
    }
}

async fn handle_segment(
    State(state): State<ProxyState>,
    Path(session_id): Path<String>,
    Query(q): Query<UrlQuery>,
) -> Response {
    let Some(target) = decode_proxy_url(&q.u) else {
        return (StatusCode::BAD_REQUEST, "invalid segment url").into_response();
    };
    let target_path = Url::parse(&target).ok().map(|u| u.path().to_string());
    let sess_entry = state.sessions.read().await.get(&session_id).cloned();
    let is_anime = sess_entry.as_ref().is_some_and(|(s, _)| s.ott.is_anime());
    let mut referer = sess_entry
        .as_ref()
        .map(|(s, _)| s.referer.clone())
        .unwrap_or_else(|| state.client.stream_referer());
    let extra_headers = sess_entry
        .as_ref()
        .map(|(s, _)| s.headers.clone())
        .unwrap_or_default();

    let mut active_url = if let Some(ref path) = target_path {
        state
            .refreshed_segments
            .read()
            .await
            .get(&session_id)
            .and_then(|(_, map)| map.get(path).cloned())
            .unwrap_or_else(|| target.clone())
    } else {
        target.clone()
    };

    let cache = state.client.anime_cache.clone();
    let master = sess_entry.as_ref().map(|(s, _)| s.master_url.clone());
    if is_anime {
        cache.playing();
        if let Some(hit) = cache.get(&active_url, &referer, &extra_headers, false) {
            return (
                [
                    (header::CONTENT_TYPE, hit.content_type),
                    (header::CACHE_CONTROL, "no-store"),
                ],
                hit.body,
            )
                .into_response();
        }
    }
    let started = Instant::now();
    let req = apply_session_headers(
        state.client.stream_client().get(&active_url),
        &referer,
        &extra_headers,
    );
    let mut resp = match req.send().await {
        Ok(r) => r,
        Err(e) => return (StatusCode::BAD_GATEWAY, format!("segment error: {e}")).into_response(),
    };

    let mut status =
        StatusCode::from_u16(resp.status().as_u16()).unwrap_or(StatusCode::BAD_GATEWAY);

    if !is_anime
        && matches!(
            status,
            StatusCode::FORBIDDEN | StatusCode::GONE | StatusCode::UNAUTHORIZED
        )
    {
        if let (Some((sess, seq_before)), Some(path)) = (sess_entry, target_path.as_ref()) {
            match try_refresh_segment_url(&state, &session_id, &sess, seq_before, path).await {
                Ok(Some((fresh_url, fresh_referer))) => {
                    active_url = fresh_url;
                    referer = fresh_referer;
                    let retry_req = apply_session_headers(
                        state.client.stream_client().get(&active_url),
                        &referer,
                        &extra_headers,
                    );
                    if let Ok(retry_resp) = retry_req.send().await {
                        status = StatusCode::from_u16(retry_resp.status().as_u16())
                            .unwrap_or(StatusCode::BAD_GATEWAY);
                        resp = retry_resp;
                    }
                }
                Err(RefreshError::NoToken) => {
                    state.emit_no_token(&session_id);
                    return (StatusCode::UNAUTHORIZED, "NO_TOKEN").into_response();
                }
                Err(RefreshError::NoTokenThrottled) => {
                    return (StatusCode::UNAUTHORIZED, "NO_TOKEN").into_response();
                }
                _ => {}
            }
        }
    }

    if !status.is_success() {
        return (status, "upstream segment error").into_response();
    }

    let upstream_ct = resp
        .headers()
        .get(reqwest::header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .unwrap_or("video/mp2t")
        .to_lowercase();

    let lower_target = target.to_ascii_lowercase();
    let ct = if is_anime
        && (upstream_ct.contains("mp4")
            || lower_target.contains(".m4s")
            || lower_target.contains(".mp4"))
    {
        "video/mp4"
    } else if upstream_ct.contains("font")
        || upstream_ct.contains("image")
        || upstream_ct.contains("javascript")
        || upstream_ct.contains("octet-stream")
        || lower_target.contains(".woff2")
        || lower_target.contains(".jpg")
        || lower_target.contains(".js")
    {
        "video/mp2t"
    } else if upstream_ct.contains("vtt") || lower_target.contains(".vtt") {
        "text/vtt; charset=utf-8"
    } else {
        "video/mp2t"
    };

    // Tee without delaying the first byte. Only commit a complete, successful response.
    let expires = is_anime
        .then(|| MediaCache::expiry(&resp, &active_url, false))
        .flatten();
    let expected = resp.content_length();
    let final_url = resp.url().to_string();
    let mut saved = expires
        .filter(|_| expected.unwrap_or(0) <= MAX_SEGMENT as u64)
        .map(|_| bytes::BytesMut::new());
    let stream = state
        .speed
        .measure(resp.bytes_stream())
        .map(Some)
        .chain(futures_util::stream::iter([None]))
        .filter_map(move |part| {
            match &part {
                Some(Ok(chunk)) => {
                    if let Some(buf) = &mut saved {
                        if buf.len() + chunk.len() > MAX_SEGMENT {
                            saved = None;
                        } else {
                            buf.extend_from_slice(chunk);
                        }
                    }
                }
                Some(Err(_)) => saved = None,
                None => {
                    if let (Some(buf), Some(expiry)) = (saved.take(), expires) {
                        if expected.is_none_or(|n| n == buf.len() as u64) {
                            if let Some(master) = &master {
                                cache.observe(master, buf.len() as u64, started.elapsed());
                            }
                            cache.put(
                                &active_url,
                                &referer,
                                &extra_headers,
                                expiry,
                                Hit {
                                    body: buf.freeze(),
                                    final_url: final_url.clone(),
                                    content_type: ct,
                                },
                                false,
                            );
                        }
                    }
                }
            }
            futures_util::future::ready(part)
        });
    Response::builder()
        .status(StatusCode::OK)
        .header(header::CONTENT_TYPE, ct)
        .header(header::CACHE_CONTROL, if is_anime { "no-store" } else { "public, max-age=300" })
        .body(Body::from_stream(stream))
        .unwrap_or_else(|_| {
            (StatusCode::INTERNAL_SERVER_ERROR, "stream body error").into_response()
        })
}

async fn handle_subtitle(
    State(state): State<ProxyState>,
    Path(session_id): Path<String>,
    Query(q): Query<UrlQuery>,
) -> Response {
    let Some(target) = decode_proxy_url(&q.u) else {
        return (StatusCode::BAD_REQUEST, "invalid sub url").into_response();
    };
    let sess = state
        .sessions
        .read()
        .await
        .get(&session_id)
        .map(|(s, _)| s.clone());
    let referer = sess
        .as_ref()
        .map(|s| s.referer.clone())
        .unwrap_or_else(|| state.client.stream_referer());
    let ott = sess.as_ref().map(|s| s.ott);
    let extra_headers = sess.map(|s| s.headers).unwrap_or_default();

    match fetch_text_with_headers(&state.client, &target, &referer, &extra_headers).await {
        Ok((text, _)) => {
            let body = align_subtitle_vtt(ott, normalize_subtitle_to_vtt(&text));
            (
                StatusCode::OK,
                [(header::CONTENT_TYPE, "text/vtt; charset=utf-8")],
                body,
            )
                .into_response()
        }
        Err((code, msg)) => (code, msg).into_response(),
    }
}

async fn handle_local_subtitle(
    State(state): State<ProxyState>,
    Path(sub_id): Path<String>,
) -> Response {
    let key = sub_id.trim_end_matches(".vtt");
    match state
        .local_subs
        .read()
        .await
        .get(key)
        .map(|(v, _)| v.clone())
    {
        Some(vtt) => (
            StatusCode::OK,
            [(header::CONTENT_TYPE, "text/vtt; charset=utf-8")],
            vtt,
        )
            .into_response(),
        None => (StatusCode::NOT_FOUND, "subtitle not found").into_response(),
    }
}

fn is_safe_public_http_url(raw: &str) -> bool {
    let Ok(parsed) = Url::parse(raw) else {
        return false;
    };
    if !matches!(parsed.scheme(), "http" | "https") {
        return false;
    }
    let Some(host) = parsed.host_str() else {
        return false;
    };
    let lower = host.trim().to_ascii_lowercase();
    if lower.is_empty()
        || lower == "localhost"
        || lower.ends_with(".localhost")
        || lower.ends_with(".local")
        || lower.ends_with(".internal")
    {
        return false;
    }
    let stripped = lower.trim_start_matches('[').trim_end_matches(']');
    if let Ok(ip) = stripped.parse::<IpAddr>() {
        return match ip {
            IpAddr::V4(v4) => {
                !v4.is_loopback()
                    && !v4.is_private()
                    && !v4.is_link_local()
                    && !v4.is_unspecified()
                    && !v4.is_broadcast()
                    && !v4.is_multicast()
            }
            IpAddr::V6(v6) => {
                let seg0 = v6.segments()[0];
                let is_ula = (seg0 & 0xfe00) == 0xfc00;
                let is_link_local = (seg0 & 0xffc0) == 0xfe80;
                !v6.is_loopback()
                    && !v6.is_unspecified()
                    && !v6.is_multicast()
                    && !is_ula
                    && !is_link_local
            }
        };
    }
    true
}

async fn handle_image(State(state): State<ProxyState>, Query(q): Query<UrlQuery>) -> Response {
    let Some(target) = decode_proxy_url(&q.u) else {
        return (StatusCode::BAD_REQUEST, "invalid image url").into_response();
    };
    if !is_safe_public_http_url(&target) {
        return (StatusCode::FORBIDDEN, "disallowed image host").into_response();
    }
    let bypass = q.nocache.unwrap_or(0) == 1;
    let referer = state.client.stream_referer();
    match tokio::time::timeout(
        IMAGE_PROXY_TIMEOUT,
        state
            .images
            .get_or_fetch_with_referer(&target, bypass, &referer),
    )
    .await
    {
        Ok(Ok((bytes, ct))) => {
            let cache_ctrl = if bypass {
                "no-store"
            } else {
                "public, max-age=604800"
            };
            Response::builder()
                .status(StatusCode::OK)
                .header(header::CONTENT_TYPE, ct)
                .header(header::CACHE_CONTROL, cache_ctrl)
                .body(Body::from(bytes))
                .unwrap_or_else(|_| {
                    (StatusCode::INTERNAL_SERVER_ERROR, "image error").into_response()
                })
        }
        Ok(Err(e)) => (StatusCode::BAD_GATEWAY, e).into_response(),
        Err(_) => (StatusCode::GATEWAY_TIMEOUT, "image fetch timed out").into_response(),
    }
}

/// Resolves the directory root of an offline HLS download (either `rec.file_path` is a
/// directory or it points to a `.m3u8` file inside that directory).
fn offline_hls_dir(file_path: &str) -> Option<(PathBuf, PathBuf)> {
    let p = FsPath::new(file_path);
    if p.is_dir() {
        let master = p.join("master.m3u8");
        if master.is_file() {
            return Some((p.to_path_buf(), master));
        }
        let index = p.join("index.m3u8");
        if index.is_file() {
            return Some((p.to_path_buf(), index));
        }
        return None;
    }
    if file_path.to_ascii_lowercase().ends_with(".m3u8") {
        let dir = p.parent()?.to_path_buf();
        return Some((dir, p.to_path_buf()));
    }
    None
}

fn sanitize_relative_asset(asset: &str) -> Option<PathBuf> {
    if asset.is_empty() || asset.contains('\\') {
        return None;
    }
    let mut rel = PathBuf::new();
    for comp in FsPath::new(asset).components() {
        match comp {
            Component::Normal(seg) => rel.push(seg),
            _ => return None,
        }
    }
    if rel.as_os_str().is_empty() {
        None
    } else {
        Some(rel)
    }
}

async fn handle_offline_subtitle(
    State(state): State<ProxyState>,
    Path((download_id, sub_id)): Path<(String, String)>,
) -> Response {
    let Ok(Some(rec)) = state.db.get_download(&download_id) else {
        return (StatusCode::NOT_FOUND, "download not found").into_response();
    };
    let clean_id = sub_id.trim_end_matches(".vtt");
    let Some(track) = rec
        .subtitle_tracks
        .iter()
        .find(|t| t.id == clean_id || t.file_path == sub_id)
    else {
        return (StatusCode::NOT_FOUND, "subtitle track not found").into_response();
    };

    let target_path = {
        let raw = FsPath::new(&track.file_path);
        if raw.is_absolute() && raw.is_file() {
            raw.to_path_buf()
        } else if let Some(rel) = sanitize_relative_asset(&track.file_path) {
            if let Some((hls_dir, _)) = offline_hls_dir(&rec.file_path) {
                hls_dir.join(rel)
            } else {
                sidecar_subs_dir_for(&rec.file_path, &rec.id).join(rel)
            }
        } else {
            return (StatusCode::BAD_REQUEST, "invalid subtitle path").into_response();
        }
    };

    match tokio::fs::read_to_string(&target_path).await {
        Ok(text) => {
            let clean = text.trim_start_matches('\u{feff}');
            let body = if clean.trim_start().starts_with("WEBVTT") {
                clean.to_string()
            } else {
                srt_to_vtt(clean)
            };
            // Downloads keep the subtitle file as it came, so it is aligned here on the way out.
            let body = align_subtitle_vtt(Ott::from_str_opt(&rec.ott), body);
            (
                StatusCode::OK,
                [
                    (header::CONTENT_TYPE, "text/vtt; charset=utf-8"),
                    (header::CACHE_CONTROL, "no-store"),
                ],
                body,
            )
                .into_response()
        }
        Err(_) => (StatusCode::NOT_FOUND, "subtitle file missing on disk").into_response(),
    }
}

async fn handle_offline_hls_asset(
    State(state): State<ProxyState>,
    Path((download_id, asset)): Path<(String, String)>,
    headers: HeaderMap,
) -> Response {
    let Ok(Some(rec)) = state.db.get_download(&download_id) else {
        return (StatusCode::NOT_FOUND, "download not found").into_response();
    };
    let Some((hls_dir, _)) = offline_hls_dir(&rec.file_path) else {
        return (StatusCode::NOT_FOUND, "download is not a local HLS folder").into_response();
    };
    let Some(rel) = sanitize_relative_asset(&asset) else {
        return (StatusCode::BAD_REQUEST, "invalid asset path").into_response();
    };
    let target_path = hls_dir.join(rel);
    let lower = asset.to_ascii_lowercase();
    if lower.ends_with(".m3u8") {
        match tokio::fs::read_to_string(&target_path).await {
            Ok(text) => {
                let prefix = format!("{}/offline/{download_id}", state.base_url());
                let rewritten = rewrite_local_m3u8(&text, &prefix);
                (
                    StatusCode::OK,
                    [
                        (header::CONTENT_TYPE, "application/vnd.apple.mpegurl"),
                        (header::CACHE_CONTROL, "no-store"),
                    ],
                    rewritten,
                )
                    .into_response()
            }
            Err(_) => (StatusCode::NOT_FOUND, "playlist not found").into_response(),
        }
    } else if lower.ends_with(".vtt") {
        match tokio::fs::read_to_string(&target_path).await {
            Ok(text) => (
                StatusCode::OK,
                [
                    (header::CONTENT_TYPE, "text/vtt; charset=utf-8"),
                    (header::CACHE_CONTROL, "no-store"),
                ],
                align_subtitle_vtt(Ott::from_str_opt(&rec.ott), text),
            )
                .into_response(),
            Err(_) => (StatusCode::NOT_FOUND, "subtitle file missing on disk").into_response(),
        }
    } else {
        let ct = if lower.ends_with(".ts") || lower.ends_with(".m2ts") {
            "video/mp2t"
        } else if lower.ends_with(".m4s") || lower.ends_with(".mp4") {
            "video/mp4"
        } else {
            "application/octet-stream"
        };
        serve_local_file_with_ranges(&target_path, ct, &headers).await
    }
}

async fn handle_offline_file(
    State(state): State<ProxyState>,
    Path(download_id): Path<String>,
    headers: HeaderMap,
) -> Response {
    let Ok(Some(rec)) = state.db.get_download(&download_id) else {
        return (StatusCode::NOT_FOUND, "download not found").into_response();
    };

    // If this download was saved in no-remux local HLS mode, serve its master playlist
    // with URIs rewritten to `/offline/{download_id}/{asset}`.
    if let Some((_hls_dir, playlist_path)) = offline_hls_dir(&rec.file_path) {
        return match tokio::fs::read_to_string(&playlist_path).await {
            Ok(text) => {
                let prefix = format!("{}/offline/{download_id}", state.base_url());
                let rewritten = rewrite_local_m3u8(&text, &prefix);
                (
                    StatusCode::OK,
                    [
                        (header::CONTENT_TYPE, "application/vnd.apple.mpegurl"),
                        (header::CACHE_CONTROL, "no-store"),
                    ],
                    rewritten,
                )
                    .into_response()
            }
            Err(_) => (StatusCode::NOT_FOUND, "playlist missing on disk").into_response(),
        };
    }

    let path = PathBuf::from(&rec.file_path);
    let ct = if rec.file_path.to_ascii_lowercase().ends_with(".mkv") {
        "video/x-matroska"
    } else {
        "video/mp4"
    };
    serve_local_file_with_ranges(&path, ct, &headers).await
}

async fn serve_local_file_with_ranges(path: &FsPath, ct: &str, headers: &HeaderMap) -> Response {
    let mut file = match tokio::fs::File::open(path).await {
        Ok(f) => f,
        Err(_) => return (StatusCode::NOT_FOUND, "file missing on disk").into_response(),
    };
    let file_size = match file.metadata().await {
        Ok(m) if m.is_file() => m.len(),
        Ok(_) => return (StatusCode::NOT_FOUND, "not a regular file").into_response(),
        Err(_) => return (StatusCode::INTERNAL_SERVER_ERROR, "stat error").into_response(),
    };

    if let Some(range_hdr) = headers.get(header::RANGE).and_then(|v| v.to_str().ok()) {
        if let Some((start, end)) = parse_byte_range(range_hdr, file_size) {
            let len = end - start + 1;
            if file.seek(std::io::SeekFrom::Start(start)).await.is_ok() {
                let mut buf = vec![0u8; len.min(4 * 1024 * 1024) as usize];
                if let Ok(n) = file.read(&mut buf).await {
                    buf.truncate(n);
                    let actual_end = start + (n as u64).saturating_sub(1);
                    return Response::builder()
                        .status(StatusCode::PARTIAL_CONTENT)
                        .header(header::CONTENT_TYPE, ct)
                        .header(header::ACCEPT_RANGES, "bytes")
                        .header(
                            header::CONTENT_RANGE,
                            format!("bytes {start}-{actual_end}/{file_size}"),
                        )
                        .header(header::CONTENT_LENGTH, n)
                        .body(Body::from(buf))
                        .unwrap_or_else(|_| StatusCode::INTERNAL_SERVER_ERROR.into_response());
                }
            }
        } else {
            return Response::builder()
                .status(StatusCode::RANGE_NOT_SATISFIABLE)
                .header(header::CONTENT_RANGE, format!("bytes */{file_size}"))
                .body(Body::empty())
                .unwrap_or_else(|_| StatusCode::RANGE_NOT_SATISFIABLE.into_response());
        }
    }

    let stream = futures_util::stream::try_unfold(file, |mut f| async move {
        let mut buf = vec![0u8; 256 * 1024];
        match f.read(&mut buf).await {
            Ok(0) => Ok(None),
            Ok(n) => {
                buf.truncate(n);
                Ok(Some((bytes::Bytes::from(buf), f)))
            }
            Err(e) => Err(e),
        }
    });

    Response::builder()
        .status(StatusCode::OK)
        .header(header::CONTENT_TYPE, ct)
        .header(header::ACCEPT_RANGES, "bytes")
        .header(header::CONTENT_LENGTH, file_size)
        .body(Body::from_stream(stream))
        .unwrap_or_else(|_| StatusCode::INTERNAL_SERVER_ERROR.into_response())
}

fn parse_byte_range(hdr: &str, size: u64) -> Option<(u64, u64)> {
    let rest = hdr.strip_prefix("bytes=")?;
    let (s, e) = rest.split_once('-')?;
    let start: u64 = s.parse().ok()?;
    let end: u64 = if e.is_empty() {
        size.saturating_sub(1)
    } else {
        e.parse::<u64>().ok()?.min(size.saturating_sub(1))
    };
    if start <= end && start < size {
        Some((start, end))
    } else {
        None
    }
}

pub(crate) fn apply_session_headers(
    mut req: reqwest::RequestBuilder,
    referer: &str,
    extra: &HashMap<String, String>,
) -> reqwest::RequestBuilder {
    let has_ua = extra.keys().any(|k| k.eq_ignore_ascii_case("user-agent"));
    let has_ref = extra.keys().any(|k| k.eq_ignore_ascii_case("referer"));
    if !has_ua {
        req = req.header(USER_AGENT, STREAM_UA);
    }
    if !has_ref && !referer.trim().is_empty() {
        req = req.header(REFERER, referer);
    }
    for (k, v) in extra {
        if let (Ok(name), Ok(val)) = (
            reqwest::header::HeaderName::from_bytes(k.trim().as_bytes()),
            reqwest::header::HeaderValue::from_str(v),
        ) {
            req = req.header(name, val);
        }
    }
    req
}

async fn fetch_text(
    client: &NetMirrorClient,
    url: &str,
    referer: &str,
) -> Result<(String, String), (StatusCode, String)> {
    fetch_text_with_headers(client, url, referer, &HashMap::new()).await
}

async fn fetch_text_with_headers(
    client: &NetMirrorClient,
    url: &str,
    referer: &str,
    extra_headers: &HashMap<String, String>,
) -> Result<(String, String), (StatusCode, String)> {
    fetch_playlist(client, false, url, referer, extra_headers).await
}

async fn fetch_playlist(
    client: &NetMirrorClient,
    anime: bool,
    url: &str,
    referer: &str,
    extra_headers: &HashMap<String, String>,
) -> Result<(String, String), (StatusCode, String)> {
    if anime {
        if let Some(hit) = client.anime_cache.get(url, referer, extra_headers, true) {
            return Ok((
                String::from_utf8_lossy(&hit.body).into_owned(),
                hit.final_url,
            ));
        }
    }
    let req = apply_session_headers(client.http_client().get(url), referer, extra_headers);
    let resp = req
        .send()
        .await
        .map_err(|e| (StatusCode::BAD_GATEWAY, format!("upstream error: {e}")))?;

    let status = StatusCode::from_u16(resp.status().as_u16()).unwrap_or(StatusCode::BAD_GATEWAY);
    let final_url = resp.url().to_string();
    if !status.is_success() {
        return Err((status, format!("upstream HTTP {status}")));
    }
    let expires = anime
        .then(|| MediaCache::expiry(&resp, url, true))
        .flatten();
    let text = resp
        .text()
        .await
        .map_err(|e| (StatusCode::BAD_GATEWAY, format!("read error: {e}")))?;
    if let Some(expiry) = expires {
        client.anime_cache.put(
            url,
            referer,
            extra_headers,
            expiry,
            Hit {
                body: Bytes::copy_from_slice(text.as_bytes()),
                final_url: final_url.clone(),
                content_type: "application/vnd.apple.mpegurl",
            },
            true,
        );
    }
    Ok((text, final_url))
}

enum RefreshError {
    NoToken,
    NoTokenThrottled,
    Failed,
}

async fn try_refresh_session(
    state: &ProxyState,
    session_id: &str,
    old: &StreamSession,
) -> Result<StreamSession, RefreshError> {
    let _guard = state.refresh_lock.lock().await;
    try_refresh_session_locked(state, session_id, old).await
}

async fn try_refresh_session_locked(
    state: &ProxyState,
    session_id: &str,
    old: &StreamSession,
) -> Result<StreamSession, RefreshError> {
    if let Some(ts) = *state.no_token_at.lock().await {
        if ts.elapsed() < NO_TOKEN_COOLDOWN {
            return Err(RefreshError::NoTokenThrottled);
        }
    }

    let Some(token) = state.db.get_token().ok().flatten() else {
        *state.no_token_at.lock().await = Some(Instant::now());
        return Err(RefreshError::NoToken);
    };
    let resolved = state
        .client
        .resolve(old.ott, &old.content_id, &token)
        .await
        .map_err(|e| match e {
            NetMirrorError::NoToken => RefreshError::NoToken,
            _ => RefreshError::Failed,
        });
    let resolved = match resolved {
        Ok(r) => {
            *state.no_token_at.lock().await = None;
            r
        }
        Err(RefreshError::NoToken) => {
            *state.no_token_at.lock().await = Some(Instant::now());
            return Err(RefreshError::NoToken);
        }
        Err(other) => return Err(other),
    };
    let updated = StreamSession {
        ott: old.ott,
        content_id: old.content_id.clone(),
        master_url: resolved.url,
        referer: resolved.referer,
        headers: old.headers.clone(),
        mime_type: old.mime_type.clone(),
        external_subtitles: old.external_subtitles.clone(),
        provider: old.provider.clone(),
        chapter_url: old.chapter_url.clone(),
        skip_ranges: old.skip_ranges.clone(),
        variants: old.variants.clone(),
    };
    let seq = state.seq.fetch_add(1, Ordering::Relaxed);
    state
        .sessions
        .write()
        .await
        .insert(session_id.to_string(), (updated.clone(), seq));
    Ok(updated)
}

async fn try_refresh_segment_url(
    state: &ProxyState,
    session_id: &str,
    old: &StreamSession,
    seq_before: u64,
    target_path: &str,
) -> Result<Option<(String, String)>, RefreshError> {
    let _guard = state.refresh_lock.lock().await;

    if let Some((latest_sess, latest_seq)) = state.sessions.read().await.get(session_id).cloned() {
        if latest_seq > seq_before {
            if let Some((_, map)) = state.refreshed_segments.read().await.get(session_id) {
                if let Some(fresh_url) = map.get(target_path) {
                    return Ok(Some((fresh_url.clone(), latest_sess.referer)));
                }
            }
        }
    }

    let refreshed = try_refresh_session_locked(state, session_id, old).await?;
    let scan_result = tokio::time::timeout(SEGMENT_REFRESH_TIMEOUT, async {
        let Ok((master_text, master_final)) =
            fetch_text(&state.client, &refreshed.master_url, &refreshed.referer).await
        else {
            return HashMap::new();
        };

        let variant_urls =
            find_candidate_variants_for_segment(&master_text, &master_final, target_path);
        let mut seg_map = HashMap::new();
        for v_url in variant_urls.into_iter().take(MAX_REFRESH_VARIANT_SCANS) {
            if let Ok((v_text, v_final)) =
                fetch_text(&state.client, &v_url, &refreshed.referer).await
            {
                let base = Url::parse(&v_final).ok();
                for line in v_text.lines() {
                    let trimmed = line.trim();
                    if trimmed.is_empty() || trimmed.starts_with('#') {
                        continue;
                    }
                    let abs = resolve_rel_url(base.as_ref(), trimmed);
                    if let Ok(parsed) = Url::parse(&abs) {
                        seg_map.insert(parsed.path().to_string(), abs);
                    }
                }
                if seg_map.contains_key(target_path) {
                    break;
                }
            }
        }
        seg_map
    })
    .await;

    let seg_map = match scan_result {
        Ok(map) => map,
        Err(_) => return Ok(None),
    };

    let matched = seg_map.get(target_path).cloned();
    let seq = state
        .sessions
        .read()
        .await
        .get(session_id)
        .map(|(_, s)| *s)
        .unwrap_or(seq_before + 1);
    {
        let mut cache = state.refreshed_segments.write().await;
        if cache.len() >= 32 {
            cache.clear();
        }
        cache
            .entry(session_id.to_string())
            .and_modify(|(s, existing)| {
                *s = seq;
                existing.extend(seg_map.clone());
            })
            .or_insert((seq, seg_map));
    }

    Ok(matched.map(|u| (u, refreshed.referer)))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::db::DownloadRecord;

    #[test]
    fn test_sanitize_relative_asset_blocks_traversal() {
        assert!(sanitize_relative_asset("../etc/passwd").is_none());
        assert!(sanitize_relative_asset("/abs/path.ts").is_none());
        assert!(sanitize_relative_asset(r"foo\bar.ts").is_none());
        assert_eq!(
            sanitize_relative_asset("v_00001.ts"),
            Some(PathBuf::from("v_00001.ts"))
        );
    }

    #[tokio::test]
    async fn foreground_reuses_healthy_listener_and_rebinds_lost_socket() {
        let client = Arc::new(NetMirrorClient::new());
        let images = Arc::new(ImageCache::new(
            std::env::temp_dir().join(Uuid::new_v4().to_string()),
            client.stream_client().clone(),
        ));
        let proxy = start_proxy_server(client, Arc::new(AppDb::open_in_memory().unwrap()), images)
            .await
            .unwrap();
        let supervisor = proxy.listener.as_ref().unwrap();
        let initial = supervisor.lock().await.task.id();
        proxy.recover_listener().await.unwrap();
        assert_eq!(initial, supervisor.lock().await.task.id());
        supervisor.lock().await.task.abort();
        tokio::task::yield_now().await;
        proxy.recover_listener().await.unwrap();
        let server = supervisor.lock().await;
        assert_ne!(initial, server.task.id());
        assert_eq!(
            reqwest::get(&server.health_url).await.unwrap().status(),
            StatusCode::NO_CONTENT
        );
        server.task.abort();
    }

    #[tokio::test]
    async fn test_proxy_serves_local_hls_folder_download() {
        let tmp = std::env::temp_dir().join(format!("mirror-hls-test-{}", Uuid::new_v4()));
        let hls_dir = tmp.join("dl-hls");
        std::fs::create_dir_all(&hls_dir).unwrap();
        std::fs::write(
            hls_dir.join("master.m3u8"),
            "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=2000000\nvideo.m3u8\n",
        )
        .unwrap();
        std::fs::write(
            hls_dir.join("video.m3u8"),
            "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n#EXTINF:5.000,\nv_00000.ts\n#EXT-X-ENDLIST\n",
        )
        .unwrap();
        std::fs::write(hls_dir.join("v_00000.ts"), b"\x47\x40\x00\x10FAKE_TS").unwrap();

        let db = Arc::new(AppDb::open_in_memory().unwrap());
        let master_path = hls_dir.join("master.m3u8").to_string_lossy().to_string();
        db.upsert_download(&DownloadRecord {
            id: "dl-1".into(),
            ott: "nf".into(),
            title_id: "t1".into(),
            content_id: "c1".into(),
            title: "Test".into(),
            ep_label: "".into(),
            poster: "".into(),
            quality: "best".into(),
            audio_lang: "en".into(),
            status: "completed".into(),
            progress: 100.0,
            bytes_written: 12,
            file_path: master_path,
            file_exists: true,
            error: String::new(),
            created_at: 1,
            updated_at: 1,
            audio_tracks: Vec::new(),
            subtitle_tracks: Vec::new(),
    ..Default::default()
})
        .unwrap();

        let client = Arc::new(NetMirrorClient::new());
        let images = Arc::new(ImageCache::new(
            tmp.join("imgs"),
            client.stream_client().clone(),
        ));
        let proxy = start_proxy_server(Arc::clone(&client), Arc::clone(&db), images)
            .await
            .unwrap();

        let master_resp = client
            .http_client()
            .get(format!("{}/offline/dl-1", proxy.base_url()))
            .send()
            .await
            .unwrap();
        assert_eq!(master_resp.status(), 200);
        let master_body = master_resp.text().await.unwrap();
        assert!(master_body.contains(&format!("{}/offline/dl-1/video.m3u8", proxy.base_url())));

        let seg_resp = client
            .http_client()
            .get(format!("{}/offline/dl-1/v_00000.ts", proxy.base_url()))
            .send()
            .await
            .unwrap();
        assert_eq!(seg_resp.status(), 200);
        assert_eq!(
            seg_resp.bytes().await.unwrap().as_ref(),
            b"\x47\x40\x00\x10FAKE_TS"
        );

        let _ = std::fs::remove_dir_all(&tmp);
    }

    #[tokio::test]
    async fn test_proxy_throttles_concurrent_no_token_refreshes() {
        use std::sync::atomic::AtomicUsize;

        struct CountingSink(AtomicUsize);
        impl EventSink for CountingSink {
            fn emit_json(&self, event: &str, _payload: serde_json::Value) {
                if event == EVENT_PROXY_NO_TOKEN {
                    self.0.fetch_add(1, Ordering::Relaxed);
                }
            }
        }

        let resolve_calls = Arc::new(AtomicUsize::new(0));
        let resolve_calls_route = Arc::clone(&resolve_calls);

        let upstream = Router::new()
            .route(
                "/player.php",
                get(move || {
                    let counter = Arc::clone(&resolve_calls_route);
                    async move {
                        counter.fetch_add(1, Ordering::Relaxed);
                        r#"{"status":"otp","video_link":""}"#
                    }
                }),
            )
            .route(
                "/seg/{name}",
                get(|| async { (StatusCode::FORBIDDEN, "expired") }),
            );

        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let up_port = listener.local_addr().unwrap().port();
        tokio::spawn(async move {
            let _ = axum::serve(listener, upstream).await;
        });

        let tmp = std::env::temp_dir().join(format!("mirror-proxy-notok-{}", Uuid::new_v4()));
        let db = Arc::new(AppDb::open_in_memory().unwrap());
        db.set_token("expired-token").unwrap();

        let client = Arc::new(NetMirrorClient::with_base_url(format!(
            "http://127.0.0.1:{up_port}/"
        )));
        let images = Arc::new(ImageCache::new(
            tmp.join("imgs"),
            client.stream_client().clone(),
        ));
        let sink = Arc::new(CountingSink(AtomicUsize::new(0)));
        let sink_dyn: Arc<dyn EventSink> = sink.clone();
        let proxy = start_proxy_server_with_config(
            Arc::clone(&client),
            Arc::clone(&db),
            images,
            ProxyConfig::default().with_event_sink(sink_dyn),
        )
        .await
        .unwrap();

        let (session_id, _) = proxy
            .register_session(StreamSession::netmirror(
                Ott::Nf,
                "c1".into(),
                format!("http://127.0.0.1:{up_port}/master.m3u8"),
                "https://net52.cc".into(),
            ))
            .await;

        let mut handles = Vec::new();
        for idx in 0..4 {
            let http = client.http_client().clone();
            let seg_url = format!("http://127.0.0.1:{up_port}/seg/{idx}.ts");
            let encoded = crate::hls::encode_proxy_url(&seg_url);
            let req_url = format!("{}/hls/{session_id}/seg.ts?u={encoded}", proxy.base_url());
            handles.push(tokio::spawn(async move {
                http.get(req_url).send().await.unwrap().status().as_u16()
            }));
        }

        for h in handles {
            assert_eq!(h.await.unwrap(), 401);
        }

        assert_eq!(resolve_calls.load(Ordering::Relaxed), 1);
        assert_eq!(sink.0.load(Ordering::Relaxed), 1);

        let _ = std::fs::remove_dir_all(&tmp);
    }

    #[tokio::test]
    async fn test_proxy_serves_offline_sidecar_subtitles() {
        let tmp = std::env::temp_dir().join(format!("mirror-sub-proxy-{}", Uuid::new_v4()));
        std::fs::create_dir_all(&tmp).unwrap();
        let mp4_path = tmp.join("Movie [dl-sub].mp4");
        std::fs::write(&mp4_path, b"FAKE_MP4").unwrap();
        let subs_dir = sidecar_subs_dir_for(&mp4_path.to_string_lossy(), "dl-sub");
        std::fs::create_dir_all(&subs_dir).unwrap();
        std::fs::write(
            subs_dir.join("sub_0.vtt"),
            "WEBVTT\n\n00:00:01.000 --> 00:00:03.000\nOffline subtitle cue\n",
        )
        .unwrap();

        let db = Arc::new(AppDb::open_in_memory().unwrap());
        db.upsert_download(&DownloadRecord {
            id: "dl-sub".into(),
            ott: "nf".into(),
            title_id: "t1".into(),
            content_id: "c1".into(),
            title: "Movie".into(),
            ep_label: String::new(),
            poster: String::new(),
            quality: "best".into(),
            audio_lang: "en".into(),
            status: "completed".into(),
            progress: 100.0,
            bytes_written: 8,
            file_path: mp4_path.to_string_lossy().to_string(),
            file_exists: true,
            error: String::new(),
            created_at: 1,
            updated_at: 1,
            audio_tracks: Vec::new(),
            subtitle_tracks: vec![crate::db::DownloadedSubtitleTrack {
                id: "sub_0".into(),
                lang: "en".into(),
                name: "English".into(),
                is_default: true,
                forced: false,
                file_path: "sub_0.vtt".into(),
            }],
    ..Default::default()
})
        .unwrap();

        let client = Arc::new(NetMirrorClient::new());
        let images = Arc::new(ImageCache::new(
            tmp.join("imgs"),
            client.stream_client().clone(),
        ));
        let proxy = start_proxy_server(Arc::clone(&client), Arc::clone(&db), images)
            .await
            .unwrap();

        let ok_resp = client
            .http_client()
            .get(format!("{}/offline/dl-sub/sub/sub_0.vtt", proxy.base_url()))
            .send()
            .await
            .unwrap();
        assert_eq!(ok_resp.status(), 200);
        assert!(ok_resp
            .headers()
            .get(reqwest::header::CONTENT_TYPE)
            .and_then(|v| v.to_str().ok())
            .is_some_and(|ct| ct.contains("text/vtt")));
        let body = ok_resp.text().await.unwrap();
        assert!(body.contains("Offline subtitle cue"));
        assert!(body.contains("00:00:00.200 --> 00:00:02.200"), "{body}");

        let missing_resp = client
            .http_client()
            .get(format!(
                "{}/offline/dl-sub/sub/sub_99.vtt",
                proxy.base_url()
            ))
            .send()
            .await
            .unwrap();
        assert_eq!(missing_resp.status(), 404);

        let _ = std::fs::remove_dir_all(&tmp);
    }

    #[tokio::test]
    async fn test_proxy_anime_headers_subtitles_mp4_range_and_no_otp_event() {
        use std::sync::atomic::AtomicUsize;

        struct CountingSink(AtomicUsize);
        impl EventSink for CountingSink {
            fn emit_json(&self, event: &str, _payload: serde_json::Value) {
                if event == EVENT_PROXY_NO_TOKEN {
                    self.0.fetch_add(1, Ordering::Relaxed);
                }
            }
        }

        let upstream = Router::new()
            .route(
                "/anime/master.m3u8",
                get(|headers: HeaderMap| async move {
                    if headers
                        .get(header::AUTHORIZATION)
                        .and_then(|v| v.to_str().ok())
                        != Some("Bearer anime-tok")
                    {
                        return (StatusCode::UNAUTHORIZED, "unauthorized").into_response();
                    }
                    (
                        StatusCode::OK,
                        "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1500000\n720p.m3u8\n",
                    )
                        .into_response()
                }),
            )
            .route(
                "/anime/en.ass",
                get(|| async {
                    "[Script Info]\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\nDialogue: 0,0:00:02.00,0:00:05.00,Default,,0,0,0,,Anime line\n"
                }),
            )
            .route(
                "/anime/video.mp4",
                get(|headers: HeaderMap| async move {
                    if let Some(range) = headers.get(header::RANGE).and_then(|v| v.to_str().ok()) {
                        if range == "bytes=0-3" {
                            return Response::builder()
                                .status(StatusCode::PARTIAL_CONTENT)
                                .header(header::CONTENT_TYPE, "video/mp4")
                                .header(header::CONTENT_RANGE, "bytes 0-3/8")
                                .header(header::CONTENT_LENGTH, "4")
                                .body(Body::from("ftyp"))
                                .unwrap();
                        }
                    }
                    (StatusCode::OK, [(header::CONTENT_TYPE, "video/mp4")], "ftypisom")
                        .into_response()
                }),
            )
            .route(
                "/anime/403.m3u8",
                get(|| async { (StatusCode::FORBIDDEN, "forbidden") }),
            );

        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let up_port = listener.local_addr().unwrap().port();
        tokio::spawn(async move {
            let _ = axum::serve(listener, upstream).await;
        });

        let tmp = std::env::temp_dir().join(format!("mirror-anime-proxy-{}", Uuid::new_v4()));
        let db = Arc::new(AppDb::open_in_memory().unwrap());
        let client = Arc::new(NetMirrorClient::new());
        let images = Arc::new(ImageCache::new(
            tmp.join("imgs"),
            client.stream_client().clone(),
        ));
        let sink = Arc::new(CountingSink(AtomicUsize::new(0)));
        let sink_dyn: Arc<dyn EventSink> = sink.clone();
        let proxy = start_proxy_server_with_config(
            Arc::clone(&client),
            Arc::clone(&db),
            images,
            ProxyConfig::default().with_event_sink(sink_dyn),
        )
        .await
        .unwrap();

        let mut hdrs = HashMap::new();
        hdrs.insert("Authorization".into(), "Bearer anime-tok".into());
        let (hls_id, hls_url) = proxy
            .register_session(StreamSession {
                ott: Ott::Anime,
                content_id: "1:sub:1".into(),
                master_url: format!("http://127.0.0.1:{up_port}/anime/master.m3u8"),
                referer: "https://anime.example/".into(),
                headers: hdrs,
                mime_type: crate::anime::MIME_HLS.into(),
                external_subtitles: vec![ProxyExternalSubtitle {
                    url: format!("http://127.0.0.1:{up_port}/anime/en.ass"),
                    label: "English".into(),
                    language: "en".into(),
                    mime_type: "text/x-ssa".into(),
                    is_default: true,
                }],
                provider: Some("animeonsen".into()),
                chapter_url: None,
                skip_ranges: None,
                variants: Vec::new(),
            })
            .await;

        let master = client
            .http_client()
            .get(&hls_url)
            .send()
            .await
            .unwrap()
            .text()
            .await
            .unwrap();
        assert!(master.contains("TYPE=SUBTITLES,GROUP-ID=\"ext-subs\""));
        assert!(master.contains(&format!("/hls/{hls_id}/ext-sub/0.m3u8")));

        let ext_sub_pl = client
            .http_client()
            .get(format!("{}/hls/{hls_id}/ext-sub/0.m3u8", proxy.base_url()))
            .send()
            .await
            .unwrap()
            .text()
            .await
            .unwrap();
        assert!(ext_sub_pl.contains(&format!("/hls/{hls_id}/sub.vtt?u=")));

        let sub_vtt =
            client
                .http_client()
                .get(proxy.proxy_subtitle_url(
                    &hls_id,
                    &format!("http://127.0.0.1:{up_port}/anime/en.ass"),
                ))
                .send()
                .await
                .unwrap()
                .text()
                .await
                .unwrap();
        assert!(sub_vtt.starts_with("WEBVTT\n\n"));
        assert!(sub_vtt.contains("Anime line"));
        assert!(!sub_vtt.contains("X-TIMESTAMP-MAP"));

        // Direct MP4 proxy with Range support
        let (_mp4_id, mp4_url) = proxy
            .register_session(StreamSession {
                ott: Ott::Anime,
                content_id: "1:sub:2".into(),
                master_url: format!("http://127.0.0.1:{up_port}/anime/video.mp4"),
                referer: "https://animegg.example/".into(),
                headers: HashMap::new(),
                mime_type: crate::anime::MIME_MP4.into(),
                external_subtitles: Vec::new(),
                provider: Some("animegg".into()),
                chapter_url: None,
                skip_ranges: None,
                variants: Vec::new(),
            })
            .await;
        assert!(mp4_url.contains("/media/"));
        let partial = client
            .http_client()
            .get(&mp4_url)
            .header(reqwest::header::RANGE, "bytes=0-3")
            .send()
            .await
            .unwrap();
        assert_eq!(partial.status(), 206);
        assert_eq!(partial.text().await.unwrap(), "ftyp");
        assert!(client.anime_cache.playback_active());

        // Fixed-quality sources expose every file; an unknown height plays the starting one.
        let base = format!("http://127.0.0.1:{up_port}/anime");
        let variants = vec![
            StreamVariant {
                height: 1080,
                url: format!("{base}/missing.mp4"),
            },
            StreamVariant {
                height: 720,
                url: format!("{base}/video.mp4"),
            },
        ];
        let mut session = proxy.get_session(&_mp4_id).await.unwrap();
        session.variants = variants.clone();
        let (id, start_url) = proxy.register_session(session).await;
        let urls = proxy.variant_urls(&id, &variants);
        assert_eq!(urls[1].url, format!("{start_url}?h=720"));
        let status = |url: String| {
            let http = client.http_client().clone();
            async move { http.get(url).send().await.unwrap().status().as_u16() }
        };
        assert_eq!(status(urls[1].url.clone()).await, 200);
        assert_eq!(status(urls[0].url.clone()).await, 404);
        assert_eq!(status(format!("{start_url}?h=99")).await, 200);

        // Anime 403 must never emit EVENT_PROXY_NO_TOKEN
        let (_err_id, err_url) = proxy
            .register_session(StreamSession {
                ott: Ott::Anime,
                content_id: "1:sub:3".into(),
                master_url: format!("http://127.0.0.1:{up_port}/anime/403.m3u8"),
                referer: String::new(),
                headers: HashMap::new(),
                mime_type: crate::anime::MIME_HLS.into(),
                external_subtitles: Vec::new(),
                provider: Some("anizone".into()),
                chapter_url: None,
                skip_ranges: None,
                variants: Vec::new(),
            })
            .await;
        let forbidden = client.http_client().get(&err_url).send().await.unwrap();
        assert_eq!(forbidden.status(), 403);
        assert_eq!(sink.0.load(Ordering::Relaxed), 0);

        let _ = std::fs::remove_dir_all(&tmp);
    }

    #[tokio::test]
    async fn test_proxy_serves_offline_fmp4_hls_with_init_map_and_range() {
        let tmp = std::env::temp_dir().join(format!("mirror-offline-fmp4-{}", Uuid::new_v4()));
        let dir = tmp.join("Show [dl-fmp4]");
        std::fs::create_dir_all(&dir).unwrap();
        let master_path = dir.join("master.m3u8");
        std::fs::write(
            &master_path,
            "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-STREAM-INF:BANDWIDTH=2000000\nvideo.m3u8\n",
        )
        .unwrap();
        std::fs::write(
            dir.join("video.m3u8"),
            "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXT-X-TARGETDURATION:6\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-MAP:URI=\"v_init.mp4\"\n#EXTINF:5.000,\nv_00000.m4s\n#EXT-X-ENDLIST\n",
        )
        .unwrap();
        std::fs::write(dir.join("v_init.mp4"), b"ftypisomINIT").unwrap();
        std::fs::write(dir.join("v_00000.m4s"), b"moofmdatSEG0").unwrap();

        let db = Arc::new(AppDb::open_in_memory().unwrap());
        db.upsert_download(&DownloadRecord {
            id: "dl-fmp4".into(),
            ott: "nf".into(),
            title_id: "t1".into(),
            content_id: "c1".into(),
            title: "Show".into(),
            ep_label: String::new(),
            poster: String::new(),
            quality: "best".into(),
            audio_lang: "en".into(),
            status: "completed".into(),
            progress: 100.0,
            bytes_written: 24,
            file_path: master_path.to_string_lossy().to_string(),
            file_exists: true,
            error: String::new(),
            created_at: 1,
            updated_at: 1,
            audio_tracks: Vec::new(),
            subtitle_tracks: Vec::new(),
    ..Default::default()
})
        .unwrap();

        let client = Arc::new(NetMirrorClient::new());
        let images = Arc::new(ImageCache::new(
            tmp.join("imgs"),
            client.stream_client().clone(),
        ));
        let proxy = start_proxy_server(Arc::clone(&client), Arc::clone(&db), images)
            .await
            .unwrap();

        let video_pl = client
            .http_client()
            .get(format!("{}/offline/dl-fmp4/video.m3u8", proxy.base_url()))
            .send()
            .await
            .unwrap()
            .text()
            .await
            .unwrap();
        assert!(video_pl.contains(&format!(
            "#EXT-X-MAP:URI=\"{}/offline/dl-fmp4/v_init.mp4\"",
            proxy.base_url()
        )));
        assert!(video_pl.contains(&format!("{}/offline/dl-fmp4/v_00000.m4s", proxy.base_url())));

        let init_resp = client
            .http_client()
            .get(format!("{}/offline/dl-fmp4/v_init.mp4", proxy.base_url()))
            .header(reqwest::header::RANGE, "bytes=0-3")
            .send()
            .await
            .unwrap();
        assert_eq!(init_resp.status(), 206);
        assert_eq!(
            init_resp
                .headers()
                .get(reqwest::header::CONTENT_TYPE)
                .and_then(|v| v.to_str().ok()),
            Some("video/mp4")
        );
        assert_eq!(init_resp.text().await.unwrap(), "ftyp");

        let seg_resp = client
            .http_client()
            .get(format!("{}/offline/dl-fmp4/v_00000.m4s", proxy.base_url()))
            .send()
            .await
            .unwrap();
        assert_eq!(seg_resp.status(), 200);
        assert_eq!(
            seg_resp
                .headers()
                .get(reqwest::header::CONTENT_TYPE)
                .and_then(|v| v.to_str().ok()),
            Some("video/mp4")
        );
        assert_eq!(seg_resp.text().await.unwrap(), "moofmdatSEG0");

        let _ = std::fs::remove_dir_all(&tmp);
    }

    #[tokio::test]
    async fn test_proxy_master_does_not_refresh_on_transient_502() {
        use std::sync::atomic::AtomicUsize;

        let resolve_calls = Arc::new(AtomicUsize::new(0));
        let resolve_calls_route = Arc::clone(&resolve_calls);
        let upstream = Router::new()
            .route(
                "/player.php",
                get(move || {
                    let counter = Arc::clone(&resolve_calls_route);
                    async move {
                        counter.fetch_add(1, Ordering::Relaxed);
                        r#"{"status":"otp","video_link":""}"#
                    }
                }),
            )
            .route(
                "/master.m3u8",
                get(|| async { (StatusCode::BAD_GATEWAY, "transient upstream error") }),
            );

        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let up_port = listener.local_addr().unwrap().port();
        tokio::spawn(async move {
            let _ = axum::serve(listener, upstream).await;
        });

        let tmp = std::env::temp_dir().join(format!("mirror-proxy-502-{}", Uuid::new_v4()));
        let db = Arc::new(AppDb::open_in_memory().unwrap());
        db.set_token("valid-token").unwrap();
        let client = Arc::new(NetMirrorClient::with_base_url(format!(
            "http://127.0.0.1:{up_port}/"
        )));
        let images = Arc::new(ImageCache::new(
            tmp.join("imgs"),
            client.stream_client().clone(),
        ));
        let proxy = start_proxy_server(Arc::clone(&client), Arc::clone(&db), images)
            .await
            .unwrap();
        let (session_id, master_url) = proxy
            .register_session(StreamSession::netmirror(
                Ott::Nf,
                "c1".into(),
                format!("http://127.0.0.1:{up_port}/master.m3u8"),
                "https://net52.cc".into(),
            ))
            .await;

        let resp = client.http_client().get(master_url).send().await.unwrap();
        assert_eq!(resp.status(), StatusCode::BAD_GATEWAY);
        assert_eq!(resolve_calls.load(Ordering::Relaxed), 0);
        assert!(proxy.get_session(&session_id).await.is_some());

        let _ = std::fs::remove_dir_all(&tmp);
    }

    #[tokio::test]
    async fn test_proxy_clear_no_token_cooldown_allows_immediate_refresh() {
        use std::sync::atomic::AtomicUsize;

        let resolve_calls = Arc::new(AtomicUsize::new(0));
        let resolve_calls_route = Arc::clone(&resolve_calls);
        let upstream = Router::new().route(
            "/player.php",
            get(move || {
                let counter = Arc::clone(&resolve_calls_route);
                async move {
                    counter.fetch_add(1, Ordering::Relaxed);
                    r#"{"status":"otp","video_link":""}"#
                }
            }),
        );

        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let up_port = listener.local_addr().unwrap().port();
        tokio::spawn(async move {
            let _ = axum::serve(listener, upstream).await;
        });

        let tmp = std::env::temp_dir().join(format!("mirror-proxy-cooldown-{}", Uuid::new_v4()));
        let db = Arc::new(AppDb::open_in_memory().unwrap());
        db.set_token("expired-token").unwrap();
        let client = Arc::new(NetMirrorClient::with_base_url(format!(
            "http://127.0.0.1:{up_port}/"
        )));
        let images = Arc::new(ImageCache::new(
            tmp.join("imgs"),
            client.stream_client().clone(),
        ));
        let proxy = start_proxy_server(Arc::clone(&client), Arc::clone(&db), images)
            .await
            .unwrap();
        let (session_id, _) = proxy
            .register_session(StreamSession::netmirror(
                Ott::Nf,
                "c1".into(),
                format!("http://127.0.0.1:{up_port}/master.m3u8"),
                "https://net52.cc".into(),
            ))
            .await;
        let sess = proxy.get_session(&session_id).await.unwrap();

        assert!(matches!(
            try_refresh_session(&proxy, &session_id, &sess).await,
            Err(RefreshError::NoToken)
        ));
        assert!(matches!(
            try_refresh_session(&proxy, &session_id, &sess).await,
            Err(RefreshError::NoTokenThrottled)
        ));
        assert_eq!(resolve_calls.load(Ordering::Relaxed), 1);

        proxy.clear_no_token_cooldown().await;
        assert!(matches!(
            try_refresh_session(&proxy, &session_id, &sess).await,
            Err(RefreshError::NoToken)
        ));
        assert_eq!(resolve_calls.load(Ordering::Relaxed), 2);

        let _ = std::fs::remove_dir_all(&tmp);
    }

    #[tokio::test]
    async fn speed_is_measured_from_the_start_of_large_responses_only() {
        let meter = SpeedMeter::default();
        let play = |chunks: usize, size: usize| {
            let body = futures_util::stream::iter((0..chunks).map(move |_| {
                std::thread::sleep(Duration::from_millis(2));
                Ok::<_, std::io::Error>(Bytes::from(vec![0u8; size]))
            }));
            let body = meter.measure(body);
            async move { body.for_each(|_| async {}).await }
        };
        play(3, 1000).await;
        assert_eq!(meter.bits_per_sec(), None);
        play(6, 1024 * 1024).await;
        assert!(meter.bits_per_sec().unwrap() > 0);
    }
}
