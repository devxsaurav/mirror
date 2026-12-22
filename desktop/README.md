<img src="assets/icon.svg" width="56" height="56" alt="Mirror logo">

# Mirror Desktop (`desktop/`)

Cross-platform (**Linux, Windows & macOS**) Rust + Tauri v2 desktop streaming client for the NetMirror TV HTTP API (`tv.imgcdn.kim/newtv/*.php`).

> Part of the [Mirror](../README.md) monorepo. See [Architecture](../docs/architecture.md), [Building & Packaging](../docs/building.md), and [API Reference](../docs/api.md) for full details.

## Features

- **Unified Multi-OTT Catalog:** Netflix (`1`), Prime Video (`2`), and Hotstar (`3`) with instant parallel cross-OTT search (`Ctrl+K` / `/`).
- **Local SQLite Library:** Cross-OTT Continue Watching with exact timestamp resume, Watchlist, watched episode checkmarks, and global + per-series audio/subtitle track memory.
- **Dual Video Engine:**
  - **Embedded Cinema Player (`hls.js` + local Rust Axum HLS Proxy):** Rewrites disguised `.woff2`/`.jpg`/`.js` MPEG-TS segments to `video/mp2t`, injects `Referer: https://net52.cc`, supports live audio/subtitle/quality switching, speed (`0.5x–2.5x`), subtitle styling & sync offset (`±ms`), drag-and-drop `.srt`/`.vtt`, Skip Intro, pre-resolved Up Next countdown, always-on-top Mini-Player (`P`), and silent mid-stream token recovery.
  - **Native `mpv` Engine (optional):** Hardware-accelerated playback (`--hwdec=auto-safe`) over Unix socket (Linux/macOS) or Named Pipe (Windows) with live progress sync back to SQLite.
- **TV Remote & Zero-Cloud LAN Cast (`Ctrl+T` / `⌘T`):** Discover Mirror Android TV devices on your local network via mDNS, UDP broadcast, `/24` subnet scan, or manual IP/pairing link; pair with a 4-digit PIN; cast titles directly from Discover, Title Details, or mid-playback (Cast Handoff); control playback, scrubbing, audio, subtitles, and quality from the **TV Remote Drawer** or docked **Now-Playing Mini-Bar**; and automatically sync session tokens and TV watch progress back to your desktop library.
- **Offline Downloads:** Background HLS-to-MP4 remux queue via `ffmpeg`, playable offline through the local Range-capable HTTP server.
- **Smart Recommendations:** Keyless, genre-strict recommendations (Cinemeta + Wikipedia + Wikidata + optional local static embeddings) with an inline `Default | Refine` tuner on title pages.
- **OS Media Controls:** Linux MPRIS D-Bus, Windows SMTC, and macOS Now Playing / Media Keys integration via `souvlaki`.
- **GitHub Releases Auto-Updater:** Checks the `updates.json` manifest (with SHA-256 digest verification) and [GitHub Releases](https://github.com/devxsaurav/mirror/releases) for new versions, downloads and installs in-place (Linux tarball/AppImage, Windows NSIS, macOS `.app.tar.gz`), and lets you disable automatic checks anytime in **Settings → Updates**.
- **Rich Metadata:** Native ratings, genres, and cast out of the box, plus optional BYOK TMDB enrichment (cast photos, taglines, trailers).

> **Third-Party API Notice:** This directory contains only the UI frontend and Rust desktop client. All catalog and media APIs are third-party services outside our control; we are not responsible for their availability or content.

## Discord Rich Presence

Open **Settings → Playback → Discord Rich Presence** and turn on sharing. Discord desktop must be running. Mirror reconnects when Discord restarts. The sample preview stays inside Mirror.

- **Minimal** shows only Mirror. **Full** can include the title, episode, artwork, progress, anime audio edition, a TMDB search link and a Mirror download link. Spoiler-free mode hides episode names.
- **Private session** clears the current activity until you switch it off or restart Mirror. You can also toggle it in the embedded player. Discord controls who can see shared activity and may retain recent activity.
- The embedded player, downloaded titles and mpv report playback. Browsing and paired TV activity stay private. Pausing clears the timer, then clears the activity after five minutes. Turn off **Show while paused** to clear it right away.

### Configuring a build

Mirror includes its public Discord Application ID (`1585021274332201125`) and uses the registered Discord asset `mirror` for the logo and fallback artwork. Custom application IDs use the public Discord CDN image instead. Users can enable sharing without entering an ID.

For a custom build, set the GitHub Actions repository variable `MIRROR_DISCORD_CLIENT_ID` or export it before building or launching locally. A saved ID in the Discord settings section overrides the environment and build defaults. Never enter a client secret or bot token.

To check visibility, play a title with Discord activity sharing enabled and view the profile from another account. Discord hides activity buttons from their owner.

## Installing on macOS

Mirror distributes a **Universal** (Apple Silicon + Intel) `.dmg` targeting **macOS 11+**. Releases are **ad-hoc signed** (no Apple Developer ID / notarization):

1. Download `Mirror_*_universal.dmg` from [GitHub Releases](https://github.com/devxsaurav/mirror/releases/latest), mount it, and drag **Mirror** to **Applications**.
2. On first launch, bypass Gatekeeper using either:
   - Right-click `/Applications/Mirror.app` → **Open** (or **System Settings → Privacy & Security → Open Anyway**), **or**
   - Clear the quarantine extended attribute in Terminal:
     ```bash
     xattr -dr com.apple.quarantine /Applications/Mirror.app
     ```
3. Optional runtime dependencies (Mirror probes `/opt/homebrew/bin`, `/usr/local/bin`, `/Applications/mpv.app/Contents/MacOS/mpv`, and `PATH` directly so GUI launches always find Homebrew installs):
   ```bash
   brew install ffmpeg   # Required for offline MP4 downloads
   brew install mpv      # Optional external player
   ```

## Development

### Prerequisites

- Rust stable toolchain (`rustc` / `cargo`)
- Node.js 20+ & `pnpm`
- **Linux:** `webkit2gtk-4.1`, `gtk3`, `librsvg`, `dbus`, `patchelf` (optional: `mpv`, `ffmpeg`)
- **Windows:** WebView2 Runtime, MSVC Build Tools (optional: `mpv`, `ffmpeg` on `PATH`)
- **macOS:** Xcode Command Line Tools (`xcode-select --install`), macOS 11+ (optional: `brew install ffmpeg`, `brew install mpv`)

### Run locally

Run all workspace commands from the **repository root**:

```bash
pnpm install
pnpm --filter net-mirror-rust tauri dev
```

### Build release binary / installer

```bash
pnpm --filter net-mirror-rust tauri build
```

For a universal macOS DMG & `.app` bundle (Apple Silicon + Intel):

```bash
rustup target add aarch64-apple-darwin x86_64-apple-darwin
pnpm --filter net-mirror-rust tauri build --target universal-apple-darwin
```

For a self-contained Windows installer with bundled static `ffmpeg.exe`:

```powershell
pnpm --filter net-mirror-rust tauri:build:win
```

### Run tests & type-check

```bash
pnpm -r typecheck
pnpm -r test
pnpm --filter net-mirror-rust build
cargo test --workspace
```
