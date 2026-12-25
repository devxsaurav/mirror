#!/usr/bin/env python3
"""Merge a published GitHub Release into the per-client updates.json manifest."""

from __future__ import annotations

import argparse
import datetime as dt
import json
import pathlib
import re
import sys
from typing import Any

TV_APK_TOKEN = re.compile(r"(?:^|[-_.])tv(?=[-_.])", re.IGNORECASE)
SCOPE_PREFIX = re.compile(r"^(?:desktop|android|tv|ios)-", re.IGNORECASE)
SHA256_RE = re.compile(r"^[0-9a-fA-F]{64}$")

ALTSTORE_SOURCE_URL = (
    "https://raw.githubusercontent.com/devxsaurav/mirror/releases-meta/altstore-source.json"
)
ALTSTORE_ICON_URL = (
    "https://raw.githubusercontent.com/devxsaurav/mirror/main/ios/src-tauri/icons/128x128@2x.png"
)
ALTSTORE_WEBSITE_URL = "https://github.com/devxsaurav/mirror"
IOS_BUNDLE_ID = "com.netmirror.ios"
IOS_MIN_OS_VERSION = "15.0"


def sanitize_ios_release_notes(raw_notes: str, clean_version: str) -> str:
    """Strip multi-platform Downloads tables and boilerplate from GitHub release notes for SideStore/AltStore."""
    lines = raw_notes.splitlines()
    kept: list[str] = []
    skipping_downloads = False
    for line in lines:
        stripped = line.strip()
        lower = stripped.lower()
        if lower == "### downloads" or lower == "## downloads":
            skipping_downloads = True
            continue
        if skipping_downloads:
            if not stripped:
                skipping_downloads = False
                continue
            if stripped.startswith(("- ", "* ")):
                continue
            skipping_downloads = False
        if stripped.startswith(">") and "third-party api notice" in lower:
            continue
        kept.append(line.rstrip())

    collapsed = re.sub(r"\n{3,}", "\n\n", "\n".join(kept)).strip()
    if collapsed:
        return collapsed
    return f"Mirror v{clean_version} for iOS & iPadOS."


def parse_sha256sums(raw_text: str) -> dict[str, str]:
    """Parse standard sha256sum output into a {filename: lowercase_sha256} map."""
    result: dict[str, str] = {}
    for line in raw_text.splitlines():
        trimmed = line.strip()
        if not trimmed or trimmed.startswith("#"):
            continue
        parts = trimmed.split(None, 1)
        if len(parts) != 2:
            continue
        digest, file_part = parts[0].strip(), parts[1].strip()
        if not SHA256_RE.match(digest):
            continue
        if file_part.startswith("*"):
            file_part = file_part[1:]
        if file_part.startswith("./"):
            file_part = file_part[2:]
        if not file_part:
            continue
        lower_digest = digest.lower()
        result[file_part] = lower_digest
        basename = pathlib.PurePosixPath(file_part).name
        if basename and basename not in result:
            result[basename] = lower_digest
    return result


def parse_semver(raw: str) -> tuple[int, int, int, int, str] | None:
    cleaned = SCOPE_PREFIX.sub("", raw.strip()).lstrip("vV")
    if not cleaned:
        return None
    without_build = cleaned.split("+", 1)[0]
    core, _, pre = without_build.partition("-")
    parts = core.split(".")
    if not parts or len(parts) > 3:
        return None
    try:
        major = int(parts[0])
        minor = int(parts[1]) if len(parts) > 1 else 0
        patch = int(parts[2]) if len(parts) > 2 else 0
    except ValueError:
        return None
    # Stable releases (no prerelease) sort higher than prereleases of the same core version
    is_stable = 1 if not pre else 0
    return (major, minor, patch, is_stable, pre)


def is_older_version(candidate: str, existing: str) -> bool:
    cand = parse_semver(candidate)
    curr = parse_semver(existing)
    if cand is None or curr is None:
        return False
    return cand < curr


def filter_assets_for_client(
    assets: list[dict[str, Any]],
    client: str,
    sha256_map: dict[str, str] | None = None,
) -> list[dict[str, Any]]:
    selected: list[dict[str, Any]] = []
    for asset in assets:
        name = str(asset.get("name", "")).strip()
        url = str(asset.get("browser_download_url") or asset.get("url") or "").strip()
        size = int(asset.get("size") or 0)
        if not name or not url:
            continue
        lower = name.lower()
        if client == "desktop":
            if (
                lower.endswith(".apk")
                or lower.endswith(".ipa")
                or lower.endswith(".sig")
                or lower.endswith(".txt")
                or "sha256" in lower
            ):
                continue
        elif client == "android":
            if not lower.endswith(".apk") or TV_APK_TOKEN.search(name):
                continue
        elif client == "tv":
            if not lower.endswith(".apk") or not TV_APK_TOKEN.search(name):
                continue
        elif client == "ios":
            if not lower.endswith(".ipa"):
                continue
        else:
            continue
        entry: dict[str, Any] = {"name": name, "url": url, "size": size}
        digest = (sha256_map or {}).get(name)
        if digest and SHA256_RE.match(digest):
            entry["sha256"] = digest.lower()
        selected.append(entry)
    if client == "tv":
        # TVs on v0.5.3 and older install the first APK listed, so the standard build leads.
        selected.sort(key=lambda a: "-tv-lite." in a["name"].lower())
    return selected


def _arch_matches(name_lower: str, arch: str) -> bool:
    if "universal" in name_lower:
        return True
    is_arm = "arm64" in name_lower or "aarch64" in name_lower
    is_x64 = "x86_64" in name_lower or "amd64" in name_lower or "x64" in name_lower
    if not is_arm and not is_x64:
        return True
    if arch == "aarch64":
        return is_arm
    if arch == "x86_64":
        return is_x64
    return True


def build_desktop_platforms(assets: list[dict[str, Any]]) -> dict[str, dict[str, Any]]:
    """Build backward-compatible per-platform updater map entries (e.g. darwin-aarch64/x86_64)."""
    platforms: dict[str, dict[str, Any]] = {}

    def pick(suffixes: tuple[str, ...], arch: str | None = None, require_universal: bool = False) -> dict[str, Any] | None:
        for suffix in suffixes:
            for asset in assets:
                lower = str(asset.get("name", "")).lower()
                if not lower.endswith(suffix):
                    continue
                if require_universal and "universal" not in lower:
                    continue
                if arch is not None and not _arch_matches(lower, arch):
                    continue
                return asset
        return None

    darwin_arm = pick((".app.tar.gz", ".dmg"), arch="aarch64")
    if darwin_arm:
        platforms["darwin-aarch64"] = dict(darwin_arm)

    darwin_x64 = pick((".app.tar.gz", ".dmg"), arch="x86_64")
    if darwin_x64:
        platforms["darwin-x86_64"] = dict(darwin_x64)

    darwin_univ = pick((".app.tar.gz", ".dmg"), require_universal=True)
    if darwin_univ:
        platforms["darwin-universal"] = dict(darwin_univ)

    return platforms


def merge_manifest(
    existing: dict[str, Any],
    release: dict[str, Any],
    clients: list[str],
    version: str,
    *,
    force: bool = False,
    sha256_map: dict[str, str] | None = None,
) -> dict[str, Any]:
    manifest: dict[str, Any] = {
        "schemaVersion": 1,
        "updatedAt": dt.datetime.now(dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "clients": dict(existing.get("clients") or {}),
    }

    clean_version = SCOPE_PREFIX.sub("", version.strip()).lstrip("vV")
    tag = str(release.get("tag_name") or "").strip()
    release_name = str(release.get("name") or "").strip() or f"v{clean_version}"
    release_notes = str(release.get("body") or "").strip()
    release_url = str(release.get("html_url") or "").strip()
    published_at = str(release.get("published_at") or "").strip()
    raw_assets = release.get("assets") or []

    for client in clients:
        prev = manifest["clients"].get(client)
        if not force and isinstance(prev, dict):
            prev_ver = str(prev.get("version") or "").strip()
            if prev_ver and is_older_version(clean_version, prev_ver):
                print(
                    f"Skipping {client}: candidate {clean_version} is older than manifest {prev_ver}",
                    file=sys.stderr,
                )
                continue

        client_assets = filter_assets_for_client(raw_assets, client, sha256_map=sha256_map)
        if not client_assets:
            print(
                f"Skipping {client}: release {tag or clean_version} has no matching assets",
                file=sys.stderr,
            )
            continue

        platforms: dict[str, dict[str, Any]] = {}
        entry_assets = client_assets
        if client == "desktop":
            platforms = build_desktop_platforms(client_assets)
            # Shipped v0.3.3 Linux clients read only `clients.desktop.assets`, do not
            # exclude `.app.tar.gz`, and treat "universal" as matching all CPU arches.
            # Keep `.app.tar.gz` only in `platforms["darwin-*"]` so older Linux clients
            # never pick the macOS app tarball over Linux assets.
            entry_assets = [
                a
                for a in client_assets
                if not str(a.get("name", "")).lower().endswith(".app.tar.gz")
            ]

        entry: dict[str, Any] = {
            "version": clean_version,
            "tag": tag,
            "releaseName": release_name,
            "releaseNotes": release_notes,
            "releaseUrl": release_url,
            "publishedAt": published_at,
            "assets": entry_assets,
        }
        if platforms:
            entry["platforms"] = platforms
        manifest["clients"][client] = entry

    return manifest


def _version_sort_key(entry: dict[str, Any]) -> tuple[int, tuple[int, int, int, int, str], str]:
    ver = str(entry.get("version") or "").strip()
    parsed = parse_semver(ver)
    if parsed is not None:
        return (1, parsed, ver)
    return (0, (0, 0, 0, 0, ""), ver)


def merge_altstore_source(
    existing: dict[str, Any] | None,
    release: dict[str, Any],
    version: str,
    sha256_map: dict[str, str] | None = None,
) -> dict[str, Any] | None:
    """Create or merge an AltStore 2.0 / SideStore source JSON entry for the iOS IPA asset."""
    raw_assets = release.get("assets") or []
    ios_assets = filter_assets_for_client(raw_assets, "ios", sha256_map=sha256_map)
    if not ios_assets:
        return None

    ipa = ios_assets[0]
    clean_version = SCOPE_PREFIX.sub("", version.strip()).lstrip("vV")
    release_notes = sanitize_ios_release_notes(str(release.get("body") or ""), clean_version)
    published_at = str(release.get("published_at") or "").strip() or dt.datetime.now(
        dt.timezone.utc
    ).strftime("%Y-%m-%dT%H:%M:%SZ")

    new_version_entry: dict[str, Any] = {
        "version": clean_version,
        "buildVersion": clean_version,
        "date": published_at,
        "localizedDescription": release_notes,
        "downloadURL": ipa["url"],
        "size": int(ipa["size"]),
        "minOSVersion": IOS_MIN_OS_VERSION,
    }
    if "sha256" in ipa:
        new_version_entry["sha256"] = ipa["sha256"]

    existing_versions: list[dict[str, Any]] = []
    if isinstance(existing, dict):
        apps = existing.get("apps")
        if isinstance(apps, list):
            for app in apps:
                if isinstance(app, dict) and app.get("bundleIdentifier") == IOS_BUNDLE_ID:
                    vers = app.get("versions")
                    if isinstance(vers, list):
                        existing_versions = [dict(v) for v in vers if isinstance(v, dict)]
                    break

    by_version: dict[str, dict[str, Any]] = {}
    for entry in existing_versions:
        ver_key = str(entry.get("version") or "").strip()
        if ver_key:
            normalized_entry = dict(entry)
            if not str(normalized_entry.get("buildVersion") or "").strip():
                normalized_entry["buildVersion"] = ver_key
            if "localizedDescription" in normalized_entry:
                normalized_entry["localizedDescription"] = sanitize_ios_release_notes(
                    str(normalized_entry.get("localizedDescription") or ""),
                    ver_key,
                )
            by_version[ver_key] = normalized_entry
    by_version[clean_version] = new_version_entry

    sorted_versions = sorted(by_version.values(), key=_version_sort_key, reverse=True)
    latest = sorted_versions[0]

    return {
        "name": "Mirror",
        "subtitle": "Streaming client for iOS & iPadOS",
        "description": (
            "Official AltStore & SideStore update source for Mirror on iOS and iPadOS "
            "with native AVPlayer, Picture-in-Picture, AirPlay, and offline HLS downloads."
        ),
        "identifier": "com.netmirror.ios.source",
        "sourceURL": ALTSTORE_SOURCE_URL,
        "iconURL": ALTSTORE_ICON_URL,
        "website": ALTSTORE_WEBSITE_URL,
        "tintColor": "#E5A93B",
        "apps": [
            {
                "name": "Mirror",
                "bundleIdentifier": IOS_BUNDLE_ID,
                "developerName": "devxsaurav",
                "subtitle": "Cinematic streaming client with native AVPlayer & offline HLS",
                "localizedDescription": (
                    "Mirror is an open-source streaming client for iOS and iPadOS featuring "
                    "native AVPlayer playback, Picture-in-Picture, AirPlay, and offline HLS "
                    "downloads."
                ),
                "iconURL": ALTSTORE_ICON_URL,
                "tintColor": "#E5A93B",
                "category": "entertainment",
                "version": latest["version"],
                "versionDate": latest["date"],
                "versionDescription": latest["localizedDescription"],
                "downloadURL": latest["downloadURL"],
                "size": latest["size"],
                "appPermissions": {
                    "entitlements": [],
                    "privacy": {},
                },
                "versions": sorted_versions,
            }
        ],
        "news": [],
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--manifest", required=True, help="Path to updates.json")
    parser.add_argument("--release-json", required=True, help="Path to GitHub Release API JSON")
    parser.add_argument(
        "--clients",
        required=True,
        help="Comma-separated list of clients to update (desktop,android,tv,ios)",
    )
    parser.add_argument("--version", required=True, help="SemVer version string (e.g. 0.3.4)")
    parser.add_argument(
        "--sha256sums",
        default=None,
        help="Optional path to SHA256SUMS.txt to attach sha256 digests to manifest assets",
    )
    parser.add_argument(
        "--altstore-source",
        default=None,
        help="Optional path to altstore-source.json to generate/merge when ios is released",
    )
    parser.add_argument(
        "--force",
        action="store_true",
        help="Overwrite even if manifest already has a newer version",
    )
    args = parser.parse_args(argv)

    manifest_path = pathlib.Path(args.manifest)
    if manifest_path.is_file():
        existing = json.loads(manifest_path.read_text(encoding="utf-8"))
    else:
        existing = {}

    release = json.loads(pathlib.Path(args.release_json).read_text(encoding="utf-8"))
    clients = [c.strip().lower() for c in args.clients.split(",") if c.strip()]
    valid_clients = {"desktop", "android", "tv", "ios"}
    unknown = [c for c in clients if c not in valid_clients]
    if unknown:
        print(f"Unknown client(s): {', '.join(unknown)}", file=sys.stderr)
        return 1

    sha256_map: dict[str, str] = {}
    if args.sha256sums:
        sums_path = pathlib.Path(args.sha256sums)
        if sums_path.is_file():
            sha256_map = parse_sha256sums(sums_path.read_text(encoding="utf-8"))

    updated = merge_manifest(
        existing,
        release,
        clients,
        args.version,
        force=args.force,
        sha256_map=sha256_map,
    )
    manifest_path.parent.mkdir(parents=True, exist_ok=True)
    manifest_path.write_text(json.dumps(updated, indent=2) + "\n", encoding="utf-8")

    if args.altstore_source and "ios" in clients:
        altstore_path = pathlib.Path(args.altstore_source)
        existing_altstore: dict[str, Any] | None = None
        if altstore_path.is_file():
            existing_altstore = json.loads(altstore_path.read_text(encoding="utf-8"))
        merged_altstore = merge_altstore_source(
            existing_altstore, release, args.version, sha256_map=sha256_map
        )
        if merged_altstore is not None:
            altstore_path.parent.mkdir(parents=True, exist_ok=True)
            altstore_path.write_text(
                json.dumps(merged_altstore, indent=2) + "\n", encoding="utf-8"
            )

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
