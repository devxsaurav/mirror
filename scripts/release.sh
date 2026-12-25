#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

usage() {
  cat <<'EOF'
Usage:
  ./scripts/release.sh status
  ./scripts/release.sh <desktop|android|tv|ios|all> <patch|minor|major|X.Y.Z> [--dry-run] [--push] [--no-tag]

Commands:
  status
      Show each client's current version, latest matching Git tag, and unreleased commits
      (accounting for shared android-app/core-* modules and Rust/TS shared packages).

  <scope> <bump>
      Bump only the selected client's version files (plus site/index.html fallback
      download links), commit the bump, and create the matching release tag:
        desktop -> desktop-vX.Y.Z  (desktop/package.json, desktop/src-tauri/Cargo.toml, Cargo.lock, tauri.conf.json, site/index.html)
        android -> android-vX.Y.Z  (android-app/app/build.gradle.kts, site/index.html)
        tv      -> tv-vX.Y.Z       (android-app/app-tv/build.gradle.kts, site/index.html)
        ios     -> ios-vX.Y.Z      (ios/package.json, ios/src-tauri/Cargo.toml, Cargo.lock, tauri.conf.json, site/index.html)
        all     -> vX.Y.Z          (unified release bumping all clients and site/index.html)

Options:
  --dry-run   Preview version changes, commit message, and tag without modifying files.
  --push      Push the commit and tag to origin after creating them.
  --no-tag    Bump and commit version files without creating a Git tag.
EOF
}

read_client_version() {
  local client="$1"
  python3 - "$client" <<'PY'
import pathlib, re, sys

client = sys.argv[1]
if client == "desktop":
    text = pathlib.Path("desktop/src-tauri/Cargo.toml").read_text(encoding="utf-8")
    m = re.search(r'^version\s*=\s*"([^"]+)"', text, re.MULTILINE)
elif client == "android":
    text = pathlib.Path("android-app/app/build.gradle.kts").read_text(encoding="utf-8")
    m = re.search(r'\?:\s*"([0-9]+\.[0-9]+\.[0-9]+[^"]*)"', text)
elif client == "tv":
    text = pathlib.Path("android-app/app-tv/build.gradle.kts").read_text(encoding="utf-8")
    m = re.search(r'\?:\s*"([0-9]+\.[0-9]+\.[0-9]+[^"]*)"', text)
elif client == "ios":
    text = pathlib.Path("ios/src-tauri/Cargo.toml").read_text(encoding="utf-8")
    m = re.search(r'^version\s*=\s*"([^"]+)"', text, re.MULTILINE)
else:
    sys.exit(f"Unknown client: {client}")

if not m:
    sys.exit(f"Could not determine current version for {client}")
print(m.group(1))
PY
}

latest_tag_for_client() {
  local client="$1"
  local pattern=""
  case "$client" in
    desktop) pattern="desktop-v* v*" ;;
    android) pattern="android-v* v*" ;;
    tv)      pattern="tv-v* v*" ;;
    ios)     pattern="ios-v* v*" ;;
  esac
  # shellcheck disable=SC2086
  git tag -l $pattern --sort=-creatordate | head -n 1 || true
}

client_paths() {
  case "$1" in
    desktop)
      echo "desktop crates packages Cargo.toml Cargo.lock package.json pnpm-workspace.yaml pnpm-lock.yaml"
      ;;
    android)
      echo "android-app/app android-app/core-data android-app/core-player android-app/core-cast android-app/build.gradle.kts android-app/settings.gradle.kts android-app/gradle"
      ;;
    tv)
      echo "android-app/app-tv android-app/core-data android-app/core-player android-app/core-cast android-app/build.gradle.kts android-app/settings.gradle.kts android-app/gradle"
      ;;
    ios)
      echo "ios crates packages scripts/ios-build.sh Cargo.toml Cargo.lock package.json pnpm-workspace.yaml pnpm-lock.yaml"
      ;;
  esac
}

cmd_status() {
  for client in desktop android tv ios; do
    local ver last_tag paths range count
    ver="$(read_client_version "$client")"
    last_tag="$(latest_tag_for_client "$client")"
    paths="$(client_paths "$client")"
    if [ -n "$last_tag" ]; then
      range="${last_tag}..HEAD"
    else
      range="HEAD"
    fi

    # shellcheck disable=SC2086
    count="$(git rev-list --count "$range" -- $paths 2>/dev/null || echo 0)"
    printf "%-8s version=%-8s last_tag=%-16s unreleased_commits=%s\n" \
      "$client" "$ver" "${last_tag:-none}" "$count"

    if [ "$count" -gt 0 ]; then
      # shellcheck disable=SC2086
      git log --oneline -n 8 "$range" -- $paths | sed 's/^/           /'
      if [ "$count" -gt 8 ]; then
        echo "           ... ($((count - 8)) more)"
      fi
    fi
  done
}

resolve_next_version() {
  local current="$1"
  local bump="$2"
  python3 - "$current" "$bump" <<'PY'
import re, sys

current, bump = sys.argv[1].strip(), sys.argv[2].strip().lstrip("vV")
m = re.match(r'^(\d+)\.(\d+)\.(\d+)$', current.split("-", 1)[0])
if not m:
    sys.exit(f"Current version '{current}' is not X.Y.Z")
major, minor, patch = map(int, m.groups())

if bump == "patch":
    print(f"{major}.{minor}.{patch + 1}")
elif bump == "minor":
    print(f"{major}.{minor + 1}.0")
elif bump == "major":
    print(f"{major + 1}.0.0")
elif re.match(r'^\d+\.\d+\.\d+(?:-[0-9A-Za-z.-]+)?$', bump):
    print(bump)
else:
    sys.exit(f"Invalid version or bump '{bump}'. Expected patch, minor, major, or X.Y.Z.")
PY
}

highest_version() {
  python3 - "$@" <<'PY'
import re, sys

def key(v):
    m = re.match(r'^(\d+)\.(\d+)\.(\d+)', v.lstrip("vV"))
    return tuple(map(int, m.groups())) if m else (0, 0, 0)

print(max(sys.argv[1:], key=key))
PY
}

apply_version_bump() {
  local scope="$1"
  local new_ver="$2"
  python3 - "$scope" "$new_ver" <<'PY'
import pathlib, re, sys

scope, new_ver = sys.argv[1], sys.argv[2]

def replace_once(path_str: str, pattern: str, repl: str, flags: int = 0) -> None:
    path = pathlib.Path(path_str)
    text = path.read_text(encoding="utf-8")
    updated, count = re.subn(pattern, repl, text, count=1, flags=flags)
    if count != 1:
        sys.exit(f"Failed to update version in {path_str} (matched {count} times)")
    path.write_text(updated, encoding="utf-8")

if scope in ("desktop", "all"):
    replace_once(
        "desktop/package.json",
        r'("version"\s*:\s*")([^"]+)(")',
        rf'\g<1>{new_ver}\g<3>',
    )
    replace_once(
        "desktop/src-tauri/tauri.conf.json",
        r'("version"\s*:\s*")([^"]+)(")',
        rf'\g<1>{new_ver}\g<3>',
    )
    replace_once(
        "desktop/src-tauri/Cargo.toml",
        r'(^version\s*=\s*")([^"]+)(")',
        rf'\g<1>{new_ver}\g<3>',
        flags=re.MULTILINE,
    )
    replace_once(
        "Cargo.lock",
        r'(name = "net-mirror-rust"\nversion = ")([^"]+)(")',
        rf'\g<1>{new_ver}\g<3>',
    )

if scope in ("android", "all"):
    replace_once(
        "android-app/app/build.gradle.kts",
        r'(\?:\s*")([0-9]+\.[0-9]+\.[0-9]+[^"]*)(")',
        rf'\g<1>{new_ver}\g<3>',
    )

if scope in ("tv", "all"):
    replace_once(
        "android-app/app-tv/build.gradle.kts",
        r'(\?:\s*")([0-9]+\.[0-9]+\.[0-9]+[^"]*)(")',
        rf'\g<1>{new_ver}\g<3>',
    )

if scope in ("ios", "all"):
    replace_once(
        "ios/package.json",
        r'("version"\s*:\s*")([^"]+)(")',
        rf'\g<1>{new_ver}\g<3>',
    )
    replace_once(
        "ios/src-tauri/tauri.conf.json",
        r'("version"\s*:\s*")([^"]+)(")',
        rf'\g<1>{new_ver}\g<3>',
    )
    replace_once(
        "ios/src-tauri/Cargo.toml",
        r'(^version\s*=\s*")([^"]+)(")',
        rf'\g<1>{new_ver}\g<3>',
        flags=re.MULTILINE,
    )
    replace_once(
        "Cargo.lock",
        r'(name = "mirror-ios"\nversion = ")([^"]+)(")',
        rf'\g<1>{new_ver}\g<3>',
    )

# Keep static fallback download URLs (and displayed unified version) in site/index.html current
site_index = pathlib.Path("site/index.html")
if site_index.is_file():
    tag = f"v{new_ver}" if scope == "all" else f"{scope}-v{new_ver}"
    base = f"https://github.com/devxsaurav/mirror/releases/download/{tag}/"

    if scope in ("desktop", "all"):
        desktop_assets = [
            (
                r'https://github\.com/devxsaurav/mirror/releases/download/[^"/]+/Mirror_[^"/]+_x64-setup\.exe',
                f"{base}Mirror_{new_ver}_x64-setup.exe",
            ),
            (
                r'https://github\.com/devxsaurav/mirror/releases/download/[^"/]+/Mirror_[^"/]+_x64_en-US\.msi',
                f"{base}Mirror_{new_ver}_x64_en-US.msi",
            ),
            (
                r'https://github\.com/devxsaurav/mirror/releases/download/[^"/]+/Mirror_[^"/]+_universal\.dmg',
                f"{base}Mirror_{new_ver}_universal.dmg",
            ),
            (
                r'https://github\.com/devxsaurav/mirror/releases/download/[^"/]+/Mirror_[^"/]+_amd64\.AppImage',
                f"{base}Mirror_{new_ver}_amd64.AppImage",
            ),
            (
                r'https://github\.com/devxsaurav/mirror/releases/download/[^"/]+/Mirror_[^"/]+_amd64\.deb',
                f"{base}Mirror_{new_ver}_amd64.deb",
            ),
            (
                r'https://github\.com/devxsaurav/mirror/releases/download/[^"/]+/Mirror-[^"/]+-1\.x86_64\.rpm',
                f"{base}Mirror-{new_ver}-1.x86_64.rpm",
            ),
        ]
        for pattern, repl in desktop_assets:
            replace_once("site/index.html", pattern, repl)

    if scope in ("android", "all"):
        replace_once(
            "site/index.html",
            r'https://github\.com/devxsaurav/mirror/releases/download/[^"/]+/Mirror-v[^"/]+-android\.apk',
            f"{base}Mirror-v{new_ver}-android.apk",
        )

    if scope in ("tv", "all"):
        replace_once(
            "site/index.html",
            r'https://github\.com/devxsaurav/mirror/releases/download/[^"/]+/Mirror-v[^"/]+-tv\.apk',
            f"{base}Mirror-v{new_ver}-tv.apk",
        )
        replace_once(
            "site/index.html",
            r'https://github\.com/devxsaurav/mirror/releases/download/[^"/]+/Mirror-v[^"/]+-tv-lite\.apk',
            f"{base}Mirror-v{new_ver}-tv-lite.apk",
        )

    if scope in ("ios", "all"):
        replace_once(
            "site/index.html",
            r'https://github\.com/devxsaurav/mirror/releases/download/[^"/]+/Mirror-v[^"/]+-ios-unsigned\.ipa',
            f"{base}Mirror-v{new_ver}-ios-unsigned.ipa",
        )

    if scope == "all":
        for el_id in ("version", "downloads-version", "footer-version"):
            replace_once(
                "site/index.html",
                rf'(id="{el_id}"[^>]*>)v[0-9]+\.[0-9]+\.[0-9]+(?:-[0-9A-Za-z.-]+)?(<)',
                rf"\g<1>v{new_ver}\g<2>",
            )
PY
}

if [ $# -lt 1 ]; then
  usage
  exit 1
fi

if [ "$1" = "-h" ] || [ "$1" = "--help" ]; then
  usage
  exit 0
fi

if [ "$1" = "status" ]; then
  cmd_status
  exit 0
fi

if [ $# -lt 2 ]; then
  usage
  exit 1
fi

SCOPE="$1"
BUMP="$2"
shift 2

DRY_RUN="false"
PUSH="false"
NO_TAG="false"
while [ $# -gt 0 ]; do
  case "$1" in
    --dry-run) DRY_RUN="true" ;;
    --push)    PUSH="true" ;;
    --no-tag)  NO_TAG="true" ;;
    -h|--help) usage; exit 0 ;;
    *) echo "Unknown option: $1" >&2; exit 1 ;;
  esac
  shift
done

case "$SCOPE" in
  desktop|android|tv|ios|all) ;;
  *) echo "Invalid scope '$SCOPE'. Expected desktop, android, tv, ios, or all." >&2; exit 1 ;;
esac

if [ "$DRY_RUN" != "true" ]; then
  if ! git diff --quiet || ! git diff --cached --quiet; then
    echo "Working tree has uncommitted changes. Commit or stash them before releasing." >&2
    exit 1
  fi
fi

if [ "$SCOPE" = "all" ]; then
  V_DESKTOP="$(read_client_version desktop)"
  V_ANDROID="$(read_client_version android)"
  V_TV="$(read_client_version tv)"
  V_IOS="$(read_client_version ios)"
  CURRENT_VER="$(highest_version "$V_DESKTOP" "$V_ANDROID" "$V_TV" "$V_IOS")"
else
  CURRENT_VER="$(read_client_version "$SCOPE")"
fi

NEW_VER="$(resolve_next_version "$CURRENT_VER" "$BUMP")"

case "$SCOPE" in
  desktop)
    TAG="desktop-v${NEW_VER}"
    COMMIT_MSG="Bump desktop to v${NEW_VER}"
    FILES=(
      desktop/package.json
      desktop/src-tauri/Cargo.toml
      Cargo.lock
      desktop/src-tauri/tauri.conf.json
      site/index.html
    )
    ;;
  android)
    TAG="android-v${NEW_VER}"
    COMMIT_MSG="Bump android mobile to v${NEW_VER}"
    FILES=(
      android-app/app/build.gradle.kts
      site/index.html
    )
    ;;
  tv)
    TAG="tv-v${NEW_VER}"
    COMMIT_MSG="Bump android tv to v${NEW_VER}"
    FILES=(
      android-app/app-tv/build.gradle.kts
      site/index.html
    )
    ;;
  ios)
    TAG="ios-v${NEW_VER}"
    COMMIT_MSG="Bump ios to v${NEW_VER}"
    FILES=(
      ios/package.json
      ios/src-tauri/Cargo.toml
      Cargo.lock
      ios/src-tauri/tauri.conf.json
      site/index.html
    )
    ;;
  all)
    TAG="v${NEW_VER}"
    COMMIT_MSG="Bump all clients to v${NEW_VER}"
    FILES=(
      desktop/package.json
      desktop/src-tauri/Cargo.toml
      Cargo.lock
      desktop/src-tauri/tauri.conf.json
      android-app/app/build.gradle.kts
      android-app/app-tv/build.gradle.kts
      ios/package.json
      ios/src-tauri/Cargo.toml
      ios/src-tauri/tauri.conf.json
      site/index.html
    )
    ;;
esac

if [ "$NO_TAG" != "true" ] && git rev-parse -q --verify "refs/tags/${TAG}" >/dev/null; then
  echo "Tag '${TAG}' already exists." >&2
  exit 1
fi

echo "Scope:   ${SCOPE}"
echo "Version: ${CURRENT_VER} -> ${NEW_VER}"
echo "Tag:     ${TAG}$([ "$NO_TAG" = "true" ] && echo ' (skipped via --no-tag)')"
echo "Files:   ${FILES[*]}"

if [ "$DRY_RUN" = "true" ]; then
  echo "[dry-run] No files modified, no commit or tag created."
  exit 0
fi

apply_version_bump "$SCOPE" "$NEW_VER"
git add "${FILES[@]}"
git commit -m "$COMMIT_MSG"

if [ "$NO_TAG" != "true" ]; then
  git tag -a "$TAG" -m "$COMMIT_MSG"
fi

if [ "$PUSH" = "true" ]; then
  if [ "$NO_TAG" != "true" ]; then
    git push --atomic --no-follow-tags origin HEAD "refs/tags/$TAG"
    echo "Pushed commit and tag ${TAG}."
  else
    git push origin HEAD
  fi
else
  echo ""
  echo "Created commit and tag locally. When ready to publish:"
  echo "  git push origin HEAD"
  if [ "$NO_TAG" != "true" ]; then
    echo "  git push origin ${TAG}"
  fi
fi
