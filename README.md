<p align="center">
  <img src="desktop/assets/icon.svg" width="72" height="72" alt="Mirror logo">
</p>

<h1 align="center">Mirror</h1>

<p align="center">
  Cross-platform <strong>Desktop (Linux &amp; Windows)</strong> and native <strong>Android</strong> streaming clients for the NetMirror TV HTTP API.
</p>

---

## Overview

**Mirror** is a monorepo containing two native clients built around the stateless NetMirror TV JSON API (`tv.imgcdn.kim/newtv/*.php`), providing unified multi-OTT browsing (**Netflix**, **Prime Video**, and **Hotstar**), local watch progress and watchlists, offline MP4 downloads, and native HLS playback without WebView scraping or external accounts.

| Client | Directory | Stack | Platforms |
| --- | --- | --- | --- |
| **Mirror Desktop** | [`desktop/`](desktop/) | Tauri v2, Rust (`axum`, `rusqlite`, `reqwest`, `souvlaki`), React 19, TypeScript, Tailwind CSS v4, `hls.js`, optional `mpv` | Linux (AppImage, `.deb`, `.rpm`), Windows (NSIS, MSI) |
| **Mirror Android** | [`android-app/`](android-app/) | Kotlin, Jetpack Compose (Material 3), Media3 / ExoPlayer, OkHttp, Coil, SQLite | Android 7.0+ (API 24+, Target SDK 36) |

## Repository Structure

```text
mirror/
├── desktop/               # Rust + Tauri v2 desktop app (Linux & Windows)
├── android-app/           # Native Kotlin + Jetpack Compose Android app
├── docs/
│   ├── architecture.md    # Client architecture, HLS handling, storage, and downloads
│   ├── building.md        # Detailed build, test, and packaging guide
│   └── api.md             # NetMirror TV HTTP API technical reference
├── .github/workflows/     # CI workflows for Desktop (Linux/Windows) & Android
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
./gradlew assembleDebug
```

The debug APK is written to `android-app/app/build/outputs/apk/debug/app-debug.apk`.

## Documentation

- **[Architecture Overview](docs/architecture.md)** — How both clients handle the NetMirror API, disguised HLS segments, local persistence, downloads, and recommendations.
- **[Building & Packaging](docs/building.md)** — Full setup instructions for Linux, Windows (including self-contained bundled `ffmpeg.exe`), and Android.
- **[API Reference](docs/api.md)** — Technical specification of the NetMirror TV `/newtv/*.php` endpoints, headers, OTP flow, and HLS stream quirks.
- **[Desktop README](desktop/README.md)** — Desktop-specific details and commands.
- **[Android README](android-app/README.md)** — Android-specific details and controls.
- **[Contributing](CONTRIBUTING.md)** — Guidelines for submitting issues and pull requests.

## Disclaimer

This project is an independent, unofficial open-source client created for educational and personal use. It does not host, store, or distribute any media content, and is not affiliated with or endorsed by Netflix, Amazon Prime Video, Disney+ Hotstar, or NetMirror. Users are solely responsible for complying with applicable laws and terms of service in their jurisdiction.

## License

Licensed under the [MIT License](LICENSE).
