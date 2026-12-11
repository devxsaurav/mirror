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

for cmd in xcodebuild cargo pnpm zip unzip python3; do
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

GENERATED_IPA="$(find "$GEN_APPLE_DIR/build/arm64" -maxdepth 2 -name '*.ipa' 2>/dev/null | head -n 1 || true)"
if [ -n "$GENERATED_IPA" ] && [ -f "$GENERATED_IPA" ]; then
  cp "$GENERATED_IPA" "$UNSIGNED_IPA"
else
  # Fallback: package directly from the unsigned .xcarchive if Tauri only produced an archive.
  APP_BUNDLE="$(find "$GEN_APPLE_DIR/build" -path '*.xcarchive/Products/Applications/*.app' -maxdepth 5 2>/dev/null | head -n 1 || true)"
  if [ -z "$APP_BUNDLE" ]; then
    echo "error: neither .ipa nor .xcarchive/*.app found under $GEN_APPLE_DIR/build" >&2
    exit 1
  fi
  STAGE_DIR="$(mktemp -d)"
  trap 'rm -rf "$STAGE_DIR"' EXIT
  mkdir -p "$STAGE_DIR/Payload"
  cp -R "$APP_BUNDLE" "$STAGE_DIR/Payload/Mirror.app"
  (cd "$STAGE_DIR" && zip -qry "$UNSIGNED_IPA" Payload)
fi

if unzip -l "$UNSIGNED_IPA" | grep -q "Payload/Mirror.app/PlugIns/MirrorWidgets.appex"; then
  echo "==> Verified embedded widget extension: Payload/Mirror.app/PlugIns/MirrorWidgets.appex"
else
  echo "error: MirrorWidgets.appex not detected inside $UNSIGNED_IPA" >&2
  rm -f "$UNSIGNED_IPA"
  exit 1
fi

python3 - "$UNSIGNED_IPA" <<'PY' || { rm -f "$UNSIGNED_IPA"; exit 1; }
import plistlib, sys, zipfile

ipa_path = sys.argv[1]
with zipfile.ZipFile(ipa_path, "r") as zf:
    app_plist = plistlib.loads(zf.read("Payload/Mirror.app/Info.plist"))
    ext_plist = plistlib.loads(zf.read("Payload/Mirror.app/PlugIns/MirrorWidgets.appex/Info.plist"))

ns_ext = ext_plist.get("NSExtension") or {}
ext_point = ns_ext.get("NSExtensionPointIdentifier")
if ext_point != "com.apple.widgetkit-extension":
    sys.exit(f"error: MirrorWidgets.appex Info.plist missing NSExtensionPointIdentifier=com.apple.widgetkit-extension (got {ext_point!r})")

app_ver = app_plist.get("CFBundleShortVersionString")
ext_ver = ext_plist.get("CFBundleShortVersionString")
if not ext_ver or ext_ver != app_ver:
    sys.exit(f"error: MirrorWidgets.appex CFBundleShortVersionString ({ext_ver!r}) does not match Mirror.app ({app_ver!r})")

app_group = ext_plist.get("MirrorAppGroupIdentifier")
if not app_group:
    sys.exit("error: MirrorWidgets.appex Info.plist missing MirrorAppGroupIdentifier")

print(f"==> Verified MirrorWidgets.appex Info.plist (point={ext_point}, version={ext_ver}, appGroup={app_group})")
PY

if [ -n "$VERSION" ]; then
  VERSIONED_IPA="$OUTPUT_DIR/Mirror-v${VERSION}-ios-unsigned.ipa"
  cp "$UNSIGNED_IPA" "$VERSIONED_IPA"
  echo "==> Packaged $VERSIONED_IPA"
fi

echo "==> Packaged $UNSIGNED_IPA"
ls -lh "$OUTPUT_DIR"/*.ipa
