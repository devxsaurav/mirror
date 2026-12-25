# Mirror Anime Backend–UI Contract

> **Status:** Authoritative contract between the Rust backend (`mirror-core`, `desktop/src-tauri`, `ios/src-tauri`) and the UI/client layer (`packages/mirror-client`, `desktop/src`, `ios/src`).
> **Scope:** Desktop + iOS Tauri commands, DTOs, local streaming proxy, skip intro/outro enrichment, and source selection/recovery.
> **Auth model:** **100% keyless.** Anime catalog, metadata, search, playback, and skip times never require a NetMirror OTP token and never return `"NO_TOKEN"` or emit `proxy-no-token`.

---

## 1. Platform & Canonical Identifiers

| Concept | Format | Example | Validation Rules |
|---------|--------|---------|------------------|
| Platform (`ott`) | `"anime"` | `"anime"` | Case-insensitive in Rust (`Ott::Anime`); serialized lowercase as `"anime"`. |
| Title ID | `<anilist_id>` | `"1"`, `"101921"` | Positive base-10 integer (`>= 1`). Rejects `"0"`, negative, non-numeric, or `:`-delimited strings. |
| Season ID | `<anilist_id>:<audio>` | `"1:sub"`, `"1:dub"` | `<audio>` is strictly `"sub"` or `"dub"`. |
| Episode / Content ID | `<anilist_id>:<audio>:<episode>` | `"1:sub:1"`, `"1:dub:3"` | `<episode>` is a 1-based positive integer `<= aired` released episodes on AniList. |

### Identity Invariants

1. **Provider-independent IDs:** Title, season, and episode IDs are anchored exclusively to AniList IDs. Provider slugs/IDs never leak into watch history, watchlist, track preferences, or resume state.
2. **Audio isolation:** Subtitled (`sub`) and English dub (`dub`) share the same AniList title ID, but have distinct season IDs (`<id>:sub` vs `<id>:dub`) and episode IDs (`<id>:sub:<ep>` vs `<id>:dub:<ep>`). Resuming an episode never silently switches audio.
3. **Released-only episodes:** Episodes beyond AniList's released count (`status == "NOT_YET_RELEASED"` → `0`, `nextAiringEpisode` → `episode - 1`, else `episodes`) are never listed and are rejected on playback resolution.
4. **Franchise seasons:** Direct `TV` / `TV_SHORT` / `ONA` `PREQUEL` / `SEQUEL` AniList relations are grouped chronologically as `seasons` on `TitleDetail` (capped at 20). Films, OVAs, specials, and spin-offs remain separate catalog titles.

---

## 2. Existing Tauri Commands Reused for `ott = "anime"`

Both **Desktop** (`desktop/src-tauri`) and **iOS** (`ios/src-tauri`) support `ott: "anime"` through the existing command names with backwards-compatible DTOs (all new fields are optional and omitted for `nf` / `pv` / `hs`).

### 2.1 `get_home`

```ts
invoke<Home>("get_home", { ott: "anime", forceRefresh?: boolean })
```

- Cached in SQLite `catalog_cache` under `"home:anime"` (TTL 900s) unless `forceRefresh` is `true`.
- Returns `Home`:
  - `ott`: `"anime"`
  - `slider`: top 5 trending anime (`Slide[]`). Each `Slide` populates `id`, `ott: "anime"`, `img` (banner or cover), `logo: ""`, `desc` (HTML-stripped plain text), `rating` (`"8.6 / 10"` or `""`), and additive `title?: string`.
  - `rows`: 3 vertical (`layout: "v"`) rows:
    1. `"Trending anime"`
    2. `"Airing now"`
    3. `"All-time favourites"`
  - Each `Poster` populates `id`, `ott: "anime"`, `poster` (`coverImage.large`), and additive `title?: string`.

### 2.2 `search_catalog`

```ts
invoke<SearchItem[]>("search_catalog", { ott: "anime" | "all", query: string })
```

- **`ott: "anime"`**:
  - Queries AniList GraphQL (`SEARCH_MATCH`, `perPage: 30`, `isAdult: false`).
  - If AniList returns 0 matches (e.g. partial prefix queries like `"kagu"`), falls back to keyless Kitsu prefix search filtered to non-NSFW/non-Rx entries with explicit `anilist/anime` mappings, returning canonical AniList IDs (cached 10 minutes).
  - If both AniList and Kitsu fail, returns an error (never masks an outage as an empty result).
- **`ott: "all"`**:
  - Searches `nf`, `pv`, `hs`, and `anime` in parallel and round-robin interleaves results.
- Each `SearchItem`: `{ id: string, ott: "anime", title: string, poster: string }`.

### 2.3 `get_title` & `prefetch_title`

```ts
invoke<TitleBundle>("get_title", { ott: "anime", id: string })
invoke<void>("prefetch_title", { ott: "anime", id: string })
```

- `id` must be a positive decimal AniList ID string (e.g. `"1"`).
- Cached in SQLite `catalog_cache` under `"title:anime:<id>"` (TTL 1800s).
- `detail: TitleDetail`:
  - `id`: `"<anilist_id>"`, `ott`: `"anime"`, `type`: `"series"` (uniform across TV/ONA/OVA/MOVIE so audio editions and episode IDs work consistently).
  - `title`: English title if present, else Romaji.
  - `year`: `"YYYY"` or `""`, `rating`: `"X.X / 10"` or `""`, `runtime`: `"<N> min"` or `""`, `quality`: `""`, `imdbRating`: `""`.
  - `desc`: HTML-stripped plain text.
  - `poster`: `coverImage.large`, `backdrop`: `bannerImage` or fallback `coverImage.large`.
  - `langs`:
    ```json
    [
      { "code": "sub", "label": "Subtitled" },
      { "code": "dub", "label": "English dub" }
    ]
    ```
  - `genres`: AniList genre strings (e.g. `["Action", "Sci-Fi"]`).
  - `moreDetails`: `DetailFact[]` with available facts (`Format`, `Status`, `Episodes`, `Score`, `MAL ID`).
  - `seasons`: `Season[]` (chronological franchise chain). Each `Season` includes additive optional `editions`:
    ```ts
    export interface SeasonEdition {
      id: string;    // "<release_id>:sub" | "<release_id>:dub"
      code: "sub" | "dub";
      label: string; // "Subtitled" | "English dub"
    }

    export interface Season {
      id: string;                 // "<release_id>:sub"
      number: number;             // 1-based ordinal
      label: string;              // Release title
      episodes: number;           // Released (aired) episode count
      editions?: SeasonEdition[]; // Present on anime seasons; omitted on nf/pv/hs
    }
    ```
  - `seasonId`: `"<requested_id>:sub"` (preserves the requested release even when it is Season 2+).
  - `episodes`: `EpisodePage` for `<requested_id>:sub` page 1 (50 items/page, enriched with AniZip episode titles/summaries/stills/runtimes when available; graceful fallback to `"Episode N"`).
- `progress`, `inWatchlist`, `trackPref`, `skipRange`: populated from SQLite using `ott = "anime"`.

### 2.4 `get_season`

```ts
invoke<EpisodePage>("get_season", { ott: "anime", seasonId: string, page: number })
```

- `seasonId`: `"<anilist_id>:<sub|dub>"` (pass `"<id>:dub"` to load English dub episode IDs, `"<id>:sub"` for Subtitled).
- `page`: `1..=201`, 50 episodes per page.
- Returns `EpisodePage { items: Episode[], nextPage: number | null }` with `Episode.id = "<anilist_id>:<sub|dub>:<num>"`.

### 2.5 `resolve_playback` (Auto-Resolution)

```ts
invoke<PlaybackSession>("resolve_playback", { ott: "anime", contentId: string })
```

- **Keyless:** does not check or require a NetMirror OTP token.
- `contentId`: `"<anilist_id>:<sub|dub>:<episode>"`.
- Races eligible keyless providers in stages with a [bounded HD selection window](anime-providers.md), registers the winning stream with the local Rust proxy, and returns `PlaybackSession`:

```ts
export interface ExternalSubtitleTrack {
  /** Local proxy WebVTT URL (SRT/ASS/SSA converted to WebVTT automatically). */
  url: string;
  /** Original upstream subtitle URL (diagnostic/reference only; players should use `url`). */
  directUrl: string;
  label: string;
  language: string;
  /** Always "text/vtt" when fetched via `url`; original upstream MIME is normalized. */
  mimeType: string;
  default: boolean;
}

export interface SkipSegment {
  startMs: number;
  endMs: number;
  /** Origin tag: "provider" | "aniskip" | "manual" */
  source: string;
}

export interface AnimeSkipRanges {
  intro?: SkipSegment | null;
  outro?: SkipSegment | null;
}

export interface PlaybackSession {
  // Existing fields (present for all OTTs including anime)
  sessionId: string;
  /**
   * Local proxy entry URL:
   * - HLS (`application/x-mpegURL`): `http://127.0.0.1:<port>/hls/<sessionId>/master.m3u8`
   * - MP4 (`video/mp4`):             `http://127.0.0.1:<port>/media/<sessionId>`
   */
  proxyMasterUrl: string;
  directUrl: string;
  referer: string;
  title: string;
  ep: string;      // e.g. "Episode 3"
  epTitle: string; // e.g. "Honky Tonk Women" or "Episode 3"

  // Additive optional fields (populated for anime; omitted for nf/pv/hs)
  mimeType?: "application/x-mpegURL" | "video/mp4" | string;
  headers?: Record<string, string>;
  subtitles?: ExternalSubtitleTrack[];
  provider?: string;
  availableProviders?: string[];
  failedProviders?: string[];
  skipRanges?: AnimeSkipRanges | null;
}
```

#### Subtitle Default Promotion Rule
When `audio == "sub"` and no returned subtitle has `default == true`, the backend promotes the first English subtitle (`language` equal to `en`, `eng`, `en-*`, or `label` case-insensitively `"English"`) to `default = true`. A saved user preference of `"off"` still takes priority in the player UI.

### 2.6 `play_native` (iOS Native AVPlayer)

```ts
invoke<void>("play_native", { req: PlayNativeRequest })
```

- Works identically when `req.ott == "anime"` without checking for a NetMirror token.
- Resolves via `AnimeService`, registers the stream on the local proxy (injecting any external VTT/SRT/ASS subtitles into the rewritten HLS master playlist so AVPlayer natively surfaces them in its subtitle picker), and launches AVPlayer on `proxyMasterUrl`.
- Optional additive fields on `PlayNativeRequest` (defaults to `None` / empty; accepts `null`):
  - `provider?: string | null` — pin a specific anime source.
  - `excludeProviders?: string[] | null` — exclude failed sources during recovery.
  - `skipIntroMode?: "manual" | "auto" | "off" | null`
  - `skipOutroMode?: "manual" | "auto" | "off" | null`

### 2.8 `AppSettings` Additive Anime Preferences

Persisted in SQLite `settings` JSON with backwards-compatible defaults:
- `animeAudioPref`: `"sub" | "dub"` (default `"sub"`)
- `animeProvider`: `string` (`""` for automatic racing, or explicit provider slug)
- `animeSkipIntro`: `"manual" | "auto" | "off"` (default `"manual"`)
- `animeSkipOutro`: `"manual" | "auto" | "off"` (default `"manual"`)

### 2.7 Progress, Resume, Watchlist, Preferences, MPV

- `save_progress`, `get_continue_watching`, `remove_continue_watching`, `resolve_resume_target`, `resolve_series_primary_cta`, `get_watchlist`, `toggle_watchlist`, `save_track_pref`, `save_skip_range` all accept `ott: "anime"` directly.
- Up Next background resolution (`CachedEpisodeSource`) routes `Ott::Anime` to `AnimeService`, advancing within the active `<id>:<sub|dub>` edition and across chronological franchise seasons while preserving the chosen `sub`/`dub` edition.
- Desktop `play_in_mpv` (`MpvLaunchRequest`) accepts optional additive `headers?: Record<string, string>` and `subtitles?: ExternalSubtitleTrack[]` (when omitted, behavior is unchanged).

---

## 3. Dedicated Additive Anime Tauri Commands (Desktop + iOS)

Registered in both `desktop/src-tauri` and `ios/src-tauri`:

### 3.1 `list_anime_providers`

Lists registered anime stream adapters in priority order so the UI can display a source selector or diagnostics menu.

```ts
export interface AnimeProviderInfo {
  name: string;         // Stable provider slug, e.g. "animegg", "anizone", "senshi"
  label: string;        // Display name, e.g. "AnimeGG", "AniZone", "Senshi"
  supportsSub: boolean;
  supportsDub: boolean;
  configured: boolean;  // true for all built-in keyless providers; false for unconfigured optional APIs (e.g. reanime)
}

invoke<AnimeProviderInfo[]>("list_anime_providers")
```

Built-in keyless providers ported from `projector-remote`:
1. `animegg` (AnimeGG — sub + dub, MP4/HLS)
2. `anineko` (AniNeko — sub + dub, HLS)
3. `anikoto` (AniKoto — sub + dub, HLS/MP4 + inline skips)
4. `anizone` (AniZone — sub only, HLS + subtitles + chapter VTT skips)
5. `anibd` (AniBD — sub + dub, HLS)
6. `senshi` (Senshi — sub + dub, HLS + subtitles + MAL episode skips)
7. `kaa` (KickAssAnime — sub + dub, HLS)
8. `animedunya` (AnimeDunya — sub only, HLS/MP4 + subtitles)
9. `anidbapp` (AniDB.app — sub + dub, HLS)
10. `animenosub` (AnimeNoSub — sub + dub, HLS)
11. `animeonsen` (AnimeOnsen — sub only, HLS + Bearer headers + subtitles + inline skips)
12. `aniwaves` (AniWaves — sub + dub, HLS/MP4 + inline skips)
13. `reanime` (ReAnime API — sub + dub; optional, `configured: false` unless base URL is configured via `MIRROR_REANIME_URL`)

### 3.2 `resolve_anime_playback` (Source Selection & Recovery)

Resolves a specific anime episode with optional explicit source pinning or failed-provider exclusion.

```ts
export interface ResolveAnimePlaybackRequest {
  /** Canonical anime episode ID: "<anilist_id>:<sub|dub>:<episode>" */
  contentId: string;
  /** Optional explicit provider slug (e.g. "anizone"). Omit/null to race all eligible providers. */
  provider?: string | null;
  /** Provider slugs to exclude (e.g. failed providers during automatic playback recovery). */
  excludeProviders?: string[];
}

invoke<PlaybackSession>("resolve_anime_playback", { req: ResolveAnimePlaybackRequest })
```

**Source selection & recovery flow for UI:**
1. **Initial play:** call `resolve_playback("anime", contentId)` (or `resolve_anime_playback({ contentId })`). Record `session.provider` and `session.sessionId`.
2. **Stream/playback error recovery:** if hls.js / HTML5 `<video>` / AVPlayer fails to start or errors on `session.proxyMasterUrl`, call `resolve_anime_playback({ contentId, excludeProviders: [...triedProviders] })` to fall back cleanly to the next healthy provider without touching AniList IDs or watch history.
3. **Manual source switch:** show providers from `list_anime_providers()` filtered by `supportsSub` / `supportsDub` and `configured == true`. Call `resolve_anime_playback({ contentId, provider: selectedName })`.

### 3.3 `get_anime_skip_times` (Intro / Outro via Provider + Chapters + AniSkip)

Enriches intro/outro skip segments **after** the player loads metadata and knows the real media duration (`durationMs`). Kept off playback's critical path so video starts immediately.

```ts
export interface AnimeSkipTimesRequest {
  /** Canonical anime episode ID: "<anilist_id>:<sub|dub>:<episode>" */
  contentId: string;
  /** Player-reported total duration in milliseconds (must be > 0). */
  durationMs: number;
  /** Optional active PlaybackSession.sessionId to reuse inline provider skips, Senshi ID, and chapter URL. */
  sessionId?: string | null;
}

invoke<AnimeSkipRanges>("get_anime_skip_times", { req: AnimeSkipTimesRequest })
```

**Priority & validation waterfall:**
1. Inline provider `skipRanges` captured during stream resolution (from `sessionId`, if any), validated against `0 <= startMs < endMs <= durationMs`.
2. Senshi `/episodes/<malId>` lookup (2s timeout) if the active session resolved via `senshi` and AniList has `idMal > 0`.
3. WebVTT chapter cues from the session's `chapterUrl` (e.g. AniZone, 2s timeout), matching explicit cue labels `intro`/`opening`/`op` and `outro`/`ending`/`ed`/`credits`.
4. Keyless **AniSkip v2** (`https://api.aniskip.com/v2/skip-times/<malId>/<ep>?types[]=op&types[]=ed&episodeLength=<sec>`, 3s timeout). Crowd-sourced intervals are accepted **only** when `|item.episodeLength - durationSec| <= 2.0` so ranges are never shifted across mismatched cuts. Cached in-memory (24h hit, 10m empty, 1m transient error; LRU cap 128).

**UI guidance for Skip Intro / Skip Outro:**
- If `PlaybackSession.skipRanges` already contains `intro` or `outro`, the UI may use it immediately, then refine/fill missing ranges by calling `get_anime_skip_times` once `loadedmetadata` reports `durationMs > 0`.
- User-saved manual `SkipRange` (`TitleBundle.skipRange`, in seconds, intro-only) remains supported via `save_skip_range`; UI may treat manual overrides as highest precedence when present.
- `AnimeSkipRanges` timestamps are in **milliseconds** (`startMs`, `endMs`), matching `WatchProgress.positionMs` and native player events.

---

## 4. Local Streaming Proxy Contract

All anime playback URLs returned in `PlaybackSession` route through Mirror's local Rust proxy (`http://127.0.0.1:<port>`):

| Route | Purpose | Notes |
|-------|---------|-------|
| `GET /hls/{session_id}/master.m3u8` | Rewritten HLS master playlist | Injects upstream `Referer` + custom `headers` (e.g. `Authorization: Bearer ...`). Injects `#EXT-X-MEDIA:TYPE=SUBTITLES` entries for external anime subtitles so iOS AVPlayer displays them natively. |
| `GET /hls/{session_id}/manifest.m3u8?u=<b64>` | Rewritten HLS variant/media playlist | Forwards session `Referer` + `headers`. |
| `GET /hls/{session_id}/seg.ts?u=<b64>` | HLS media segment or AES-128 key | Streams bytes with session `Referer` + `headers`. Preserves `video/mp4` for `.m4s`/`.mp4` init/media segments and `video/mp2t` for TS segments. |
| `GET /hls/{session_id}/sub.vtt?u=<b64>` | Proxied subtitle track | Fetches with session `Referer` + `headers`. Normalizes WebVTT, converts `.srt` and `.ass`/`.ssa` to WebVTT (`text/vtt; charset=utf-8`). |
| `GET /hls/{session_id}/ext-sub/{idx}.m3u8` | Synthetic VOD subtitle playlist | References `/hls/{session_id}/sub.vtt?u=<b64>` for AVPlayer HLS subtitle renditions. |
| `GET /media/{session_id}` | Direct MP4/progressive media proxy | Forwards HTTP `Range` requests + session `Referer` + `headers`; returns `200`/`206` with `Accept-Ranges`, `Content-Range`, `Content-Length`, `Content-Type`. |

### Player Selection Hint
- If `session.mimeType === "video/mp4"` (or `session.proxyMasterUrl` contains `/media/`), attach `session.proxyMasterUrl` directly to HTML5 `<video src=...>` (desktop embedded) or AVPlayer (iOS) rather than hls.js.
- Otherwise (`application/x-mpegURL`), play via hls.js (desktop) or native HLS/AVPlayer (iOS).
- External subtitle tracks in `session.subtitles` can be rendered as `<track>` elements on desktop (using `sub.url`), while iOS AVPlayer receives them automatically via the rewritten master playlist.

---

## 5. Error Strings & Edge Cases

| Scenario | Error Message Pattern | UI Handling |
|----------|-----------------------|-------------|
| Invalid AniList title/season/episode ID | `invalid anime ID ...` / `invalid AniList ID` / `invalid anime audio` / `invalid anime episode` | Show validation/error state; never open OTP modal. |
| Episode not yet aired | `episode is not released for this AniList title` | Show unreleased badge/message. |
| All providers timed out | `anime: providers timed out for episode <ep>` | Offer Retry / Pick Source. |
| No provider had a playable source for requested audio | `anime: no available <sub\|dub> source for episode <ep>` | Suggest trying the other audio edition (`sub`/`dub`) or manual source selection. |
| Explicit unknown provider | `unknown anime provider: <name>` | Refresh provider list via `list_anime_providers`. |
| AniList/Kitsu search outage | `AniList: ...` / `upstream HTTP ...` | Show error banner (not "No results"). |
| Anime CDN 401/403 during streaming | Proxy returns HTTP 401/403/502; **never** emits `proxy-no-token`. | Trigger `resolve_anime_playback` recovery with `excludeProviders`. |

---

## 6. Ownership & Boundaries

- **Rust Backend (this owner):** `crates/mirror-core/src/anime/*`, `crates/mirror-core/src/netmirror/types.rs`, `crates/mirror-core/src/hls.rs`, `crates/mirror-core/src/proxy/mod.rs`, `crates/mirror-core/src/resume.rs`, `desktop/src-tauri/src/*`, `ios/src-tauri/src/*`, `docs/anime-contract.md`, `docs/anime-backend.md`.
- **UI / Client (separate agent):** `packages/mirror-client/*`, `packages/ui/*`, `desktop/src/*`, `ios/src/*`.

## Episode navigation and list import

- Episode numbers are local to the selected AniList release. Use page `1 + floor((episode - 1) / 50)` and locate the returned episode by number. Jumping highlights the episode without starting playback. Check episode 1011 on page 21, and Up Next from 1050 to 1051 across pages 21 and 22.
- Audio selection lives in the player. A successful explicit switch sets the default for unwatched titles. Resuming a title retains its edition. Test an unavailable dub and a switch while seeking. Neither an unsuccessful request nor a passive resume should overwrite the default.
- On Android phones open Library → Import MAL. On desktop and iOS open Settings → Anime. Choose a MyAnimeList anime export in XML or gzipped XML format. The export is parsed on-device. Only anime IDs are submitted to AniList in batches of up to 50 for matching.
- Plan to Watch adds missing bookmarks. Watching and Completed retain episode counts separately from Mirror watch history. Reimport the same file to check deduplication. Test an existing bookmark, a missing match and a rate-limited batch. Retry should preserve earlier matches.
- TV supports the episode and audio controls. MAL import is local to each supported device. There is no account sync.

## Download commands

- `probe_download({ ott, contentId, provider? })` returns real qualities, languages and measured sizes for the picker.
- `enqueue_download` and `enqueue_downloads_batch` accept `audioLangs`. An empty list keeps every language.
- `prioritize_download({ id })` moves a queued item to the front. It returns `false` once the item has started.
- `redownload({ id })` fetches a finished item again to pick up missing languages. The existing file is kept if that fails.
- `DownloadRecord` also carries `audioLangs`, `missingAudio`, `source`, `height`, `skipRanges`, and the live-only `bytesTotal` and `speedBps`.
