# Mirror Android (`android-app/`)

Native Android streaming client built with **Kotlin**, **Jetpack Compose (Material 3)**, and **Media3 / ExoPlayer** for the NetMirror TV HTTP API (`tv.imgcdn.kim/newtv/*.php`).

> Part of the [Mirror](../README.md) monorepo. See [Architecture](../docs/architecture.md), [Building & Packaging](../docs/building.md), and [API Reference](../docs/api.md) for full details.

## Features

- **Unified Multi-OTT Browse & Search:** Switch between Netflix (`nf`), Prime Video (`pv`), and Hotstar (`hs`), or run parallel debounced search across all three with platform filter chips and recent queries.
- **Local SQLite Persistence (`MirrorDatabase`):** Cross-OTT Continue Watching rail with exact resume timestamps, Bookmarks (My List), Watch History, per-episode progress tracking, and persistent track preferences.
- **Native Media3 / ExoPlayer Playback:**
  - Plays disguised MPEG-TS HLS segments directly via OkHttp with `Referer: https://net52.cc`.
  - Landscape fullscreen player with swipe brightness & volume gestures, double-tap `±10s` seek, pinch/button zoom (`Fit` / `Fill` / `Zoom`), screen lock, playback speed (`0.75x–2x`), Picture-in-Picture, cleaned audio/subtitle/quality picker, 10-second auto-next episode countdown, `#EXTINF` end-of-stream guard, and silent HTTP `403`/`410` stream token recovery.
- **Offline MP4 Downloads (`Movies/Mirror`):**
  - Foreground-service download manager with 1–3 concurrent items and parallel HLS segment fetching.
  - Lossless MP4 transmuxing via `media3-transformer` exported directly to the public `Movies/Mirror` directory.
  - Automatic pause/resume across network changes, Wi-Fi-only constraints, and process restarts, plus mid-download token refresh and whole-season batch enqueueing.
- **In-App OTP Refresh & Settings:** Bottom sheet displaying the `otp.php` challenge image for manual 6-digit OTP entry, plus configurable Base URL, `x-requested-with`, and `Referer` overrides in Settings.
- **GitHub Releases Auto-Updater:** Checks [GitHub Releases](https://github.com/ksaurav24/mirror/releases) for new APK builds, downloads them in-app with live progress, and launches Android's package installer. Automatic checks can be disabled anytime in **Settings → App Updates**.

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

# Build debug APK
./gradlew assembleDebug

# Install onto a connected device/emulator
adb install -r app/build/outputs/apk/debug/app-debug.apk
```
