# Contributing to Mirror

Thank you for your interest in contributing to **Mirror**. Both the desktop app (`desktop/`) and the Android app (`android-app/`) live in this repository so protocol updates, bug fixes, and documentation can evolve together.

## Getting Started

1. Fork the repository and create a branch from `main`.
2. Follow [`docs/building.md`](docs/building.md) to set up the toolchain for the platform you are changing (`desktop/` and/or `android-app/`).
3. Keep changes scoped and avoid mixing unrelated formatting changes with feature or bugfix commits.

## Verification Before Opening a Pull Request

### Desktop (`desktop/`)

```bash
cd desktop
pnpm build
cargo test --manifest-path src-tauri/Cargo.toml
```

### Android (`android-app/`)

```bash
cd android-app
./gradlew testDebugUnitTest
./gradlew assembleDebug
```

## Guidelines

- **Never commit personal files or secrets:** Do not commit `local.properties`, signing keystores (`.jks`, `.keystore`), live `usertoken` values, TMDB API keys, or local build artifacts.
- **Keep API changes documented:** If upstream NetMirror TV API behavior changes (headers, endpoints, playlist format), update [`docs/api.md`](docs/api.md) alongside the client implementation.
- **Write unit tests for parsing and logic:** Both `desktop/src-tauri` (Rust) and `android-app/app/src/test` (JUnit) include offline fixture-based tests. Add or update fixtures with synthetic/redacted tokens rather than live session tokens.
- **Avoid hardcoded user paths:** Any OS integration should degrade gracefully when optional tools (`mpv`, `ffmpeg`, desktop theme files) are absent.

## Reporting Issues

When filing a bug report, please include:
- Client (`desktop` or `android-app`) and OS/Android version
- Steps to reproduce
- Relevant logs or error messages (with any `usertoken` redacted)
