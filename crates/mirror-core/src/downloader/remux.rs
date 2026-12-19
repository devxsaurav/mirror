use std::future::Future;
use std::path::{Path, PathBuf};
use std::pin::Pin;
use std::sync::Arc;

use crate::db::{DownloadedAudioTrack, DownloadedSubtitleTrack};
use crate::hls::{
    build_local_master_playlist_multi, build_local_media_playlist_with_options,
    build_local_subtitle_playlist, LocalAudioPlaylistEntry, LocalSubtitlePlaylistEntry,
};

pub type BoxFuture<'a, T> = Pin<Box<dyn Future<Output = T> + Send + 'a>>;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ControlSignal {
    Run,
    Pause,
    Cancel,
}

#[derive(Debug, Clone)]
pub struct RemuxAudioTrack {
    pub id: String,
    pub lang: String,
    pub name: String,
    pub is_default: bool,
    pub segments: Vec<(f64, String)>,
}

#[derive(Debug, Clone)]
pub struct RemuxSubtitleTrack {
    pub id: String,
    pub lang: String,
    pub name: String,
    pub is_default: bool,
    pub forced: bool,
    /// Relative `.vtt` filename inside `stage_dir`, e.g. `"sub_0.vtt"`.
    pub filename: String,
}

#[derive(Debug, Clone, Default)]
pub struct LocalMediaPlaylistMeta {
    pub init_map_name: Option<String>,
    pub media_sequence: u64,
}

#[derive(Debug, Clone, Default)]
pub struct RemuxMediaMeta {
    pub video: LocalMediaPlaylistMeta,
    pub audio: Vec<LocalMediaPlaylistMeta>,
}

pub struct RemuxRequest<'a> {
    pub download_id: &'a str,
    pub stage_dir: &'a Path,
    pub video_segments: &'a [(f64, String)],
    pub audio_tracks: &'a [RemuxAudioTrack],
    pub subtitle_tracks: &'a [RemuxSubtitleTrack],
    pub output_path: &'a Path,
}

pub enum RemuxOutcome {
    Completed {
        final_path: PathBuf,
        audio_tracks: Vec<DownloadedAudioTrack>,
        subtitle_tracks: Vec<DownloadedSubtitleTrack>,
    },
    Paused,
    Cancelled,
    Failed(String),
}

/// Directory storing sidecar WebVTT subtitle files for non-HLS container downloads (e.g. MP4).
pub fn sidecar_subs_dir_for(file_path: &str, id: &str) -> PathBuf {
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
    parent.join(".mirror-subs").join(id)
}

/// Strategy for finalizing downloaded HLS segments (e.g. desktop ffmpeg MP4 remux
/// vs iOS/mobile no-remux local HLS folder).
pub trait Remuxer: Send + Sync + 'static {
    fn is_available(&self) -> bool;

    fn unavailable_error(&self) -> String;

    /// When true, `output_path` is treated as a folder storing segments + `master.m3u8`
    /// playable via `/offline/{download_id}`.
    fn output_is_hls_folder(&self) -> bool {
        false
    }

    /// When true, unencrypted `#EXT-X-MAP:` fMP4 HLS playlists (without byte-range slicing)
    /// can be saved directly into the local HLS folder instead of triggering ffmpeg fallback.
    fn supports_local_fmp4(&self) -> bool {
        false
    }

    fn remux<'a>(
        &'a self,
        req: RemuxRequest<'a>,
        ctrl_rx: &'a mut tokio::sync::watch::Receiver<ControlSignal>,
    ) -> BoxFuture<'a, RemuxOutcome>;

    fn remux_with_meta<'a>(
        &'a self,
        req: RemuxRequest<'a>,
        _meta: &'a RemuxMediaMeta,
        ctrl_rx: &'a mut tokio::sync::watch::Receiver<ControlSignal>,
    ) -> BoxFuture<'a, RemuxOutcome> {
        self.remux(req, ctrl_rx)
    }

    /// Optional fallback for encrypted (`#EXT-X-KEY`) or fMP4 (`#EXT-X-MAP`) playlists.
    fn fallback_proxy_download<'a>(
        &'a self,
        _local_master_url: &'a str,
        _output_path: &'a Path,
        _dur_hint: f64,
        _on_progress: Arc<dyn Fn(f64, u64) + Send + Sync>,
        _ctrl_rx: &'a mut tokio::sync::watch::Receiver<ControlSignal>,
    ) -> BoxFuture<'a, RemuxOutcome> {
        Box::pin(async {
            RemuxOutcome::Failed(
                "This video uses encrypted or byte-range HLS streaming and can't be saved offline on this device."
                    .to_string(),
            )
        })
    }
}

async fn cleanup_stage_part_files(stage_dir: &Path) {
    let Ok(mut entries) = tokio::fs::read_dir(stage_dir).await else {
        return;
    };
    while let Ok(Some(entry)) = entries.next_entry().await {
        let path = entry.path();
        if path
            .extension()
            .and_then(|e| e.to_str())
            .is_some_and(|e| e.eq_ignore_ascii_case("part"))
        {
            let _ = tokio::fs::remove_file(&path).await;
        }
    }
}

/// No-remux implementation that preserves downloaded `.ts` segments and `.vtt` subtitles
/// alongside local VOD `.m3u8` playlists (`master.m3u8`, `video.m3u8`, `audio_{i}.m3u8`,
/// `sub_{j}.m3u8`) playable through the local proxy's `/offline/{download_id}` route.
#[derive(Debug, Default, Clone, Copy)]
pub struct NoRemuxHlsRemuxer;

impl Remuxer for NoRemuxHlsRemuxer {
    fn is_available(&self) -> bool {
        true
    }

    fn unavailable_error(&self) -> String {
        String::new()
    }

    fn output_is_hls_folder(&self) -> bool {
        true
    }

    fn supports_local_fmp4(&self) -> bool {
        true
    }

    fn remux<'a>(
        &'a self,
        req: RemuxRequest<'a>,
        ctrl_rx: &'a mut tokio::sync::watch::Receiver<ControlSignal>,
    ) -> BoxFuture<'a, RemuxOutcome> {
        let empty = RemuxMediaMeta::default();
        Box::pin(async move { self.remux_with_meta(req, &empty, ctrl_rx).await })
    }

    fn remux_with_meta<'a>(
        &'a self,
        req: RemuxRequest<'a>,
        meta: &'a RemuxMediaMeta,
        ctrl_rx: &'a mut tokio::sync::watch::Receiver<ControlSignal>,
    ) -> BoxFuture<'a, RemuxOutcome> {
        let stage_dir = req.stage_dir.to_path_buf();
        let output_dir = if req
            .output_path
            .extension()
            .and_then(|e| e.to_str())
            .is_some_and(|ext| ext.eq_ignore_ascii_case("m3u8"))
        {
            req.output_path
                .parent()
                .unwrap_or_else(|| Path::new("."))
                .to_path_buf()
        } else {
            req.output_path.to_path_buf()
        };
        let video_segments = req.video_segments.to_vec();
        let audio_tracks = req.audio_tracks.to_vec();
        let subtitle_tracks = req.subtitle_tracks.to_vec();
        let video_meta = meta.video.clone();
        let audio_metas = meta.audio.clone();

        Box::pin(async move {
            match *ctrl_rx.borrow() {
                ControlSignal::Pause => return RemuxOutcome::Paused,
                ControlSignal::Cancel => return RemuxOutcome::Cancelled,
                ControlSignal::Run => {}
            }

            let video_m3u8 = build_local_media_playlist_with_options(
                &video_segments,
                video_meta.init_map_name.as_deref(),
                video_meta.media_sequence,
            );
            let total_video_dur: f64 = video_segments
                .iter()
                .map(|(d, _)| if d.is_finite() && *d > 0.0 { *d } else { 6.0 })
                .sum();

            let mut audio_playlists: Vec<(String, String)> = Vec::with_capacity(audio_tracks.len());
            let mut master_audio_entries: Vec<LocalAudioPlaylistEntry> =
                Vec::with_capacity(audio_tracks.len());
            let mut persisted_audio: Vec<DownloadedAudioTrack> =
                Vec::with_capacity(audio_tracks.len());
            let mut init_map_files: Vec<String> = Vec::new();
            if let Some(ref v_init) = video_meta.init_map_name {
                init_map_files.push(v_init.clone());
            }

            for (idx, track) in audio_tracks.iter().enumerate() {
                if track.segments.is_empty() {
                    continue;
                }
                let a_meta = audio_metas.get(idx).cloned().unwrap_or_default();
                if let Some(ref a_init) = a_meta.init_map_name {
                    init_map_files.push(a_init.clone());
                }
                let playlist_name = format!("audio_{idx}.m3u8");
                let playlist_body = build_local_media_playlist_with_options(
                    &track.segments,
                    a_meta.init_map_name.as_deref(),
                    a_meta.media_sequence,
                );
                audio_playlists.push((playlist_name.clone(), playlist_body));
                master_audio_entries.push(LocalAudioPlaylistEntry {
                    lang: track.lang.clone(),
                    name: track.name.clone(),
                    is_default: track.is_default,
                    playlist_name: playlist_name.clone(),
                });
                persisted_audio.push(DownloadedAudioTrack {
                    id: track.id.clone(),
                    lang: track.lang.clone(),
                    name: track.name.clone(),
                    is_default: track.is_default,
                    file_path: playlist_name,
                    stream_index: idx,
                });
            }

            let mut sub_playlists: Vec<(String, String)> =
                Vec::with_capacity(subtitle_tracks.len());
            let mut master_sub_entries: Vec<LocalSubtitlePlaylistEntry> =
                Vec::with_capacity(subtitle_tracks.len());
            let mut persisted_subs: Vec<DownloadedSubtitleTrack> =
                Vec::with_capacity(subtitle_tracks.len());

            for (idx, sub) in subtitle_tracks.iter().enumerate() {
                let vtt_in_stage = stage_dir.join(&sub.filename);
                let vtt_in_out = output_dir.join(&sub.filename);
                if !vtt_in_stage.is_file() && !vtt_in_out.is_file() {
                    continue;
                }
                let playlist_name = format!("sub_{idx}.m3u8");
                let playlist_body = build_local_subtitle_playlist(total_video_dur, &sub.filename);
                sub_playlists.push((playlist_name.clone(), playlist_body));
                master_sub_entries.push(LocalSubtitlePlaylistEntry {
                    lang: sub.lang.clone(),
                    name: sub.name.clone(),
                    is_default: sub.is_default,
                    forced: sub.forced,
                    playlist_name,
                });
                persisted_subs.push(DownloadedSubtitleTrack {
                    id: sub.id.clone(),
                    lang: sub.lang.clone(),
                    name: sub.name.clone(),
                    is_default: sub.is_default,
                    forced: sub.forced,
                    file_path: sub.filename.clone(),
                });
            }

            let master_m3u8 =
                build_local_master_playlist_multi(&master_audio_entries, &master_sub_entries);

            // Build playlists inside stage_dir first so same-filesystem finalization can
            // atomically rename the entire directory without a mid-move pause window.
            if let Err(e) = tokio::fs::write(stage_dir.join("video.m3u8"), &video_m3u8).await {
                return RemuxOutcome::Failed(format!("failed writing video.m3u8: {e}"));
            }
            for (playlist_name, body) in &audio_playlists {
                if let Err(e) = tokio::fs::write(stage_dir.join(playlist_name), body).await {
                    return RemuxOutcome::Failed(format!("failed writing {playlist_name}: {e}"));
                }
            }
            for (playlist_name, body) in &sub_playlists {
                if let Err(e) = tokio::fs::write(stage_dir.join(playlist_name), body).await {
                    return RemuxOutcome::Failed(format!("failed writing {playlist_name}: {e}"));
                }
            }
            if let Err(e) = tokio::fs::write(stage_dir.join("master.m3u8"), &master_m3u8).await {
                return RemuxOutcome::Failed(format!("failed writing master.m3u8: {e}"));
            }

            match *ctrl_rx.borrow() {
                ControlSignal::Pause => return RemuxOutcome::Paused,
                ControlSignal::Cancel => return RemuxOutcome::Cancelled,
                ControlSignal::Run => {}
            }

            // Remove leftover `.part` temp files before finalizing so they aren't moved into
            // the completed HLS directory or counted toward `bytes_written`.
            cleanup_stage_part_files(&stage_dir).await;

            let master_path = output_dir.join("master.m3u8");
            if !output_dir.exists() {
                if let Some(parent) = output_dir.parent().filter(|p| !p.as_os_str().is_empty()) {
                    if let Err(e) = tokio::fs::create_dir_all(parent).await {
                        return RemuxOutcome::Failed(format!(
                            "failed creating HLS parent folder: {e}"
                        ));
                    }
                }
                if tokio::fs::rename(&stage_dir, &output_dir).await.is_ok() {
                    return RemuxOutcome::Completed {
                        final_path: master_path,
                        audio_tracks: persisted_audio,
                        subtitle_tracks: persisted_subs,
                    };
                }
            }

            // Fallback / resume merge path (output_dir already exists or cross-device move):
            // move remaining segments and subtitle files into output_dir, skipping any already
            // present, and write master.m3u8 last so partial folders are never mistaken for finalized downloads.
            if let Err(e) = tokio::fs::create_dir_all(&output_dir).await {
                return RemuxOutcome::Failed(format!("failed creating HLS output folder: {e}"));
            }

            let mut files_to_move: Vec<String> = init_map_files;
            files_to_move.extend(video_segments.iter().map(|(_, n)| n.clone()));
            for track in &audio_tracks {
                files_to_move.extend(track.segments.iter().map(|(_, n)| n.clone()));
            }
            for sub in &persisted_subs {
                files_to_move.push(sub.file_path.clone());
            }

            for name in &files_to_move {
                match *ctrl_rx.borrow() {
                    ControlSignal::Pause => return RemuxOutcome::Paused,
                    ControlSignal::Cancel => return RemuxOutcome::Cancelled,
                    ControlSignal::Run => {}
                }
                let src = stage_dir.join(name);
                let dst = output_dir.join(name);
                if tokio::fs::metadata(&dst)
                    .await
                    .is_ok_and(|m| m.is_file() && m.len() > 0)
                {
                    continue;
                }
                if tokio::fs::rename(&src, &dst).await.is_err() {
                    if let Err(e) = tokio::fs::copy(&src, &dst).await {
                        return RemuxOutcome::Failed(format!(
                            "failed moving segment {name} to HLS folder: {e}"
                        ));
                    }
                    let _ = tokio::fs::remove_file(&src).await;
                }
            }

            if let Err(e) = tokio::fs::write(output_dir.join("video.m3u8"), &video_m3u8).await {
                return RemuxOutcome::Failed(format!("failed writing video.m3u8: {e}"));
            }
            for (playlist_name, body) in &audio_playlists {
                if let Err(e) = tokio::fs::write(output_dir.join(playlist_name), body).await {
                    return RemuxOutcome::Failed(format!("failed writing {playlist_name}: {e}"));
                }
            }
            for (playlist_name, body) in &sub_playlists {
                if let Err(e) = tokio::fs::write(output_dir.join(playlist_name), body).await {
                    return RemuxOutcome::Failed(format!("failed writing {playlist_name}: {e}"));
                }
            }
            if let Err(e) = tokio::fs::write(&master_path, &master_m3u8).await {
                return RemuxOutcome::Failed(format!("failed writing master.m3u8: {e}"));
            }

            RemuxOutcome::Completed {
                final_path: master_path,
                audio_tracks: persisted_audio,
                subtitle_tracks: persisted_subs,
            }
        })
    }
}
