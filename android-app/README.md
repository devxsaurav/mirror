# Mirror Android & Android TV (`android-app/`)

Native Android multi-module Kotlin workspace producing both **Mirror Mobile** (`app/`) and lean **Mirror Android TV** (`app-tv/`) APKs built with **Jetpack Compose** and **Media3 / ExoPlayer** for the NetMirror TV HTTP API (`tv.imgcdn.kim/newtv/*.php`).

> Part of the [Mirror](../README.md) monorepo. See [Architecture](../docs/architecture.md), [Building & Packaging](../docs/building.md), [Changelog](../CHANGELOG.md), and [API Reference](../docs/api.md) for full details.

## Modules

- `core-data/` — Shared NetMirror API client, SQLite persistence (`MirrorDatabase`, `LocalRepository`), `AppPrefs`, watch progress & track logic, and GitHub Releases auto-updater.
- `core-player/` — Shared Media3 / ExoPlayer HLS pipeline with hardware-aware `StreamingProfile` (`Mobile`, `TvStandard`, `TvLowRam`) and WebVTT parser.
- `core-cast/` — Zero-cloud local LAN TV Remote & Cast protocol (mDNS/NSD, UDP broadcast `:8788`, `/24` subnet scan, pure-Kotlin HTTP/1.1 JSON server `:8787`, 4-digit PIN + Bearer auth, QR/deep-link pairing).
- `app/` — **Mirror Mobile** (`com.personal.mirror`): Material 3 touch UI, full-screen Settings hub, offline MP4 downloads, and TV Remote controller.
- `app-tv/` — **Mirror Android TV** (`com.personal.mirror.tv`): Lean, R8-minified 10-foot Warm Obsidian Cinema TV UI, `SurfaceView` low-RAM player, and LAN Cast receiver (no offline downloads).

## Features

- **Unified Multi-OTT Browse & Search:** Switch between Netflix (`nf`), Prime Video (`pv`), and Hotstar (`hs`), or run parallel debounced search across all three with platform filter chips and recent queries.
- **TV Remote & Zero-Cloud LAN Cast (Mobile ↔ TV & Desktop ↔ TV):**
  - Pair your phone or Mirror Desktop with Android TV via QR code (`mirror://pair` deep link + zero-permission Google Code Scanner), mDNS/UDP discovery, `/24` Wi-Fi subnet scan, or manual IP + 4-digit PIN.
  - Cast directly from Home, Title Details, or mid-playback; control playback, seek, next episode, audio, subtitles, and streaming quality from the redesigned mobile TV controller & mini-remote bar.
  - Automatic session token (OTP), API config, and live watch progress sync between paired devices and Android TV.
- **Local SQLite Persistence (`MirrorDatabase`):** Cross-OTT Continue Watching rail with exact resume timestamps (preserved across background process death and stream-expiry recovery), Bookmarks (My List), Watch History, per-episode progress tracking, and persistent track & quality preferences.
- **Home Screen Widgets (Mobile Only):** Resizable **Continue Watching (`4×2`)**, **Quick Bar (`4×1`)**, and scrollable **Up Next & Watchlist (`4×3`)** widgets styled in Warm Obsidian Cinema with 1-tap Resume, offline badges, and automatic refresh.
- **Native Media3 / ExoPlayer Playback:**
  - Plays disguised MPEG-TS HLS segments directly via OkHttp with `Referer: https://net52.cc`.
  - **Mobile:** Landscape fullscreen player with swipe brightness & volume gestures, double-tap `±10s` seek, pinch/button zoom (`Fit` / `Fill` / `Zoom`), screen lock, playback speed (`0.75x–2x`), Picture-in-Picture, cleaned audio/subtitle/quality picker, 10-second auto-next episode countdown, `#EXTINF` end-of-stream guard, and silent HTTP `403`/`410` stream token recovery.
  - **Android TV:** Hardware `SurfaceView` player tuned for low-RAM TV sticks with strict byte-capped buffers, D-pad/media key controls, and remote cast handoff.
- **Offline MP4 Downloads (`Movies/Mirror`, Mobile Only):**
  - Foreground-service download manager with 1–3 concurrent items and parallel HLS segment fetching.
  - Lossless MP4 transmuxing via `media3-transformer` exported directly to the public `Movies/Mirror` directory.
  - Automatic pause/resume across network changes, Wi-Fi-only constraints, and process restarts, plus mid-download token refresh and whole-season batch enqueueing.
- **Full-Screen Settings Hub & In-App OTP:** Dedicated Settings hub with organized sub-pages on Mobile (and grouped D-pad Settings + QR/keypad OTP dialog on TV), plus configurable Base URL, `x-requested-with`, and `Referer` overrides.
- **GitHub Releases Auto-Updater:** Checks [GitHub Releases](https://github.com/devxsaurav/mirror/releases) for new Mobile or TV APK builds, downloads them in-app with live progress, and launches Android's package installer. Automatic checks can be disabled anytime in **Settings → App Updates**.

> **Third-Party API Notice:** This directory contains only the native Android APK client. All catalog and media APIs are third-party services outside our control; we are not responsible for their availability or content.

## Requirements

- **Min SDK:** 24 (Android 7.0)
- **Compile / Target SDK:** 36
- **JDK:** 17

## Development

Configure `ANDROID_HOME` (or create `android-app/local.properties` with `sdk.dir=/path/to/Android/Sdk`), then run:

```bash
# Run unit tests
./gradlew testDebugUnitTest

# Build debug APKs (Mobile & Android TV)
./gradlew :app:assembleDebug :app-tv:assembleDebug

# Install onto a connected device/emulator
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app-tv/build/outputs/apk/debug/app-tv-debug.apk
```
