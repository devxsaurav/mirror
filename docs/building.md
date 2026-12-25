# Building & Packaging

This guide covers local development, testing, and release builds for **Mirror Desktop** (`desktop/`), **Mirror iOS / iPadOS** (`ios/`), and **Mirror Android** (`android-app/`).

---

## Mirror Desktop (`desktop/`)

### Prerequisites

- **Rust:** Stable toolchain (`rustup`, `rustc`, `cargo`)
- **Node.js:** v20+ (v22 recommended)
- **pnpm:** v10 (`corepack enable` or `npm i -g pnpm`)

#### Linux System Dependencies

**Debian / Ubuntu:**
```bash
sudo apt-get update
sudo apt-get install -y \
  libwebkit2gtk-4.1-dev \
  libappindicator3-dev \
  librsvg2-dev \
  patchelf \
  libdbus-1-dev \
  build-essential \
  pkg-config
```

**Arch Linux:**
```bash
sudo pacman -S --needed webkit2gtk-4.1 libappindicator-gtk3 librsvg patchelf dbus base-devel
```

Optional runtime tools on `PATH`:
- `ffmpeg` — required for offline MP4 downloads
- `mpv` — required only if using the optional native `mpv` playback engine

#### Windows System Dependencies

- Microsoft Visual Studio C++ Build Tools (Desktop development with C++)
- WebView2 Runtime (pre-installed on Windows 10/11)
- PowerShell 7 (`pwsh`) if using `pnpm tauri:build:win` to bundle static `ffmpeg.exe`
- Optional: `mpv` on `PATH` for the external `mpv` playback engine

#### macOS System Dependencies

- macOS 11 (Big Sur) or later
- Xcode Command Line Tools (`xcode-select --install`)
- Both Apple Silicon and Intel Rust targets for universal bundles:
  ```bash
  rustup target add aarch64-apple-darwin x86_64-apple-darwin
  ```
- Optional runtime tools via Homebrew (detected from `/opt/homebrew/bin`, `/usr/local/bin`, `/Applications/mpv.app`, and `PATH`):
  - `brew install ffmpeg` — required for offline MP4 downloads
  - `brew install mpv` — optional external hardware-accelerated player

### Development

Run all dependency installation and workspace checks from the **repository root**:

```bash
pnpm install
pnpm --filter net-mirror-rust tauri dev
```

### Testing & Type Checking

```bash
# TypeScript typecheck & Vitest unit tests across all workspace packages
pnpm -r typecheck
pnpm -r test
pnpm --filter net-mirror-rust build

# Rust formatting, clippy, and unit tests across crates/mirror-core & desktop/src-tauri
cargo fmt --all --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace
```

### Release Builds

**Linux (AppImage / `.deb` / `.rpm`):**
```bash
pnpm --filter net-mirror-rust tauri build
```

**Windows (standard installer):**
```bash
pnpm --filter net-mirror-rust tauri build
```

**Windows (self-contained installer with bundled static `ffmpeg.exe`):**
```powershell
pnpm --filter net-mirror-rust tauri:build:win
```

`pnpm --filter net-mirror-rust tauri:build:win` downloads the official static `ffmpeg.exe` into `desktop/src-tauri/bin/ffmpeg.exe` (gitignored) and builds with `desktop/src-tauri/tauri.windows.bundle.json`.

**macOS (Universal DMG & `.app`, ad-hoc signed):**
```bash
rustup target add aarch64-apple-darwin x86_64-apple-darwin
pnpm --filter net-mirror-rust tauri build --target universal-apple-darwin
```

Tauri automatically merges `desktop/src-tauri/tauri.macos.conf.json` (minimum macOS 11.0, ad-hoc signing identity `"-"`, `Entitlements.plist`, `Info.plist`, and overlay title bar). First launch on another Mac requires right-click → **Open** (or `xattr -dr com.apple.quarantine /Applications/Mirror.app`).

---

## Mirror Android (`android-app/`)

### Prerequisites

- **JDK 17** (Eclipse Temurin or OpenJDK 17)
- **Android SDK** with:
  - Platform SDK 36 (`platforms;android-36`)
  - Build Tools for API 36
  - Platform Tools (`adb`) if installing on a device or emulator

Set `ANDROID_HOME` (or `ANDROID_SDK_ROOT`), or create `android-app/local.properties` (gitignored):

```properties
sdk.dir=/path/to/your/Android/Sdk
```

### Unit Tests

```bash
cd android-app
./gradlew testDebugUnitTest
```

### Build Debug APKs (Mobile & Android TV)

```bash
cd android-app
./gradlew :app:assembleDebug :app-tv:assembleDebug
```

Outputs:
- Mobile: `android-app/app/build/outputs/apk/debug/app-debug.apk`
- Android TV: `android-app/app-tv/build/outputs/apk/debug/app-tv-debug.apk`

Install onto a connected device or running emulator:

```bash
adb install -r android-app/app/build/outputs/apk/debug/app-debug.apk
adb install -r android-app/app-tv/build/outputs/apk/debug/app-tv-debug.apk
```

### Build Release APKs

```bash
cd android-app
./gradlew :app:assembleRelease :app-tv:assembleRelease
```

> **Note:** Release APKs require signing before installation on Android devices. Configure a local keystore outside of Git (never commit `.jks` or `.keystore` files).

---

### Discord on Android TV (optional)

Android TV can show what is playing on the viewer's Discord profile through the Discord Social SDK. Discord doesn't allow the SDK to be redistributed, so it isn't in this repository. Without it the TV app builds as usual and leaves the Discord section out of Settings.

To include it:

1. Download the standalone C++ SDK from the [Discord Developer Portal](https://discord.com/developers/applications) (tested with 1.11).
2. Copy `lib/release/discord_partner_sdk.aar` from the archive to `android-app/app-tv/libs/`. Git ignores it.
3. Install NDK `28.2.13676358` and CMake `3.22.1` or newer from the Android SDK manager, then build `:app-tv`.

Releases built on GitHub fetch the same file from the private `mirror-private-sdk` repository, using the read-only `DISCORD_SDK_DEPLOY_KEY` secret. The release fails if the SDK is missing. To update it, replace the file in that repository.

Every release ships two TV apps: `Mirror-v<version>-tv.apk` with Discord and `Mirror-v<version>-tv-lite.apk` without it. Each one updates only to its own kind. They share a package name, so installing one over the other switches and keeps settings. To build the lite app when you have the SDK, add `-PmirrorDiscord=false`.

It adds about 7 MB to the release APK. The Discord application must have **Public Client** turned on. Its ID is `DISCORD_CLIENT_ID` in `app-tv/build.gradle.kts`, and an art asset named `mirror` is shown when a title has no poster.

## Mirror iOS / iPadOS (`ios/`)

See [`ios/README.md`](../ios/README.md) for full sideloading instructions (AltStore, SideStore, Sideloadly, `altstore-source.json`, and 7-day re-signing notes).

### Prerequisites (macOS Required for Xcode/IPA Builds)

- macOS with Xcode & Command Line Tools
- `xcodegen` (`brew install xcodegen`), `zip`, `unzip`, and Python 3
- Rust stable toolchain with iOS targets (`rustup target add aarch64-apple-ios aarch64-apple-ios-sim`)
- Node.js 22+ and `pnpm` v10

### Building & Testing

```bash
# Install workspace dependencies from repository root
pnpm install

# Build clean single-App-ID unsigned release IPA (ios/build/Mirror-unsigned.ipa)
./scripts/ios-build.sh --release

# Force-clean ios/src-tauri/gen/apple before rebuilding, or tag with a version suffix
./scripts/ios-build.sh --release --clean --version 0.1.0

# Verify Simulator compilation (aarch64-apple-ios-sim)
./scripts/ios-build.sh --simulator
```

Run iOS Rust and TypeScript unit tests on any host OS:

```bash
cargo test -p mirror-core --no-default-features
cargo test -p tauri-plugin-mirror-player -p mirror-ios
pnpm --filter mirror-ios typecheck
pnpm --filter mirror-ios test
```

---

## CI & Automated GitHub Releases

GitHub Actions workflows in [`.github/workflows/`](../.github/workflows/) automatically test, build, and publish releases:
- [`desktop.yml`](../.github/workflows/desktop.yml) — Workspace Rust & TypeScript checks (`cargo test --workspace`, `pnpm -r typecheck`, `pnpm -r test`), `.github/scripts` Python manifest tests, macOS `aarch64-apple-darwin` compilation check, and Linux & Windows Tauri bundles on changes under `desktop/`, `crates/`, `packages/`, or `.github/scripts/`
- [`ios.yml`](../.github/workflows/ios.yml) — Workspace TypeScript checks, `mirror-core --no-default-features` & iOS Rust tests (`tauri-plugin-mirror-player`, `mirror-ios`), `aarch64-apple-ios-sim` simulator check, and unsigned test IPA build (`Mirror-unsigned.ipa`) on changes under `ios/`, `crates/`, `packages/`, or iOS build scripts
- [`android.yml`](../.github/workflows/android.yml) — Gradle unit tests + debug APKs on changes under `android-app/`
- [`release.yml`](../.github/workflows/release.yml) — Tag-routed release pipeline that builds only the targeted client(s), computes `SHA256SUMS.txt`, publishes the GitHub Release, and updates the per-client `updates.json` manifest (with SHA-256 digests) and `altstore-source.json` iOS feed on the `releases-meta` branch.

### Independent Per-Client Releases

Clients version and release independently using scoped Git tags (LAN casting negotiates its own `protocolVersion`, so app versions do not need to match across platforms):

| Tag Pattern | Clients Built | GitHub "Latest" |
| :--- | :--- | :--- |
| `desktop-vX.Y.Z` | Desktop (Linux, Windows & macOS) | No (`make_latest: false`) |
| `android-vX.Y.Z` | Android Mobile (`:app`) | No (`make_latest: false`) |
| `tv-vX.Y.Z` | Android TV (`:app-tv`) | No (`make_latest: false`) |
| `ios-vX.Y.Z` | iOS / iPadOS (`ios/`, unsigned `.ipa`) | No (`make_latest: false`) |
| `vX.Y.Z` | All 4 clients (unified release) | Yes (`make_latest: true`) |

Desktop, Android/TV, and iOS auto-updaters read `updates.json` (with SHA-256 asset digests) from the `releases-meta` branch first (avoiding GitHub API rate limits and pagination) and fall back to filtering GitHub Releases by their own tag namespace; iOS also publishes an AltStore 2.0 / SideStore `altstore-source.json` feed on `releases-meta`.

### Publishing a New Release

1. Check which clients have unreleased commits (automatically accounts for shared `android-app/core-*` modules):
   ```bash
   ./scripts/release.sh status
   ```
2. Update `CHANGELOG.md` if needed, then bump and tag only the client(s) you want to ship:
   ```bash
   # Preview first (optional)
   ./scripts/release.sh tv patch --dry-run

   # Bump only Android TV and create tag tv-vX.Y.Z
   ./scripts/release.sh tv patch

   # Or release Desktop / Android Mobile / iOS / all clients
   ./scripts/release.sh desktop 0.3.4
   ./scripts/release.sh android patch
   ./scripts/release.sh ios patch
   ./scripts/release.sh all 0.3.3
   ```
3. Push the commit and tag (or pass `--push` to `scripts/release.sh`):
   ```bash
   git push origin HEAD
   git push origin tv-v0.3.4
   ```
4. (Optional) To sign the Android release APKs in CI, add these GitHub repository secrets:
   - `ANDROID_KEYSTORE_BASE64` — Base64-encoded `.jks`/`.keystore` file
   - `ANDROID_KEYSTORE_PASSWORD`
   - `ANDROID_KEY_ALIAS`
   - `ANDROID_KEY_PASSWORD` (defaults to keystore password if omitted)

   If signing secrets are not set, `release.yml` falls back to publishing installable debug APKs as `Mirror-v<version>-android.apk` / `Mirror-v<version>-tv.apk`.

### Merge a local branch and announce a release

Create an incoming webhook in the target Discord channel under Edit Channel →
Integrations → Webhooks. Store its URL as the repository Actions secret
`DISCORD_WEBHOOK_URL` using `gh secret set DISCORD_WEBHOOK_URL` at the terminal.
Paste the URL at the hidden prompt. No bot token is needed.

Commit the feature work and, for curated notes, add a matching heading such as
`## [v0.6.0]` in CHANGELOG.md. From a clean checkout run:

```bash
./scripts/merge-release.sh my-feature all 0.6.0
```

Scopes are desktop, android, tv, ios and all. A patch, minor or major bump
also works. The command updates local main, merges the local branch, bumps
versions and pushes main and the tag atomically. It requires direct push access.
If a merge conflicts, resolve it locally before using scripts/release.sh with
the scope, version and --push. The wrapper finishes at push time.

The final Publish Release job waits for the manifest and registered main push
workflows for the tagged commit. Each tag sends one message. Unified tags show
all four clients. Separate tags announce independently as each release finishes.
For a combined recap, run **Announce published Mirror releases** in Actions
with comma-separated published tags, one per platform. Test mode sends a real
message marked as historical and skips the main build check. Disable it only
for an intended extra announcement.

Use the following format in CHANGELOG.md for platform-specific highlights.
For a unified release use a single version such as `## [v0.6.0]` instead.
Only include shared notes if they apply to every listed platform.

```markdown
## [desktop-v0.6.0 / ios-v0.5.2]
### shared
- Improved subtitle timing.
### desktop
- Fixed keyboard navigation.
### ios
- Improved Picture in Picture controls.
```

Other supported headings are `### android` and `### tv`. Without curated notes
the script uses non-merge commit subjects for each platform's paths since its
previous client or unified tag. Shared commits may describe multiple clients.
Discord gets a short preview and the complete generated notes as an attachment.
If delivery fails, check Discord before rerunning the failed job to avoid duplicates.
