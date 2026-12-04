# Building & Packaging

This guide covers local development, testing, and release builds for both **Mirror Desktop** (`desktop/`) and **Mirror Android** (`android-app/`).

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

### Development

```bash
cd desktop
pnpm install --config.strict-dep-builds=false
pnpm tauri dev
```

### Testing & Type Checking

```bash
cd desktop
pnpm build
cargo test --manifest-path src-tauri/Cargo.toml
```

### Release Builds

**Linux (AppImage / `.deb` / `.rpm`):**
```bash
cd desktop
pnpm tauri build
```

**Windows (standard installer):**
```bash
cd desktop
pnpm tauri build
```

**Windows (self-contained installer with bundled static `ffmpeg.exe`):**
```powershell
cd desktop
pnpm tauri:build:win
```

`pnpm tauri:build:win` downloads the official static `ffmpeg.exe` into `desktop/src-tauri/bin/ffmpeg.exe` (gitignored) and builds with `src-tauri/tauri.windows.bundle.json`.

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

## CI & Automated GitHub Releases

GitHub Actions workflows in [`.github/workflows/`](../.github/workflows/) automatically test, build, and publish releases:
- [`desktop.yml`](../.github/workflows/desktop.yml) — Rust unit tests + Linux & Windows Tauri bundles on changes under `desktop/`
- [`android.yml`](../.github/workflows/android.yml) — Gradle unit tests + debug APK on changes under `android-app/`
- [`release.yml`](../.github/workflows/release.yml) — Builds Linux, Windows (with bundled `ffmpeg.exe`), and Android APK release assets, computes `SHA256SUMS.txt`, and publishes a GitHub Release automatically.

### Publishing a New Release

1. Bump versions in `desktop/package.json`, `desktop/src-tauri/Cargo.toml`, `desktop/src-tauri/tauri.conf.json`, `android-app/app/build.gradle.kts`, and `android-app/app-tv/build.gradle.kts` (`versionCode` and `versionName`), and update `CHANGELOG.md`.
2. Commit and push a semver tag:
   ```bash
   git tag v0.3.0
   git push origin v0.3.0
   ```
3. (Optional) To sign the Android release APK in CI, add these GitHub repository secrets:
   - `ANDROID_KEYSTORE_BASE64` — Base64-encoded `.jks`/`.keystore` file
   - `ANDROID_KEYSTORE_PASSWORD`
   - `ANDROID_KEY_ALIAS`
   - `ANDROID_KEY_PASSWORD` (defaults to keystore password if omitted)

   If signing secrets are not set, `release.yml` falls back to publishing the installable debug APK as `Mirror-<tag>-android.apk`.
