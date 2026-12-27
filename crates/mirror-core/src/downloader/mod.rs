mod anime;
mod engine;
mod limits;
mod probe;
pub mod remux;
#[cfg(test)]
mod tests_transfer;

use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;
use std::time::Duration;

use chrono::Utc;
use futures_util::stream::{self, StreamExt};
use serde::{Deserialize, Serialize};
use tokio::sync::{Mutex, Semaphore};
use uuid::Uuid;

use crate::anime::{parse_episode_id, AnimeService};
use crate::db::{AppDb, DownloadDetails, DownloadRecord, DownloadedAudioTrack, DownloadedSubtitleTrack};
use crate::events::{emit_typed, EventSink};
use crate::hls::{
    merge_webvtt_contents, parse_hls_master_for_quality, parse_hls_media_playlist,
    parse_subtitle_playlist_content, HlsMediaTrack, SubtitlePlaylistContent,
};
use crate::netmirror::{NetMirrorClient, NetMirrorError, Ott};
use crate::proxy::{apply_session_headers, ProxyState, StreamSession};

use self::engine::{
    download_hls, is_unsupported, load_audio_playlists, select_audio, split_playlist, stopped,
    AudioLoad, EngineEnd, HlsOptions, HlsPlan, RefreshErr, ResolvedAudioPlan, Seg,
};
pub(crate) use self::anime::media_headers;
use self::limits::{ConnectionLimits, SlotGuard, SlotQueue};
pub use self::probe::{DownloadProbe, ProbeAudio, ProbeQuality};
pub use self::remux::{
    sidecar_subs_dir_for, BoxFuture, ControlSignal, LocalMediaPlaylistMeta, NoRemuxHlsRemuxer,
    RemuxAudioTrack, RemuxMediaMeta, RemuxOutcome, RemuxRequest, RemuxSubtitleTrack, Remuxer,
};

const MAX_DOWNLOAD_TOKEN_REFRESHES: usize = 6;
pub const SESSION_EXPIRED_ERROR: &str = "Session expired · Verify to resume";

pub fn needs_otp_verification(rec: &DownloadRecord) -> bool {
    if rec.ott.eq_ignore_ascii_case("anime") {
        return false;
    }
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

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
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
    #[serde(default)]
    pub provider: Option<String>,
    #[serde(default)]
    pub exclude_providers: Vec<String>,
    /// Audio languages to keep; empty keeps every language.
    #[serde(default)]
    pub audio_langs: Vec<String>,
}

pub struct DownloadManager {
    db: Arc<AppDb>,
    client: Arc<NetMirrorClient>,
    anime: Option<Arc<AnimeService>>,
    proxy: ProxyState,
    remuxer: Arc<dyn Remuxer>,
    events: Arc<dyn EventSink>,
    slots: Arc<SlotQueue>,
    connections: ConnectionLimits,
    /// Limits how many finished transfers are packaged at once.
    packaging: Semaphore,
    probes: std::sync::Mutex<HashMap<String, (std::time::Instant, DownloadProbe)>>,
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
        let connections = ConnectionLimits::new();
        let cache = Arc::clone(&client.anime_cache);
        connections.set_playback_probe(move || cache.playback_active());
        let _ = db.mark_interrupted_downloads_paused();
        let max = db
            .get_settings()
            .unwrap_or_default()
            .max_concurrent_downloads as usize;
        Self {
            db,
            client,
            anime: None,
            proxy,
            remuxer,
            events,
            slots: SlotQueue::new(max),
            connections,
            packaging: Semaphore::new(1),
            probes: Default::default(),
            next_generation: AtomicU64::new(1),
            controls: Arc::new(Mutex::new(HashMap::new())),
        }
    }

    /// Changes how many titles transfer at once. Running downloads are never interrupted.
    pub fn set_max_concurrent(&self, max: u32) {
        self.slots.set_max(max as usize);
    }

    /// Moves a queued download to the front of the queue.
    pub fn prioritize(&self, id: &str) -> bool {
        self.slots.prioritize(id)
    }

    /// Enables keyless anime downloads.
    pub fn with_anime(mut self, anime: Arc<AnimeService>) -> Self {
        self.anime = Some(anime);
        self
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
        if guard
            .get(id)
            .is_some_and(|(stored, _)| *stored == generation)
        {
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
        // VegaPlay only plays in its own page, so there is no file to fetch.
        if requests
            .iter()
            .any(|r| Ott::from_str_opt(&r.ott) == Some(Ott::Vega))
        {
            return Err("VegaPlay titles can’t be downloaded".to_string());
        }
        if !self.remuxer.is_available() {
            return Err(self.remuxer.unavailable_error());
        }

        let needs_token = self.anime.is_none()
            || requests
                .iter()
                .any(|r| Ott::from_str_opt(&r.ott).is_some_and(|o| o.is_netmirror()));
        if needs_token {
            let _token = self
                .db
                .get_token()
                .map_err(|e| e.to_string())?
                .ok_or_else(|| "NO_TOKEN".to_string())?;
        }

        let settings = self.db.get_settings().unwrap_or_default();
        let dl_dir = PathBuf::from(&settings.download_dir);
        if settings.download_dir.trim().is_empty() {
            return Err("Download directory is not configured".to_string());
        }
        std::fs::create_dir_all(&dl_dir)
            .map_err(|e| format!("failed to create download folder: {e}"))?;

        let existing = self.db.list_downloads().unwrap_or_default();
        let mut seen_batch = HashSet::new();
        let mut created = Vec::new();
        let wants_hls_folder = self.remuxer.output_is_hls_folder();

        for req in requests {
            let Some(ott) = Ott::from_str_opt(&req.ott) else {
                continue;
            };
            let anime_audio = if ott.is_anime() {
                if self.anime.is_none() {
                    continue;
                }
                Some(
                    parse_episode_id(&req.content_id)
                        .map_err(|e| e.to_string())?
                        .1,
                )
            } else {
                None
            };
            if !seen_batch.insert((req.ott.clone(), req.content_id.clone())) {
                continue;
            }

            let base_label = if req.ep_label.is_empty() {
                req.title.clone()
            } else {
                format!("{} - {}", req.title, req.ep_label)
            };
            let display_name = match anime_audio {
                Some(audio) => format!("{base_label} ({})", audio.as_str()),
                None => base_label,
            };
            let audio_lang = anime_audio
                .map(|a| a.as_str().to_string())
                .unwrap_or_else(|| req.audio_lang.clone());

            let (id, file_path, progress, bytes_written) = if let Some(prev) = existing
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
                    let resumed = self.resume(&prev.id).await?;
                    created.push(resumed);
                    continue;
                }

                // Reuse the existing row ID for `failed`, `cancelled`, or missing-file `completed`
                // records so retries never leave orphaned duplicate rows in SQLite or the UI.
                let prev_is_hls = prev.file_path.to_ascii_lowercase().ends_with(".m3u8");
                let prev_base_dir = if prev.file_path.trim().is_empty() {
                    None
                } else if prev_is_hls {
                    Path::new(&prev.file_path).parent().and_then(Path::parent)
                } else {
                    Path::new(&prev.file_path).parent()
                };
                let can_reuse_path = !prev.file_path.trim().is_empty()
                    && prev_is_hls == wants_hls_folder
                    && prev_base_dir.is_some_and(|base| base == dl_dir.as_path());
                let path = if can_reuse_path {
                    prev.file_path.clone()
                } else {
                    build_download_output_path(&dl_dir, &display_name, &prev.id, wants_hls_folder)
                };
                let same_quality = crate::tracks::parse_quality_height(&prev.quality)
                    == crate::tracks::parse_quality_height(&req.quality);
                let preserve_progress = prev.status == "failed" && can_reuse_path && same_quality;
                if prev.status == "failed" && !same_quality {
                    // A failed remux can leave segments in staging and in the HLS
                    // output. Reset only generated media, never the whole output folder.
                    let stage = staging_dir_for(&path, &prev.id);
                    if let Err(err) = tokio::fs::remove_dir_all(stage).await {
                        if err.kind() != std::io::ErrorKind::NotFound {
                            return Err(format!("Could not reset the partial download: {err}"));
                        }
                    }
                    if can_reuse_path && wants_hls_folder {
                        reset_partial_hls_segments(&path)
                            .await
                            .map_err(|e| e.to_string())?;
                    }
                }
                (
                    prev.id.clone(),
                    path,
                    if preserve_progress {
                        prev.progress
                    } else {
                        0.0
                    },
                    if preserve_progress {
                        prev.bytes_written
                    } else {
                        0
                    },
                )
            } else {
                let new_id = Uuid::new_v4().to_string();
                let path =
                    build_download_output_path(&dl_dir, &display_name, &new_id, wants_hls_folder);
                (new_id, path, 0.0, 0)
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
                audio_lang,
                status: "queued".to_string(),
                progress,
                bytes_written,
                file_path,
                file_exists: false,
                error: String::new(),
                created_at: now,
                updated_at: now,
                details: DownloadDetails {
                    audio_langs: req.audio_langs.clone(),
                    ..Default::default()
                },
                ..Default::default()
            };

            if ott.is_anime() {
                let requested_provider = anime::normalize_provider(req.provider.as_deref());
                let exclude_providers: Vec<String> = req
                    .exclude_providers
                    .iter()
                    .filter_map(|p| anime::normalize_provider(Some(p)))
                    .collect();
                if requested_provider.is_some() || !exclude_providers.is_empty() {
                    let stage_dir = staging_dir_for(&record.file_path, &record.id);
                    anime::write_anime_meta(
                        &stage_dir,
                        &anime::AnimeDownloadMeta {
                            requested_provider,
                            resolved_provider: None,
                            exclude_providers,
                        },
                    );
                }
            }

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
        let mut rec = self
            .db
            .get_download(id)
            .map_err(|e| e.to_string())?
            .ok_or_else(|| "Download not found".to_string())?;

        let is_anime = Ott::from_str_opt(&rec.ott).is_some_and(|o| o.is_anime());
        if is_anime && self.anime.is_none() {
            return Err("Anime downloads are not enabled on this platform".to_string());
        }
        if !is_anime {
            let _token = self
                .db
                .get_token()
                .map_err(|e| e.to_string())?
                .ok_or_else(|| "NO_TOKEN".to_string())?;
        }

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

    /// Fetches a finished download again to pick up languages that were unavailable before.
    /// Local HLS folders keep their segments, so only the missing tracks are transferred.
    pub async fn redownload(self: &Arc<Self>, id: &str) -> Result<DownloadRecord, String> {
        let mut rec = self
            .db
            .get_download(id)
            .map_err(|e| e.to_string())?
            .ok_or_else(|| "Download not found".to_string())?;
        if rec.status == "completed" {
            rec.status = "paused".into();
            rec.progress = 0.0;
            rec.details.refetching = Path::new(&rec.file_path).exists();
            self.db
                .update_download_if_exists(&rec)
                .map_err(|e| e.to_string())?;
        }
        self.resume(id).await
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
                if restore_finished(&mut rec).await {
                    self.persist_existing(&rec);
                    return;
                }
                let stage = staging_dir_for(&rec.file_path, &rec.id);
                let _ = tokio::fs::remove_dir_all(&stage).await;
                let subs = sidecar_subs_dir_for(&rec.file_path, &rec.id);
                let _ = tokio::fs::remove_dir_all(&subs).await;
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
            let subs = sidecar_subs_dir_for(&path, id);
            let _ = tokio::fs::remove_dir_all(&subs).await;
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
                res = mgr.slots.acquire(&rec_task.id) => match res {
                    Some(p) => p,
                    None => {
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
            let mut slot = Some(permit);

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
            if ott.is_anime() && mgr.anime.is_none() {
                mgr.claim_exit_gen(&rec_task.id, generation).await;
                return;
            }

            rec_task.status = "downloading".into();
            rec_task.error.clear();
            rec_task.updated_at = Utc::now().timestamp();
            if !mgr.persist_existing(&rec_task) {
                mgr.claim_exit_gen(&rec_task.id, generation).await;
                return;
            }

            let outcome = if ott.is_anime() {
                let anime_svc = Arc::clone(mgr.anime.as_ref().expect("checked anime.is_some()"));
                anime::run_anime_download(&mgr, anime_svc, &mut rec_task, &mut slot, &mut ctrl_rx)
                    .await
            } else {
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

                run_parallel_hls_download(
                    &mgr,
                    ott,
                    &resolved.url,
                    &resolved.referer,
                    &mut rec_task,
                    dur_hint,
                    &mut slot,
                    &mut ctrl_rx,
                )
                .await
            };
            rec_task.speed_bps = 0;
            rec_task.bytes_total = 0;

            if !mgr.claim_exit_gen(&rec_task.id, generation).await {
                return;
            }

            match outcome {
                DownloadOutcome::Completed {
                    final_path,
                    audio_tracks,
                    subtitle_tracks,
                } => {
                    let stage = staging_dir_for(&rec_task.file_path, &rec_task.id);
                    let _ = tokio::fs::remove_dir_all(&stage).await;
                    rec_task.file_path = final_path.to_string_lossy().to_string();
                    rec_task.audio_tracks = audio_tracks;
                    rec_task.subtitle_tracks = subtitle_tracks;
                    if final_path.extension().and_then(|e| e.to_str()) == Some("m3u8") {
                        if let Some(dir) = final_path.parent() {
                            rec_task.bytes_written = dir_size_bytes(dir);
                        }
                    } else if let Ok(meta) = tokio::fs::metadata(&final_path).await {
                        let subs_dir = sidecar_subs_dir_for(&rec_task.file_path, &rec_task.id);
                        rec_task.bytes_written = meta.len() + dir_size_bytes(&subs_dir);
                    }
                    rec_task.details.refetching = false;
                    rec_task.status = "completed".into();
                    rec_task.progress = 100.0;
                    rec_task.file_exists = Path::new(&rec_task.file_path).exists();
                    rec_task.error.clear();
                    rec_task.updated_at = Utc::now().timestamp();
                    if !mgr.persist_existing(&rec_task) {
                        let subs = sidecar_subs_dir_for(&rec_task.file_path, &rec_task.id);
                        let _ = tokio::fs::remove_dir_all(&subs).await;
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
                DownloadOutcome::Cancelled | DownloadOutcome::Failed(_)
                    if restore_finished(&mut rec_task).await =>
                {
                    mgr.persist_existing(&rec_task);
                }
                DownloadOutcome::Cancelled => {
                    let stage = staging_dir_for(&rec_task.file_path, &rec_task.id);
                    let _ = tokio::fs::remove_dir_all(&stage).await;
                    let subs = sidecar_subs_dir_for(&rec_task.file_path, &rec_task.id);
                    let _ = tokio::fs::remove_dir_all(&subs).await;
                    cleanup_output_path(&rec_task.file_path).await;
                    rec_task.status = "cancelled".into();
                    rec_task.updated_at = Utc::now().timestamp();
                    mgr.persist_existing(&rec_task);
                }
                DownloadOutcome::Failed(err) => {
                    let subs = sidecar_subs_dir_for(&rec_task.file_path, &rec_task.id);
                    let _ = tokio::fs::remove_dir_all(&subs).await;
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

/// When a finished file was only being fetched again, drops the attempt and keeps the file.
async fn restore_finished(rec: &mut DownloadRecord) -> bool {
    if !std::mem::take(&mut rec.details.refetching) || !Path::new(&rec.file_path).exists() {
        return false;
    }
    let _ = tokio::fs::remove_dir_all(staging_dir_for(&rec.file_path, &rec.id)).await;
    rec.status = "completed".into();
    rec.progress = 100.0;
    rec.file_exists = true;
    rec.error.clear();
    rec.updated_at = Utc::now().timestamp();
    true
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
    Completed {
        final_path: PathBuf,
        audio_tracks: Vec<DownloadedAudioTrack>,
        subtitle_tracks: Vec<DownloadedSubtitleTrack>,
    },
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
        ControlSignal::Cancel if restore_finished(rec).await => {
            if db.update_download_if_exists(rec).unwrap_or(false) {
                emit_typed(events, "download-updated", rec);
            }
        }
        ControlSignal::Cancel => {
            let stage = staging_dir_for(&rec.file_path, &rec.id);
            let _ = tokio::fs::remove_dir_all(&stage).await;
            let subs = sidecar_subs_dir_for(&rec.file_path, &rec.id);
            let _ = tokio::fs::remove_dir_all(&subs).await;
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

async fn reset_partial_hls_segments(path: &str) -> std::io::Result<()> {
    remove_media_segments(&hls_output_dir_for(path)).await
}

/// Deletes generated video/audio segments from `dir`, leaving everything else alone.
async fn remove_media_segments(dir: &Path) -> std::io::Result<()> {
    let mut files = match tokio::fs::read_dir(dir).await {
        Ok(files) => files,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(()),
        Err(e) => return Err(e),
    };
    while let Some(entry) = files.next_entry().await? {
        let name = entry.file_name();
        let Some((stem, ext)) = name.to_str().and_then(|s| s.rsplit_once('.')) else {
            continue;
        };
        if !matches!(ext, "ts" | "m4s" | "mp4" | "aac") {
            continue;
        }
        let Some((prefix, index)) = stem.rsplit_once('_') else {
            continue;
        };
        if (prefix == "v" || prefix.starts_with("a_"))
            && (index == "init" || (index.len() >= 5 && index.bytes().all(|b| b.is_ascii_digit())))
            && entry.file_type().await?.is_file()
        {
            tokio::fs::remove_file(entry.path()).await?;
        }
    }
    Ok(())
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

fn encode_request_url(url: &str) -> String {
    url.trim()
        .replace('[', "%5B")
        .replace(']', "%5D")
        .replace(' ', "%20")
}

async fn fetch_playlist_text_with_headers(
    http: &reqwest::Client,
    url: &str,
    referer: &str,
    headers: &HashMap<String, String>,
) -> Result<(String, String), FetchErr> {
    let safe_url = encode_request_url(url);
    let resp = apply_session_headers(http.get(&safe_url), referer, headers)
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

async fn fetch_playlist_text(
    client: &NetMirrorClient,
    url: &str,
    referer: &str,
) -> Result<(String, String), FetchErr> {
    let empty = HashMap::new();
    fetch_playlist_text_with_headers(client.http_client(), url, referer, &empty).await
}

async fn resolve_netmirror(
    mgr: &DownloadManager,
    ott: Ott,
    content_id: &str,
) -> Result<(String, String), DownloadOutcome> {
    let token = mgr
        .db
        .get_token()
        .ok()
        .flatten()
        .ok_or(DownloadOutcome::SessionExpired)?;
    match mgr.client.resolve(ott, content_id, &token).await {
        Ok(r) => Ok((r.url, r.referer)),
        Err(NetMirrorError::NoToken) => Err(DownloadOutcome::SessionExpired),
        Err(e) => Err(DownloadOutcome::Failed(format!(
            "Stream resolve failed: {e}"
        ))),
    }
}

/// Resolves a catalog title into a segment plan. `None` means the stream needs the ffmpeg
/// fallback because it can't be saved segment by segment.
async fn resolve_segment_plan(
    mgr: &DownloadManager,
    ott: Ott,
    content_id: &str,
    prefs: &TrackPrefs,
    initial_master: Option<(&str, &str)>,
) -> Result<(HlsPlan, bool), DownloadOutcome> {
    for attempt in 0..2 {
        let (master_url, referer) = match initial_master {
            Some((u, r)) if attempt == 0 => (u.to_string(), r.to_string()),
            _ => {
                if attempt > 0 {
                    tokio::time::sleep(Duration::from_millis(350)).await;
                }
                resolve_netmirror(mgr, ott, content_id).await?
            }
        };
        let fallback = |referer: String| {
            Ok((
                HlsPlan {
                    referer,
                    ..Default::default()
                },
                true,
            ))
        };
        macro_rules! fetch {
            ($url:expr) => {
                match fetch_playlist_text(&mgr.client, $url, &referer).await {
                    Ok(v) => v,
                    Err(FetchErr::TokenExpired(_)) if attempt == 0 => continue,
                    Err(FetchErr::TokenExpired(_)) => return Err(DownloadOutcome::SessionExpired),
                    Err(FetchErr::Other(e)) => return Err(DownloadOutcome::Failed(e)),
                }
            };
        }

        let (master_text, master_final) = fetch!(&master_url);
        let Some(master) = parse_hls_master_for_quality(
            &master_text,
            &master_final,
            &prefs.audio_lang,
            &prefs.quality,
        ) else {
            return fallback(referer);
        };
        let (video_text, video_final) = fetch!(&master.video_url);
        let video = parse_hls_media_playlist(&video_text, &video_final);
        let supports_fmp4 = mgr.remuxer.supports_local_fmp4();
        if is_unsupported(&video, supports_fmp4) {
            return fallback(referer);
        }
        let (video_init, video_media_sequence, video_segs) = split_playlist(video);
        if video_segs.is_empty() {
            return Err(DownloadOutcome::Failed(
                "No video segments found in stream".into(),
            ));
        }

        let wanted = select_audio(master.audio_tracks, &prefs.audio_langs);
        let had_audio = !wanted.is_empty();
        let (audio_tracks, missing_audio) = match load_audio_playlists(
            mgr.client.http_client(),
            wanted,
            &referer,
            "",
            &HashMap::new(),
            supports_fmp4,
        )
        .await
        {
            AudioLoad::Loaded {
                tracks, last_error, ..
            } if had_audio && tracks.is_empty() => {
                return Err(DownloadOutcome::Failed(
                    last_error.unwrap_or_else(|| "Audio playlist fetch failed".into()),
                ));
            }
            AudioLoad::Loaded {
                tracks, missing, ..
            } => (tracks, missing),
            AudioLoad::Expired(_) if attempt == 0 => continue,
            AudioLoad::Expired(_) => return Err(DownloadOutcome::SessionExpired),
            AudioLoad::Unsupported => return fallback(referer),
        };

        return Ok((
            HlsPlan {
                video_init,
                video_media_sequence,
                video_segs,
                video_height: master.video_height,
                audio_tracks,
                missing_audio,
                subtitle_tracks: master.subtitle_tracks,
                referer,
                ..Default::default()
            },
            false,
        ));
    }
    Err(DownloadOutcome::SessionExpired)
}

/// What the user asked to keep.
#[derive(Debug, Clone)]
struct TrackPrefs {
    audio_lang: String,
    audio_langs: Vec<String>,
    quality: String,
}

impl TrackPrefs {
    fn of(rec: &DownloadRecord) -> Self {
        Self {
            audio_lang: rec.audio_lang.clone(),
            audio_langs: rec.details.audio_langs.clone(),
            quality: rec.quality.clone(),
        }
    }
}

#[derive(Debug, Clone)]
struct ExpectedAudioTrack {
    lang: String,
    name: String,
    seg_count: usize,
    has_init_map: bool,
}

fn make_track_slug(lang: &str, name: &str, used: &mut HashSet<String>) -> String {
    let raw = if !lang.trim().is_empty() && !name.trim().is_empty() {
        format!("{}_{}", lang.trim(), name.trim())
    } else if !lang.trim().is_empty() {
        lang.trim().to_string()
    } else if !name.trim().is_empty() {
        name.trim().to_string()
    } else {
        "track".to_string()
    };

    let mut base = String::with_capacity(raw.len().min(32));
    let mut last_sep = false;
    for ch in raw.chars() {
        if base.len() >= 32 {
            break;
        }
        if ch.is_ascii_alphanumeric() {
            base.push(ch.to_ascii_lowercase());
            last_sep = false;
        } else if !last_sep && !base.is_empty() {
            base.push('_');
            last_sep = true;
        }
    }
    let base = base.trim_end_matches('_').to_string();
    let base = if base.is_empty() {
        "track".to_string()
    } else {
        base
    };
    if used.insert(base.clone()) {
        return base;
    }
    let mut suffix = 2usize;
    loop {
        let candidate = format!("{base}_{suffix}");
        if used.insert(candidate.clone()) {
            return candidate;
        }
        suffix += 1;
    }
}

#[cfg(test)]
fn merge_refreshed_segment_urls(
    fresh_video: Vec<(f64, String)>,
    fresh_audio_tracks: Vec<ResolvedAudioPlan>,
    expected_video_count: usize,
    expected_audio: &[ExpectedAudioTrack],
) -> Result<(Vec<String>, Vec<usize>), String> {
    merge_refreshed_segment_urls_with_maps(
        None,
        fresh_video.into_iter().map(Seg::from).collect(),
        fresh_audio_tracks,
        false,
        expected_video_count,
        expected_audio,
    )
    .map(|(segs, failed)| (segs.into_iter().map(|s| s.url).collect(), failed))
}

fn merge_refreshed_segment_urls_with_maps(
    fresh_video_init: Option<Seg>,
    fresh_video: Vec<Seg>,
    fresh_audio_tracks: Vec<ResolvedAudioPlan>,
    expected_video_has_init: bool,
    expected_video_count: usize,
    expected_audio: &[ExpectedAudioTrack],
) -> Result<(Vec<Seg>, Vec<usize>), String> {
    if fresh_video.len() < expected_video_count {
        return Err(format!(
            "Refreshed video playlist has {} segments, expected at least {}",
            fresh_video.len(),
            expected_video_count
        ));
    }
    if expected_video_has_init && fresh_video_init.as_ref().is_none_or(|s| s.url.is_empty()) {
        return Err("Refreshed video playlist is missing its fMP4 init segment".into());
    }
    let total_audio_expected: usize = expected_audio
        .iter()
        .map(|a| a.seg_count + usize::from(a.has_init_map))
        .sum();
    let mut combined = Vec::with_capacity(
        usize::from(expected_video_has_init) + expected_video_count + total_audio_expected,
    );
    if expected_video_has_init {
        combined.extend(fresh_video_init);
    }
    combined.extend(
        fresh_video
            .into_iter()
            .take(expected_video_count),
    );

    let mut used_fresh = vec![false; fresh_audio_tracks.len()];
    let mut failed_audio_indices = Vec::new();
    for (track_idx, expected) in expected_audio.iter().enumerate() {
        let exp_lang = expected.lang.trim().to_ascii_lowercase();
        let exp_name = expected.name.trim().to_ascii_lowercase();
        let has_required_init = |f: &ResolvedAudioPlan| {
            !expected.has_init_map || f.init_map.as_ref().is_some_and(|s| !s.url.is_empty())
        };

        // 1. Exact (lang, name) match with sufficient segments
        let matched = fresh_audio_tracks
            .iter()
            .enumerate()
            .position(|(i, f)| {
                !used_fresh[i]
                    && f.segs.len() >= expected.seg_count
                    && has_required_init(f)
                    && f.track.lang.trim().to_ascii_lowercase() == exp_lang
                    && f.track.name.trim().to_ascii_lowercase() == exp_name
            })
            // 2. Fallback: language match when provider slightly tweaks label text
            .or_else(|| {
                if exp_lang.is_empty() {
                    return None;
                }
                fresh_audio_tracks.iter().enumerate().position(|(i, f)| {
                    !used_fresh[i]
                        && f.segs.len() >= expected.seg_count
                        && has_required_init(f)
                        && crate::tracks::matches_language(
                            Some(&f.track.lang),
                            Some(&f.track.name),
                            &exp_lang,
                        )
                })
            });

        match matched {
            Some(fresh_idx) => {
                used_fresh[fresh_idx] = true;
                if expected.has_init_map {
                    combined.extend(fresh_audio_tracks[fresh_idx].init_map.clone());
                }
                combined.extend(
                    fresh_audio_tracks[fresh_idx]
                        .segs
                        .iter()
                        .take(expected.seg_count)
                        .cloned(),
                );
            }
            None => {
                // Keep index alignment by padding placeholders and mark only this audio track failed.
                let pad_count = expected.seg_count + usize::from(expected.has_init_map);
                combined.extend(std::iter::repeat_n(Seg::from((0.0, String::new())), pad_count));
                failed_audio_indices.push(track_idx);
            }
        }
    }

    if !expected_audio.is_empty() && failed_audio_indices.len() == expected_audio.len() {
        return Err(
            "Refreshed audio playlists did not match expected tracks or segment counts".into(),
        );
    }

    Ok((combined, failed_audio_indices))
}

async fn fetch_and_merge_subtitle_track_with_headers(
    http: &reqwest::Client,
    track: &HlsMediaTrack,
    referer: &str,
    headers: &HashMap<String, String>,
) -> Result<String, String> {
    let (body, final_url) = fetch_playlist_text_with_headers(http, &track.url, referer, headers)
        .await
        .map_err(|e| format!("subtitle fetch failed: {e}"))?;

    match parse_subtitle_playlist_content(&body, &final_url) {
        SubtitlePlaylistContent::Direct(text) => {
            let merged = merge_webvtt_contents(&[text]);
            if merged.is_empty() {
                Err("subtitle document had no cues".into())
            } else {
                Ok(merged)
            }
        }
        SubtitlePlaylistContent::Segments(seg_urls) => {
            if seg_urls.is_empty() {
                return Err("subtitle playlist had no segments".into());
            }
            let referer_owned = referer.to_string();
            let headers_owned = headers.clone();
            let parts: Vec<Option<String>> = stream::iter(seg_urls)
                .map(|url| {
                    let ref_s = referer_owned.clone();
                    let hdrs = anime::media_headers(&track.url, &url, &headers_owned);
                    async move {
                        match fetch_playlist_text_with_headers(http, &url, &ref_s, &hdrs).await {
                            Ok((text, _)) => Some(text),
                            Err(e) => {
                                tracing::warn!("Subtitle segment fetch failed ({url}): {e}");
                                None
                            }
                        }
                    }
                })
                .buffered(4)
                .collect()
                .await;

            let valid_parts: Vec<String> = parts.into_iter().flatten().collect();
            let merged = merge_webvtt_contents(&valid_parts);
            if merged.is_empty() {
                Err("subtitle playlist produced no cues".into())
            } else {
                Ok(merged)
            }
        }
    }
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
    slot: &mut Option<SlotGuard>,
    ctrl_rx: &mut tokio::sync::watch::Receiver<ControlSignal>,
) -> DownloadOutcome {
    let prefs = TrackPrefs::of(rec_task);
    let (plan, needs_fallback) = tokio::select! {
        res = resolve_segment_plan(
            mgr,
            ott,
            &rec_task.content_id,
            &prefs,
            Some((master_url, referer)),
        ) => match res {
            Ok(p) => p,
            Err(outcome) => return outcome,
        },
        _ = wait_for_stop(ctrl_rx) => return stopped(ctrl_rx).unwrap_or(DownloadOutcome::Paused),
    };

    if needs_fallback {
        let (_sess_id, local_master_url) = mgr
            .proxy
            .register_session(StreamSession::netmirror(
                ott,
                rec_task.content_id.clone(),
                master_url.to_string(),
                plan.referer.clone(),
            ))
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
        return out.into();
    }

    let refresh: engine::Refresh = {
        let mgr = Arc::clone(mgr);
        let content_id = rec_task.content_id.clone();
        Arc::new(move || {
            let (mgr, content_id, prefs) = (Arc::clone(&mgr), content_id.clone(), prefs.clone());
            Box::pin(async move {
                match resolve_segment_plan(&mgr, ott, &content_id, &prefs, None).await {
                    Ok((_, true)) => Err(RefreshErr::Failed(
                        "Stream switched to an unsupported format during download".into(),
                    )),
                    Ok((plan, false)) => Ok(plan),
                    Err(DownloadOutcome::Failed(e)) => Err(RefreshErr::Failed(e)),
                    Err(_) => Err(RefreshErr::Expired),
                }
            })
        })
    };
    let opts = HlsOptions {
        refresh,
        max_refreshes: MAX_DOWNLOAD_TOKEN_REFRESHES,
        strict: false,
    };
    match download_hls(mgr, plan, opts, rec_task, slot, ctrl_rx).await {
        EngineEnd::Done(outcome) => outcome,
        EngineEnd::Expired(_) => DownloadOutcome::SessionExpired,
        EngineEnd::Failed(e) => DownloadOutcome::Failed(format!("Segment download failed: {e}")),
    }
}

fn truncate_utf8_bytes(s: &str, max_bytes: usize) -> &str {
    if s.len() <= max_bytes {
        return s;
    }
    let mut end = max_bytes;
    while end > 0 && !s.is_char_boundary(end) {
        end -= 1;
    }
    s[..end].trim_end_matches(['.', ' '])
}

fn build_download_output_path(
    dl_dir: &Path,
    display_name: &str,
    id: &str,
    wants_hls_folder: bool,
) -> String {
    let safe_name = sanitize_filename(display_name);
    let capped = truncate_utf8_bytes(&safe_name, 120);
    let stem = if capped.is_empty() { "video" } else { capped };
    let short_id = &id[..id.len().min(6)];
    if wants_hls_folder {
        dl_dir
            .join(format!("{stem} [{short_id}]"))
            .join("master.m3u8")
            .to_string_lossy()
            .to_string()
    } else {
        dl_dir
            .join(format!("{stem} [{short_id}].mp4"))
            .to_string_lossy()
            .to_string()
    }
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
    use std::time::Instant;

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
        std::fs::write(stage.join("a0_00000.ts"), b"AUDIO0").unwrap();
        std::fs::write(stage.join("a1_00000.ts"), b"AUDIO1").unwrap();
        std::fs::write(
            stage.join("sub_0.vtt"),
            b"WEBVTT\n\n00:00:01.000 --> 00:00:03.000\nHello\n",
        )
        .unwrap();

        let remuxer = NoRemuxHlsRemuxer;
        let (_tx, mut rx) = tokio::sync::watch::channel(ControlSignal::Run);
        let outcome = remuxer
            .remux(
                RemuxRequest {
                    download_id: "dl-test",
                    stage_dir: &stage,
                    video_segments: &[(5.0, "v_00000.ts".into())],
                    audio_tracks: &[
                        RemuxAudioTrack {
                            id: "audio_0".into(),
                            lang: "en".into(),
                            name: "English".into(),
                            is_default: true,
                            segments: vec![(5.0, "a0_00000.ts".into())],
                        },
                        RemuxAudioTrack {
                            id: "audio_1".into(),
                            lang: "hi".into(),
                            name: "Hindi".into(),
                            is_default: false,
                            segments: vec![(5.0, "a1_00000.ts".into())],
                        },
                    ],
                    subtitle_tracks: &[RemuxSubtitleTrack {
                        id: "sub_0".into(),
                        lang: "en".into(),
                        name: "English".into(),
                        is_default: true,
                        forced: false,
                        filename: "sub_0.vtt".into(),
                    }],
                    output_path: &out_dir.join("master.m3u8"),
                },
                &mut rx,
            )
            .await;

        match outcome {
            RemuxOutcome::Completed {
                final_path,
                audio_tracks,
                subtitle_tracks,
            } => {
                assert_eq!(final_path, out_dir.join("master.m3u8"));
                assert!(final_path.is_file());
                assert!(out_dir.join("video.m3u8").is_file());
                assert!(out_dir.join("audio_0.m3u8").is_file());
                assert!(out_dir.join("audio_1.m3u8").is_file());
                assert!(out_dir.join("sub_0.m3u8").is_file());
                assert!(out_dir.join("sub_0.vtt").is_file());
                assert!(out_dir.join("v_00000.ts").is_file());
                assert!(out_dir.join("a0_00000.ts").is_file());
                assert!(out_dir.join("a1_00000.ts").is_file());
                assert_eq!(audio_tracks.len(), 2);
                assert_eq!(subtitle_tracks.len(), 1);
                let master = std::fs::read_to_string(&final_path).unwrap();
                assert!(master.contains("audio_0.m3u8"));
                assert!(master.contains("audio_1.m3u8"));
                assert!(master.contains("sub_0.m3u8"));
                assert!(master.contains("video.m3u8"));
            }
            _ => panic!("expected Completed"),
        }

        let _ = std::fs::remove_dir_all(&tmp);
    }

    #[test]
    fn test_merge_refreshed_segment_urls_validates_counts_and_identity_alignment() {
        let make_fresh = |lang: &str, name: &str, segs: Vec<&str>| ResolvedAudioPlan {
            track: HlsMediaTrack {
                group_id: "aac".into(),
                lang: lang.into(),
                name: name.into(),
                is_default: false,
                autoselect: true,
                forced: false,
                url: format!("https://cdn.example/{lang}.m3u8"),
            },
            init_map: None,
            media_sequence: 0,
            segs: segs.into_iter().map(|s| Seg::from((6.0, s.into()))).collect(),
        };
        let make_exp = |lang: &str, name: &str, seg_count: usize| ExpectedAudioTrack {
            lang: lang.into(),
            name: name.into(),
            seg_count,
            has_init_map: false,
        };

        // Exact match aligns video then multiple audio tracks
        let (merged, dropped) = merge_refreshed_segment_urls(
            vec![(6.0, "v0".into()), (6.0, "v1".into())],
            vec![
                make_fresh("hin", "Hindi", vec!["a0"]),
                make_fresh("eng", "English", vec!["b0", "b1"]),
            ],
            2,
            &[make_exp("hin", "Hindi", 1), make_exp("eng", "English", 2)],
        )
        .unwrap();
        assert_eq!(merged, vec!["v0", "v1", "a0", "b0", "b1"]);
        assert!(dropped.is_empty());

        // When a previously missing track reappears in the middle on refresh, identity matching
        // prevents splicing English into Tamil!
        let (reappeared, dropped_r) = merge_refreshed_segment_urls(
            vec![(6.0, "v0".into())],
            vec![
                make_fresh("hin", "Hindi", vec!["hi0"]),
                make_fresh("eng", "English", vec!["en0"]),
                make_fresh("tam", "Tamil", vec!["ta0"]),
            ],
            1,
            &[make_exp("hin", "Hindi", 1), make_exp("tam", "Tamil", 1)],
        )
        .unwrap();
        assert_eq!(reappeared, vec!["v0", "hi0", "ta0"]);
        assert!(dropped_r.is_empty());

        // When track 0 disappears on refresh, track 0 is dropped without splicing track 1 into it
        let (first_missing, dropped_0) = merge_refreshed_segment_urls(
            vec![(6.0, "v0".into())],
            vec![make_fresh("tam", "Tamil", vec!["ta0"])],
            1,
            &[make_exp("hin", "Hindi", 1), make_exp("tam", "Tamil", 1)],
        )
        .unwrap();
        assert_eq!(first_missing, vec!["v0", "", "ta0"]);
        assert_eq!(dropped_0, vec![0]);

        // Extra trailing segments in refreshed playlist preserve existing audio index alignment
        let (trimmed, dropped_t) = merge_refreshed_segment_urls(
            vec![(6.0, "v0".into()), (6.0, "v1".into()), (6.0, "v2".into())],
            vec![make_fresh("eng", "English", vec!["a0", "a1"])],
            2,
            &[make_exp("eng", "English", 1)],
        )
        .unwrap();
        assert_eq!(trimmed, vec!["v0", "v1", "a0"]);
        assert!(dropped_t.is_empty());

        // Fewer video segments or ALL audio tracks failing returns Err
        assert!(merge_refreshed_segment_urls(
            vec![(6.0, "v0".into())],
            vec![make_fresh("eng", "English", vec!["a0"])],
            2,
            &[make_exp("eng", "English", 1)],
        )
        .is_err());
        assert!(merge_refreshed_segment_urls(
            vec![(6.0, "v0".into()), (6.0, "v1".into())],
            vec![make_fresh("eng", "English", vec![])],
            2,
            &[make_exp("eng", "English", 1)],
        )
        .is_err());
    }

    #[test]
    fn test_make_track_slug_is_deterministic_and_unique() {
        let mut used = HashSet::new();
        assert_eq!(make_track_slug("hin", "Hindi", &mut used), "hin_hindi");
        assert_eq!(
            make_track_slug("en-US.[CC]", "English [CC]", &mut used),
            "en_us_cc_english_cc"
        );
        assert_eq!(make_track_slug("hin", "Hindi", &mut used), "hin_hindi_2");
    }

    #[tokio::test]
    async fn test_no_remux_hls_remuxer_resumes_from_partial_output_dir() {
        let tmp = std::env::temp_dir().join(format!("mirror-noremux-resume-{}", Uuid::new_v4()));
        let stage = tmp.join("stage");
        let out_dir = tmp.join("out");
        std::fs::create_dir_all(&stage).unwrap();
        std::fs::create_dir_all(&out_dir).unwrap();

        // Simulate a prior partial move where v_00000.ts is already in out_dir while v_00001.ts
        // and a0_00000.ts remain in stage_dir.
        std::fs::write(out_dir.join("v_00000.ts"), b"VIDEO0").unwrap();
        std::fs::write(stage.join("v_00001.ts"), b"VIDEO1").unwrap();
        std::fs::write(stage.join("a0_00000.ts"), b"AUDIO0").unwrap();

        let remuxer = NoRemuxHlsRemuxer;
        let (_tx, mut rx) = tokio::sync::watch::channel(ControlSignal::Run);
        let outcome = remuxer
            .remux(
                RemuxRequest {
                    download_id: "dl-resume",
                    stage_dir: &stage,
                    video_segments: &[(5.0, "v_00000.ts".into()), (5.0, "v_00001.ts".into())],
                    audio_tracks: &[RemuxAudioTrack {
                        id: "audio_0".into(),
                        lang: "en".into(),
                        name: "English".into(),
                        is_default: true,
                        segments: vec![(5.0, "a0_00000.ts".into())],
                    }],
                    subtitle_tracks: &[],
                    output_path: &out_dir.join("master.m3u8"),
                },
                &mut rx,
            )
            .await;

        match outcome {
            RemuxOutcome::Completed {
                final_path,
                audio_tracks,
                ..
            } => {
                assert_eq!(final_path, out_dir.join("master.m3u8"));
                assert_eq!(
                    std::fs::read(out_dir.join("v_00000.ts")).unwrap(),
                    b"VIDEO0"
                );
                assert_eq!(
                    std::fs::read(out_dir.join("v_00001.ts")).unwrap(),
                    b"VIDEO1"
                );
                assert_eq!(
                    std::fs::read(out_dir.join("a0_00000.ts")).unwrap(),
                    b"AUDIO0"
                );
                assert!(out_dir.join("video.m3u8").is_file());
                assert!(out_dir.join("audio_0.m3u8").is_file());
                assert!(out_dir.join("master.m3u8").is_file());
                assert_eq!(audio_tracks.len(), 1);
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
        let proxy = crate::proxy::start_proxy_server(Arc::clone(&client), Arc::clone(&db), images)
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
            &TrackPrefs {
                audio_lang: "en".into(),
                audio_langs: Vec::new(),
                quality: "best".into(),
            },
            Some((&master_url, "https://net52.cc")),
        )
        .await;
        assert!(
            matches!(res, Err(DownloadOutcome::Failed(ref msg)) if msg.contains("Audio playlist fetch failed"))
        );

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
        let proxy = crate::proxy::start_proxy_server(Arc::clone(&client), Arc::clone(&db), images)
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

    #[tokio::test]
    async fn test_parallel_download_fetches_all_audio_and_subtitles_resilient_to_track_failures() {
        use axum::http::StatusCode;
        use axum::routing::get;
        use axum::Router;

        let app = Router::new()
            .route(
                "/master.m3u8",
                get(|| async {
                    "#EXTM3U\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",LANGUAGE=\"eng\",NAME=\"1. English\",DEFAULT=YES,AUTOSELECT=YES,URI=\"audio_en.m3u8\"\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",LANGUAGE=\"hin\",NAME=\"2. Hindi\",DEFAULT=NO,AUTOSELECT=YES,URI=\"audio_hi.m3u8\"\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",LANGUAGE=\"tam\",NAME=\"3. Tamil\",DEFAULT=NO,AUTOSELECT=YES,URI=\"audio_broken.m3u8\"\n\
#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subs\",LANGUAGE=\"en\",NAME=\"1. English\",DEFAULT=YES,AUTOSELECT=YES,URI=\"sub_en.vtt\"\n\
#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subs\",LANGUAGE=\"hi\",NAME=\"2. Hindi\",DEFAULT=NO,AUTOSELECT=YES,URI=\"sub_hi.m3u8\"\n\
#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subs\",LANGUAGE=\"es\",NAME=\"3. Spanish\",DEFAULT=NO,AUTOSELECT=YES,URI=\"sub_broken.m3u8\"\n\
#EXT-X-STREAM-INF:BANDWIDTH=1200000,AUDIO=\"aac\",SUBTITLES=\"subs\",RESOLUTION=1920x1080\n\
video.m3u8\n"
                }),
            )
            .route(
                "/video.m3u8",
                get(|| async { "#EXTM3U\n#EXTINF:5.0,\nv0.ts\n#EXT-X-ENDLIST\n" }),
            )
            .route("/v0.ts", get(|| async { b"VIDEO_SEG_0".as_slice() }))
            .route(
                "/audio_en.m3u8",
                get(|| async { "#EXTM3U\n#EXTINF:5.0,\na_en_0.ts\n#EXT-X-ENDLIST\n" }),
            )
            .route("/a_en_0.ts", get(|| async { b"AUDIO_EN_0".as_slice() }))
            .route(
                "/audio_hi.m3u8",
                get(|| async { "#EXTM3U\n#EXTINF:5.0,\na_hi_0.ts\n#EXT-X-ENDLIST\n" }),
            )
            .route("/a_hi_0.ts", get(|| async { b"AUDIO_HI_0".as_slice() }))
            .route(
                "/audio_broken.m3u8",
                get(|| async { (StatusCode::INTERNAL_SERVER_ERROR, "broken audio") }),
            )
            .route(
                "/sub_en.vtt",
                get(|| async { "WEBVTT\n\n00:00:01.000 --> 00:00:03.000\nHello world\n" }),
            )
            .route(
                "/sub_hi.m3u8",
                get(|| async { "#EXTM3U\n#EXTINF:5.0,\nsub_hi_0.vtt\n#EXT-X-ENDLIST\n" }),
            )
            .route(
                "/sub_hi_0.vtt",
                get(|| async { "WEBVTT\n\n00:00:02.000 --> 00:00:04.000\nNamaste\n" }),
            )
            .route(
                "/sub_broken.m3u8",
                get(|| async { (StatusCode::NOT_FOUND, "missing sub") }),
            );

        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        tokio::spawn(async move {
            let _ = axum::serve(listener, app).await;
        });

        let tmp = std::env::temp_dir().join(format!("mirror-multi-dl-{}", Uuid::new_v4()));
        std::fs::create_dir_all(&tmp).unwrap();
        let db = Arc::new(AppDb::open_in_memory().unwrap());
        let client = Arc::new(NetMirrorClient::with_base_url(format!(
            "http://127.0.0.1:{port}/"
        )));
        let images = Arc::new(crate::cache::ImageCache::new(
            tmp.join("imgs"),
            client.stream_client().clone(),
        ));
        let proxy = crate::proxy::start_proxy_server(Arc::clone(&client), Arc::clone(&db), images)
            .await
            .unwrap();
        let events: Arc<dyn EventSink> = Arc::new(crate::events::NoopEventSink);
        let mgr = Arc::new(DownloadManager::new(
            Arc::clone(&db),
            client,
            proxy,
            Arc::new(NoRemuxHlsRemuxer),
            events,
        ));

        let out_master = tmp.join("Show [dl1]").join("master.m3u8");
        let mut rec = DownloadRecord {
            id: "dl-multi-1".into(),
            ott: "nf".into(),
            title_id: "t1".into(),
            content_id: "c1".into(),
            title: "Show".into(),
            ep_label: "S1 E1".into(),
            poster: String::new(),
            quality: "best".into(),
            audio_lang: "hi".into(),
            status: "downloading".into(),
            progress: 0.0,
            bytes_written: 0,
            file_path: out_master.to_string_lossy().to_string(),
            file_exists: false,
            error: String::new(),
            created_at: 1,
            updated_at: 1,
            audio_tracks: Vec::new(),
            subtitle_tracks: Vec::new(),
    ..Default::default()
};
        db.upsert_download(&rec).unwrap();

        let (_tx, mut rx) = tokio::sync::watch::channel(ControlSignal::Run);
        let master_url = format!("http://127.0.0.1:{port}/master.m3u8");
        let outcome = run_parallel_hls_download(
            &mgr,
            Ott::Nf,
            &master_url,
            "https://net52.cc",
            &mut rec,
            60.0,
            &mut None,
            &mut rx,
        )
        .await;

        match outcome {
            DownloadOutcome::Completed {
                final_path,
                audio_tracks,
                subtitle_tracks,
            } => {
                assert_eq!(final_path, out_master);
                // 2 surviving audio tracks (Hindi preferred first, then English; broken Tamil skipped)
                assert_eq!(audio_tracks.len(), 2);
                assert_eq!(audio_tracks[0].name, "Hindi");
                assert!(audio_tracks[0].is_default);
                assert_eq!(audio_tracks[1].name, "English");
                assert!(!audio_tracks[1].is_default);

                // 2 surviving subtitle tracks (English + Hindi; broken Spanish skipped)
                assert_eq!(subtitle_tracks.len(), 2);
                assert_eq!(subtitle_tracks[0].name, "English");
                assert_eq!(subtitle_tracks[1].name, "Hindi");

                let out_dir = final_path.parent().unwrap();
                let master_txt = std::fs::read_to_string(&final_path).unwrap();
                assert!(master_txt.contains("audio_0.m3u8"));
                assert!(master_txt.contains("audio_1.m3u8"));
                assert!(master_txt.contains("sub_0.m3u8"));
                assert!(master_txt.contains("sub_1.m3u8"));
                let sub0 =
                    std::fs::read_to_string(out_dir.join(&subtitle_tracks[0].file_path)).unwrap();
                assert!(sub0.contains("Hello world"));
                let sub1 =
                    std::fs::read_to_string(out_dir.join(&subtitle_tracks[1].file_path)).unwrap();
                assert!(sub1.contains("Namaste"));
            }
            DownloadOutcome::Failed(err) => panic!("expected Completed, got Failed: {err}"),
            _ => panic!("expected Completed"),
        }

        let _ = std::fs::remove_dir_all(&tmp);
    }

    #[tokio::test]
    async fn test_no_remux_fmp4_and_key_method_none_download_end_to_end() {
        use axum::routing::get;
        use axum::Router;

        let app = Router::new()
            .route(
                "/master.m3u8",
                get(|| async {
                    "#EXTM3U\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",LANGUAGE=\"eng\",NAME=\"English\",DEFAULT=YES,AUTOSELECT=YES,URI=\"audio.m3u8\"\n\
#EXT-X-STREAM-INF:BANDWIDTH=1200000,AUDIO=\"aac\",RESOLUTION=1920x1080\n\
video.m3u8\n"
                }),
            )
            .route(
                "/video.m3u8",
                get(|| async {
                    "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-KEY:METHOD=NONE\n#EXT-X-MAP:URI=\"v_init.mp4\"\n#EXTINF:5.0,\nv0.m4s\n#EXT-X-ENDLIST\n"
                }),
            )
            .route("/v_init.mp4", get(|| async { b"FTYP_V_INIT".as_slice() }))
            .route("/v0.m4s", get(|| async { b"MOOF_V_SEG0".as_slice() }))
            .route(
                "/audio.m3u8",
                get(|| async {
                    "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-KEY:METHOD=NONE\n#EXT-X-MAP:URI=\"a_init.mp4\"\n#EXTINF:5.0,\na0.m4s\n#EXT-X-ENDLIST\n"
                }),
            )
            .route("/a_init.mp4", get(|| async { b"FTYP_A_INIT".as_slice() }))
            .route("/a0.m4s", get(|| async { b"MOOF_A_SEG0".as_slice() }));

        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        tokio::spawn(async move {
            let _ = axum::serve(listener, app).await;
        });

        let tmp = std::env::temp_dir().join(format!("mirror-fmp4-dl-{}", Uuid::new_v4()));
        std::fs::create_dir_all(&tmp).unwrap();
        let db = Arc::new(AppDb::open_in_memory().unwrap());
        let client = Arc::new(NetMirrorClient::with_base_url(format!(
            "http://127.0.0.1:{port}/"
        )));
        let images = Arc::new(crate::cache::ImageCache::new(
            tmp.join("imgs"),
            client.stream_client().clone(),
        ));
        let proxy = crate::proxy::start_proxy_server(Arc::clone(&client), Arc::clone(&db), images)
            .await
            .unwrap();
        let events: Arc<dyn EventSink> = Arc::new(crate::events::NoopEventSink);
        let mgr = Arc::new(DownloadManager::new(
            Arc::clone(&db),
            client,
            proxy,
            Arc::new(NoRemuxHlsRemuxer),
            events,
        ));

        let out_master = tmp.join("Fmp4Show [dlf]").join("master.m3u8");
        let mut rec = DownloadRecord {
            id: "dl-fmp4-1".into(),
            ott: "nf".into(),
            title_id: "t1".into(),
            content_id: "c1".into(),
            title: "Fmp4Show".into(),
            ep_label: String::new(),
            poster: String::new(),
            quality: "best".into(),
            audio_lang: "en".into(),
            status: "downloading".into(),
            progress: 0.0,
            bytes_written: 0,
            file_path: out_master.to_string_lossy().to_string(),
            file_exists: false,
            error: String::new(),
            created_at: 1,
            updated_at: 1,
            audio_tracks: Vec::new(),
            subtitle_tracks: Vec::new(),
    ..Default::default()
};
        db.upsert_download(&rec).unwrap();

        let (_tx, mut rx) = tokio::sync::watch::channel(ControlSignal::Run);
        let master_url = format!("http://127.0.0.1:{port}/master.m3u8");
        let outcome = run_parallel_hls_download(
            &mgr,
            Ott::Nf,
            &master_url,
            "https://net52.cc",
            &mut rec,
            60.0,
            &mut None,
            &mut rx,
        )
        .await;

        match outcome {
            DownloadOutcome::Completed {
                final_path,
                audio_tracks,
                ..
            } => {
                assert_eq!(final_path, out_master);
                assert_eq!(audio_tracks.len(), 1);
                let out_dir = final_path.parent().unwrap();
                let video_m3u8 = std::fs::read_to_string(out_dir.join("video.m3u8")).unwrap();
                assert!(video_m3u8.contains("#EXT-X-VERSION:7"));
                assert!(video_m3u8.contains("#EXT-X-MAP:URI=\"v_init.mp4\""));
                assert!(video_m3u8.contains("v_00000.m4s"));
                assert_eq!(
                    std::fs::read(out_dir.join("v_init.mp4")).unwrap(),
                    b"FTYP_V_INIT"
                );
                assert_eq!(
                    std::fs::read(out_dir.join("v_00000.m4s")).unwrap(),
                    b"MOOF_V_SEG0"
                );

                let audio_m3u8 = std::fs::read_to_string(out_dir.join("audio_0.m3u8")).unwrap();
                assert!(audio_m3u8.contains("#EXT-X-MAP:URI=\"a_eng_english_init.mp4\""));
                assert!(audio_m3u8.contains("a_eng_english_00000.m4s"));
                assert_eq!(
                    std::fs::read(out_dir.join("a_eng_english_init.mp4")).unwrap(),
                    b"FTYP_A_INIT"
                );
            }
            DownloadOutcome::Failed(err) => panic!("expected Completed, got Failed: {err}"),
            _ => panic!("expected Completed"),
        }

        let _ = std::fs::remove_dir_all(&tmp);
    }

    #[tokio::test]
    async fn test_enqueue_reuses_failed_row_and_propagates_no_token_on_paused_resume() {
        let tmp = std::env::temp_dir().join(format!("mirror-enqueue-reuse-{}", Uuid::new_v4()));
        std::fs::create_dir_all(&tmp).unwrap();
        let db = Arc::new(
            AppDb::open_in_memory()
                .unwrap()
                .with_default_download_dir(tmp.to_string_lossy().to_string()),
        );
        db.set_token("tok-1").unwrap();

        let client = Arc::new(NetMirrorClient::new());
        let images = Arc::new(crate::cache::ImageCache::new(
            tmp.join("imgs"),
            client.stream_client().clone(),
        ));
        let proxy = crate::proxy::start_proxy_server(Arc::clone(&client), Arc::clone(&db), images)
            .await
            .unwrap();
        let events: Arc<dyn EventSink> = Arc::new(crate::events::NoopEventSink);
        let mgr = Arc::new(DownloadManager::new(
            Arc::clone(&db),
            client,
            proxy,
            Arc::new(NoRemuxHlsRemuxer),
            events,
        ));

        let existing_path = tmp
            .join("Show - S1 E1 [deadbe]")
            .join("master.m3u8")
            .to_string_lossy()
            .to_string();
        db.upsert_download(&DownloadRecord {
            id: "deadbeef-1234-5678-9abc-def012345678".into(),
            ott: "nf".into(),
            title_id: "t1".into(),
            content_id: "c1".into(),
            title: "Show".into(),
            ep_label: "S1 E1".into(),
            poster: String::new(),
            quality: "best".into(),
            audio_lang: "en".into(),
            status: "failed".into(),
            progress: 42.0,
            bytes_written: 1024,
            file_path: existing_path.clone(),
            file_exists: false,
            error: "Network timeout".into(),
            created_at: 1,
            updated_at: 1,
            audio_tracks: Vec::new(),
            subtitle_tracks: Vec::new(),
    ..Default::default()
})
        .unwrap();

        let req = EnqueueDownloadRequest {
            ott: "nf".into(),
            title_id: "t1".into(),
            content_id: "c1".into(),
            title: "Show".into(),
            ep_label: "S1 E1".into(),
            poster: String::new(),
            quality: "best".into(),
            audio_lang: "en".into(),
            duration_hint_sec: 1200.0,
            provider: None,
            exclude_providers: Vec::new(),
    ..Default::default()
};
        let created = mgr.enqueue_batch(vec![req.clone(), req]).await.unwrap();
        assert_eq!(created.len(), 1);
        assert_eq!(created[0].id, "deadbeef-1234-5678-9abc-def012345678");
        assert_eq!(created[0].file_path, existing_path);
        assert_eq!(created[0].status, "queued");
        assert_eq!(created[0].progress, 42.0);
        assert_eq!(db.list_downloads().unwrap().len(), 1);

        // Long titles stay under APFS 255-byte component limit.
        let long_path = build_download_output_path(&tmp, &"A".repeat(400), "12345678", true);
        let folder = Path::new(&long_path)
            .parent()
            .unwrap()
            .file_name()
            .unwrap()
            .to_string_lossy();
        assert!(folder.len() < 140, "folder name too long: {}", folder.len());

        let _ = std::fs::remove_dir_all(&tmp);
    }

    #[tokio::test]
    async fn test_no_remux_cleans_leftover_part_files() {
        let tmp = std::env::temp_dir().join(format!("mirror-clean-part-{}", Uuid::new_v4()));
        let stage = tmp.join("stage");
        let out_dir = tmp.join("out");
        std::fs::create_dir_all(&stage).unwrap();
        std::fs::write(stage.join("v_00000.ts"), b"VIDEO0").unwrap();
        std::fs::write(stage.join("v_00001.part"), b"PARTIAL_JUNK").unwrap();

        let remuxer = NoRemuxHlsRemuxer;
        let (_tx, mut rx) = tokio::sync::watch::channel(ControlSignal::Run);
        let outcome = remuxer
            .remux(
                RemuxRequest {
                    download_id: "dl-clean",
                    stage_dir: &stage,
                    video_segments: &[(5.0, "v_00000.ts".into())],
                    audio_tracks: &[],
                    subtitle_tracks: &[],
                    output_path: &out_dir.join("master.m3u8"),
                },
                &mut rx,
            )
            .await;

        assert!(matches!(outcome, RemuxOutcome::Completed { .. }));
        assert!(out_dir.join("v_00000.ts").is_file());
        assert!(!out_dir.join("v_00001.part").exists());

        let _ = std::fs::remove_dir_all(&tmp);
    }

    #[tokio::test]
    async fn test_download_honors_quality_on_initial_and_refresh_and_resets_failed_retry() {
        use axum::http::StatusCode;
        use axum::routing::get;
        use axum::Router;
        use std::sync::atomic::AtomicUsize;

        let seg_hits = Arc::new(AtomicUsize::new(0));
        let seg_hits_720 = Arc::clone(&seg_hits);
        let seg_hits_1080 = Arc::new(AtomicUsize::new(0));
        let seg_hits_1080_c = Arc::clone(&seg_hits_1080);
        let seg_hits_480 = Arc::new(AtomicUsize::new(0));
        let seg_hits_480_c = Arc::clone(&seg_hits_480);

        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        let master_for_player = format!("http://127.0.0.1:{port}/master.m3u8?in=validtoken");

        let app = Router::new()
            .route(
                "/player.php",
                get(move || {
                    let link = master_for_player.clone();
                    async move {
                        axum::Json(serde_json::json!({
                            "status": "ok",
                            "title": "Quality Test",
                            "video_link": link
                        }))
                    }
                }),
            )
            .route(
                "/master.m3u8",
                get(|| async {
                    "#EXTM3U\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",LANGUAGE=\"eng\",NAME=\"1. English\",DEFAULT=YES,URI=\"audio_en.m3u8\"\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",LANGUAGE=\"hin\",NAME=\"2. Hindi\",DEFAULT=NO,URI=\"audio_hi.m3u8\"\n\
#EXT-X-STREAM-INF:BANDWIDTH=600000,AUDIO=\"aac\",RESOLUTION=854x480\n\
480p.m3u8\n\
#EXT-X-STREAM-INF:BANDWIDTH=1200000,AUDIO=\"aac\",RESOLUTION=1280x720\n\
720p.m3u8\n\
#EXT-X-STREAM-INF:BANDWIDTH=2800000,AUDIO=\"aac\",RESOLUTION=1920x1080\n\
1080p.m3u8\n"
                }),
            )
            .route(
                "/480p.m3u8",
                get(|| async { "#EXTM3U\n#EXTINF:5.0,\nseg480_0.ts\n#EXT-X-ENDLIST\n" }),
            )
            .route(
                "/720p.m3u8",
                get(|| async { "#EXTM3U\n#EXTINF:5.0,\nseg720_0.ts\n#EXT-X-ENDLIST\n" }),
            )
            .route(
                "/1080p.m3u8",
                get(|| async { "#EXTM3U\n#EXTINF:5.0,\nseg1080_0.ts\n#EXT-X-ENDLIST\n" }),
            )
            .route(
                "/audio_en.m3u8",
                get(|| async { "#EXTM3U\n#EXTINF:5.0,\naen_0.ts\n#EXT-X-ENDLIST\n" }),
            )
            .route(
                "/audio_hi.m3u8",
                get(|| async { "#EXTM3U\n#EXTINF:5.0,\nahi_0.ts\n#EXT-X-ENDLIST\n" }),
            )
            .route(
                "/seg480_0.ts",
                get(move || {
                    let hits = Arc::clone(&seg_hits_480_c);
                    async move {
                        hits.fetch_add(1, Ordering::Relaxed);
                        (StatusCode::OK, "V480")
                    }
                }),
            )
            .route(
                "/seg720_0.ts",
                get(move || {
                    let hits = Arc::clone(&seg_hits_720);
                    async move {
                        // First hit returns 403 to trigger a token refresh; second succeeds.
                        let n = hits.fetch_add(1, Ordering::Relaxed);
                        if n == 0 {
                            (StatusCode::FORBIDDEN, "expired")
                        } else {
                            (StatusCode::OK, "V720")
                        }
                    }
                }),
            )
            .route(
                "/seg1080_0.ts",
                get(move || {
                    let hits = Arc::clone(&seg_hits_1080_c);
                    async move {
                        hits.fetch_add(1, Ordering::Relaxed);
                        (StatusCode::OK, "V1080")
                    }
                }),
            )
            .route("/aen_0.ts", get(|| async { "AEN" }))
            .route("/ahi_0.ts", get(|| async { "AHI" }));

        tokio::spawn(async move {
            let _ = axum::serve(listener, app).await;
        });

        let tmp = std::env::temp_dir().join(format!("mirror-dl-quality-{}", Uuid::new_v4()));
        std::fs::create_dir_all(&tmp).unwrap();
        let db = Arc::new(AppDb::open_in_memory().unwrap());
        let mut settings = db.get_settings().unwrap();
        settings.download_dir = tmp.to_string_lossy().to_string();
        db.save_settings(&settings).unwrap();
        db.set_token("tok").unwrap();

        let client = Arc::new(NetMirrorClient::with_base_url(format!(
            "http://127.0.0.1:{port}/"
        )));
        let images = Arc::new(crate::cache::ImageCache::new(
            tmp.join("imgs"),
            client.stream_client().clone(),
        ));
        let proxy = crate::proxy::start_proxy_server(Arc::clone(&client), Arc::clone(&db), images)
            .await
            .unwrap();
        let events: Arc<dyn EventSink> = Arc::new(crate::events::NoopEventSink);
        let mgr = Arc::new(DownloadManager::new(
            Arc::clone(&db),
            client,
            proxy,
            Arc::new(NoRemuxHlsRemuxer),
            events,
        ));

        let master_url = format!("http://127.0.0.1:{port}/master.m3u8");
        let (plan_720, _) = resolve_segment_plan(
            &mgr,
            Ott::Nf,
            "c1",
            &TrackPrefs {
                audio_lang: "hi".into(),
                audio_langs: Vec::new(),
                quality: "720p".into(),
            },
            Some((&master_url, "https://net52.cc")),
        )
        .await
        .unwrap_or_else(|_| panic!("expected Ok plan for 720p"));
        assert!(plan_720.video_segs[0].url.ends_with("/seg720_0.ts"));
        assert_eq!(plan_720.audio_tracks[0].track.lang, "hin");
        assert!(plan_720.audio_tracks[0].track.is_default);

        // End-to-end 720p download with a forced 403 token refresh must keep 720p, never jump to 1080p.
        let rec = mgr
            .enqueue(EnqueueDownloadRequest {
                ott: "nf".into(),
                title_id: "t1".into(),
                content_id: "q-refresh".into(),
                title: "Quality Refresh".into(),
                ep_label: String::new(),
                poster: String::new(),
                quality: "720p".into(),
                audio_lang: "hi".into(),
                duration_hint_sec: 10.0,
                provider: None,
                exclude_providers: Vec::new(),
    ..Default::default()
})
            .await
            .unwrap();
        let deadline = Instant::now() + Duration::from_secs(10);
        let done = loop {
            let cur = db.get_download(&rec.id).unwrap().unwrap();
            if cur.status == "completed" || cur.status == "failed" {
                break cur;
            }
            assert!(Instant::now() < deadline, "download timed out: {cur:?}");
            tokio::time::sleep(Duration::from_millis(25)).await;
        };
        assert_eq!(done.status, "completed", "err={}", done.error);
        assert!(seg_hits.load(Ordering::Relaxed) >= 2);
        assert_eq!(seg_hits_1080.load(Ordering::Relaxed), 0);
        let out_dir = Path::new(&done.file_path).parent().unwrap();
        assert_eq!(std::fs::read(out_dir.join("v_00000.ts")).unwrap(), b"V720");
        assert_eq!(done.audio_tracks[0].lang, "hin");
        assert!(done.audio_tracks[0].is_default);

        // Retrying a failed 1080p download with 480p must clear stale partial staging files and reset progress.
        let stale_path = tmp.join("stale-ep").join("master.m3u8");
        let stale_dir = stale_path.parent().unwrap();
        std::fs::create_dir_all(stale_dir).unwrap();
        std::fs::write(stale_dir.join("v_00000.ts"), b"OLD1080").unwrap();
        std::fs::write(stale_dir.join("notes.txt"), b"keep").unwrap();
        let stale_stage = staging_dir_for(&stale_path.to_string_lossy(), "stale-id");
        std::fs::create_dir_all(&stale_stage).unwrap();
        std::fs::write(stale_stage.join("v_00000.ts"), b"OLD1080").unwrap();
        let now = Utc::now().timestamp();
        db.upsert_download(&DownloadRecord {
            id: "stale-id".into(),
            ott: "nf".into(),
            title_id: "t2".into(),
            content_id: "q-retry".into(),
            title: "Retry Test".into(),
            ep_label: String::new(),
            poster: String::new(),
            quality: "1080p".into(),
            audio_lang: "en".into(),
            status: "failed".into(),
            progress: 50.0,
            bytes_written: 12345,
            file_path: stale_path.to_string_lossy().to_string(),
            file_exists: false,
            error: "network error".into(),
            created_at: now,
            updated_at: now,
            audio_tracks: Vec::new(),
            subtitle_tracks: Vec::new(),
    ..Default::default()
})
        .unwrap();

        let retried = mgr
            .enqueue(EnqueueDownloadRequest {
                ott: "nf".into(),
                title_id: "t2".into(),
                content_id: "q-retry".into(),
                title: "Retry Test".into(),
                ep_label: String::new(),
                poster: String::new(),
                quality: "480p".into(),
                audio_lang: "en".into(),
                duration_hint_sec: 10.0,
                provider: None,
                exclude_providers: Vec::new(),
    ..Default::default()
})
            .await
            .unwrap();
        assert_eq!(retried.id, "stale-id");
        assert_eq!(retried.quality, "480p");
        assert_eq!(retried.progress, 0.0);
        assert_eq!(retried.bytes_written, 0);

        let retried_done = loop {
            let cur = db.get_download(&retried.id).unwrap().unwrap();
            if cur.status == "completed" || cur.status == "failed" {
                break cur;
            }
            assert!(Instant::now() < deadline, "retry timed out: {cur:?}");
            tokio::time::sleep(Duration::from_millis(25)).await;
        };
        assert_eq!(
            retried_done.status, "completed",
            "err={}",
            retried_done.error
        );
        assert!(seg_hits_480.load(Ordering::Relaxed) >= 1);
        assert_eq!(
            std::fs::read(stale_dir.join("v_00000.ts")).unwrap(),
            b"V480"
        );
        assert_eq!(std::fs::read(stale_dir.join("notes.txt")).unwrap(), b"keep");

        let _ = std::fs::remove_dir_all(&tmp);
    }
}
