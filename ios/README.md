# Mirror iOS & iPadOS (Sideload)

Tauri v2 + Rust (`mirror-core`) + React streaming client for **iOS & iPadOS 15.0+**, built specifically for sideloading with native `AVPlayer` playback and offline HLS downloads.

- **Bundle ID:** `com.netmirror.ios`
- **Product Name:** `Mirror`
- **Minimum OS:** iOS / iPadOS 15.0 (matches Tauri v2's default `IPHONEOS_DEPLOYMENT_TARGET`)
- **Distribution:** Unsigned `.ipa` (`Mirror-v*-ios-unsigned.ipa` containing `Payload/Mirror.app`) — no App Store release or paid Apple Developer account required.

---

## Sideloading Installation & One-Tap Updates

### Recommended: Subscribe to the Mirror AltStore / SideStore Source
Mirror publishes a live AltStore 2.0 / SideStore source feed updated automatically on every iOS release:

```text
https://raw.githubusercontent.com/devxsaurav/mirror/releases-meta/altstore-source.json
```

- **From inside Mirror:** Open **Settings → Updates → One-Tap Sideload Source** and tap **Add to SideStore** or **Add to AltStore**.
- **Manually:** Add the URL above in **SideStore / AltStore → Sources → `+`** to receive automatic update alerts and one-tap upgrades directly inside your sideloader.
- **In-app update notifications:** Mirror automatically checks GitHub Releases on startup (toggleable under **Settings → Updates**). When a new version is published, tap **SideStore** (`sidestore://install?url=...`), **AltStore** (`altstore://install?url=...`), or **Download IPA** (Safari fallback).

### Manual Installation from GitHub Releases
Download the latest `Mirror-v*-ios-unsigned.ipa` from [GitHub Releases](https://github.com/devxsaurav/mirror/releases) and sign + install it with your preferred sideloading tool:

### Option 1: AltStore
1. Install [AltServer](https://altstore.io/) on macOS or Windows and install AltStore onto your iPhone/iPad.
2. Download `Mirror-v*-ios-unsigned.ipa` onto your device in Safari (Files app).
3. Open **AltStore → My Apps → `+`** and select the `.ipa` file.
4. Enter your Apple ID credentials when prompted to sign and install Mirror.

### Option 2: SideStore (On-Device Wi-Fi Refresh)
1. Set up [SideStore](https://sidestore.io/) with its WireGuard VPN profile so you can refresh apps without a computer.
2. Download `Mirror-v*-ios-unsigned.ipa` and import it via **SideStore → My Apps → `+`**.

### Option 3: Sideloadly
1. Connect your iPhone or iPad to your computer via USB (or Wi-Fi sync).
2. Open [Sideloadly](https://sideloadly.io/), drag `Mirror-v*-ios-unsigned.ipa` into the IPA slot, enter your Apple ID, and click **Start**.
3. On iOS, go to **Settings → General → VPN & Device Management**, trust your Apple ID developer profile, and launch Mirror.

### 7-Day Re-Sign Requirement (Free Apple IDs)
- Apps signed with a **free Apple ID** expire after **7 days** and are capped at 3 active sideloaded apps per device (including AltStore/SideStore).
- Before day 7 expires, refresh Mirror in AltStore (while on the same Wi-Fi as AltServer) or SideStore (on-device via VPN), or re-install via Sideloadly.
- Mirror automatically rebases stored offline download paths if iOS rotates the app container UUID across re-signs, so your watch history, watchlist, and offline downloads are preserved.
- Signing with a paid Apple Developer Program certificate extends validity to **1 year** (and TrollStore-compatible devices can install permanently without re-signing).

---

## Features

- **Native AVPlayer (`tauri-plugin-mirror-player`):** Full-screen `AVPlayerViewController` with hardware decoding, Picture-in-Picture (PiP), AirPlay, background audio (`UIBackgroundModes: audio`), and Control Center / Lock Screen Now Playing metadata & remote transport controls.
- **Local Rust HLS Proxy (`mirror-core`):** Rewrites upstream playlists, normalizes disguised media segments to `video/mp2t`, refreshes expired stream tokens mid-playback, and triggers automatic player close + OTP verification modal on `NO_TOKEN` / `401` / `403`.
- **Continue Watching & Up Next:** Native playback progress, pause, dismiss (`closed`), and end events persist directly into SQLite (`save_progress_and_spawn_up_next`), with resume reconciliation and an 8-second auto-play Up Next banner.
- **Offline downloads** save supported HLS playlists and media segments in `Documents/Downloads`. Anime sources can also supply a direct MP4. Choose your anime audio preference in Settings before saving an episode. Open Downloads to play saved episodes without a connection. Interrupted transfers can reuse compatible partial files on relaunch.
- **Native Home Screen Widgets (WidgetKit, iOS 15.0+):** Ships an embedded `MirrorWidgets.appex` extension with three dark-cinema widgets synced automatically via App Groups (`tauri-plugin-mirror-widgets`):
  - **Continue Watching** (Small & Medium): Landscape 16:9 backdrop artwork, OTT badge, Offline pill, progress bar or amber **Up Next** badge, and direct Resume / Play Next CTA.
  - **Quick Bar** (Medium): Four-tile launcher for Search, Resume Latest, Downloads (with completed offline count badge), and Home.
  - **Up Next & Watchlist** (Medium & Large): Merged queue showing active Continue Watching items first followed by deduplicated Watchlist bookmarks with 16:9 thumbnails.
- **iPhone & iPad Adaptive UI:** Bottom tab bar (Home, Search, Downloads, Settings) with safe-area insets and `>= 44pt` touch targets on iPhone; persistent left sidebar and split-pane Title Detail layout at regular width (`>= 768pt`) on iPad (with multitasking `UIRequiresFullScreen: false`).
- **Multi-OTT Catalog & Per-Title Memory:** Netflix, Prime Video, and Hotstar home shelves, unified cross-OTT search with recent queries, watchlist bookmarks, watched episode toggles, per-series audio/subtitle language preferences, and configurable API endpoints.

---

## Home Screen Widgets & Deep Links

Mirror registers the `mirror://` custom URL scheme so tapping any widget opens or resumes directly inside the app:

| Deep Link | Behavior |
| --- | --- |
| `mirror://tab/{home\|search\|downloads\|settings}` | Switches directly to the requested tab |
| `mirror://detail/{nf\|pv\|hs}/{titleId}` | Opens the Title Detail screen |
| `mirror://resume/{nf\|pv\|hs}/{titleId}` | Launches native `AVPlayer` directly at the reconciled resume / Up Next point |
| `mirror://resume-latest` | Resumes the most recent Continue Watching item (or opens Home if empty) |

### Sideloading & App Groups (AltStore / SideStore / Sideloadly)
- Both the main app (`Mirror.app`) and `MirrorWidgets.appex` declare the `group.com.netmirror.ios` App Group entitlement.
- During unsigned IPA packaging (`scripts/ios-build.sh`), both `MirrorWidgets.appex` and `Mirror.app` are ad-hoc signed inside-out (`codesign --force --sign - --entitlements ...`) so `com.apple.security.application-groups` is actually embedded in each Mach-O binary's code signature (required because `tauri ios build --no-sign` compiles with `CODE_SIGNING_ALLOWED=NO`). Sideloaders inspect these embedded entitlements when re-signing with your Apple ID certificate.
- When AltStore or SideStore re-signs the IPA with a personal Apple ID, it rewrites the bundle IDs (e.g. `com.netmirror.ios.<TEAM>` and `com.netmirror.ios.<TEAM>.MirrorWidgets`) and provisions a matching App Group (`ALTAppGroups` + `embedded.mobileprovision`).
- Both `tauri-plugin-mirror-widgets` and `MirrorWidgets.appex` resolve the active App Group container dynamically (checking `ALTAppGroups`, `embedded.mobileprovision` entitlements, runtime/host bundle IDs, `MirrorAppGroupIdentifier`, and `group.com.netmirror.ios`) and coordinate reads/writes with `NSFileCoordinator` and first-unlock file protection.
- Note: Free Apple IDs have a 3-app / 10-App-ID weekly quota and Apple restricts custom App Group provisioning on some free-account signing toolchains. Embedding `MirrorWidgets.appex` uses 1 additional App ID alongside the main app — select **"Keep App Extensions"** in AltStore / SideStore when prompted during install. If your signer strips App Groups for a free Apple ID, the main app remains fully functional while widgets stay empty and `MirrorWidgetsPlugin` logs the exact probed App Group IDs.

### Widget Verification Checklist (macOS / Device)

1. **IPA Packaging & Embedded Entitlements (macOS):**
   After `./scripts/ios-build.sh --release`, unzip `ios/build/Mirror-unsigned.ipa` and verify both bundles carry matching App Group entitlements and matching versions:
   ```bash
   codesign -d --entitlements :- Payload/Mirror.app
   codesign -d --entitlements :- Payload/Mirror.app/PlugIns/MirrorWidgets.appex
   ```
   Confirm `com.apple.security.application-groups` includes `group.com.netmirror.ios` on both, `CFBundleIdentifier` is `com.netmirror.ios` / `com.netmirror.ios.MirrorWidgets`, `CFBundleShortVersionString` and `CFBundleVersion` match, and `NSExtension.NSExtensionPointIdentifier` is `com.apple.widgetkit-extension`.
2. **App Group & Data Path (Console.app / Xcode Device Logs):**
   Filter logs by subsystems `com.netmirror.ios` (`MirrorWidgetsPlugin`) and `com.netmirror.ios.MirrorWidgets` (`WidgetStore`). Confirm no `No App Group container provisioned` error appears and `Widget timeline reload flushed for <groupId>` logs after mutations.
3. **Widget Gallery Preview:**
   After launching Mirror and saving at least one Continue Watching or Watchlist item, open the iOS Widget Gallery for Mirror — previews should show your real titles (falling back to placeholder sample titles only when empty).
4. **Refresh Triggers & Background Flush:**
   - Start playback, seek/watch > 5s, then tap **Done** or swipe straight to the Home Screen: Continue Watching widget updates immediately with exact timestamp, remaining time, progress bar, and artwork.
   - Finish a series episode: once Up Next resolves, widget transitions to `UP NEXT` + `Play Next`.
   - Toggle Watchlist bookmark, remove a Continue Watching item, complete or delete an offline download, or pull-to-refresh Home: Watchlist / Quick Bar widgets update immediately.
5. **Timeline & WidgetKit Budget:**
   During continuous playback of the same episode, periodic 5s ticks update `snapshot.json` on disk at minute/percent cadence without spamming `WidgetCenter.shared.reloadAllTimelines()`; timeline reloads fire on structural changes, pause/close/end, mutations, and resign-active/background/foreground transitions, with conservative 4–6h safety-net timeline policies instead of 30m polling.

---

## v1 Limitations

- **No LAN Cast / TV Remote:** Compiled out of the iOS binary (`mirror-core` built with `default-features = false`, omitting `mdns-sd` and `if-addrs`) and hidden in the UI via `platform_capabilities`.
- **Sideload Update Handoff (No Silent Self-Install):** iOS sandboxing prevents sideloaded apps from replacing themselves in place; instead, Mirror checks for new iOS releases in-app and hands off one-tap updates to SideStore (`sidestore://install`), AltStore (`altstore://install`), or Safari (`.ipa` download), alongside the official `altstore-source.json` feed.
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
cargo test -p mirror-ios -p tauri-plugin-mirror-player -p tauri-plugin-mirror-widgets
python3 -m unittest scripts/test_ios_configure_widgets.py
pnpm --filter mirror-ios typecheck
pnpm --filter mirror-ios test
pnpm --filter mirror-ios build
```
