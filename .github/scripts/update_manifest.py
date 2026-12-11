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


def filter_assets_for_client(assets: list[dict[str, Any]], client: str) -> list[dict[str, Any]]:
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
        selected.append({"name": name, "url": url, "size": size})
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
        platforms["darwin-aarch64"] = darwin_arm

    darwin_x64 = pick((".app.tar.gz", ".dmg"), arch="x86_64")
    if darwin_x64:
        platforms["darwin-x86_64"] = darwin_x64

    darwin_univ = pick((".app.tar.gz", ".dmg"), require_universal=True)
    if darwin_univ:
        platforms["darwin-universal"] = darwin_univ

    return platforms


def merge_manifest(
    existing: dict[str, Any],
    release: dict[str, Any],
    clients: list[str],
    version: str,
    *,
    force: bool = False,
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

        client_assets = filter_assets_for_client(raw_assets, client)
        if not client_assets:
            print(
                f"Skipping {client}: release {tag or clean_version} has no matching assets",
                file=sys.stderr,
            )
            continue

        entry: dict[str, Any] = {
            "version": clean_version,
            "tag": tag,
            "releaseName": release_name,
            "releaseNotes": release_notes,
            "releaseUrl": release_url,
            "publishedAt": published_at,
            "assets": client_assets,
        }
        if client == "desktop":
            platforms = build_desktop_platforms(client_assets)
            if platforms:
                entry["platforms"] = platforms
        manifest["clients"][client] = entry

    return manifest


def main() -> int:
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
        "--force",
        action="store_true",
        help="Overwrite even if manifest already has a newer version",
    )
    args = parser.parse_args()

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

    updated = merge_manifest(existing, release, clients, args.version, force=args.force)
    manifest_path.parent.mkdir(parents=True, exist_ok=True)
    manifest_path.write_text(json.dumps(updated, indent=2) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
