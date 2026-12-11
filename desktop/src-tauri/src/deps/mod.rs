#[cfg(any(target_os = "macos", test))]
use std::path::Path;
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

/// Standard Homebrew / MacPorts / user binary directories on macOS.
/// GUI apps launched via Finder/Dock receive a minimal PATH (`/usr/bin:/bin:/usr/sbin:/sbin`),
/// so we probe these locations explicitly.
#[cfg(any(target_os = "macos", test))]
pub fn macos_extra_search_dirs(home: Option<&Path>) -> Vec<PathBuf> {
    let mut dirs = vec![
        PathBuf::from("/opt/homebrew/bin"),
        PathBuf::from("/usr/local/bin"),
        PathBuf::from("/opt/local/bin"),
    ];
    if let Some(h) = home {
        dirs.push(h.join(".local").join("bin"));
    }
    dirs
}

/// Standalone `mpv.app` bundle executable locations on macOS.
#[cfg(any(target_os = "macos", test))]
pub fn macos_mpv_extra_binaries(home: Option<&Path>) -> Vec<PathBuf> {
    let mut files = vec![PathBuf::from("/Applications/mpv.app/Contents/MacOS/mpv")];
    if let Some(h) = home {
        files.push(
            h.join("Applications")
                .join("mpv.app")
                .join("Contents")
                .join("MacOS")
                .join("mpv"),
        );
    }
    files
}

/// Pure, testable binary probe across bundled candidates, PATH, extra directories, and explicit paths.
pub fn probe_binary(
    names: &[&str],
    bundled: &[PathBuf],
    path_var: Option<&str>,
    path_sep: char,
    extra_dirs: &[PathBuf],
    extra_files: &[PathBuf],
) -> Option<PathBuf> {
    for p in bundled {
        if p.is_file() {
            return Some(p.clone());
        }
    }

    if let Some(path_str) = path_var {
        for dir in path_str.split(path_sep).filter(|s| !s.is_empty()) {
            for bin in names {
                let p = PathBuf::from(dir).join(bin);
                if p.is_file() {
                    return Some(p);
                }
            }
        }
    }

    for dir in extra_dirs {
        for bin in names {
            let p = dir.join(bin);
            if p.is_file() {
                return Some(p);
            }
        }
    }

    for p in extra_files {
        if p.is_file() {
            return Some(p.clone());
        }
    }

    None
}

pub fn find_ffmpeg() -> Option<PathBuf> {
    #[cfg(target_os = "windows")]
    let candidates = ["ffmpeg.exe", "ffmpeg"];
    #[cfg(not(target_os = "windows"))]
    let candidates = ["ffmpeg"];

    let bundled = bundled_bin_candidates(&candidates);
    let path_var = std::env::var("PATH").ok();
    let sep = if cfg!(windows) { ';' } else { ':' };

    #[cfg(target_os = "macos")]
    let extra_dirs = macos_extra_search_dirs(dirs::home_dir().as_deref());
    #[cfg(not(target_os = "macos"))]
    let extra_dirs: Vec<PathBuf> = Vec::new();

    #[cfg(target_os = "windows")]
    let extra_files = {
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
        extras
    };
    #[cfg(not(target_os = "windows"))]
    let extra_files: Vec<PathBuf> = Vec::new();

    probe_binary(
        &candidates,
        &bundled,
        path_var.as_deref(),
        sep,
        &extra_dirs,
        &extra_files,
    )
}

pub fn find_mpv() -> Option<PathBuf> {
    #[cfg(target_os = "windows")]
    let candidates = ["mpv.exe", "mpv"];
    #[cfg(not(target_os = "windows"))]
    let candidates = ["mpv"];

    let bundled = bundled_bin_candidates(&candidates);
    let path_var = std::env::var("PATH").ok();
    let sep = if cfg!(windows) { ';' } else { ':' };

    #[cfg(target_os = "macos")]
    let extra_dirs = macos_extra_search_dirs(dirs::home_dir().as_deref());
    #[cfg(not(target_os = "macos"))]
    let extra_dirs: Vec<PathBuf> = Vec::new();

    #[cfg(target_os = "macos")]
    let extra_files = macos_mpv_extra_binaries(dirs::home_dir().as_deref());
    #[cfg(target_os = "windows")]
    let extra_files = {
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
        extras
    };
    #[cfg(not(any(target_os = "windows", target_os = "macos")))]
    let extra_files: Vec<PathBuf> = Vec::new();

    probe_binary(
        &candidates,
        &bundled,
        path_var.as_deref(),
        sep,
        &extra_dirs,
        &extra_files,
    )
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

#[cfg(any(target_os = "macos", test))]
pub fn find_brew() -> Option<PathBuf> {
    let path_var = std::env::var("PATH").ok();
    let extra_dirs = macos_extra_search_dirs(dirs::home_dir().as_deref());
    probe_binary(&["brew"], &[], path_var.as_deref(), ':', &extra_dirs, &[])
}

#[cfg(target_os = "macos")]
fn has_brew() -> bool {
    find_brew().is_some()
}

#[cfg(not(target_os = "macos"))]
fn has_brew() -> bool {
    false
}

/// Builds a self-contained shell script opened in macOS Terminal.app to run
/// `<brew_path> install ffmpeg` without blocking Mirror's UI thread.
#[cfg(any(target_os = "macos", test))]
pub fn build_macos_brew_install_script(brew_path: &Path) -> String {
    let escaped = brew_path.to_string_lossy().replace('\'', "'\\''");
    format!(
        "#!/bin/sh\n\
         echo \"Installing ffmpeg via Homebrew...\"\n\
         '{escaped}' install ffmpeg\n\
         status=$?\n\
         echo \"\"\n\
         if [ \"$status\" -eq 0 ]; then\n\
           echo \"ffmpeg is installed. Return to Mirror and click Recheck.\"\n\
         else\n\
           echo \"Homebrew exited with status $status.\"\n\
         fi\n\
         rm -f \"$0\" 2>/dev/null || true\n"
    )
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
        can_auto_install_ffmpeg: cfg!(target_os = "windows") || has_brew(),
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

#[cfg(target_os = "macos")]
pub async fn install_ffmpeg(
    _app: &AppHandle,
    _client: &NetMirrorClient,
) -> Result<DependencyStatus, String> {
    use std::os::unix::fs::PermissionsExt;

    if find_ffmpeg().is_some() {
        return Ok(inspect_dependencies());
    }
    let Some(brew_path) = find_brew() else {
        return Err(
            "Homebrew was not found. Install Homebrew from brew.sh, run `brew install ffmpeg`, then click Recheck."
                .to_string(),
        );
    };

    let script_path = std::env::temp_dir().join(format!(
        "mirror-install-ffmpeg-{}.command",
        std::process::id()
    ));
    let script = build_macos_brew_install_script(&brew_path);
    std::fs::write(&script_path, script)
        .map_err(|e| format!("Failed to prepare Terminal installer script: {e}"))?;
    std::fs::set_permissions(&script_path, std::fs::Permissions::from_mode(0o700))
        .map_err(|e| format!("Failed to mark Terminal installer script executable: {e}"))?;

    let status = std::process::Command::new("/usr/bin/open")
        .args(["-a", "Terminal"])
        .arg(&script_path)
        .status()
        .map_err(|e| format!("Failed to open Terminal for Homebrew install: {e}"))?;
    if !status.success() {
        let _ = std::fs::remove_file(&script_path);
        return Err(
            "Could not launch Terminal. Run `brew install ffmpeg` manually, then click Recheck."
                .to_string(),
        );
    }

    Ok(inspect_dependencies())
}

#[cfg(not(any(target_os = "windows", target_os = "macos")))]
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

#[cfg(target_os = "macos")]
pub async fn install_mpv(_app: &AppHandle) -> Result<DependencyStatus, String> {
    if find_mpv().is_some() {
        return Ok(inspect_dependencies());
    }
    Err(
        "Install mpv with Homebrew (`brew install mpv`) or place mpv.app in /Applications, then click Recheck."
            .to_string(),
    )
}

#[cfg(not(any(target_os = "windows", target_os = "macos")))]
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

    #[test]
    fn test_macos_extra_dirs_and_mpv_bundle_paths() {
        let home = PathBuf::from("/Users/alice");
        let dirs = macos_extra_search_dirs(Some(&home));
        assert_eq!(dirs[0], PathBuf::from("/opt/homebrew/bin"));
        assert_eq!(dirs[1], PathBuf::from("/usr/local/bin"));
        assert!(dirs.contains(&PathBuf::from("/Users/alice/.local/bin")));

        let mpv_files = macos_mpv_extra_binaries(Some(&home));
        assert_eq!(
            mpv_files[0],
            PathBuf::from("/Applications/mpv.app/Contents/MacOS/mpv")
        );
        assert_eq!(
            mpv_files[1],
            PathBuf::from("/Users/alice/Applications/mpv.app/Contents/MacOS/mpv")
        );
    }

    #[test]
    fn test_probe_binary_finds_homebrew_and_app_bundle_under_minimal_path() {
        let base = std::env::temp_dir().join(format!(
            "mirror-deps-probe-{}-{}",
            std::process::id(),
            uuid::Uuid::new_v4()
        ));
        let minimal_usr_bin = base.join("usr/bin");
        let brew_arm_bin = base.join("opt/homebrew/bin");
        let brew_intel_bin = base.join("usr/local/bin");
        let mpv_app_bin = base.join("Applications/mpv.app/Contents/MacOS");

        std::fs::create_dir_all(&minimal_usr_bin).unwrap();
        std::fs::create_dir_all(&brew_arm_bin).unwrap();
        std::fs::create_dir_all(&brew_intel_bin).unwrap();
        std::fs::create_dir_all(&mpv_app_bin).unwrap();

        let intel_ffmpeg = brew_intel_bin.join("ffmpeg");
        std::fs::write(&intel_ffmpeg, b"").unwrap();
        let mpv_app_exe = mpv_app_bin.join("mpv");
        std::fs::write(&mpv_app_exe, b"").unwrap();

        let minimal_path = minimal_usr_bin.to_string_lossy().to_string();
        let path_sep = if cfg!(windows) { ';' } else { ':' };
        let extra_dirs = vec![brew_arm_bin.clone(), brew_intel_bin.clone()];

        // Minimal macOS GUI PATH has no ffmpeg; probe falls back to Intel Homebrew dir
        let found_intel = probe_binary(
            &["ffmpeg"],
            &[],
            Some(&minimal_path),
            path_sep,
            &extra_dirs,
            &[],
        );
        assert_eq!(found_intel, Some(intel_ffmpeg));

        // Once Apple Silicon Homebrew ffmpeg exists, it takes precedence over /usr/local/bin
        let arm_ffmpeg = brew_arm_bin.join("ffmpeg");
        std::fs::write(&arm_ffmpeg, b"").unwrap();
        let found_arm = probe_binary(
            &["ffmpeg"],
            &[],
            Some(&minimal_path),
            path_sep,
            &extra_dirs,
            &[],
        );
        assert_eq!(found_arm, Some(arm_ffmpeg.clone()));

        // PATH takes precedence over extra_dirs when present
        let path_ffmpeg = minimal_usr_bin.join("ffmpeg");
        std::fs::write(&path_ffmpeg, b"").unwrap();
        let found_path = probe_binary(
            &["ffmpeg"],
            &[],
            Some(&minimal_path),
            path_sep,
            &extra_dirs,
            &[],
        );
        assert_eq!(found_path, Some(path_ffmpeg));

        // mpv.app bundle fallback works when mpv is not in PATH or Homebrew
        let found_mpv = probe_binary(
            &["mpv"],
            &[],
            Some(&minimal_path),
            path_sep,
            &extra_dirs,
            std::slice::from_ref(&mpv_app_exe),
        );
        assert_eq!(found_mpv, Some(mpv_app_exe));

        // Missing binary returns None
        let missing = probe_binary(
            &["nonexistent"],
            &[],
            Some(&minimal_path),
            path_sep,
            &extra_dirs,
            &[],
        );
        assert!(missing.is_none());

        // Homebrew binary (`brew`) is discovered from /opt/homebrew/bin under minimal PATH
        let arm_brew = brew_arm_bin.join("brew");
        std::fs::write(&arm_brew, b"").unwrap();
        let found_brew = probe_binary(
            &["brew"],
            &[],
            Some(&minimal_path),
            path_sep,
            &extra_dirs,
            &[],
        );
        assert_eq!(found_brew, Some(arm_brew));

        let _ = std::fs::remove_dir_all(&base);
    }

    #[test]
    fn test_build_macos_brew_install_script_escapes_path() {
        let normal = build_macos_brew_install_script(Path::new("/opt/homebrew/bin/brew"));
        assert!(normal.starts_with("#!/bin/sh\n"));
        assert!(normal.contains("'/opt/homebrew/bin/brew' install ffmpeg"));

        let quoted = build_macos_brew_install_script(Path::new("/Users/o'malley/brew"));
        assert!(quoted.contains("'/Users/o'\\''malley/brew' install ffmpeg"));
    }
}
