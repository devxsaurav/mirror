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
│                    #     skip-intro timestamps, catalog TTL cache, recommendation taste state
├── cache/           # Local disk cache for posters/backdrops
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

Mirror Android is a single-module native Kotlin application using **Jetpack Compose (Material 3)**, **Media3 / ExoPlayer**, **OkHttp**, **Coil**, and a lightweight **SQLite** database (`SQLiteOpenHelper` with WAL mode).

```text
Jetpack Compose UI (app/src/main/kotlin/com/personal/mirror/)
├── ui/
│   ├── screens/     # HomeScreen, SearchScreen, DetailScreen, LibraryScreen, DownloadsScreen
│   ├── components/  # Reusable media cards, OTT badges, OTP sheet, Settings sheet, download UI
│   └── theme/       # Warm Obsidian Cinema palette & typography
├── player/
│   ├── PlayerActivity.kt   # Landscape fullscreen Media3 PlayerView, PiP, touch gestures,
│   │                       #   speed/zoom/lock, cleaned track selector, 10s auto-next,
│   │                       #   periodic progress sync, silent 403/410 token recovery
│   ├── StreamingConfig.kt  # OkHttp DataSource + Referer header + disguised-segment handling
│   ├── TrackLogic.kt       # Track label normalization & preference matching
│   └── WebVttParser.kt     # WebVTT subtitle fetching & parsing
└── data/
    ├── api/                # NetMirrorClient & loose JSON Models
    ├── local/              # MirrorDatabase (SQLite), LocalRepository, AppPrefs, WatchProgressLogic
    └── download/           # DownloadForegroundService, DownloadManager (1–3 concurrent items),
                            #   HlsManifestParser, ParallelSegmentDownloader (mid-download token
                            #   refresh), Mp4Remuxer (Media3 Transformer lossless transmux),
                            #   PublicMediaStorage (exports MP4 to Movies/Mirror)
```

### Key Design Decisions
- **Native Media3 Pipeline:** Uses `media3-exoplayer-hls` with `media3-datasource-okhttp` so `Referer` headers and disguised MPEG-TS segments play natively without a local HTTP proxy.
- **Resilient Offline Downloads:** Downloads run in a `dataSync` foreground service with parallel segment fetching, automatic pause/resume across connectivity changes or Wi-Fi-only switches, mid-download `403`/`410` token refresh without discarding fetched segments, and lossless MP4 transmuxing via `media3-transformer` directly into public `Movies/Mirror` storage.
- **Configurable Upstream Overrides:** Base URL, `x-requested-with`, and `Referer` values are stored in `AppPrefs` and editable from Settings so users can adapt if upstream hosts change.
