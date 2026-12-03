<p align="center">
  <img src="desktop/assets/icon.svg" width="72" height="72" alt="Mirror logo">
</p>

<h1 align="center">Mirror</h1>

<p align="center">
  Cross-platform <strong>Desktop (Linux &amp; Windows)</strong> and native <strong>Android</strong> streaming clients for the NetMirror TV HTTP API.
</p>

---

## Third-Party API Notice & Project Scope

> **Important:** All catalog, metadata, and streaming APIs accessed by Mirror are **third-party services** that we do not own, host, operate, or control. **We are not responsible for those APIs**, their uptime, their content, or any changes or outages on the upstream providers.
>
> **What we built:** This repository contains **only the client software**:
> 1. The **UI frontend** (React / TypeScript desktop interface & Jetpack Compose Android interface)
> 2. The **Rust desktop application** (`desktop/`)
> 3. The **Android APK** (`android-app/`)
>
> Mirror does not host, mirror, or distribute any media files or backend APIs. It is published strictly as an independent, open-source client for educational and personal use. Users are solely responsible for complying with applicable laws and terms of service in their jurisdiction.

---

## Releases & Downloads

Pre-built binaries for **Linux**, **Windows**, and **Android** are published on [GitHub Releases](https://github.com/ksaurav24/mirror/releases/latest):

| Platform | Assets |
| --- | --- |
| **Linux** | `.AppImage`, `.deb`, `.rpm` |
| **Windows** | `*-setup.exe` (NSIS installer with bundled `ffmpeg`), `.msi` |
| **Android (Mobile)** | `Mirror-*-android.apk` (Android 7.0+ / API 24+) |
| **Android TV** | `Mirror-*-android-tv.apk` (Android TV 7.0+ / API 24+, lean & R8-optimized, no downloads) |

### Built-In Update Checker
Both **Mirror Desktop** and **Mirror Android** check [GitHub Releases](https://github.com/ksaurav24/mirror/releases) for newer versions and let you download updates directly inside the app (and launch the installer / Android package installer). You can toggle **Auto-check for updates** off at any time in **Settings → Updates** and still trigger manual checks whenever you like.

---

## Overview

| Client | Directory | Stack | Platforms |
| --- | --- | --- | --- |
| **Mirror Desktop** | [`desktop/`](desktop/) | Tauri v2, Rust (`axum`, `rusqlite`, `reqwest`, `souvlaki`), React 19, TypeScript, Tailwind CSS v4, `hls.js`, optional `mpv` | Linux (AppImage, `.deb`, `.rpm`), Windows (NSIS, MSI) |
| **Mirror Android** | [`android-app/app/`](android-app/app/) | Kotlin, Jetpack Compose (Material 3), Media3 / ExoPlayer, OkHttp, Coil, SQLite, LAN Cast Client | Android 7.0+ (API 24+, Target SDK 36) |
| **Mirror Android TV** | [`android-app/app-tv/`](android-app/app-tv/) | Kotlin, Compose 10-foot TV UI, Media3 (`SurfaceView` + low-RAM profile), LAN Cast Receiver, R8-minified | Android TV 7.0+ (API 24+, Target SDK 36) |

## Repository Structure

```text
mirror/
├── desktop/               # Rust + Tauri v2 desktop app (Linux & Windows)
├── android-app/           # Native Kotlin + Jetpack Compose Android app
├── docs/
│   ├── architecture.md    # Client architecture, HLS handling, storage, and downloads
│   ├── building.md        # Detailed build, test, and release packaging guide
│   └── api.md             # Third-party NetMirror TV HTTP API technical reference
├── .github/workflows/     # CI & automated GitHub Release workflows (Desktop & Android)
├── CONTRIBUTING.md        # Contribution & testing guidelines
└── LICENSE                # MIT License
```

## Feature Comparison

| Feature | Desktop (`desktop/`) | Android (`android-app/`) |
| --- | --- | --- |
| Multi-OTT catalog (`nf`, `pv`, `hs`) | Yes (`1` / `2` / `3` hotkeys) | Yes (top switcher) |
| Unified parallel cross-OTT search | Yes (`Ctrl+K` / `/`) | Yes (debounced + platform chips + recent queries) |
| Local Continue Watching & exact resume | Yes (SQLite) | Yes (SQLite) |
| Watchlist / Bookmarks & watched episode state | Yes | Yes |
| Per-series audio & subtitle track memory | Yes | Yes |
| In-app OTP token refresh | Yes (inline modal) | Yes (bottom sheet) |
| Embedded HLS player + mid-stream token recovery | Yes (`hls.js` + local Rust Axum proxy) | Yes (Media3 / ExoPlayer) |
| External native player engine | Optional `mpv` IPC (Unix socket / Named Pipe) | — |
| Picture-in-Picture / Mini-Player | Always-on-top Mini-Player (`P`) | System Picture-in-Picture |
| Offline downloads (MP4) | Background queue via `ffmpeg` remux | Parallel segment downloader + lossless Media3 MP4 export to `Movies/Mirror` |
| Up Next auto-play countdown | Yes | Yes (10s countdown) |
| OS media controls | Linux MPRIS + Windows SMTC | Android Media3 / system controls |
| GitHub Releases auto-updater (toggleable) | Yes (checks & downloads OS installer) | Yes (checks, downloads & installs APK) |
| Smart genre-strict recommendations | Yes (keyless Cinemeta/Wikipedia/Wikidata + inline Refine tuner) | Catalog "More Like This" |
| Optional TMDB metadata enrichment | Yes (bring your own key in Settings) | — |

## Quick Start

### Desktop (`desktop/`)

Prerequisites: Rust stable toolchain, Node.js 20+, `pnpm`, and platform Tauri dependencies (see [`docs/building.md`](docs/building.md)).

```bash
cd desktop
pnpm install --config.strict-dep-builds=false
pnpm tauri dev
```

Run tests and build a release bundle:

```bash
cargo test --manifest-path desktop/src-tauri/Cargo.toml
cd desktop && pnpm tauri build
```

### Android (`android-app/`)

Prerequisites: JDK 17 and Android SDK (API 36) with `ANDROID_HOME` configured (or `android-app/local.properties` containing `sdk.dir=/path/to/Android/Sdk`).

```bash
cd android-app
./gradlew testDebugUnitTest
./gradlew :app:assembleDebug :app-tv:assembleDebug
```

Debug APKs are written to `android-app/app/build/outputs/apk/debug/app-debug.apk` (Mobile) and `android-app/app-tv/build/outputs/apk/debug/app-tv-debug.apk` (Android TV).

## Documentation

- **[Architecture Overview](docs/architecture.md)** — How both clients handle the NetMirror API, disguised HLS segments, local persistence, downloads, and recommendations.
- **[Building & Packaging](docs/building.md)** — Full setup instructions for Linux, Windows, Android, and publishing GitHub Releases.
- **[API Reference](docs/api.md)** — Technical specification of the third-party NetMirror TV `/newtv/*.php` endpoints, headers, OTP flow, and HLS stream quirks.
- **[Desktop README](desktop/README.md)** — Desktop-specific details and commands.
- **[Android README](android-app/README.md)** — Android-specific details and controls.
- **[Contributing](CONTRIBUTING.md)** — Guidelines for submitting issues and pull requests.

## License

Licensed under the [MIT License](LICENSE).
