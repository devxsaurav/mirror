<img src="assets/icon.svg" width="56" height="56" alt="Mirror logo">

# Mirror Desktop (`desktop/`)

Cross-platform (**Linux & Windows**) Rust + Tauri v2 desktop streaming client for the NetMirror TV HTTP API (`tv.imgcdn.kim/newtv/*.php`).

> Part of the [Mirror](../README.md) monorepo. See [Architecture](../docs/architecture.md), [Building & Packaging](../docs/building.md), and [API Reference](../docs/api.md) for full details.

## Features

- **Unified Multi-OTT Catalog:** Netflix (`1`), Prime Video (`2`), and Hotstar (`3`) with instant parallel cross-OTT search (`Ctrl+K` / `/`).
- **Local SQLite Library:** Cross-OTT Continue Watching with exact timestamp resume, Watchlist, watched episode checkmarks, and global + per-series audio/subtitle track memory.
- **Dual Video Engine:**
  - **Embedded Cinema Player (`hls.js` + local Rust Axum HLS Proxy):** Rewrites disguised `.woff2`/`.jpg`/`.js` MPEG-TS segments to `video/mp2t`, injects `Referer: https://net52.cc`, supports live audio/subtitle/quality switching, speed (`0.5x–2.5x`), subtitle styling & sync offset (`±ms`), drag-and-drop `.srt`/`.vtt`, Skip Intro, pre-resolved Up Next countdown, always-on-top Mini-Player (`P`), and silent mid-stream token recovery.
  - **Native `mpv` Engine (optional):** Hardware-accelerated playback (`--hwdec=auto-safe`) over Unix socket (Linux) or Named Pipe (Windows) with live progress sync back to SQLite.
- **TV Remote & Zero-Cloud LAN Cast (`Ctrl+T` / `⌘T`):** Discover Mirror Android TV devices on your local network via mDNS, UDP broadcast, `/24` subnet scan, or manual IP/pairing link; pair with a 4-digit PIN; cast titles directly from Discover, Title Details, or mid-playback (Cast Handoff); control playback, scrubbing, audio, subtitles, and quality from the **TV Remote Drawer** or docked **Now-Playing Mini-Bar**; and automatically sync session tokens and TV watch progress back to your desktop library.
- **Offline Downloads:** Background HLS-to-MP4 remux queue via `ffmpeg`, playable offline through the local Range-capable HTTP server.
- **Smart Recommendations:** Keyless, genre-strict recommendations (Cinemeta + Wikipedia + Wikidata + optional local static embeddings) with an inline `Default | Refine` tuner on title pages.
- **OS Media Controls:** Linux MPRIS D-Bus and Windows SMTC integration via `souvlaki`.
- **GitHub Releases Auto-Updater:** Checks [GitHub Releases](https://github.com/devxsaurav/mirror/releases) for new versions, downloads the matching OS installer/AppImage with live progress, and lets you disable automatic checks anytime in **Settings → Updates**.
- **Rich Metadata:** Native ratings, genres, and cast out of the box, plus optional BYOK TMDB enrichment (cast photos, taglines, trailers).

> **Third-Party API Notice:** This directory contains only the UI frontend and Rust desktop client. All catalog and media APIs are third-party services outside our control; we are not responsible for their availability or content.

## Development

### Prerequisites

- Rust stable toolchain (`rustc` / `cargo`)
- Node.js 20+ & `pnpm`
- **Linux:** `webkit2gtk-4.1`, `gtk3`, `librsvg`, `dbus`, `patchelf` (optional: `mpv`, `ffmpeg`)
- **Windows:** WebView2 Runtime, MSVC Build Tools (optional: `mpv`, `ffmpeg` on `PATH`)

### Run locally

```bash
pnpm install --config.strict-dep-builds=false
pnpm tauri dev
```

### Build release binary / installer

```bash
pnpm tauri build
```

For a self-contained Windows installer with bundled static `ffmpeg.exe`:

```powershell
pnpm tauri:build:win
```

### Run tests & type-check

```bash
pnpm build
cargo test --manifest-path src-tauri/Cargo.toml
```
