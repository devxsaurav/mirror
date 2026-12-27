<p align="center">
  <img src="desktop/assets/icon.svg" width="72" height="72" alt="Mirror logo">
</p>

<h1 align="center">Mirror</h1>

<p align="center">
  Cross-platform <strong>Desktop (Linux, Windows &amp; macOS)</strong>, native <strong>Android</strong>, lean <strong>Android TV</strong>, and sideloadable <strong>iOS / iPadOS</strong> streaming clients for the NetMirror TV HTTP API.
</p>

---

## Third-Party API Notice & Project Scope

> **Important:** All catalog, metadata, and streaming APIs accessed by Mirror are **third-party services** that we do not own, host, operate, or control. **We are not responsible for those APIs**, their uptime, their content, or any changes or outages on the upstream providers.
>
> **What we built:** This repository contains **only the client software**:
> 1. The **UI frontends** (React / TypeScript desktop & iOS interfaces, and Jetpack Compose Android / Android TV interfaces)
> 2. The **Rust desktop & iOS applications** (`desktop/`, `ios/`, and shared `crates/`)
> 3. The **Android & Android TV APKs** (`android-app/`)
>
> Mirror does not host, mirror, or distribute any media files or backend APIs. It is published strictly as an independent, open-source client for educational and personal use. Users are solely responsible for complying with applicable laws and terms of service in their jurisdiction.

---

## Releases & Downloads

Pre-built binaries for **Linux**, **Windows**, **macOS**, **Android**, and **iOS / iPadOS** are published on [GitHub Releases](https://github.com/devxsaurav/mirror/releases/latest):

| Platform | Assets |
| --- | --- |
| **Linux** | `.AppImage`, `.deb`, `.rpm` |
| **Windows** | `*-setup.exe` (NSIS installer with bundled `ffmpeg`), `.msi` |
| **macOS** | `*_universal.dmg` (macOS 11+, Apple Silicon &amp; Intel), `*_universal.app.tar.gz` (in-app updater) |
| **Android (Mobile)** | `Mirror-*-android.apk` (Android 7.0+ / API 24+) |
| **Android TV** | `Mirror-*-tv.apk` (Android TV 7.0+ / API 24+, lean & R8-optimized, no downloads), or `Mirror-*-tv-lite.apk` without Discord |
| **iOS / iPadOS (Sideload)** | `Mirror-*-ios-unsigned.ipa` (iOS 15.0+, sign via AltStore, SideStore, or Sideloadly; live `altstore-source.json` feed) |

### Installing on macOS

1. Download `Mirror_*_universal.dmg` from [GitHub Releases](https://github.com/devxsaurav/mirror/releases/latest), open it, and drag **Mirror** into **Applications**.
2. **First launch (ad-hoc signed, not notarized):** macOS Gatekeeper will warn about an unidentified developer the first time you open Mirror. Either:
   - Right-click **Mirror.app** in Applications → **Open** (or go to **System Settings → Privacy & Security → Open Anyway**), **or**
   - Clear the quarantine attribute in Terminal:
     ```bash
     xattr -dr com.apple.quarantine /Applications/Mirror.app
     ```
3. **Optional tools via Homebrew** (auto-detected from `/opt/homebrew/bin`, `/usr/local/bin`, and `PATH`):
   ```bash
   brew install ffmpeg   # Required for offline MP4 downloads
   brew install mpv      # Optional external hardware-accelerated player (or mpv.app in /Applications)
   ```

### Built-In Update Checker
**Mirror Desktop**, **Mirror Android (Mobile)**, **Mirror Android TV**, and **Mirror iOS / iPadOS** read the per-client `updates.json` manifest (with SHA-256 asset digests from `SHA256SUMS.txt`) and fall back to [GitHub Releases](https://github.com/devxsaurav/mirror/releases). Desktop and Android download and install updates in-app, while iOS hands off one-tap updates to SideStore / AltStore (or subscribes to the live `altstore-source.json` feed). You can toggle **Auto-check for updates** off at any time in **Settings → Updates** and still trigger manual checks whenever you like.

---

## Overview

| Client | Directory | Stack | Platforms |
| --- | --- | --- | --- |
| **Mirror Desktop** | [`desktop/`](desktop/) | Tauri v2, Rust (`axum`, `rusqlite`, `reqwest`, `souvlaki`, `mdns-sd`), React 19, TypeScript, Tailwind CSS v4, `hls.js`, optional `mpv`, LAN TV Remote | Linux (AppImage, `.deb`, `.rpm`), Windows (NSIS, MSI), macOS 11+ (Universal DMG & `.app.tar.gz`) |
| **Mirror Android** | [`android-app/app/`](android-app/app/) | Kotlin, Jetpack Compose (Material 3), Media3 / ExoPlayer, OkHttp, Coil, SQLite, LAN Cast Client | Android 7.0+ (API 24+, Target SDK 36) |
| **Mirror Android TV** | [`android-app/app-tv/`](android-app/app-tv/) | Kotlin, Compose 10-foot TV UI, Media3 (`SurfaceView` + low-RAM profile), LAN Cast Receiver, R8-minified | Android TV 7.0+ (API 24+, Target SDK 36) |
| **Mirror iOS / iPadOS** | [`ios/`](ios/) | Tauri v2, Rust (`mirror-core` without cast), React 19, TypeScript, Tailwind CSS v4, native `AVPlayer` (`tauri-plugin-mirror-player`) plugin | iOS / iPadOS 15.0+ (single-App-ID unsigned `.ipa` sideload + `altstore-source.json` feed) |

## Repository Structure

```text
mirror/
├── crates/                # Shared Rust core (`mirror-core`) & iOS AVPlayer plugin (`tauri-plugin-mirror-player`)
├── packages/              # Shared TypeScript client (`@mirror/client`) & UI (`@mirror/ui`)
├── desktop/               # Rust + Tauri v2 desktop app (Linux, Windows & macOS)
├── ios/                   # Rust + Tauri v2 iOS / iPadOS sideload app (native AVPlayer)
├── android-app/           # Native Kotlin + Jetpack Compose Android app
├── docs/
│   ├── architecture.md    # Client architecture, HLS handling, storage, and downloads
│   ├── building.md        # Detailed build, test, and release packaging guide
│   └── api.md             # Third-party NetMirror TV HTTP API technical reference
├── .github/workflows/     # CI & automated GitHub Release workflows (Desktop, Android, & iOS)
├── CONTRIBUTING.md        # Contribution & testing guidelines
└── LICENSE                # MIT License
```

## Movie discovery

Open **Explore** to browse **Trending** and **Highly rated** movies in separate rows. Scroll down for more rows by genre, or select a genre at the top to narrow both rankings. Choose **All** to return to the full selection. Open a poster to read the synopsis and check for matches in Mirror.

Movie and series details show the IMDb score beside the year when the provider supplies one or the title, type and release year identify a unique match. Series use their premiere year. No API key is required. See [how discovery and rating matches work](docs/movie-discovery.md).

## VegaPlay

Choose **VegaPlay** in the catalog switcher or press **5** on desktop. It browses like the other catalogs: a spotlight, rows, title pages with seasons and episodes, search and your watchlist. No NetMirror login is required.

Playback runs in VegaPlay's own player, embedded in Mirror without the rest of the site.

- **Android phone:** the player opens full screen in landscape. Tap for audio, subtitles, quality and episodes. Go back to leave.
- **Android TV:** Mirror's own controls work with the remote. Press OK to pause, Left or Right to seek, and Up or Down for episodes, audio, subtitles and quality.
- **Desktop:** the player opens in a window over the app. Press Play in the player if it doesn't start by itself.

Android phone and TV save your place, so titles appear in Continue Watching. Downloads and casting are unavailable for VegaPlay.

## Anime

Choose **Anime** in the catalog switcher or press **4** on desktop. Search by title, then choose **Subtitled** or **English dub** in the player. Anime uses AniList IDs for bookmarks and progress across source changes. No API key or NetMirror login is required.

On Android phones, enter an episode number to jump across the series or type a title to filter the current range. Switch between Grid and List for numbered tiles or episode details.

Android mobile and iOS can save supported anime episodes for offline playback. Choose an edition before downloading, then open **Downloads** to play it offline. Subtitled and dubbed editions are saved separately. Desktop and Android TV require a connection for anime playback.

Subtitle languages and opening or ending timestamps vary by episode and source. Choose manual skip buttons, automatic skipping, or off in Settings.

See the [provider guide](docs/anime-backend.md) and [desktop and iOS integration contract](docs/anime-contract.md).

## Feature Comparison

| Feature | Desktop (`desktop/`) | Android Mobile (`android-app/app/`) | Android TV (`android-app/app-tv/`) | iOS / iPadOS (`ios/`) |
| --- | --- | --- | --- | --- |
| Multi-OTT catalog (`nf`, `pv`, `hs`, `anime`) | Yes (`1` / `2` / `3` / `4` hotkeys) | Yes (top switcher) | Yes (left sidebar rail) | Yes (top switcher + iPad sidebar) |
| Unified parallel cross-OTT search | Yes (`Ctrl+K` / `/`) | Yes (debounced + platform chips + recent queries) | Yes (D-pad search) | Yes (debounced + platform chips + recent queries) |
| Offline profiles, PIN locks and History | Yes | Yes | Yes | Yes |
| Local Continue Watching & exact resume | Yes (SQLite + TV progress sync) | Yes (SQLite + TV progress sync) | Yes (SQLite) | Yes (SQLite) |
| Watchlist / Bookmarks & watched episode state | Yes | Yes | Yes | Yes |
| Per-series audio & subtitle track memory | Yes | Yes | Yes | Yes |
| In-app OTP token refresh | Yes (inline modal + auto-sync to TV) | Yes (bottom sheet + auto-sync to TV) | Yes (QR code, D-pad keypad, or auto-sync from paired device) | Yes (modal + mid-stream recovery) |
| Embedded HLS player + mid-stream token recovery | Yes (`hls.js` + local Rust Axum proxy) | Yes (Media3 / ExoPlayer) | Yes (Media3 `SurfaceView` + low-RAM profile) | Yes (native `AVPlayer` + local Rust Axum proxy) |
| TV Remote & Zero-Cloud LAN Cast | Yes (Controller: mDNS/UDP/subnet, PIN/link, `Ctrl+T`, Mini-Bar, Handoff) | Yes (Controller: QR/deep-link/PIN, mDNS/UDP/subnet, Mini-Remote, Handoff) | Yes (Receiver: `:8787` HTTP + `:8788` UDP, QR/PIN pairing) | — (compiled out in v1) |
| External native player engine | Optional `mpv` IPC (Unix socket on Linux/macOS / Named Pipe on Windows) | — | — | Native `AVPlayer` |
| Picture-in-Picture / Mini-Player | Native PiP on macOS + Always-on-top Mini-Player (`P`) | System Picture-in-Picture | — | System PiP + AirPlay + Background Audio |
| Home screen widgets | — | Continue Watching, Quick Bar & Up Next/Watchlist widgets | — | — (omitted to keep sideloading single-App-ID) |
| Offline downloads | Background queue via `ffmpeg` remux (MP4) | Parallel HLS downloads and direct anime MP4s saved to `Movies/Mirror` | Intentionally omitted (keeps TV APK & storage lean) | Local HLS folders and direct anime MP4s played via the local proxy |
| Up Next auto-play countdown | Yes | Yes (10s countdown) | Yes | Yes (8s countdown) |
| OS media controls | Linux MPRIS + Windows SMTC + macOS Now Playing | Android Media3 / system controls | Android TV D-pad & media keys | iOS Control Center / Lock Screen Now Playing |
| GitHub Releases auto-updater (toggleable) | Yes (background in-place update / OS installer, SHA-256 verified) | Yes (checks, downloads & installs APK) | Yes (checks, downloads & installs TV APK) | Yes (in-app checker + one-tap SideStore / AltStore handoff & `altstore-source.json` feed) |
| Smart genre-strict recommendations | Yes (keyless Cinemeta/Wikipedia/Wikidata + inline Refine tuner) | Catalog "More Like This" | Catalog "More Like This" | Catalog "More Like This" |
| Optional TMDB metadata enrichment | Yes (bring your own key in Settings) | — | — | — |

## Profiles on a shared device

Your existing library stays with **Main**. Open the profile menu or Settings to add another viewer. Each viewer has a separate watchlist, History, search history and resume position. A profile stays on the device where you created it. Pairing a TV does not link viewers.

- Choose a bundled picture or preview a public HTTPS image. Mirror keeps a square thumbnail for offline use and discards the link.
- If you set a four-digit PIN, keep the optional recovery code somewhere safe. A PIN protects against casual access. It does not encrypt media or prevent access by a device administrator.
- Removing a title from Continue Watching hides it until you play it again. Removing it from History resets its progress and watched episodes. Your watchlist stays intact.
- **Downloads are shared.** Deleting a download removes it for everyone on this device. Deleting a profile leaves the downloads in place.

**Before downgrading desktop or iOS**, keep a backup of your library from before the profiles upgrade. Older versions cannot save progress to the new database format.

## Quick Start

### Desktop (`desktop/`)

Prerequisites: Rust stable toolchain, Node.js 20+ (v22 recommended), `pnpm` v10, and platform Tauri dependencies (see [`docs/building.md`](docs/building.md)). Run commands from the **repository root**:

```bash
pnpm install
pnpm --filter net-mirror-rust tauri dev
```

Run workspace tests and build a release bundle:

```bash
pnpm -r typecheck
pnpm -r test
cargo test --workspace
pnpm --filter net-mirror-rust tauri build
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

- **[Changelog](CHANGELOG.md)** — Detailed release history and what's new in each version.
- **[Architecture Overview](docs/architecture.md)** — How Desktop, iOS / iPadOS, Android Mobile, and Android TV handle the NetMirror API, disguised HLS segments, LAN Cast, local persistence, downloads, widgets, and recommendations.
- **[Building & Packaging](docs/building.md)** — Full setup instructions for Linux, Windows, macOS, iOS, Android, and publishing GitHub Releases.
- **[API Reference](docs/api.md)** — Technical specification of the third-party NetMirror TV `/newtv/*.php` endpoints, headers, OTP flow, and HLS stream quirks.
- **[Desktop README](desktop/README.md)** — Desktop-specific details and commands.
- **[Android README](android-app/README.md)** — Android-specific details and controls.
- **[iOS / iPadOS README](ios/README.md)** — Sideloading instructions (AltStore / SideStore / Sideloadly), 7-day re-sign notes, features, and macOS build guide.
- **[Contributing](CONTRIBUTING.md)** — Guidelines for submitting issues and pull requests.

## License

Licensed under the [MIT License](LICENSE).
