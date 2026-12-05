use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::time::{Duration, Instant};

use futures_util::StreamExt;
use serde::{Deserialize, Serialize};
use tauri::{AppHandle, Emitter};
use tokio::io::AsyncWriteExt;

pub const GITHUB_REPO: &str = "devxsaurav/mirror";
pub const UPDATE_MANIFEST_BRANCH: &str = "releases-meta";
pub const UPDATE_MANIFEST_PATH: &str = "updates.json";

#[derive(Debug, Default)]
pub struct PendingUpdateState {
    pub inner: Mutex<Option<PendingInstall>>,
}

#[derive(Debug, Clone)]
pub struct PendingInstall {
    pub version: String,
    pub mode: String, // "installed" | "staged_windows" | "manual"
    pub launch_path: PathBuf,
    pub installer_path: Option<PathBuf>,
    pub apply_on_exit: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UpdateInfo {
    pub current_version: String,
    pub latest_version: String,
    pub update_available: bool,
    pub release_name: String,
    pub release_notes: String,
    pub release_url: String,
    pub published_at: String,
    pub asset_name: Option<String>,
    pub asset_url: Option<String>,
    pub asset_size: Option<u64>,
    pub can_install_in_place: bool,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct UpdateDownloadProgress {
    pub stage: String, // "downloading" | "installing" | "ready"
    pub file_name: String,
    pub downloaded_bytes: u64,
    pub total_bytes: Option<u64>,
    pub progress: f64,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct InstalledUpdate {
    pub version: String,
    pub mode: String, // "installed" | "staged_windows" | "manual"
    pub file_path: String,
    pub file_name: String,
    pub bytes_downloaded: u64,
    pub needs_restart: bool,
    pub message: String,
}

#[derive(Debug, Deserialize)]
struct GithubRelease {
    #[serde(default)]
    tag_name: String,
    #[serde(default)]
    name: Option<String>,
    #[serde(default)]
    body: Option<String>,
    #[serde(default)]
    html_url: String,
    #[serde(default)]
    published_at: Option<String>,
    #[serde(default)]
    draft: bool,
    #[serde(default)]
    prerelease: bool,
    #[serde(default)]
    assets: Vec<GithubAsset>,
}

#[derive(Debug, Clone, Deserialize)]
struct GithubAsset {
    name: String,
    browser_download_url: String,
    #[serde(default)]
    size: u64,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct UpdateManifest {
    #[serde(default)]
    clients: UpdateManifestClients,
}

#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase")]
struct UpdateManifestClients {
    #[serde(default)]
    desktop: Option<ManifestClientRelease>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct ManifestClientRelease {
    #[serde(default)]
    version: String,
    #[serde(default)]
    tag: String,
    #[serde(default)]
    release_name: Option<String>,
    #[serde(default)]
    release_notes: Option<String>,
    #[serde(default)]
    release_url: String,
    #[serde(default)]
    published_at: Option<String>,
    #[serde(default)]
    assets: Vec<ManifestAsset>,
}

#[derive(Debug, Deserialize)]
struct ManifestAsset {
    name: String,
    url: String,
    #[serde(default)]
    size: u64,
}

#[derive(Debug, Clone, PartialEq, Eq)]
struct SemVer {
    major: u64,
    minor: u64,
    patch: u64,
    pre: Option<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum LinuxInstallKind {
    AppImage,
    WritableBinary,
    SystemPackage,
}

fn version_from_tag(tag: &str) -> String {
    let trimmed = tag.trim();
    let without_scope = ["desktop-", "android-", "tv-"]
        .iter()
        .find_map(|prefix| {
            if trimmed.len() >= prefix.len()
                && trimmed[..prefix.len()].eq_ignore_ascii_case(prefix)
            {
                Some(&trimmed[prefix.len()..])
            } else {
                None
            }
        })
        .unwrap_or(trimmed);
    without_scope.trim_start_matches(['v', 'V']).to_string()
}

fn is_desktop_release_tag(tag: &str) -> bool {
    let lower = tag.trim().to_ascii_lowercase();
    if let Some(rest) = lower.strip_prefix("desktop-") {
        return parse_semver(rest).is_some();
    }
    if lower.starts_with("android-") || lower.starts_with("tv-") {
        return false;
    }
    parse_semver(&lower).is_some()
}

fn parse_semver(raw: &str) -> Option<SemVer> {
    let trimmed = version_from_tag(raw);
    if trimmed.is_empty() {
        return None;
    }
    let without_build = trimmed.split('+').next().unwrap_or(&trimmed);
    let mut parts = without_build.splitn(2, '-');
    let core = parts.next()?;
    let pre = parts.next().filter(|s| !s.is_empty()).map(String::from);

    let nums: Vec<&str> = core.split('.').collect();
    if nums.is_empty() || nums.len() > 3 {
        return None;
    }
    let major = nums.first()?.parse::<u64>().ok()?;
    let minor = nums.get(1).map(|s| s.parse::<u64>()).transpose().ok()?.unwrap_or(0);
    let patch = nums.get(2).map(|s| s.parse::<u64>()).transpose().ok()?.unwrap_or(0);
    Some(SemVer {
        major,
        minor,
        patch,
        pre,
    })
}

pub fn is_newer_version(latest: &str, current: &str) -> bool {
    let (Some(l), Some(c)) = (parse_semver(latest), parse_semver(current)) else {
        return false;
    };
    match (l.major, l.minor, l.patch).cmp(&(c.major, c.minor, c.patch)) {
        std::cmp::Ordering::Greater => true,
        std::cmp::Ordering::Less => false,
        std::cmp::Ordering::Equal => match (&l.pre, &c.pre) {
            (None, Some(_)) => true,
            (Some(_), None) => false,
            (Some(lp), Some(cp)) => lp > cp,
            (None, None) => false,
        },
    }
}

fn asset_arch_matches(name_lower: &str, arch: &str) -> bool {
    let is_arm = name_lower.contains("arm64") || name_lower.contains("aarch64");
    let is_x64 = name_lower.contains("x86_64")
        || name_lower.contains("amd64")
        || name_lower.contains("x64");
    if !is_arm && !is_x64 {
        return true;
    }
    match arch {
        "aarch64" => is_arm,
        "x86_64" => is_x64,
        _ => true,
    }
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
    (LinuxInstallKind::SystemPackage, std::env::current_exe().ok())
}

fn select_asset_for_platform(
    assets: &[GithubAsset],
    os: &str,
    arch: &str,
    linux_kind: LinuxInstallKind,
) -> Option<GithubAsset> {
    let candidates: Vec<&GithubAsset> = assets
        .iter()
        .filter(|a| {
            let n = a.name.to_ascii_lowercase();
            !n.ends_with(".apk")
                && !n.ends_with(".sig")
                && !n.ends_with(".txt")
                && !n.contains("sha256")
                && asset_arch_matches(&n, arch)
        })
        .collect();

    let preferred_suffixes: &[&str] = match os {
        "linux" => match linux_kind {
            LinuxInstallKind::AppImage => &[".appimage", ".tar.gz", ".deb", ".rpm"],
            LinuxInstallKind::WritableBinary => &[".tar.gz", ".appimage", ".deb", ".rpm"],
            LinuxInstallKind::SystemPackage => &[".deb", ".rpm", ".appimage", ".tar.gz"],
        },
        "windows" => &["-setup.exe", ".exe", ".msi", ".zip"],
        "macos" => &[".dmg", ".app.tar.gz"],
        _ => &[],
    };

    for suffix in preferred_suffixes {
        if let Some(found) = candidates
            .iter()
            .find(|a| a.name.to_ascii_lowercase().ends_with(suffix))
        {
            return Some((*found).clone());
        }
    }
    None
}

fn can_install_in_place_for(os: &str, linux_kind: LinuxInstallKind, asset_name: Option<&str>) -> bool {
    let Some(name) = asset_name else {
        return false;
    };
    let lower = name.to_ascii_lowercase();
    match os {
        "linux" => match linux_kind {
            LinuxInstallKind::AppImage => lower.ends_with(".appimage"),
            LinuxInstallKind::WritableBinary => {
                lower.ends_with(".tar.gz") || lower.ends_with(".appimage") || lower.ends_with(".deb")
            }
            LinuxInstallKind::SystemPackage => false,
        },
        "windows" => lower.ends_with(".exe"),
        _ => false,
    }
}

fn parse_release_into_update_info(
    release: GithubRelease,
    current_version: &str,
    os: &str,
    arch: &str,
    linux_kind: LinuxInstallKind,
) -> UpdateInfo {
    let latest_version = version_from_tag(&release.tag_name);
    let selected = select_asset_for_platform(&release.assets, os, arch, linux_kind);
    let update_available = selected.is_some() && is_newer_version(&latest_version, current_version);
    let release_name = release
        .name
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| format!("v{latest_version}"));
    let release_url = if release.html_url.trim().is_empty() {
        format!("https://github.com/{GITHUB_REPO}/releases")
    } else {
        release.html_url
    };
    let asset_name = selected.as_ref().map(|a| a.name.clone());
    let can_install_in_place = can_install_in_place_for(os, linux_kind, asset_name.as_deref());

    UpdateInfo {
        current_version: current_version.to_string(),
        latest_version,
        update_available,
        release_name,
        release_notes: release.body.unwrap_or_default(),
        release_url,
        published_at: release.published_at.unwrap_or_default(),
        asset_name,
        asset_url: selected.as_ref().map(|a| a.browser_download_url.clone()),
        asset_size: selected.as_ref().map(|a| a.size),
        can_install_in_place,
    }
}

fn up_to_date_info(current_version: &str) -> UpdateInfo {
    UpdateInfo {
        current_version: current_version.to_string(),
        latest_version: current_version.to_string(),
        update_available: false,
        release_name: format!("v{current_version}"),
        release_notes: String::new(),
        release_url: format!("https://github.com/{GITHUB_REPO}/releases"),
        published_at: String::new(),
        asset_name: None,
        asset_url: None,
        asset_size: None,
        can_install_in_place: false,
    }
}

fn parse_manifest_into_update_info(
    raw_json: &str,
    current_version: &str,
    os: &str,
    arch: &str,
    linux_kind: LinuxInstallKind,
) -> Option<UpdateInfo> {
    let manifest: UpdateManifest = serde_json::from_str(raw_json).ok()?;
    let entry = manifest.clients.desktop?;
    let raw_version = if !entry.version.trim().is_empty() {
        entry.version
    } else {
        entry.tag
    };
    let latest_version = version_from_tag(&raw_version);
    if parse_semver(&latest_version).is_none() {
        return None;
    }
    let release = GithubRelease {
        tag_name: latest_version,
        name: entry.release_name,
        body: entry.release_notes,
        html_url: entry.release_url,
        published_at: entry.published_at,
        draft: false,
        prerelease: false,
        assets: entry
            .assets
            .into_iter()
            .map(|a| GithubAsset {
                name: a.name,
                browser_download_url: a.url,
                size: a.size,
            })
            .collect(),
    };
    Some(parse_release_into_update_info(
        release,
        current_version,
        os,
        arch,
        linux_kind,
    ))
}

fn select_best_desktop_release(
    releases: Vec<GithubRelease>,
    current_version: &str,
    os: &str,
    arch: &str,
    linux_kind: LinuxInstallKind,
) -> UpdateInfo {
    let mut best: Option<(String, GithubRelease)> = None;
    for release in releases {
        if release.draft || release.prerelease {
            continue;
        }
        if !is_desktop_release_tag(&release.tag_name) {
            continue;
        }
        if select_asset_for_platform(&release.assets, os, arch, linux_kind).is_none() {
            continue;
        }
        let ver = version_from_tag(&release.tag_name);
        let replace = match &best {
            None => true,
            Some((best_ver, _)) => is_newer_version(&ver, best_ver),
        };
        if replace {
            best = Some((ver, release));
        }
    }

    match best {
        Some((_, release)) => {
            parse_release_into_update_info(release, current_version, os, arch, linux_kind)
        }
        None => up_to_date_info(current_version),
    }
}

pub fn sanitize_update_filename(name: &str) -> Result<String, String> {
    let trimmed = name.trim();
    if trimmed.is_empty() {
        return Err("Empty update file name".to_string());
    }
    let base = Path::new(trimmed)
        .file_name()
        .and_then(|s| s.to_str())
        .ok_or_else(|| "Invalid update file name".to_string())?;
    if base.is_empty() || base == "." || base == ".." || base.contains('/') || base.contains('\\') {
        return Err("Unsafe update file name".to_string());
    }
    Ok(base.to_string())
}

fn build_http_client(current_version: &str) -> Result<reqwest::Client, String> {
    reqwest::Client::builder()
        .user_agent(format!("Mirror-Desktop/{current_version}"))
        .connect_timeout(Duration::from_secs(12))
        .timeout(Duration::from_secs(60 * 15))
        .build()
        .map_err(|e| format!("Failed to initialize HTTP client: {e}"))
}

pub async fn check_for_updates(current_version: &str) -> Result<UpdateInfo, String> {
    let client = build_http_client(current_version)?;
    let (linux_kind, _) = detect_linux_install_kind();

    // Primary: static per-client manifest on the releases-meta branch (no GitHub API rate limit
    // and unaffected by other clients' release cadence).
    let manifest_url = format!(
        "https://raw.githubusercontent.com/{GITHUB_REPO}/{UPDATE_MANIFEST_BRANCH}/{UPDATE_MANIFEST_PATH}"
    );
    if let Ok(resp) = client
        .get(&manifest_url)
        .header("Accept", "application/json")
        .send()
        .await
    {
        if resp.status().is_success() {
            if let Ok(body) = resp.text().await {
                if let Some(info) = parse_manifest_into_update_info(
                    &body,
                    current_version,
                    std::env::consts::OS,
                    std::env::consts::ARCH,
                    linux_kind,
                ) {
                    return Ok(info);
                }
            }
        }
    }

    // Fallback: GitHub Releases API filtered to desktop-v* or legacy v* releases with desktop assets.
    let url = format!("https://api.github.com/repos/{GITHUB_REPO}/releases?per_page=30");
    let resp = client
        .get(&url)
        .header("Accept", "application/vnd.github+json")
        .header("X-GitHub-Api-Version", "2022-11-28")
        .send()
        .await
        .map_err(|e| format!("Could not reach GitHub Releases: {e}"))?;

    if resp.status() == reqwest::StatusCode::NOT_FOUND {
        return Ok(up_to_date_info(current_version));
    }

    if !resp.status().is_success() {
        return Err(format!(
            "GitHub Releases returned HTTP {}",
            resp.status().as_u16()
        ));
    }

    let releases: Vec<GithubRelease> = resp
        .json()
        .await
        .map_err(|e| format!("Failed to parse GitHub Releases metadata: {e}"))?;

    Ok(select_best_desktop_release(
        releases,
        current_version,
        std::env::consts::OS,
        std::env::consts::ARCH,
        linux_kind,
    ))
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
                return Err("Unable to unpack .deb archive (dpkg-deb/bsdtar/ar unavailable)".to_string());
            }
            let data_tar = std::fs::read_dir(work_dir)
                .ok()
                .and_then(|rd| {
                    rd.flatten()
                        .map(|e| e.path())
                        .find(|p| {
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

    let client = build_http_client(current_version)?;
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

    let clean_ver = latest_version.trim().trim_start_matches(['v', 'V']).to_string();

    #[cfg(target_os = "linux")]
    {
        let (linux_kind, target_opt) = detect_linux_install_kind();
        let asset_for_install = final_asset_path.clone();
        let safe_name_clone = safe_name.clone();
        let ver_clone = clean_ver.clone();

        let install_result = tokio::task::spawn_blocking(move || -> Result<(String, PathBuf, String), String> {
            match (linux_kind, target_opt) {
                (LinuxInstallKind::AppImage, Some(target_appimage))
                    if safe_name_clone.to_ascii_lowercase().ends_with(".appimage") =>
                {
                    atomic_replace_executable(&asset_for_install, &target_appimage)?;
                    let _ = std::fs::remove_file(&asset_for_install);
                    Ok((
                        "installed".to_string(),
                        target_appimage,
                        format!("Mirror v{ver_clone} installed in the background. Restart whenever you're ready."),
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
                            format!("Mirror v{ver_clone} installed in the background. Restart whenever you're ready."),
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
        })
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

        return Ok(InstalledUpdate {
            version: clean_ver,
            mode,
            file_path: path.to_string_lossy().to_string(),
            file_name: safe_name,
            bytes_downloaded: downloaded,
            needs_restart,
            message,
        });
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
fn spawn_windows_silent_updater(installer: &Path, relaunch_exe: Option<&Path>) -> Result<(), String> {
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
        let pending = pending_state
            .inner
            .lock()
            .ok()
            .and_then(|mut g| g.take());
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
        return Ok(());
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
        return Ok(());
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_semver_comparison() {
        assert!(is_newer_version("0.2.1", "0.2.0"));
        assert!(is_newer_version("v0.3.0", "0.2.9"));
        assert!(is_newer_version("1.0.0", "0.9.9"));
        assert!(is_newer_version("1.0.0", "1.0.0-beta.1"));
        assert!(!is_newer_version("1.0.0-beta.1", "1.0.0"));
        assert!(!is_newer_version("0.2.0", "0.2.0"));
        assert!(!is_newer_version("0.1.9", "0.2.0"));
        assert!(!is_newer_version("invalid", "0.2.0"));
    }

    #[test]
    fn test_select_asset_for_linux_and_windows() {
        let assets = vec![
            GithubAsset {
                name: "Mirror-v0.3.0-android.apk".into(),
                browser_download_url: "https://example.com/app.apk".into(),
                size: 12_000_000,
            },
            GithubAsset {
                name: "Mirror_0.3.0_amd64.deb".into(),
                browser_download_url: "https://example.com/app.deb".into(),
                size: 20_000_000,
            },
            GithubAsset {
                name: "Mirror_0.3.0_linux_x64.tar.gz".into(),
                browser_download_url: "https://example.com/app.tar.gz".into(),
                size: 7_200_000,
            },
            GithubAsset {
                name: "Mirror_0.3.0_amd64.AppImage".into(),
                browser_download_url: "https://example.com/app.AppImage".into(),
                size: 90_000_000,
            },
            GithubAsset {
                name: "Mirror_0.3.0_x64-setup.exe".into(),
                browser_download_url: "https://example.com/setup.exe".into(),
                size: 35_000_000,
            },
            GithubAsset {
                name: "SHA256SUMS.txt".into(),
                browser_download_url: "https://example.com/SHA256SUMS.txt".into(),
                size: 512,
            },
        ];

        // Writable binary prefers fast compact tar.gz
        let linux_bin =
            select_asset_for_platform(&assets, "linux", "x86_64", LinuxInstallKind::WritableBinary)
                .unwrap();
        assert_eq!(linux_bin.name, "Mirror_0.3.0_linux_x64.tar.gz");

        // Running as AppImage prefers .AppImage
        let linux_ai =
            select_asset_for_platform(&assets, "linux", "x86_64", LinuxInstallKind::AppImage)
                .unwrap();
        assert_eq!(linux_ai.name, "Mirror_0.3.0_amd64.AppImage");

        // Windows prefers NSIS setup exe
        let win = select_asset_for_platform(
            &assets,
            "windows",
            "x86_64",
            LinuxInstallKind::SystemPackage,
        )
        .unwrap();
        assert_eq!(win.name, "Mirror_0.3.0_x64-setup.exe");

        // APK-only release yields None for desktop
        let apk_only = vec![assets[0].clone()];
        assert!(select_asset_for_platform(
            &apk_only,
            "linux",
            "x86_64",
            LinuxInstallKind::WritableBinary
        )
        .is_none());
    }

    #[test]
    fn test_sanitize_update_filename() {
        assert_eq!(
            sanitize_update_filename("Mirror_0.3.0_amd64.AppImage").unwrap(),
            "Mirror_0.3.0_amd64.AppImage"
        );
        assert_eq!(
            sanitize_update_filename("../../evil.exe").unwrap(),
            "evil.exe"
        );
        assert!(sanitize_update_filename("").is_err());
        assert!(sanitize_update_filename("..").is_err());
    }

    #[test]
    fn test_scoped_tag_parsing_and_filtering() {
        assert_eq!(version_from_tag("desktop-v0.3.4"), "0.3.4");
        assert_eq!(version_from_tag("v0.3.3"), "0.3.3");
        assert_eq!(version_from_tag("tv-v0.4.0"), "0.4.0");
        assert!(is_desktop_release_tag("desktop-v0.3.4"));
        assert!(is_desktop_release_tag("v0.3.3"));
        assert!(!is_desktop_release_tag("tv-v0.3.4"));
        assert!(!is_desktop_release_tag("android-v0.3.4"));
        assert!(!is_desktop_release_tag("update-manifest"));
    }

    #[test]
    fn test_select_best_desktop_release_ignores_other_clients_and_assetless_tags() {
        let releases = vec![
            GithubRelease {
                tag_name: "tv-v0.3.9".into(),
                name: Some("Mirror TV v0.3.9".into()),
                body: Some("TV hotfix".into()),
                html_url: "https://github.com/devxsaurav/mirror/releases/tag/tv-v0.3.9".into(),
                published_at: None,
                draft: false,
                prerelease: false,
                assets: vec![GithubAsset {
                    name: "Mirror-v0.3.9-tv.apk".into(),
                    browser_download_url: "https://example.com/tv.apk".into(),
                    size: 5_000_000,
                }],
            },
            GithubRelease {
                tag_name: "desktop-v0.3.5".into(),
                name: Some("Mirror Desktop v0.3.5".into()),
                body: Some("Draft".into()),
                html_url: "https://github.com/devxsaurav/mirror/releases/tag/desktop-v0.3.5".into(),
                published_at: None,
                draft: true,
                prerelease: false,
                assets: vec![GithubAsset {
                    name: "Mirror_0.3.5_linux_x64.tar.gz".into(),
                    browser_download_url: "https://example.com/035.tar.gz".into(),
                    size: 7_000_000,
                }],
            },
            GithubRelease {
                tag_name: "desktop-v0.3.4".into(),
                name: Some("Mirror Desktop v0.3.4".into()),
                body: Some("Desktop polish".into()),
                html_url: "https://github.com/devxsaurav/mirror/releases/tag/desktop-v0.3.4".into(),
                published_at: Some("2026-12-06T00:00:00Z".into()),
                draft: false,
                prerelease: false,
                assets: vec![GithubAsset {
                    name: "Mirror_0.3.4_linux_x64.tar.gz".into(),
                    browser_download_url: "https://example.com/034.tar.gz".into(),
                    size: 7_200_000,
                }],
            },
            GithubRelease {
                tag_name: "v0.3.3".into(),
                name: Some("Mirror v0.3.3".into()),
                body: Some("Unified bridge".into()),
                html_url: "https://github.com/devxsaurav/mirror/releases/tag/v0.3.3".into(),
                published_at: None,
                draft: false,
                prerelease: false,
                assets: vec![GithubAsset {
                    name: "Mirror_0.3.3_linux_x64.tar.gz".into(),
                    browser_download_url: "https://example.com/033.tar.gz".into(),
                    size: 7_100_000,
                }],
            },
        ];

        let info = select_best_desktop_release(
            releases,
            "0.3.3",
            "linux",
            "x86_64",
            LinuxInstallKind::WritableBinary,
        );
        assert!(info.update_available);
        assert_eq!(info.latest_version, "0.3.4");
        assert_eq!(info.asset_name.as_deref(), Some("Mirror_0.3.4_linux_x64.tar.gz"));
    }

    #[test]
    fn test_manifest_parsing_and_missing_asset_not_available() {
        let json = r#"{
            "schemaVersion": 1,
            "clients": {
                "desktop": {
                    "version": "0.3.4",
                    "tag": "desktop-v0.3.4",
                    "releaseName": "Mirror Desktop v0.3.4",
                    "releaseNotes": "Desktop fix",
                    "releaseUrl": "https://github.com/devxsaurav/mirror/releases/tag/desktop-v0.3.4",
                    "publishedAt": "2026-12-06T00:00:00Z",
                    "assets": [
                        {
                            "name": "Mirror_0.3.4_x64-setup.exe",
                            "url": "https://example.com/setup.exe",
                            "size": 35000000
                        }
                    ]
                }
            }
        }"#;

        // Windows sees the update
        let win = parse_manifest_into_update_info(
            json,
            "0.3.3",
            "windows",
            "x86_64",
            LinuxInstallKind::SystemPackage,
        )
        .unwrap();
        assert!(win.update_available);
        assert_eq!(win.latest_version, "0.3.4");
        assert_eq!(win.asset_name.as_deref(), Some("Mirror_0.3.4_x64-setup.exe"));

        // Linux has no asset in this manifest entry, so update_available must be false
        let linux = parse_manifest_into_update_info(
            json,
            "0.3.3",
            "linux",
            "x86_64",
            LinuxInstallKind::WritableBinary,
        )
        .unwrap();
        assert!(!linux.update_available);
        assert!(linux.asset_name.is_none());
    }
}
