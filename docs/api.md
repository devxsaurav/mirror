# NetMirror TV API Reference

> **Third-Party API Disclaimer:** The endpoints documented below belong to an independent third-party service outside our control. We do not operate, maintain, or take responsibility for these APIs, their availability, or the content they return. Mirror consists solely of the client frontend, the Rust desktop application (`desktop/`), and the Android APK (`android-app/`).

Technical specification for the NetMirror TV HTTP API (`/newtv/*.php`), covering hosts, request headers, authentication, catalog selection, browse/metadata endpoints, image URL templates, and HLS playback delivery.

Dynamic values such as CDN hostnames, content IDs, and stream tokens rotate over time and are shown as examples.

## 1. Hosts and Infrastructure

| Host | Role |
|------|------|
| `tv.imgcdn.kim` | Primary API backend (`/newtv/*.php`), Cloudflare-fronted |
| `imgcdn.kim` | Poster, backdrop, and episode artwork CDN |
| `net52.cc` | Origin domain; required as `Referer` for HLS playlists and streams |
| `s12.freecdn39.top` | HLS video and audio segment CDN (hostname rotates) |
| `pv.subscdn.top` | WebVTT subtitle CDN |
| `m.media-amazon.com` | Artwork CDN for the `pv` catalog |

## 2. Request Headers and Authentication

The API is stateless: it uses no cookies and no server-side sessions. Client identification, catalog selection, and playback authorization are passed via HTTP request headers.

### Required and Optional Headers

1. **`x-requested-with: NetmirrorNewTV v1.0`**
   Required on all API calls.
2. **`User-Agent`**
   Desktop Firefox User-Agent string with the ` /OS.GatuNewTV v1.0` suffix.
3. **`ott: <nf|pv|hs>`**
   Selects the target catalog for browse, detail, search, and playback requests (see §3).
4. **`Referer: https://net52.cc`**
   Required for HLS playlist and media segment requests (optional for image assets).
5. **`usertoken: <value>`**
   Authorization token required for playback resolution (`player.php`).
   Format: `<hex32>::<hex32>::<unixtime>::ni`, where `<unixtime>` is the issuance timestamp. Tokens expire after a limited lifetime and must be renewed via `otp.php`.

### Unauthenticated or Expired Token Behavior

- `main.php` and `post.php` still return catalog data, with `status: "otp"` and `usertoken: ""`.
- `player.php` returns `status: "otp"` with an untokenized `video_link` (no `?in=` query parameter), which the media CDN rejects.

### OTP Token Flow (`otp.php`)

Endpoint: `GET https://tv.imgcdn.kim/newtv/otp.php`
Headers: `x-requested-with` is required (`ott` is not required).

- **Fetch OTP challenge (without `otp` header):**
  Returns challenge metadata including an image URL displaying the current 6-digit code:
  ```json
  {
    "otp": "",
    "pub_msg_img": {
      "img": "https://tv.imgcdn.kim/otp2.jpg"
    }
  }
  ```
- **Submit OTP (with `otp: <code>` request header):**
  - Valid code:
    ```json
    {
      "otp": "111111",
      "status": "ok",
      "usertoken": "<hex32>::<hex32>::<unixtime>::ni"
    }
    ```
  - Invalid code:
    ```json
    {
      "status": "error",
      "error_msg": "Invalid OTP, Please Enter Valid OTP"
    }
    ```

The OTP value must be sent as an HTTP request header (`otp`); query parameters and form fields are not accepted.

## 3. Catalog Selection (`ott` Header)

Catalog switching is stateless and controlled per request via the `ott` HTTP header:

| Value | Catalog | Content ID Format |
|-------|---------|-------------------|
| `nf` | Netflix | Numeric |
| `pv` | Prime | 26-character alphanumeric (e.g., `0OML6W0QFI45I4D5HK2UTCGGFQ`) |
| `hs` | Hotstar | Numeric |

Rules and behavior:

- The `ott` header must match the catalog of the requested content ID. A mismatch causes resolution errors (for example, requesting a `pv` ID with `ott: nf` constructs an invalid `hls/nf/...` path in `player.php` and returns `"Video ID Missing."`).
- Passing `ott` as a query parameter (e.g., `main.php?ott=hs`) is ignored; it must be passed as an HTTP header.
- `ott.php` returns the list of available catalogs and their UI assets (logos, backgrounds). There is no server-side "switch catalog" endpoint.

## 4. Browse and Metadata Endpoints

Base URL: `https://tv.imgcdn.kim/newtv/`
All endpoints use `GET`, return JSON, and require `x-requested-with` (plus `ott` for catalog-scoped routes).

| Route | Purpose | Key Response Fields |
|-------|---------|---------------------|
| `navbar.php` | Navigation configuration | logos, `ott` mode |
| `main.php` | Home catalog feed | `slider`, `post[]` (rows of `ids`), `recentplay`, `watchlist`, `usertoken`, `imgcdn_h`, `imgcdn_v` |
| `ott.php` | Available catalog list | `ott[]` (`nf`, `pv`, `hs`), each with logo and background URLs |
| `post.php?id=<ID>` | Title details | `title`, `year`, `ua`, `runtime`, `hdsd`, `type`, `season[]`, `episodes[]`, `nextPageShow`, `nextPage`, `nextPageSeason`, poster templates, `usertoken` |
| `search.php?s=<query>` | Catalog search | `searchResult[]` of `{id, t}`, or `"No Result Found!"` |
| `recentplay.php` | Resume list | `{key: "pv_recentplay", value: "<csv of ids>"}` |
| `episodes.php?id=<seasonID>&page=<n>` | Paginated season episodes (10 per page) | `episodes[]`, `nextPageShow`, `nextPage` |
| `otp.php` | OTP challenge & token issuance | `pub_msg_img.img`, `status`, `usertoken` |

Note: `episodes.php` requires the season ID in `id=` (`?s=<season>&series=<id>` is not supported).

### Title Types and Series Pagination

- **Series:** `post.php` returns `type: "t"`, `season[]` (`{s: "Season 1 (7 EP)", id, selected}`), the first page of `episodes[]` for the selected (latest) season (`selected: true`), and pagination fields `nextPageShow` (`1` indicates more pages), `nextPage`, and `nextPageSeason`.
- **Movies:** `post.php` returns `type: "m"` with `episodes: [null]` (`nf`) or omits the `season` key (`pv`).
- **Unknown IDs:** Returns `status: "ok"` with `title` and `type` set to `null`.

Each episode object has the shape `{id, t, ep, ep_desc, info[]}`. The `info` array format varies by catalog, with runtime always as the last entry:

- `nf`: `["E1", "S1", "38m"]`
- `pv`: `["Jun 23, 2026", "U/A 16 ", "38m"]`
- `hs`: `["E1:S1", "3 Jul 2026", "36m"]` (`hs` omits `ep_desc`)

### Image URL Templates

Responses include URL templates containing `------------------` as the ID placeholder. Because paths differ per catalog, substitute content IDs into the returned templates rather than hardcoding URLs:

- `main.php`: `imgcdn_h` (wide cards, row layout `"h"`), `imgcdn_v` (tall cards, row layout `"v"`, such as Top 10 rows).
- `post.php`: `main_poster` (backdrop), `ep_poster` (episode stills), `morelike_poster` (related titles).

Example resolved paths on `https://imgcdn.kim`:

- `nf`: `/poster/341/<ID>.jpg` (wide, 341×192), `/poster/v/<ID>.jpg` (tall, 284×398), `/epimg/150/<ID>.jpg` (episode still)
- `pv`: `/pv/341/<ID>.jpg` (wide), `/pv/c/<ID>.jpg` (backdrop, ~1.7 MB), `/pvepimg/341/<ID>.jpg` (episode still)
- `hs`: `/hs/v/166/<ID>.jpg` (166×224, used for both layouts), `/hsepimg/<ID>.jpg` (episode still)

Image endpoints do not require a `Referer` header.

## 5. Playback and HLS Streaming

### Playback Resolution Flow

1. **Resolve stream metadata:**
   `GET https://tv.imgcdn.kim/newtv/player.php?id=<ID>` (with `x-requested-with`, `ott`, and `usertoken` headers)
   Response:
   ```json
   {
     "status": "ok",
     "video_link": "https://tv.imgcdn.kim/newtv/hls/<ott>/<ID>.m3u8?in=<streamtoken>",
     "referer": "https://net52.cc",
     "title": "...",
     "ep": "...",
     "ep_title": "..."
   }
   ```
   `video_link` is the tokenized HLS master playlist URL.

2. **Fetch HLS master playlist:**
   `GET /newtv/hls/<ott>/<ID>.m3u8?in=<streamtoken>` with `Referer: https://net52.cc`.
   Returns a standard multi-variant `.m3u8` master playlist containing video variants, audio renditions, and subtitle tracks. This is the only request that consumes the initial stream token.

3. **Fetch media segments and subtitles:**
   - Video segments: `https://<cdn-host>/files/<ID>/1080p/*`
   - Audio segments: `https://<cdn-host>/files/<ID>/a/<n>/*`
   - Subtitles: `https://pv.subscdn.top/subs/<ID>/<lang>.m3u8` and associated `.vtt` files.
   - **Segment format and headers:** Media segments are MPEG-TS streams (sync byte `0x47`), served under non-standard file extensions (`.js`, `.woff2`, `.jpg`) with matching `Content-Type` headers (e.g., `font/woff2`, `image/jpeg`). Playlists use standard `.m3u8`. HLS clients should identify segment containers via payload sniffing rather than file extension or `Content-Type`.
   - **Duration metadata:** The sum of `#EXTINF` durations in media playlists can understate actual media length by approximately one minute. Players should treat the declared duration as end-of-stream or handle over-run gracefully to avoid playback timeouts.

### Token Propagation and Constraints

Signed URLs are generated server-side and injected directly into playlists; clients do not compute signatures. Fetching the tokenized master playlist (`?in=<token>::t`) causes the server to rewrite all child variant, audio, and segment URLs with a signed token:

```text
https://<cdn-host>/files/<ID>/1080p/1080p.m3u8?in=<CLIENT_IP>::<hash>::<unixtime>::ni
```

- **IP-bound:** The signed token embeds the public IP address of the client that fetched the master playlist. Requests without a valid token or from a mismatched IP receive `?in=unknown::ni` and are rejected by the CDN. The master playlist and all media segments must be fetched from the same public IP.
- **Time-limited:** Tokens contain a Unix timestamp and expire after a bounded duration. A fresh `player.php` resolution is required per playback session, and long streams may require re-resolution if signed URLs expire mid-playback.

### Multi-Variant Track Structure

Master playlists follow standard HLS multi-variant formatting. All variant, audio, and subtitle URLs are pre-tokenized inside the loaded master playlist, so switching tracks during playback requires no re-authentication.

Typical track declarations include:

- **Video quality:** Multiple resolution/bitrate variants (e.g., `1920x816` @ ~1 Mbps `"1080p"` and `1280x544` @ ~600 kbps `"720p"` default).
- **Audio:** `TYPE=AUDIO` rendition group (e.g., `aac`) with multiple language tracks.
- **Subtitles:** WebVTT tracks hosted on `subscdn.top` across multiple languages.
