# Changelog

All notable changes to **Mirror** (Desktop, Android Mobile, and Android TV) are documented in this file.

## [v0.3.0] - 2026-12-04

### New: Mirror Android TV App (`android-app/app-tv/`)
- **Dedicated Lean Android TV APK (`Mirror-v0.3.0-android-tv.apk`):** Independent 10-foot Android TV client (`com.personal.mirror.tv`) targeting Android TV 7.0+ (API 24+, Target SDK 36).
- **Multi-Module Android Architecture:** Split `android-app/` into shared core libraries (`:core-data`, `:core-player`, `:core-cast`) feeding tailored Mobile (`:app`) and Android TV (`:app-tv`) APKs.
- **10-Foot Warm Obsidian Cinema UI:** Designed from the ground up for D-pad navigation with a focus-expanding left navigation rail, `MirrorLogoMark`, full-bleed hero carousel, D-pad poster carousels, segmented Library, grouped Settings, and dual-path OTP sign-in dialog (scannable QR code + built-in D-pad keypad).
- **Low-RAM Android TV Engineering:**
  - Omits offline downloads and `media3-transformer`, with R8 minification and resource shrinking enabled for release builds.
  - Hardware-aware `StreamingProfile.forTv` with strict byte-capped ExoPlayer buffers (14 MB cap / zero back-buffer on low-RAM sticks) and disabled disk segment caching to protect TV eMMC flash.
  - Coil configured for `RGB_565` decoding with tight RAM/disk caps and pre-playback image memory cleanup.
  - Hardware `SurfaceView` playback (`TvPlayerActivity`) with D-pad/media key handling, live audio/subtitle/quality controls, and silent HTTP `403`/`410` stream token recovery.

### New: TV Remote & Zero-Cloud LAN Cast (Mobile ↔ TV & Desktop ↔ TV)
- **Local LAN Cast Protocol (`core-cast` & `desktop/src-tauri/src/cast/`):**
  - Pure-Kotlin HTTP/1.1 JSON server on Android TV (`:8787`) protected by one-time 4-digit PIN pairing, Bearer token auth, rate limiting, and IPv6/CORS hardening.
  - Zero-cloud architecture: paired Mobile and Desktop clients send logical playback intents (`ott`, `titleId`, `contentId`, `positionMs`) so Android TV resolves streams directly on the local public IP—allowing phones to lock immediately and keeping native mid-stream `403`/`410` recovery working on TV.
- **Multi-Layer Discovery & Frictionless Pairing:**
  - Automatic mDNS/NSD (`_mirrorcast._tcp`) + UDP broadcast discovery (`:8788`), with an on-demand `/24` local Wi-Fi subnet scanner fallback and manual IP/host entry.
  - Scannable QR code & deep-link pairing on Android TV (`GET /pair` HTML bridge → `mirror://pair`), zero-permission Google Code Scanner on Android Mobile, 1-tap Confirm TV Pairing card, and pairing link paste on Desktop.
- **Full Remote Controls on Desktop & Mobile:**
  - **Mirror Desktop:** Slide-over **TV Remote Drawer** (`Ctrl+T` / `⌘T`), docked bottom **Now-Playing `CastMiniBar`**, Sidebar TV status/controls, **Play on TV** actions across Discover and Title Details, seamless **Cast Handoff** directly from the local video player, live Audio / Subtitle / Quality switching, and unified keyboard shortcuts (`Space`/`K`, `←`/`→`).
  - **Mirror Mobile:** Redesigned TV controller and pairing bottom sheets (`CastComponents.kt`), live mini-remote bar, and 1-tap **Play on TV** actions on Home, Detail, and Player screens.
- **Automatic Session, Config & Watch Progress Sync:**
  - Automatically syncs active playback session tokens (OTP) and custom API configuration from paired Mobile or Desktop clients to Android TV—eliminating manual OTP typing on TV remotes.
  - Periodically syncs live playback progress and history from Android TV back into Mobile and Desktop SQLite databases without overwriting newer local timestamps.

### UI / UX Improvements
- **Android Mobile Full-Screen Settings Redesign:** Replaced the legacy Settings bottom sheet with a dedicated full-screen **Settings Hub** and structured sub-pages (`SettingsScreen.kt` + `SettingsLogic.kt`) covering Account/OTP, Playback & Streaming Quality, Downloads, Paired TVs, API Configuration, Storage, and App Updates.
- **Android Mobile Browse & Detail Polish:**
  - Added collapsible sticky top bar on Title Details paired with floating Back & Cast controls.
  - Added confirmation dialog before clearing watch history and empty-state **Browse Home** action in Library.
  - Added Cast & Settings quick-access buttons with update notification badge across top-level mobile screens.
- **Mirror Desktop UI, Player & Reliability Improvements:**
  - Added Cast handoff & TV Remote integration across Sidebar, Discover, Title Details, Video Player, and Settings.
  - Cleanly restores native fullscreen, always-on-top mini-player state, and window dimensions on player unmount or handoff.
  - Added `Escape` key dismissal in `OtpModal`, stale-request cancellation guards when rapidly switching OTT platforms or seasons, debounced subtitle style persistence, `activeCues` fast-path for custom subtitle rendering, and smarter Watchlist empty-filter messaging.
  - Hardened Desktop Rust backend: SSRF protection on the local image proxy (`is_safe_public_http_url`), RFC-compliant `416 Range Not Satisfiable` responses for offline files, concurrent `RwLock` read path with `AtomicU64` LRU ticks in `ImageCache`, and throttled `mpv` watch progress writes with guaranteed flush on pause/exit.

### Versioning & Release Packaging
- Synchronized all client versions to **v0.3.0** across Desktop (`package.json`, `Cargo.toml`, `tauri.conf.json`), Android Mobile (`app/build.gradle.kts`), and Android TV (`app-tv/build.gradle.kts`).
- Release workflow (`.github/workflows/release.yml`) and Android CI (`.github/workflows/android.yml`) build and publish both `Mirror-v0.3.0-android.apk` (Mobile) and `Mirror-v0.3.0-android-tv.apk` (Android TV) alongside Linux and Windows desktop artifacts.

---

## [v0.2.3] - 2026-12-04
- Fixed Android streaming quality selection and added quality cap controls.
- Added top-right Info action on Android Continue Watching cards to open Title Details directly.
- Improved Android UI and UX across Search, Details, Home, Library, and Settings.

## [v0.2.2] - 2026-12-02
- Added background in-place desktop updates with a **Restart now / Later** prompt and compact Linux binary tarball packaging.

## [v0.2.1] - 2026-12-02
- Synced Android `versionName`/`versionCode` with release tags and hardened Android release APK builds.

## [v0.2.0] - 2026-12-02
- Added automated GitHub Releases workflow, third-party API notice, and in-app auto-updaters for Desktop and Android.
