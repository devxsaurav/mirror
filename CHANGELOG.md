# Changelog

All notable changes to **Mirror** (Desktop, Android Mobile, Android TV, and iOS / iPadOS) are documented in this file.

## Unreleased

## [v0.5.5] - 2026-12-27

### shared
- Added VegaPlay as a catalog beside Netflix, Prime Video, Hotstar and Anime, with its own rows, title pages, search results and watchlist entries. Playback uses VegaPlay's own embedded player, so downloads and casting are unavailable for its titles.
- Added offline profiles. Existing libraries move into Main. Each viewer can choose an avatar and protect their library with a PIN.
- Separated History from Continue Watching. Hiding a title preserves resume progress. Downloads stay shared across viewers on the same device.
- Refreshed the interface.
- Restricted TV progress updates to the viewer who started the cast. Update both devices to keep cast progress working.
- Reduced repeated requests when choosing an anime source.

### desktop
- Prepares the next episode while you watch, and slows downloads during playback.
- Press 5 to open VegaPlay.

### android
- Plays VegaPlay titles full screen in landscape, and saves your place in Continue Watching.
- Prepares the next episode while you watch, and slows downloads when playback needs the bandwidth.

### tv
- Plays VegaPlay titles with Mirror's own remote controls, including episodes, audio, subtitles and quality. Your place is saved in Continue Watching.

## [v0.5.4] - 2026-12-25

### shared
- Fixed subtitles running early or late on Netflix, Prime Video and Hotstar titles, including existing downloads. If you set your own subtitle offset on desktop, reset it to 0.

### desktop
- Rebuilt downloads: up to 6 at once, faster transfers, retries, and a choice of languages. Anime downloads now compare sources for quality and subtitles.
- Anime streams now adapt quality to your connection.
- Subtitles can sit anywhere from the bottom edge to the top, with separate shadow and outline switches.
- Discord Rich Presence can also show what your paired TV is playing.

### android
- Improved downloads and added language choice before you start.
- Added Outline and None subtitle styles, finer 0.2 s timing steps, and subtitle timing that is remembered for each title.

### tv
- Added Discord Rich Presence on the TV itself: connect with a QR code in Settings, with Private session and Spoiler-free options.
- Added subtitle timing controls, Outline and None styles, and finer position control.
- Added a smaller TV Lite download without Discord.

### ios
- Rebuilt downloads: faster transfers, retries, and a choice of languages.

## [v0.5.3] - 2026-12-23

### shared
- Refined search with quieter focus styling, aligned results, and smoother filter switching.
- Replaced raw errors with plain messages, unified playback verification copy, and standardized Continue Watching time-left labels.
- Placed series episodes ahead of cast on title pages, and refreshed the download site with OS detection and install guides.

### desktop
- Added opt-in Discord Rich Presence (Minimal/Full modes, spoiler-free episodes, Private session, pause timeout, and mpv/downloads support).
- Added a download quality/audio picker with size estimates, a Needs attention group, and cancel confirmation.
- Preserved search, watchlist, and title history on Back; added playback error recovery, anime Sub/Dub switch, undo prompts, and dark-mode fixes.

### android
- Renamed Bookmarks to Watchlist, moved updates to one Home banner, and replaced the startup community pop-up with a dismissible Home card.
- Added series delete confirmation, adaptive tablet library grids, and search keyboard padding.
- Fixed player Back handling for side panels, subtitle track labels, TalkBack accessibility, and screen transitions.

### tv
- Unified D-pad focus rings across the app and paused Home hero rotation after the first key press.
- Added Japanese and expanded audio language options, partial search failure notices with Retry, and Up navigation to Skip Intro.
- Improved 10-foot typography, opaque sidebar menus, and consistent Phone remote wording.

### ios
- Improved sideloading updates with SideStore/AltStore source handoff, clipboard IPA links, and cleaner `altstore-source.json` release notes.
- Removed iOS Home Screen widgets for a cleaner single-App-ID unsigned IPA on free Apple IDs.
- Added Watchlist, download quality/audio sheet, offline banner, edge-swipe back, preserved tab/search state, anime Sub/Dub switch, and adaptive AVPlayer subtitles.

## [v0.5.2] - 2026-12-20

### shared
- See cast members on title details pages.
- Browse search results as each provider responds, with placeholders for results still loading.

### desktop
- Adjust subtitle appearance in the player and settings.

### android
- Customize subtitle appearance and preview changes.
- Join Mirror on Telegram from Settings or the community invitation for release notes and downloads.

### tv
- Customize subtitle appearance and preview changes on your TV.

### ios
- Open the Mirror Telegram channel from Settings or the community invitation for release notes and downloads.

## [v0.5.1] - 2026-12-19

### shared
- Browse worldwide movie rankings and genre picks in Explore.
- See IMDb ratings when Mirror finds a matching title and release year.

### desktop
- Keep your playback position and preferred subtitles when switching providers.
- Browse genre shelves and preview movie matches before playing.

### android
- See movie and series ratings beside the release year.
- Player retries now stay separate, with improved support for ASS subtitles.

### tv
- Navigate movie discovery with your remote.
- Find global rankings in Explore and check IMDb scores on the details screen.

### ios
- Picture in Picture controls are back, and direct MP4 playback now shows subtitles.
- Playback respects automatic provider selection.

## [desktop-v0.4.1 / android-v0.3.5 / ios-v0.1.1] - 2026-12-13

### Multi-Audio & Subtitle Offline Downloads (Desktop, iOS & Android Mobile)
- **Complete Multi-Track Download Pipeline (`mirror-core` + `@mirror/client`):** Offline downloads now capture all available HLS audio renditions and subtitle tracks (both HLS `#EXT-X-MEDIA:TYPE=SUBTITLES` and sidecar `.vtt`/`.srt` tracks), persist track metadata (`audio_tracks_json`, `subtitle_tracks_json`) in SQLite with automatic in-place schema migration, and remove sidecar subtitle directories cleanly when a download is deleted.
- **Desktop Multi-Audio MP4 Remux & Sidecar Subtitle Playback (`desktop/`):** Updated `remux_ffmpeg` to mux all downloaded audio tracks with ISO 639-2 language, title, and default disposition metadata alongside embedded `mov_text` and sidecar WebVTT subtitles; added the `/offline/{download_id}/sub/{sub_id}` proxy route (with SRT-to-VTT conversion), enabled `--enable-blink-features=AudioVideoTracks` in `tauri.conf.json`, merged MP4 audio track metadata and deduplicated sidecar `<track>` captions in `VideoPlayer` / `usePlaybackEngine`, and prevented offline HLS playback errors from falsely triggering online OTP recovery.
- **iOS Offline Multi-Track HLS (`mirror-core` `NoRemuxHlsRemuxer`):** Generates local multi-audio and multi-subtitle HLS master playlists (`hls::build_local_master_playlist`) with deduplicated track labels and a single default rendition so native `AVPlayer` switches audio and subtitles seamlessly offline.
- **Android Mobile Multi-Audio Downloads (`android-app/app`):** Updated `DownloadManager`, `HlsManifestParser`, and `ParallelSegmentDownloader` to download all available HLS audio tracks with unique track slugs, per-track failure tolerance, identity-aligned mid-download stream token refresh recovery, multi-track storage size estimates, and multi-language labels.

### iOS Home Screen Widget Sync Reliability (`ios/` + `tauri-plugin-mirror-widgets`)
- **Two-Phase Non-Blocking Snapshot Publishing (`ios/src-tauri/src/widgets.rs`):** Publishes `snapshot.json` and reloads WidgetKit timelines immediately with already-cached on-disk artwork before warming missing artwork in a second pass, preventing iOS app suspension after closing the player from leaving widgets stale.
- **Background Task Guard & Foreground Recovery:** Wrapped `MirrorWidgetsPlugin.syncSnapshot` in a main-thread-safe `UIApplication.shared.beginBackgroundTask` (`BackgroundTaskBox`) so snapshot writes and timeline reloads finish before suspension, and re-triggered widget sync on foreground focus (`WindowEvent::Focused(true)`) in `ios/src-tauri/src/lib.rs`.
- **Minute-Granular Refresh Signatures:** Included whole-minute playback position, title, and episode label in `snapshot_signature` so `"Xm left"` and episode timestamp labels refresh promptly even when percentage hasn't changed on long titles.

---

## [desktop-v0.4.0 / ios-v0.1.0] - 2026-12-11

### New: Mirror iOS & iPadOS Sideload Client (`ios/`)
- **Tauri v2 iOS & iPadOS App (`com.netmirror.ios`, iOS 15.0+):** Mobile-first React + Rust (`mirror-core` with cast compiled out) app reusing `@mirror/client` and `@mirror/ui`, with bottom tab navigation (Home, Search, Downloads, Settings), safe-area insets, `>= 44pt` touch targets, and an adaptive iPad sidebar + split-pane layout at `>= 768pt`.
- **Native AVPlayer Integration & Progress Persistence:** Added the `play_native` command and `tauri-plugin-mirror-player` event wiring so proxied HLS streams and offline downloads play natively in `AVPlayerViewController` (PiP, AirPlay, Control Center, background audio), with `progress`, `closed`, and `ended` events persisting directly via `save_progress_and_spawn_up_next`, an 8-second Up Next banner, and automatic player dismissal + OTP prompt on `NO_TOKEN` / `401` / `403`.
- **Offline HLS Downloads (No `ffmpeg`):** Uses `mirror-core`'s `NoRemuxHlsRemuxer` to save local HLS segment folders playable offline via `/offline/{id}/master.m3u8`, tracks storage usage, deletes files on removal, auto-resumes interrupted downloads on relaunch, and rebases stored download paths if iOS rotates the app container UUID across 7-day sideload re-signs.
- **Native Home Screen Widgets & `mirror://` Deep Links (`tauri-plugin-mirror-widgets` + `MirrorWidgets.appex`):** Embedded iOS 15.0+ WidgetKit extension with **Continue Watching**, **Quick Bar**, and **Up Next & Watchlist** widgets synced via App Groups, configured into XcodeGen by `scripts/ios-configure-widgets.py`, and routed via `mirror://` deep links (`tab`, `detail`, `resume`, `resume-latest`).
- **In-App iOS Update Checker & AltStore/SideStore Source Feed:** Checks `updates.json` / GitHub Releases in-app with one-tap SideStore (`sidestore://install`), AltStore (`altstore://install`), and Safari `.ipa` handoff, backed by an automatically updated `altstore-source.json` feed (with SHA-256 digests) on the `releases-meta` branch.
- **Unsigned IPA Packaging, SHA-256 Manifest Digests & CI:** Added `scripts/ios-build.sh` (`--release` unsigned `Payload/Mirror.app` `.ipa` with verified embedded `MirrorWidgets.appex`, `--simulator`, `--clean`, and auto-reinit on stale configs), `.github/workflows/ios.yml` (`aarch64-apple-ios-sim` + unsigned test IPA builds), `ios-v*` release tag support in `.github/workflows/release.yml`, SHA-256 manifest digest attachment in `.github/scripts/update_manifest.py` (keeping `.app.tar.gz` scoped to `platforms["darwin-*"]` for v0.3.3 Linux updater compatibility), `./scripts/release.sh ios`, and `ios/README.md`.

---

### Mirror Desktop — macOS Support (Universal Apple Silicon & Intel)
- **macOS Packaging & Ad-Hoc Signing (`desktop/src-tauri/tauri.macos.conf.json`):** Added macOS 11+ Tauri bundle config with ad-hoc signing (`"-"`), non-sandboxed network entitlements (`Entitlements.plist`), `Info.plist` (`NSLocalNetworkUsageDescription`, `_mirror-tv._tcp` Bonjour service, and local networking ATS exceptions for the Axum proxy and LAN cast), and generated `icons/icon.icns`.
- **In-Place macOS Auto-Updater:** Added `.app.tar.gz` preference and backward-compatible `darwin-aarch64` / `darwin-x86_64` / `darwin-universal` manifest platform entries in `mirror-core` and `.github/scripts/update_manifest.py`; implemented macOS Mach-O + `.app` bundle verification, atomic bundle swap with rollback, best-effort `xattr -dr com.apple.quarantine`, and clean `open -n` relaunch in `desktop/src-tauri/src/updater/mod.rs`.
- **Homebrew `ffmpeg` & `mpv` Discovery + In-App Guidance:** Explicitly probes `/opt/homebrew/bin`, `/usr/local/bin`, `/opt/local/bin`, `~/.local/bin`, `PATH`, and `/Applications/mpv.app/Contents/MacOS/mpv` to work around minimal macOS GUI `PATH`; added copyable `brew install ffmpeg` + **Recheck** guidance in Settings and Downloads, and shortened macOS `mpv` IPC Unix socket paths under `/tmp` to stay within `UNIX_PATH_MAX`.
- **WKWebView Playback Polish (`@mirror/client` + `VideoPlayer`):** Added `ManagedMediaSource` / `MediaSource` probing, automatic muted-autoplay fallback with 1-click unmute pill and play overlay when WKWebView blocks unmuted autoplay, WebKit-prefixed fullscreen fallbacks + native fullscreen state syncing, and native macOS Picture-in-Picture via `webkitSetPresentationMode`.
- **Native macOS Desktop Shell Polish:** Added macOS overlay title bar (`titleBarStyle: "Overlay"`, hidden title, traffic-light safe areas in Sidebar and VideoPlayer, top-bar drag regions), native App/File/Edit/View/Window menus (`⌘Q`, `⌘W`, `⌘,`, `⌃⌘F`, clipboard `⌘C`/`⌘V`/`⌘A`), Dock-icon reopen (`RunEvent::Reopen`) with hide-on-close (`⌘W`) and auto-pause on hide, and main-thread-safe macOS Now Playing / Media Keys (`souvlaki`).
- **CI & Releases:** Added universal macOS build (`universal-apple-darwin` DMG + `.app.tar.gz`) to `.github/workflows/release.yml` and a `macos-latest` `cargo check --target aarch64-apple-darwin` PR check to `.github/workflows/desktop.yml`.

---

## [android-v0.3.4 / tv-v0.3.4] - 2026-12-08

### Android Mobile — Home Screen Widgets
- **Continue Watching Widget (`4×2`, resizable):** Displays your latest in-progress movie/episode or **Up Next** episode in Mirror's Warm Obsidian Cinema style with downsampled rounded artwork, OTT indicator dot, offline badge, remaining time, warm amber progress bar, 1-tap **Resume / Play Next**, and tap-to-open Title Details.
- **Quick Bar Widget (`4×1`, resizable):** Compact dark Search pill plus quick shortcuts for **Resume Last**, **Downloads** (with completed offline count badge), and **Library**.
- **Up Next & Watchlist Widget (`4×3`, resizable):** Scrollable `RemoteViewsService` queue combining active Continue Watching items and deduplicated Bookmarks with manual refresh and per-row resume/detail routing.
- **Auto-Sync & Deep-Link Routing:** `MirrorApp` observes watch history, bookmarks, and downloads with a debounced signature check and does zero work when no widgets are placed; `MainActivity` handles widget deep links and FIFO-serialized resume lookups.

### Android Mobile & Android TV — Playback Timestamp Persistence & Recovery
- **Survives Background Process Death:** Added `onSaveInstanceState` + SQLite reconciliation (`PlaybackResumeResolver`) in `PlayerActivity` and `TvPlayerActivity` so reopening the app after hours in the background resumes at the exact episode and timestamp where playback stopped instead of reverting to the stale launch `Intent` and overwriting SQLite on `STATE_READY`.
- **Reliable Seek, Hydration & Error Recovery:** Switched stream startup to `setMediaSource(source, pendingSeekMs)` before `prepare()`, guarded `STATE_READY` against premature `0ms` writes, scoped `PlayerActivity`'s progress loop to `Lifecycle.State.STARTED`, preserved `bestKnownPositionMs()` across expired-stream retries/OTP recovery, fixed `LocalRepository` async hydration merging, and added saved-timestamp resume for offline downloaded series episodes.

---

## [v0.3.3] - 2026-12-05

### Independent Per-Client Releases & Auto-Updater Upgrade (Bridge Release)
- **Manifest-Aware Auto-Updaters (Desktop, Android Mobile & Android TV):** Updaters now read a per-client `updates.json` manifest on the `releases-meta` branch first (avoiding GitHub API rate limits and pagination) and fall back to filtering GitHub Releases by client tag namespace (`desktop-v*`, `android-v*`, `tv-v*`, or legacy `v*`). Releases without a matching downloadable platform asset no longer trigger false update prompts.
- **Tag-Routed CI Releases & Helper Script:** Split `.github/workflows/release.yml` so future `desktop-v*`, `android-v*`, and `tv-v*` tags build, test, and publish only the targeted client and update its entry in `updates.json`. Added Rust and pnpm caching to desktop release jobs, removed the hardcoded Desktop UI version fallback in `App.tsx`, and added `scripts/release.sh` (`status` + per-client version bumps).

### Desktop Playback Reliability
- **Playback Stall Watchdog & Recovery Actions:** Improved desktop playback stall detection and recovery handling in `VideoPlayer.tsx` and `App.tsx`.
- **Linux H.264 Codec Detection:** Hardened GStreamer MP4/H.264/AAC plugin detection in `desktop/src-tauri/src/deps/mod.rs`.

### Android TV Scrolled Focus & Prime Video Back Fix
- **Fixed `IllegalStateException: FocusRequester is not initialized` on Scrolled Prime Video Rows:** Removed the off-screen lazy item `fallback = activeEntryRequester` from the content `.focusRestorer()` container in `TvMainActivity` so returning from Prime Video series detail screens or re-entering scrolled Home/Search/Settings content from the sidebar rail focuses the nearest visible row instead of crashing or jumping back to the top hero row.
- **Defensive Focus & LazyRow Key Guards:** Checked the `Boolean` result of `requestFocus(FocusDirection.Enter)` in `focusActiveContent`, wrapped sidebar rail `onEnter` focus requests in `runCatching`, indexed season/episode `LazyRow` keys in `TvDetailScreen` against duplicate upstream IDs, and added a Robolectric Compose UI regression test in `TvNavigationTest`.

---

## [v0.3.2] - 2026-12-05

### Android TV Back-Button Crash Fix
- **Fixed `IllegalStateException: Place was called on a node which was placed already` Crash on Back Navigation:** Replaced hoisted `LazyListState`/`LazyGridState` instances in `TvMainActivity` with lightweight `TvScrollPosition(index, offset)` state restoration and scoped the content `focusRestorer` container per destination (`key(currentDest)`), preventing Compose `LazyLayoutPinnableItem` handle leaks across destination switches and Detail stack pushes/pops.
- **Detail Screen Focus & Back Safety:** Keyed `TvDetailScreen` overlays by `(detailStack.size, ott, id)`, guarded `onBack` against empty-stack double-pop races, scoped the episodes `LazyRow` (`focusRestorer`) per season (`key(season.id)`), and added a Compose UI regression test in `TvNavigationTest`.

### Auto-Updater & Packaging
- **Android Mobile Updater Safeguard:** Ordered Mobile APK assets before TV assets (`Mirror-v*-android.apk` vs `Mirror-v*-tv.apk`) and verified downloaded APK package identity before launching installation.
- **Repository Migration:** Updated repository and auto-updater endpoints to `devxsaurav/mirror` across Desktop, Android Mobile, and Android TV.

---

## [v0.3.1] - 2026-12-05

### Android TV Redesign, D-Pad Navigation & Player Overhaul
- **D-Pad Focus & Navigation Hardening:** Fixed focus trapping, sidebar rail handoff, Detail overlay focus restoration, and overscan pivot scrolling (`TvPivotBringIntoViewSpec`) across Home, Search, Library, Remote, Detail, and Settings; added Robolectric Compose UI navigation test suite (`TvNavigationTest`).
- **TV Search & Settings Polish:** Unified Search into a single scrolling grid with an on-screen horizontal QWERTY keyboard, smart aspect-ratio poster cards, and focus handoff to results; rebuilt TV Settings with per-row focusable items and safe focus recovery when controls unmount.
- **TV Player Overhaul (`TvPlayerActivity`):** Added D-pad focusable seek scrubber, Audio/Subtitles/Quality/Speed side drawer, series Episodes quick-switcher drawer, physical remote Previous/Subtitle shortcuts, isolated subtitle HTTP fetching with progressive WebVTT loading, `#EXTINF` end-of-stream stall guard, and tuned TV RAM/buffer profiles (`StreamingConfig`).
- **10-Foot WCAG Contrast & TalkBack:** Raised TV contrast tokens (`TextTertiary`, `InputBorder`, `DangerFocusedBg`), increased 10-foot typography legibility, paused hero auto-rotation when TalkBack or hero controls are active, and guaranteed non-empty TalkBack labels on poster cards.

### Session-Expiry OTP Recovery (Desktop & Android Mobile)
- **Strict Stream Token Validation:** Both Android (`NetMirrorClient`) and Desktop Rust (`netmirror::client`) now reject empty or `unknown*` stream `in=` tokens up front and route directly into OTP recovery.
- **Seamless Download & Playback Recovery:**
  - **Desktop Rust & UI:** Added mid-playback proxy segment URL refresh caching, session-expiry detection in `DownloadManager` (preserving staging files so resumed downloads pick up where they stopped), automatic resume of session-paused downloads upon OTP verification, a `Verify & Resume` banner in Downloads, and playback resume position preservation on OTP re-auth.
  - **Android Mobile:** Added fast-fail detection for persistent `HTTP 403`/`410` refresh loops in `ParallelSegmentDownloader`, unified `needsOtpVerification` state across Downloads, Detail, and Player, automatic resume of session-paused downloads after OTP verification, and rate-limited mid-stream recovery in `PlayerActivity`.

### Accessibility & UI Polish (Desktop & Android Mobile)
- **WCAG 2.1 AA Contrast & Touch Targets:** Upgraded muted/tertiary text and danger colors across Desktop (`index.css` & views) and Android Mobile (`Theme.kt`), raised interactive icon hit targets on Android Mobile to `44dp`, added `aria-label`/`role="status"` semantics, `overscroll-behavior: contain` on modals/drawers, and hardened reduced-motion handling.

---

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
  - Automatic mDNS/NSD (`_mirror-tv._tcp.`) + UDP broadcast discovery (`:8788`), with an on-demand `/24` local Wi-Fi subnet scanner fallback and manual IP/host entry.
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
