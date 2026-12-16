use std::collections::{HashMap, HashSet};
use std::path::PathBuf;
use std::sync::{Arc, Mutex as StdMutex};
use std::time::Duration;

use serde::{Deserialize, Serialize};
use tauri::{AppHandle, Emitter};
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::process::Command;
use tokio::sync::Mutex;
use uuid::Uuid;

use mirror_core::anime::{AnimeService, ExternalSubtitleTrack};
use mirror_core::db::{AppDb, WatchProgress};
use mirror_core::events::EventSink;
use mirror_core::netmirror::NetMirrorClient;
use mirror_core::resume::{save_progress_and_spawn_up_next, CachedEpisodeSource};

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MpvLaunchRequest {
    pub url: String,
    pub referer: String,
    pub ott: String,
    pub title_id: String,
    pub content_id: String,
    pub season_id: String,
    pub title: String,
    pub ep_label: String,
    pub ep_title: String,
    pub poster: String,
    pub backdrop: String,
    pub start_sec: f64,
    pub hw_accel: bool,
    pub audio_lang: Option<String>,
    pub sub_lang: Option<String>,
    #[serde(default)]
    pub headers: HashMap<String, String>,
    #[serde(default)]
    pub subtitles: Vec<ExternalSubtitleTrack>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MpvStatusEvent {
    pub running: bool,
    pub content_id: String,
    pub title: String,
    pub position_sec: f64,
    pub duration_sec: f64,
    pub paused: bool,
}

struct ActiveMpv {
    child_pid: Option<u32>,
    ipc_path: String,
    stop_tx: tokio::sync::watch::Sender<bool>,
}

pub struct MpvManager {
    active: Mutex<Option<ActiveMpv>>,
}

impl Default for MpvManager {
    fn default() -> Self {
        Self::new()
    }
}

impl MpvManager {
    pub fn new() -> Self {
        Self {
            active: Mutex::new(None),
        }
    }

    pub fn find_binary() -> Option<PathBuf> {
        crate::deps::find_mpv()
    }

    pub fn is_available() -> bool {
        Self::find_binary().is_some()
    }

    pub async fn stop(&self) {
        let mut guard = self.active.lock().await;
        if let Some(prev) = guard.take() {
            let _ = prev.stop_tx.send(true);
            let _ = send_ipc_command(&prev.ipc_path, r#"{"command":["quit"]}"#).await;
            #[cfg(unix)]
            {
                let _ = std::fs::remove_file(&prev.ipc_path);
            }
            let _ = prev.child_pid;
        }
    }

    #[allow(clippy::too_many_arguments)]
    pub async fn launch(
        self: &Arc<Self>,
        app: AppHandle,
        db: Arc<AppDb>,
        client: Arc<NetMirrorClient>,
        anime: Arc<AnimeService>,
        up_next_inflight: Arc<StdMutex<HashSet<String>>>,
        event_sink: Arc<dyn EventSink>,
        req: MpvLaunchRequest,
    ) -> Result<(), String> {
        let bin = Self::find_binary().ok_or_else(|| {
            #[cfg(target_os = "macos")]
            {
                "mpv was not found. Install mpv via Homebrew (`brew install mpv`) or switch to the embedded player in Settings."
                    .to_string()
            }
            #[cfg(not(target_os = "macos"))]
            {
                "mpv was not found on PATH. Install mpv or switch to the embedded player in Settings."
                    .to_string()
            }
        })?;

        self.stop().await;

        let id = Uuid::new_v4().to_string();
        #[cfg(windows)]
        let ipc_path = format!(r"\\.\pipe\netmirror-mpv-{id}");
        // macOS `std::env::temp_dir()` is `/var/folders/.../T/` (~49 bytes), which combined with
        // a full UUID can exceed macOS's 104-byte `sun_path` limit; use a short `/tmp` socket path.
        #[cfg(target_os = "macos")]
        let ipc_path = format!("/tmp/nm-mpv-{}.sock", &id[..12]);
        #[cfg(all(not(windows), not(target_os = "macos")))]
        let ipc_path = std::env::temp_dir()
            .join(format!("netmirror-mpv-{id}.sock"))
            .to_string_lossy()
            .to_string();

        let media_title = if req.ep_label.is_empty() {
            req.title.clone()
        } else {
            format!("{} — {} {}", req.title, req.ep_label, req.ep_title)
        };

        let mut cmd = Command::new(bin);
        cmd.arg(format!("--input-ipc-server={ipc_path}"))
            .arg("--force-window=yes")
            .arg("--demuxer-lavf-o=allowed_extensions=ALL")
            .arg("--cache=yes")
            .arg("--demuxer-max-bytes=150MiB")
            .arg("--demuxer-readahead-secs=30")
            .arg("--vd-lavc-fast")
            .arg(format!("--referrer={}", req.referer))
            .arg(format!("--force-media-title={media_title}"))
            .arg("--save-position-on-quit=no");

        if req.hw_accel {
            cmd.arg("--hwdec=auto-safe");
        }
        if req.start_sec >= 5.0 {
            cmd.arg(format!("--start={:.0}", req.start_sec));
        }
        if let Some(alang) = req.audio_lang.as_deref().filter(|s| !s.is_empty()) {
            cmd.arg(format!("--alang={alang}"));
        }
        if let Some(slang) = req.sub_lang.as_deref().filter(|s| !s.is_empty()) {
            if slang.eq_ignore_ascii_case("off") {
                cmd.arg("--sid=no");
            } else {
                cmd.arg(format!("--slang={slang}"));
            }
        }
        if !req.headers.is_empty() {
            let fields: Vec<String> = req
                .headers
                .iter()
                .filter(|(k, v)| {
                    !k.eq_ignore_ascii_case("referer")
                        && !k.contains(['\r', '\n', ','])
                        && !v.contains(['\r', '\n', ','])
                })
                .map(|(k, v)| format!("{k}: {v}"))
                .collect();
            if !fields.is_empty() {
                cmd.arg(format!("--http-header-fields={}", fields.join(",")));
            }
        }
        for sub in &req.subtitles {
            let sub_target = if !sub.url.trim().is_empty() {
                sub.url.trim()
            } else {
                sub.direct_url.trim()
            };
            if !sub_target.is_empty() {
                cmd.arg(format!("--sub-file={sub_target}"));
            }
        }
        cmd.arg(&req.url);

        #[cfg(windows)]
        {
            const CREATE_NO_WINDOW: u32 = 0x08000000;
            cmd.creation_flags(CREATE_NO_WINDOW);
        }

        let mut child = cmd
            .spawn()
            .map_err(|e| format!("failed to launch mpv: {e}"))?;
        let pid = child.id();

        let (stop_tx, mut stop_rx) = tokio::sync::watch::channel(false);
        {
            let mut guard = self.active.lock().await;
            *guard = Some(ActiveMpv {
                child_pid: pid,
                ipc_path: ipc_path.clone(),
                stop_tx,
            });
        }

        let ipc_clone = ipc_path.clone();
        let req_clone = req.clone();
        tokio::spawn(async move {
            let mut last_pos = req_clone.start_sec;
            let mut last_dur = 0.0f64;
            let mut last_saved_pos = req_clone.start_sec;
            let mut was_paused = false;

            let persist_mpv = |pos: f64, dur: f64| {
                if pos < 2.0 {
                    return;
                }
                let wp = WatchProgress {
                    ott: req_clone.ott.clone(),
                    content_id: req_clone.content_id.clone(),
                    title_id: req_clone.title_id.clone(),
                    season_id: req_clone.season_id.clone(),
                    title: req_clone.title.clone(),
                    ep_label: req_clone.ep_label.clone(),
                    ep_title: req_clone.ep_title.clone(),
                    poster: req_clone.poster.clone(),
                    backdrop: req_clone.backdrop.clone(),
                    position_sec: pos,
                    duration_sec: dur,
                    position_ms: (pos * 1000.0).round() as i64,
                    duration_ms: (dur * 1000.0).round() as i64,
                    completed: false,
                    updated_at: 0,
                    ..Default::default()
                };
                let source = Arc::new(CachedEpisodeSource::with_anime(
                    Arc::clone(&client),
                    Arc::clone(&db),
                    Arc::clone(&anime),
                ));
                let _ = save_progress_and_spawn_up_next(
                    Arc::clone(&db),
                    source,
                    Arc::clone(&up_next_inflight),
                    Some(Arc::clone(&event_sink)),
                    &wp,
                );
            };

            loop {
                if *stop_rx.borrow() {
                    break;
                }
                match child.try_wait() {
                    Ok(Some(_)) => break,
                    Ok(None) => {}
                    Err(_) => break,
                }

                if let Some((pos, dur, paused)) = query_mpv_state(&ipc_clone).await {
                    last_pos = pos;
                    if dur > 0.0 {
                        last_dur = dur;
                    }
                    let moved_enough = !paused && (pos - last_saved_pos).abs() >= 3.0;
                    let just_paused = paused && !was_paused && (pos - last_saved_pos).abs() >= 1.0;
                    if moved_enough || just_paused {
                        persist_mpv(last_pos, last_dur);
                        last_saved_pos = last_pos;
                    }
                    was_paused = paused;
                    let _ = app.emit(
                        "mpv-status",
                        MpvStatusEvent {
                            running: true,
                            content_id: req_clone.content_id.clone(),
                            title: req_clone.title.clone(),
                            position_sec: last_pos,
                            duration_sec: last_dur,
                            paused,
                        },
                    );
                }

                tokio::select! {
                    _ = tokio::time::sleep(Duration::from_secs(2)) => {}
                    _ = stop_rx.changed() => break,
                }
            }

            if (last_pos - last_saved_pos).abs() >= 1.0 {
                persist_mpv(last_pos, last_dur);
            }

            let _ = app.emit(
                "mpv-status",
                MpvStatusEvent {
                    running: false,
                    content_id: req_clone.content_id,
                    title: req_clone.title,
                    position_sec: last_pos,
                    duration_sec: last_dur,
                    paused: false,
                },
            );
            #[cfg(unix)]
            {
                let _ = std::fs::remove_file(&ipc_clone);
            }
        });

        Ok(())
    }
}

async fn query_mpv_state(ipc_path: &str) -> Option<(f64, f64, bool)> {
    let pos_resp = send_ipc_command(ipc_path, r#"{"command":["get_property","time-pos"]}"#).await?;
    let dur_resp = send_ipc_command(ipc_path, r#"{"command":["get_property","duration"]}"#).await?;
    let pause_resp = send_ipc_command(ipc_path, r#"{"command":["get_property","pause"]}"#).await?;

    let pos = serde_json::from_str::<serde_json::Value>(&pos_resp)
        .ok()?
        .get("data")?
        .as_f64()?;
    let dur = serde_json::from_str::<serde_json::Value>(&dur_resp)
        .ok()
        .and_then(|v| v.get("data")?.as_f64())
        .unwrap_or(0.0);
    let paused = serde_json::from_str::<serde_json::Value>(&pause_resp)
        .ok()
        .and_then(|v| v.get("data")?.as_bool())
        .unwrap_or(false);
    Some((pos, dur, paused))
}

#[cfg(unix)]
async fn send_ipc_command(ipc_path: &str, json_line: &str) -> Option<String> {
    let stream = tokio::net::UnixStream::connect(ipc_path).await.ok()?;
    let (reader, mut writer) = stream.into_split();
    writer
        .write_all(format!("{json_line}\n").as_bytes())
        .await
        .ok()?;
    let mut lines = BufReader::new(reader).lines();
    tokio::time::timeout(Duration::from_millis(400), lines.next_line())
        .await
        .ok()?
        .ok()?
}

#[cfg(windows)]
async fn send_ipc_command(ipc_path: &str, json_line: &str) -> Option<String> {
    use tokio::net::windows::named_pipe::ClientOptions;

    let mut client = None;
    for attempt in 0..3 {
        match ClientOptions::new().open(ipc_path) {
            Ok(c) => {
                client = Some(c);
                break;
            }
            Err(e) if e.raw_os_error() == Some(231) && attempt < 2 => {
                // ERROR_PIPE_BUSY: brief pause while mpv recycles pipe instance
                tokio::time::sleep(Duration::from_millis(25)).await;
            }
            Err(_) => return None,
        }
    }
    let mut client = client?;
    client
        .write_all(format!("{json_line}\n").as_bytes())
        .await
        .ok()?;
    let _ = client.flush().await;
    let mut reader = BufReader::new(client);
    let mut line = String::new();
    tokio::time::timeout(Duration::from_millis(400), reader.read_line(&mut line))
        .await
        .ok()?
        .ok()?;
    Some(line)
}
