# Downloads overhaul

**Goal.** Fast, reliable downloads that work as well for anime as for the regular catalog, on desktop, iOS and Android.

**Rules**
- Every audio language and subtitle is included by default. Advanced options can drop languages; at least one stays. An empty selection means "all". If an episode has none of the chosen languages it keeps its default audio.
- The language choice is remembered per show. Settings holds the general default: all, or my languages.
- Anime: when a file contains several languages they are ordinary tracks. When sub and dub are separate files, "Also save dub/sub" is offered, off by default.
- 1–6 simultaneous downloads, default 3, sharing 24 connections (up to 12 per download). HTTP 429, or 503 with `Retry-After`, halves the host limit and honours the wait.
- Progress is based on bytes, never moves backwards, and comes with speed and time left.
- A language that can't be fetched after retries is reported on the finished item, never dropped silently.
- Partial files are reused only when the stream is the same one (staging fingerprint).

**Engine (`mirror-core`)**
- `downloader/engine.rs`: one HLS engine for both catalogs (AES-128, retries, token refresh, interleaved tracks, concurrent subtitles) and a chunked MP4 fetcher.
- `downloader/limits.rs`: ordered download slots and adaptive connection limits. A slot is freed before remuxing.
- `AnimeService::resolve_for_download`: compares sources for up to 8 s after the first hit and ranks by requested quality, then working subtitles (Sub edition), then languages. Playback keeps its fast race.
- `DownloadManager::probe`: real qualities, languages and sampled sizes for the picker.

**Out of scope.** iOS background transfers, desktop fMP4, auto-download of new episodes.
