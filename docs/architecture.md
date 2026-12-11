# Architecture

Mirror provides native clients across **Mirror Desktop** (`desktop/`), **Mirror iOS / iPadOS** (`ios/`), and **Mirror Android / Android TV** (`android-app/`) — all targeting the same stateless NetMirror TV HTTP API (`tv.imgcdn.kim/newtv/*.php`).

## Shared Protocol Challenges

All clients solve the same set of upstream quirks documented in [`api.md`](api.md):

1. **Stateless Header-Driven API:** Catalog selection (`ott: nf | pv | hs`), client identification (`x-requested-with`, `User-Agent`), and playback authorization (`usertoken`) are sent via HTTP headers with no cookies.
2. **Disguised HLS Segments:** Media segments are MPEG-TS streams (`0x47` sync byte) served with non-video extensions (`.woff2`, `.jpg`, `.js`) and matching MIME types (`font/woff2`, `image/jpeg`), requiring `Referer: https://net52.cc`.
3. **IP-Bound, Time-Limited Stream Tokens:** `player.php` returns a tokenized master playlist URL whose signed child URLs are tied to the client's public IP and expire after a bounded window. Both clients detect HTTP `403`/`410` mid-stream failures and transparently re-resolve playback from the current timestamp.
4. **Understated `#EXTINF` Durations:** Media playlist durations can under-report actual media length; playback and completion logic handle end-of-stream gracefully without stalling.
5. **Loose Upstream JSON & Artwork Templates:** Upstream JSON fields alternate between string, integer, and `null`, and artwork URLs are derived from per-OTT placeholder templates (`------------------`).

---

## Shared Workspace, Desktop & iOS Architecture (`crates/`, `packages/`, `desktop/`, `ios/`)

Mirror's Tauri clients are organized as a **Cargo + pnpm workspace** so platform-neutral Rust core logic and React/TypeScript state & UI components are shared cleanly across **Mirror Desktop** (`desktop/`, Linux/Windows/macOS) and **Mirror iOS / iPadOS** (`ios/`, iOS 15.0+ sideload):

```text
Mirror Workspace (root Cargo.toml + pnpm-workspace.yaml)
├── crates/
│   ├── mirror-core/                    # Platform-neutral Rust core (zero tauri/souvlaki/dirs/subprocess deps)
│   │   ├── netmirror/                  # Stateless HTTP client + configurable ApiConfig overrides
│   │   ├── hls.rs                      # Shared HLS manifest parsing, variant selection, URI rewriting, SRT->VTT
│   │   ├── tracks.rs                   # ISO-639-2->1 normalization, prefix stripping, completion thresholds
│   │   ├── resume.rs                   # Series CTA, Up Next episode resolution & resume target selection
│   │   ├── proxy/                      # Local Axum proxy (HLS, images, offline MP4 + local HLS folder routes,
│   │   │                               #   configurable CORS origins + TAURI_DEV_HOST support)
│   │   ├── db/                         # SQLite (rusqlite) with millisecond watch_progress migration & Up Next
│   │   ├── cache/                      # Disk + concurrent RwLock in-memory artwork cache (caller-injected dir)
│   │   ├── metadata/                   # Optional BYOK TMDB metadata enrichment
│   │   ├── recommend/                  # Keyless genre-strict recommendations + optional static embeddings
│   │   ├── cast/                       # Optional (`cast` feature) LAN TV Remote & Cast protocol + traits
│   │   ├── downloader/                 # Background HLS downloader with pluggable Remuxer trait (incl. NoRemuxHlsRemuxer)
│   │   ├── updater/                    # Pure semver, SHA-256 manifest parsing, scoped tag & asset selection
│   │   └── events.rs                   # Platform-neutral EventSink trait replacing Tauri AppHandle::emit
│   ├── tauri-plugin-mirror-player/     # iOS native AVPlayerViewController plugin (PiP, AirPlay, Now Playing)
│   └── tauri-plugin-mirror-widgets/    # iOS WidgetKit App Group sync + timeline reload bridge
├── packages/mirror-client/             # Platform-neutral TS types, injectable invoke/listen bridge, formatters,
│                                       #   track/subtitle helpers, and Zustand domain stores (Vitest-tested)
├── packages/ui/                        # Shared presentational React components & design tokens (tokens.css)
├── desktop/                            # Thin Tauri v2 Desktop shell (React 19 + Vite 6 + Tailwind v4 + Rust)
│   ├── src/                            # Desktop shell UI (Sidebar, VideoPlayer + usePlaybackEngine, SettingsView)
│   └── src-tauri/src/                  # Thin Tauri commands, EventSink/DeviceName/FfmpegRemuxer impls,
│                                       #   #[cfg(desktop)] player_mpv, media_controls (souvlaki), deps, theme, updater
└── ios/                                # Thin Tauri v2 iOS / iPadOS shell (React 19 + Vite 6 + Tailwind v4 + Rust)
    ├── src/                            # Mobile/iPad shell UI, `mirror://` deep-link router, in-app update checker
    ├── src-tauri/                      # Rust shell (`mirror-core` with `default-features = false`, NoRemuxHlsRemuxer,
    │                                   #   widget snapshot sync, `Info.ios.plist`, `Mirror.entitlements`)
    └── widget-extension/               # Native SwiftUI WidgetKit extension (`MirrorWidgets.appex`: Continue Watching,
                                        #   Quick Bar, Up Next & Watchlist; injected via `scripts/ios-configure-widgets.py`)
```

### Key Design Decisions
- **Trait-Decoupled Core (`crates/mirror-core`):** All OS/Tauri-specific behavior (`EventSink`, `Remuxer`, `DeviceNameProvider`, filesystem directories, CORS origins) is injected by the host shell. Desktop binds `TauriEventSink`, `FfmpegRemuxer`, and `DesktopDeviceNameProvider`, while iOS compiles `mirror-core` with `default-features = false` (omitting LAN cast) and uses `NoRemuxHlsRemuxer` (serving local `.m3u8` + `.ts` folders via the proxy's `/offline/{id}/{*asset}` route).
- **Dual Video Engine & Native HLS Parity:** Desktop's `VideoPlayer` delegates playback lifecycle to `usePlaybackEngine`, supporting `hls.js` on MSE-capable webviews, a full native-HLS adapter (`loadedmetadata` seek, `audioTracks`/`textTracks` selection, and `401`/`NO_TOKEN` probe to trigger OTP), offline playback, and optional external `mpv`. On iOS, `tauri-plugin-mirror-player` launches native `AVPlayerViewController` directly against the local Axum proxy with PiP, AirPlay, background audio, and Control Center Now Playing.
- **iOS WidgetKit Extension, Deep Links & Sideload Updates:** `tauri-plugin-mirror-widgets` writes JSON widget snapshots and cached artwork into the shared App Group container (`group.<bundleId>`) and reloads `MirrorWidgets.appex` timelines. Widget taps route into Mirror via the `mirror://` custom URL scheme (`tab`, `detail`, `resume`, `resume-latest`). For updates, iOS checks `updates.json` (with SHA-256 asset digests) and offers one-tap SideStore/AltStore handoff alongside the automatically published `altstore-source.json` feed on `releases-meta`.
- **Self-Contained Windows Packaging:** Windows release builds can bundle a static `ffmpeg.exe` via `desktop/scripts/fetch-windows-ffmpeg.ps1` and `desktop/src-tauri/tauri.windows.bundle.json` so offline downloads require no separate user installation.
- **Configurable Upstream Overrides & Zero-Auth-Friction Recommendations:** Base URL, `x-requested-with`, `User-Agent`, and `Referer` are persisted in `AppSettings.apiConfig` (editable in Settings → Advanced / API with reset-to-defaults). `More like this` defaults to NetMirror's native `detail.suggest` with zero external requests until the user opts into `Refine`.

---

## Android Architecture (`android-app/`)

Mirror Android is a **Gradle multi-module Kotlin monorepo** producing two tailored native APKs from shared core libraries:

```text
android-app/
├── core-data/        # Shared API (NetMirrorClient, Models), SQLite (MirrorDatabase, LocalRepository),
│                     # AppPrefs, WatchProgressLogic, TrackLogic, PlayRequest, AppUpdater (Mobile/TV)
├── core-player/      # Shared Media3/ExoPlayer HLS pipeline with hardware-aware StreamingProfile
│                     # (Mobile vs TvStandard vs TvLowRam) & WebVttParser — NO media3-transformer
├── core-cast/        # Local LAN Controller <-> TV protocol: NSD/mDNS + UDP (:8788) + /24 subnet
│                     # discovery, pure-Kotlin ServerSocket HTTP/1.1 JSON server (:8787, 4-digit PIN
│                     # + Bearer auth, QR /pair deep link), TvCastClient, and paired device stores
├── app/              # Mobile APK (com.personal.mirror)
│   ├── data/download/# Mobile-only offline HLS -> MP4 downloader + media3-transformer + MobileMirrorDatabase
│   ├── cast/         # MobileCastManager (discovers TVs, pairs via PIN, casts PlayRequest, syncs OTP)
│   ├── player/       # Touch PlayerActivity (gestures, PiP, zoom, lock, speed, auto-next)
│   └── ui/           # Material 3 touch UI + Cast picker, mini-remote bar, and Play on TV actions
└── app-tv/           # Lean Android TV APK (com.personal.mirror.tv) — NO downloads, R8-minified
    ├── remote/       # TvCastController (hosts LAN HTTP server, NSD advertiser, command bus)
    ├── player/       # Hardware SurfaceView TvPlayerActivity (D-pad & media keys, 403/410 recovery)
    └── ui/           # 10-foot Warm Obsidian Cinema TV UI (left nav rail, D-pad carousels,
                      # Phone Remote PIN pairing screen, built-in D-pad OTP keypad)
```

### Key Design Decisions
- **Native Media3 Pipeline:** Uses `media3-exoplayer-hls` with `media3-datasource-okhttp` so `Referer` headers and disguised MPEG-TS segments play natively without a local HTTP proxy.
- **Low-Resource Android TV Optimization:** `app-tv` omits the entire download stack and `media3-transformer`, enables R8 minification + resource shrinking, forces `RGB_565` Coil decoding with `8–12%` RAM / `24–44 MB` disk caps and clears image memory before entering playback, disables ExoPlayer disk segment caching to protect TV eMMC flash, and enforces strict byte-capped buffers via `StreamingProfile.forTv(context)` (`14 MB` cap / zero back-buffer on `isLowRamDevice` TV sticks).
- **Zero-Cloud Mobile & Desktop → TV Handoff (`core-cast` & `desktop/src-tauri/src/cast/`):** Both Android Mobile and Mirror Desktop send logical playback intents (`ott`, `titleId`, `contentId`, `positionMs`, optional `userToken`) over LAN HTTP after a one-time 4-digit PIN or QR/link pairing. The TV resolves `player.php` directly on the same public IP—so the controller can lock or close immediately, mid-stream 403/410 recovery works natively on TV, session tokens auto-sync without typing OTPs on a TV remote, and TV watch progress merges back into local SQLite libraries.
- **Resilient Offline Downloads (Mobile Only):** Mobile downloads run in a `dataSync` foreground service with parallel segment fetching, automatic pause/resume across connectivity changes, mid-download `403`/`410` token refresh, and lossless MP4 transmuxing via `media3-transformer` directly into public `Movies/Mirror` storage.
- **Configurable Upstream Overrides:** Base URL, `x-requested-with`, and `Referer` values are stored in `AppPrefs` and editable from Settings so users can adapt if upstream hosts change.
