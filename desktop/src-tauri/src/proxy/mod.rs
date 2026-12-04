use std::collections::HashMap;
use std::net::IpAddr;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, OnceLock};

use axum::body::Body;
use axum::extract::{Path, Query, State};
use axum::http::{header, HeaderMap, HeaderValue, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::routing::get;
use axum::Router;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use base64::Engine;
use regex::Regex;
use reqwest::header::{REFERER, USER_AGENT};
use serde::Deserialize;

const STREAM_UA: &str =
    "Mozilla/5.0 (X11; Linux x86_64; rv:130.0) Gecko/20100101 Firefox/130.0";
use tokio::io::{AsyncReadExt, AsyncSeekExt};
use tokio::sync::RwLock;
use tower_http::cors::{AllowOrigin, Any, CorsLayer};
use url::Url;
use uuid::Uuid;

use crate::cache::ImageCache;
use crate::db::AppDb;
use crate::netmirror::{NetMirrorClient, Ott, STREAM_REFERER};

#[derive(Debug, Clone)]
pub struct StreamSession {
    pub ott: Ott,
    pub content_id: String,
    pub master_url: String,
    pub referer: String,
}

#[derive(Clone)]
pub struct ProxyState {
    pub client: Arc<NetMirrorClient>,
    pub db: Arc<AppDb>,
    pub images: Arc<ImageCache>,
    pub sessions: Arc<RwLock<HashMap<String, (StreamSession, u64)>>>,
    pub local_subs: Arc<RwLock<HashMap<String, (String, u64)>>>,
    seq: Arc<AtomicU64>,
    pub port: u16,
}

impl ProxyState {
    pub fn base_url(&self) -> String {
        format!("http://127.0.0.1:{}", self.port)
    }

    pub async fn register_session(&self, session: StreamSession) -> (String, String) {
        let id = Uuid::new_v4().to_string();
        let seq = self.seq.fetch_add(1, Ordering::Relaxed);
        {
            let mut guard = self.sessions.write().await;
            // Evict oldest sessions rather than clearing active ones
            if guard.len() >= 64 {
                let mut entries: Vec<(String, u64)> =
                    guard.iter().map(|(k, (_, ts))| (k.clone(), *ts)).collect();
                entries.sort_by_key(|(_, ts)| *ts);
                for (old_k, _) in entries.into_iter().take(16) {
                    guard.remove(&old_k);
                }
            }
            guard.insert(id.clone(), (session, seq));
        }
        let local_master = format!("{}/hls/{}/master.m3u8", self.base_url(), id);
        (id, local_master)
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
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0")
        .await
        .map_err(|e| format!("failed to bind local proxy: {e}"))?;
    let port = listener
        .local_addr()
        .map_err(|e| format!("local_addr error: {e}"))?
        .port();

    let state = ProxyState {
        client,
        db,
        images,
        sessions: Arc::new(RwLock::new(HashMap::new())),
        local_subs: Arc::new(RwLock::new(HashMap::new())),
        seq: Arc::new(AtomicU64::new(1)),
        port,
    };

    let allowed_origins = [
        HeaderValue::from_static("tauri://localhost"),
        HeaderValue::from_static("http://tauri.localhost"),
        HeaderValue::from_static("https://tauri.localhost"),
        HeaderValue::from_static("http://localhost:1420"),
        HeaderValue::from_static("http://127.0.0.1:1420"),
        HeaderValue::from_static("http://localhost:5173"),
        HeaderValue::from_static("http://127.0.0.1:5173"),
    ];
    let cors = CorsLayer::new()
        .allow_origin(AllowOrigin::list(allowed_origins))
        .allow_methods(Any)
        .allow_headers(Any);

    let app = Router::new()
        .route("/hls/{session_id}/master.m3u8", get(handle_master))
        .route("/hls/{session_id}/manifest.m3u8", get(handle_manifest))
        .route("/hls/{session_id}/manifest", get(handle_manifest))
        .route("/hls/{session_id}/seg.ts", get(handle_segment))
        .route("/hls/{session_id}/seg", get(handle_segment))
        .route("/hls/{session_id}/sub.vtt", get(handle_subtitle))
        .route("/hls/{session_id}/sub", get(handle_subtitle))
        .route("/local-sub/{sub_id}", get(handle_local_subtitle))
        .route("/img", get(handle_image))
        .route("/offline/{download_id}", get(handle_offline_file))
        .layer(cors)
        .with_state(state.clone());

    tokio::spawn(async move {
        if let Err(e) = axum::serve(listener, app).await {
            tracing::error!("local proxy server stopped: {e}");
        }
    });

    Ok(state)
}

#[derive(Deserialize)]
struct UrlQuery {
    u: String,
    #[serde(default)]
    nocache: Option<u8>,
}

fn encode_u(url: &str) -> String {
    URL_SAFE_NO_PAD.encode(url.as_bytes())
}

fn decode_u(b64: &str) -> Option<String> {
    let bytes = URL_SAFE_NO_PAD.decode(b64).ok()?;
    String::from_utf8(bytes).ok()
}

async fn handle_master(
    State(state): State<ProxyState>,
    Path(session_id): Path<String>,
) -> Response {
    let Some((mut sess, _)) = state.sessions.read().await.get(&session_id).cloned() else {
        return (StatusCode::NOT_FOUND, "unknown stream session").into_response();
    };

    let mut fetched = fetch_text(&state.client, &sess.master_url, &sess.referer).await;
    if fetched.is_err() {
        // Attempt silent re-resolve in case token expired right before load
        if let Some(refreshed) = try_refresh_session(&state, &session_id, &sess).await {
            sess = refreshed;
            fetched = fetch_text(&state.client, &sess.master_url, &sess.referer).await;
        }
    }

    match fetched {
        Ok((text, final_url)) => {
            let rewritten = rewrite_m3u8(&text, &final_url, &state.base_url(), &session_id, true);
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

async fn handle_manifest(
    State(state): State<ProxyState>,
    Path(session_id): Path<String>,
    Query(q): Query<UrlQuery>,
) -> Response {
    let Some(target) = decode_u(&q.u) else {
        return (StatusCode::BAD_REQUEST, "invalid url encoding").into_response();
    };
    let Some((sess, _)) = state.sessions.read().await.get(&session_id).cloned() else {
        return (StatusCode::NOT_FOUND, "unknown stream session").into_response();
    };

    match fetch_text(&state.client, &target, &sess.referer).await {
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
        Err((StatusCode::FORBIDDEN | StatusCode::GONE | StatusCode::UNAUTHORIZED, _)) => {
            // Silent mid-playback token re-resolve!
            if let Some(refreshed) = try_refresh_session(&state, &session_id, &sess).await {
                if let Ok((master_text, master_final)) =
                    fetch_text(&state.client, &refreshed.master_url, &refreshed.referer).await
                {
                    if let Some(matched_url) = find_matching_variant(&master_text, &master_final, &target) {
                        if let Ok((text, final_url)) =
                            fetch_text(&state.client, &matched_url, &refreshed.referer).await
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
            (StatusCode::BAD_GATEWAY, "stream token expired and refresh failed").into_response()
        }
        Err((code, msg)) => (code, msg).into_response(),
    }
}

async fn handle_segment(
    State(state): State<ProxyState>,
    Path(session_id): Path<String>,
    Query(q): Query<UrlQuery>,
) -> Response {
    let Some(target) = decode_u(&q.u) else {
        return (StatusCode::BAD_REQUEST, "invalid segment url").into_response();
    };
    let referer = state
        .sessions
        .read()
        .await
        .get(&session_id)
        .map(|(s, _)| s.referer.clone())
        .unwrap_or_else(|| STREAM_REFERER.to_string());

    let resp = match state
        .client
        .stream_client()
        .get(&target)
        .header(REFERER, &referer)
        .header(USER_AGENT, STREAM_UA)
        .send()
        .await
    {
        Ok(r) => r,
        Err(e) => return (StatusCode::BAD_GATEWAY, format!("segment error: {e}")).into_response(),
    };

    let status = StatusCode::from_u16(resp.status().as_u16()).unwrap_or(StatusCode::BAD_GATEWAY);
    if !status.is_success() {
        return (status, "upstream segment error").into_response();
    }

    let upstream_ct = resp
        .headers()
        .get(reqwest::header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .unwrap_or("video/mp2t")
        .to_lowercase();

    // NetMirror disguises MPEG-TS segments as .woff2 / .jpg / .js with fake Content-Types.
    let ct = if upstream_ct.contains("font")
        || upstream_ct.contains("image")
        || upstream_ct.contains("javascript")
        || upstream_ct.contains("octet-stream")
        || target.contains(".woff2")
        || target.contains(".jpg")
        || target.contains(".js")
    {
        "video/mp2t"
    } else if upstream_ct.contains("vtt") || target.contains(".vtt") {
        "text/vtt; charset=utf-8"
    } else {
        "video/mp2t"
    };

    let stream = resp.bytes_stream();
    Response::builder()
        .status(StatusCode::OK)
        .header(header::CONTENT_TYPE, ct)
        .header(header::CACHE_CONTROL, "public, max-age=300")
        .body(Body::from_stream(stream))
        .unwrap_or_else(|_| (StatusCode::INTERNAL_SERVER_ERROR, "stream body error").into_response())
}

async fn handle_subtitle(
    State(state): State<ProxyState>,
    Path(session_id): Path<String>,
    Query(q): Query<UrlQuery>,
) -> Response {
    let Some(target) = decode_u(&q.u) else {
        return (StatusCode::BAD_REQUEST, "invalid sub url").into_response();
    };
    let referer = state
        .sessions
        .read()
        .await
        .get(&session_id)
        .map(|(s, _)| s.referer.clone())
        .unwrap_or_else(|| STREAM_REFERER.to_string());

    match fetch_text(&state.client, &target, &referer).await {
        Ok((text, _)) => {
            let clean = text.trim_start_matches('\u{feff}');
            let body = if clean.trim_start().starts_with("WEBVTT") {
                clean.to_string()
            } else {
                srt_to_vtt(clean)
            };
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
    match state.local_subs.read().await.get(key).map(|(v, _)| v.clone()) {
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
    let Some(target) = decode_u(&q.u) else {
        return (StatusCode::BAD_REQUEST, "invalid image url").into_response();
    };
    if !is_safe_public_http_url(&target) {
        return (StatusCode::FORBIDDEN, "disallowed image host").into_response();
    }
    let bypass = q.nocache.unwrap_or(0) == 1;
    match state.images.get_or_fetch(&target, bypass).await {
        Ok((bytes, ct)) => {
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
                .unwrap_or_else(|_| (StatusCode::INTERNAL_SERVER_ERROR, "image error").into_response())
        }
        Err(e) => (StatusCode::BAD_GATEWAY, e).into_response(),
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
    let path = std::path::PathBuf::from(&rec.file_path);
    let mut file = match tokio::fs::File::open(&path).await {
        Ok(f) => f,
        Err(_) => return (StatusCode::NOT_FOUND, "file missing on disk").into_response(),
    };
    let file_size = match file.metadata().await {
        Ok(m) => m.len(),
        Err(_) => return (StatusCode::INTERNAL_SERVER_ERROR, "stat error").into_response(),
    };

    let ct = if rec.file_path.to_ascii_lowercase().ends_with(".mkv") {
        "video/x-matroska"
    } else {
        "video/mp4"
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

    // Stream full file in 256KB chunks without buffering gigabytes into RAM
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

async fn fetch_text(
    client: &NetMirrorClient,
    url: &str,
    referer: &str,
) -> Result<(String, String), (StatusCode, String)> {
    let resp = client
        .http_client()
        .get(url)
        .header(REFERER, referer)
        .header(USER_AGENT, STREAM_UA)
        .send()
        .await
        .map_err(|e| (StatusCode::BAD_GATEWAY, format!("upstream error: {e}")))?;

    let status = StatusCode::from_u16(resp.status().as_u16()).unwrap_or(StatusCode::BAD_GATEWAY);
    let final_url = resp.url().to_string();
    if !status.is_success() {
        return Err((status, format!("upstream HTTP {status}")));
    }
    let text = resp
        .text()
        .await
        .map_err(|e| (StatusCode::BAD_GATEWAY, format!("read error: {e}")))?;
    Ok((text, final_url))
}

async fn try_refresh_session(
    state: &ProxyState,
    session_id: &str,
    old: &StreamSession,
) -> Option<StreamSession> {
    let token = state.db.get_token().ok().flatten()?;
    let resolved = state
        .client
        .resolve(old.ott, &old.content_id, &token)
        .await
        .ok()?;
    let updated = StreamSession {
        ott: old.ott,
        content_id: old.content_id.clone(),
        master_url: resolved.url,
        referer: resolved.referer,
    };
    let seq = state.seq.fetch_add(1, Ordering::Relaxed);
    state
        .sessions
        .write()
        .await
        .insert(session_id.to_string(), (updated.clone(), seq));
    Some(updated)
}

fn find_matching_variant(master_text: &str, master_url: &str, old_target: &str) -> Option<String> {
    let old_path = Url::parse(old_target).ok()?.path().to_string();
    let base = Url::parse(master_url).ok()?;
    static URI_RE: OnceLock<Regex> = OnceLock::new();
    let uri_re = URI_RE.get_or_init(|| Regex::new(r#"URI="([^"]+)""#).expect("valid regex"));

    for line in master_text.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() {
            continue;
        }
        if trimmed.starts_with('#') {
            if let Some(caps) = uri_re.captures(trimmed) {
                if let Some(m) = caps.get(1) {
                    if let Ok(resolved) = base.join(m.as_str()) {
                        if resolved.path() == old_path {
                            return Some(resolved.to_string());
                        }
                    }
                }
            }
        } else if let Ok(resolved) = base.join(trimmed) {
            if resolved.path() == old_path {
                return Some(resolved.to_string());
            }
        }
    }
    None
}

pub fn rewrite_m3u8(
    content: &str,
    base_url_str: &str,
    proxy_base: &str,
    session_id: &str,
    is_master: bool,
) -> String {
    static URI_RE: OnceLock<Regex> = OnceLock::new();
    let uri_re = URI_RE.get_or_init(|| Regex::new(r#"URI="([^"]+)""#).expect("valid regex"));
    let base = Url::parse(base_url_str).ok();
    let has_default_audio = is_master
        && content
            .lines()
            .any(|l| l.contains("TYPE=AUDIO") && l.contains("DEFAULT=YES"));
    let mut promoted_first_audio = false;

    let mut out = String::with_capacity(content.len() + 1024);
    for line in content.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() {
            out.push('\n');
            continue;
        }
        if trimmed.starts_with('#') {
            if trimmed.contains("URI=\"") {
                let is_sub_tag = trimmed.contains("TYPE=SUBTITLES");
                let mut line_str = trimmed.to_string();
                if is_master
                    && !has_default_audio
                    && !promoted_first_audio
                    && line_str.contains("TYPE=AUDIO")
                {
                    promoted_first_audio = true;
                    if line_str.contains("DEFAULT=NO") {
                        line_str = line_str.replacen("DEFAULT=NO", "DEFAULT=YES,AUTOSELECT=YES", 1);
                    } else if !line_str.contains("DEFAULT=") {
                        line_str = line_str.replacen("TYPE=AUDIO", "TYPE=AUDIO,DEFAULT=YES,AUTOSELECT=YES", 1);
                    }
                }
                let replaced = uri_re.replace_all(&line_str, |caps: &regex::Captures<'_>| {
                    let raw = &caps[1];
                    let abs = resolve_rel(base.as_ref(), raw);
                    let route = if abs.contains(".m3u8") {
                        "manifest.m3u8"
                    } else if is_sub_tag || abs.contains(".vtt") {
                        "sub.vtt"
                    } else {
                        "seg.ts"
                    };
                    format!(r#"URI="{proxy_base}/hls/{session_id}/{route}?u={}""#, encode_u(&abs))
                });
                out.push_str(&replaced);
            } else {
                out.push_str(trimmed);
            }
            out.push('\n');
        } else {
            let abs = resolve_rel(base.as_ref(), trimmed);
            let route = if is_master || abs.contains(".m3u8") {
                "manifest.m3u8"
            } else if abs.contains(".vtt") {
                "sub.vtt"
            } else {
                "seg.ts"
            };
            out.push_str(&format!(
                "{proxy_base}/hls/{session_id}/{route}?u={}\n",
                encode_u(&abs)
            ));
        }
    }
    out
}

fn resolve_rel(base: Option<&Url>, raw: &str) -> String {
    if raw.starts_with("http://") || raw.starts_with("https://") {
        return raw.to_string();
    }
    if let Some(b) = base {
        if let Ok(joined) = b.join(raw) {
            return joined.to_string();
        }
    }
    raw.to_string()
}

/// Converts standard SubRip (.srt) text to WebVTT (.vtt) for in-app playback.
pub fn srt_to_vtt(srt: &str) -> String {
    static TIME_RE: OnceLock<Regex> = OnceLock::new();
    let re = TIME_RE.get_or_init(|| {
        Regex::new(r"(\d{2}:\d{2}:\d{2}),(\d{3})\s*-->\s*(\d{2}:\d{2}:\d{2}),(\d{3})")
            .expect("valid regex")
    });
    let normalized = srt
        .trim_start_matches('\u{feff}')
        .replace("\r\n", "\n")
        .replace('\r', "\n");
    let converted = re.replace_all(&normalized, "$1.$2 --> $3.$4");
    format!("WEBVTT\n\n{converted}")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_rewrite_m3u8_master_and_disguised_segments() {
        let master = "#EXTM3U\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",NAME=\"Hindi\",DEFAULT=NO,URI=\"a/0/a.m3u8?in=tok\"\n\
#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subs\",NAME=\"English\",URI=\"https://pv.subscdn.top/subs/1/en.m3u8\"\n\
#EXT-X-STREAM-INF:BANDWIDTH=1000000,RESOLUTION=1920x816\n\
1080p/1080p.m3u8?in=tok\n";
        let out = rewrite_m3u8(
            master,
            "https://s12.freecdn39.top/files/123/master.m3u8?in=tok",
            "http://127.0.0.1:9999",
            "sess1",
            true,
        );
        assert!(out.contains("http://127.0.0.1:9999/hls/sess1/manifest.m3u8?u="));
        assert!(out.contains("DEFAULT=YES,AUTOSELECT=YES"));
        assert!(!out.contains("a/0/a.m3u8"));

        let variant = "#EXTM3U\n#EXTINF:6.0,\nseg001.woff2?in=tok\n#EXTINF:6.0,\nseg002.jpg?in=tok\n";
        let vout = rewrite_m3u8(
            variant,
            "https://s12.freecdn39.top/files/123/1080p/1080p.m3u8?in=tok",
            "http://127.0.0.1:9999",
            "sess1",
            false,
        );
        assert!(vout.contains("http://127.0.0.1:9999/hls/sess1/seg.ts?u="));
        assert!(!vout.contains("seg001.woff2"));
    }

    #[test]
    fn test_srt_to_vtt() {
        let srt = "1\r\n00:00:01,500 --> 00:00:04,250\r\nHello world!\r\n";
        let vtt = srt_to_vtt(srt);
        assert!(vtt.starts_with("WEBVTT\n\n"));
        assert!(vtt.contains("00:00:01.500 --> 00:00:04.250"));
    }
}
