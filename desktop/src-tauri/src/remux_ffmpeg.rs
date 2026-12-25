use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::Arc;

use mirror_core::db::{DownloadedAudioTrack, DownloadedSubtitleTrack};
use mirror_core::downloader::{
    sidecar_subs_dir_for, wait_for_stop, BoxFuture, ControlSignal, RemuxAudioTrack, RemuxOutcome,
    RemuxRequest, RemuxSubtitleTrack, Remuxer,
};
use mirror_core::tracks::to_iso639_2;
use tokio::io::{AsyncBufReadExt, BufReader};
use tokio::process::Command;

#[derive(Debug, Default, Clone, Copy)]
pub struct FfmpegRemuxer;

async fn spawn_and_wait_ffmpeg(
    mut cmd: Command,
    ctrl_rx: &mut tokio::sync::watch::Receiver<ControlSignal>,
) -> Result<(), (Option<ControlSignal>, String)> {
    #[cfg(windows)]
    {
        const CREATE_NO_WINDOW: u32 = 0x08000000;
        cmd.creation_flags(CREATE_NO_WINDOW);
    }

    let mut child = cmd
        .stdout(Stdio::null())
        .stderr(Stdio::piped())
        .spawn()
        .map_err(|e| (None, format!("ffmpeg remux spawn failed: {e}")))?;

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
            let _ = child.wait().await;
            Err(*ctrl_rx.borrow())
        }
    };

    let err_txt = stderr_task.await.unwrap_or_default();
    match wait_res {
        Err(sig) => Err((Some(sig), "Remux interrupted".into())),
        Ok(Ok(status)) if status.success() => Ok(()),
        Ok(Ok(_)) => Err((
            None,
            if err_txt.is_empty() {
                "Local remux failed".into()
            } else {
                format!("Remux failed: {err_txt}")
            },
        )),
        Ok(Err(e)) => Err((None, format!("ffmpeg wait error: {e}"))),
    }
}

fn build_ffmpeg_remux_command(
    ffmpeg: &Path,
    video_list: &Path,
    audio_lists: &[(PathBuf, &RemuxAudioTrack)],
    subtitle_files: &[(PathBuf, &RemuxSubtitleTrack)],
    output_path: &Path,
) -> Command {
    let mut cmd = Command::new(ffmpeg);
    cmd.args(["-y", "-f", "concat", "-safe", "0", "-i"])
        .arg(video_list);

    for (audio_list, _) in audio_lists {
        cmd.args(["-f", "concat", "-safe", "0", "-i"])
            .arg(audio_list);
    }

    for (sub_path, _) in subtitle_files {
        cmd.args(["-i"]).arg(sub_path);
    }

    // Map video
    cmd.args(["-map", "0:v:0"]);

    // Map all separate audio tracks (or embedded audio in video TS when none)
    if !audio_lists.is_empty() {
        for i in 0..audio_lists.len() {
            cmd.args(["-map", &format!("{}:a:0", i + 1)]);
        }
    } else {
        cmd.args(["-map", "0:a?"]);
    }

    // Map all subtitle tracks (if included in this pass)
    let sub_input_base = 1 + audio_lists.len();
    for j in 0..subtitle_files.len() {
        cmd.args(["-map", &format!("{}:0", sub_input_base + j)]);
    }

    // Stream metadata & dispositions
    let any_default_audio = audio_lists.iter().any(|(_, t)| t.is_default);
    for (i, (_, track)) in audio_lists.iter().enumerate() {
        let lang = to_iso639_2(Some(&track.lang));
        let title = if track.name.trim().is_empty() {
            lang.as_str()
        } else {
            track.name.trim()
        };
        let is_default = if any_default_audio {
            track.is_default
        } else {
            i == 0
        };
        cmd.args([
            format!("-metadata:s:a:{i}"),
            format!("language={lang}"),
            format!("-metadata:s:a:{i}"),
            format!("title={title}"),
            format!("-metadata:s:a:{i}"),
            format!("handler_name={title}"),
            format!("-disposition:a:{i}"),
            (if is_default { "default" } else { "0" }).to_string(),
        ]);
    }

    let default_sub_idx = subtitle_files.iter().position(|(_, s)| s.is_default);
    for (j, (_, sub)) in subtitle_files.iter().enumerate() {
        let lang = to_iso639_2(Some(&sub.lang));
        let title = if sub.name.trim().is_empty() {
            lang.as_str()
        } else {
            sub.name.trim()
        };
        let is_default = default_sub_idx == Some(j);
        let disp = match (is_default, sub.forced) {
            (true, true) => "default+forced",
            (false, true) => "forced",
            (true, false) => "default",
            (false, false) => "0",
        };
        cmd.args([
            format!("-metadata:s:s:{j}"),
            format!("language={lang}"),
            format!("-metadata:s:s:{j}"),
            format!("title={title}"),
            format!("-metadata:s:s:{j}"),
            format!("handler_name={title}"),
            format!("-disposition:s:{j}"),
            disp.to_string(),
        ]);
    }

    cmd.args(["-c:v", "copy", "-c:a", "copy", "-bsf:a", "aac_adtstoasc"]);
    if !subtitle_files.is_empty() {
        cmd.args(["-c:s", "mov_text"]);
    }
    cmd.args(["-movflags", "+faststart", "-loglevel", "error"])
        .arg(output_path);
    cmd
}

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
        let download_id = req.download_id.to_string();
        let stage_dir = req.stage_dir.to_path_buf();
        let output_path = req.output_path.to_path_buf();
        let video_files: Vec<String> = req.video_segments.iter().map(|(_, n)| n.clone()).collect();
        let audio_tracks: Vec<RemuxAudioTrack> = req.audio_tracks.to_vec();
        let subtitle_tracks: Vec<RemuxSubtitleTrack> = req.subtitle_tracks.to_vec();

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

            let mut audio_lists: Vec<(PathBuf, &RemuxAudioTrack)> = Vec::new();
            for (idx, track) in audio_tracks.iter().enumerate() {
                if track.segments.is_empty() {
                    continue;
                }
                let audio_list = stage_dir.join(format!("audio_{idx}.txt"));
                let a_content: String = track
                    .segments
                    .iter()
                    .map(|(_, name)| format!("file '{name}'\n"))
                    .collect();
                if let Err(e) = tokio::fs::write(&audio_list, a_content).await {
                    return RemuxOutcome::Failed(format!(
                        "failed writing audio concat list #{idx}: {e}"
                    ));
                }
                audio_lists.push((audio_list, track));
            }

            let mut stage_subs: Vec<(PathBuf, &RemuxSubtitleTrack)> = Vec::new();
            for sub in &subtitle_tracks {
                let p = stage_dir.join(&sub.filename);
                if tokio::fs::metadata(&p)
                    .await
                    .is_ok_and(|m| m.is_file() && m.len() > 0)
                {
                    stage_subs.push((p, sub));
                }
            }

            // First try muxing video + all audio + all mov_text subtitles into MP4.
            // If ffmpeg rejects a subtitle stream, retry with video + all audio only
            // while still preserving sidecar WebVTT files for the embedded player.
            // Written beside the segments and moved into place at the end, so an interrupted
            // run never replaces a finished file.
            let staged_output = stage_dir.join("output.mp4");
            let remux_res = {
                let cmd = build_ffmpeg_remux_command(
                    &ffmpeg,
                    &video_list,
                    &audio_lists,
                    &stage_subs,
                    &staged_output,
                );
                let first = spawn_and_wait_ffmpeg(cmd, ctrl_rx).await;
                match first {
                    Ok(()) => Ok(()),
                    Err((Some(sig), msg)) => Err((Some(sig), msg)),
                    Err((None, err)) if !stage_subs.is_empty() => {
                        tracing::warn!(
                            "ffmpeg subtitle mux failed ({err}); retrying MP4 remux with all audio tracks and sidecar VTT subtitles"
                        );
                        let retry_cmd = build_ffmpeg_remux_command(
                            &ffmpeg,
                            &video_list,
                            &audio_lists,
                            &[],
                            &staged_output,
                        );
                        spawn_and_wait_ffmpeg(retry_cmd, ctrl_rx).await
                    }
                    Err(other) => Err(other),
                }
            };

            if let Err((sig, err_msg)) = remux_res {
                return match sig {
                    Some(ControlSignal::Pause) => RemuxOutcome::Paused,
                    Some(ControlSignal::Cancel) => RemuxOutcome::Cancelled,
                    _ => RemuxOutcome::Failed(err_msg),
                };
            }

            if let Err(e) = tokio::fs::rename(&staged_output, &output_path).await {
                return RemuxOutcome::Failed(format!("couldn't save the finished file: {e}"));
            }

            // Persist WebVTT sidecars in `.mirror-subs/<download_id>/` so embedded WebView
            // playback can render all subtitle tracks consistently across Windows/macOS/Linux.
            let mut persisted_subs: Vec<DownloadedSubtitleTrack> =
                Vec::with_capacity(stage_subs.len());
            if !stage_subs.is_empty() {
                let subs_dir =
                    sidecar_subs_dir_for(&output_path.to_string_lossy(), &download_id);
                if let Err(e) = tokio::fs::create_dir_all(&subs_dir).await {
                    tracing::warn!("Failed creating sidecar subtitle dir: {e}");
                } else {
                    for (src_path, sub) in &stage_subs {
                        let dst_path = subs_dir.join(&sub.filename);
                        let moved = if tokio::fs::rename(src_path, &dst_path).await.is_ok() {
                            true
                        } else {
                            tokio::fs::copy(src_path, &dst_path).await.is_ok()
                        };
                        if moved {
                            persisted_subs.push(DownloadedSubtitleTrack {
                                id: sub.id.clone(),
                                lang: sub.lang.clone(),
                                name: sub.name.clone(),
                                is_default: sub.is_default,
                                forced: sub.forced,
                                file_path: sub.filename.clone(),
                            });
                        } else {
                            tracing::warn!(
                                "Failed saving sidecar subtitle '{}' for download {}",
                                sub.filename,
                                download_id
                            );
                        }
                    }
                }
            }

            let any_default_audio = audio_lists.iter().any(|(_, t)| t.is_default);
            let persisted_audio: Vec<DownloadedAudioTrack> = audio_lists
                .iter()
                .enumerate()
                .map(|(idx, (_, track))| DownloadedAudioTrack {
                    id: track.id.clone(),
                    lang: track.lang.clone(),
                    name: track.name.clone(),
                    is_default: if any_default_audio {
                        track.is_default
                    } else {
                        idx == 0
                    },
                    file_path: String::new(),
                    stream_index: idx,
                })
                .collect();

            RemuxOutcome::Completed {
                final_path: output_path,
                audio_tracks: persisted_audio,
                subtitle_tracks: persisted_subs,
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

            async fn run_fallback_pass(
                ffmpeg: &Path,
                local_master_url: &str,
                output_path: &Path,
                dur_hint: f64,
                include_subtitles: bool,
                on_progress: &Arc<dyn Fn(f64, u64) + Send + Sync>,
                ctrl_rx: &mut tokio::sync::watch::Receiver<ControlSignal>,
            ) -> Result<(), (Option<ControlSignal>, String)> {
                let mut cmd = Command::new(ffmpeg);
                cmd.args(["-y", "-i", local_master_url, "-map", "0:v:0", "-map", "0:a?"]);
                if include_subtitles {
                    cmd.args(["-map", "0:s?"]);
                }
                cmd.args(["-c:v", "copy", "-c:a", "copy"]);
                if include_subtitles {
                    cmd.args(["-c:s", "mov_text"]);
                }
                cmd.args([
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
                .arg(output_path)
                .stdout(Stdio::piped())
                .stderr(Stdio::piped());

                #[cfg(windows)]
                {
                    const CREATE_NO_WINDOW: u32 = 0x08000000;
                    cmd.creation_flags(CREATE_NO_WINDOW);
                }

                let mut child = cmd
                    .spawn()
                    .map_err(|e| (None, format!("ffmpeg spawn failed: {e}")))?;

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
                            return Err((Some(*ctrl_rx.borrow()), "Download interrupted".into()));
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
                    Ok(())
                } else {
                    Err((
                        None,
                        if err_txt.is_empty() {
                            "Download failed during remux.".into()
                        } else {
                            format!("Remux failed: {err_txt}")
                        },
                    ))
                }
            }

            // First try video + all audio + mov_text subtitles. If a subtitle stream causes ffmpeg
            // to fail, retry with video + all audio so the download still succeeds.
            let res = match run_fallback_pass(
                &ffmpeg,
                &local_master_url,
                &output_path,
                dur_hint,
                true,
                &on_progress,
                ctrl_rx,
            )
            .await
            {
                Ok(()) => Ok(()),
                Err((Some(sig), msg)) => Err((Some(sig), msg)),
                Err((None, err)) => {
                    tracing::warn!(
                        "ffmpeg fallback proxy download with subtitles failed ({err}); retrying with video + all audio tracks"
                    );
                    run_fallback_pass(
                        &ffmpeg,
                        &local_master_url,
                        &output_path,
                        dur_hint,
                        false,
                        &on_progress,
                        ctrl_rx,
                    )
                    .await
                }
            };

            match res {
                Ok(()) => RemuxOutcome::Completed {
                    final_path: output_path,
                    audio_tracks: Vec::new(),
                    subtitle_tracks: Vec::new(),
                },
                Err((Some(ControlSignal::Pause), _)) => RemuxOutcome::Paused,
                Err((Some(ControlSignal::Cancel), _)) => RemuxOutcome::Cancelled,
                Err((_, msg)) => RemuxOutcome::Failed(msg),
            }
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn test_ffmpeg_remuxer_muxes_multiple_audio_and_subtitles_and_writes_sidecars() {
        let Some(ffmpeg) = crate::deps::find_ffmpeg() else {
            return;
        };

        let tmp = std::env::temp_dir().join(format!(
            "mirror-ffmpeg-remux-test-{}",
            uuid::Uuid::new_v4()
        ));
        let stage = tmp.join("stage");
        std::fs::create_dir_all(&stage).unwrap();

        let mk_ts = |args: &[&str], out: &Path| {
            let status = std::process::Command::new(&ffmpeg)
                .args(args)
                .arg(out)
                .status()
                .expect("spawn ffmpeg");
            assert!(status.success(), "ffmpeg synthetic input generation failed");
        };

        mk_ts(
            &[
                "-y", "-f", "lavfi", "-i", "color=c=black:s=320x180:d=1", "-c:v", "libx264", "-f",
                "mpegts", "-loglevel", "error",
            ],
            &stage.join("v_00000.ts"),
        );
        mk_ts(
            &[
                "-y", "-f", "lavfi", "-i", "sine=frequency=440:duration=1", "-c:a", "aac", "-f",
                "mpegts", "-loglevel", "error",
            ],
            &stage.join("a_hin_00000.ts"),
        );
        mk_ts(
            &[
                "-y", "-f", "lavfi", "-i", "sine=frequency=880:duration=1", "-c:a", "aac", "-f",
                "mpegts", "-loglevel", "error",
            ],
            &stage.join("a_eng_00000.ts"),
        );
        std::fs::write(
            stage.join("sub_en.vtt"),
            "WEBVTT\n\n00:00:00.000 --> 00:00:00.900\nHello\n",
        )
        .unwrap();
        std::fs::write(
            stage.join("sub_hi.vtt"),
            "WEBVTT\n\n00:00:00.000 --> 00:00:00.900\nNamaste\n",
        )
        .unwrap();

        let out_mp4 = tmp.join("Movie [dl1].mp4");
        let (_tx, mut rx) = tokio::sync::watch::channel(ControlSignal::Run);
        let outcome = FfmpegRemuxer
            .remux(
                RemuxRequest {
                    download_id: "dl1",
                    stage_dir: &stage,
                    video_segments: &[(1.0, "v_00000.ts".into())],
                    audio_tracks: &[
                        RemuxAudioTrack {
                            id: "audio_hin".into(),
                            lang: "hin".into(),
                            name: "Hindi".into(),
                            is_default: true,
                            segments: vec![(1.0, "a_hin_00000.ts".into())],
                        },
                        RemuxAudioTrack {
                            id: "audio_eng".into(),
                            lang: "eng".into(),
                            name: "English".into(),
                            is_default: false,
                            segments: vec![(1.0, "a_eng_00000.ts".into())],
                        },
                    ],
                    subtitle_tracks: &[
                        RemuxSubtitleTrack {
                            id: "sub_en".into(),
                            lang: "en".into(),
                            name: "English".into(),
                            is_default: true,
                            forced: false,
                            filename: "sub_en.vtt".into(),
                        },
                        RemuxSubtitleTrack {
                            id: "sub_hi".into(),
                            lang: "hi".into(),
                            name: "Hindi".into(),
                            is_default: false,
                            forced: false,
                            filename: "sub_hi.vtt".into(),
                        },
                    ],
                    output_path: &out_mp4,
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
                assert_eq!(final_path, out_mp4);
                assert!(final_path.is_file());
                assert_eq!(audio_tracks.len(), 2);
                assert_eq!(audio_tracks[0].name, "Hindi");
                assert!(audio_tracks[0].is_default);
                assert_eq!(audio_tracks[0].stream_index, 0);
                assert_eq!(audio_tracks[1].name, "English");
                assert_eq!(audio_tracks[1].stream_index, 1);

                assert_eq!(subtitle_tracks.len(), 2);
                let subs_dir = sidecar_subs_dir_for(&final_path.to_string_lossy(), "dl1");
                assert!(subs_dir.join("sub_en.vtt").is_file());
                assert!(subs_dir.join("sub_hi.vtt").is_file());
            }
            RemuxOutcome::Failed(err) => panic!("expected Completed, got Failed: {err}"),
            _ => panic!("expected Completed"),
        }

        let _ = std::fs::remove_dir_all(&tmp);
    }
}
