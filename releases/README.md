# Fire TV Release Builds

This directory contains pre-built Mirror TV APKs for sideloading on Amazon Fire TV Stick.

## Files

| File | Description |
|------|-------------|
| `fire-tv/mirror-tv-release.apk` | Fire TV release APK (signed with debug key, sideload-ready) |

## Installation

1. Enable "Apps from Unknown Sources" on your Fire TV Stick (Settings → Applications → Developer Options)
2. Transfer the APK to your Fire TV (USB, adb push, or file manager)
3. Open the APK to install

## Building from Source

```bash
cd android-app
./gradlew :app-tv:assembleRelease
```

The release APK will be at `app-tv/build/outputs/apk/release/app-tv-release.apk`.

## Source

Built from `s4nch1tt/mirror` branch `main` via GitHub Actions workflow `Build Fire TV APK`.
