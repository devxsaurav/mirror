use std::path::{Path, PathBuf};
use std::time::{Duration, Instant};

use futures_util::StreamExt;
use serde::{Deserialize, Serialize};
use tauri::{AppHandle, Emitter};
use tokio::io::AsyncWriteExt;

pub const GITHUB_REPO: &str = "ksaurav24/mirror";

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
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct UpdateDownloadProgress {
    pub file_name: String,
    pub downloaded_bytes: u64,
    pub total_bytes: Option<u64>,
    pub progress: f64,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct DownloadedUpdate {
    pub file_path: String,
    pub file_name: String,
    pub bytes_downloaded: u64,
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
    assets: Vec<GithubAsset>,
}

#[derive(Debug, Clone, Deserialize)]
struct GithubAsset {
    name: String,
    browser_download_url: String,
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

fn parse_semver(raw: &str) -> Option<SemVer> {
    let trimmed = raw.trim().trim_start_matches(['v', 'V']);
    if trimmed.is_empty() {
        return None;
    }
    let without_build = trimmed.split('+').next().unwrap_or(trimmed);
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
            (None, Some(_)) => true,       // stable release > prerelease
            (Some(_), None) => false,      // prerelease < stable release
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

fn select_asset_for_platform(
    assets: &[GithubAsset],
    os: &str,
    arch: &str,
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
        "linux" => &[".appimage", ".deb", ".rpm", ".tar.gz"],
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

fn parse_release_into_update_info(
    release: GithubRelease,
    current_version: &str,
    os: &str,
    arch: &str,
) -> UpdateInfo {
    let latest_version = release
        .tag_name
        .trim()
        .trim_start_matches(['v', 'V'])
        .to_string();
    let update_available = is_newer_version(&latest_version, current_version);
    let selected = select_asset_for_platform(&release.assets, os, arch);
    let release_name = release
        .name
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| format!("v{latest_version}"));
    let release_url = if release.html_url.trim().is_empty() {
        format!("https://github.com/{GITHUB_REPO}/releases/latest")
    } else {
        release.html_url
    };

    UpdateInfo {
        current_version: current_version.to_string(),
        latest_version,
        update_available,
        release_name,
        release_notes: release.body.unwrap_or_default(),
        release_url,
        published_at: release.published_at.unwrap_or_default(),
        asset_name: selected.as_ref().map(|a| a.name.clone()),
        asset_url: selected.as_ref().map(|a| a.browser_download_url.clone()),
        asset_size: selected.as_ref().map(|a| a.size),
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
    let url = format!("https://api.github.com/repos/{GITHUB_REPO}/releases/latest");
    let resp = client
        .get(&url)
        .header("Accept", "application/vnd.github+json")
        .header("X-GitHub-Api-Version", "2022-11-28")
        .send()
        .await
        .map_err(|e| format!("Could not reach GitHub Releases: {e}"))?;

    if resp.status() == reqwest::StatusCode::NOT_FOUND {
        return Ok(UpdateInfo {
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
        });
    }

    if !resp.status().is_success() {
        return Err(format!(
            "GitHub Releases returned HTTP {}",
            resp.status().as_u16()
        ));
    }

    let release: GithubRelease = resp
        .json()
        .await
        .map_err(|e| format!("Failed to parse GitHub Release metadata: {e}"))?;

    Ok(parse_release_into_update_info(
        release,
        current_version,
        std::env::consts::OS,
        std::env::consts::ARCH,
    ))
}

pub async fn download_update(
    app: &AppHandle,
    current_version: &str,
    download_url: &str,
    file_name: &str,
    dest_dir: PathBuf,
) -> Result<DownloadedUpdate, String> {
    if !download_url.starts_with("https://") {
        return Err("Refusing non-HTTPS update URL".to_string());
    }
    let safe_name = sanitize_update_filename(file_name)?;
    tokio::fs::create_dir_all(&dest_dir)
        .await
        .map_err(|e| format!("Failed to create updates directory: {e}"))?;

    let final_path = dest_dir.join(&safe_name);
    let part_path = dest_dir.join(format!("{safe_name}.part"));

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

        if last_emit.elapsed() >= Duration::from_millis(120) {
            last_emit = Instant::now();
            let pct = total_bytes
                .filter(|&t| t > 0)
                .map(|t| ((downloaded as f64 / t as f64) * 100.0).min(100.0))
                .unwrap_or(0.0);
            let _ = app.emit(
                "update-download-progress",
                UpdateDownloadProgress {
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

    tokio::fs::rename(&part_path, &final_path)
        .await
        .map_err(|e| format!("Failed to finalize downloaded update: {e}"))?;

    #[cfg(unix)]
    if safe_name.to_ascii_lowercase().ends_with(".appimage") {
        use std::os::unix::fs::PermissionsExt;
        let _ = std::fs::set_permissions(&final_path, std::fs::Permissions::from_mode(0o755));
    }

    let _ = app.emit(
        "update-download-progress",
        UpdateDownloadProgress {
            file_name: safe_name.clone(),
            downloaded_bytes: downloaded,
            total_bytes: total_bytes.or(Some(downloaded)),
            progress: 100.0,
        },
    );

    Ok(DownloadedUpdate {
        file_path: final_path.to_string_lossy().to_string(),
        file_name: safe_name,
        bytes_downloaded: downloaded,
    })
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
        } else if path
            .file_name()
            .and_then(|s| s.to_str())
            .map(|s| s.to_ascii_lowercase().ends_with(".appimage"))
            .unwrap_or(false)
        {
            std::process::Command::new(path)
                .spawn()
                .map_err(|e| format!("Failed to launch AppImage: {e}"))?;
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

        let linux = select_asset_for_platform(&assets, "linux", "x86_64").unwrap();
        assert_eq!(linux.name, "Mirror_0.3.0_amd64.AppImage");

        let win = select_asset_for_platform(&assets, "windows", "x86_64").unwrap();
        assert_eq!(win.name, "Mirror_0.3.0_x64-setup.exe");

        // APK-only release should yield None for desktop
        let apk_only = vec![assets[0].clone()];
        assert!(select_asset_for_platform(&apk_only, "linux", "x86_64").is_none());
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
}
