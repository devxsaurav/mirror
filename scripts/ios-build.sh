#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
IOS_DIR="$ROOT_DIR/ios"
TAURI_DIR="$IOS_DIR/src-tauri"
GEN_APPLE_DIR="$TAURI_DIR/gen/apple"

MODE="release"
VERSION=""
OUTPUT_DIR="$IOS_DIR/build"

usage() {
  cat <<'EOF'
Usage:
  ./scripts/ios-build.sh [--release | --simulator] [--version X.Y.Z] [--output-dir DIR]

Options:
  --release         Build release archive for aarch64-apple-ios without code signing
                    and package an unsigned .ipa (Payload/Mirror.app). (default)
  --simulator       Build for aarch64-apple-ios-sim (iphonesimulator) without code signing
                    to verify compilation in CI or local development.
  --version X.Y.Z   Version suffix for release output (creates Mirror-vX.Y.Z-ios-unsigned.ipa
                    in addition to Mirror-unsigned.ipa).
  --output-dir DIR  Output directory for archives and .ipa files (default: ios/build).
EOF
}

while [ $# -gt 0 ]; do
  case "$1" in
    --release) MODE="release" ;;
    --simulator) MODE="simulator" ;;
    --version)
      VERSION="${2:-}"
      shift
      ;;
    --output-dir)
      OUTPUT_DIR="${2:-}"
      shift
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
  shift
done

if [ "$(uname -s)" != "Darwin" ]; then
  echo "error: iOS builds require macOS with Xcode installed (current OS: $(uname -s))." >&2
  exit 1
fi

for cmd in xcodebuild cargo pnpm python3 zip; do
  if ! command -v "$cmd" >/dev/null 2>&1; then
    echo "error: required tool '$cmd' was not found in PATH." >&2
    exit 1
  fi
done

mkdir -p "$OUTPUT_DIR"
OUTPUT_DIR="$(cd "$OUTPUT_DIR" && pwd)"

if command -v rustup >/dev/null 2>&1; then
  if [ "$MODE" = "simulator" ]; then
    rustup target add aarch64-apple-ios-sim
  else
    rustup target add aarch64-apple-ios
  fi
fi

cd "$ROOT_DIR"

echo "==> Building Mirror iOS frontend..."
pnpm --filter mirror-ios build

if [ ! -d "$GEN_APPLE_DIR" ]; then
  echo "==> Generating Xcode project via 'tauri ios init --ci'..."
  # cargo-mobile2 requires a non-empty team ID during project generation even when
  # xcodebuild builds unsigned with CODE_SIGNING_ALLOWED=NO DEVELOPMENT_TEAM="".
  (cd "$IOS_DIR" && APPLE_DEVELOPMENT_TEAM="${APPLE_DEVELOPMENT_TEAM:-0000000000}" pnpm tauri ios init --ci)
fi

XCODEPROJ="$(find "$GEN_APPLE_DIR" -maxdepth 1 -name '*.xcodeproj' | head -n 1)"
if [ -z "$XCODEPROJ" ]; then
  echo "error: could not locate generated .xcodeproj in $GEN_APPLE_DIR" >&2
  exit 1
fi

SCHEME_BASENAME="$(basename "$XCODEPROJ" .xcodeproj)"
SCHEME="${SCHEME_BASENAME}_iOS"
BUILD_CONFIG="$( [ "$MODE" = "simulator" ] && echo "debug" || echo "release" )"

if XCODE_LIST_JSON="$(xcodebuild -list -json -project "$XCODEPROJ" 2>/dev/null)"; then
  DETECTED_SCHEME="$(python3 -c '
import json, sys
data = json.loads(sys.stdin.read())
schemes = data.get("project", {}).get("schemes", [])
for s in schemes:
    if s.lower().endswith("_ios"):
        print(s)
        break
else:
    if schemes:
        print(schemes[0])
' <<< "$XCODE_LIST_JSON" || true)"
  if [ -n "$DETECTED_SCHEME" ]; then
    SCHEME="$DETECTED_SCHEME"
  fi
  DETECTED_CONFIG="$(python3 -c '
import json, sys
want = sys.argv[1].lower()
data = json.loads(sys.stdin.read())
configs = data.get("project", {}).get("configurations", [])
for c in configs:
    if c.lower() == want:
        print(c)
        break
' "$BUILD_CONFIG" <<< "$XCODE_LIST_JSON" || true)"
  if [ -n "$DETECTED_CONFIG" ]; then
    BUILD_CONFIG="$DETECTED_CONFIG"
  fi
fi

TARGET_PLIST="$(find "$GEN_APPLE_DIR" -maxdepth 2 -path '*_iOS/Info.plist' | head -n 1)"

if [ -n "$TARGET_PLIST" ] && [ -f "$TAURI_DIR/Info.ios.plist" ]; then
  echo "==> Ensuring Info.ios.plist keys are merged into $TARGET_PLIST..."
  python3 - "$TARGET_PLIST" "$TAURI_DIR/Info.ios.plist" <<'PY'
import plistlib, pathlib, sys

dst_path = pathlib.Path(sys.argv[1])
src_path = pathlib.Path(sys.argv[2])

with dst_path.open("rb") as f:
    dst = plistlib.load(f)
with src_path.open("rb") as f:
    src = plistlib.load(f)

def deep_merge(target, overlay):
    for k, v in overlay.items():
        if isinstance(v, dict) and isinstance(target.get(k), dict):
            deep_merge(target[k], v)
        else:
            target[k] = v

deep_merge(dst, src)
with dst_path.open("wb") as f:
    plistlib.dump(dst, f)
PY
fi

if [ "$MODE" = "simulator" ]; then
  echo "==> Building iOS Simulator target (aarch64-apple-ios-sim, scheme=$SCHEME, config=$BUILD_CONFIG)..."
  xcodebuild \
    -project "$XCODEPROJ" \
    -scheme "$SCHEME" \
    -configuration "$BUILD_CONFIG" \
    -sdk iphonesimulator \
    -destination "generic/platform=iOS Simulator" \
    ARCHS=arm64 \
    ONLY_ACTIVE_ARCH=NO \
    CODE_SIGNING_ALLOWED=NO \
    CODE_SIGNING_REQUIRED=NO \
    CODE_SIGNING_STYLE=Manual \
    CODE_SIGN_IDENTITY="" \
    DEVELOPMENT_TEAM="" \
    PROVISIONING_PROFILE_SPECIFIER="" \
    build
  echo "==> iOS Simulator build succeeded."
  exit 0
fi

ARCHIVE_PATH="$OUTPUT_DIR/Mirror.xcarchive"
rm -rf "$ARCHIVE_PATH"

echo "==> Archiving unsigned release for aarch64-apple-ios (scheme=$SCHEME, config=$BUILD_CONFIG)..."
xcodebuild \
  -project "$XCODEPROJ" \
  -scheme "$SCHEME" \
  -configuration "$BUILD_CONFIG" \
  -sdk iphoneos \
  -destination "generic/platform=iOS" \
  -archivePath "$ARCHIVE_PATH" \
  ARCHS=arm64 \
  CODE_SIGNING_ALLOWED=NO \
  CODE_SIGNING_REQUIRED=NO \
  CODE_SIGNING_STYLE=Manual \
  CODE_SIGN_IDENTITY="" \
  DEVELOPMENT_TEAM="" \
  PROVISIONING_PROFILE_SPECIFIER="" \
  archive

APP_BUNDLE="$(find "$ARCHIVE_PATH/Products/Applications" -maxdepth 1 -name '*.app' | head -n 1)"
if [ -z "$APP_BUNDLE" ]; then
  echo "error: Mirror.app not found inside $ARCHIVE_PATH/Products/Applications" >&2
  exit 1
fi

STAGE_DIR="$(mktemp -d)"
trap 'rm -rf "$STAGE_DIR"' EXIT
mkdir -p "$STAGE_DIR/Payload"
cp -R "$APP_BUNDLE" "$STAGE_DIR/Payload/Mirror.app"

UNSIGNED_IPA="$OUTPUT_DIR/Mirror-unsigned.ipa"
rm -f "$UNSIGNED_IPA"
(cd "$STAGE_DIR" && zip -qry "$UNSIGNED_IPA" Payload)

if [ -n "$VERSION" ]; then
  VERSIONED_IPA="$OUTPUT_DIR/Mirror-v${VERSION}-ios-unsigned.ipa"
  cp "$UNSIGNED_IPA" "$VERSIONED_IPA"
  echo "==> Packaged $VERSIONED_IPA"
fi

echo "==> Packaged $UNSIGNED_IPA"
ls -lh "$OUTPUT_DIR"/*.ipa
