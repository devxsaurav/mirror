# Mirror iOS & iPadOS (Sideload)

Tauri v2 + Rust (`mirror-core`) + React streaming client for **iOS & iPadOS 15.0+**, built specifically for sideloading with native `AVPlayer` playback and offline HLS downloads.

- **Bundle ID:** `com.netmirror.ios`
- **Product Name:** `Mirror`
- **Minimum OS:** iOS / iPadOS 15.0 (matches Tauri v2's default `IPHONEOS_DEPLOYMENT_TARGET`)
- **Distribution:** Clean single-App-ID unsigned `.ipa` (`Mirror-v*-ios-unsigned.ipa` containing only `Payload/Mirror.app` — no app extensions or App Groups) — no App Store release or paid Apple Developer account required.

---

## Sideloading Installation & One-Tap Updates

### Recommended: Subscribe to the Mirror SideStore / AltStore Source
Mirror publishes a live AltStore / SideStore source feed updated automatically on every iOS release:

```text
https://raw.githubusercontent.com/devxsaurav/mirror/releases-meta/altstore-source.json
```

- **From inside Mirror:** Open **Settings → Updates → Sideload Source** and tap **Add to SideStore**, **Add to AltStore**, or **Copy** the source URL (for Feather, ESign, Scarlet, or LiveContainer).
- **For reliable SideStore updates:** Connect **LocalDevVPN** + Wi-Fi, install Mirror directly from the Mirror Source (rather than manual IPA import), and update from SideStore's **My Apps → Updates** tab.
- **In-app update notifications:** Mirror automatically checks GitHub Releases on startup (toggleable under **Settings → Updates**). When a new version is published, tap **Update via SideStore Source** (`sidestore://source?url=...`), **AltStore Source** (`altstore://source?url=...`), **Download IPA** (Safari), or **Copy IPA Link**.

### Manual Installation from GitHub Releases
Download the latest `Mirror-v*-ios-unsigned.ipa` from [GitHub Releases](https://github.com/devxsaurav/mirror/releases) and sign + install it with your preferred sideloading tool:

### Option 1: SideStore (On-Device Wi-Fi Refresh)
1. Set up [SideStore](https://sidestore.io/) with **LocalDevVPN** so you can install and refresh apps without a computer.
2. Add the Mirror source URL above in **SideStore → Sources → `+`** and install Mirror directly from the source (recommended for automatic in-place updates), or import `Mirror-v*-ios-unsigned.ipa` via **My Apps → `+`**.

### Option 2: AltStore
1. Install [AltServer](https://altstore.io/) on macOS or Windows and install AltStore onto your iPhone/iPad.
2. Add the Mirror source URL above in **AltStore → Sources → `+`** and install Mirror, or import `Mirror-v*-ios-unsigned.ipa` via **My Apps → `+`**.

### Option 3: Sideloadly / Feather / ESign / LiveContainer
1. For **Sideloadly**, connect your iPhone or iPad via USB (or Wi-Fi sync), drag `Mirror-v*-ios-unsigned.ipa` into the IPA slot, enter your Apple ID, and click **Start**.
2. For **Feather**, **ESign**, or **LiveContainer**, paste either the `altstore-source.json` URL or the direct `.ipa` URL copied from Mirror's **Settings → Updates**.
3. On iOS, go to **Settings → General → VPN & Device Management**, trust your Apple ID developer profile, and launch Mirror.

### 7-Day Re-Sign Requirement (Free Apple IDs)
- Apps signed with a **free Apple ID** expire after **7 days** and are capped at 3 active sideloaded apps per device (including AltStore/SideStore). Mirror ships as a single-App-ID unsigned bundle with no app extensions or App Group entitlements, so it uses only **1 App ID** and **1 active slot**.
- Before day 7 expires, refresh Mirror in SideStore (on-device via LocalDevVPN + Wi-Fi) or AltStore (same Wi-Fi as AltServer), or re-install via Sideloadly.
- Mirror automatically rebases stored offline download paths if iOS rotates the app container UUID across re-signs, so your watch history, watchlist, and offline downloads are preserved.
- Signing with a paid Apple Developer Program certificate extends validity to **1 year** (and TrollStore-compatible devices can install permanently without re-signing).

---

## Features

- **Native AVPlayer (`tauri-plugin-mirror-player`):** Full-screen `AVPlayerViewController` with hardware decoding, Picture-in-Picture (PiP), AirPlay, background audio (`UIBackgroundModes: audio`), and Control Center / Lock Screen Now Playing metadata & remote transport controls.
- **Local Rust HLS Proxy (`mirror-core`):** Rewrites upstream playlists, normalizes disguised media segments to `video/mp2t`, refreshes expired stream tokens mid-playback, and triggers automatic player close + OTP verification modal on `NO_TOKEN` / `401` / `403`.
- **Continue Watching & Up Next:** Native playback progress, pause, dismiss (`closed`), and end events persist directly into SQLite (`save_progress_and_spawn_up_next`), with resume reconciliation and an 8-second auto-play Up Next banner.
- **Offline downloads** save supported HLS playlists and media segments in `Documents/Downloads`. Anime sources can also supply a direct MP4. Choose your anime audio preference in Settings before saving an episode. Open Downloads to play saved episodes without a connection. Interrupted transfers can reuse compatible partial files on relaunch.
- **iPhone & iPad Adaptive UI:** Bottom tab bar (Home, Search, Downloads, Settings) with safe-area insets and `>= 44pt` touch targets on iPhone; persistent left sidebar and split-pane Title Detail layout at regular width (`>= 768pt`) on iPad (with multitasking `UIRequiresFullScreen: false`).
- **Multi-OTT Catalog & Per-Title Memory:** Netflix, Prime Video, and Hotstar home shelves, unified cross-OTT search with recent queries, watchlist bookmarks, watched episode toggles, per-series audio/subtitle language preferences, and configurable API endpoints.

---

## v1 Limitations

- **No LAN Cast / TV Remote:** Compiled out of the iOS binary (`mirror-core` built with `default-features = false`, omitting `mdns-sd` and `if-addrs`) and hidden in the UI via `platform_capabilities`.
- **Sideload Update Handoff (No Silent Self-Install):** iOS sandboxing prevents sideloaded apps from replacing themselves in place; instead, Mirror checks for new iOS releases in-app and hands off one-tap updates via the SideStore (`sidestore://source`) / AltStore (`altstore://source`) source feed, direct Safari `.ipa` download, or clipboard link copy for Feather / ESign / LiveContainer / Sideloadly.
- **Format limits** apply to offline playback. iOS can save unencrypted HLS with separate initialization files and direct anime MP4s. Encrypted and byte-range HLS downloads remain unsupported. Mirror does not convert HLS to MP4 on iOS.
- **No `mpv` Engine:** Uses Apple's native `AVPlayer` exclusively.

---

## Building from Source (macOS Required)

`tauri ios init` generates the Xcode project under `ios/src-tauri/gen/apple/` (gitignored) and requires macOS with Xcode installed.

Prerequisites:
- macOS with Xcode & Command Line Tools
- `xcodegen` (`brew install xcodegen`) and Python 3
- Rust stable toolchain with `aarch64-apple-ios` (and `aarch64-apple-ios-sim` for Simulator)
- Node.js 22+ and `pnpm` 10+

```bash
# From the repository root:
pnpm install --frozen-lockfile

# Build unsigned release IPA (ios/build/Mirror-unsigned.ipa)
./scripts/ios-build.sh --release

# Or build with a versioned filename (Mirror-v0.1.0-ios-unsigned.ipa)
./scripts/ios-build.sh --release --version 0.1.0

# Build for iOS Simulator (aarch64-apple-ios-sim)
./scripts/ios-build.sh --simulator
```

Run tests on any host OS (Linux, macOS, Windows):

```bash
cargo test -p mirror-ios -p tauri-plugin-mirror-player
pnpm --filter mirror-ios typecheck
pnpm --filter mirror-ios test
pnpm --filter mirror-ios build
```
