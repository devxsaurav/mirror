//! Platform-neutral update checking, semver parsing, manifest parsing, and asset selection.

use std::collections::HashMap;
use std::path::Path;
use std::time::Duration;

use serde::{Deserialize, Serialize};

pub const GITHUB_REPO: &str = "devxsaurav/mirror";
pub const UPDATE_MANIFEST_BRANCH: &str = "releases-meta";
pub const UPDATE_MANIFEST_PATH: &str = "updates.json";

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
pub struct GithubRelease {
    #[serde(default)]
    pub tag_name: String,
    #[serde(default)]
    pub name: Option<String>,
    #[serde(default)]
    pub body: Option<String>,
    #[serde(default)]
    pub html_url: String,
    #[serde(default)]
    pub published_at: Option<String>,
    #[serde(default)]
    pub draft: bool,
    #[serde(default)]
    pub prerelease: bool,
    #[serde(default)]
    pub assets: Vec<GithubAsset>,
}

#[derive(Debug, Clone, Deserialize)]
pub struct GithubAsset {
    pub name: String,
    pub browser_download_url: String,
    #[serde(default)]
    pub size: u64,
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
    #[serde(default)]
    platforms: HashMap<String, ManifestAsset>,
}

#[derive(Debug, Deserialize)]
struct ManifestAsset {
    name: String,
    url: String,
    #[serde(default)]
    size: u64,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SemVer {
    pub major: u64,
    pub minor: u64,
    pub patch: u64,
    pub pre: Option<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum LinuxInstallKind {
    AppImage,
    WritableBinary,
    SystemPackage,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum MacosInstallKind {
    WritableBundle,
    ManualOnly,
}

pub fn version_from_tag(tag: &str) -> String {
    let trimmed = tag.trim();
    let without_scope = ["desktop-", "android-", "tv-"]
        .iter()
        .find_map(|prefix| {
            if trimmed.len() >= prefix.len() && trimmed[..prefix.len()].eq_ignore_ascii_case(prefix)
            {
                Some(&trimmed[prefix.len()..])
            } else {
                None
            }
        })
        .unwrap_or(trimmed);
    without_scope.trim_start_matches(['v', 'V']).to_string()
}

pub fn is_desktop_release_tag(tag: &str) -> bool {
    let lower = tag.trim().to_ascii_lowercase();
    if let Some(rest) = lower.strip_prefix("desktop-") {
        return parse_semver(rest).is_some();
    }
    if lower.starts_with("android-") || lower.starts_with("tv-") {
        return false;
    }
    parse_semver(&lower).is_some()
}

pub fn parse_semver(raw: &str) -> Option<SemVer> {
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
    let minor = nums
        .get(1)
        .map(|s| s.parse::<u64>())
        .transpose()
        .ok()?
        .unwrap_or(0);
    let patch = nums
        .get(2)
        .map(|s| s.parse::<u64>())
        .transpose()
        .ok()?
        .unwrap_or(0);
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

pub fn platform_manifest_keys(os: &str, arch: &str) -> Vec<String> {
    match os {
        "macos" => match arch {
            "aarch64" => vec!["darwin-aarch64".into(), "darwin-universal".into()],
            "x86_64" => vec!["darwin-x86_64".into(), "darwin-universal".into()],
            other if !other.is_empty() => {
                vec![format!("darwin-{other}"), "darwin-universal".into()]
            }
            _ => vec!["darwin-universal".into()],
        },
        "windows" => match arch {
            "aarch64" => vec!["windows-aarch64".into(), "windows-x86_64".into()],
            other if !other.is_empty() => vec![format!("windows-{other}")],
            _ => Vec::new(),
        },
        "linux" if !arch.is_empty() => vec![format!("linux-{arch}")],
        _ => Vec::new(),
    }
}

pub fn asset_arch_matches(name_lower: &str, arch: &str) -> bool {
    if name_lower.contains("universal") {
        return true;
    }
    let is_arm = name_lower.contains("arm64") || name_lower.contains("aarch64");
    let is_x64 =
        name_lower.contains("x86_64") || name_lower.contains("amd64") || name_lower.contains("x64");
    if !is_arm && !is_x64 {
        return true;
    }
    match arch {
        "aarch64" => is_arm,
        "x86_64" => is_x64,
        _ => true,
    }
}

pub fn select_asset_for_platform(
    assets: &[GithubAsset],
    os: &str,
    arch: &str,
    linux_kind: LinuxInstallKind,
) -> Option<GithubAsset> {
    select_asset_for_install(
        assets,
        os,
        arch,
        linux_kind,
        MacosInstallKind::WritableBundle,
    )
}

pub fn select_asset_for_install(
    assets: &[GithubAsset],
    os: &str,
    arch: &str,
    linux_kind: LinuxInstallKind,
    macos_kind: MacosInstallKind,
) -> Option<GithubAsset> {
    let candidates: Vec<&GithubAsset> = assets
        .iter()
        .filter(|a| {
            let n = a.name.to_ascii_lowercase();
            let os_excluded = match os {
                "linux" => n.ends_with(".app.tar.gz") || n.ends_with(".dmg"),
                _ => false,
            };
            !os_excluded
                && !n.ends_with(".apk")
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
        "macos" => match macos_kind {
            MacosInstallKind::WritableBundle => &[".app.tar.gz", ".dmg"],
            MacosInstallKind::ManualOnly => &[".dmg", ".app.tar.gz"],
        },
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

pub fn can_install_in_place_for(
    os: &str,
    linux_kind: LinuxInstallKind,
    asset_name: Option<&str>,
) -> bool {
    can_install_in_place_for_install(os, linux_kind, MacosInstallKind::WritableBundle, asset_name)
}

pub fn can_install_in_place_for_install(
    os: &str,
    linux_kind: LinuxInstallKind,
    macos_kind: MacosInstallKind,
    asset_name: Option<&str>,
) -> bool {
    let Some(name) = asset_name else {
        return false;
    };
    let lower = name.to_ascii_lowercase();
    match os {
        "linux" => match linux_kind {
            LinuxInstallKind::AppImage => lower.ends_with(".appimage"),
            LinuxInstallKind::WritableBinary => {
                (lower.ends_with(".tar.gz") && !lower.ends_with(".app.tar.gz"))
                    || lower.ends_with(".appimage")
                    || lower.ends_with(".deb")
            }
            LinuxInstallKind::SystemPackage => false,
        },
        "windows" => lower.ends_with(".exe"),
        "macos" => macos_kind == MacosInstallKind::WritableBundle && lower.ends_with(".app.tar.gz"),
        _ => false,
    }
}

pub fn parse_release_into_update_info(
    release: GithubRelease,
    current_version: &str,
    os: &str,
    arch: &str,
    linux_kind: LinuxInstallKind,
) -> UpdateInfo {
    parse_release_into_update_info_for_install(
        release,
        current_version,
        os,
        arch,
        linux_kind,
        MacosInstallKind::WritableBundle,
    )
}

pub fn parse_release_into_update_info_for_install(
    release: GithubRelease,
    current_version: &str,
    os: &str,
    arch: &str,
    linux_kind: LinuxInstallKind,
    macos_kind: MacosInstallKind,
) -> UpdateInfo {
    let latest_version = version_from_tag(&release.tag_name);
    let selected = select_asset_for_install(&release.assets, os, arch, linux_kind, macos_kind);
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
    let can_install_in_place =
        can_install_in_place_for_install(os, linux_kind, macos_kind, asset_name.as_deref());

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

pub fn up_to_date_info(current_version: &str) -> UpdateInfo {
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

pub fn parse_manifest_into_update_info(
    raw_json: &str,
    current_version: &str,
    os: &str,
    arch: &str,
    linux_kind: LinuxInstallKind,
) -> Option<UpdateInfo> {
    parse_manifest_into_update_info_for_install(
        raw_json,
        current_version,
        os,
        arch,
        linux_kind,
        MacosInstallKind::WritableBundle,
    )
}

pub fn parse_manifest_into_update_info_for_install(
    raw_json: &str,
    current_version: &str,
    os: &str,
    arch: &str,
    linux_kind: LinuxInstallKind,
    macos_kind: MacosInstallKind,
) -> Option<UpdateInfo> {
    let manifest: UpdateManifest = serde_json::from_str(raw_json).ok()?;
    let entry = manifest.clients.desktop?;
    let raw_version = if !entry.version.trim().is_empty() {
        entry.version
    } else {
        entry.tag
    };
    let latest_version = version_from_tag(&raw_version);
    parse_semver(&latest_version)?;
    let mut merged_assets: Vec<GithubAsset> = Vec::new();
    for key in platform_manifest_keys(os, arch) {
        if let Some(pa) = entry.platforms.get(&key) {
            if !pa.name.trim().is_empty()
                && !pa.url.trim().is_empty()
                && !merged_assets.iter().any(|a| a.name == pa.name)
            {
                merged_assets.push(GithubAsset {
                    name: pa.name.clone(),
                    browser_download_url: pa.url.clone(),
                    size: pa.size,
                });
            }
        }
    }
    for a in entry.assets {
        if !merged_assets.iter().any(|existing| existing.name == a.name) {
            merged_assets.push(GithubAsset {
                name: a.name,
                browser_download_url: a.url,
                size: a.size,
            });
        }
    }
    let release = GithubRelease {
        tag_name: latest_version,
        name: entry.release_name,
        body: entry.release_notes,
        html_url: entry.release_url,
        published_at: entry.published_at,
        draft: false,
        prerelease: false,
        assets: merged_assets,
    };
    Some(parse_release_into_update_info_for_install(
        release,
        current_version,
        os,
        arch,
        linux_kind,
        macos_kind,
    ))
}

pub fn select_best_desktop_release(
    releases: Vec<GithubRelease>,
    current_version: &str,
    os: &str,
    arch: &str,
    linux_kind: LinuxInstallKind,
) -> UpdateInfo {
    select_best_desktop_release_for_install(
        releases,
        current_version,
        os,
        arch,
        linux_kind,
        MacosInstallKind::WritableBundle,
    )
}

pub fn select_best_desktop_release_for_install(
    releases: Vec<GithubRelease>,
    current_version: &str,
    os: &str,
    arch: &str,
    linux_kind: LinuxInstallKind,
    macos_kind: MacosInstallKind,
) -> UpdateInfo {
    let mut best: Option<(String, GithubRelease)> = None;
    for release in releases {
        if release.draft || release.prerelease {
            continue;
        }
        if !is_desktop_release_tag(&release.tag_name) {
            continue;
        }
        if select_asset_for_install(&release.assets, os, arch, linux_kind, macos_kind).is_none() {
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
        Some((_, release)) => parse_release_into_update_info_for_install(
            release,
            current_version,
            os,
            arch,
            linux_kind,
            macos_kind,
        ),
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

pub fn build_update_http_client(current_version: &str) -> Result<reqwest::Client, String> {
    reqwest::Client::builder()
        .user_agent(format!("Mirror-Desktop/{current_version}"))
        .connect_timeout(Duration::from_secs(12))
        .timeout(Duration::from_secs(60 * 15))
        .build()
        .map_err(|e| format!("Failed to initialize HTTP client: {e}"))
}

pub async fn check_for_updates_for(
    current_version: &str,
    os: &str,
    arch: &str,
    linux_kind: LinuxInstallKind,
) -> Result<UpdateInfo, String> {
    check_for_updates_for_install(
        current_version,
        os,
        arch,
        linux_kind,
        MacosInstallKind::WritableBundle,
    )
    .await
}

pub async fn check_for_updates_for_install(
    current_version: &str,
    os: &str,
    arch: &str,
    linux_kind: LinuxInstallKind,
    macos_kind: MacosInstallKind,
) -> Result<UpdateInfo, String> {
    let client = build_update_http_client(current_version)?;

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
                if let Some(info) = parse_manifest_into_update_info_for_install(
                    &body,
                    current_version,
                    os,
                    arch,
                    linux_kind,
                    macos_kind,
                ) {
                    return Ok(info);
                }
            }
        }
    }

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

    Ok(select_best_desktop_release_for_install(
        releases,
        current_version,
        os,
        arch,
        linux_kind,
        macos_kind,
    ))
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

        let linux_bin =
            select_asset_for_platform(&assets, "linux", "x86_64", LinuxInstallKind::WritableBinary)
                .unwrap();
        assert_eq!(linux_bin.name, "Mirror_0.3.0_linux_x64.tar.gz");

        let linux_ai =
            select_asset_for_platform(&assets, "linux", "x86_64", LinuxInstallKind::AppImage)
                .unwrap();
        assert_eq!(linux_ai.name, "Mirror_0.3.0_amd64.AppImage");

        let win = select_asset_for_platform(
            &assets,
            "windows",
            "x86_64",
            LinuxInstallKind::SystemPackage,
        )
        .unwrap();
        assert_eq!(win.name, "Mirror_0.3.0_x64-setup.exe");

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
        assert_eq!(
            info.asset_name.as_deref(),
            Some("Mirror_0.3.4_linux_x64.tar.gz")
        );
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
        assert_eq!(
            win.asset_name.as_deref(),
            Some("Mirror_0.3.4_x64-setup.exe")
        );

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

    #[test]
    fn test_platform_manifest_keys() {
        assert_eq!(
            platform_manifest_keys("macos", "aarch64"),
            vec!["darwin-aarch64", "darwin-universal"]
        );
        assert_eq!(
            platform_manifest_keys("macos", "x86_64"),
            vec!["darwin-x86_64", "darwin-universal"]
        );
        assert_eq!(
            platform_manifest_keys("windows", "x86_64"),
            vec!["windows-x86_64"]
        );
        assert_eq!(
            platform_manifest_keys("linux", "x86_64"),
            vec!["linux-x86_64"]
        );
    }

    #[test]
    fn test_select_asset_and_in_place_for_macos() {
        let assets = vec![
            GithubAsset {
                name: "Mirror_0.3.4_universal.dmg".into(),
                browser_download_url: "https://example.com/Mirror_0.3.4_universal.dmg".into(),
                size: 40_000_000,
            },
            GithubAsset {
                name: "Mirror_0.3.4_universal.app.tar.gz".into(),
                browser_download_url: "https://example.com/Mirror_0.3.4_universal.app.tar.gz"
                    .into(),
                size: 38_000_000,
            },
            GithubAsset {
                name: "Mirror_0.3.4_x64-setup.exe".into(),
                browser_download_url: "https://example.com/setup.exe".into(),
                size: 35_000_000,
            },
        ];

        for arch in ["aarch64", "x86_64"] {
            let selected =
                select_asset_for_platform(&assets, "macos", arch, LinuxInstallKind::SystemPackage)
                    .unwrap();
            assert_eq!(selected.name, "Mirror_0.3.4_universal.app.tar.gz");
            assert!(can_install_in_place_for(
                "macos",
                LinuxInstallKind::SystemPackage,
                Some(&selected.name)
            ));
        }

        // Fallback to DMG when .app.tar.gz is absent (manual mode, not in-place)
        let dmg_only = vec![assets[0].clone()];
        let dmg = select_asset_for_platform(
            &dmg_only,
            "macos",
            "aarch64",
            LinuxInstallKind::SystemPackage,
        )
        .unwrap();
        assert_eq!(dmg.name, "Mirror_0.3.4_universal.dmg");
        assert!(!can_install_in_place_for(
            "macos",
            LinuxInstallKind::SystemPackage,
            Some(&dmg.name)
        ));
    }

    #[test]
    fn test_manifest_parsing_macos_platforms_map() {
        let json = r#"{
            "schemaVersion": 1,
            "clients": {
                "desktop": {
                    "version": "0.3.4",
                    "tag": "desktop-v0.3.4",
                    "releaseName": "Mirror Desktop v0.3.4",
                    "releaseUrl": "https://github.com/devxsaurav/mirror/releases/tag/desktop-v0.3.4",
                    "assets": [
                        {
                            "name": "Mirror_0.3.4_universal.dmg",
                            "url": "https://example.com/Mirror_0.3.4_universal.dmg",
                            "size": 40000000
                        }
                    ],
                    "platforms": {
                        "darwin-aarch64": {
                            "name": "Mirror_0.3.4_universal.app.tar.gz",
                            "url": "https://example.com/Mirror_0.3.4_universal.app.tar.gz",
                            "size": 38000000
                        },
                        "darwin-x86_64": {
                            "name": "Mirror_0.3.4_universal.app.tar.gz",
                            "url": "https://example.com/Mirror_0.3.4_universal.app.tar.gz",
                            "size": 38000000
                        }
                    }
                }
            }
        }"#;

        for arch in ["aarch64", "x86_64"] {
            let info = parse_manifest_into_update_info(
                json,
                "0.3.3",
                "macos",
                arch,
                LinuxInstallKind::SystemPackage,
            )
            .unwrap();
            assert!(info.update_available);
            assert_eq!(
                info.asset_name.as_deref(),
                Some("Mirror_0.3.4_universal.app.tar.gz")
            );
            assert!(info.can_install_in_place);

            // Read-only / translocated macOS bundle falls back to DMG manual install
            let manual = parse_manifest_into_update_info_for_install(
                json,
                "0.3.3",
                "macos",
                arch,
                LinuxInstallKind::SystemPackage,
                MacosInstallKind::ManualOnly,
            )
            .unwrap();
            assert!(manual.update_available);
            assert_eq!(
                manual.asset_name.as_deref(),
                Some("Mirror_0.3.4_universal.dmg")
            );
            assert!(!manual.can_install_in_place);
        }
    }

    #[test]
    fn test_linux_never_selects_macos_app_tarball() {
        let assets = vec![
            GithubAsset {
                name: "Mirror_0.3.4_universal.app.tar.gz".into(),
                browser_download_url: "https://example.com/Mirror_0.3.4_universal.app.tar.gz"
                    .into(),
                size: 38_000_000,
            },
            GithubAsset {
                name: "Mirror_0.3.4_universal.dmg".into(),
                browser_download_url: "https://example.com/Mirror_0.3.4_universal.dmg".into(),
                size: 40_000_000,
            },
            GithubAsset {
                name: "Mirror_0.3.4_amd64.AppImage".into(),
                browser_download_url: "https://example.com/Mirror_0.3.4_amd64.AppImage".into(),
                size: 90_000_000,
            },
            GithubAsset {
                name: "Mirror_0.3.4_linux_x64.tar.gz".into(),
                browser_download_url: "https://example.com/Mirror_0.3.4_linux_x64.tar.gz".into(),
                size: 7_200_000,
            },
        ];

        // Even when universal.app.tar.gz appears first, Linux WritableBinary must pick the Linux tarball
        let linux_x64 =
            select_asset_for_platform(&assets, "linux", "x86_64", LinuxInstallKind::WritableBinary)
                .unwrap();
        assert_eq!(linux_x64.name, "Mirror_0.3.4_linux_x64.tar.gz");

        // When Linux tarball is absent, Linux must pick AppImage instead of macOS .app.tar.gz
        let without_linux_tar = assets[..3].to_vec();
        let linux_fallback = select_asset_for_platform(
            &without_linux_tar,
            "linux",
            "x86_64",
            LinuxInstallKind::WritableBinary,
        )
        .unwrap();
        assert_eq!(linux_fallback.name, "Mirror_0.3.4_amd64.AppImage");

        // ARM64 Linux must not match macOS universal .app.tar.gz or .dmg
        let mac_only = assets[..2].to_vec();
        assert!(select_asset_for_platform(
            &mac_only,
            "linux",
            "aarch64",
            LinuxInstallKind::WritableBinary
        )
        .is_none());

        assert!(!can_install_in_place_for(
            "linux",
            LinuxInstallKind::WritableBinary,
            Some("Mirror_0.3.4_universal.app.tar.gz")
        ));
    }
}
