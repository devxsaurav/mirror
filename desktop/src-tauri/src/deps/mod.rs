use std::path::PathBuf;

use serde::{Deserialize, Serialize};
use tauri::AppHandle;
#[cfg(target_os = "windows")]
use tauri::Emitter;

use mirror_core::netmirror::NetMirrorClient;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DependencyStatus {
    pub platform: String,
    pub ffmpeg_available: bool,
    pub ffmpeg_path: Option<String>,
    pub mpv_available: bool,
    pub mpv_path: Option<String>,
    pub embedded_codecs_ready: bool,
    pub can_auto_install_ffmpeg: bool,
    pub can_auto_install_mpv: bool,
    pub managed_bin_dir: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DepInstallProgress {
    pub tool: String,
    pub stage: String,
    pub progress: f64,
}

pub fn managed_bin_dir() -> PathBuf {
    dirs::data_local_dir()
        .or_else(dirs::data_dir)
        .unwrap_or_else(std::env::temp_dir)
        .join("com.netmirror.desktop")
        .join("bin")
}

/// Candidate paths bundled alongside the executable (self-contained installer)
/// or stored in NetMirror's managed per-user `bin/` directory.
pub fn bundled_bin_candidates(names: &[&str]) -> Vec<PathBuf> {
    let mut out = Vec::new();
    if let Ok(exe) = std::env::current_exe() {
        if let Some(dir) = exe.parent() {
            for sub in [
                dir.join("bin"),
                dir.join("resources").join("bin"),
                dir.to_path_buf(),
            ] {
                for name in names {
                    out.push(sub.join(name));
                }
            }
        }
    }
    let managed = managed_bin_dir();
    for name in names {
        out.push(managed.join(name));
    }
    out
}

pub fn find_ffmpeg() -> Option<PathBuf> {
    #[cfg(target_os = "windows")]
    let candidates = ["ffmpeg.exe", "ffmpeg"];
    #[cfg(not(target_os = "windows"))]
    let candidates = ["ffmpeg"];

    for p in bundled_bin_candidates(&candidates) {
        if p.is_file() {
            return Some(p);
        }
    }

    if let Ok(path_var) = std::env::var("PATH") {
        let sep = if cfg!(windows) { ';' } else { ':' };
        for dir in path_var.split(sep) {
            for bin in candidates {
                let p = PathBuf::from(dir).join(bin);
                if p.is_file() {
                    return Some(p);
                }
            }
        }
    }

    #[cfg(target_os = "windows")]
    {
        let mut extras: Vec<PathBuf> = vec![
            PathBuf::from(r"C:\ffmpeg\bin\ffmpeg.exe"),
            PathBuf::from(r"C:\Program Files\ffmpeg\bin\ffmpeg.exe"),
            PathBuf::from(r"C:\ProgramData\chocolatey\bin\ffmpeg.exe"),
        ];
        if let Ok(local_app) = std::env::var("LOCALAPPDATA") {
            extras.push(PathBuf::from(&local_app).join(r"Microsoft\WinGet\Links\ffmpeg.exe"));
            extras.push(PathBuf::from(&local_app).join(r"Programs\ffmpeg\bin\ffmpeg.exe"));
        }
        if let Ok(profile) = std::env::var("USERPROFILE") {
            extras.push(PathBuf::from(&profile).join(r"scoop\shims\ffmpeg.exe"));
            extras.push(PathBuf::from(&profile).join(r"scoop\apps\ffmpeg\current\bin\ffmpeg.exe"));
        }
        for p in extras {
            if p.is_file() {
                return Some(p);
            }
        }
    }

    None
}

pub fn find_mpv() -> Option<PathBuf> {
    #[cfg(target_os = "windows")]
    let candidates = ["mpv.exe", "mpv"];
    #[cfg(not(target_os = "windows"))]
    let candidates = ["mpv"];

    for p in bundled_bin_candidates(&candidates) {
        if p.is_file() {
            return Some(p);
        }
    }

    if let Ok(path_var) = std::env::var("PATH") {
        let sep = if cfg!(windows) { ';' } else { ':' };
        for dir in path_var.split(sep) {
            for bin in candidates {
                let p = PathBuf::from(dir).join(bin);
                if p.is_file() {
                    return Some(p);
                }
            }
        }
    }

    #[cfg(target_os = "windows")]
    {
        let mut extras: Vec<PathBuf> = vec![
            PathBuf::from(r"C:\Program Files\mpv\mpv.exe"),
            PathBuf::from(r"C:\Program Files (x86)\mpv\mpv.exe"),
            PathBuf::from(r"C:\mpv\mpv.exe"),
            PathBuf::from(r"C:\ProgramData\chocolatey\bin\mpv.exe"),
        ];
        if let Ok(local_app) = std::env::var("LOCALAPPDATA") {
            extras.push(PathBuf::from(&local_app).join(r"Microsoft\WinGet\Links\mpv.exe"));
            extras.push(PathBuf::from(&local_app).join(r"Programs\mpv\mpv.exe"));
        }
        if let Ok(profile) = std::env::var("USERPROFILE") {
            extras.push(PathBuf::from(&profile).join(r"scoop\shims\mpv.exe"));
            extras.push(PathBuf::from(&profile).join(r"scoop\apps\mpv\current\mpv.exe"));
        }
        for p in extras {
            if p.is_file() {
                return Some(p);
            }
        }
    }

    None
}

#[cfg(any(target_os = "linux", test))]
fn has_required_gst_plugins(dirs: &[PathBuf]) -> bool {
    let has_plugin = |name: &str| dirs.iter().any(|d| d.join(name).is_file());
    let has_mp4 = has_plugin("libgstisomp4.so");
    let has_h264 = has_plugin("libgstlibav.so") || has_plugin("libgstopenh264.so");
    let has_aac = has_plugin("libgstlibav.so") || has_plugin("libgstfaad.so");
    has_mp4 && has_h264 && has_aac
}

#[cfg(target_os = "linux")]
pub fn check_embedded_codecs_ready() -> bool {
    let mut dirs: Vec<PathBuf> = vec![
        "/usr/lib/gstreamer-1.0".into(),
        "/usr/lib64/gstreamer-1.0".into(),
        "/usr/lib/x86_64-linux-gnu/gstreamer-1.0".into(),
        "/usr/lib/aarch64-linux-gnu/gstreamer-1.0".into(),
    ];
    for env_key in [
        "GST_PLUGIN_PATH_1_0",
        "GST_PLUGIN_PATH",
        "GST_PLUGIN_SYSTEM_PATH_1_0",
    ] {
        if let Ok(val) = std::env::var(env_key) {
            for part in val.split(':') {
                if !part.is_empty() {
                    dirs.push(part.into());
                }
            }
        }
    }
    has_required_gst_plugins(&dirs)
}

#[cfg(not(target_os = "linux"))]
pub fn check_embedded_codecs_ready() -> bool {
    true
}

#[cfg(target_os = "windows")]
fn has_winget() -> bool {
    if let Ok(path_var) = std::env::var("PATH") {
        for dir in path_var.split(';') {
            if PathBuf::from(dir).join("winget.exe").is_file() {
                return true;
            }
        }
    }
    if let Ok(local_app) = std::env::var("LOCALAPPDATA") {
        if PathBuf::from(local_app)
            .join(r"Microsoft\WindowsApps\winget.exe")
            .is_file()
        {
            return true;
        }
    }
    false
}

#[cfg(not(target_os = "windows"))]
fn has_winget() -> bool {
    false
}

pub fn inspect_dependencies() -> DependencyStatus {
    let ffmpeg = find_ffmpeg();
    let mpv = find_mpv();
    DependencyStatus {
        platform: std::env::consts::OS.to_string(),
        ffmpeg_available: ffmpeg.is_some(),
        ffmpeg_path: ffmpeg.map(|p| p.to_string_lossy().to_string()),
        mpv_available: mpv.is_some(),
        mpv_path: mpv.map(|p| p.to_string_lossy().to_string()),
        embedded_codecs_ready: check_embedded_codecs_ready(),
        can_auto_install_ffmpeg: cfg!(target_os = "windows"),
        can_auto_install_mpv: cfg!(target_os = "windows") && has_winget(),
        managed_bin_dir: managed_bin_dir().to_string_lossy().to_string(),
    }
}

#[cfg(target_os = "windows")]
pub async fn install_ffmpeg(
    app: &AppHandle,
    client: &NetMirrorClient,
) -> Result<DependencyStatus, String> {
    use futures_util::StreamExt;
    use tokio::io::AsyncWriteExt;
    use tokio::process::Command;

    const FFMPEG_ZIP_URL: &str = "https://www.gyan.dev/ffmpeg/builds/ffmpeg-release-essentials.zip";
    const CREATE_NO_WINDOW: u32 = 0x08000000;

    let emit = |stage: &str, progress: f64| {
        let _ = app.emit(
            "dep-install-progress",
            DepInstallProgress {
                tool: "ffmpeg".to_string(),
                stage: stage.to_string(),
                progress,
            },
        );
    };

    emit("Downloading ffmpeg...", 5.0);

    let bin_dir = managed_bin_dir();
    tokio::fs::create_dir_all(&bin_dir)
        .await
        .map_err(|e| format!("failed to create bin folder: {e}"))?;

    let tmp_zip =
        std::env::temp_dir().join(format!("netmirror-ffmpeg-{}.zip", uuid::Uuid::new_v4()));
    let resp = client
        .stream_client()
        .get(FFMPEG_ZIP_URL)
        .send()
        .await
        .map_err(|e| format!("failed to download ffmpeg: {e}"))?;

    if !resp.status().is_success() {
        return Err(format!("ffmpeg download returned HTTP {}", resp.status()));
    }

    let total = resp.content_length().unwrap_or(0) as f64;
    let mut downloaded = 0.0f64;
    let mut last_pct = 5.0f64;

    let mut file = tokio::fs::File::create(&tmp_zip)
        .await
        .map_err(|e| format!("failed to create temp archive: {e}"))?;

    let mut stream = resp.bytes_stream();
    while let Some(chunk) = stream.next().await {
        let data = chunk.map_err(|e| format!("download interrupted: {e}"))?;
        file.write_all(&data)
            .await
            .map_err(|e| format!("write error: {e}"))?;
        downloaded += data.len() as f64;
        if total > 0.0 {
            let pct = (5.0 + (downloaded / total) * 75.0).clamp(5.0, 80.0);
            if pct - last_pct >= 2.0 {
                last_pct = pct;
                emit("Downloading ffmpeg...", pct);
            }
        }
    }
    file.flush().await.ok();
    drop(file);

    emit("Extracting ffmpeg.exe...", 86.0);

    let dest_exe = bin_dir.join("ffmpeg.exe");
    let zip_arg = tmp_zip.to_string_lossy().replace('\'', "''");
    let dest_arg = dest_exe.to_string_lossy().replace('\'', "''");

    let ps_script = format!(
        "Add-Type -AssemblyName System.IO.Compression.FileSystem; \
         $zip = [System.IO.Compression.ZipFile]::OpenRead('{zip_arg}'); \
         try {{ \
           $entry = $zip.Entries | Where-Object {{ $_.FullName -like '*/bin/ffmpeg.exe' -or $_.Name -eq 'ffmpeg.exe' }} | Select-Object -First 1; \
           if (-not $entry) {{ throw 'ffmpeg.exe not found in archive' }} \
           [System.IO.Compression.ZipFileExtensions]::ExtractToFile($entry, '{dest_arg}', $true); \
         }} finally {{ $zip.Dispose() }}"
    );

    let mut cmd = Command::new("powershell");
    cmd.args(["-NoProfile", "-NonInteractive", "-Command", &ps_script])
        .creation_flags(CREATE_NO_WINDOW);

    let output = cmd
        .output()
        .await
        .map_err(|e| format!("failed to run PowerShell extractor: {e}"))?;

    let _ = tokio::fs::remove_file(&tmp_zip).await;

    if !output.status.success() {
        let err = String::from_utf8_lossy(&output.stderr).trim().to_string();
        return Err(if err.is_empty() {
            "Failed to extract ffmpeg.exe".to_string()
        } else {
            format!("Extract failed: {err}")
        });
    }

    if !dest_exe.is_file() {
        return Err("ffmpeg.exe was not found after extraction".to_string());
    }

    emit("Ready", 100.0);
    Ok(inspect_dependencies())
}

#[cfg(not(target_os = "windows"))]
pub async fn install_ffmpeg(
    _app: &AppHandle,
    _client: &NetMirrorClient,
) -> Result<DependencyStatus, String> {
    if find_ffmpeg().is_some() {
        return Ok(inspect_dependencies());
    }
    Err("Install ffmpeg using your package manager (e.g. sudo pacman -S ffmpeg or sudo apt install ffmpeg).".to_string())
}

#[cfg(target_os = "windows")]
pub async fn install_mpv(app: &AppHandle) -> Result<DependencyStatus, String> {
    use tokio::process::Command;

    const CREATE_NO_WINDOW: u32 = 0x08000000;

    let _ = app.emit(
        "dep-install-progress",
        DepInstallProgress {
            tool: "mpv".to_string(),
            stage: "Installing mpv via winget...".to_string(),
            progress: 25.0,
        },
    );

    let mut cmd = Command::new("winget");
    cmd.args([
        "install",
        "--id",
        "shinchiro.mpv",
        "--exact",
        "--silent",
        "--accept-package-agreements",
        "--accept-source-agreements",
    ])
    .creation_flags(CREATE_NO_WINDOW);

    let output = cmd
        .output()
        .await
        .map_err(|e| format!("winget failed to start: {e}"))?;

    if !output.status.success() {
        let err = String::from_utf8_lossy(&output.stderr).trim().to_string();
        return Err(if err.is_empty() {
            "winget could not install mpv. Try running `winget install shinchiro.mpv` in PowerShell.".to_string()
        } else {
            format!("winget install failed: {err}")
        });
    }

    let _ = app.emit(
        "dep-install-progress",
        DepInstallProgress {
            tool: "mpv".to_string(),
            stage: "Ready".to_string(),
            progress: 100.0,
        },
    );

    Ok(inspect_dependencies())
}

#[cfg(not(target_os = "windows"))]
pub async fn install_mpv(_app: &AppHandle) -> Result<DependencyStatus, String> {
    if find_mpv().is_some() {
        return Ok(inspect_dependencies());
    }
    Err(
        "Install mpv using your package manager (e.g. sudo pacman -S mpv or sudo apt install mpv)."
            .to_string(),
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_bundled_candidates_include_bin_and_managed() {
        let cands = bundled_bin_candidates(&["ffmpeg.exe"]);
        assert!(cands
            .iter()
            .any(|p| p.ends_with("bin/ffmpeg.exe") || p.ends_with(r"bin\ffmpeg.exe")));
        let status = inspect_dependencies();
        assert!(!status.platform.is_empty());
        assert!(!status.managed_bin_dir.is_empty());
    }

    #[test]
    fn test_gst_plugins_require_mp4_h264_and_aac() {
        let base = std::env::temp_dir().join(format!("mirror-gst-test-{}", std::process::id()));
        let make_dir = |name: &str, files: &[&str]| -> PathBuf {
            let dir = base.join(name);
            let _ = std::fs::remove_dir_all(&dir);
            std::fs::create_dir_all(&dir).unwrap();
            for f in files {
                std::fs::write(dir.join(f), b"").unwrap();
            }
            dir
        };

        // MP4 + FAAD only (missing H.264 decoder) must NOT pass
        let faad_only = make_dir("faad-only", &["libgstisomp4.so", "libgstfaad.so"]);
        assert!(!has_required_gst_plugins(&[faad_only]));

        // MP4 + libav covers H.264 + AAC
        let libav = make_dir("libav", &["libgstisomp4.so", "libgstlibav.so"]);
        assert!(has_required_gst_plugins(&[libav]));

        // MP4 + openh264 + faad covers H.264 + AAC
        let openh264 = make_dir(
            "openh264",
            &["libgstisomp4.so", "libgstopenh264.so", "libgstfaad.so"],
        );
        assert!(has_required_gst_plugins(&[openh264]));

        // Missing MP4 demuxer fails even with libav
        let no_mp4 = make_dir("no-mp4", &["libgstlibav.so"]);
        assert!(!has_required_gst_plugins(&[no_mp4]));

        let _ = std::fs::remove_dir_all(&base);
    }
}
