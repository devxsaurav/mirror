use std::path::Path;
use std::process::Stdio;
use std::sync::Arc;

use mirror_core::downloader::{
    wait_for_stop, BoxFuture, ControlSignal, RemuxOutcome, RemuxRequest, Remuxer,
};
use tokio::io::{AsyncBufReadExt, BufReader};
use tokio::process::Command;

#[derive(Debug, Default, Clone, Copy)]
pub struct FfmpegRemuxer;

impl Remuxer for FfmpegRemuxer {
    fn is_available(&self) -> bool {
        crate::deps::find_ffmpeg().is_some()
    }

    fn unavailable_error(&self) -> String {
        "ffmpeg was not found. Install ffmpeg in Settings to enable offline downloads.".to_string()
    }

    fn remux<'a>(
        &'a self,
        req: RemuxRequest<'a>,
        ctrl_rx: &'a mut tokio::sync::watch::Receiver<ControlSignal>,
    ) -> BoxFuture<'a, RemuxOutcome> {
        let stage_dir = req.stage_dir.to_path_buf();
        let output_path = req.output_path.to_path_buf();
        let video_files: Vec<String> = req.video_segments.iter().map(|(_, n)| n.clone()).collect();
        let audio_files: Vec<String> = req.audio_segments.iter().map(|(_, n)| n.clone()).collect();

        Box::pin(async move {
            let Some(ffmpeg) = crate::deps::find_ffmpeg() else {
                return RemuxOutcome::Failed("ffmpeg not found".into());
            };

            let video_list = stage_dir.join("video.txt");
            let v_content: String = video_files
                .iter()
                .map(|name| format!("file '{name}'\n"))
                .collect();
            if let Err(e) = tokio::fs::write(&video_list, v_content).await {
                return RemuxOutcome::Failed(format!("failed writing concat list: {e}"));
            }

            let mut cmd = Command::new(&ffmpeg);
            cmd.args(["-y", "-f", "concat", "-safe", "0", "-i"])
                .arg(&video_list);

            if !audio_files.is_empty() {
                let audio_list = stage_dir.join("audio.txt");
                let a_content: String = audio_files
                    .iter()
                    .map(|name| format!("file '{name}'\n"))
                    .collect();
                if let Err(e) = tokio::fs::write(&audio_list, a_content).await {
                    return RemuxOutcome::Failed(format!("failed writing audio concat list: {e}"));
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
            ])
            .arg(&output_path)
            .stdout(Stdio::null())
            .stderr(Stdio::piped());

            #[cfg(windows)]
            {
                const CREATE_NO_WINDOW: u32 = 0x08000000;
                cmd.creation_flags(CREATE_NO_WINDOW);
            }

            let mut child = match cmd.spawn() {
                Ok(c) => c,
                Err(e) => return RemuxOutcome::Failed(format!("ffmpeg remux spawn failed: {e}")),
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
                Err(ControlSignal::Pause) => RemuxOutcome::Paused,
                Err(ControlSignal::Cancel) => RemuxOutcome::Cancelled,
                Err(ControlSignal::Run) => RemuxOutcome::Failed("Remux interrupted".into()),
                Ok(Ok(status)) if status.success() => RemuxOutcome::Completed {
                    final_path: output_path,
                },
                Ok(Ok(_)) => RemuxOutcome::Failed(if err_txt.is_empty() {
                    "Local remux failed".into()
                } else {
                    format!("Remux failed: {err_txt}")
                }),
                Ok(Err(e)) => RemuxOutcome::Failed(format!("ffmpeg wait error: {e}")),
            }
        })
    }

    fn fallback_proxy_download<'a>(
        &'a self,
        local_master_url: &'a str,
        output_path: &'a Path,
        dur_hint: f64,
        on_progress: Arc<dyn Fn(f64, u64) + Send + Sync>,
        ctrl_rx: &'a mut tokio::sync::watch::Receiver<ControlSignal>,
    ) -> BoxFuture<'a, RemuxOutcome> {
        let local_master_url = local_master_url.to_string();
        let output_path = output_path.to_path_buf();

        Box::pin(async move {
            let Some(ffmpeg) = crate::deps::find_ffmpeg() else {
                return RemuxOutcome::Failed("ffmpeg not found".into());
            };

            let mut cmd = Command::new(&ffmpeg);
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
            ])
            .arg(&output_path)
            .stdout(Stdio::piped())
            .stderr(Stdio::piped());

            #[cfg(windows)]
            {
                const CREATE_NO_WINDOW: u32 = 0x08000000;
                cmd.creation_flags(CREATE_NO_WINDOW);
            }

            let mut child = match cmd.spawn() {
                Ok(c) => c,
                Err(e) => return RemuxOutcome::Failed(format!("ffmpeg spawn failed: {e}")),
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
            let mut last_pct = 0.0f64;
            let mut last_bytes = 0u64;
            loop {
                tokio::select! {
                    _ = wait_for_stop(ctrl_rx) => {
                        let _ = child.kill().await;
                        let _ = child.wait().await;
                        return match *ctrl_rx.borrow() {
                            ControlSignal::Pause => RemuxOutcome::Paused,
                            _ => RemuxOutcome::Cancelled,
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
                                        if (pct - last_pct).abs() >= 1.0 {
                                            last_pct = pct;
                                            on_progress(pct, last_bytes);
                                        }
                                    }
                                } else if let Some(sz_str) = line.strip_prefix("total_size=") {
                                    if let Ok(sz) = sz_str.trim().parse::<u64>() {
                                        last_bytes = sz;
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
                RemuxOutcome::Completed {
                    final_path: output_path,
                }
            } else {
                RemuxOutcome::Failed(if err_txt.is_empty() {
                    "Download failed during remux.".into()
                } else {
                    format!("Remux failed: {err_txt}")
                })
            }
        })
    }
}
