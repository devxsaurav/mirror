use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Mutex;
use std::time::{Duration, Instant};

use futures_util::StreamExt;
use sha2::{Digest, Sha256};
use tauri::{AppHandle, Emitter, Manager};
use tokio::io::AsyncWriteExt;

pub use mirror_core::updater::{
    build_update_http_client, check_for_updates_for, check_for_updates_for_install,
    is_newer_version, normalize_sha256, sanitize_update_filename, validate_update_download_url,
    InstalledUpdate, LinuxInstallKind, MacosInstallKind, UpdateDownloadProgress, UpdateInfo,
};

#[derive(Debug, Default)]
pub struct PendingUpdateState {
    pub inner: Mutex<Option<PendingInstall>>,
    pub download_in_flight: AtomicBool,
}

struct DownloadInFlightGuard<'a>(&'a AtomicBool);

impl<'a> DownloadInFlightGuard<'a> {
    fn try_acquire(flag: &'a AtomicBool) -> Result<Self, String> {
        if flag
            .compare_exchange(false, true, Ordering::AcqRel, Ordering::Acquire)
            .is_err()
        {
            return Err("An update download or installation is already in progress".to_string());
        }
        Ok(Self(flag))
    }
}

impl Drop for DownloadInFlightGuard<'_> {
    fn drop(&mut self) {
        self.0.store(false, Ordering::Release);
    }
}

pub fn resolve_updates_dir(app: &AppHandle) -> PathBuf {
    app.path()
        .app_cache_dir()
        .ok()
        .or_else(|| app.path().download_dir().ok())
        .unwrap_or_else(std::env::temp_dir)
        .join("updates")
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

#[cfg(any(target_os = "linux", target_os = "macos", test))]
fn dir_is_writable(dir: &Path) -> bool {
    let probe = dir.join(format!(
        ".mirror-write-probe-{}-{}",
        std::process::id(),
        uuid::Uuid::new_v4().simple()
    ));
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

#[cfg(any(target_os = "linux", test))]
fn strip_linux_deleted_exe_suffix(path: PathBuf) -> PathBuf {
    if let Some(s) = path.to_str() {
        if let Some(trimmed) = s.strip_suffix(" (deleted)") {
            if !trimmed.is_empty() {
                return PathBuf::from(trimmed);
            }
        }
    }
    path
}

#[cfg(any(target_os = "linux", test))]
fn is_extractable_linux_update_asset(file_name: &str) -> bool {
    let lower = file_name.to_ascii_lowercase();
    if lower.ends_with(".app.tar.gz") {
        return false;
    }
    lower.ends_with(".tar.gz")
        || lower.ends_with(".tgz")
        || lower.ends_with(".appimage")
        || lower.ends_with(".deb")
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
        let canonical = exe.canonicalize().unwrap_or_else(|_| {
            let cleaned = strip_linux_deleted_exe_suffix(exe);
            cleaned.canonicalize().unwrap_or(cleaned)
        });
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
    #[cfg(target_os = "macos")]
    let macos_kind = if detect_writable_macos_bundle().is_some() {
        MacosInstallKind::WritableBundle
    } else {
        MacosInstallKind::ManualOnly
    };
    #[cfg(not(target_os = "macos"))]
    let macos_kind = MacosInstallKind::WritableBundle;

    check_for_updates_for_install(
        current_version,
        std::env::consts::OS,
        std::env::consts::ARCH,
        linux_kind,
        macos_kind,
    )
    .await
}

#[cfg(any(target_os = "macos", test))]
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BundleSwapPaths {
    pub parent_dir: PathBuf,
    pub target_bundle: PathBuf,
    pub staged_bundle: PathBuf,
    pub backup_bundle: PathBuf,
}

/// Returns true when the bundle path is inside macOS Gatekeeper's read-only AppTranslocation
/// mount (`/private/var/folders/.../T/AppTranslocation/<UUID>/d/Mirror.app`).
#[cfg(any(target_os = "macos", test))]
pub fn is_macos_app_translocated(path: &Path) -> bool {
    path.components().any(|c| {
        c.as_os_str()
            .to_str()
            .map(|s| s.eq_ignore_ascii_case("AppTranslocation"))
            .unwrap_or(false)
    })
}

/// Resolves the enclosing `.app` bundle path from an executable inside
/// `<Bundle>.app/Contents/MacOS/<binary>`.
#[cfg(any(target_os = "macos", test))]
pub fn macos_app_bundle_from_exe(exe_path: &Path) -> Option<PathBuf> {
    let macos_dir = exe_path.parent()?;
    if macos_dir.file_name().and_then(|s| s.to_str()) != Some("MacOS") {
        return None;
    }
    let contents_dir = macos_dir.parent()?;
    if contents_dir.file_name().and_then(|s| s.to_str()) != Some("Contents") {
        return None;
    }
    let bundle_dir = contents_dir.parent()?;
    let ext = bundle_dir.extension().and_then(|s| s.to_str())?;
    if !ext.eq_ignore_ascii_case("app") {
        return None;
    }
    Some(bundle_dir.to_path_buf())
}

/// Computes sibling staging & backup bundle paths in the same parent directory as `target_bundle`
/// so directory renames remain atomic on the same filesystem.
#[cfg(any(target_os = "macos", test))]
pub fn compute_bundle_swap_paths(
    target_bundle: &Path,
    pid: u32,
) -> Result<BundleSwapPaths, String> {
    let bundle_name = target_bundle
        .file_name()
        .and_then(|s| s.to_str())
        .filter(|s| !s.is_empty())
        .ok_or_else(|| "Target macOS bundle path has no file name".to_string())?;
    let ext = target_bundle
        .extension()
        .and_then(|s| s.to_str())
        .unwrap_or_default();
    if !ext.eq_ignore_ascii_case("app") {
        return Err(format!(
            "Target path '{}' is not a .app bundle",
            target_bundle.display()
        ));
    }
    let parent_dir = target_bundle
        .parent()
        .filter(|p| !p.as_os_str().is_empty())
        .ok_or_else(|| "Target macOS bundle has no parent directory".to_string())?;
    Ok(BundleSwapPaths {
        parent_dir: parent_dir.to_path_buf(),
        target_bundle: target_bundle.to_path_buf(),
        staged_bundle: parent_dir.join(format!(".{bundle_name}.update-{pid}")),
        backup_bundle: parent_dir.join(format!(".{bundle_name}.backup-{pid}")),
    })
}

/// Verifies that `path` starts with a valid Mach-O or Universal (Fat) Mach-O magic header.
#[cfg(any(target_os = "macos", test))]
pub fn verify_macho_binary(path: &Path) -> Result<(), String> {
    use std::io::Read;
    let mut f = std::fs::File::open(path)
        .map_err(|e| format!("Failed to inspect extracted macOS binary: {e}"))?;
    let mut magic = [0u8; 4];
    f.read_exact(&mut magic)
        .map_err(|e| format!("Extracted macOS binary is truncated: {e}"))?;
    let valid = matches!(
        magic,
        [0xfe, 0xed, 0xfa, 0xce]
            | [0xce, 0xfa, 0xed, 0xfe]
            | [0xfe, 0xed, 0xfa, 0xcf]
            | [0xcf, 0xfa, 0xed, 0xfe]
            | [0xca, 0xfe, 0xba, 0xbe]
            | [0xbe, 0xba, 0xfe, 0xca]
            | [0xca, 0xfe, 0xba, 0xbf]
            | [0xbf, 0xba, 0xfe, 0xca]
    );
    if !valid {
        return Err("Downloaded update binary is not a valid macOS Mach-O executable".to_string());
    }
    Ok(())
}

/// Verifies that a macOS bundle directory (regardless of directory extension, e.g. a staged
/// `.Mirror.app.update-<pid>` directory) contains `Contents/Info.plist` and a valid Mach-O
/// executable under `Contents/MacOS/`.
#[cfg(any(target_os = "macos", test))]
pub fn verify_macos_app_bundle_contents(bundle_dir: &Path) -> Result<PathBuf, String> {
    if !bundle_dir.is_dir() {
        return Err("Extracted macOS update is not a directory".to_string());
    }
    let plist = bundle_dir.join("Contents").join("Info.plist");
    if !plist.is_file() {
        return Err("Extracted .app bundle is missing Contents/Info.plist".to_string());
    }
    let macos_dir = bundle_dir.join("Contents").join("MacOS");
    if !macos_dir.is_dir() {
        return Err("Extracted .app bundle is missing Contents/MacOS directory".to_string());
    }
    for preferred in ["net-mirror-rust", "Mirror"] {
        let candidate = macos_dir.join(preferred);
        if candidate.is_file() {
            verify_macho_binary(&candidate)?;
            return Ok(candidate);
        }
    }
    let entries =
        std::fs::read_dir(&macos_dir).map_err(|e| format!("Failed to read Contents/MacOS: {e}"))?;
    for entry in entries.flatten() {
        let path = entry.path();
        if path.is_file() && verify_macho_binary(&path).is_ok() {
            return Ok(path);
        }
    }
    Err("No valid macOS Mach-O executable found inside extracted .app bundle".to_string())
}

/// Verifies that an extracted `.app` directory has a `.app` extension, `Contents/Info.plist`,
/// and a valid Mach-O executable under `Contents/MacOS/`.
#[cfg(any(target_os = "macos", test))]
pub fn verify_macos_app_bundle(bundle_dir: &Path) -> Result<PathBuf, String> {
    if !bundle_dir.is_dir() {
        return Err("Extracted macOS update is not a directory".to_string());
    }
    let ext = bundle_dir
        .extension()
        .and_then(|s| s.to_str())
        .unwrap_or_default();
    if !ext.eq_ignore_ascii_case("app") {
        return Err("Extracted macOS update is not a .app bundle".to_string());
    }
    verify_macos_app_bundle_contents(bundle_dir)
}

#[cfg(any(target_os = "macos", test))]
fn find_app_bundle_recursive(root: &Path) -> Option<PathBuf> {
    let entries = std::fs::read_dir(root).ok()?;
    let mut fallback: Option<PathBuf> = None;
    for entry in entries.flatten() {
        let path = entry.path();
        if !path.is_dir() {
            continue;
        }
        let is_app = path
            .extension()
            .and_then(|s| s.to_str())
            .map(|e| e.eq_ignore_ascii_case("app"))
            .unwrap_or(false);
        if is_app {
            let name = path
                .file_name()
                .and_then(|s| s.to_str())
                .unwrap_or_default();
            if name.eq_ignore_ascii_case("Mirror.app") {
                return Some(path);
            }
            if fallback.is_none() {
                fallback = Some(path);
            }
            continue;
        }
        if let Some(found) = find_app_bundle_recursive(&path) {
            return Some(found);
        }
    }
    fallback
}

#[cfg(any(target_os = "macos", test))]
fn format_bundle_swap_error(action: &str, target_bundle: &Path, err: &std::io::Error) -> String {
    let base = format!("{action} '{}': {err}", target_bundle.display());
    if err.kind() == std::io::ErrorKind::PermissionDenied {
        format!(
            "{base}. macOS blocked replacing the app bundle — enable Mirror under System Settings → Privacy & Security → App Management, or download and install the .dmg manually."
        )
    } else {
        base
    }
}

/// Atomically swaps `swap.staged_bundle` into `swap.target_bundle`, restoring from
/// `swap.backup_bundle` if replacing the target fails.
#[cfg(any(target_os = "macos", test))]
pub fn swap_app_bundle_dirs(swap: &BundleSwapPaths) -> Result<(), String> {
    swap_app_bundle_dirs_with(swap, |from, to| std::fs::rename(from, to))
}

#[cfg(any(target_os = "macos", test))]
fn swap_app_bundle_dirs_with<F>(swap: &BundleSwapPaths, mut rename_fn: F) -> Result<(), String>
where
    F: FnMut(&Path, &Path) -> std::io::Result<()>,
{
    if !swap.staged_bundle.is_dir() {
        return Err("Staged macOS .app bundle does not exist".to_string());
    }
    if swap.backup_bundle.exists() {
        let _ = std::fs::remove_dir_all(&swap.backup_bundle);
    }

    let had_target = swap.target_bundle.exists();
    if had_target {
        if let Err(e) = rename_fn(&swap.target_bundle, &swap.backup_bundle) {
            let _ = std::fs::remove_dir_all(&swap.staged_bundle);
            let _ = std::fs::remove_dir_all(&swap.backup_bundle);
            return Err(format_bundle_swap_error(
                "Failed to move existing bundle aside",
                &swap.target_bundle,
                &e,
            ));
        }
    }

    if let Err(e) = rename_fn(&swap.staged_bundle, &swap.target_bundle) {
        if had_target {
            let _ = std::fs::rename(&swap.backup_bundle, &swap.target_bundle);
        }
        let _ = std::fs::remove_dir_all(&swap.staged_bundle);
        if swap.target_bundle.exists() && swap.backup_bundle.exists() {
            let _ = std::fs::remove_dir_all(&swap.backup_bundle);
        }
        return Err(format_bundle_swap_error(
            "Failed to swap updated bundle into",
            &swap.target_bundle,
            &e,
        ));
    }

    if had_target {
        let _ = std::fs::remove_dir_all(&swap.backup_bundle);
    }
    Ok(())
}

/// Verifies a staged sibling bundle directory (whose filename is `.Mirror.app.update-<pid>`)
/// and atomically swaps it into `swap.target_bundle`, refreshing LaunchServices on macOS.
#[cfg(any(target_os = "macos", test))]
pub fn verify_staged_and_swap_bundle(swap: &BundleSwapPaths) -> Result<(), String> {
    if let Err(e) = verify_macos_app_bundle_contents(&swap.staged_bundle) {
        let _ = std::fs::remove_dir_all(&swap.staged_bundle);
        return Err(e);
    }

    swap_app_bundle_dirs(swap)?;

    #[cfg(target_os = "macos")]
    {
        let _ = std::process::Command::new("/usr/bin/touch")
            .arg(&swap.target_bundle)
            .status();
    }

    Ok(())
}

#[cfg(target_os = "macos")]
fn detect_writable_macos_bundle() -> Option<PathBuf> {
    let exe = std::env::current_exe().ok()?;
    let canonical = exe.canonicalize().unwrap_or(exe);
    if is_macos_app_translocated(&canonical) {
        return None;
    }
    let bundle = macos_app_bundle_from_exe(&canonical)?;
    if std::fs::metadata(&bundle)
        .map(|m| m.permissions().readonly())
        .unwrap_or(true)
    {
        return None;
    }
    let parent = bundle.parent()?;
    if dir_is_writable(parent) {
        Some(bundle)
    } else {
        None
    }
}

#[cfg(target_os = "macos")]
fn extract_macos_app_bundle(asset_path: &Path, work_dir: &Path) -> Result<PathBuf, String> {
    std::fs::create_dir_all(work_dir)
        .map_err(|e| format!("Failed to create temporary extraction directory: {e}"))?;

    let status = std::process::Command::new("/usr/bin/tar")
        .arg("-xzf")
        .arg(asset_path)
        .arg("-C")
        .arg(work_dir)
        .status()
        .or_else(|_| {
            std::process::Command::new("tar")
                .arg("-xzf")
                .arg(asset_path)
                .arg("-C")
                .arg(work_dir)
                .status()
        })
        .map_err(|e| format!("Failed to run tar: {e}"))?;
    if !status.success() {
        return Err("Failed to extract macOS release archive".to_string());
    }

    let app_bundle = find_app_bundle_recursive(work_dir)
        .ok_or_else(|| "Mirror.app bundle not found inside release archive".to_string())?;
    verify_macos_app_bundle(&app_bundle)?;
    Ok(app_bundle)
}

#[cfg(target_os = "macos")]
fn stage_and_replace_macos_bundle(
    extracted_app: &Path,
    target_bundle: &Path,
) -> Result<(), String> {
    verify_macos_app_bundle(extracted_app)?;
    let swap = compute_bundle_swap_paths(target_bundle, std::process::id())?;
    if swap.staged_bundle.exists() {
        let _ = std::fs::remove_dir_all(&swap.staged_bundle);
    }

    // Use `ditto` to preserve symlinks, bundle metadata, and permissions cleanly across volumes.
    let ditto_ok = std::process::Command::new("/usr/bin/ditto")
        .arg(extracted_app)
        .arg(&swap.staged_bundle)
        .status()
        .map(|s| s.success())
        .unwrap_or(false);

    let copied = if ditto_ok {
        true
    } else {
        // Clean any partial directory created by ditto so `cp -pR` doesn't nest Mirror.app inside it.
        if swap.staged_bundle.exists() {
            let _ = std::fs::remove_dir_all(&swap.staged_bundle);
        }
        std::process::Command::new("/bin/cp")
            .arg("-pR")
            .arg(extracted_app)
            .arg(&swap.staged_bundle)
            .status()
            .map(|s| s.success())
            .unwrap_or(false)
    };

    if !copied {
        let _ = std::fs::remove_dir_all(&swap.staged_bundle);
        return Err("Failed to stage updated Mirror.app bundle".to_string());
    }

    // Best-effort clear Gatekeeper quarantine xattr on the staged bundle before swap.
    let _ = std::process::Command::new("/usr/bin/xattr")
        .args(["-dr", "com.apple.quarantine"])
        .arg(&swap.staged_bundle)
        .status();

    verify_staged_and_swap_bundle(&swap)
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

#[allow(clippy::too_many_arguments)]
pub async fn download_and_install_update(
    app: &AppHandle,
    pending_state: &PendingUpdateState,
    current_version: &str,
    latest_version: &str,
    download_url: &str,
    file_name: &str,
    expected_sha256: Option<&str>,
    staging_dir: PathBuf,
) -> Result<InstalledUpdate, String> {
    let _in_flight_guard = DownloadInFlightGuard::try_acquire(&pending_state.download_in_flight)?;
    validate_update_download_url(download_url)?;
    let expected_hash = match expected_sha256.map(str::trim).filter(|s| !s.is_empty()) {
        Some(raw) => Some(
            normalize_sha256(Some(raw))
                .ok_or_else(|| "Invalid expected SHA-256 digest".to_string())?,
        ),
        None => None,
    };
    let safe_name = sanitize_update_filename(file_name)?;
    tokio::fs::create_dir_all(&staging_dir)
        .await
        .map_err(|e| format!("Failed to create updates directory: {e}"))?;

    let final_asset_path = staging_dir.join(&safe_name);
    let part_path = staging_dir.join(format!("{safe_name}.{}.part", uuid::Uuid::new_v4().simple()));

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
    let mut hasher = Sha256::new();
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
        hasher.update(&chunk);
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

    if let Err(e) = file.flush().await {
        drop(file);
        let _ = tokio::fs::remove_file(&part_path).await;
        return Err(format!("Failed to flush update file: {e}"));
    }
    drop(file);

    if let Some(expected) = total_bytes {
        if downloaded != expected {
            let _ = tokio::fs::remove_file(&part_path).await;
            return Err(format!(
                "Downloaded update size mismatch: expected {expected} bytes, got {downloaded} bytes"
            ));
        }
    }

    if let Some(expected) = expected_hash {
        let computed = hex::encode(hasher.finalize());
        if computed != expected {
            let _ = tokio::fs::remove_file(&part_path).await;
            return Err(format!(
                "Downloaded update checksum verification failed (expected {expected}, got {computed})"
            ));
        }
    }

    if let Err(e) = tokio::fs::rename(&part_path, &final_asset_path).await {
        let _ = tokio::fs::remove_file(&part_path).await;
        return Err(format!("Failed to finalize downloaded update: {e}"));
    }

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
                    (LinuxInstallKind::WritableBinary, Some(target_exe))
                        if is_extractable_linux_update_asset(&safe_name_clone) =>
                    {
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

    #[cfg(target_os = "macos")]
    {
        let is_app_tar = safe_name.to_ascii_lowercase().ends_with(".app.tar.gz");
        let target_bundle_opt = if is_app_tar {
            detect_writable_macos_bundle()
        } else {
            None
        };

        if let Some(target_bundle) = target_bundle_opt {
            let asset_for_install = final_asset_path.clone();
            let bundle_for_install = target_bundle.clone();
            let ver_clone = clean_ver.clone();

            let (mode, path, message) = tokio::task::spawn_blocking(
                move || -> Result<(String, PathBuf, String), String> {
                    let work_dir = std::env::temp_dir().join(format!(
                        "mirror-update-extract-{}-{}",
                        std::process::id(),
                        chrono::Utc::now().timestamp_millis()
                    ));
                    let res = (|| -> Result<(), String> {
                        let extracted = extract_macos_app_bundle(&asset_for_install, &work_dir)?;
                        stage_and_replace_macos_bundle(&extracted, &bundle_for_install)?;
                        Ok(())
                    })();
                    let _ = std::fs::remove_dir_all(&work_dir);
                    res?;
                    let _ = std::fs::remove_file(&asset_for_install);
                    Ok((
                        "installed".to_string(),
                        bundle_for_install,
                        format!(
                            "Mirror v{ver_clone} installed in the background. Restart whenever you're ready."
                        ),
                    ))
                },
            )
            .await
            .map_err(|e| format!("Update installation task failed: {e}"))??;

            if let Ok(mut guard) = pending_state.inner.lock() {
                *guard = Some(PendingInstall {
                    version: clean_ver.clone(),
                    mode: mode.clone(),
                    launch_path: path.clone(),
                    installer_path: None,
                    apply_on_exit: false,
                });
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
                version: clean_ver,
                mode,
                file_path: path.to_string_lossy().to_string(),
                file_name: safe_name,
                bytes_downloaded: downloaded,
                needs_restart: true,
                message,
            });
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
            version: clean_ver,
            mode: "manual".to_string(),
            file_path: final_asset_path.to_string_lossy().to_string(),
            file_name: safe_name,
            bytes_downloaded: downloaded,
            needs_restart: false,
            message: if is_app_tar {
                "Downloaded update archive. Move Mirror.app to a writable Applications folder to enable in-place updates.".to_string()
            } else {
                "Downloaded disk image. Open it and drag Mirror to Applications to finish upgrading.".to_string()
            },
        });
    }

    #[cfg(not(any(target_os = "linux", target_os = "windows", target_os = "macos")))]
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
        .and_then(|g| g.clone())
        .ok_or_else(|| "No installed update is waiting for restart".to_string())?;

    #[cfg(target_os = "linux")]
    {
        use std::process::Stdio;
        let mut cmd = std::process::Command::new(&pending.launch_path);
        if std::env::var_os("APPIMAGE").is_some()
            || pending
                .launch_path
                .to_string_lossy()
                .to_ascii_lowercase()
                .ends_with(".appimage")
        {
            for var in [
                "APPDIR",
                "APPIMAGE",
                "LD_LIBRARY_PATH",
                "GST_PLUGIN_PATH",
                "LD_PRELOAD",
            ] {
                cmd.env_remove(var);
            }
        }
        cmd.stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null());
        cmd.spawn()
            .map_err(|e| format!("Failed to launch updated Mirror: {e}"))?;
        if let Ok(mut guard) = pending_state.inner.lock() {
            *guard = None;
        }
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
            if let Ok(mut guard) = pending_state.inner.lock() {
                *guard = None;
            }
            let handle = app.clone();
            std::thread::spawn(move || {
                std::thread::sleep(Duration::from_millis(120));
                handle.exit(0);
            });
            return Ok(());
        }
        return Err("Staged Windows installer was not found".to_string());
    }

    #[cfg(target_os = "macos")]
    {
        use std::process::Stdio;
        let pid = std::process::id().to_string();
        let app_path = pending.launch_path.to_string_lossy().to_string();
        // Wait briefly for this process to exit (flushing SQLite/cast) before relaunching the swapped .app bundle.
        std::process::Command::new("/bin/sh")
            .args([
                "-c",
                "pid=\"$1\"; app=\"$2\"; i=0; while kill -0 \"$pid\" 2>/dev/null && [ \"$i\" -lt 100 ]; do sleep 0.1; i=$((i + 1)); done; /usr/bin/open -n \"$app\"",
                "--",
                &pid,
                &app_path,
            ])
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .spawn()
            .map_err(|e| format!("Failed to schedule macOS relaunch: {e}"))?;
        if let Ok(mut guard) = pending_state.inner.lock() {
            *guard = None;
        }
        let handle = app.clone();
        std::thread::spawn(move || {
            std::thread::sleep(Duration::from_millis(120));
            handle.exit(0);
        });
        return Ok(());
    }

    #[cfg(not(any(target_os = "linux", target_os = "windows", target_os = "macos")))]
    {
        let _ = (app, pending);
        Err("Automatic restart is not supported on this platform".to_string())
    }
}

pub fn validate_update_path_in_dir(
    file_path: &str,
    updates_dir: &Path,
) -> Result<PathBuf, String> {
    let canonical_updates_dir = updates_dir
        .canonicalize()
        .map_err(|_| "Updates directory does not exist".to_string())?;
    let raw_path = Path::new(file_path);
    if !raw_path.exists() {
        return Err("Downloaded update file no longer exists".to_string());
    }
    let canonical_file = raw_path
        .canonicalize()
        .map_err(|_| "Downloaded update file no longer exists".to_string())?;
    if !canonical_file.starts_with(&canonical_updates_dir)
        || canonical_file == canonical_updates_dir
    {
        return Err("Refusing to open path outside the updates directory".to_string());
    }
    if !canonical_file.is_file() {
        return Err("Downloaded update path must be a file".to_string());
    }
    Ok(canonical_file)
}

#[cfg(target_os = "windows")]
fn windows_launch_path(canonical: &Path) -> String {
    let s = canonical.to_string_lossy();
    if let Some(stripped) = s.strip_prefix(r"\\?\UNC\") {
        format!(r"\\{stripped}")
    } else if let Some(stripped) = s.strip_prefix(r"\\?\") {
        stripped.to_string()
    } else {
        s.into_owned()
    }
}

pub fn open_downloaded_update(
    updates_dir: &Path,
    file_path: &str,
    open_folder: bool,
) -> Result<(), String> {
    let canonical_file = validate_update_path_in_dir(file_path, updates_dir)?;

    #[cfg(target_os = "windows")]
    {
        let launch_target = windows_launch_path(&canonical_file);
        if open_folder {
            std::process::Command::new("explorer.exe")
                .arg(format!("/select,{launch_target}"))
                .spawn()
                .map_err(|e| format!("Failed to open Explorer: {e}"))?;
        } else {
            std::process::Command::new("rundll32.exe")
                .args(["url.dll,FileProtocolHandler", &launch_target])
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
        cmd.arg(&canonical_file)
            .spawn()
            .map_err(|e| format!("Failed to open update: {e}"))?;
        return Ok(());
    }

    #[cfg(target_os = "linux")]
    {
        if open_folder {
            let parent = canonical_file.parent().unwrap_or(&canonical_file);
            std::process::Command::new("xdg-open")
                .arg(parent)
                .spawn()
                .map_err(|e| format!("Failed to open updates folder: {e}"))?;
        } else {
            std::process::Command::new("xdg-open")
                .arg(&canonical_file)
                .spawn()
                .map_err(|e| format!("Failed to open update package: {e}"))?;
        }
        Ok(())
    }

    #[cfg(not(any(target_os = "windows", target_os = "macos", target_os = "linux")))]
    {
        let _ = (canonical_file, open_folder);
        Err("Opening downloaded updates is not supported on this platform".to_string())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_macos_app_bundle_from_exe() {
        let bundled = Path::new("/Applications/Mirror.app/Contents/MacOS/net-mirror-rust");
        assert_eq!(
            macos_app_bundle_from_exe(bundled),
            Some(PathBuf::from("/Applications/Mirror.app"))
        );

        let user_app = Path::new("/Users/alice/Applications/Mirror.app/Contents/MacOS/Mirror");
        assert_eq!(
            macos_app_bundle_from_exe(user_app),
            Some(PathBuf::from("/Users/alice/Applications/Mirror.app"))
        );

        let dev_bin = Path::new("/Users/alice/code/mirror/target/debug/net-mirror-rust");
        assert_eq!(macos_app_bundle_from_exe(dev_bin), None);
    }

    #[test]
    fn test_compute_bundle_swap_paths() {
        let target = Path::new("/Applications/Mirror.app");
        let swap = compute_bundle_swap_paths(target, 4242).unwrap();
        assert_eq!(swap.parent_dir, PathBuf::from("/Applications"));
        assert_eq!(
            swap.target_bundle,
            PathBuf::from("/Applications/Mirror.app")
        );
        assert_eq!(
            swap.staged_bundle,
            PathBuf::from("/Applications/.Mirror.app.update-4242")
        );
        assert_eq!(
            swap.backup_bundle,
            PathBuf::from("/Applications/.Mirror.app.backup-4242")
        );

        assert!(compute_bundle_swap_paths(Path::new("/Applications/not-an-app"), 1).is_err());
    }

    #[test]
    fn test_verify_macho_and_macos_app_bundle() {
        let base = std::env::temp_dir().join(format!(
            "mirror-macos-bundle-test-{}-{}",
            std::process::id(),
            uuid::Uuid::new_v4()
        ));
        let app_dir = base.join("Mirror.app");
        let contents = app_dir.join("Contents");
        let macos = contents.join("MacOS");
        std::fs::create_dir_all(&macos).unwrap();

        // Missing Info.plist fails
        assert!(verify_macos_app_bundle(&app_dir).is_err());

        std::fs::write(contents.join("Info.plist"), b"<plist/>").unwrap();
        let bin = macos.join("net-mirror-rust");

        // Linux ELF binary rejected
        std::fs::write(&bin, b"\x7fELF\x02\x01\x01\x00").unwrap();
        assert!(verify_macho_binary(&bin).is_err());
        assert!(verify_macos_app_bundle(&app_dir).is_err());

        // Universal Fat Mach-O header accepted
        std::fs::write(&bin, [0xca, 0xfe, 0xba, 0xbe, 0x00, 0x00, 0x00, 0x02]).unwrap();
        assert!(verify_macho_binary(&bin).is_ok());
        assert_eq!(verify_macos_app_bundle(&app_dir).unwrap(), bin);

        // 64-bit little-endian Mach-O header accepted
        std::fs::write(&bin, [0xcf, 0xfa, 0xed, 0xfe, 0x0c, 0x00, 0x00, 0x01]).unwrap();
        assert!(verify_macho_binary(&bin).is_ok());

        // Recursive finder locates Mirror.app
        assert_eq!(find_app_bundle_recursive(&base), Some(app_dir));

        let _ = std::fs::remove_dir_all(&base);
    }

    #[test]
    fn test_swap_app_bundle_dirs_replaces_target_and_cleans_backup() {
        let base = std::env::temp_dir().join(format!(
            "mirror-macos-swap-test-{}-{}",
            std::process::id(),
            uuid::Uuid::new_v4()
        ));
        let target = base.join("Mirror.app");
        let swap = compute_bundle_swap_paths(&target, 99).unwrap();

        std::fs::create_dir_all(target.join("Contents")).unwrap();
        std::fs::write(target.join("Contents/version.txt"), b"old").unwrap();

        std::fs::create_dir_all(swap.staged_bundle.join("Contents")).unwrap();
        std::fs::write(swap.staged_bundle.join("Contents/version.txt"), b"new").unwrap();

        swap_app_bundle_dirs(&swap).unwrap();

        assert_eq!(
            std::fs::read_to_string(target.join("Contents/version.txt")).unwrap(),
            "new"
        );
        assert!(!swap.staged_bundle.exists());
        assert!(!swap.backup_bundle.exists());

        let _ = std::fs::remove_dir_all(&base);
    }

    #[test]
    fn test_is_macos_app_translocated() {
        assert!(is_macos_app_translocated(Path::new(
            "/private/var/folders/ab/cd/T/AppTranslocation/1234-5678/d/Mirror.app/Contents/MacOS/net-mirror-rust"
        )));
        assert!(!is_macos_app_translocated(Path::new(
            "/Applications/Mirror.app/Contents/MacOS/net-mirror-rust"
        )));
        assert!(!is_macos_app_translocated(Path::new(
            "/Users/alice/Applications/Mirror.app/Contents/MacOS/net-mirror-rust"
        )));
    }

    #[test]
    fn test_swap_app_bundle_dirs_rolls_back_on_swap_failure() {
        let base = std::env::temp_dir().join(format!(
            "mirror-macos-rollback-test-{}-{}",
            std::process::id(),
            uuid::Uuid::new_v4()
        ));
        let target = base.join("Mirror.app");
        let swap = compute_bundle_swap_paths(&target, 77).unwrap();

        std::fs::create_dir_all(target.join("Contents")).unwrap();
        std::fs::write(target.join("Contents/version.txt"), b"old").unwrap();

        std::fs::create_dir_all(swap.staged_bundle.join("Contents")).unwrap();
        std::fs::write(swap.staged_bundle.join("Contents/version.txt"), b"new").unwrap();

        let mut call_idx = 0usize;
        let res = swap_app_bundle_dirs_with(&swap, |from, to| {
            call_idx += 1;
            if call_idx == 1 {
                std::fs::rename(from, to)
            } else {
                Err(std::io::Error::new(
                    std::io::ErrorKind::PermissionDenied,
                    "simulated swap failure",
                ))
            }
        });

        assert!(res.is_err());
        let err_msg = res.unwrap_err();
        assert!(err_msg.contains("App Management"));
        assert!(err_msg.contains(".dmg"));
        // Original bundle must be restored intact, and staged/backup cleaned up
        assert_eq!(
            std::fs::read_to_string(target.join("Contents/version.txt")).unwrap(),
            "old"
        );
        assert!(!swap.staged_bundle.exists());
        assert!(!swap.backup_bundle.exists());

        let _ = std::fs::remove_dir_all(&base);
    }

    #[test]
    fn test_staged_bundle_contents_verification_and_full_swap() {
        let base = std::env::temp_dir().join(format!(
            "mirror-macos-staged-verify-test-{}-{}",
            std::process::id(),
            uuid::Uuid::new_v4()
        ));
        let target = base.join("Mirror.app");
        let swap = compute_bundle_swap_paths(&target, 4242).unwrap();

        // Populate existing Mirror.app
        let old_macos = target.join("Contents").join("MacOS");
        std::fs::create_dir_all(&old_macos).unwrap();
        std::fs::write(target.join("Contents/Info.plist"), b"<plist>old</plist>").unwrap();
        std::fs::write(
            old_macos.join("net-mirror-rust"),
            [0xcf, 0xfa, 0xed, 0xfe, 0x0c, 0x00, 0x00, 0x01],
        )
        .unwrap();

        // Populate staged sibling directory (.Mirror.app.update-4242 — note non-.app extension)
        let staged_macos = swap.staged_bundle.join("Contents").join("MacOS");
        std::fs::create_dir_all(&staged_macos).unwrap();
        std::fs::write(
            swap.staged_bundle.join("Contents/Info.plist"),
            b"<plist>new</plist>",
        )
        .unwrap();
        let staged_bin = staged_macos.join("net-mirror-rust");
        std::fs::write(
            &staged_bin,
            [0xca, 0xfe, 0xba, 0xbe, 0x00, 0x00, 0x00, 0x02],
        )
        .unwrap();

        // verify_macos_app_bundle rejects the non-.app staged directory name,
        // while verify_macos_app_bundle_contents validates its internal Mach-O + Info.plist.
        assert!(verify_macos_app_bundle(&swap.staged_bundle).is_err());
        assert_eq!(
            verify_macos_app_bundle_contents(&swap.staged_bundle).unwrap(),
            staged_bin
        );

        // Full staged-verify + atomic swap succeeds cleanly
        verify_staged_and_swap_bundle(&swap).unwrap();

        assert_eq!(
            std::fs::read_to_string(target.join("Contents/Info.plist")).unwrap(),
            "<plist>new</plist>"
        );
        assert!(verify_macos_app_bundle(&target).is_ok());
        assert!(!swap.staged_bundle.exists());
        assert!(!swap.backup_bundle.exists());

        let _ = std::fs::remove_dir_all(&base);
    }

    #[test]
    fn test_swap_permission_denied_on_move_aside_cleans_staged_and_guides_user() {
        let base = std::env::temp_dir().join(format!(
            "mirror-macos-eperm-test-{}-{}",
            std::process::id(),
            uuid::Uuid::new_v4()
        ));
        let target = base.join("Mirror.app");
        let swap = compute_bundle_swap_paths(&target, 88).unwrap();

        std::fs::create_dir_all(target.join("Contents")).unwrap();
        std::fs::write(target.join("Contents/version.txt"), b"old").unwrap();

        std::fs::create_dir_all(swap.staged_bundle.join("Contents")).unwrap();
        std::fs::write(swap.staged_bundle.join("Contents/version.txt"), b"new").unwrap();

        let err = swap_app_bundle_dirs_with(&swap, |_from, _to| {
            Err(std::io::Error::new(
                std::io::ErrorKind::PermissionDenied,
                "Operation not permitted",
            ))
        })
        .unwrap_err();

        assert!(err.contains("App Management"));
        assert!(err.contains(".dmg"));
        assert_eq!(
            std::fs::read_to_string(target.join("Contents/version.txt")).unwrap(),
            "old"
        );
        assert!(!swap.staged_bundle.exists());
        assert!(!swap.backup_bundle.exists());

        let _ = std::fs::remove_dir_all(&base);
    }

    #[test]
    fn test_download_in_flight_guard_blocks_concurrent_downloads() {
        let state = PendingUpdateState::default();
        let guard = DownloadInFlightGuard::try_acquire(&state.download_in_flight)
            .expect("first acquire succeeds");
        assert!(DownloadInFlightGuard::try_acquire(&state.download_in_flight).is_err());
        drop(guard);
        assert!(DownloadInFlightGuard::try_acquire(&state.download_in_flight).is_ok());
    }

    #[test]
    fn test_validate_update_path_in_dir_enforces_containment() {
        let base = std::env::temp_dir().join(format!(
            "mirror-open-update-test-{}-{}",
            std::process::id(),
            uuid::Uuid::new_v4()
        ));
        let updates_dir = base.join("updates");
        std::fs::create_dir_all(&updates_dir).unwrap();

        let inside = updates_dir.join("Mirror_0.3.4_amd64.deb");
        std::fs::write(&inside, b"deb-bytes").unwrap();

        let outside = base.join("outside.sh");
        std::fs::write(&outside, b"#!/bin/sh").unwrap();

        let validated =
            validate_update_path_in_dir(&inside.to_string_lossy(), &updates_dir).unwrap();
        assert_eq!(validated, inside.canonicalize().unwrap());

        assert!(validate_update_path_in_dir(&outside.to_string_lossy(), &updates_dir).is_err());
        assert!(
            validate_update_path_in_dir(&updates_dir.to_string_lossy(), &updates_dir).is_err()
        );
        let traversal = updates_dir.join("..").join("outside.sh");
        assert!(validate_update_path_in_dir(&traversal.to_string_lossy(), &updates_dir).is_err());

        #[cfg(unix)]
        {
            let link = updates_dir.join("escape.deb");
            std::os::unix::fs::symlink(&outside, &link).unwrap();
            assert!(validate_update_path_in_dir(&link.to_string_lossy(), &updates_dir).is_err());
        }

        let _ = std::fs::remove_dir_all(&base);
    }

    #[test]
    fn test_linux_extractable_asset_and_deleted_suffix_helpers() {
        assert!(is_extractable_linux_update_asset("Mirror_0.3.4_amd64.tar.gz"));
        assert!(is_extractable_linux_update_asset("Mirror_0.3.4_amd64.tgz"));
        assert!(is_extractable_linux_update_asset("Mirror_0.3.4_amd64.AppImage"));
        assert!(is_extractable_linux_update_asset("Mirror_0.3.4_amd64.deb"));
        assert!(!is_extractable_linux_update_asset("Mirror_0.3.4_x86_64.rpm"));
        assert!(!is_extractable_linux_update_asset("Mirror_0.3.4_universal.app.tar.gz"));
        assert!(!is_extractable_linux_update_asset("Mirror_0.3.4_x64-setup.exe"));

        assert_eq!(
            strip_linux_deleted_exe_suffix(PathBuf::from("/home/u/.local/bin/mirror (deleted)")),
            PathBuf::from("/home/u/.local/bin/mirror")
        );
        assert_eq!(
            strip_linux_deleted_exe_suffix(PathBuf::from("/home/u/.local/bin/mirror")),
            PathBuf::from("/home/u/.local/bin/mirror")
        );
    }
}
