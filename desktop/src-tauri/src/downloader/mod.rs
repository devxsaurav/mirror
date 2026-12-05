use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::Arc;
use std::time::{Duration, Instant};

use chrono::Utc;
use futures_util::stream::{self, StreamExt};
use regex::Regex;
use reqwest::header::{REFERER, USER_AGENT};
use serde::{Deserialize, Serialize};
use tauri::{AppHandle, Emitter};
use tokio::io::{AsyncBufReadExt, BufReader};
use tokio::process::Command;
use tokio::sync::{Mutex, RwLock, Semaphore};
use url::Url;
use uuid::Uuid;

use crate::db::{AppDb, DownloadRecord};
use crate::netmirror::{NetMirrorClient, NetMirrorError, Ott};
use crate::proxy::{ProxyState, StreamSession};

const STREAM_UA: &str =
    "Mozilla/5.0 (X11; Linux x86_64; rv:130.0) Gecko/20100101 Firefox/130.0";
const CONCURRENT_DOWNLOADS: usize = 2;
const PARALLEL_SEGMENTS_PER_DOWNLOAD: usize = 8;
const MAX_DOWNLOAD_TOKEN_REFRESHES: usize = 6;
const MAX_CONSECUTIVE_REFRESH_FAILURES: usize = 2;
pub const SESSION_EXPIRED_ERROR: &str = "Session expired · Verify to resume";

pub fn needs_otp_verification(rec: &DownloadRecord) -> bool {
    if rec.status != "paused" && rec.status != "failed" {
        return false;
    }
    let e = rec.error.to_ascii_lowercase();
    e.contains("session expired")
        || e.contains("otp")
        || e.contains("stream token expired")
        || e.contains("no valid usertoken")
        || e.contains("http 403")
        || e.contains("http 410")
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct EnqueueDownloadRequest {
    pub ott: String,
    pub title_id: String,
    pub content_id: String,
    pub title: String,
    pub ep_label: String,
    pub poster: String,
    pub quality: String,
    pub audio_lang: String,
    pub duration_hint_sec: f64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum ControlSignal {
    Run,
    Pause,
    Cancel,
}

pub struct DownloadManager {
    db: Arc<AppDb>,
    client: Arc<NetMirrorClient>,
    proxy: ProxyState,
    semaphore: Arc<Semaphore>,
    controls: Arc<Mutex<HashMap<String, tokio::sync::watch::Sender<ControlSignal>>>>,
}

impl DownloadManager {
    pub fn new(db: Arc<AppDb>, client: Arc<NetMirrorClient>, proxy: ProxyState) -> Self {
        // Recover any interrupted downloads from a previous session into resumable 'paused' state
        let _ = db.mark_interrupted_downloads_paused();
        Self {
            db,
            client,
            proxy,
            semaphore: Arc::new(Semaphore::new(CONCURRENT_DOWNLOADS)),
            controls: Arc::new(Mutex::new(HashMap::new())),
        }
    }

    pub fn is_ffmpeg_available() -> bool {
        find_ffmpeg().is_some()
    }

    pub async fn enqueue(
        self: &Arc<Self>,
        app: AppHandle,
        req: EnqueueDownloadRequest,
    ) -> Result<DownloadRecord, String> {
        let mut results = self.enqueue_batch(app, vec![req]).await?;
        results
            .pop()
            .ok_or_else(|| "Download already queued or completed".to_string())
    }

    pub async fn enqueue_batch(
        self: &Arc<Self>,
        app: AppHandle,
        requests: Vec<EnqueueDownloadRequest>,
    ) -> Result<Vec<DownloadRecord>, String> {
        if requests.is_empty() {
            return Ok(Vec::new());
        }
        let _ffmpeg = find_ffmpeg().ok_or_else(|| {
            "ffmpeg was not found. Install ffmpeg in Settings to enable offline downloads."
                .to_string()
        })?;

        // Fast upfront token check (no network call per episode -> instant batch queueing)
        let _token = self
            .db
            .get_token()
            .map_err(|e| e.to_string())?
            .ok_or_else(|| "NO_TOKEN".to_string())?;

        let settings = self.db.get_settings().unwrap_or_default();
        let dl_dir = PathBuf::from(&settings.download_dir);
        std::fs::create_dir_all(&dl_dir)
            .map_err(|e| format!("failed to create download folder: {e}"))?;

        let existing = self.db.list_downloads().unwrap_or_default();
        let mut created = Vec::new();

        for req in requests {
            let Some(_ott) = Ott::from_str_opt(&req.ott) else {
                continue;
            };

            // Avoid duplicating an active, paused, or already-completed download for the same content
            if let Some(prev) = existing
                .iter()
                .find(|d| d.ott == req.ott && d.content_id == req.content_id)
            {
                if prev.status == "queued" || prev.status == "downloading" {
                    continue;
                }
                if prev.status == "completed" && prev.file_exists {
                    continue;
                }
                if prev.status == "paused" {
                    if let Ok(resumed) = self.resume(app.clone(), &prev.id).await {
                        created.push(resumed);
                    }
                    continue;
                }
            }

            let id = Uuid::new_v4().to_string();
            let safe_name = sanitize_filename(&if req.ep_label.is_empty() {
                req.title.clone()
            } else {
                format!("{} - {}", req.title, req.ep_label)
            });
            let file_path = dl_dir
                .join(format!("{safe_name} [{}].mp4", &id[..6]))
                .to_string_lossy()
                .to_string();

            let now = Utc::now().timestamp();
            let record = DownloadRecord {
                id: id.clone(),
                ott: req.ott.clone(),
                title_id: req.title_id.clone(),
                content_id: req.content_id.clone(),
                title: req.title.clone(),
                ep_label: req.ep_label.clone(),
                poster: req.poster.clone(),
                quality: req.quality.clone(),
                audio_lang: req.audio_lang.clone(),
                status: "queued".to_string(),
                progress: 0.0,
                bytes_written: 0,
                file_path,
                file_exists: false,
                error: String::new(),
                created_at: now,
                updated_at: now,
            };

            self.db.upsert_download(&record).map_err(|e| e.to_string())?;
            let _ = app.emit("download-updated", &record);
            self.spawn_worker(app.clone(), record.clone(), req.duration_hint_sec.max(1.0))
                .await;
            created.push(record);
        }

        Ok(created)
    }

    pub async fn pause(self: &Arc<Self>, app: AppHandle, id: &str) -> Result<(), String> {
        if let Some(tx) = self.controls.lock().await.get(id) {
            let _ = tx.send(ControlSignal::Pause);
        }
        if let Ok(Some(mut rec)) = self.db.get_download(id) {
            if rec.status == "queued" || rec.status == "downloading" {
                rec.status = "paused".into();
                rec.updated_at = Utc::now().timestamp();
                let _ = self.db.upsert_download(&rec);
                let _ = app.emit("download-updated", &rec);
            }
        }
        Ok(())
    }

    pub async fn resume(self: &Arc<Self>, app: AppHandle, id: &str) -> Result<DownloadRecord, String> {
        let _ffmpeg = find_ffmpeg().ok_or_else(|| {
            "ffmpeg was not found. Install ffmpeg in Settings to resume downloads.".to_string()
        })?;
        let _token = self
            .db
            .get_token()
            .map_err(|e| e.to_string())?
            .ok_or_else(|| "NO_TOKEN".to_string())?;

        let mut rec = self
            .db
            .get_download(id)
            .map_err(|e| e.to_string())?
            .ok_or_else(|| "Download not found".to_string())?;

        if rec.status == "downloading" || rec.status == "queued" || (rec.status == "completed" && rec.file_exists) {
            return Ok(rec);
        }

        rec.status = "queued".into();
        rec.error.clear();
        rec.updated_at = Utc::now().timestamp();
        self.db.upsert_download(&rec).map_err(|e| e.to_string())?;
        let _ = app.emit("download-updated", &rec);

        self.spawn_worker(app, rec.clone(), 3600.0).await;
        Ok(rec)
    }

    /// Automatically resumes all downloads paused/failed due to an expired playback session
    /// once the user completes OTP verification.
    pub async fn resume_session_paused(self: &Arc<Self>, app: AppHandle) {
        if find_ffmpeg().is_none() {
            return;
        }
        let Ok(all) = self.db.list_downloads() else {
            return;
        };
        for mut rec in all.into_iter().filter(needs_otp_verification) {
            rec.status = "queued".into();
            rec.error.clear();
            rec.updated_at = Utc::now().timestamp();
            if self.db.upsert_download(&rec).is_ok() {
                let _ = app.emit("download-updated", &rec);
                self.spawn_worker(app.clone(), rec, 3600.0).await;
            }
        }
    }

    pub async fn cancel(&self, app: &AppHandle, id: &str) {
        if let Some(tx) = self.controls.lock().await.get(id) {
            let _ = tx.send(ControlSignal::Cancel);
        }
        if let Ok(Some(mut rec)) = self.db.get_download(id) {
            if rec.status == "queued" || rec.status == "downloading" || rec.status == "paused" {
                let stage = staging_dir_for(&rec.file_path, &rec.id);
                let _ = tokio::fs::remove_dir_all(&stage).await;
                let _ = tokio::fs::remove_file(&rec.file_path).await;
                rec.status = "cancelled".into();
                rec.updated_at = Utc::now().timestamp();
                let _ = self.db.upsert_download(&rec);
                let _ = app.emit("download-updated", &rec);
            }
        }
    }

    pub async fn delete(&self, app: &AppHandle, id: &str, delete_file: bool) -> Result<(), String> {
        self.cancel(app, id).await;
        if let Some(path) = self.db.delete_download(id).map_err(|e| e.to_string())? {
            let stage = staging_dir_for(&path, id);
            let _ = tokio::fs::remove_dir_all(&stage).await;
            if delete_file && !path.is_empty() {
                let _ = tokio::fs::remove_file(&path).await;
            }
        }
        Ok(())
    }

    async fn spawn_worker(
        self: &Arc<Self>,
        app: AppHandle,
        mut rec_task: DownloadRecord,
        dur_hint: f64,
    ) {
        let (ctrl_tx, mut ctrl_rx) = tokio::sync::watch::channel(ControlSignal::Run);
        self.controls
            .lock()
            .await
            .insert(rec_task.id.clone(), ctrl_tx);

        let mgr = Arc::clone(self);
        tokio::spawn(async move {
            // Wait for a worker slot while remaining immediately responsive to Pause / Cancel
            let permit = tokio::select! {
                res = mgr.semaphore.acquire() => match res {
                    Ok(p) => p,
                    Err(_) => {
                        mgr.controls.lock().await.remove(&rec_task.id);
                        return;
                    }
                },
                _ = wait_for_stop(&mut ctrl_rx) => {
                    let sig = *ctrl_rx.borrow();
                    mgr.controls.lock().await.remove(&rec_task.id);
                    finish_stopped(&mgr.db, &app, &mut rec_task, sig).await;
                    return;
                }
            };
            let _permit = permit;

            let sig = *ctrl_rx.borrow();
            if sig != ControlSignal::Run {
                mgr.controls.lock().await.remove(&rec_task.id);
                finish_stopped(&mgr.db, &app, &mut rec_task, sig).await;
                return;
            }

            let Some(ffmpeg) = find_ffmpeg() else {
                mgr.controls.lock().await.remove(&rec_task.id);
                rec_task.status = "failed".into();
                rec_task.error = "ffmpeg not found".into();
                rec_task.updated_at = Utc::now().timestamp();
                let _ = mgr.db.upsert_download(&rec_task);
                let _ = app.emit("download-updated", &rec_task);
                return;
            };

            let Some(ott) = Ott::from_str_opt(&rec_task.ott) else {
                mgr.controls.lock().await.remove(&rec_task.id);
                return;
            };

            rec_task.status = "downloading".into();
            rec_task.error.clear();
            rec_task.updated_at = Utc::now().timestamp();
            let _ = mgr.db.upsert_download(&rec_task);
            let _ = app.emit("download-updated", &rec_task);

            let token = match mgr.db.get_token().ok().flatten() {
                Some(t) => t,
                None => {
                    mgr.controls.lock().await.remove(&rec_task.id);
                    rec_task.status = "paused".into();
                    rec_task.error = SESSION_EXPIRED_ERROR.into();
                    rec_task.updated_at = Utc::now().timestamp();
                    let _ = mgr.db.upsert_download(&rec_task);
                    let _ = app.emit("download-updated", &rec_task);
                    return;
                }
            };

            let resolved = match mgr.client.resolve(ott, &rec_task.content_id, &token).await {
                Ok(r) => r,
                Err(NetMirrorError::NoToken) => {
                    mgr.controls.lock().await.remove(&rec_task.id);
                    rec_task.status = "paused".into();
                    rec_task.error = SESSION_EXPIRED_ERROR.into();
                    rec_task.updated_at = Utc::now().timestamp();
                    let _ = mgr.db.upsert_download(&rec_task);
                    let _ = app.emit("download-updated", &rec_task);
                    return;
                }
                Err(e) => {
                    mgr.controls.lock().await.remove(&rec_task.id);
                    rec_task.status = "failed".into();
                    rec_task.error = format!("Stream resolve failed: {e}");
                    rec_task.updated_at = Utc::now().timestamp();
                    let _ = mgr.db.upsert_download(&rec_task);
                    let _ = app.emit("download-updated", &rec_task);
                    return;
                }
            };

            let outcome = run_parallel_hls_download(
                &mgr,
                &app,
                &ffmpeg,
                ott,
                &resolved.url,
                &resolved.referer,
                &mut rec_task,
                dur_hint,
                &mut ctrl_rx,
            )
            .await;

            mgr.controls.lock().await.remove(&rec_task.id);

            match outcome {
                DownloadOutcome::Completed => {
                    let stage = staging_dir_for(&rec_task.file_path, &rec_task.id);
                    let _ = tokio::fs::remove_dir_all(&stage).await;
                    if let Ok(meta) = tokio::fs::metadata(&rec_task.file_path).await {
                        rec_task.bytes_written = meta.len();
                    }
                    rec_task.status = "completed".into();
                    rec_task.progress = 100.0;
                    rec_task.file_exists = Path::new(&rec_task.file_path).is_file();
                    rec_task.error.clear();
                    rec_task.updated_at = Utc::now().timestamp();
                    let _ = mgr.db.upsert_download(&rec_task);
                    let _ = app.emit("download-updated", &rec_task);
                }
                DownloadOutcome::Paused => {
                    // Keep staging directory intact so Resume continues right where it stopped
                    rec_task.status = "paused".into();
                    rec_task.updated_at = Utc::now().timestamp();
                    let _ = mgr.db.upsert_download(&rec_task);
                    let _ = app.emit("download-updated", &rec_task);
                }
                DownloadOutcome::SessionExpired => {
                    // Keep staging directory intact so verifying OTP resumes right where it stopped
                    rec_task.status = "paused".into();
                    rec_task.error = SESSION_EXPIRED_ERROR.into();
                    rec_task.updated_at = Utc::now().timestamp();
                    let _ = mgr.db.upsert_download(&rec_task);
                    let _ = app.emit("download-updated", &rec_task);
                }
                DownloadOutcome::Cancelled => {
                    let stage = staging_dir_for(&rec_task.file_path, &rec_task.id);
                    let _ = tokio::fs::remove_dir_all(&stage).await;
                    let _ = tokio::fs::remove_file(&rec_task.file_path).await;
                    rec_task.status = "cancelled".into();
                    rec_task.updated_at = Utc::now().timestamp();
                    let _ = mgr.db.upsert_download(&rec_task);
                    let _ = app.emit("download-updated", &rec_task);
                }
                DownloadOutcome::Failed(err) => {
                    let _ = tokio::fs::remove_file(&rec_task.file_path).await;
                    rec_task.status = "failed".into();
                    rec_task.error = err;
                    rec_task.updated_at = Utc::now().timestamp();
                    let _ = mgr.db.upsert_download(&rec_task);
                    let _ = app.emit("download-updated", &rec_task);
                }
            }
        });
    }
}

enum DownloadOutcome {
    Completed,
    Paused,
    SessionExpired,
    Cancelled,
    Failed(String),
}

#[derive(Debug, Clone)]
enum FetchErr {
    TokenExpired(u16),
    Other(String),
}

impl std::fmt::Display for FetchErr {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            FetchErr::TokenExpired(code) => write!(f, "HTTP {code}"),
            FetchErr::Other(s) => write!(f, "{s}"),
        }
    }
}

async fn wait_for_stop(rx: &mut tokio::sync::watch::Receiver<ControlSignal>) {
    loop {
        if *rx.borrow() != ControlSignal::Run {
            return;
        }
        if rx.changed().await.is_err() {
            return;
        }
    }
}

async fn finish_stopped(
    db: &AppDb,
    app: &AppHandle,
    rec: &mut DownloadRecord,
    sig: ControlSignal,
) {
    match sig {
        ControlSignal::Pause => {
            rec.status = "paused".into();
            rec.updated_at = Utc::now().timestamp();
            let _ = db.upsert_download(rec);
            let _ = app.emit("download-updated", &*rec);
        }
        ControlSignal::Cancel => {
            let stage = staging_dir_for(&rec.file_path, &rec.id);
            let _ = tokio::fs::remove_dir_all(&stage).await;
            let _ = tokio::fs::remove_file(&rec.file_path).await;
            rec.status = "cancelled".into();
            rec.updated_at = Utc::now().timestamp();
            let _ = db.upsert_download(rec);
            let _ = app.emit("download-updated", &*rec);
        }
        ControlSignal::Run => {}
    }
}

fn staging_dir_for(file_path: &str, id: &str) -> PathBuf {
    let parent = Path::new(file_path)
        .parent()
        .filter(|p| !p.as_os_str().is_empty())
        .unwrap_or_else(|| Path::new("."));
    parent.join(".mirror-tmp").join(id)
}

#[derive(Debug, Clone)]
struct SelectedHlsVariants {
    video_url: String,
    audio_url: Option<String>,
}

/// Parses an HLS master playlist and selects the highest-resolution video stream
/// plus the audio rendition matching `preferred_audio_lang` (or DEFAULT / first).
fn select_hls_variants(
    master_text: &str,
    master_base_url: &str,
    preferred_audio_lang: &str,
) -> Option<SelectedHlsVariants> {
    let base = Url::parse(master_base_url).ok();
    let resolve = |raw: &str| -> String {
        if raw.starts_with("http://") || raw.starts_with("https://") {
            return raw.to_string();
        }
        base.as_ref()
            .and_then(|b| b.join(raw).ok())
            .map(|u| u.to_string())
            .unwrap_or_else(|| raw.to_string())
    };

    // Direct media playlist (already contains #EXTINF segments)
    if master_text.contains("#EXTINF:") && !master_text.contains("#EXT-X-STREAM-INF:") {
        return Some(SelectedHlsVariants {
            video_url: master_base_url.to_string(),
            audio_url: None,
        });
    }

    let uri_re = Regex::new(r#"URI="([^"]+)""#).ok()?;
    let lang_re = Regex::new(r#"LANGUAGE="([^"]+)""#).ok()?;
    let name_re = Regex::new(r#"NAME="([^"]+)""#).ok()?;
    let bw_re = Regex::new(r"BANDWIDTH=(\d+)").ok()?;
    let res_re = Regex::new(r"RESOLUTION=(\d+)x(\d+)").ok()?;

    let mut audio_tracks: Vec<(String, String, bool, String)> = Vec::new();
    let mut video_variants: Vec<(u64, u64, String)> = Vec::new();

    let lines: Vec<&str> = master_text.lines().map(str::trim).collect();
    let mut i = 0;
    while i < lines.len() {
        let line = lines[i];
        if line.starts_with("#EXT-X-MEDIA:") && line.contains("TYPE=AUDIO") {
            if let Some(uri_cap) = uri_re.captures(line) {
                let uri = resolve(&uri_cap[1]);
                let lang = lang_re
                    .captures(line)
                    .map(|c| c[1].to_lowercase())
                    .unwrap_or_default();
                let name = name_re
                    .captures(line)
                    .map(|c| c[1].to_lowercase())
                    .unwrap_or_default();
                let is_default = line.contains("DEFAULT=YES");
                audio_tracks.push((lang, name, is_default, uri));
            }
        } else if line.starts_with("#EXT-X-STREAM-INF:") {
            let bw: u64 = bw_re
                .captures(line)
                .and_then(|c| c[1].parse().ok())
                .unwrap_or(0);
            let height: u64 = res_re
                .captures(line)
                .and_then(|c| c[2].parse().ok())
                .unwrap_or(0);
            // Next non-empty non-comment line is the variant URL
            let mut j = i + 1;
            while j < lines.len() {
                if !lines[j].is_empty() && !lines[j].starts_with('#') {
                    video_variants.push((height, bw, resolve(lines[j])));
                    i = j;
                    break;
                }
                j += 1;
            }
        }
        i += 1;
    }

    video_variants.sort_by(|a, b| b.0.cmp(&a.0).then_with(|| b.1.cmp(&a.1)));
    let video_url = video_variants.first()?.2.clone();

    let pref = preferred_audio_lang.trim().to_lowercase();
    let audio_url = if audio_tracks.is_empty() {
        None
    } else if !pref.is_empty() {
        audio_tracks
            .iter()
            .find(|(lang, name, _, _)| {
                lang.starts_with(&pref)
                    || pref.starts_with(lang.as_str()) && !lang.is_empty()
                    || name.contains(&pref)
            })
            .or_else(|| audio_tracks.iter().find(|(_, _, def, _)| *def))
            .or_else(|| audio_tracks.first())
            .map(|t| t.3.clone())
    } else {
        audio_tracks
            .iter()
            .find(|(_, _, def, _)| *def)
            .or_else(|| audio_tracks.first())
            .map(|t| t.3.clone())
    };

    Some(SelectedHlsVariants {
        video_url,
        audio_url,
    })
}

fn parse_media_segments(playlist: &str, base_url: &str) -> Vec<String> {
    let base = Url::parse(base_url).ok();
    let mut out = Vec::new();
    for line in playlist.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() || trimmed.starts_with('#') {
            continue;
        }
        let abs = if trimmed.starts_with("http://") || trimmed.starts_with("https://") {
            trimmed.to_string()
        } else if let Some(b) = base.as_ref() {
            b.join(trimmed)
                .map(|u| u.to_string())
                .unwrap_or_else(|_| trimmed.to_string())
        } else {
            trimmed.to_string()
        };
        out.push(abs);
    }
    out
}

async fn fetch_playlist_text(
    client: &NetMirrorClient,
    url: &str,
    referer: &str,
) -> Result<(String, String), FetchErr> {
    let resp = client
        .http_client()
        .get(url)
        .header(REFERER, referer)
        .header(USER_AGENT, STREAM_UA)
        .send()
        .await
        .map_err(|e| FetchErr::Other(format!("playlist request failed: {e}")))?;

    let status = resp.status();
    let final_url = resp.url().to_string();
    if status.as_u16() == 403 || status.as_u16() == 410 || status.as_u16() == 401 {
        return Err(FetchErr::TokenExpired(status.as_u16()));
    }
    if !status.is_success() {
        return Err(FetchErr::Other(format!("playlist HTTP {status}")));
    }
    let text = resp
        .text()
        .await
        .map_err(|e| FetchErr::Other(format!("playlist read failed: {e}")))?;
    Ok((text, final_url))
}

struct ResolvedSegmentPlan {
    video_segs: Vec<String>,
    audio_segs: Vec<String>,
    referer: String,
    needs_ffmpeg_fallback: bool,
}

async fn resolve_segment_plan(
    mgr: &Arc<DownloadManager>,
    ott: Ott,
    content_id: &str,
    audio_lang: &str,
    initial_master: Option<(&str, &str)>,
) -> Result<ResolvedSegmentPlan, DownloadOutcome> {
    for attempt in 0..2 {
        let (master_url, referer) = if attempt == 0 {
            if let Some((u, r)) = initial_master {
                (u.to_string(), r.to_string())
            } else {
                let token = mgr
                    .db
                    .get_token()
                    .ok()
                    .flatten()
                    .ok_or(DownloadOutcome::SessionExpired)?;
                let resolved = mgr
                    .client
                    .resolve(ott, content_id, &token)
                    .await
                    .map_err(|e| match e {
                        NetMirrorError::NoToken => DownloadOutcome::SessionExpired,
                        other => DownloadOutcome::Failed(format!("Stream resolve failed: {other}")),
                    })?;
                (resolved.url, resolved.referer)
            }
        } else {
            tokio::time::sleep(Duration::from_millis(350)).await;
            let token = mgr
                .db
                .get_token()
                .ok()
                .flatten()
                .ok_or(DownloadOutcome::SessionExpired)?;
            let resolved = mgr
                .client
                .resolve(ott, content_id, &token)
                .await
                .map_err(|e| match e {
                    NetMirrorError::NoToken => DownloadOutcome::SessionExpired,
                    other => DownloadOutcome::Failed(format!("Stream resolve failed: {other}")),
                })?;
            (resolved.url, resolved.referer)
        };

        let (master_text, master_final) = match fetch_playlist_text(&mgr.client, &master_url, &referer).await {
            Ok(v) => v,
            Err(FetchErr::TokenExpired(_)) if attempt == 0 => continue,
            Err(FetchErr::TokenExpired(_)) => return Err(DownloadOutcome::SessionExpired),
            Err(FetchErr::Other(e)) => return Err(DownloadOutcome::Failed(e)),
        };

        let Some(variants) = select_hls_variants(&master_text, &master_final, audio_lang) else {
            return Ok(ResolvedSegmentPlan {
                video_segs: Vec::new(),
                audio_segs: Vec::new(),
                referer,
                needs_ffmpeg_fallback: true,
            });
        };

        let (video_m3u8, video_final) = match fetch_playlist_text(&mgr.client, &variants.video_url, &referer).await {
            Ok(v) => v,
            Err(FetchErr::TokenExpired(_)) if attempt == 0 => continue,
            Err(FetchErr::TokenExpired(_)) => return Err(DownloadOutcome::SessionExpired),
            Err(FetchErr::Other(e)) => return Err(DownloadOutcome::Failed(e)),
        };

        if video_m3u8.contains("#EXT-X-KEY:") || video_m3u8.contains("#EXT-X-MAP:") {
            return Ok(ResolvedSegmentPlan {
                video_segs: Vec::new(),
                audio_segs: Vec::new(),
                referer,
                needs_ffmpeg_fallback: true,
            });
        }

        let video_segs = parse_media_segments(&video_m3u8, &video_final);
        if video_segs.is_empty() {
            return Err(DownloadOutcome::Failed("No video segments found in stream".into()));
        }

        let audio_segs = if let Some(ref aurl) = variants.audio_url {
            match fetch_playlist_text(&mgr.client, aurl, &referer).await {
                Ok((atext, afinal)) => {
                    if atext.contains("#EXT-X-KEY:") || atext.contains("#EXT-X-MAP:") {
                        return Ok(ResolvedSegmentPlan {
                            video_segs: Vec::new(),
                            audio_segs: Vec::new(),
                            referer,
                            needs_ffmpeg_fallback: true,
                        });
                    }
                    parse_media_segments(&atext, &afinal)
                }
                Err(FetchErr::TokenExpired(_)) if attempt == 0 => continue,
                Err(FetchErr::TokenExpired(_)) => return Err(DownloadOutcome::SessionExpired),
                Err(FetchErr::Other(_)) => Vec::new(),
            }
        } else {
            Vec::new()
        };

        return Ok(ResolvedSegmentPlan {
            video_segs,
            audio_segs,
            referer,
            needs_ffmpeg_fallback: false,
        });
    }

    Err(DownloadOutcome::SessionExpired)
}

#[allow(clippy::too_many_arguments)]
async fn run_parallel_hls_download(
    mgr: &Arc<DownloadManager>,
    app: &AppHandle,
    ffmpeg: &Path,
    ott: Ott,
    master_url: &str,
    referer: &str,
    rec_task: &mut DownloadRecord,
    dur_hint: f64,
    ctrl_rx: &mut tokio::sync::watch::Receiver<ControlSignal>,
) -> DownloadOutcome {
    let plan = match resolve_segment_plan(
        mgr,
        ott,
        &rec_task.content_id,
        &rec_task.audio_lang,
        Some((master_url, referer)),
    )
    .await
    {
        Ok(p) => p,
        Err(outcome) => return outcome,
    };

    if plan.needs_ffmpeg_fallback {
        return run_proxy_ffmpeg_fallback(
            mgr, app, ffmpeg, ott, master_url, &plan.referer, rec_task, dur_hint, ctrl_rx,
        )
        .await;
    }

    let video_segs = plan.video_segs;
    let audio_segs = plan.audio_segs;
    let initial_referer = plan.referer;

    let stage_dir = staging_dir_for(&rec_task.file_path, &rec_task.id);
    if let Err(e) = tokio::fs::create_dir_all(&stage_dir).await {
        return DownloadOutcome::Failed(format!("failed to create staging folder: {e}"));
    }

    // Build segment download jobs (video + optional audio) indexed so mid-download refreshes update URLs in-place
    struct SegJob {
        idx: usize,
        dest: PathBuf,
    }
    let mut initial_urls = Vec::with_capacity(video_segs.len() + audio_segs.len());
    let mut jobs = Vec::with_capacity(video_segs.len() + audio_segs.len());
    let mut video_files = Vec::with_capacity(video_segs.len());
    let mut audio_files = Vec::with_capacity(audio_segs.len());

    for (idx, u) in video_segs.into_iter().enumerate() {
        let name = format!("v_{idx:05}.ts");
        let dest = stage_dir.join(&name);
        video_files.push(name);
        let job_idx = initial_urls.len();
        initial_urls.push(u);
        jobs.push(SegJob { idx: job_idx, dest });
    }
    for (idx, u) in audio_segs.into_iter().enumerate() {
        let name = format!("a_{idx:05}.ts");
        let dest = stage_dir.join(&name);
        audio_files.push(name);
        let job_idx = initial_urls.len();
        initial_urls.push(u);
        jobs.push(SegJob { idx: job_idx, dest });
    }

    let total_segs = jobs.len().max(1);
    let completed_segs = Arc::new(AtomicUsize::new(0));
    let bytes_total = Arc::new(AtomicU64::new(0));
    let last_emit = Arc::new(Mutex::new(Instant::now() - Duration::from_secs(1)));

    // Count already-downloaded segments on disk (enables instant resume after Pause!)
    let mut pending_jobs = Vec::with_capacity(jobs.len());
    for job in jobs {
        if let Ok(meta) = tokio::fs::metadata(&job.dest).await {
            if meta.len() > 0 {
                completed_segs.fetch_add(1, Ordering::Relaxed);
                bytes_total.fetch_add(meta.len(), Ordering::Relaxed);
                continue;
            }
        }
        pending_jobs.push(job);
    }

    // Emit initial resumed progress immediately
    {
        let done = completed_segs.load(Ordering::Relaxed);
        let pct = ((done as f64 / total_segs as f64) * 95.0).clamp(0.0, 95.0);
        rec_task.progress = pct;
        rec_task.bytes_written = bytes_total.load(Ordering::Relaxed);
        rec_task.updated_at = Utc::now().timestamp();
        let _ = mgr.db.upsert_download(rec_task);
        let _ = app.emit("download-updated", &*rec_task);
    }

    let shared_urls = Arc::new(RwLock::new(initial_urls));
    let shared_referer = Arc::new(RwLock::new(initial_referer));
    let refresh_epoch = Arc::new(AtomicUsize::new(0));
    let total_refreshes = Arc::new(AtomicUsize::new(0));
    let consecutive_refresh_failures = Arc::new(AtomicUsize::new(0));
    let refresh_lock = Arc::new(Mutex::new(()));
    let session_expired_flag = Arc::new(AtomicBool::new(false));
    let rec_snapshot = Arc::new(Mutex::new(rec_task.clone()));
    let first_error: Arc<Mutex<Option<String>>> = Arc::new(Mutex::new(None));
    let ctrl_for_stream = ctrl_rx.clone();
    let content_id_owned = rec_task.content_id.clone();
    let audio_lang_owned = rec_task.audio_lang.clone();

    // Download segments concurrently (8 parallel HTTP/2 requests) with deduplicated mid-download token refresh
    let mut work = stream::iter(pending_jobs)
        .map(|job| {
            let mgr_c = Arc::clone(mgr);
            let client = mgr.client.stream_client().clone();
            let urls_arc = Arc::clone(&shared_urls);
            let ref_arc = Arc::clone(&shared_referer);
            let epoch_arc = Arc::clone(&refresh_epoch);
            let total_ref_arc = Arc::clone(&total_refreshes);
            let consec_ref_arc = Arc::clone(&consecutive_refresh_failures);
            let ref_lock = Arc::clone(&refresh_lock);
            let expired_flag = Arc::clone(&session_expired_flag);
            let content_id = content_id_owned.clone();
            let audio_lang = audio_lang_owned.clone();
            let ctrl = ctrl_for_stream.clone();
            let completed = Arc::clone(&completed_segs);
            let bytes = Arc::clone(&bytes_total);
            let last_emit = Arc::clone(&last_emit);
            let db = Arc::clone(&mgr.db);
            let app_h = app.clone();
            let rec_arc = Arc::clone(&rec_snapshot);
            let first_err = Arc::clone(&first_error);

            async move {
                if *ctrl.borrow() != ControlSignal::Run {
                    return;
                }
                if expired_flag.load(Ordering::Relaxed) || first_err.lock().await.is_some() {
                    return;
                }

                let mut last_err = String::new();
                let mut io_attempts = 0usize;
                while io_attempts < 3 {
                    if *ctrl.borrow() != ControlSignal::Run {
                        return;
                    }
                    if expired_flag.load(Ordering::Relaxed) {
                        return;
                    }
                    let epoch_before = epoch_arc.load(Ordering::Acquire);
                    let seg_url = urls_arc
                        .read()
                        .await
                        .get(job.idx)
                        .cloned()
                        .unwrap_or_default();
                    let referer = ref_arc.read().await.clone();

                    match fetch_segment_to_file(&client, &seg_url, &referer, &job.dest).await {
                        Ok(sz) => {
                            consec_ref_arc.store(0, Ordering::Release);
                            let done = completed.fetch_add(1, Ordering::Relaxed) + 1;
                            let total_b = bytes.fetch_add(sz, Ordering::Relaxed) + sz;
                            let mut guard = last_emit.lock().await;
                            if done == total_segs || guard.elapsed() >= Duration::from_millis(250) {
                                *guard = Instant::now();
                                drop(guard);
                                let pct =
                                    ((done as f64 / total_segs as f64) * 95.0).clamp(1.0, 95.0);
                                let mut r = rec_arc.lock().await;
                                r.progress = pct;
                                r.bytes_written = total_b;
                                r.updated_at = Utc::now().timestamp();
                                let _ = db.upsert_download(&r);
                                let _ = app_h.emit("download-updated", &*r);
                            }
                            return;
                        }
                        Err(FetchErr::TokenExpired(_)) => {
                            let mut refreshed = false;
                            {
                                let _guard = ref_lock.lock().await;
                                if epoch_arc.load(Ordering::Acquire) != epoch_before {
                                    refreshed = true;
                                } else if total_ref_arc.load(Ordering::Relaxed)
                                    < MAX_DOWNLOAD_TOKEN_REFRESHES
                                    && consec_ref_arc.load(Ordering::Relaxed)
                                        < MAX_CONSECUTIVE_REFRESH_FAILURES
                                {
                                    total_ref_arc.fetch_add(1, Ordering::Relaxed);
                                    consec_ref_arc.fetch_add(1, Ordering::Relaxed);
                                    match resolve_segment_plan(
                                        &mgr_c,
                                        ott,
                                        &content_id,
                                        &audio_lang,
                                        None,
                                    )
                                    .await
                                    {
                                        Ok(fresh) if !fresh.needs_ffmpeg_fallback => {
                                            let mut combined = Vec::with_capacity(
                                                fresh.video_segs.len() + fresh.audio_segs.len(),
                                            );
                                            combined.extend(fresh.video_segs);
                                            combined.extend(fresh.audio_segs);
                                            if !combined.is_empty() {
                                                *urls_arc.write().await = combined;
                                            }
                                            if !fresh.referer.is_empty() {
                                                *ref_arc.write().await = fresh.referer;
                                            }
                                            epoch_arc.fetch_add(1, Ordering::Release);
                                            refreshed = true;
                                        }
                                        Err(DownloadOutcome::SessionExpired) => {
                                            expired_flag.store(true, Ordering::Release);
                                            return;
                                        }
                                        _ => {
                                            expired_flag.store(true, Ordering::Release);
                                            return;
                                        }
                                    }
                                }
                            }
                            if !refreshed {
                                expired_flag.store(true, Ordering::Release);
                                return;
                            }
                            tokio::time::sleep(Duration::from_millis(250)).await;
                        }
                        Err(FetchErr::Other(e)) => {
                            last_err = e;
                            io_attempts += 1;
                            if io_attempts < 3 {
                                tokio::time::sleep(Duration::from_millis(
                                    250 * io_attempts as u64,
                                ))
                                .await;
                            }
                        }
                    }
                }
                let mut err_guard = first_err.lock().await;
                if err_guard.is_none() {
                    *err_guard = Some(last_err);
                }
            }
        })
        .buffer_unordered(PARALLEL_SEGMENTS_PER_DOWNLOAD);

    loop {
        tokio::select! {
            item = work.next() => {
                if item.is_none() {
                    break;
                }
            }
            _ = wait_for_stop(ctrl_rx) => {
                break;
            }
        }
    }
    drop(work);

    // Sync latest progress back to rec_task
    {
        let r = rec_snapshot.lock().await;
        rec_task.progress = r.progress;
        rec_task.bytes_written = r.bytes_written;
    }

    match *ctrl_rx.borrow() {
        ControlSignal::Pause => return DownloadOutcome::Paused,
        ControlSignal::Cancel => return DownloadOutcome::Cancelled,
        ControlSignal::Run => {}
    }

    if session_expired_flag.load(Ordering::Acquire) {
        return DownloadOutcome::SessionExpired;
    }

    if let Some(err) = first_error.lock().await.clone() {
        return DownloadOutcome::Failed(format!("Segment download failed: {err}"));
    }

    // Final local remux (all segments on SSD -> finishes in ~0.5–2 seconds!)
    rec_task.progress = 96.0;
    rec_task.updated_at = Utc::now().timestamp();
    let _ = mgr.db.upsert_download(rec_task);
    let _ = app.emit("download-updated", &*rec_task);

    let video_list = stage_dir.join("video.txt");
    let v_content: String = video_files
        .iter()
        .map(|name| format!("file '{name}'\n"))
        .collect();
    if let Err(e) = tokio::fs::write(&video_list, v_content).await {
        return DownloadOutcome::Failed(format!("failed writing concat list: {e}"));
    }

    let mut cmd = Command::new(ffmpeg);
    cmd.args(["-y", "-f", "concat", "-safe", "0", "-i"])
        .arg(&video_list);

    if !audio_files.is_empty() {
        let audio_list = stage_dir.join("audio.txt");
        let a_content: String = audio_files
            .iter()
            .map(|name| format!("file '{name}'\n"))
            .collect();
        if let Err(e) = tokio::fs::write(&audio_list, a_content).await {
            return DownloadOutcome::Failed(format!("failed writing audio concat list: {e}"));
        }
        cmd.args(["-f", "concat", "-safe", "0", "-i"])
            .arg(&audio_list)
            .args(["-map", "0:v:0", "-map", "1:a:0"]);
    } else {
        cmd.args(["-map", "0:v:0", "-map", "0:a:0?"]);
    }

    cmd.args([
        "-c:v",
        "copy",
        "-c:a",
        "copy",
        "-bsf:a",
        "aac_adtstoasc",
        "-movflags",
        "+faststart",
        "-loglevel",
        "error",
        &rec_task.file_path,
    ])
    .stdout(Stdio::null())
    .stderr(Stdio::piped());

    #[cfg(windows)]
    {
        const CREATE_NO_WINDOW: u32 = 0x08000000;
        cmd.creation_flags(CREATE_NO_WINDOW);
    }

    let mut child = match cmd.spawn() {
        Ok(c) => c,
        Err(e) => return DownloadOutcome::Failed(format!("ffmpeg remux spawn failed: {e}")),
    };

    let stderr = child.stderr.take();
    let stderr_task = tokio::spawn(async move {
        let mut lines = Vec::new();
        if let Some(s) = stderr {
            let mut reader = BufReader::new(s).lines();
            while let Ok(Some(l)) = reader.next_line().await {
                let t = l.trim();
                if !t.is_empty() {
                    lines.push(t.to_string());
                    if lines.len() > 5 {
                        lines.remove(0);
                    }
                }
            }
        }
        lines.join(" | ")
    });

    let wait_res = tokio::select! {
        st = child.wait() => Ok(st),
        _ = wait_for_stop(ctrl_rx) => {
            let _ = child.kill().await;
            Err(*ctrl_rx.borrow())
        }
    };

    let err_txt = stderr_task.await.unwrap_or_default();
    match wait_res {
        Err(ControlSignal::Pause) => DownloadOutcome::Paused,
        Err(ControlSignal::Cancel) => DownloadOutcome::Cancelled,
        Err(ControlSignal::Run) => DownloadOutcome::Failed("Remux interrupted".into()),
        Ok(Ok(status)) if status.success() => DownloadOutcome::Completed,
        Ok(Ok(_)) => DownloadOutcome::Failed(if err_txt.is_empty() {
            "Local remux failed".into()
        } else {
            format!("Remux failed: {err_txt}")
        }),
        Ok(Err(e)) => DownloadOutcome::Failed(format!("ffmpeg wait error: {e}")),
    }
}

async fn fetch_segment_to_file(
    client: &reqwest::Client,
    url: &str,
    referer: &str,
    dest: &Path,
) -> Result<u64, FetchErr> {
    let resp = client
        .get(url)
        .header(REFERER, referer)
        .header(USER_AGENT, STREAM_UA)
        .send()
        .await
        .map_err(|e| FetchErr::Other(format!("http error: {e}")))?;

    let status = resp.status();
    if status.as_u16() == 403 || status.as_u16() == 410 || status.as_u16() == 401 {
        return Err(FetchErr::TokenExpired(status.as_u16()));
    }
    if !status.is_success() {
        return Err(FetchErr::Other(format!("HTTP {status}")));
    }
    let bytes = resp
        .bytes()
        .await
        .map_err(|e| FetchErr::Other(format!("read error: {e}")))?;
    let len = bytes.len() as u64;
    let tmp = dest.with_extension("part");
    tokio::fs::write(&tmp, &bytes)
        .await
        .map_err(|e| FetchErr::Other(format!("disk write error: {e}")))?;
    tokio::fs::rename(&tmp, dest)
        .await
        .map_err(|e| FetchErr::Other(format!("rename error: {e}")))?;
    Ok(len)
}

#[allow(clippy::too_many_arguments)]
async fn run_proxy_ffmpeg_fallback(
    mgr: &Arc<DownloadManager>,
    app: &AppHandle,
    ffmpeg: &Path,
    ott: Ott,
    master_url: &str,
    referer: &str,
    rec_task: &mut DownloadRecord,
    dur_hint: f64,
    ctrl_rx: &mut tokio::sync::watch::Receiver<ControlSignal>,
) -> DownloadOutcome {
    let (_sess_id, local_master_url) = mgr
        .proxy
        .register_session(StreamSession {
            ott,
            content_id: rec_task.content_id.clone(),
            master_url: master_url.to_string(),
            referer: referer.to_string(),
        })
        .await;

    let mut cmd = Command::new(ffmpeg);
    cmd.args([
        "-y",
        "-i",
        &local_master_url,
        "-map",
        "0:v:0",
        "-map",
        "0:a:0?",
        "-c:v",
        "copy",
        "-c:a",
        "copy",
        "-bsf:a",
        "aac_adtstoasc",
        "-movflags",
        "+faststart",
        "-progress",
        "pipe:1",
        "-nostats",
        "-loglevel",
        "error",
        &rec_task.file_path,
    ])
    .stdout(Stdio::piped())
    .stderr(Stdio::piped());

    #[cfg(windows)]
    {
        const CREATE_NO_WINDOW: u32 = 0x08000000;
        cmd.creation_flags(CREATE_NO_WINDOW);
    }

    let mut child = match cmd.spawn() {
        Ok(c) => c,
        Err(e) => return DownloadOutcome::Failed(format!("ffmpeg spawn failed: {e}")),
    };

    let stdout = child.stdout.take();
    let stderr = child.stderr.take();
    let stderr_task = tokio::spawn(async move {
        let mut lines = Vec::new();
        if let Some(s) = stderr {
            let mut r = BufReader::new(s).lines();
            while let Ok(Some(l)) = r.next_line().await {
                let t = l.trim();
                if !t.is_empty() {
                    lines.push(t.to_string());
                    if lines.len() > 5 {
                        lines.remove(0);
                    }
                }
            }
        }
        lines.join(" | ")
    });

    let mut lines = stdout.map(|s| BufReader::new(s).lines());
    loop {
        tokio::select! {
            _ = wait_for_stop(ctrl_rx) => {
                let _ = child.kill().await;
                let _ = child.wait().await;
                return match *ctrl_rx.borrow() {
                    ControlSignal::Pause => DownloadOutcome::Paused,
                    _ => DownloadOutcome::Cancelled,
                };
            }
            line_res = async {
                match lines.as_mut() {
                    Some(l) => l.next_line().await,
                    None => Ok(None),
                }
            } => {
                match line_res {
                    Ok(Some(line)) => {
                        if let Some(us_str) = line.strip_prefix("out_time_us=") {
                            if let Ok(us) = us_str.trim().parse::<f64>() {
                                let sec = us / 1_000_000.0;
                                let pct = ((sec / dur_hint) * 100.0).clamp(0.0, 99.0);
                                if (pct - rec_task.progress).abs() >= 1.0 {
                                    rec_task.progress = pct;
                                    rec_task.updated_at = Utc::now().timestamp();
                                    let _ = mgr.db.upsert_download(rec_task);
                                    let _ = app.emit("download-updated", &*rec_task);
                                }
                            }
                        } else if let Some(sz_str) = line.strip_prefix("total_size=") {
                            if let Ok(sz) = sz_str.trim().parse::<u64>() {
                                rec_task.bytes_written = sz;
                            }
                        }
                    }
                    _ => break,
                }
            }
        }
    }

    let status = child.wait().await;
    let err_txt = stderr_task.await.unwrap_or_default();
    if status.map(|s| s.success()).unwrap_or(false) {
        DownloadOutcome::Completed
    } else {
        DownloadOutcome::Failed(if err_txt.is_empty() {
            "Download failed during remux.".into()
        } else {
            format!("Remux failed: {err_txt}")
        })
    }
}

fn find_ffmpeg() -> Option<PathBuf> {
    crate::deps::find_ffmpeg()
}

fn sanitize_filename(name: &str) -> String {
    let cleaned = name
        .chars()
        .map(|c| match c {
            '/' | '\\' | ':' | '*' | '?' | '"' | '<' | '>' | '|' => ' ',
            other if other.is_control() => ' ',
            other => other,
        })
        .collect::<String>()
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ");

    let trimmed = cleaned.trim_end_matches(['.', ' ']);
    if trimmed.is_empty() {
        return "video".to_string();
    }

    // Avoid Windows reserved DOS device names (CON, PRN, AUX, NUL, COM1-9, LPT1-9)
    let upper = trimmed.to_ascii_uppercase();
    let is_reserved = matches!(
        upper.as_str(),
        "CON"
            | "PRN"
            | "AUX"
            | "NUL"
            | "COM1"
            | "COM2"
            | "COM3"
            | "COM4"
            | "COM5"
            | "COM6"
            | "COM7"
            | "COM8"
            | "COM9"
            | "LPT1"
            | "LPT2"
            | "LPT3"
            | "LPT4"
            | "LPT5"
            | "LPT6"
            | "LPT7"
            | "LPT8"
            | "LPT9"
    );
    if is_reserved {
        format!("{trimmed}_")
    } else {
        trimmed.to_string()
    }
}

#[cfg(test)]
mod tests {
    use super::{parse_media_segments, sanitize_filename, select_hls_variants};

    #[test]
    fn test_sanitize_filename_windows_safe() {
        assert_eq!(sanitize_filename("Dark: S1 / E1?"), "Dark S1 E1");
        assert_eq!(sanitize_filename("CON"), "CON_");
        assert_eq!(sanitize_filename("aux"), "aux_");
        assert_eq!(sanitize_filename("Episode 1... "), "Episode 1");
        assert_eq!(sanitize_filename("   "), "video");
    }

    #[test]
    fn test_select_hls_variants_picks_highest_res_and_preferred_audio() {
        let master = "#EXTM3U\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",LANGUAGE=\"eng\",NAME=\"1. English\",DEFAULT=YES,URI=\"a/0/0.m3u8\"\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",LANGUAGE=\"hin\",NAME=\"2. Hindi\",DEFAULT=NO,URI=\"a/1/1.m3u8\"\n\
#EXT-X-STREAM-INF:BANDWIDTH=600000,AUDIO=\"aac\",RESOLUTION=1280x720\n\
720p/720p.m3u8\n\
#EXT-X-STREAM-INF:BANDWIDTH=1200000,AUDIO=\"aac\",RESOLUTION=1920x1080\n\
1080p/1080p.m3u8\n";
        let picked = select_hls_variants(master, "https://cdn.example/files/1/master.m3u8", "hi").unwrap();
        assert_eq!(picked.video_url, "https://cdn.example/files/1/1080p/1080p.m3u8");
        assert_eq!(picked.audio_url.as_deref(), Some("https://cdn.example/files/1/a/1/1.m3u8"));

        let segs = parse_media_segments(
            "#EXTM3U\n#EXTINF:5.0,\n000.woff2\n#EXTINF:5.0,\n001.jpg\n",
            "https://cdn.example/files/1/1080p/1080p.m3u8",
        );
        assert_eq!(segs.len(), 2);
        assert_eq!(segs[0], "https://cdn.example/files/1/1080p/000.woff2");
    }
}
