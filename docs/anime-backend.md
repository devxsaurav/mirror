# Mirror Anime Rust Backend — Developer Guide (DX)

This guide explains the architecture, module boundaries, proxy mechanics, testing strategy, and troubleshooting workflow for the keyless Rust anime backend shared by Mirror Desktop (`desktop/src-tauri`) and Mirror iOS (`ios/src-tauri`).

For the wire-level Tauri command & DTO contract shared with the UI, see [anime-contract.md](./anime-contract.md).

---

## 1. Architecture & Deep Module Map

Desktop and iOS share the platform-neutral `mirror-core` crate (`crates/mirror-core/src/anime/`), keeping AniList identities decoupled from replaceable stream providers:

```text
crates/mirror-core/src/anime/
├── mod.rs         Public facade & re-exports
├── types.rs       Canonical ID parsers, Media/Stream/Skip/Contract DTOs, URL & MIME helpers
├── http.rs        Bounded reqwest helpers (8s GET timeout, 1 retry on 5xx/net, 8 MiB cap, cookie reader)
├── matching.rs    HTML stripping/entity decode, strict normalized title matching, Dice scoring, JS/JSON extractors
├── metadata.rs    Keyless AniList GraphQL client (5m cache, prequel/sequel chain) + Kitsu prefix fallback (10m cache)
├── episodes.rs    Released-only episode pagination (50/page) + AniZip episode metadata enrichment (30m cache)
├── skip.rs        Provider SkipFields parser, WebVTT chapter parser, keyless AniSkip v2 client (24h hit cache)
├── providers.rs   AnimeProvider trait + 13 keyless/configurable stream adapters
├── service.rs     AnimeService orchestrator (concurrent racing w/ cancellation, sequential fallback, skip waterfall)
├── tests.rs       Offline unit & local-axum integration tests
└── fixtures/      Deterministic JSON & VTT fixtures (AniList, AniZip, Kitsu, AniSkip, WebVTT chapters)
```

### Thin Shell Integration
- **`desktop/src-tauri/src/lib.rs`** & **`ios/src-tauri/src/lib.rs`**:
  - Instantiate `Arc<AnimeService>` in `AppState`.
  - Dispatch `Ott::Anime` inside existing commands (`get_home`, `search_catalog`, `get_title`, `prefetch_title`, `get_season`, `resolve_playback`, `play_native`, `save_progress`).
  - Register `list_anime_providers`, `resolve_anime_playback`, and `get_anime_skip_times`.
- **`crates/mirror-core/src/proxy/mod.rs`** & **`crates/mirror-core/src/hls.rs`**:
  - Inject per-session upstream `Referer` + custom headers (`Authorization`, `Origin`, etc.) across playlists, segments, subtitles, and MP4 byte-range requests.
  - Serve direct MP4 streams at `/media/{session_id}` with HTTP `Range` passthrough.
  - Convert `.srt` and `.ass`/`.ssa` subtitles to WebVTT on `/hls/{session_id}/sub.vtt?u=<b64>`.
  - Inject external anime subtitles into rewritten HLS master playlists via `/hls/{session_id}/ext-sub/{idx}.m3u8` so iOS AVPlayer renders them natively without Swift changes.
  - Never trigger NetMirror token refresh or `proxy-no-token` events for `Ott::Anime`.
- **`crates/mirror-core/src/resume.rs`**:
  - `CachedEpisodeSource::with_anime(...)` resolves Up Next progression for anime while preserving the active audio edition (`<id>:sub` vs `<id>:dub`) across pages and sequel seasons.

---

## 2. Canonical ID & Matching Rules

- **Title ID:** positive base-10 AniList ID (`"1"`, `"101921"`).
- **Season ID:** `"<anilist_id>:<sub|dub>"` (e.g. `"1:sub"`, `"1:dub"`).
- **Episode ID:** `"<anilist_id>:<sub|dub>:<episode>"` (1-based, bounded by `Media::aired()`).
- **Strict matching invariant:**
  - `normalized()` keeps `?` and `!` (mapping full-width `？` / `！`) so `Kaguya-sama?` and `K-On!!` are never confused with Season 1.
  - `unique_match()` requires exactly **one** candidate ID across all search queries; ambiguous or partial matches are rejected rather than playing the wrong season/movie.
  - Providers with MAL/AniList IDs (AniDB.app, AnimeOnsen, AniKoto, Senshi, AnimeDunya) verify the external ID directly.

---

## 3. Resolution, Fallback & Source Selection

- **Default (`resolve_playback("anime", contentId)`):** runs `AnimeService::resolve_concurrent`:
  - Starts eligible providers in groups of four spaced 250 ms apart, ordered by recent latency and failures, under a 40s overall deadline.
  - Reads HLS master resolutions and keeps the best candidate for up to 450 ms after the first playable result. A 1080p or higher stream can win immediately.
  - Rejects HTML/embed-only URLs and promotes the first English external subtitle to `default = true` when `audio == Sub` and no default was marked.
- **Explicit Source & Recovery (`resolve_anime_playback`):**
  - Pin a source by setting `provider: "<slug>"`.
  - Recover from playback failures by passing `excludeProviders: ["<failed_provider>", ...]`.

### Optional Environment Overrides
The [direct providers](anime-providers.md) and built-in site adapters work with zero configuration. Optional self-hosted adapters use the following environment variables.
- `MIRROR_REANIME_URL` — base URL for a self-hosted `ReAnime-API` server.
- `MIRROR_ANIKOTO_API_URL` — base URL for a maintained AniKoto JSON API deployment.

---

## 4. Skip Intro / Outro Enrichment

`get_anime_skip_times` is intentionally **off playback's critical path**:
1. Player starts immediately with any inline provider `PlaybackSession.skipRanges`.
2. Once the player knows `durationMs > 0`, the UI calls `get_anime_skip_times({ contentId, durationMs, sessionId })`.
3. Waterfall fills missing `intro` / `outro` in priority order:
   1. Inline provider `skipRanges` stored on `sessionId`
   2. Senshi `/episodes/<malId>` (when winning provider was `senshi`)
   3. WebVTT chapter cues from `chapterUrl` (e.g. AniZone)
   4. Keyless **AniSkip v2** (`https://api.aniskip.com/v2/skip-times/<malId>/<ep>`) with strict `|episodeLength - durationSec| <= 2.0s` verification and 24h hit caching.

---

## 5. Adding or Updating a Provider Adapter

1. Implement `AnimeProvider` in `crates/mirror-core/src/anime/providers.rs` (or a new submodule if large):
   - Return `supports_dub() -> false` for sub-only providers so concurrent dub resolution skips them immediately.
   - Always validate title identity (`unique_match` or verified AniList/MAL ID) and reject HTML/embed URLs.
   - Use `http::request_bytes` / `http::get_json` to inherit the 8s per-attempt timeout, single 5xx retry, and 8 MiB response cap.
2. Register the provider in `AnimeService::new` (`crates/mirror-core/src/anime/service.rs`).
3. Add a deterministic local `axum` mock test in `crates/mirror-core/src/anime/tests.rs` verifying:
   - Exact title matching / ambiguity rejection
   - Sub vs dub handling (including dub rejection if sub-only)
   - Stream URL, MIME type, headers/referer, subtitles, and skip ranges

---

## 6. Verification Commands (For Maintainers / CI)

The default suite uses local mock servers and checked-in fixtures.

```bash
# Core anime + HLS + proxy + resume unit & integration tests
cargo test -p mirror-core anime::
cargo test -p mirror-core hls::
cargo test -p mirror-core proxy::
cargo test -p mirror-core resume::

# Desktop & iOS Rust crate typecheck + unit tests
cargo test -p net-mirror-rust --lib
cargo test -p mirror-ios --lib
```

Android mobile and TV share the Kotlin adapters under `android-app/core-data/src/main/kotlin/com/personal/mirror/data/anime`. When changing a provider, compare the Rust and Kotlin fixtures and run `./gradlew --max-workers=1 testDebugUnitTest` from `android-app`.

For an optional network check, run `cargo test -p mirror-core live_anime_resolution -- --ignored --nocapture`. It searches for Cowboy Bebop and checks the first bytes of the selected stream. This contacts third-party services and depends on regional availability. It does not verify decoding or subtitle synchronization.
