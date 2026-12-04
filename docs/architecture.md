# Architecture

Mirror provides two independent native clients — **Mirror Desktop** (`desktop/`) and **Mirror Android** (`android-app/`) — targeting the same stateless NetMirror TV HTTP API (`tv.imgcdn.kim/newtv/*.php`).

## Shared Protocol Challenges

Both clients solve the same set of upstream quirks documented in [`api.md`](api.md):

1. **Stateless Header-Driven API:** Catalog selection (`ott: nf | pv | hs`), client identification (`x-requested-with`, `User-Agent`), and playback authorization (`usertoken`) are sent via HTTP headers with no cookies.
2. **Disguised HLS Segments:** Media segments are MPEG-TS streams (`0x47` sync byte) served with non-video extensions (`.woff2`, `.jpg`, `.js`) and matching MIME types (`font/woff2`, `image/jpeg`), requiring `Referer: https://net52.cc`.
3. **IP-Bound, Time-Limited Stream Tokens:** `player.php` returns a tokenized master playlist URL whose signed child URLs are tied to the client's public IP and expire after a bounded window. Both clients detect HTTP `403`/`410` mid-stream failures and transparently re-resolve playback from the current timestamp.
4. **Understated `#EXTINF` Durations:** Media playlist durations can under-report actual media length; playback and completion logic handle end-of-stream gracefully without stalling.
5. **Loose Upstream JSON & Artwork Templates:** Upstream JSON fields alternate between string, integer, and `null`, and artwork URLs are derived from per-OTT placeholder templates (`------------------`).

---

## Desktop Architecture (`desktop/`)

Mirror Desktop is built with **Tauri v2** (Rust backend + React 19 / TypeScript / Tailwind CSS v4 frontend). All networking, HLS proxying, SQLite state, caching, downloading, OS media keys, and recommendation scoring live in native Rust (`desktop/src-tauri/src/`).

```text
React 19 UI (desktop/src/)
   │  Tauri invoke() / events
   ▼
Rust Core (desktop/src-tauri/src/)
├── netmirror/       # Stateless HTTP client (home, search, detail, episodes, resolve, OTP)
├── proxy/           # Local Axum server (127.0.0.1:<port>)
│                    #   - Rewrites HLS playlists & disguised segments -> video/mp2t
│                    #   - Injects Referer: https://net52.cc
│                    #   - Proxies WebVTT & converts external .srt subtitles
│                    #   - Serves local offline MP4 downloads with HTTP Range support
├── player_mpv/      # Optional native mpv IPC engine (Unix socket on Linux, Named Pipe on Windows)
├── downloader/      # Background HLS -> MP4 remux queue powered by ffmpeg
├── db/              # Local SQLite database (rusqlite, bundled)
│                    #   - Continue Watching, Watchlist, episode checkmarks, track prefs,
│                    #     skip-intro timestamps, paired TVs, catalog TTL cache, taste state
├── cast/            # Zero-cloud LAN TV Remote & Cast controller (mDNS + UDP + /24 subnet scan,
│                    #   PIN/link pairing, live TV status/progress merge, auto OTP token sync)
├── cache/           # Local disk & concurrent RwLock in-memory cache for posters/backdrops
├── metadata/        # Optional BYOK TMDB metadata enrichment (cast, ratings, trailers)
├── recommend/       # Keyless genre-strict recommendations (Cinemeta + Wikipedia + Wikidata
│                    #   + optional static embeddings) with manual inline Refine tuner
├── media_controls/  # OS media keys (Linux MPRIS D-Bus, Windows SMTC via souvlaki)
├── deps/            # Runtime dependency inspection (mpv, ffmpeg, embedded codecs)
└── theme.rs         # Optional Linux dynamic system theme integration
```

### Key Design Decisions
- **Dual Video Engine:** The default embedded player uses `hls.js` backed by the local Rust Axum proxy so it works out of the box on both Linux and Windows with zero native media ABI fragility. Users who prefer hardware-accelerated external playback can toggle the native `mpv` engine per title or globally.
- **Self-Contained Windows Packaging:** Windows release builds can bundle a static `ffmpeg.exe` via `scripts/fetch-windows-ffmpeg.ps1` and `src-tauri/tauri.windows.bundle.json` so offline downloads require no separate user installation.
- **Zero-Auth-Friction Recommendations:** The `More like this` section defaults to NetMirror's native `detail.suggest` with zero external requests; external keyless scoring runs only when the user opts into `Refine` mode and clicks **Done**.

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
