use std::future::Future;
use std::path::{Path, PathBuf};
use std::pin::Pin;
use std::sync::Arc;

use crate::hls::{build_local_master_playlist, build_local_media_playlist};

pub type BoxFuture<'a, T> = Pin<Box<dyn Future<Output = T> + Send + 'a>>;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ControlSignal {
    Run,
    Pause,
    Cancel,
}

pub struct RemuxRequest<'a> {
    pub stage_dir: &'a Path,
    pub video_segments: &'a [(f64, String)],
    pub audio_segments: &'a [(f64, String)],
    pub audio_lang: &'a str,
    pub output_path: &'a Path,
}

pub enum RemuxOutcome {
    Completed { final_path: PathBuf },
    Paused,
    Cancelled,
    Failed(String),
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

    fn remux<'a>(
        &'a self,
        req: RemuxRequest<'a>,
        ctrl_rx: &'a mut tokio::sync::watch::Receiver<ControlSignal>,
    ) -> BoxFuture<'a, RemuxOutcome>;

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
                "Encrypted or fMP4 HLS fallback is not supported without a native remuxer"
                    .to_string(),
            )
        })
    }
}

/// No-remux implementation that preserves downloaded `.ts` segments alongside local
/// VOD `.m3u8` playlists (`master.m3u8`, `video.m3u8`, optional `audio.m3u8`) playable
/// through the local proxy's `/offline/{download_id}` route.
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

    fn remux<'a>(
        &'a self,
        req: RemuxRequest<'a>,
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
        let audio_segments = req.audio_segments.to_vec();
        let audio_lang = req.audio_lang.to_string();

        Box::pin(async move {
            match *ctrl_rx.borrow() {
                ControlSignal::Pause => return RemuxOutcome::Paused,
                ControlSignal::Cancel => return RemuxOutcome::Cancelled,
                ControlSignal::Run => {}
            }

            let video_m3u8 = build_local_media_playlist(&video_segments);
            let has_audio = !audio_segments.is_empty();
            let audio_m3u8 = if has_audio {
                Some(build_local_media_playlist(&audio_segments))
            } else {
                None
            };
            let master_m3u8 = build_local_master_playlist(has_audio, &audio_lang);

            // Build playlists inside stage_dir first so same-filesystem finalization can
            // atomically rename the entire directory without a mid-move pause window.
            if let Err(e) = tokio::fs::write(stage_dir.join("video.m3u8"), &video_m3u8).await {
                return RemuxOutcome::Failed(format!("failed writing video.m3u8: {e}"));
            }
            if let Some(ref audio_text) = audio_m3u8 {
                if let Err(e) = tokio::fs::write(stage_dir.join("audio.m3u8"), audio_text).await {
                    return RemuxOutcome::Failed(format!("failed writing audio.m3u8: {e}"));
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
                    };
                }
            }

            // Fallback / resume merge path (output_dir already exists or cross-device move):
            // move remaining segments into output_dir, skipping any already present, and write
            // master.m3u8 last so partial folders are never mistaken for finalized downloads.
            if let Err(e) = tokio::fs::create_dir_all(&output_dir).await {
                return RemuxOutcome::Failed(format!("failed creating HLS output folder: {e}"));
            }

            for (_, name) in video_segments.iter().chain(audio_segments.iter()) {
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
            if let Some(ref audio_text) = audio_m3u8 {
                if let Err(e) = tokio::fs::write(output_dir.join("audio.m3u8"), audio_text).await {
                    return RemuxOutcome::Failed(format!("failed writing audio.m3u8: {e}"));
                }
            }
            if let Err(e) = tokio::fs::write(&master_path, &master_m3u8).await {
                return RemuxOutcome::Failed(format!("failed writing master.m3u8: {e}"));
            }

            RemuxOutcome::Completed {
                final_path: master_path,
            }
        })
    }
}
