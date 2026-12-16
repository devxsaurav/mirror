#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
IOS_DIR="$ROOT_DIR/ios"
TAURI_DIR="$IOS_DIR/src-tauri"
GEN_APPLE_DIR="$TAURI_DIR/gen/apple"

MODE="release"
VERSION=""
OUTPUT_DIR="$IOS_DIR/build"
CLEAN="false"

usage() {
  cat <<'EOF'
Usage:
  ./scripts/ios-build.sh [--release | --simulator] [--clean] [--version X.Y.Z] [--output-dir DIR]

Options:
  --release         Build unsigned release IPA for aarch64-apple-ios via Tauri CLI (--no-sign).
                    (default)
  --simulator       Build debug app for aarch64-apple-ios-sim (iphonesimulator) without signing
                    to verify compilation in CI or local development.
  --clean           Remove ios/src-tauri/gen/apple and regenerate the Xcode project before building.
  --version X.Y.Z   Version suffix for release output (creates Mirror-vX.Y.Z-ios-unsigned.ipa
                    in addition to Mirror-unsigned.ipa).
  --output-dir DIR  Output directory for .ipa files (default: ios/build).
EOF
}

while [ $# -gt 0 ]; do
  case "$1" in
    --release)
      MODE="release"
      shift
      ;;
    --simulator)
      MODE="simulator"
      shift
      ;;
    --clean)
      CLEAN="true"
      shift
      ;;
    --version)
      if [ $# -lt 2 ] || [ -z "${2:-}" ] || [[ "$2" == -* ]]; then
        echo "error: --version requires a value." >&2
        usage >&2
        exit 1
      fi
      VERSION="$2"
      shift 2
      ;;
    --output-dir)
      if [ $# -lt 2 ] || [ -z "${2:-}" ] || [[ "$2" == -* ]]; then
        echo "error: --output-dir requires a value." >&2
        usage >&2
        exit 1
      fi
      OUTPUT_DIR="$2"
      shift 2
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "Unknown option: $1" >&2
      usage >&2
      exit 1
      ;;
  esac
done

if [ "$(uname -s)" != "Darwin" ]; then
  echo "error: iOS builds require macOS with Xcode installed (current OS: $(uname -s))." >&2
  exit 1
fi

for cmd in xcodebuild codesign cargo pnpm zip unzip python3; do
  if ! command -v "$cmd" >/dev/null 2>&1; then
    echo "error: required tool '$cmd' was not found in PATH." >&2
    exit 1
  fi
done

if ! command -v xcodegen >/dev/null 2>&1; then
  echo "error: required tool 'xcodegen' was not found in PATH (install via 'brew install xcodegen')." >&2
  exit 1
fi

mkdir -p "$OUTPUT_DIR"
OUTPUT_DIR="$(cd "$OUTPUT_DIR" && pwd)"

if command -v rustup >/dev/null 2>&1; then
  if [ "$MODE" = "simulator" ]; then
    rustup target add aarch64-apple-ios-sim
  else
    rustup target add aarch64-apple-ios
  fi
fi

# cargo-mobile2 requires a non-empty team ID during Xcode project generation even when
# Tauri builds unsigned with --no-sign (CODE_SIGNING_ALLOWED=NO).
export APPLE_DEVELOPMENT_TEAM="${APPLE_DEVELOPMENT_TEAM:-0000000000}"

cd "$ROOT_DIR"

PROJECT_YML="$GEN_APPLE_DIR/project.yml"
TAURI_CONF="$TAURI_DIR/tauri.conf.json"
INFO_IOS_PLIST="$TAURI_DIR/Info.ios.plist"

NEED_INIT="false"
if [ "$CLEAN" = "true" ]; then
  echo "==> Cleaning $GEN_APPLE_DIR (--clean)..."
  rm -rf "$GEN_APPLE_DIR"
  NEED_INIT="true"
elif [ ! -d "$GEN_APPLE_DIR" ] || [ ! -f "$PROJECT_YML" ]; then
  rm -rf "$GEN_APPLE_DIR"
  NEED_INIT="true"
elif [ -f "$TAURI_CONF" ] && [ "$TAURI_CONF" -nt "$PROJECT_YML" ]; then
  echo "==> $TAURI_CONF is newer than $PROJECT_YML; regenerating Xcode project..."
  rm -rf "$GEN_APPLE_DIR"
  NEED_INIT="true"
elif [ -f "$INFO_IOS_PLIST" ] && [ "$INFO_IOS_PLIST" -nt "$PROJECT_YML" ]; then
  echo "==> $INFO_IOS_PLIST is newer than $PROJECT_YML; regenerating Xcode project..."
  rm -rf "$GEN_APPLE_DIR"
  NEED_INIT="true"
fi

if [ "$NEED_INIT" = "true" ]; then
  echo "==> Generating Xcode project via 'tauri ios init --ci'..."
  (cd "$IOS_DIR" && pnpm tauri ios init --ci)
fi

echo "==> Configuring MirrorWidgets WidgetKit extension..."
python3 "$ROOT_DIR/scripts/ios-configure-widgets.py" --root "$ROOT_DIR" --gen-apple "$GEN_APPLE_DIR"

echo "==> Regenerating Xcode project via xcodegen..."
xcodegen generate --spec "$GEN_APPLE_DIR/project.yml" --project "$GEN_APPLE_DIR"

if [ "$MODE" = "simulator" ]; then
  echo "==> Building Mirror iOS for Simulator (aarch64-sim, unsigned)..."
  (cd "$IOS_DIR" && pnpm tauri ios build --ci --debug --target aarch64-sim --no-sign)
  echo "==> iOS Simulator build succeeded."
  exit 0
fi

echo "==> Building unsigned Mirror iOS IPA (aarch64, release, --no-sign)..."
(cd "$IOS_DIR" && pnpm tauri ios build --ci --target aarch64 --no-sign)

UNSIGNED_IPA="$OUTPUT_DIR/Mirror-unsigned.ipa"
rm -f "$UNSIGNED_IPA"

STAGE_DIR="$(mktemp -d)"
trap 'rm -rf "$STAGE_DIR"' EXIT

GENERATED_IPA="$(find "$GEN_APPLE_DIR/build/arm64" -maxdepth 2 -name '*.ipa' 2>/dev/null | head -n 1 || true)"
if [ -n "$GENERATED_IPA" ] && [ -f "$GENERATED_IPA" ]; then
  unzip -q "$GENERATED_IPA" -d "$STAGE_DIR"
else
  # Fallback: package directly from the unsigned .xcarchive if Tauri only produced an archive.
  APP_BUNDLE="$(find "$GEN_APPLE_DIR/build" -path '*.xcarchive/Products/Applications/*.app' -maxdepth 5 2>/dev/null | head -n 1 || true)"
  if [ -z "$APP_BUNDLE" ]; then
    echo "error: neither .ipa nor .xcarchive/*.app found under $GEN_APPLE_DIR/build" >&2
    exit 1
  fi
  mkdir -p "$STAGE_DIR/Payload"
  cp -R "$APP_BUNDLE" "$STAGE_DIR/Payload/Mirror.app"
fi

STAGED_APP="$STAGE_DIR/Payload/Mirror.app"
STAGED_EXT="$STAGED_APP/PlugIns/MirrorWidgets.appex"
MAIN_ENTITLEMENTS="$GEN_APPLE_DIR/Mirror.entitlements"
WIDGET_ENTITLEMENTS="$GEN_APPLE_DIR/MirrorWidgets/MirrorWidgets.entitlements"

if [ ! -d "$STAGED_APP" ]; then
  echo "error: Payload/Mirror.app not found in staged IPA" >&2
  exit 1
fi
if [ ! -d "$STAGED_EXT" ]; then
  echo "error: MirrorWidgets.appex not detected inside $STAGED_APP/PlugIns" >&2
  exit 1
fi
if [ ! -f "$MAIN_ENTITLEMENTS" ] || [ ! -f "$WIDGET_ENTITLEMENTS" ]; then
  echo "error: generated entitlements missing ($MAIN_ENTITLEMENTS / $WIDGET_ENTITLEMENTS)" >&2
  exit 1
fi

# `tauri ios build --no-sign` compiles with CODE_SIGNING_ALLOWED=NO, which skips `codesign` and
# leaves both Mach-O binaries with ZERO embedded entitlements. Sideloaders (AltStore, SideStore,
# Sideloadly) read `com.apple.security.application-groups` from the binaries' embedded signature
# entitlements to provision a shared App Group container. Ad-hoc signing (`--sign -`) requires no
# Apple Developer certificate while embedding valid XML+DER entitlements inside-out.
echo "==> Ad-hoc signing staged bundles with App Group entitlements (inside-out)..."
if [ -d "$STAGED_APP/Frameworks" ]; then
  while IFS= read -r -d '' fw; do
    codesign --force --sign - --timestamp=none "$fw"
  done < <(find "$STAGED_APP/Frameworks" -maxdepth 1 \( -name '*.framework' -o -name '*.dylib' \) -print0)
fi
codesign --force --sign - --timestamp=none --entitlements "$WIDGET_ENTITLEMENTS" "$STAGED_EXT"
codesign --force --sign - --timestamp=none --entitlements "$MAIN_ENTITLEMENTS" "$STAGED_APP"

python3 - "$STAGED_APP" "$STAGED_EXT" <<'PY'
import plistlib
import subprocess
import sys
from pathlib import Path

app_dir = Path(sys.argv[1])
ext_dir = Path(sys.argv[2])

app_plist = plistlib.loads((app_dir / "Info.plist").read_bytes())
ext_plist = plistlib.loads((ext_dir / "Info.plist").read_bytes())

app_bundle_id = str(app_plist.get("CFBundleIdentifier") or "").strip()
ext_bundle_id = str(ext_plist.get("CFBundleIdentifier") or "").strip()
if not app_bundle_id:
    sys.exit("error: Mirror.app Info.plist missing CFBundleIdentifier")
expected_ext_id = f"{app_bundle_id}.MirrorWidgets"
if ext_bundle_id != expected_ext_id:
    sys.exit(
        f"error: MirrorWidgets.appex CFBundleIdentifier ({ext_bundle_id!r}) does not match expected {expected_ext_id!r}"
    )

ns_ext = ext_plist.get("NSExtension") or {}
ext_point = ns_ext.get("NSExtensionPointIdentifier")
if ext_point != "com.apple.widgetkit-extension":
    sys.exit(
        f"error: MirrorWidgets.appex Info.plist missing NSExtensionPointIdentifier=com.apple.widgetkit-extension (got {ext_point!r})"
    )

app_ver = app_plist.get("CFBundleShortVersionString")
ext_ver = ext_plist.get("CFBundleShortVersionString")
if not ext_ver or ext_ver != app_ver:
    sys.exit(
        f"error: MirrorWidgets.appex CFBundleShortVersionString ({ext_ver!r}) does not match Mirror.app ({app_ver!r})"
    )

app_build = app_plist.get("CFBundleVersion")
ext_build = ext_plist.get("CFBundleVersion")
if not ext_build or ext_build != app_build:
    sys.exit(
        f"error: MirrorWidgets.appex CFBundleVersion ({ext_build!r}) does not match Mirror.app ({app_build!r})"
    )

app_group_plist = str(app_plist.get("MirrorAppGroupIdentifier") or "").strip()
ext_group_plist = str(ext_plist.get("MirrorAppGroupIdentifier") or "").strip()
expected_group = f"group.{app_bundle_id}"
if not app_group_plist or app_group_plist != expected_group:
    sys.exit(
        f"error: Mirror.app Info.plist MirrorAppGroupIdentifier ({app_group_plist!r}) does not match expected {expected_group!r}"
    )
if not ext_group_plist or ext_group_plist != app_group_plist:
    sys.exit(
        f"error: MirrorWidgets.appex Info.plist MirrorAppGroupIdentifier ({ext_group_plist!r}) does not match Mirror.app ({app_group_plist!r})"
    )

def read_entitlements(bundle_path: Path) -> dict:
    proc = subprocess.run(
        ["codesign", "-d", "--entitlements", ":-", str(bundle_path)],
        capture_output=True,
        check=False,
    )
    if proc.returncode != 0:
        stderr = proc.stderr.decode("utf-8", errors="replace").strip()
        sys.exit(f"error: codesign failed to read entitlements from {bundle_path}: {stderr}")
    raw = proc.stdout
    start = raw.find(b"<?xml")
    if start == -1:
        start = raw.find(b"<plist")
    end = raw.rfind(b"</plist>")
    if start == -1 or end == -1:
        sys.exit(f"error: no XML entitlements plist embedded in {bundle_path}")
    return plistlib.loads(raw[start : end + len(b"</plist>")])

app_ents = read_entitlements(app_dir)
ext_ents = read_entitlements(ext_dir)
app_groups = list(app_ents.get("com.apple.security.application-groups") or [])
ext_groups = list(ext_ents.get("com.apple.security.application-groups") or [])

if expected_group not in app_groups:
    sys.exit(
        f"error: Mirror.app embedded entitlements missing {expected_group!r} (got {app_groups!r})"
    )
if expected_group not in ext_groups:
    sys.exit(
        f"error: MirrorWidgets.appex embedded entitlements missing {expected_group!r} (got {ext_groups!r})"
    )
if app_groups != ext_groups:
    sys.exit(
        f"error: embedded App Group entitlements differ between Mirror.app ({app_groups!r}) and MirrorWidgets.appex ({ext_groups!r})"
    )

print(
    f"==> Verified Mirror.app + MirrorWidgets.appex "
    f"(id={ext_bundle_id}, version={ext_ver} ({ext_build}), point={ext_point}, groups={app_groups})"
)
PY

(cd "$STAGE_DIR" && zip -qry "$UNSIGNED_IPA" Payload)

unzip -Z1 "$UNSIGNED_IPA" > "$STAGE_DIR/ipa-files.txt"
if ! grep -Fxq < "$STAGE_DIR/ipa-files.txt" "Payload/Mirror.app/PlugIns/MirrorWidgets.appex/Info.plist"; then
  echo "error: MirrorWidgets.appex not detected inside $UNSIGNED_IPA" >&2
  rm -f "$UNSIGNED_IPA"
  exit 1
fi
if ! grep -Fxq < "$STAGE_DIR/ipa-files.txt" "Payload/Mirror.app/_CodeSignature/CodeResources" \
  || ! grep -Fxq < "$STAGE_DIR/ipa-files.txt" "Payload/Mirror.app/PlugIns/MirrorWidgets.appex/_CodeSignature/CodeResources"; then
  echo "error: expected ad-hoc _CodeSignature/CodeResources missing inside $UNSIGNED_IPA" >&2
  rm -f "$UNSIGNED_IPA"
  exit 1
fi
echo "==> Verified embedded widget extension and ad-hoc entitlement signatures in $UNSIGNED_IPA"

if [ -n "$VERSION" ]; then
  VERSIONED_IPA="$OUTPUT_DIR/Mirror-v${VERSION}-ios-unsigned.ipa"
  cp "$UNSIGNED_IPA" "$VERSIONED_IPA"
  echo "==> Packaged $VERSIONED_IPA"
fi

echo "==> Packaged $UNSIGNED_IPA"
ls -lh "$OUTPUT_DIR"/*.ipa
