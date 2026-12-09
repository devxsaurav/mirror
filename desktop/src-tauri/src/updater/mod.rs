use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::time::{Duration, Instant};

use futures_util::StreamExt;
use tauri::{AppHandle, Emitter};
use tokio::io::AsyncWriteExt;

pub use mirror_core::updater::{
    build_update_http_client, check_for_updates_for, is_newer_version, sanitize_update_filename,
    InstalledUpdate, LinuxInstallKind, UpdateDownloadProgress, UpdateInfo,
};

#[derive(Debug, Default)]
pub struct PendingUpdateState {
    pub inner: Mutex<Option<PendingInstall>>,
}

#[derive(Debug, Clone)]
#[allow(dead_code)]
pub struct PendingInstall {
    pub version: String,
    pub mode: String, // "installed" | "staged_windows" | "manual"
    pub launch_path: PathBuf,
    pub installer_path: Option<PathBuf>,
    pub apply_on_exit: bool,
}

#[cfg(target_os = "linux")]
fn dir_is_writable(dir: &Path) -> bool {
    let probe = dir.join(format!(".mirror-write-probe-{}", std::process::id()));
    match std::fs::OpenOptions::new()
        .write(true)
        .create_new(true)
        .open(&probe)
    {
        Ok(_) => {
            let _ = std::fs::remove_file(&probe);
            true
        }
        Err(_) => false,
    }
}

#[cfg(target_os = "linux")]
fn detect_linux_install_kind() -> (LinuxInstallKind, Option<PathBuf>) {
    if let Ok(appimage) = std::env::var("APPIMAGE") {
        let p = PathBuf::from(appimage);
        if let Some(parent) = p.parent() {
            if dir_is_writable(parent) {
                return (LinuxInstallKind::AppImage, Some(p));
            }
        }
    }
    if let Ok(exe) = std::env::current_exe() {
        let canonical = exe.canonicalize().unwrap_or(exe);
        if let Some(parent) = canonical.parent() {
            if dir_is_writable(parent) {
                return (LinuxInstallKind::WritableBinary, Some(canonical));
            }
        }
        return (LinuxInstallKind::SystemPackage, Some(canonical));
    }
    (LinuxInstallKind::SystemPackage, None)
}

#[cfg(not(target_os = "linux"))]
fn detect_linux_install_kind() -> (LinuxInstallKind, Option<PathBuf>) {
    (
        LinuxInstallKind::SystemPackage,
        std::env::current_exe().ok(),
    )
}

pub async fn check_for_updates(current_version: &str) -> Result<UpdateInfo, String> {
    let (linux_kind, _) = detect_linux_install_kind();
    check_for_updates_for(
        current_version,
        std::env::consts::OS,
        std::env::consts::ARCH,
        linux_kind,
    )
    .await
}

#[cfg(target_os = "linux")]
fn verify_elf_binary(path: &Path) -> Result<(), String> {
    use std::io::Read;
    let mut f = std::fs::File::open(path)
        .map_err(|e| format!("Failed to inspect extracted binary: {e}"))?;
    let mut magic = [0u8; 4];
    f.read_exact(&mut magic)
        .map_err(|e| format!("Extracted binary is truncated: {e}"))?;
    if &magic != b"\x7fELF" {
        return Err("Downloaded update binary is not a valid Linux ELF executable".to_string());
    }
    Ok(())
}

#[cfg(target_os = "linux")]
fn find_binary_recursive(root: &Path) -> Option<PathBuf> {
    let entries = std::fs::read_dir(root).ok()?;
    let mut fallback: Option<PathBuf> = None;
    for entry in entries.flatten() {
        let path = entry.path();
        if path.is_dir() {
            if let Some(found) = find_binary_recursive(&path) {
                return Some(found);
            }
        } else if path.is_file() {
            let name = path
                .file_name()
                .and_then(|s| s.to_str())
                .unwrap_or_default();
            if name == "net-mirror-rust" || name == "mirror" {
                if verify_elf_binary(&path).is_ok() {
                    return Some(path);
                }
            } else if fallback.is_none() && verify_elf_binary(&path).is_ok() {
                fallback = Some(path);
            }
        }
    }
    fallback
}

#[cfg(target_os = "linux")]
fn extract_linux_binary(asset_path: &Path, work_dir: &Path) -> Result<PathBuf, String> {
    let lower = asset_path
        .file_name()
        .and_then(|s| s.to_str())
        .unwrap_or_default()
        .to_ascii_lowercase();

    std::fs::create_dir_all(work_dir)
        .map_err(|e| format!("Failed to create temporary extraction directory: {e}"))?;

    if lower.ends_with(".tar.gz") || lower.ends_with(".tgz") {
        let status = std::process::Command::new("tar")
            .arg("-xzf")
            .arg(asset_path)
            .arg("-C")
            .arg(work_dir)
            .status()
            .map_err(|e| format!("Failed to run tar: {e}"))?;
        if !status.success() {
            return Err("Failed to extract Linux release tarball".to_string());
        }
        return find_binary_recursive(work_dir)
            .ok_or_else(|| "Mirror executable not found inside release archive".to_string());
    }

    if lower.ends_with(".appimage") {
        use std::os::unix::fs::PermissionsExt;
        let _ = std::fs::set_permissions(asset_path, std::fs::Permissions::from_mode(0o755));
        let output = std::process::Command::new(asset_path)
            .arg("--appimage-extract")
            .current_dir(work_dir)
            .output()
            .map_err(|e| format!("Failed to unpack AppImage: {e}"))?;
        if !output.status.success() {
            let stderr = String::from_utf8_lossy(&output.stderr);
            return Err(format!("AppImage extraction failed: {}", stderr.trim()));
        }
        let candidate = work_dir.join("squashfs-root/usr/bin/net-mirror-rust");
        if candidate.is_file() && verify_elf_binary(&candidate).is_ok() {
            return Ok(candidate);
        }
        return find_binary_recursive(&work_dir.join("squashfs-root"))
            .ok_or_else(|| "Mirror executable not found inside AppImage".to_string());
    }

    if lower.ends_with(".deb") {
        let data_out = work_dir.join("data");
        std::fs::create_dir_all(&data_out).ok();
        let used_dpkg = std::process::Command::new("dpkg-deb")
            .arg("-x")
            .arg(asset_path)
            .arg(&data_out)
            .status()
            .map(|s| s.success())
            .unwrap_or(false);

        if !used_dpkg {
            let extracted = std::process::Command::new("bsdtar")
                .arg("-xf")
                .arg(asset_path)
                .arg("-C")
                .arg(work_dir)
                .status()
                .map(|s| s.success())
                .unwrap_or(false)
                || std::process::Command::new("ar")
                    .arg("x")
                    .arg(asset_path)
                    .current_dir(work_dir)
                    .status()
                    .map(|s| s.success())
                    .unwrap_or(false);
            if !extracted {
                return Err(
                    "Unable to unpack .deb archive (dpkg-deb/bsdtar/ar unavailable)".to_string(),
                );
            }
            let data_tar = std::fs::read_dir(work_dir)
                .ok()
                .and_then(|rd| {
                    rd.flatten().map(|e| e.path()).find(|p| {
                        p.file_name()
                            .and_then(|s| s.to_str())
                            .map(|n| n.starts_with("data.tar"))
                            .unwrap_or(false)
                    })
                })
                .ok_or_else(|| "data.tar not found inside .deb package".to_string())?;
            let status = std::process::Command::new("tar")
                .arg("-xf")
                .arg(&data_tar)
                .arg("-C")
                .arg(&data_out)
                .status()
                .map_err(|e| format!("Failed to extract .deb payload: {e}"))?;
            if !status.success() {
                return Err("Failed to unpack .deb payload".to_string());
            }
        }
        let candidate = data_out.join("usr/bin/net-mirror-rust");
        if candidate.is_file() && verify_elf_binary(&candidate).is_ok() {
            return Ok(candidate);
        }
        return find_binary_recursive(&data_out)
            .ok_or_else(|| "Mirror executable not found inside .deb package".to_string());
    }

    Err("Unsupported Linux update package format".to_string())
}

#[cfg(target_os = "linux")]
fn atomic_replace_executable(new_binary: &Path, target_path: &Path) -> Result<(), String> {
    use std::os::unix::fs::PermissionsExt;

    verify_elf_binary(new_binary)?;
    let parent = target_path
        .parent()
        .ok_or_else(|| "Target executable has no parent directory".to_string())?;
    let staged = parent.join(format!(".mirror-update-{}.tmp", std::process::id()));

    std::fs::copy(new_binary, &staged)
        .map_err(|e| format!("Failed to stage updated binary: {e}"))?;
    std::fs::set_permissions(&staged, std::fs::Permissions::from_mode(0o755))
        .map_err(|e| format!("Failed to mark updated binary executable: {e}"))?;

    if let Ok(file) = std::fs::File::open(&staged) {
        let _ = file.sync_all();
    }

    if let Err(e) = std::fs::rename(&staged, target_path) {
        let _ = std::fs::remove_file(&staged);
        return Err(format!(
            "Failed to replace running binary at {}: {e}",
            target_path.display()
        ));
    }
    Ok(())
}

pub async fn download_and_install_update(
    app: &AppHandle,
    pending_state: &PendingUpdateState,
    current_version: &str,
    latest_version: &str,
    download_url: &str,
    file_name: &str,
    staging_dir: PathBuf,
) -> Result<InstalledUpdate, String> {
    if !download_url.starts_with("https://") {
        return Err("Refusing non-HTTPS update URL".to_string());
    }
    let safe_name = sanitize_update_filename(file_name)?;
    tokio::fs::create_dir_all(&staging_dir)
        .await
        .map_err(|e| format!("Failed to create updates directory: {e}"))?;

    let final_asset_path = staging_dir.join(&safe_name);
    let part_path = staging_dir.join(format!("{safe_name}.part"));

    let client = build_update_http_client(current_version)?;
    let resp = client
        .get(download_url)
        .send()
        .await
        .map_err(|e| format!("Update download request failed: {e}"))?;

    if !resp.status().is_success() {
        return Err(format!(
            "Update download failed with HTTP {}",
            resp.status().as_u16()
        ));
    }

    let total_bytes = resp.content_length();
    let mut file = tokio::fs::File::create(&part_path)
        .await
        .map_err(|e| format!("Failed to create temporary update file: {e}"))?;

    let mut downloaded: u64 = 0;
    let mut last_emit = Instant::now();
    let mut stream = resp.bytes_stream();

    let _ = app.emit(
        "update-download-progress",
        UpdateDownloadProgress {
            stage: "downloading".to_string(),
            file_name: safe_name.clone(),
            downloaded_bytes: 0,
            total_bytes,
            progress: 0.0,
        },
    );

    while let Some(chunk_res) = stream.next().await {
        let chunk = match chunk_res {
            Ok(c) => c,
            Err(e) => {
                let _ = tokio::fs::remove_file(&part_path).await;
                return Err(format!("Download interrupted: {e}"));
            }
        };
        if let Err(e) = file.write_all(&chunk).await {
            let _ = tokio::fs::remove_file(&part_path).await;
            return Err(format!("Failed writing update file: {e}"));
        }
        downloaded += chunk.len() as u64;

        if last_emit.elapsed() >= Duration::from_millis(100) {
            last_emit = Instant::now();
            let pct = total_bytes
                .filter(|&t| t > 0)
                .map(|t| ((downloaded as f64 / t as f64) * 100.0).min(100.0))
                .unwrap_or(0.0);
            let _ = app.emit(
                "update-download-progress",
                UpdateDownloadProgress {
                    stage: "downloading".to_string(),
                    file_name: safe_name.clone(),
                    downloaded_bytes: downloaded,
                    total_bytes,
                    progress: pct,
                },
            );
        }
    }

    file.flush()
        .await
        .map_err(|e| format!("Failed to flush update file: {e}"))?;
    drop(file);

    tokio::fs::rename(&part_path, &final_asset_path)
        .await
        .map_err(|e| format!("Failed to finalize downloaded update: {e}"))?;

    let _ = app.emit(
        "update-download-progress",
        UpdateDownloadProgress {
            stage: "installing".to_string(),
            file_name: safe_name.clone(),
            downloaded_bytes: downloaded,
            total_bytes: total_bytes.or(Some(downloaded)),
            progress: 100.0,
        },
    );

    let clean_ver = latest_version
        .trim()
        .trim_start_matches(['v', 'V'])
        .to_string();

    #[cfg(target_os = "linux")]
    {
        let (linux_kind, target_opt) = detect_linux_install_kind();
        let asset_for_install = final_asset_path.clone();
        let safe_name_clone = safe_name.clone();
        let ver_clone = clean_ver.clone();

        let install_result = tokio::task::spawn_blocking(
            move || -> Result<(String, PathBuf, String), String> {
                match (linux_kind, target_opt) {
                    (LinuxInstallKind::AppImage, Some(target_appimage))
                        if safe_name_clone.to_ascii_lowercase().ends_with(".appimage") =>
                    {
                        atomic_replace_executable(&asset_for_install, &target_appimage)?;
                        let _ = std::fs::remove_file(&asset_for_install);
                        Ok((
                            "installed".to_string(),
                            target_appimage,
                            format!(
                                "Mirror v{ver_clone} installed in the background. Restart whenever you're ready."
                            ),
                        ))
                    }
                    (LinuxInstallKind::WritableBinary, Some(target_exe)) => {
                        let work_dir = std::env::temp_dir().join(format!(
                            "mirror-update-extract-{}-{}",
                            std::process::id(),
                            chrono::Utc::now().timestamp_millis()
                        ));
                        let res = (|| -> Result<(), String> {
                            let extracted = extract_linux_binary(&asset_for_install, &work_dir)?;
                            atomic_replace_executable(&extracted, &target_exe)?;
                            Ok(())
                        })();
                        let _ = std::fs::remove_dir_all(&work_dir);
                        if res.is_ok() {
                            let _ = std::fs::remove_file(&asset_for_install);
                            Ok((
                                "installed".to_string(),
                                target_exe,
                                format!(
                                    "Mirror v{ver_clone} installed in the background. Restart whenever you're ready."
                                ),
                            ))
                        } else {
                            res.map(|_| (String::new(), PathBuf::new(), String::new()))
                        }
                    }
                    _ => Ok((
                        "manual".to_string(),
                        asset_for_install,
                        "Downloaded update package. System-wide installation requires administrator permission.".to_string(),
                    )),
                }
            },
        )
        .await
        .map_err(|e| format!("Update installation task failed: {e}"))??;

        let (mode, path, message) = install_result;
        let needs_restart = mode == "installed";

        if needs_restart {
            if let Ok(mut guard) = pending_state.inner.lock() {
                *guard = Some(PendingInstall {
                    version: clean_ver.clone(),
                    mode: mode.clone(),
                    launch_path: path.clone(),
                    installer_path: None,
                    apply_on_exit: false,
                });
            }
        }

        let _ = app.emit(
            "update-download-progress",
            UpdateDownloadProgress {
                stage: "ready".to_string(),
                file_name: safe_name.clone(),
                downloaded_bytes: downloaded,
                total_bytes: total_bytes.or(Some(downloaded)),
                progress: 100.0,
            },
        );

        Ok(InstalledUpdate {
            version: clean_ver,
            mode,
            file_path: path.to_string_lossy().to_string(),
            file_name: safe_name,
            bytes_downloaded: downloaded,
            needs_restart,
            message,
        })
    }

    #[cfg(target_os = "windows")]
    {
        let is_exe = safe_name.to_ascii_lowercase().ends_with(".exe");
        let mode = if is_exe {
            "staged_windows".to_string()
        } else {
            "manual".to_string()
        };
        let needs_restart = is_exe;
        let current_exe = std::env::current_exe().unwrap_or_else(|_| final_asset_path.clone());

        if is_exe {
            if let Ok(mut guard) = pending_state.inner.lock() {
                *guard = Some(PendingInstall {
                    version: clean_ver.clone(),
                    mode: mode.clone(),
                    launch_path: current_exe,
                    installer_path: Some(final_asset_path.clone()),
                    apply_on_exit: true,
                });
            }
        }

        let _ = app.emit(
            "update-download-progress",
            UpdateDownloadProgress {
                stage: "ready".to_string(),
                file_name: safe_name.clone(),
                downloaded_bytes: downloaded,
                total_bytes: total_bytes.or(Some(downloaded)),
                progress: 100.0,
            },
        );

        return Ok(InstalledUpdate {
            version: clean_ver.clone(),
            mode,
            file_path: final_asset_path.to_string_lossy().to_string(),
            file_name: safe_name,
            bytes_downloaded: downloaded,
            needs_restart,
            message: if is_exe {
                format!("Mirror v{clean_ver} is ready. Restart now or close Mirror later to apply silently.")
            } else {
                "Downloaded installer. Open it to finish upgrading.".to_string()
            },
        });
    }

    #[cfg(not(any(target_os = "linux", target_os = "windows")))]
    {
        let _ = pending_state;
        let _ = app.emit(
            "update-download-progress",
            UpdateDownloadProgress {
                stage: "ready".to_string(),
                file_name: safe_name.clone(),
                downloaded_bytes: downloaded,
                total_bytes: total_bytes.or(Some(downloaded)),
                progress: 100.0,
            },
        );
        Ok(InstalledUpdate {
            version: clean_ver,
            mode: "manual".to_string(),
            file_path: final_asset_path.to_string_lossy().to_string(),
            file_name: safe_name,
            bytes_downloaded: downloaded,
            needs_restart: false,
            message: "Downloaded update package. Open it to finish upgrading.".to_string(),
        })
    }
}

#[cfg(target_os = "windows")]
fn spawn_windows_silent_updater(
    installer: &Path,
    relaunch_exe: Option<&Path>,
) -> Result<(), String> {
    use std::os::windows::process::CommandExt;
    const CREATE_NO_WINDOW: u32 = 0x0800_0000;

    let pid = std::process::id();
    let script_path = std::env::temp_dir().join(format!("mirror-apply-update-{pid}.cmd"));
    let relaunch_line = relaunch_exe
        .map(|exe| format!("start \"\" \"{}\"\r\n", exe.display()))
        .unwrap_or_default();

    let script = format!(
        "@echo off\r\n\
         :waitloop\r\n\
         tasklist /FI \"PID eq {pid}\" 2>NUL | find /I \"{pid}\" >NUL\r\n\
         if not errorlevel 1 (\r\n\
           timeout /t 1 /nobreak >NUL\r\n\
           goto waitloop\r\n\
         )\r\n\
         \"{}\" /S\r\n\
         {}\
         del /f /q \"%~f0\" >NUL 2>&1\r\n",
        installer.display(),
        relaunch_line
    );
    std::fs::write(&script_path, script)
        .map_err(|e| format!("Failed to create Windows updater helper: {e}"))?;

    std::process::Command::new("cmd")
        .args(["/C", &script_path.to_string_lossy()])
        .creation_flags(CREATE_NO_WINDOW)
        .spawn()
        .map_err(|e| format!("Failed to start Windows silent updater: {e}"))?;
    Ok(())
}

pub fn apply_pending_on_exit(pending_state: &PendingUpdateState) {
    #[cfg(target_os = "windows")]
    {
        let pending = pending_state.inner.lock().ok().and_then(|mut g| g.take());
        if let Some(p) = pending {
            if p.apply_on_exit {
                if let Some(installer) = p.installer_path.as_deref() {
                    if installer.exists() {
                        let _ = spawn_windows_silent_updater(installer, None);
                    }
                }
            }
        }
    }
    #[cfg(not(target_os = "windows"))]
    {
        let _ = pending_state;
    }
}

pub fn restart_to_apply_update(
    app: &AppHandle,
    pending_state: &PendingUpdateState,
) -> Result<(), String> {
    let pending = pending_state
        .inner
        .lock()
        .ok()
        .and_then(|mut g| g.take())
        .ok_or_else(|| "No installed update is waiting for restart".to_string())?;

    #[cfg(target_os = "linux")]
    {
        use std::process::Stdio;
        let mut cmd = std::process::Command::new(&pending.launch_path);
        cmd.stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null());
        cmd.spawn()
            .map_err(|e| format!("Failed to launch updated Mirror: {e}"))?;
        let handle = app.clone();
        std::thread::spawn(move || {
            std::thread::sleep(Duration::from_millis(120));
            handle.exit(0);
        });
        Ok(())
    }

    #[cfg(target_os = "windows")]
    {
        if let Some(installer) = pending.installer_path.as_deref() {
            spawn_windows_silent_updater(installer, Some(&pending.launch_path))?;
            let handle = app.clone();
            std::thread::spawn(move || {
                std::thread::sleep(Duration::from_millis(120));
                handle.exit(0);
            });
            return Ok(());
        }
        return Err("Staged Windows installer was not found".to_string());
    }

    #[cfg(not(any(target_os = "linux", target_os = "windows")))]
    {
        let _ = (app, pending);
        Err("Automatic restart is not supported on this platform".to_string())
    }
}

pub fn open_downloaded_update(file_path: &str, open_folder: bool) -> Result<(), String> {
    let path = Path::new(file_path);
    if !path.exists() {
        return Err("Downloaded update file no longer exists".to_string());
    }

    #[cfg(target_os = "windows")]
    {
        if open_folder {
            std::process::Command::new("explorer")
                .arg(format!("/select,{}", path.display()))
                .spawn()
                .map_err(|e| format!("Failed to open Explorer: {e}"))?;
        } else {
            std::process::Command::new("cmd")
                .args(["/C", "start", "", &path.to_string_lossy()])
                .spawn()
                .map_err(|e| format!("Failed to launch installer: {e}"))?;
        }
        return Ok(());
    }

    #[cfg(target_os = "macos")]
    {
        let mut cmd = std::process::Command::new("open");
        if open_folder {
            cmd.arg("-R");
        }
        cmd.arg(path)
            .spawn()
            .map_err(|e| format!("Failed to open update: {e}"))?;
        return Ok(());
    }

    #[cfg(target_os = "linux")]
    {
        if open_folder {
            let parent = path.parent().unwrap_or(path);
            std::process::Command::new("xdg-open")
                .arg(parent)
                .spawn()
                .map_err(|e| format!("Failed to open updates folder: {e}"))?;
        } else {
            std::process::Command::new("xdg-open")
                .arg(path)
                .spawn()
                .map_err(|e| format!("Failed to open update package: {e}"))?;
        }
        Ok(())
    }

    #[cfg(not(any(target_os = "windows", target_os = "macos", target_os = "linux")))]
    {
        let _ = open_folder;
        Err("Opening downloaded updates is not supported on this platform".to_string())
    }
}
