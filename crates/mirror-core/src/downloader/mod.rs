pub mod remux;

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::Arc;
use std::time::{Duration, Instant};

use chrono::Utc;
use futures_util::stream::{self, StreamExt};
use reqwest::header::{REFERER, USER_AGENT};
use serde::{Deserialize, Serialize};
use tokio::sync::{Mutex, RwLock, Semaphore};
use uuid::Uuid;

use crate::db::{AppDb, DownloadRecord};
use crate::events::{emit_typed, EventSink};
use crate::hls::{parse_media_segments_with_durations, select_hls_variants};
use crate::netmirror::{NetMirrorClient, NetMirrorError, Ott};
use crate::proxy::{ProxyState, StreamSession};

pub use self::remux::{
    BoxFuture, ControlSignal, NoRemuxHlsRemuxer, RemuxOutcome, RemuxRequest, Remuxer,
};

const STREAM_UA: &str = "Mozilla/5.0 (X11; Linux x86_64; rv:130.0) Gecko/20100101 Firefox/130.0";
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

pub struct DownloadManager {
    db: Arc<AppDb>,
    client: Arc<NetMirrorClient>,
    proxy: ProxyState,
    remuxer: Arc<dyn Remuxer>,
    events: Arc<dyn EventSink>,
    semaphore: Arc<Semaphore>,
    next_generation: AtomicU64,
    controls: Arc<Mutex<HashMap<String, (u64, tokio::sync::watch::Sender<ControlSignal>)>>>,
}

impl DownloadManager {
    pub fn new(
        db: Arc<AppDb>,
        client: Arc<NetMirrorClient>,
        proxy: ProxyState,
        remuxer: Arc<dyn Remuxer>,
        events: Arc<dyn EventSink>,
    ) -> Self {
        let _ = db.mark_interrupted_downloads_paused();
        Self {
            db,
            client,
            proxy,
            remuxer,
            events,
            semaphore: Arc::new(Semaphore::new(CONCURRENT_DOWNLOADS)),
            next_generation: AtomicU64::new(1),
            controls: Arc::new(Mutex::new(HashMap::new())),
        }
    }

    fn emit_updated(&self, rec: &DownloadRecord) {
        emit_typed(self.events.as_ref(), "download-updated", rec);
    }

    fn persist_existing(&self, rec: &DownloadRecord) -> bool {
        if self.db.update_download_if_exists(rec).unwrap_or(false) {
            self.emit_updated(rec);
            true
        } else {
            false
        }
    }

    async fn is_current_gen(&self, id: &str, generation: u64) -> bool {
        self.controls
            .lock()
            .await
            .get(id)
            .is_some_and(|(stored, _)| *stored == generation)
    }

    async fn claim_exit_gen(&self, id: &str, generation: u64) -> bool {
        let mut guard = self.controls.lock().await;
        if guard.get(id).is_some_and(|(stored, _)| *stored == generation) {
            guard.remove(id);
            true
        } else {
            false
        }
    }

    pub async fn enqueue(
        self: &Arc<Self>,
        req: EnqueueDownloadRequest,
    ) -> Result<DownloadRecord, String> {
        let mut results = self.enqueue_batch(vec![req]).await?;
        results
            .pop()
            .ok_or_else(|| "Download already queued or completed".to_string())
    }

    pub async fn enqueue_batch(
        self: &Arc<Self>,
        requests: Vec<EnqueueDownloadRequest>,
    ) -> Result<Vec<DownloadRecord>, String> {
        if requests.is_empty() {
            return Ok(Vec::new());
        }
        if !self.remuxer.is_available() {
            return Err(self.remuxer.unavailable_error());
        }

        let _token = self
            .db
            .get_token()
            .map_err(|e| e.to_string())?
            .ok_or_else(|| "NO_TOKEN".to_string())?;

        let settings = self.db.get_settings().unwrap_or_default();
        let dl_dir = PathBuf::from(&settings.download_dir);
        if settings.download_dir.trim().is_empty() {
            return Err("Download directory is not configured".to_string());
        }
        std::fs::create_dir_all(&dl_dir)
            .map_err(|e| format!("failed to create download folder: {e}"))?;

        let existing = self.db.list_downloads().unwrap_or_default();
        let mut created = Vec::new();

        for req in requests {
            let Some(_ott) = Ott::from_str_opt(&req.ott) else {
                continue;
            };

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
                    if let Ok(resumed) = self.resume(&prev.id).await {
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
            let file_path = if self.remuxer.output_is_hls_folder() {
                dl_dir
                    .join(format!("{safe_name} [{}]", &id[..6]))
                    .join("master.m3u8")
                    .to_string_lossy()
                    .to_string()
            } else {
                dl_dir
                    .join(format!("{safe_name} [{}].mp4", &id[..6]))
                    .to_string_lossy()
                    .to_string()
            };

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

            self.db
                .upsert_download(&record)
                .map_err(|e| e.to_string())?;
            self.emit_updated(&record);
            self.spawn_worker(record.clone(), req.duration_hint_sec.max(1.0))
                .await;
            created.push(record);
        }

        Ok(created)
    }

    pub async fn pause(self: &Arc<Self>, id: &str) -> Result<(), String> {
        if let Some((_, tx)) = self.controls.lock().await.get(id) {
            let _ = tx.send(ControlSignal::Pause);
        }
        if let Ok(Some(mut rec)) = self.db.get_download(id) {
            if rec.status == "queued" || rec.status == "downloading" {
                rec.status = "paused".into();
                rec.updated_at = Utc::now().timestamp();
                self.persist_existing(&rec);
            }
        }
        Ok(())
    }

    pub async fn resume(self: &Arc<Self>, id: &str) -> Result<DownloadRecord, String> {
        if !self.remuxer.is_available() {
            return Err(self.remuxer.unavailable_error());
        }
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

        if rec.status == "downloading"
            || rec.status == "queued"
            || (rec.status == "completed" && rec.file_exists)
        {
            return Ok(rec);
        }

        rec.status = "queued".into();
        rec.error.clear();
        rec.updated_at = Utc::now().timestamp();
        if !self
            .db
            .update_download_if_exists(&rec)
            .map_err(|e| e.to_string())?
        {
            return Err("Download not found".to_string());
        }
        self.emit_updated(&rec);

        self.spawn_worker(rec.clone(), 3600.0).await;
        Ok(rec)
    }

    pub async fn resume_session_paused(self: &Arc<Self>) {
        if !self.remuxer.is_available() {
            return;
        }
        let Ok(all) = self.db.list_downloads() else {
            return;
        };
        for mut rec in all.into_iter().filter(needs_otp_verification) {
            rec.status = "queued".into();
            rec.error.clear();
            rec.updated_at = Utc::now().timestamp();
            if self.persist_existing(&rec) {
                self.spawn_worker(rec, 3600.0).await;
            }
        }
    }

    pub async fn cancel(&self, id: &str) {
        if let Some((_, tx)) = self.controls.lock().await.get(id) {
            let _ = tx.send(ControlSignal::Cancel);
        }
        if let Ok(Some(mut rec)) = self.db.get_download(id) {
            if rec.status == "queued" || rec.status == "downloading" || rec.status == "paused" {
                let stage = staging_dir_for(&rec.file_path, &rec.id);
                let _ = tokio::fs::remove_dir_all(&stage).await;
                cleanup_output_path(&rec.file_path).await;
                rec.status = "cancelled".into();
                rec.updated_at = Utc::now().timestamp();
                self.persist_existing(&rec);
            }
        }
    }

    pub async fn delete(&self, id: &str, delete_file: bool) -> Result<(), String> {
        self.cancel(id).await;
        if let Some(path) = self.db.delete_download(id).map_err(|e| e.to_string())? {
            let stage = staging_dir_for(&path, id);
            let _ = tokio::fs::remove_dir_all(&stage).await;
            if delete_file && !path.is_empty() {
                cleanup_output_path(&path).await;
            }
        }
        Ok(())
    }

    async fn spawn_worker(self: &Arc<Self>, mut rec_task: DownloadRecord, dur_hint: f64) {
        let generation = self.next_generation.fetch_add(1, Ordering::Relaxed);
        let (ctrl_tx, mut ctrl_rx) = tokio::sync::watch::channel(ControlSignal::Run);
        {
            let mut guard = self.controls.lock().await;
            if let Some((_, old_tx)) = guard.insert(rec_task.id.clone(), (generation, ctrl_tx)) {
                let _ = old_tx.send(ControlSignal::Pause);
            }
        }

        let mgr = Arc::clone(self);
        tokio::spawn(async move {
            let permit = tokio::select! {
                res = mgr.semaphore.acquire() => match res {
                    Ok(p) => p,
                    Err(_) => {
                        mgr.claim_exit_gen(&rec_task.id, generation).await;
                        return;
                    }
                },
                _ = wait_for_stop(&mut ctrl_rx) => {
                    let sig = *ctrl_rx.borrow();
                    if mgr.claim_exit_gen(&rec_task.id, generation).await {
                        finish_stopped(&mgr.db, mgr.events.as_ref(), &mut rec_task, sig).await;
                    }
                    return;
                }
            };
            let _permit = permit;

            let sig = *ctrl_rx.borrow();
            if sig != ControlSignal::Run {
                if mgr.claim_exit_gen(&rec_task.id, generation).await {
                    finish_stopped(&mgr.db, mgr.events.as_ref(), &mut rec_task, sig).await;
                }
                return;
            }

            if !mgr.is_current_gen(&rec_task.id, generation).await {
                return;
            }

            if !mgr.remuxer.is_available() {
                if mgr.claim_exit_gen(&rec_task.id, generation).await {
                    rec_task.status = "failed".into();
                    rec_task.error = mgr.remuxer.unavailable_error();
                    rec_task.updated_at = Utc::now().timestamp();
                    mgr.persist_existing(&rec_task);
                }
                return;
            }

            let Some(ott) = Ott::from_str_opt(&rec_task.ott) else {
                mgr.claim_exit_gen(&rec_task.id, generation).await;
                return;
            };

            rec_task.status = "downloading".into();
            rec_task.error.clear();
            rec_task.updated_at = Utc::now().timestamp();
            if !mgr.persist_existing(&rec_task) {
                mgr.claim_exit_gen(&rec_task.id, generation).await;
                return;
            }

            let token = match mgr.db.get_token().ok().flatten() {
                Some(t) => t,
                None => {
                    if mgr.claim_exit_gen(&rec_task.id, generation).await {
                        rec_task.status = "paused".into();
                        rec_task.error = SESSION_EXPIRED_ERROR.into();
                        rec_task.updated_at = Utc::now().timestamp();
                        mgr.persist_existing(&rec_task);
                    }
                    return;
                }
            };

            let resolve_res = tokio::select! {
                res = mgr.client.resolve(ott, &rec_task.content_id, &token) => res,
                _ = wait_for_stop(&mut ctrl_rx) => {
                    let sig = *ctrl_rx.borrow();
                    if mgr.claim_exit_gen(&rec_task.id, generation).await {
                        finish_stopped(&mgr.db, mgr.events.as_ref(), &mut rec_task, sig).await;
                    }
                    return;
                }
            };

            let resolved = match resolve_res {
                Ok(r) => r,
                Err(NetMirrorError::NoToken) => {
                    if mgr.claim_exit_gen(&rec_task.id, generation).await {
                        rec_task.status = "paused".into();
                        rec_task.error = SESSION_EXPIRED_ERROR.into();
                        rec_task.updated_at = Utc::now().timestamp();
                        mgr.persist_existing(&rec_task);
                    }
                    return;
                }
                Err(e) => {
                    if mgr.claim_exit_gen(&rec_task.id, generation).await {
                        rec_task.status = "failed".into();
                        rec_task.error = format!("Stream resolve failed: {e}");
                        rec_task.updated_at = Utc::now().timestamp();
                        mgr.persist_existing(&rec_task);
                    }
                    return;
                }
            };

            let outcome = run_parallel_hls_download(
                &mgr,
                ott,
                &resolved.url,
                &resolved.referer,
                &mut rec_task,
                dur_hint,
                &mut ctrl_rx,
            )
            .await;

            if !mgr.claim_exit_gen(&rec_task.id, generation).await {
                return;
            }

            match outcome {
                DownloadOutcome::Completed { final_path } => {
                    let stage = staging_dir_for(&rec_task.file_path, &rec_task.id);
                    let _ = tokio::fs::remove_dir_all(&stage).await;
                    rec_task.file_path = final_path.to_string_lossy().to_string();
                    if final_path.extension().and_then(|e| e.to_str()) == Some("m3u8") {
                        if let Some(dir) = final_path.parent() {
                            rec_task.bytes_written = dir_size_bytes(dir);
                        }
                    } else if let Ok(meta) = tokio::fs::metadata(&final_path).await {
                        rec_task.bytes_written = meta.len();
                    }
                    rec_task.status = "completed".into();
                    rec_task.progress = 100.0;
                    rec_task.file_exists = Path::new(&rec_task.file_path).exists();
                    rec_task.error.clear();
                    rec_task.updated_at = Utc::now().timestamp();
                    if !mgr.persist_existing(&rec_task) {
                        cleanup_output_path(&rec_task.file_path).await;
                    }
                }
                DownloadOutcome::Paused => {
                    rec_task.status = "paused".into();
                    rec_task.updated_at = Utc::now().timestamp();
                    mgr.persist_existing(&rec_task);
                }
                DownloadOutcome::SessionExpired => {
                    rec_task.status = "paused".into();
                    rec_task.error = SESSION_EXPIRED_ERROR.into();
                    rec_task.updated_at = Utc::now().timestamp();
                    mgr.persist_existing(&rec_task);
                }
                DownloadOutcome::Cancelled => {
                    let stage = staging_dir_for(&rec_task.file_path, &rec_task.id);
                    let _ = tokio::fs::remove_dir_all(&stage).await;
                    cleanup_output_path(&rec_task.file_path).await;
                    rec_task.status = "cancelled".into();
                    rec_task.updated_at = Utc::now().timestamp();
                    mgr.persist_existing(&rec_task);
                }
                DownloadOutcome::Failed(err) => {
                    cleanup_output_path(&rec_task.file_path).await;
                    rec_task.status = "failed".into();
                    rec_task.error = err;
                    rec_task.updated_at = Utc::now().timestamp();
                    mgr.persist_existing(&rec_task);
                }
            }
        });
    }
}

async fn cleanup_output_path(file_path: &str) {
    if file_path.is_empty() {
        return;
    }
    let p = Path::new(file_path);
    if p.extension()
        .and_then(|e| e.to_str())
        .is_some_and(|e| e.eq_ignore_ascii_case("m3u8"))
    {
        if let Some(dir) = p.parent() {
            let _ = tokio::fs::remove_dir_all(dir).await;
            return;
        }
    }
    if p.is_dir() {
        let _ = tokio::fs::remove_dir_all(p).await;
    } else {
        let _ = tokio::fs::remove_file(p).await;
    }
}

fn dir_size_bytes(dir: &Path) -> u64 {
    std::fs::read_dir(dir)
        .ok()
        .into_iter()
        .flatten()
        .flatten()
        .filter_map(|e| e.metadata().ok())
        .filter(|m| m.is_file())
        .map(|m| m.len())
        .sum()
}

enum DownloadOutcome {
    Completed { final_path: PathBuf },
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

pub async fn wait_for_stop(rx: &mut tokio::sync::watch::Receiver<ControlSignal>) {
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
    events: &dyn EventSink,
    rec: &mut DownloadRecord,
    sig: ControlSignal,
) {
    match sig {
        ControlSignal::Pause => {
            rec.status = "paused".into();
            rec.updated_at = Utc::now().timestamp();
            if db.update_download_if_exists(rec).unwrap_or(false) {
                emit_typed(events, "download-updated", rec);
            }
        }
        ControlSignal::Cancel => {
            let stage = staging_dir_for(&rec.file_path, &rec.id);
            let _ = tokio::fs::remove_dir_all(&stage).await;
            cleanup_output_path(&rec.file_path).await;
            rec.status = "cancelled".into();
            rec.updated_at = Utc::now().timestamp();
            if db.update_download_if_exists(rec).unwrap_or(false) {
                emit_typed(events, "download-updated", rec);
            }
        }
        ControlSignal::Run => {}
    }
}

fn staging_dir_for(file_path: &str, id: &str) -> PathBuf {
    let p = Path::new(file_path);
    let base = if p
        .extension()
        .and_then(|e| e.to_str())
        .is_some_and(|e| e.eq_ignore_ascii_case("m3u8"))
    {
        p.parent().and_then(Path::parent)
    } else {
        p.parent()
    };
    let parent = base
        .filter(|d| !d.as_os_str().is_empty())
        .unwrap_or_else(|| Path::new("."));
    parent.join(".mirror-tmp").join(id)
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
    video_segs: Vec<(f64, String)>,
    audio_segs: Vec<(f64, String)>,
    referer: String,
    needs_fallback: bool,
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
            let resolved =
                mgr.client
                    .resolve(ott, content_id, &token)
                    .await
                    .map_err(|e| match e {
                        NetMirrorError::NoToken => DownloadOutcome::SessionExpired,
                        other => DownloadOutcome::Failed(format!("Stream resolve failed: {other}")),
                    })?;
            (resolved.url, resolved.referer)
        };

        let (master_text, master_final) =
            match fetch_playlist_text(&mgr.client, &master_url, &referer).await {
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
                needs_fallback: true,
            });
        };

        let (video_m3u8, video_final) =
            match fetch_playlist_text(&mgr.client, &variants.video_url, &referer).await {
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
                needs_fallback: true,
            });
        }

        let video_segs = parse_media_segments_with_durations(&video_m3u8, &video_final);
        if video_segs.is_empty() {
            return Err(DownloadOutcome::Failed(
                "No video segments found in stream".into(),
            ));
        }

        let audio_segs = if let Some(ref aurl) = variants.audio_url {
            match fetch_playlist_text(&mgr.client, aurl, &referer).await {
                Ok((atext, afinal)) => {
                    if atext.contains("#EXT-X-KEY:") || atext.contains("#EXT-X-MAP:") {
                        return Ok(ResolvedSegmentPlan {
                            video_segs: Vec::new(),
                            audio_segs: Vec::new(),
                            referer,
                            needs_fallback: true,
                        });
                    }
                    let parsed = parse_media_segments_with_durations(&atext, &afinal);
                    if parsed.is_empty() {
                        return Err(DownloadOutcome::Failed(
                            "No audio segments found in stream".into(),
                        ));
                    }
                    parsed
                }
                Err(FetchErr::TokenExpired(_)) if attempt == 0 => continue,
                Err(FetchErr::TokenExpired(_)) => return Err(DownloadOutcome::SessionExpired),
                Err(FetchErr::Other(e)) => {
                    return Err(DownloadOutcome::Failed(format!(
                        "Audio playlist fetch failed: {e}"
                    )));
                }
            }
        } else {
            Vec::new()
        };

        return Ok(ResolvedSegmentPlan {
            video_segs,
            audio_segs,
            referer,
            needs_fallback: false,
        });
    }

    Err(DownloadOutcome::SessionExpired)
}

fn merge_refreshed_segment_urls(
    fresh_video: Vec<(f64, String)>,
    fresh_audio: Vec<(f64, String)>,
    expected_video_count: usize,
    expected_audio_count: usize,
) -> Result<Vec<String>, String> {
    if fresh_video.len() < expected_video_count {
        return Err(format!(
            "Refreshed video playlist has {} segments, expected at least {}",
            fresh_video.len(),
            expected_video_count
        ));
    }
    if fresh_audio.len() < expected_audio_count {
        return Err(format!(
            "Refreshed audio playlist has {} segments, expected at least {}",
            fresh_audio.len(),
            expected_audio_count
        ));
    }
    let mut combined = Vec::with_capacity(expected_video_count + expected_audio_count);
    combined.extend(
        fresh_video
            .into_iter()
            .take(expected_video_count)
            .map(|(_, u)| u),
    );
    combined.extend(
        fresh_audio
            .into_iter()
            .take(expected_audio_count)
            .map(|(_, u)| u),
    );
    Ok(combined)
}

fn hls_output_dir_for(file_path: &str) -> PathBuf {
    let p = Path::new(file_path);
    if p.extension()
        .and_then(|e| e.to_str())
        .is_some_and(|ext| ext.eq_ignore_ascii_case("m3u8"))
    {
        p.parent().unwrap_or_else(|| Path::new(".")).to_path_buf()
    } else {
        p.to_path_buf()
    }
}

#[allow(clippy::too_many_arguments)]
async fn run_parallel_hls_download(
    mgr: &Arc<DownloadManager>,
    ott: Ott,
    master_url: &str,
    referer: &str,
    rec_task: &mut DownloadRecord,
    dur_hint: f64,
    ctrl_rx: &mut tokio::sync::watch::Receiver<ControlSignal>,
) -> DownloadOutcome {
    let plan = tokio::select! {
        res = resolve_segment_plan(
            mgr,
            ott,
            &rec_task.content_id,
            &rec_task.audio_lang,
            Some((master_url, referer)),
        ) => match res {
            Ok(p) => p,
            Err(outcome) => return outcome,
        },
        _ = wait_for_stop(ctrl_rx) => {
            return match *ctrl_rx.borrow() {
                ControlSignal::Cancel => DownloadOutcome::Cancelled,
                _ => DownloadOutcome::Paused,
            };
        }
    };

    if plan.needs_fallback {
        let (_sess_id, local_master_url) = mgr
            .proxy
            .register_session(StreamSession {
                ott,
                content_id: rec_task.content_id.clone(),
                master_url: master_url.to_string(),
                referer: plan.referer.clone(),
            })
            .await;

        let db = Arc::clone(&mgr.db);
        let events = Arc::clone(&mgr.events);
        let ctrl_for_cb = ctrl_rx.clone();
        let rec_snap = Arc::new(std::sync::Mutex::new(rec_task.clone()));
        let rec_for_cb = Arc::clone(&rec_snap);
        let on_progress: Arc<dyn Fn(f64, u64) + Send + Sync> = Arc::new(move |pct, bytes| {
            if *ctrl_for_cb.borrow() != ControlSignal::Run {
                return;
            }
            if let Ok(mut r) = rec_for_cb.lock() {
                r.progress = pct;
                if bytes > 0 {
                    r.bytes_written = bytes;
                }
                r.updated_at = Utc::now().timestamp();
                if db.update_download_if_exists(&r).unwrap_or(false) {
                    emit_typed(events.as_ref(), "download-updated", &*r);
                }
            }
        });

        let out = mgr
            .remuxer
            .fallback_proxy_download(
                &local_master_url,
                Path::new(&rec_task.file_path),
                dur_hint,
                on_progress,
                ctrl_rx,
            )
            .await;

        if let Ok(r) = rec_snap.lock() {
            rec_task.progress = r.progress;
            rec_task.bytes_written = r.bytes_written;
        }
        return match out {
            RemuxOutcome::Completed { final_path } => DownloadOutcome::Completed { final_path },
            RemuxOutcome::Paused => DownloadOutcome::Paused,
            RemuxOutcome::Cancelled => DownloadOutcome::Cancelled,
            RemuxOutcome::Failed(e) => DownloadOutcome::Failed(e),
        };
    }

    let video_segs = plan.video_segs;
    let audio_segs = plan.audio_segs;
    let expected_video_count = video_segs.len();
    let expected_audio_count = audio_segs.len();
    let initial_referer = plan.referer;

    let stage_dir = staging_dir_for(&rec_task.file_path, &rec_task.id);
    if let Err(e) = tokio::fs::create_dir_all(&stage_dir).await {
        return DownloadOutcome::Failed(format!("failed to create staging folder: {e}"));
    }
    let hls_output_dir = mgr
        .remuxer
        .output_is_hls_folder()
        .then(|| hls_output_dir_for(&rec_task.file_path));

    struct SegJob {
        idx: usize,
        name: String,
        dest: PathBuf,
    }
    let mut initial_urls = Vec::with_capacity(video_segs.len() + audio_segs.len());
    let mut jobs = Vec::with_capacity(video_segs.len() + audio_segs.len());
    let mut video_files: Vec<(f64, String)> = Vec::with_capacity(video_segs.len());
    let mut audio_files: Vec<(f64, String)> = Vec::with_capacity(audio_segs.len());

    for (idx, (dur, u)) in video_segs.into_iter().enumerate() {
        let name = format!("v_{idx:05}.ts");
        let dest = stage_dir.join(&name);
        video_files.push((dur, name.clone()));
        let job_idx = initial_urls.len();
        initial_urls.push(u);
        jobs.push(SegJob {
            idx: job_idx,
            name,
            dest,
        });
    }
    for (idx, (dur, u)) in audio_segs.into_iter().enumerate() {
        let name = format!("a_{idx:05}.ts");
        let dest = stage_dir.join(&name);
        audio_files.push((dur, name.clone()));
        let job_idx = initial_urls.len();
        initial_urls.push(u);
        jobs.push(SegJob {
            idx: job_idx,
            name,
            dest,
        });
    }

    let total_segs = jobs.len().max(1);
    let completed_segs = Arc::new(AtomicUsize::new(0));
    let bytes_total = Arc::new(AtomicU64::new(0));
    let last_emit = Arc::new(Mutex::new(Instant::now() - Duration::from_secs(1)));

    let mut pending_jobs = Vec::with_capacity(jobs.len());
    for job in jobs {
        if let Ok(meta) = tokio::fs::metadata(&job.dest).await {
            if meta.is_file() && meta.len() > 0 {
                completed_segs.fetch_add(1, Ordering::Relaxed);
                bytes_total.fetch_add(meta.len(), Ordering::Relaxed);
                continue;
            }
        }
        if let Some(ref out_dir) = hls_output_dir {
            if let Ok(meta) = tokio::fs::metadata(out_dir.join(&job.name)).await {
                if meta.is_file() && meta.len() > 0 {
                    completed_segs.fetch_add(1, Ordering::Relaxed);
                    bytes_total.fetch_add(meta.len(), Ordering::Relaxed);
                    continue;
                }
            }
        }
        pending_jobs.push(job);
    }

    {
        let done = completed_segs.load(Ordering::Relaxed);
        let pct = ((done as f64 / total_segs as f64) * 95.0).clamp(0.0, 95.0);
        rec_task.progress = pct;
        rec_task.bytes_written = bytes_total.load(Ordering::Relaxed);
        rec_task.updated_at = Utc::now().timestamp();
        if *ctrl_rx.borrow() == ControlSignal::Run {
            mgr.persist_existing(rec_task);
        }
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
            let mut ctrl = ctrl_for_stream.clone();
            let completed = Arc::clone(&completed_segs);
            let bytes = Arc::clone(&bytes_total);
            let last_emit = Arc::clone(&last_emit);
            let db = Arc::clone(&mgr.db);
            let events = Arc::clone(&mgr.events);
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
                    if expired_flag.load(Ordering::Relaxed) || first_err.lock().await.is_some() {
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
                                if *ctrl.borrow() == ControlSignal::Run
                                    && db.update_download_if_exists(&r).unwrap_or(false)
                                {
                                    emit_typed(events.as_ref(), "download-updated", &*r);
                                }
                            }
                            return;
                        }
                        Err(FetchErr::TokenExpired(_)) => {
                            let mut refreshed = false;
                            {
                                let _guard = ref_lock.lock().await;
                                if *ctrl.borrow() != ControlSignal::Run {
                                    return;
                                }
                                if expired_flag.load(Ordering::Acquire)
                                    || first_err.lock().await.is_some()
                                {
                                    return;
                                }
                                if epoch_arc.load(Ordering::Acquire) != epoch_before {
                                    refreshed = true;
                                } else if total_ref_arc.load(Ordering::Relaxed)
                                    < MAX_DOWNLOAD_TOKEN_REFRESHES
                                    && consec_ref_arc.load(Ordering::Relaxed)
                                        < MAX_CONSECUTIVE_REFRESH_FAILURES
                                {
                                    total_ref_arc.fetch_add(1, Ordering::Relaxed);
                                    consec_ref_arc.fetch_add(1, Ordering::Relaxed);
                                    let refresh_res = tokio::select! {
                                        res = resolve_segment_plan(
                                            &mgr_c,
                                            ott,
                                            &content_id,
                                            &audio_lang,
                                            None,
                                        ) => res,
                                        _ = wait_for_stop(&mut ctrl) => return,
                                    };
                                    match refresh_res {
                                        Ok(fresh) if !fresh.needs_fallback => {
                                            match merge_refreshed_segment_urls(
                                                fresh.video_segs,
                                                fresh.audio_segs,
                                                expected_video_count,
                                                expected_audio_count,
                                            ) {
                                                Ok(combined) => {
                                                    if !combined.is_empty() {
                                                        *urls_arc.write().await = combined;
                                                    }
                                                    if !fresh.referer.is_empty() {
                                                        *ref_arc.write().await = fresh.referer;
                                                    }
                                                    epoch_arc.fetch_add(1, Ordering::Release);
                                                    refreshed = true;
                                                }
                                                Err(msg) => {
                                                    let mut err_guard = first_err.lock().await;
                                                    if err_guard.is_none() {
                                                        *err_guard = Some(msg);
                                                    }
                                                    return;
                                                }
                                            }
                                        }
                                        Ok(_) => {
                                            let mut err_guard = first_err.lock().await;
                                            if err_guard.is_none() {
                                                *err_guard = Some(
                                                    "Stream switched to encrypted/fMP4 format during download"
                                                        .into(),
                                                );
                                            }
                                            return;
                                        }
                                        Err(DownloadOutcome::SessionExpired) => {
                                            expired_flag.store(true, Ordering::Release);
                                            return;
                                        }
                                        Err(DownloadOutcome::Failed(err)) => {
                                            let mut err_guard = first_err.lock().await;
                                            if err_guard.is_none() {
                                                *err_guard = Some(err);
                                            }
                                            return;
                                        }
                                        Err(_) => {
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
                                tokio::time::sleep(Duration::from_millis(250 * io_attempts as u64))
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

    rec_task.progress = 96.0;
    rec_task.updated_at = Utc::now().timestamp();
    mgr.persist_existing(rec_task);

    let req = RemuxRequest {
        stage_dir: &stage_dir,
        video_segments: &video_files,
        audio_segments: &audio_files,
        audio_lang: &rec_task.audio_lang,
        output_path: Path::new(&rec_task.file_path),
    };

    match mgr.remuxer.remux(req, ctrl_rx).await {
        RemuxOutcome::Completed { final_path } => DownloadOutcome::Completed { final_path },
        RemuxOutcome::Paused => DownloadOutcome::Paused,
        RemuxOutcome::Cancelled => DownloadOutcome::Cancelled,
        RemuxOutcome::Failed(err) => DownloadOutcome::Failed(err),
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

pub fn sanitize_filename(name: &str) -> String {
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
    use super::*;

    #[test]
    fn test_sanitize_filename_windows_safe() {
        assert_eq!(sanitize_filename("Dark: S1 / E1?"), "Dark S1 E1");
        assert_eq!(sanitize_filename("CON"), "CON_");
        assert_eq!(sanitize_filename("aux"), "aux_");
        assert_eq!(sanitize_filename("Episode 1... "), "Episode 1");
        assert_eq!(sanitize_filename("   "), "video");
    }

    #[tokio::test]
    async fn test_no_remux_hls_remuxer_writes_playable_playlists() {
        let tmp = std::env::temp_dir().join(format!("mirror-noremux-test-{}", Uuid::new_v4()));
        let stage = tmp.join("stage");
        let out_dir = tmp.join("out");
        std::fs::create_dir_all(&stage).unwrap();
        std::fs::write(stage.join("v_00000.ts"), b"VIDEO0").unwrap();
        std::fs::write(stage.join("a_00000.ts"), b"AUDIO0").unwrap();

        let remuxer = NoRemuxHlsRemuxer;
        let (_tx, mut rx) = tokio::sync::watch::channel(ControlSignal::Run);
        let outcome = remuxer
            .remux(
                RemuxRequest {
                    stage_dir: &stage,
                    video_segments: &[(5.0, "v_00000.ts".into())],
                    audio_segments: &[(5.0, "a_00000.ts".into())],
                    audio_lang: "en",
                    output_path: &out_dir.join("master.m3u8"),
                },
                &mut rx,
            )
            .await;

        match outcome {
            RemuxOutcome::Completed { final_path } => {
                assert_eq!(final_path, out_dir.join("master.m3u8"));
                assert!(final_path.is_file());
                assert!(out_dir.join("video.m3u8").is_file());
                assert!(out_dir.join("audio.m3u8").is_file());
                assert!(out_dir.join("v_00000.ts").is_file());
                assert!(out_dir.join("a_00000.ts").is_file());
                let master = std::fs::read_to_string(&final_path).unwrap();
                assert!(master.contains("audio.m3u8"));
                assert!(master.contains("video.m3u8"));
            }
            _ => panic!("expected Completed"),
        }

        let _ = std::fs::remove_dir_all(&tmp);
    }

    #[test]
    fn test_merge_refreshed_segment_urls_validates_counts_and_alignment() {
        // Exact match aligns video then audio
        let merged = merge_refreshed_segment_urls(
            vec![(6.0, "v0".into()), (6.0, "v1".into())],
            vec![(6.0, "a0".into())],
            2,
            1,
        )
        .unwrap();
        assert_eq!(merged, vec!["v0", "v1", "a0"]);

        // Extra trailing segments in refreshed playlist preserve existing audio index alignment
        let trimmed = merge_refreshed_segment_urls(
            vec![(6.0, "v0".into()), (6.0, "v1".into()), (6.0, "v2".into())],
            vec![(6.0, "a0".into()), (6.0, "a1".into())],
            2,
            1,
        )
        .unwrap();
        assert_eq!(trimmed, vec!["v0", "v1", "a0"]);

        // Fewer video or audio segments than existing plan fails loudly
        assert!(merge_refreshed_segment_urls(
            vec![(6.0, "v0".into())],
            vec![(6.0, "a0".into())],
            2,
            1,
        )
        .is_err());
        assert!(merge_refreshed_segment_urls(
            vec![(6.0, "v0".into()), (6.0, "v1".into())],
            vec![],
            2,
            1,
        )
        .is_err());
    }

    #[tokio::test]
    async fn test_no_remux_hls_remuxer_resumes_from_partial_output_dir() {
        let tmp = std::env::temp_dir().join(format!("mirror-noremux-resume-{}", Uuid::new_v4()));
        let stage = tmp.join("stage");
        let out_dir = tmp.join("out");
        std::fs::create_dir_all(&stage).unwrap();
        std::fs::create_dir_all(&out_dir).unwrap();

        // Simulate a prior partial move where v_00000.ts is already in out_dir while v_00001.ts
        // and a_00000.ts remain in stage_dir.
        std::fs::write(out_dir.join("v_00000.ts"), b"VIDEO0").unwrap();
        std::fs::write(stage.join("v_00001.ts"), b"VIDEO1").unwrap();
        std::fs::write(stage.join("a_00000.ts"), b"AUDIO0").unwrap();

        let remuxer = NoRemuxHlsRemuxer;
        let (_tx, mut rx) = tokio::sync::watch::channel(ControlSignal::Run);
        let outcome = remuxer
            .remux(
                RemuxRequest {
                    stage_dir: &stage,
                    video_segments: &[(5.0, "v_00000.ts".into()), (5.0, "v_00001.ts".into())],
                    audio_segments: &[(5.0, "a_00000.ts".into())],
                    audio_lang: "en",
                    output_path: &out_dir.join("master.m3u8"),
                },
                &mut rx,
            )
            .await;

        match outcome {
            RemuxOutcome::Completed { final_path } => {
                assert_eq!(final_path, out_dir.join("master.m3u8"));
                assert_eq!(std::fs::read(out_dir.join("v_00000.ts")).unwrap(), b"VIDEO0");
                assert_eq!(std::fs::read(out_dir.join("v_00001.ts")).unwrap(), b"VIDEO1");
                assert_eq!(std::fs::read(out_dir.join("a_00000.ts")).unwrap(), b"AUDIO0");
                assert!(out_dir.join("video.m3u8").is_file());
                assert!(out_dir.join("audio.m3u8").is_file());
                assert!(out_dir.join("master.m3u8").is_file());
            }
            _ => panic!("expected Completed on resumed partial output dir"),
        }

        let _ = std::fs::remove_dir_all(&tmp);
    }

    #[tokio::test]
    async fn test_resolve_segment_plan_propagates_audio_playlist_failure() {
        use axum::http::StatusCode;
        use axum::routing::get;
        use axum::Router;

        let app = Router::new()
            .route(
                "/master.m3u8",
                get(|| async {
                    "#EXTM3U\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",LANGUAGE=\"eng\",NAME=\"English\",DEFAULT=YES,URI=\"audio.m3u8\"\n\
#EXT-X-STREAM-INF:BANDWIDTH=1200000,AUDIO=\"aac\",RESOLUTION=1920x1080\n\
video.m3u8\n"
                }),
            )
            .route(
                "/video.m3u8",
                get(|| async { "#EXTM3U\n#EXTINF:5.0,\nv0.ts\n#EXT-X-ENDLIST\n" }),
            )
            .route(
                "/audio.m3u8",
                get(|| async { (StatusCode::INTERNAL_SERVER_ERROR, "upstream error") }),
            );

        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        tokio::spawn(async move {
            let _ = axum::serve(listener, app).await;
        });

        let tmp = std::env::temp_dir().join(format!("mirror-audio-err-{}", Uuid::new_v4()));
        let db = Arc::new(AppDb::open_in_memory().unwrap());
        let client = Arc::new(NetMirrorClient::with_base_url(format!(
            "http://127.0.0.1:{port}/"
        )));
        let images = Arc::new(crate::cache::ImageCache::new(
            tmp.join("imgs"),
            client.stream_client().clone(),
        ));
        let proxy = crate::proxy::start_proxy_server(
            Arc::clone(&client),
            Arc::clone(&db),
            images,
        )
        .await
        .unwrap();
        let events: Arc<dyn EventSink> = Arc::new(crate::events::NoopEventSink);
        let mgr = Arc::new(DownloadManager::new(
            db,
            client,
            proxy,
            Arc::new(NoRemuxHlsRemuxer),
            events,
        ));

        let master_url = format!("http://127.0.0.1:{port}/master.m3u8");
        let res = resolve_segment_plan(
            &mgr,
            Ott::Nf,
            "c1",
            "en",
            Some((&master_url, "https://net52.cc")),
        )
        .await;
        assert!(matches!(res, Err(DownloadOutcome::Failed(ref msg)) if msg.contains("Audio playlist fetch failed")));

        let _ = std::fs::remove_dir_all(&tmp);
    }

    #[tokio::test]
    async fn test_claim_exit_gen_respects_worker_generation() {
        let tmp = std::env::temp_dir().join(format!("mirror-gen-test-{}", Uuid::new_v4()));
        let db = Arc::new(AppDb::open_in_memory().unwrap());
        let client = Arc::new(NetMirrorClient::new());
        let images = Arc::new(crate::cache::ImageCache::new(
            tmp.join("imgs"),
            client.stream_client().clone(),
        ));
        let proxy = crate::proxy::start_proxy_server(
            Arc::clone(&client),
            Arc::clone(&db),
            images,
        )
        .await
        .unwrap();
        let events: Arc<dyn EventSink> = Arc::new(crate::events::NoopEventSink);
        let mgr = Arc::new(DownloadManager::new(
            db,
            client,
            proxy,
            Arc::new(NoRemuxHlsRemuxer),
            events,
        ));

        let (tx1, _rx1) = tokio::sync::watch::channel(ControlSignal::Run);
        let (tx2, _rx2) = tokio::sync::watch::channel(ControlSignal::Run);
        mgr.controls.lock().await.insert("dl-1".into(), (1, tx1));
        mgr.controls.lock().await.insert("dl-1".into(), (2, tx2));

        // Stale generation 1 must NOT remove generation 2's control entry
        assert!(!mgr.claim_exit_gen("dl-1", 1).await);
        assert!(mgr.is_current_gen("dl-1", 2).await);

        // Current generation 2 claims and removes its control entry
        assert!(mgr.claim_exit_gen("dl-1", 2).await);
        assert!(!mgr.is_current_gen("dl-1", 2).await);

        let _ = std::fs::remove_dir_all(&tmp);
    }
}
