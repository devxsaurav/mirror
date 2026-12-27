//! Transfer engine shared by the regular catalog and anime: a parallel HLS downloader and a
//! chunked MP4 downloader. Callers resolve streams; the engine only moves bytes.

use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex as StdMutex};
use std::time::{Duration, Instant};

use aes::cipher::{block_padding::Pkcs7, BlockDecryptMut, KeyIvInit};
use futures_util::stream::{self, StreamExt};
use reqwest::header::{CONTENT_ENCODING, CONTENT_RANGE, CONTENT_TYPE, RANGE, RETRY_AFTER};
use reqwest::StatusCode;
use serde::{Deserialize, Serialize};
use tokio::io::{AsyncSeekExt, AsyncWriteExt};
use tokio::sync::{Mutex, RwLock};

use crate::db::DownloadRecord;
use crate::hls::{HlsMediaTrack, HlsSegmentKey, ParsedMediaPlaylist};
use crate::proxy::apply_session_headers;

use super::limits::{RangePacer, SlotGuard, CONNECTIONS_PER_DOWNLOAD};
use super::remux::{
    BoxFuture, ControlSignal, LocalMediaPlaylistMeta, RemuxAudioTrack, RemuxMediaMeta,
    RemuxOutcome, RemuxRequest, RemuxSubtitleTrack,
};
use super::{
    anime::media_headers, encode_request_url, fetch_and_merge_subtitle_track_with_headers,
    fetch_playlist_text_with_headers, hls_output_dir_for, make_track_slug,
    merge_refreshed_segment_urls_with_maps, staging_dir_for, wait_for_stop, DownloadManager,
    DownloadOutcome, ExpectedAudioTrack, FetchErr,
};

const MAX_ATTEMPTS: u32 = 6;
/// 4xx answers other than auth and throttling rarely change, so give up on them sooner.
const MAX_CLIENT_ERROR_ATTEMPTS: u32 = 3;
const MAX_THROTTLED_ATTEMPTS: u32 = 10;
const MAX_CONSECUTIVE_REFRESH_FAILURES: usize = 2;
const PLAYLIST_ATTEMPTS: u32 = 3;
const PLAYLIST_CONCURRENCY: usize = 6;
const TICK: Duration = Duration::from_millis(500);
const FINGERPRINT_FILE: &str = ".mirror-stream";
/// Share of the progress bar covered by the transfer; the rest is packaging.
const TRANSFER_SHARE: f64 = 96.0;
/// Typical AAC rendition, used until real segments have been measured.
const AUDIO_BYTES_PER_SEC: f64 = 17_600.0;

fn retry_delay(attempt: u32) -> Duration {
    let base = if cfg!(test) { 2 } else { 400 };
    // Spread workers out so they don't all retry at the same moment.
    let jitter = u64::from(uuid::Uuid::new_v4().as_bytes()[0]) * base / 512;
    Duration::from_millis((base << attempt.saturating_sub(1).min(4)) + jitter)
}

fn host_of(url: &str) -> String {
    url::Url::parse(url)
        .ok()
        .and_then(|u| u.host_str().map(str::to_string))
        .unwrap_or_default()
}

#[derive(Debug, Clone, PartialEq)]
pub(super) struct Seg {
    pub dur: f64,
    pub url: String,
    pub key: Option<HlsSegmentKey>,
}

impl From<(f64, String)> for Seg {
    fn from((dur, url): (f64, String)) -> Self {
        Self {
            dur,
            url,
            key: None,
        }
    }
}

#[derive(Debug, Clone)]
pub(super) struct ResolvedAudioPlan {
    pub track: HlsMediaTrack,
    pub init_map: Option<Seg>,
    pub media_sequence: u64,
    pub segs: Vec<Seg>,
}

/// Everything needed to fetch one title, independent of where it was resolved.
#[derive(Default)]
pub(super) struct HlsPlan {
    pub video_init: Option<Seg>,
    pub video_media_sequence: u64,
    pub video_segs: Vec<Seg>,
    pub video_height: u32,
    pub audio_tracks: Vec<ResolvedAudioPlan>,
    /// Languages the source lists but whose playlists could not be loaded.
    pub missing_audio: Vec<String>,
    pub subtitle_tracks: Vec<HlsMediaTrack>,
    pub referer: String,
    pub headers: HashMap<String, String>,
    /// URL whose origin may receive credential headers.
    pub origin: String,
}

pub(super) enum RefreshErr {
    Expired,
    Failed(String),
}

pub(super) type Refresh =
    Arc<dyn Fn() -> BoxFuture<'static, Result<HlsPlan, RefreshErr>> + Send + Sync>;

pub(super) enum EngineEnd {
    Done(DownloadOutcome),
    /// The source rejected the links and refreshing them did not help.
    Expired(u16),
    Failed(String),
}

pub(super) struct HlsOptions {
    pub refresh: Refresh,
    pub max_refreshes: usize,
    /// Require refreshed segments to line up exactly (sources that may swap encodes).
    pub strict: bool,
}

/// Why a playlist can't be saved segment by segment, if it can't.
pub(super) fn is_unsupported(p: &ParsedMediaPlaylist, supports_fmp4: bool) -> bool {
    p.has_unsupported_key || p.has_byterange || (p.init_map_url.is_some() && !supports_fmp4)
}

pub(super) fn split_playlist(p: ParsedMediaPlaylist) -> (Option<Seg>, u64, Vec<Seg>) {
    let init = p.init_map_url.map(|url| Seg {
        dur: 0.0,
        url,
        key: p.init_map_key,
    });
    let segs = p
        .segments
        .into_iter()
        .map(|s| Seg {
            dur: s.duration_sec,
            url: s.url,
            key: s.key,
        })
        .collect();
    (init, p.media_sequence, segs)
}

/// Keeps the languages the user asked for. Falls back to the default track when an episode has
/// none of them, so a download is never silent.
pub(super) fn select_audio(tracks: Vec<HlsMediaTrack>, langs: &[String]) -> Vec<HlsMediaTrack> {
    if langs.is_empty() || tracks.is_empty() {
        return tracks;
    }
    let wanted = |t: &HlsMediaTrack| {
        langs.iter().any(|l| {
            t.name.trim().eq_ignore_ascii_case(l.trim())
                || crate::tracks::matches_language(Some(&t.lang), Some(&t.name), l)
        })
    };
    let mut kept: Vec<HlsMediaTrack> = tracks.iter().filter(|t| wanted(t)).cloned().collect();
    if kept.is_empty() {
        kept.extend(
            tracks
                .iter()
                .find(|t| t.is_default)
                .or(tracks.first())
                .cloned(),
        );
    }
    if !kept.iter().any(|t| t.is_default) {
        kept[0].is_default = true;
    }
    kept
}

pub(super) enum AudioLoad {
    Loaded {
        tracks: Vec<ResolvedAudioPlan>,
        missing: Vec<String>,
        last_error: Option<String>,
    },
    Expired(u16),
    Unsupported,
}

/// Loads every audio playlist in parallel, retrying transient failures.
pub(super) async fn load_audio_playlists(
    http: &reqwest::Client,
    tracks: Vec<HlsMediaTrack>,
    referer: &str,
    origin: &str,
    headers: &HashMap<String, String>,
    supports_fmp4: bool,
) -> AudioLoad {
    let results: Vec<_> = stream::iter(tracks)
        .map(|track| async move {
            let hdrs = media_headers(origin, &track.url, headers);
            let mut attempt = 1;
            loop {
                match fetch_playlist_text_with_headers(http, &track.url, referer, &hdrs).await {
                    Err(FetchErr::Other(_)) if attempt < PLAYLIST_ATTEMPTS => {
                        tokio::time::sleep(retry_delay(attempt)).await;
                        attempt += 1;
                    }
                    res => return (track, res),
                }
            }
        })
        .buffered(PLAYLIST_CONCURRENCY)
        .collect()
        .await;

    let mut loaded = Vec::with_capacity(results.len());
    let mut missing = Vec::new();
    let mut last_error = None;
    for (track, res) in results {
        let label = if track.name.is_empty() {
            track.lang.clone()
        } else {
            track.name.clone()
        };
        match res {
            Ok((text, final_url)) => {
                let parsed = crate::hls::parse_hls_media_playlist(&text, &final_url);
                if is_unsupported(&parsed, supports_fmp4) {
                    return AudioLoad::Unsupported;
                }
                let (init_map, media_sequence, segs) = split_playlist(parsed);
                if segs.is_empty() {
                    last_error = Some("No audio segments found in stream".to_string());
                    missing.push(label);
                    continue;
                }
                loaded.push(ResolvedAudioPlan {
                    track,
                    init_map,
                    media_sequence,
                    segs,
                });
            }
            Err(FetchErr::TokenExpired(code)) => return AudioLoad::Expired(code),
            Err(FetchErr::Other(e)) => {
                tracing::warn!("Audio playlist '{label}' failed: {e}");
                last_error = Some(format!("Audio playlist fetch failed: {e}"));
                missing.push(label);
            }
        }
    }
    if !loaded.is_empty() && !loaded.iter().any(|a| a.track.is_default) {
        loaded[0].track.is_default = true;
    }
    AudioLoad::Loaded {
        tracks: loaded,
        missing,
        last_error,
    }
}

// ---------------------------------------------------------------------------
// Progress
// ---------------------------------------------------------------------------

struct TrackProgress {
    total: usize,
    done: AtomicUsize,
    bytes: AtomicU64,
    /// Used until the first segment has been measured.
    default_seg_bytes: f64,
    dropped: std::sync::atomic::AtomicBool,
}

struct Progress {
    tracks: Vec<TrackProgress>,
    extra_bytes: AtomicU64,
    in_flight: AtomicU64,
    received: AtomicU64,
}

impl Progress {
    fn stored(&self) -> u64 {
        self.extra_bytes.load(Ordering::Relaxed)
            + self
                .tracks
                .iter()
                .map(|t| t.bytes.load(Ordering::Relaxed))
                .sum::<u64>()
    }

    fn estimate(&self) -> u64 {
        let mut total = self.extra_bytes.load(Ordering::Relaxed) as f64;
        for t in &self.tracks {
            let bytes = t.bytes.load(Ordering::Relaxed) as f64;
            total += bytes;
            if t.dropped.load(Ordering::Relaxed) {
                continue;
            }
            let done = t.done.load(Ordering::Relaxed);
            let avg = if done > 0 {
                bytes / done as f64
            } else {
                t.default_seg_bytes
            };
            total += avg * t.total.saturating_sub(done) as f64;
        }
        total as u64
    }
}

/// Smooths speed and publishes progress; it never lets the bar move backwards.
struct Reporter {
    last_at: Instant,
    last_received: u64,
    speed: f64,
    last_saved: Instant,
}

impl Reporter {
    fn new() -> Self {
        Self {
            last_at: Instant::now(),
            last_received: 0,
            speed: 0.0,
            last_saved: Instant::now(),
        }
    }

    fn report(
        &mut self,
        mgr: &DownloadManager,
        rec: &mut DownloadRecord,
        received: u64,
        written: u64,
        total: u64,
    ) {
        let dt = self.last_at.elapsed().as_secs_f64();
        if dt > 0.05 {
            let now = received.saturating_sub(self.last_received) as f64 / dt;
            self.speed = if self.speed == 0.0 {
                now
            } else {
                self.speed * 0.7 + now * 0.3
            };
            self.last_at = Instant::now();
            self.last_received = received;
        }
        let total = total.max(written).max(1);
        let pct = (written as f64 / total as f64 * TRANSFER_SHARE).clamp(0.0, TRANSFER_SHARE);
        rec.progress = rec.progress.max(pct);
        rec.bytes_written = written;
        rec.bytes_total = total;
        rec.speed_bps = self.speed as u64;
        rec.updated_at = chrono::Utc::now().timestamp();
        if self.last_saved.elapsed() >= Duration::from_secs(1) {
            self.last_saved = Instant::now();
            if !mgr
                .db
                .update_download_progress(&rec.id, rec.progress, rec.bytes_written)
                .unwrap_or(false)
            {
                return;
            }
        }
        mgr.emit_updated(rec);
    }
}

fn clear_live(rec: &mut DownloadRecord) {
    rec.speed_bps = 0;
    rec.bytes_total = 0;
}

// ---------------------------------------------------------------------------
// HLS
// ---------------------------------------------------------------------------

struct SegJob {
    idx: usize,
    /// 0 is video, `n + 1` is audio track `n`.
    track: usize,
    /// Position inside its track (0..1), used to interleave tracks.
    order: f64,
    is_init: bool,
    name: String,
    dest: PathBuf,
}

enum SegErr {
    Auth(u16),
    Throttled(Option<Duration>),
    Client(String),
    Transient(String),
    /// Nothing the network can fix (disk full, permission denied).
    Disk(String),
}

struct Shared {
    mgr: Arc<DownloadManager>,
    urls: RwLock<Vec<Seg>>,
    referer: RwLock<String>,
    headers: RwLock<(String, HashMap<String, String>)>,
    keys: Mutex<HashMap<String, [u8; 16]>>,
    epoch: AtomicUsize,
    refresh_lock: Mutex<(usize, usize)>,
    progress: Progress,
    failed_audio: StdMutex<HashSet<usize>>,
    end: StdMutex<Option<EngineEnd>>,
    expected_audio: Vec<ExpectedAudioTrack>,
    durations: Vec<f64>,
    video_has_init: bool,
    opts: HlsOptions,
}

impl Shared {
    fn fail(&self, end: EngineEnd) {
        let mut g = self.end.lock().unwrap_or_else(|e| e.into_inner());
        if g.is_none() {
            *g = Some(end);
        }
    }

    fn ended(&self) -> bool {
        self.end.lock().unwrap_or_else(|e| e.into_inner()).is_some()
    }

    fn drop_audio(&self, idx: usize) {
        self.failed_audio
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .insert(idx);
        self.progress.tracks[idx + 1]
            .dropped
            .store(true, Ordering::Relaxed);
    }

    fn audio_dropped(&self, track: usize) -> bool {
        track > 0
            && self.progress.tracks[track]
                .dropped
                .load(Ordering::Relaxed)
    }

    async fn request_parts(&self, url: &str) -> (String, HashMap<String, String>) {
        let referer = self.referer.read().await.clone();
        let h = self.headers.read().await;
        let headers = if h.1.is_empty() {
            HashMap::new()
        } else {
            media_headers(&h.0, url, &h.1)
        };
        (referer, headers)
    }

    async fn key_bytes(&self, uri: &str) -> Result<[u8; 16], SegErr> {
        // Held across the fetch so parallel segments request each key once.
        let mut keys = self.keys.lock().await;
        if let Some(k) = keys.get(uri) {
            return Ok(*k);
        }
        let (referer, headers) = self.request_parts(uri).await;
        let client = self.mgr.client.http_client();
        let resp = send(client.get(encode_request_url(uri)), &referer, &headers).await?;
        let body = resp
            .bytes()
            .await
            .map_err(|e| SegErr::Transient(format!("key read error: {e}")))?;
        let key: [u8; 16] = body
            .as_ref()
            .try_into()
            .map_err(|_| SegErr::Client(format!("unexpected key length {}", body.len())))?;
        keys.insert(uri.to_string(), key);
        Ok(key)
    }

    async fn fetch(&self, seg: &Seg, dest: &Path) -> Result<u64, SegErr> {
        let host = host_of(&seg.url);
        let key = match &seg.key {
            Some(k) => Some((self.key_bytes(&k.uri).await?, k.iv)),
            None => None,
        };
        let (referer, headers) = self.request_parts(&seg.url).await;
        let cache = &self.mgr.client.anime_cache;
        if self.opts.strict && key.is_none() {
            if let Some(hit) = cache.get(&seg.url, &referer, &headers, false) {
                let tmp = dest.with_extension("part");
                tokio::fs::write(&tmp, &hit.body)
                    .await
                    .map_err(|e| disk_err("cache write error", e))?;
                tokio::fs::rename(&tmp, dest)
                    .await
                    .map_err(|e| disk_err("rename error", e))?;
                return Ok(hit.body.len() as u64);
            }
        }
        let _permit = self.mgr.connections.acquire(&host).await;
        let start = Instant::now();
        let counted = InFlight {
            progress: &self.progress,
            bytes: 0,
        };
        let client = self.mgr.client.stream_client();
        let res = async {
            let resp = send(client.get(encode_request_url(&seg.url)), &referer, &headers).await?;
            write_body(resp, dest, key, counted).await
        }
        .await;
        match &res {
            Ok(n) => {
                self.mgr.connections.succeeded(&host);
                if self.opts.strict {
                    let source = self.headers.read().await;
                    cache.observe(&source.0, *n, start.elapsed());
                }
            }
            Err(SegErr::Throttled(after)) => self.mgr.connections.throttled(&host, *after),
            Err(_) => {}
        }
        res
    }

    /// Re-resolves the stream once per expiry, however many workers hit it at the same time.
    async fn refresh(&self, seen_epoch: usize) -> bool {
        let mut counts = self.refresh_lock.lock().await;
        if self.ended() {
            return false;
        }
        if self.epoch.load(Ordering::Acquire) != seen_epoch {
            return true;
        }
        let (total, consecutive) = *counts;
        if total >= self.opts.max_refreshes || consecutive >= MAX_CONSECUTIVE_REFRESH_FAILURES {
            return false;
        }
        *counts = (total + 1, consecutive + 1);
        if self.opts.strict {
            // An unchanged master URL can return a new set of signed variant/segment URLs.
            self.mgr.client.anime_cache.invalidate_playlists();
        }
        let fresh = match (self.opts.refresh)().await {
            Ok(plan) => plan,
            Err(RefreshErr::Expired) => return false,
            Err(RefreshErr::Failed(e)) => {
                self.fail(EngineEnd::Failed(e));
                return false;
            }
        };
        if self.opts.strict && !same_timeline(&self.durations, &fresh.video_segs) {
            self.fail(EngineEnd::Failed("The source switched to a different video".into()));
            return false;
        }
        match merge_refreshed_segment_urls_with_maps(
            fresh.video_init,
            fresh.video_segs,
            fresh.audio_tracks,
            self.video_has_init,
            self.durations.len(),
            &self.expected_audio,
        ) {
            Ok((urls, dropped)) => {
                for idx in dropped {
                    self.drop_audio(idx);
                }
                self.keys.lock().await.clear();
                *self.urls.write().await = urls;
                if !fresh.referer.is_empty() {
                    *self.referer.write().await = fresh.referer;
                }
                *self.headers.write().await = (fresh.origin, fresh.headers);
                self.epoch.fetch_add(1, Ordering::Release);
                true
            }
            Err(e) => {
                self.fail(EngineEnd::Failed(e));
                false
            }
        }
    }

    async fn run_job(&self, job: SegJob) {
        let (mut attempts, mut client_errors, mut throttled, mut auth) = (0u32, 0u32, 0u32, 0u32);
        let last_err = loop {
            if self.ended() || self.audio_dropped(job.track) {
                return;
            }
            let epoch = self.epoch.load(Ordering::Acquire);
            let Some(seg) = self.urls.read().await.get(job.idx).cloned() else {
                return;
            };
            if seg.url.is_empty() {
                if job.track > 0 {
                    self.drop_audio(job.track - 1);
                }
                return;
            }
            match self.fetch(&seg, &job.dest).await {
                Ok(size) => {
                    if epoch != self.epoch.load(Ordering::Acquire) || auth > 0 {
                        self.refresh_lock.lock().await.1 = 0;
                    }
                    let t = &self.progress.tracks[job.track];
                    t.bytes.fetch_add(size, Ordering::Relaxed);
                    if !job.is_init {
                        t.done.fetch_add(1, Ordering::Relaxed);
                    }
                    return;
                }
                Err(SegErr::Disk(e)) => {
                    self.fail(EngineEnd::Done(DownloadOutcome::Failed(e)));
                    return;
                }
                Err(SegErr::Auth(code)) => {
                    auth += 1;
                    // Fresh links work for the others but not for this language.
                    if job.track > 0 && auth > 2 {
                        break format!("HTTP {code}");
                    }
                    if !self.refresh(epoch).await {
                        self.fail(EngineEnd::Expired(code));
                        return;
                    }
                }
                Err(SegErr::Throttled(_)) => {
                    throttled += 1;
                    if throttled >= MAX_THROTTLED_ATTEMPTS {
                        break "the source is limiting downloads; try again later".to_string();
                    }
                }
                Err(SegErr::Client(e)) => {
                    client_errors += 1;
                    if client_errors >= MAX_CLIENT_ERROR_ATTEMPTS {
                        break e;
                    }
                    tokio::time::sleep(retry_delay(client_errors)).await;
                }
                Err(SegErr::Transient(e)) => {
                    attempts += 1;
                    if attempts >= MAX_ATTEMPTS {
                        break e;
                    }
                    tokio::time::sleep(retry_delay(attempts)).await;
                }
            }
        };
        if job.track == 0 {
            self.fail(EngineEnd::Failed(last_err));
        } else {
            tracing::warn!("Dropping audio track after '{}': {last_err}", job.name);
            self.drop_audio(job.track - 1);
        }
    }
}

/// Bytes received for a segment that isn't finished; withdrawn when the request ends.
struct InFlight<'a> {
    progress: &'a Progress,
    bytes: u64,
}

impl InFlight<'_> {
    fn add(&mut self, n: u64) {
        self.bytes += n;
        self.progress.in_flight.fetch_add(n, Ordering::Relaxed);
        self.progress.received.fetch_add(n, Ordering::Relaxed);
    }
}

impl Drop for InFlight<'_> {
    fn drop(&mut self) {
        self.progress
            .in_flight
            .fetch_sub(self.bytes, Ordering::Relaxed);
    }
}

async fn send(
    req: reqwest::RequestBuilder,
    referer: &str,
    headers: &HashMap<String, String>,
) -> Result<reqwest::Response, SegErr> {
    let resp = apply_session_headers(req, referer, headers)
        .send()
        .await
        .map_err(|e| SegErr::Transient(format!("http error: {}", e.without_url())))?;
    let status = resp.status();
    match status.as_u16() {
        _ if status.is_success() => {}
        401 | 403 | 410 => return Err(SegErr::Auth(status.as_u16())),
        429 | 503 => {
            let after = resp
                .headers()
                .get(RETRY_AFTER)
                .and_then(|v| v.to_str().ok())
                .and_then(|v| v.trim().parse().ok())
                .map(Duration::from_secs);
            // A bare 503 is usually one unhappy edge node, not a request to slow down.
            if status.as_u16() == 503 && after.is_none() {
                return Err(SegErr::Transient(format!("HTTP {status}")));
            }
            return Err(SegErr::Throttled(after));
        }
        _ if status.is_client_error() => return Err(SegErr::Client(format!("HTTP {status}"))),
        _ => return Err(SegErr::Transient(format!("HTTP {status}"))),
    }
    let html = resp
        .headers()
        .get(CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .is_some_and(|ct| ct.trim_start().to_ascii_lowercase().starts_with("text/html"));
    if html {
        return Err(SegErr::Client("the source returned a web page".into()));
    }
    Ok(resp)
}

fn disk_err(what: &str, e: std::io::Error) -> SegErr {
    SegErr::Disk(if e.kind() == std::io::ErrorKind::StorageFull {
        "Not enough storage space to finish this download".into()
    } else {
        format!("{what}: {e}")
    })
}

async fn write_body(
    resp: reqwest::Response,
    dest: &Path,
    key: Option<([u8; 16], [u8; 16])>,
    mut counted: InFlight<'_>,
) -> Result<u64, SegErr> {
    let tmp = dest.with_extension("part");
    let mut body = resp.bytes_stream();
    let read_err = |e: reqwest::Error| SegErr::Transient(format!("read error: {}", e.without_url()));
    let size = if let Some((key, iv)) = key {
        // Keep the last CBC block for padding validation. Only a validated file is renamed.
        let mut cipher = cbc::Decryptor::<aes::Aes128>::new(&key.into(), &iv.into());
        const BUFFER: usize = 64 * 1024;
        let mut buf = Vec::with_capacity(BUFFER + 16);
        let mut file = tokio::fs::File::create(&tmp)
            .await
            .map_err(|e| disk_err("disk write error", e))?;
        let mut size = 0u64;
        while let Some(chunk) = body.next().await {
            let chunk = chunk.map_err(read_err)?;
            counted.add(chunk.len() as u64);
            let mut input = chunk.as_ref();
            while !input.is_empty() {
                let n = (BUFFER + 16 - buf.len()).min(input.len());
                buf.extend_from_slice(&input[..n]);
                input = &input[n..];
                if buf.len() == BUFFER + 16 {
                    for block in buf[..BUFFER].chunks_exact_mut(16) {
                        cipher.decrypt_block_mut(block.into());
                    }
                    file.write_all(&buf[..BUFFER])
                        .await
                        .map_err(|e| disk_err("disk write error", e))?;
                    size += BUFFER as u64;
                    buf.copy_within(BUFFER.., 0);
                    buf.truncate(16);
                }
            }
        }
        let plain = match cipher.decrypt_padded_mut::<Pkcs7>(&mut buf) {
            Ok(data) => data,
            Err(_) => {
                drop(file);
                let _ = tokio::fs::remove_file(&tmp).await;
                return Err(SegErr::Client("could not decrypt a segment".into()));
            }
        };
        file.write_all(plain)
            .await
            .map_err(|e| disk_err("disk write error", e))?;
        file.flush()
            .await
            .map_err(|e| disk_err("disk write error", e))?;
        size + plain.len() as u64
    } else {
        let mut file = tokio::fs::File::create(&tmp)
            .await
            .map_err(|e| disk_err("disk write error", e))?;
        let mut size = 0u64;
        while let Some(chunk) = body.next().await {
            let chunk = chunk.map_err(read_err)?;
            counted.add(chunk.len() as u64);
            size += chunk.len() as u64;
            file.write_all(&chunk)
                .await
                .map_err(|e| disk_err("disk write error", e))?;
        }
        file.flush()
            .await
            .map_err(|e| disk_err("disk write error", e))?;
        size
    };
    if size == 0 {
        return Err(SegErr::Transient("empty segment response".into()));
    }
    tokio::fs::rename(&tmp, dest)
        .await
        .map_err(|e| disk_err("rename error", e))?;
    Ok(size)
}

fn same_timeline(expected: &[f64], fresh: &[Seg]) -> bool {
    expected.len() == fresh.len()
        && expected
            .iter()
            .zip(fresh)
            .all(|(a, b)| (a - b.dur).abs() < 0.05)
}

fn fingerprint(plan: &HlsPlan) -> String {
    use sha2::{Digest, Sha256};
    let mut h = Sha256::new();
    h.update(plan.video_height.to_le_bytes());
    for s in &plan.video_segs {
        h.update(((s.dur * 1000.0).round() as u64).to_le_bytes());
    }
    hex::encode(h.finalize())
}

/// Clears leftovers of a different encode so two videos are never stitched together.
async fn prepare_stage(stage: &Path, out: Option<&Path>, print: &str) -> std::io::Result<()> {
    tokio::fs::create_dir_all(stage).await?;
    let marker = stage.join(FINGERPRINT_FILE);
    if let Ok(old) = tokio::fs::read_to_string(&marker).await {
        if old != print {
            super::remove_media_segments(stage).await?;
            if let Some(out) = out {
                super::remove_media_segments(out).await?;
            }
        }
    }
    tokio::fs::write(marker, print).await
}

fn video_bytes_per_sec(height: u32) -> f64 {
    match height {
        0 => 300_000.0,
        h if h >= 2160 => 1_600_000.0,
        h if h >= 1080 => 440_000.0,
        h if h >= 720 => 220_000.0,
        _ => 110_000.0,
    }
}

async fn existing_len(stage: &Path, out: Option<&Path>, name: &str) -> Option<u64> {
    for dir in std::iter::once(stage).chain(out) {
        if let Ok(m) = tokio::fs::metadata(dir.join(name)).await {
            if m.is_file() && m.len() > 0 {
                return Some(m.len());
            }
        }
    }
    None
}

async fn fetch_subtitles(
    shared: Arc<Shared>,
    tracks: Vec<HlsMediaTrack>,
    stage: PathBuf,
    out: Option<PathBuf>,
) -> Vec<RemuxSubtitleTrack> {
    let mut used = HashSet::new();
    let planned: Vec<_> = tracks
        .into_iter()
        .map(|t| (make_track_slug(&t.lang, &t.name, &mut used), t))
        .collect();
    let (shared, stage, out) = (&shared, &stage, out.as_deref());
    stream::iter(planned)
        .map(|(slug, t)| async move {
            let id = format!("sub_{slug}");
            let filename = format!("{id}.vtt");
            let len = match existing_len(stage, out, &filename).await {
                Some(len) => len,
                None => {
                    let (referer, headers) = shared.request_parts(&t.url).await;
                    let http = shared.mgr.client.http_client();
                    let mut attempt = 1;
                    let vtt = loop {
                        match fetch_and_merge_subtitle_track_with_headers(
                            http, &t, &referer, &headers,
                        )
                        .await
                        {
                            Ok(vtt) => break vtt,
                            Err(_) if attempt < 2 => {
                                tokio::time::sleep(retry_delay(attempt)).await;
                                attempt += 1;
                            }
                            Err(e) => {
                                tracing::warn!("Skipping subtitle '{}' ({}): {e}", t.name, t.lang);
                                return None;
                            }
                        }
                    };
                    let dest = stage.join(&filename);
                    let tmp = dest.with_extension("part");
                    if tokio::fs::write(&tmp, vtt.as_bytes()).await.is_err()
                        || tokio::fs::rename(&tmp, &dest).await.is_err()
                    {
                        let _ = tokio::fs::remove_file(&tmp).await;
                        return None;
                    }
                    vtt.len() as u64
                }
            };
            shared
                .progress
                .extra_bytes
                .fetch_add(len, Ordering::Relaxed);
            Some(RemuxSubtitleTrack {
                id,
                lang: t.lang,
                name: t.name,
                is_default: t.is_default,
                forced: t.forced,
                filename,
            })
        })
        .buffered(4)
        .filter_map(|t| async move { t })
        .collect()
        .await
}

pub(super) async fn download_hls(
    mgr: &Arc<DownloadManager>,
    plan: HlsPlan,
    opts: HlsOptions,
    rec: &mut DownloadRecord,
    slot: &mut Option<SlotGuard>,
    ctrl_rx: &mut tokio::sync::watch::Receiver<ControlSignal>,
) -> EngineEnd {
    let stage_dir = staging_dir_for(&rec.file_path, &rec.id);
    let out_dir = mgr
        .remuxer
        .output_is_hls_folder()
        .then(|| hls_output_dir_for(&rec.file_path));
    if let Err(e) = prepare_stage(&stage_dir, out_dir.as_deref(), &fingerprint(&plan)).await {
        return EngineEnd::Done(DownloadOutcome::Failed(format!(
            "failed to create staging folder: {e}"
        )));
    }

    let mut urls = Vec::new();
    let mut jobs: Vec<SegJob> = Vec::new();
    let mut tracks = Vec::with_capacity(plan.audio_tracks.len() + 1);
    let mut add_track = |track: usize,
                         prefix: &str,
                         init: Option<Seg>,
                         segs: Vec<Seg>,
                         bytes_per_sec: f64|
     -> (Option<String>, Vec<(f64, String)>) {
        let count = segs.len();
        let secs: f64 = segs.iter().map(|s| s.dur).sum();
        tracks.push(TrackProgress {
            total: count,
            done: AtomicUsize::new(0),
            bytes: AtomicU64::new(0),
            default_seg_bytes: secs / count.max(1) as f64 * bytes_per_sec,
            dropped: Default::default(),
        });
        let ext = if init.is_some() { "m4s" } else { "ts" };
        let mut push = |seg: Seg, name: String, order: f64, is_init: bool| {
            jobs.push(SegJob {
                idx: urls.len(),
                track,
                order,
                is_init,
                dest: stage_dir.join(&name),
                name,
            });
            urls.push(seg);
        };
        let init_name = init.map(|seg| {
            let name = format!("{prefix}_init.mp4");
            push(seg, name.clone(), -1.0, true);
            name
        });
        let files = segs
            .into_iter()
            .enumerate()
            .map(|(i, seg)| {
                let name = format!("{prefix}_{i:05}.{ext}");
                let dur = seg.dur;
                push(seg, name.clone(), i as f64 / count as f64, false);
                (dur, name)
            })
            .collect();
        (init_name, files)
    };

    let durations: Vec<f64> = plan.video_segs.iter().map(|s| s.dur).collect();
    let video_has_init = plan.video_init.is_some();
    let (video_init_name, video_files) = add_track(
        0,
        "v",
        plan.video_init,
        plan.video_segs,
        video_bytes_per_sec(plan.video_height),
    );
    let had_audio = !plan.audio_tracks.is_empty();
    let mut used_slugs = HashSet::new();
    let mut expected_audio = Vec::new();
    let mut audio: Vec<(RemuxAudioTrack, LocalMediaPlaylistMeta)> = Vec::new();
    for (i, a) in plan.audio_tracks.into_iter().enumerate() {
        let slug = make_track_slug(&a.track.lang, &a.track.name, &mut used_slugs);
        expected_audio.push(ExpectedAudioTrack {
            lang: a.track.lang.clone(),
            name: a.track.name.clone(),
            seg_count: a.segs.len(),
            has_init_map: a.init_map.is_some(),
        });
        let (init_map_name, segments) = add_track(
            i + 1,
            &format!("a_{slug}"),
            a.init_map,
            a.segs,
            AUDIO_BYTES_PER_SEC,
        );
        audio.push((
            RemuxAudioTrack {
                id: format!("audio_{slug}"),
                lang: a.track.lang,
                name: a.track.name,
                is_default: a.track.is_default,
                segments,
            },
            LocalMediaPlaylistMeta {
                init_map_name,
                media_sequence: a.media_sequence,
            },
        ));
    }

    let mut pending = Vec::with_capacity(jobs.len());
    for job in jobs {
        match existing_len(&stage_dir, out_dir.as_deref(), &job.name).await {
            Some(len) => {
                let t = &tracks[job.track];
                t.bytes.fetch_add(len, Ordering::Relaxed);
                if !job.is_init {
                    t.done.fetch_add(1, Ordering::Relaxed);
                }
            }
            None => pending.push(job),
        }
    }
    // Advance all tracks together so the size estimate settles early.
    pending.sort_by(|a, b| a.order.total_cmp(&b.order).then(a.track.cmp(&b.track)));

    rec.details.height = plan.video_height;
    let shared = Arc::new(Shared {
        mgr: Arc::clone(mgr),
        urls: RwLock::new(urls),
        referer: RwLock::new(plan.referer),
        headers: RwLock::new((plan.origin, plan.headers)),
        keys: Mutex::new(HashMap::new()),
        epoch: AtomicUsize::new(0),
        refresh_lock: Mutex::new((0, 0)),
        progress: Progress {
            tracks,
            extra_bytes: AtomicU64::new(0),
            in_flight: AtomicU64::new(0),
            received: AtomicU64::new(0),
        },
        failed_audio: StdMutex::new(HashSet::new()),
        end: StdMutex::new(None),
        expected_audio,
        durations,
        video_has_init,
        opts,
    });

    let mut subtitles = None;
    {
        let mut work = stream::iter(pending)
            .map(|job| shared.run_job(job))
            .buffer_unordered(CONNECTIONS_PER_DOWNLOAD);
        let mut subs = Box::pin(fetch_subtitles(
            Arc::clone(&shared),
            plan.subtitle_tracks,
            stage_dir.clone(),
            out_dir,
        ));
        let mut tick = tokio::time::interval(TICK);
        tick.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
        let mut reporter = Reporter::new();
        // A resumed or re-measured download may legitimately start below its old percentage.
        rec.progress = 0.0;
        let mut transferring = true;
        while transferring || subtitles.is_none() {
            tokio::select! {
                biased;
                _ = wait_for_stop(ctrl_rx) => break,
                item = work.next(), if transferring => transferring = item.is_some(),
                done = &mut subs, if subtitles.is_none() => subtitles = Some(done),
                _ = tick.tick() => {
                    let p = &shared.progress;
                    let written = p.stored() + p.in_flight.load(Ordering::Relaxed);
                    let received = p.received.load(Ordering::Relaxed);
                    reporter.report(mgr, rec, received, written, p.estimate());
                }
            }
            if shared.ended() {
                break;
            }
        }
    }

    rec.bytes_written = shared.progress.stored();
    clear_live(rec);
    if let Some(outcome) = stopped(ctrl_rx) {
        return EngineEnd::Done(outcome);
    }
    if let Some(end) = shared
        .end
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .take()
    {
        return end;
    }

    let failed = shared
        .failed_audio
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .clone();
    let mut missing = plan.missing_audio;
    let (mut audio_tracks, mut audio_metas) = (Vec::new(), Vec::new());
    for (i, (track, meta)) in audio.into_iter().enumerate() {
        if failed.contains(&i) {
            missing.push(track.name);
        } else {
            audio_tracks.push(track);
            audio_metas.push(meta);
        }
    }
    if had_audio && audio_tracks.is_empty() {
        return EngineEnd::Failed("All audio tracks failed to download".into());
    }
    if !audio_tracks.is_empty() && !audio_tracks.iter().any(|t| t.is_default) {
        audio_tracks[0].is_default = true;
    }
    rec.details.missing_audio = missing;
    rec.progress = TRANSFER_SHARE;
    rec.updated_at = chrono::Utc::now().timestamp();
    mgr.persist_existing(rec);

    // Packaging only needs the disk, so let the next download start transferring.
    slot.take();
    let _packaging = mgr.packaging.acquire().await;
    let outcome = mgr
        .remuxer
        .remux_with_meta(
            RemuxRequest {
                download_id: &rec.id,
                stage_dir: &stage_dir,
                video_segments: &video_files,
                audio_tracks: &audio_tracks,
                subtitle_tracks: &subtitles.unwrap_or_default(),
                output_path: Path::new(&rec.file_path),
            },
            &RemuxMediaMeta {
                video: LocalMediaPlaylistMeta {
                    init_map_name: video_init_name,
                    media_sequence: plan.video_media_sequence,
                },
                audio: audio_metas,
            },
            ctrl_rx,
        )
        .await;
    EngineEnd::Done(outcome.into())
}

impl From<RemuxOutcome> for DownloadOutcome {
    fn from(o: RemuxOutcome) -> Self {
        match o {
            RemuxOutcome::Completed {
                final_path,
                audio_tracks,
                subtitle_tracks,
            } => DownloadOutcome::Completed {
                final_path,
                audio_tracks,
                subtitle_tracks,
            },
            RemuxOutcome::Paused => DownloadOutcome::Paused,
            RemuxOutcome::Cancelled => DownloadOutcome::Cancelled,
            RemuxOutcome::Failed(e) => DownloadOutcome::Failed(e),
        }
    }
}

pub(super) fn stopped(
    rx: &tokio::sync::watch::Receiver<ControlSignal>,
) -> Option<DownloadOutcome> {
    match *rx.borrow() {
        ControlSignal::Pause => Some(DownloadOutcome::Paused),
        ControlSignal::Cancel => Some(DownloadOutcome::Cancelled),
        ControlSignal::Run => None,
    }
}

// ---------------------------------------------------------------------------
// Chunked MP4
// ---------------------------------------------------------------------------

const MP4_CHUNK: u64 = 8 * 1024 * 1024;
pub(super) const MP4_CHUNKED_PART: &str = "video.chunks.part";
pub(super) const MP4_CHUNK_STATE: &str = "video.chunks.json";

#[derive(Serialize, Deserialize)]
struct ChunkState {
    total: u64,
    chunk: u64,
    done: Vec<bool>,
}

pub(super) enum Mp4End {
    /// The server doesn't serve ranges, or the file is too small to bother.
    Unsupported,
    Complete(PathBuf),
    Stopped,
    Failed(String),
    Disk(String),
}

/// Total size when `resp` is a valid partial answer starting at `offset`.
fn range_total(resp: &reqwest::Response, offset: u64) -> Option<u64> {
    if resp.status() != StatusCode::PARTIAL_CONTENT || resp.headers().contains_key(CONTENT_ENCODING)
    {
        return None;
    }
    let raw = resp.headers().get(CONTENT_RANGE)?.to_str().ok()?;
    let (range, total) = raw.trim().strip_prefix("bytes ")?.split_once('/')?;
    let (start, _) = range.split_once('-')?;
    (start.parse::<u64>().ok()? == offset).then(|| total.parse().ok())?
}

#[allow(clippy::too_many_arguments)]
pub(super) async fn download_mp4_chunked(
    mgr: &Arc<DownloadManager>,
    url: &str,
    referer: &str,
    headers: &HashMap<String, String>,
    stage_dir: &Path,
    extra_bytes: u64,
    rec: &mut DownloadRecord,
    ctrl_rx: &mut tokio::sync::watch::Receiver<ControlSignal>,
) -> Mp4End {
    let client = mgr.client.stream_client();
    let probe = tokio::select! {
        r = send(client.get(url).header(RANGE, "bytes=0-0"), referer, headers) => r,
        _ = wait_for_stop(ctrl_rx) => return Mp4End::Stopped,
    };
    let Some(total) = probe.ok().and_then(|r| range_total(&r, 0)) else {
        return Mp4End::Unsupported;
    };
    if total < 2 * MP4_CHUNK {
        return Mp4End::Unsupported;
    }

    let part = stage_dir.join(MP4_CHUNKED_PART);
    let state_path = stage_dir.join(MP4_CHUNK_STATE);
    let count = total.div_ceil(MP4_CHUNK) as usize;
    let saved = tokio::fs::read(&state_path)
        .await
        .ok()
        .and_then(|b| serde_json::from_slice::<ChunkState>(&b).ok())
        .filter(|s| s.total == total && s.chunk == MP4_CHUNK && s.done.len() == count);
    let part_ok = tokio::fs::metadata(&part)
        .await
        .is_ok_and(|m| m.len() == total);
    let state = match saved {
        Some(s) if part_ok => s,
        _ => {
            // Keep whole chunks from a download started over a single connection.
            let single = stage_dir.join("video.mp4.part");
            let have = tokio::fs::metadata(&single).await.map_or(0, |m| m.len());
            if have > 0 && have <= total {
                if let Err(e) = tokio::fs::rename(&single, &part).await {
                    return Mp4End::Disk(e.to_string());
                }
            } else {
                let _ = tokio::fs::remove_file(&part).await;
            }
            let file = tokio::fs::OpenOptions::new()
                .create(true)
                .truncate(false)
                .write(true)
                .open(&part)
                .await;
            let sized = match file {
                Ok(f) => f.set_len(total).await,
                Err(e) => Err(e),
            };
            if let Err(e) = sized {
                return Mp4End::Disk(e.to_string());
            }
            ChunkState {
                total,
                chunk: MP4_CHUNK,
                done: (0..count as u64)
                    .map(|i| have <= total && ((i + 1) * MP4_CHUNK).min(total) <= have)
                    .collect(),
            }
        }
    };

    let chunk_len = |i: usize| MP4_CHUNK.min(total - i as u64 * MP4_CHUNK);
    let stored: u64 = (0..count).filter(|&i| state.done[i]).map(chunk_len).sum();
    let mut pending = (0..count)
        .filter(|&i| !state.done[i])
        .collect::<Vec<_>>()
        .into_iter();
    let written = AtomicU64::new(stored);
    let state = Mutex::new(state);
    let host = host_of(url);
    // Throttled and failed requests, which make the pacer back off.
    let setbacks = AtomicUsize::new(0);

    let fetch_chunk = |i: usize| {
        let (written, state, part, state_path, host, setbacks) =
            (&written, &state, &part, &state_path, &host, &setbacks);
        async move {
            let start = i as u64 * MP4_CHUNK;
            let end = start + chunk_len(i);
            let mut at = start;
            let (mut failures, mut throttled) = (0u32, 0u32);
            while at < end {
                let res: Result<(), SegErr> = async {
                    let _permit = mgr.connections.acquire(host).await;
                    let range = format!("bytes={at}-{}", end - 1);
                    let resp =
                        send(client.get(url).header(RANGE, range), referer, headers).await?;
                    if range_total(&resp, at) != Some(total) {
                        return Err(SegErr::Client("the file changed on the server".into()));
                    }
                    let mut file = tokio::fs::OpenOptions::new()
                        .write(true)
                        .open(part)
                        .await
                        .map_err(|e| disk_err("disk write error", e))?;
                    file.seek(std::io::SeekFrom::Start(at))
                        .await
                        .map_err(|e| disk_err("disk write error", e))?;
                    let mut body = resp.bytes_stream();
                    let mut result = Ok(());
                    while at < end {
                        match body.next().await {
                            Some(Ok(b)) => {
                                let b = &b[..b.len().min((end - at) as usize)];
                                if let Err(e) = file.write_all(b).await {
                                    result = Err(disk_err("disk write error", e));
                                    break;
                                }
                                at += b.len() as u64;
                                written.fetch_add(b.len() as u64, Ordering::Relaxed);
                            }
                            Some(Err(e)) => {
                                result = Err(SegErr::Transient(e.without_url().to_string()));
                                break;
                            }
                            None => {
                                if at < end {
                                    result = Err(SegErr::Transient("connection closed".into()));
                                }
                                break;
                            }
                        }
                    }
                    file.flush()
                        .await
                        .map_err(|e| disk_err("disk write error", e))?;
                    result
                }
                .await;
                match res {
                    Ok(()) => mgr.connections.succeeded(host),
                    Err(SegErr::Throttled(after)) if throttled < MAX_THROTTLED_ATTEMPTS => {
                        throttled += 1;
                        setbacks.fetch_add(1, Ordering::Relaxed);
                        mgr.connections.throttled(host, after);
                    }
                    Err(SegErr::Transient(_)) if failures < MAX_ATTEMPTS => {
                        failures += 1;
                        setbacks.fetch_add(1, Ordering::Relaxed);
                        tokio::time::sleep(retry_delay(failures)).await;
                    }
                    Err(e) => return Err(e),
                }
            }
            let mut st = state.lock().await;
            st.done[i] = true;
            if let Ok(json) = serde_json::to_vec(&*st) {
                let _ = tokio::fs::write(state_path, json).await;
            }
            Ok(())
        }
    };

    let mut work = stream::FuturesUnordered::new();
    let mut pacer = RangePacer::new(total);
    let mut tick = tokio::time::interval(TICK);
    tick.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
    let mut reporter = Reporter::new();
    reporter.last_received = stored;
    rec.progress = 0.0;
    let result = loop {
        // A lower limit takes effect as running chunks finish; nothing is aborted.
        let limit = pacer.target();
        while work.len() < limit {
            let Some(i) = pending.next() else { break };
            work.push(fetch_chunk(i));
        }
        tokio::select! {
            biased;
            _ = wait_for_stop(ctrl_rx) => break Some(Mp4End::Stopped),
            item = work.next() => match item {
                Some(Ok(())) => {}
                None => break None,
                Some(Err(e)) => break Some(match e {
                    SegErr::Disk(e) => Mp4End::Disk(e),
                    SegErr::Auth(code) => Mp4End::Failed(format!("HTTP {code}")),
                    SegErr::Throttled(_) => Mp4End::Failed("the source is limiting downloads".into()),
                    SegErr::Client(e) | SegErr::Transient(e) => Mp4End::Failed(e),
                }),
            },
            _ = tick.tick() => {
                let n = written.load(Ordering::Relaxed);
                pacer.observe(
                    tokio::time::Instant::now(),
                    n,
                    setbacks.load(Ordering::Relaxed) as u32,
                    mgr.connections.playback_active(),
                );
                reporter.report(mgr, rec, n, n + extra_bytes, total + extra_bytes);
            }
        }
    };
    drop(work);
    clear_live(rec);
    result.unwrap_or(Mp4End::Complete(part))
}
