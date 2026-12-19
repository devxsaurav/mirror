use std::collections::{HashMap, HashSet};
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use chrono::Utc;
use mirror_core::cache::ImageCache;
use mirror_core::db::{AppDb, DownloadRecord, WatchProgress, WatchlistItem};
use mirror_core::events::EventSink;
use mirror_core::netmirror::Ott;
use mirror_core::resume::{
    is_progress_continue_watching_visible, parse_ep_label_numbers, EVENT_PROGRESS_UPDATED,
};
use mirror_core::tracks::{format_time_ms, is_completed_ms};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use sha2::{Digest, Sha256};
use tauri::AppHandle;
use tauri_plugin_mirror_widgets::{MirrorWidgetsExt, SyncWidgetsRequest, WidgetArtworkTransfer};
use url::Url;

pub const WIDGET_SNAPSHOT_SCHEMA_VERSION: u32 = 1;
pub const MAX_WATCHLIST_WIDGET_ITEMS: usize = 8;
pub const EVENT_WIDGET_ACTION: &str = "widget-action";
const EVENT_DOWNLOAD_UPDATED: &str = "download-updated";
const WIDGET_SYNC_TIMEOUT: Duration = Duration::from_secs(5);

/// Bounds a fallible async operation so native IPC stalls cannot hold `publish_lock` forever.
async fn await_with_timeout<T, E: std::fmt::Display>(
    timeout: Duration,
    label: &str,
    fut: impl std::future::Future<Output = Result<T, E>>,
) -> Result<T, String> {
    match tokio::time::timeout(timeout, fut).await {
        Ok(Ok(val)) => Ok(val),
        Ok(Err(err)) => Err(err.to_string()),
        Err(_) => Err(format!("{label} timed out after {}ms", timeout.as_millis())),
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WidgetSnapshot {
    pub schema_version: u32,
    pub updated_at: i64,
    pub continue_watching: Option<ContinueWatchingWidgetItem>,
    pub quick_bar: QuickBarWidgetState,
    pub watchlist: Vec<WatchlistWidgetItem>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ContinueWatchingWidgetItem {
    pub ott: String,
    pub title_id: String,
    pub title: String,
    pub subtitle: String,
    pub meta_label: String,
    pub cta_label: String,
    pub is_up_next: bool,
    pub progress_percent: u8,
    pub show_progress: bool,
    pub is_offline: bool,
    pub artwork_file: Option<String>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct QuickBarWidgetState {
    pub has_continue_watching: bool,
    pub completed_download_count: usize,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WatchlistWidgetItem {
    pub ott: String,
    pub title_id: String,
    pub title: String,
    pub subtitle: String,
    pub is_continue_watching: bool,
    pub is_up_next: bool,
    pub progress_percent: u8,
    pub show_progress: bool,
    pub is_offline: bool,
    pub artwork_file: Option<String>,
}

/// Resolved landscape artwork reference paired with its deterministic App Group file name.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct WidgetArtworkRef {
    pub file_name: String,
    pub url: String,
}

/// Deep-link action emitted to the React frontend when a user taps a Mirror iOS Home Screen widget.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "camelCase")]
pub enum WidgetActionPayload {
    OpenTab {
        tab: String,
    },
    #[serde(rename_all = "camelCase")]
    OpenDetail {
        ott: String,
        title_id: String,
    },
    #[serde(rename_all = "camelCase")]
    ResumeItem {
        ott: String,
        title_id: String,
    },
    ResumeLatest,
}

/// Monotonically numbered envelope so the frontend can deduplicate cold-start `take_pending_widget_action`
/// against warm-start `widget-action` events.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WidgetActionEnvelope {
    pub id: u64,
    pub action: WidgetActionPayload,
}

/// Single-slot queue holding the latest pending widget deep-link action until consumed by the webview.
pub struct WidgetActionQueue {
    next_id: AtomicU64,
    pending: Mutex<Option<WidgetActionEnvelope>>,
}

impl Default for WidgetActionQueue {
    fn default() -> Self {
        Self::new()
    }
}

impl WidgetActionQueue {
    pub fn new() -> Self {
        Self {
            next_id: AtomicU64::new(1),
            pending: Mutex::new(None),
        }
    }

    pub fn enqueue(&self, action: WidgetActionPayload) -> WidgetActionEnvelope {
        let id = self.next_id.fetch_add(1, Ordering::Relaxed);
        let envelope = WidgetActionEnvelope { id, action };
        if let Ok(mut guard) = self.pending.lock() {
            *guard = Some(envelope.clone());
        }
        envelope
    }

    pub fn take_pending(&self) -> Option<WidgetActionEnvelope> {
        self.pending.lock().ok().and_then(|mut guard| guard.take())
    }
}

/// Deterministic SHA-256 hex digest matching `ImageCache`'s disk key format.
pub fn image_cache_hex_key(url: &str) -> String {
    let mut hasher = Sha256::new();
    hasher.update(url.as_bytes());
    hex::encode(hasher.finalize())
}

/// Deterministic safe JPEG filename for an artwork URL stored under `MirrorWidgets/artwork/`.
pub fn artwork_file_name_for_url(url: &str) -> Option<String> {
    let trimmed = url.trim();
    if trimmed.is_empty() {
        return None;
    }
    let hex_key = image_cache_hex_key(trimmed);
    Some(format!("{}.jpg", &hex_key[..24]))
}

pub fn clamp_progress_percent(position_ms: i64, duration_ms: i64) -> u8 {
    if duration_ms <= 0 || position_ms <= 0 {
        return 0;
    }
    let pct = ((position_ms as f64 / duration_ms as f64) * 100.0).round();
    pct.clamp(0.0, 100.0) as u8
}

pub fn format_remaining_label(position_ms: i64, duration_ms: i64) -> String {
    if duration_ms <= 0 || position_ms < 0 {
        return String::new();
    }
    let rem_ms = (duration_ms - position_ms).max(0);
    if rem_ms <= 0 {
        return String::new();
    }
    let total_mins = (rem_ms + 30_000) / 60_000;
    if total_mins <= 0 {
        "<1m left".to_string()
    } else if total_mins >= 60 {
        let hours = total_mins / 60;
        let mins = total_mins % 60;
        if mins == 0 {
            format!("{hours}h left")
        } else {
            format!("{hours}h {mins}m left")
        }
    } else {
        format!("{total_mins}m left")
    }
}

fn ott_display_name(ott: &str) -> &'static str {
    match ott.trim().to_ascii_lowercase().as_str() {
        "nf" => "Netflix",
        "pv" => "Prime Video",
        "hs" => "Hotstar",
        "anime" => "Anime",
        _ => "Mirror",
    }
}

fn normalize_ott(ott: &str) -> String {
    Ott::from_str_opt(ott.trim())
        .map(|o| o.as_str().to_string())
        .unwrap_or_else(|| ott.trim().to_ascii_lowercase())
}

fn title_key(ott: &str, title_id: &str) -> String {
    format!("{}:{}", normalize_ott(ott), title_id.trim())
}

fn content_key(ott: &str, content_id: &str) -> String {
    format!("{}:{}", normalize_ott(ott), content_id.trim())
}

fn is_row_up_next(row: &WatchProgress) -> bool {
    let pos_ms = row.resolved_position_ms().max(0);
    let dur_ms = row.resolved_duration_ms().max(0);
    let completed = row.completed || is_completed_ms(pos_ms, dur_ms);
    row.is_series() && completed && !row.next_content_id.trim().is_empty()
}

fn target_content_id_for_offline(row: &WatchProgress) -> &str {
    if is_row_up_next(row) && !row.next_content_id.trim().is_empty() {
        row.next_content_id.trim()
    } else {
        row.content_id.trim()
    }
}

fn pick_progress_artwork_url(row: &WatchProgress, is_up_next: bool) -> String {
    if is_up_next && !row.next_still_url.trim().is_empty() {
        return row.next_still_url.trim().to_string();
    }
    if !row.backdrop.trim().is_empty() {
        return row.backdrop.trim().to_string();
    }
    row.poster.trim().to_string()
}

fn pick_watchlist_artwork_url(item: &WatchlistItem) -> String {
    if !item.backdrop.trim().is_empty() {
        return item.backdrop.trim().to_string();
    }
    item.poster.trim().to_string()
}

fn format_history_subtitle(row: &WatchProgress, is_up_next: bool) -> String {
    let (last_season, last_ep) = parse_ep_label_numbers(&row.ep_label);
    let pos_ms = row.resolved_position_ms().max(0);
    let dur_ms = row.resolved_duration_ms().max(0);

    if is_up_next && row.next_episode_num > 0 {
        let s_tag = if row.next_season_num > 0 {
            format!("S{} · ", row.next_season_num)
        } else {
            String::new()
        };
        return format!("Up next · {s_tag}E{}", row.next_episode_num);
    }
    if is_up_next && last_ep > 0 {
        let s_tag = if last_season > 0 {
            format!("S{last_season} · ")
        } else {
            String::new()
        };
        return format!("Watched {s_tag}E{last_ep} · Up next");
    }
    if is_up_next {
        return "Up next".to_string();
    }
    if row.is_series() && last_ep > 0 {
        let s_tag = if last_season > 0 {
            format!("S{last_season} · ")
        } else {
            String::new()
        };
        let pos_tag = if dur_ms > 0 {
            format!(" · {}", format_time_ms(pos_ms))
        } else {
            String::new()
        };
        return format!("{s_tag}E{last_ep}{pos_tag}");
    }
    if dur_ms > 0 {
        return format!("{} / {}", format_time_ms(pos_ms), format_time_ms(dur_ms));
    }
    ott_display_name(&row.ott).to_string()
}

fn is_short_in_progress_series(row: &WatchProgress) -> bool {
    if !row.is_series() || row.series_finished {
        return false;
    }
    let pos_ms = row.resolved_position_ms().max(0);
    let dur_ms = row.resolved_duration_ms().max(0);
    let completed = row.completed || is_completed_ms(pos_ms, dur_ms);
    !completed && pos_ms < 5_000
}

/// Returns active Continue Watching rows sorted by `updated_at DESC`, deduplicated by `(ott, title_id)`,
/// and filtered with the shared `mirror_core::resume::is_progress_continue_watching_visible` rules.
///
/// When `trust_short_series_progress` is true (rows already vetted by `AppDb::continue_watching`),
/// newly-started next episodes (`pos_ms < 5_000`) whose prior episode had an Up Next target are
/// preserved instead of being dropped.
fn active_continue_watching_rows_inner(
    history: &[WatchProgress],
    trust_short_series_progress: bool,
) -> Vec<&WatchProgress> {
    let mut sorted: Vec<&WatchProgress> = history.iter().collect();
    sorted.sort_by(|a, b| b.updated_at.cmp(&a.updated_at));

    let mut seen = HashSet::new();
    let mut out = Vec::new();
    for row in sorted {
        let key = title_key(&row.ott, &row.title_id);
        if !seen.insert(key) {
            continue;
        }
        if is_progress_continue_watching_visible(row)
            || (trust_short_series_progress && is_short_in_progress_series(row))
        {
            out.push(row);
        }
    }
    out
}

fn completed_offline_downloads(downloads: &[DownloadRecord]) -> Vec<&DownloadRecord> {
    downloads
        .iter()
        .filter(|d| d.status.eq_ignore_ascii_case("completed") && d.file_exists)
        .collect()
}

/// Builds the full `WidgetSnapshot` (parity with Android `WidgetDataFormatter`) alongside the
/// deduplicated list of landscape artwork URLs to warm up and transfer to the App Group container.
pub fn build_widget_snapshot(
    history: &[WatchProgress],
    bookmarks: &[WatchlistItem],
    downloads: &[DownloadRecord],
    now_sec: i64,
) -> (WidgetSnapshot, Vec<WidgetArtworkRef>) {
    build_widget_snapshot_inner(history, bookmarks, downloads, now_sec, false)
}

/// Variant of [`build_widget_snapshot`] for rows already filtered by `AppDb::continue_watching`,
/// preserving newly-started next episodes (`pos_ms < 5_000`) from an active Up Next chain.
pub fn build_widget_snapshot_from_continue_watching(
    history: &[WatchProgress],
    bookmarks: &[WatchlistItem],
    downloads: &[DownloadRecord],
    now_sec: i64,
) -> (WidgetSnapshot, Vec<WidgetArtworkRef>) {
    build_widget_snapshot_inner(history, bookmarks, downloads, now_sec, true)
}

fn build_widget_snapshot_inner(
    history: &[WatchProgress],
    bookmarks: &[WatchlistItem],
    downloads: &[DownloadRecord],
    now_sec: i64,
    trust_short_series_progress: bool,
) -> (WidgetSnapshot, Vec<WidgetArtworkRef>) {
    let active_cw = active_continue_watching_rows_inner(history, trust_short_series_progress);
    let completed_dls = completed_offline_downloads(downloads);

    let completed_content_keys: HashSet<String> = completed_dls
        .iter()
        .map(|d| content_key(&d.ott, &d.content_id))
        .collect();
    let completed_title_keys: HashSet<String> = completed_dls
        .iter()
        .map(|d| title_key(&d.ott, &d.title_id))
        .collect();

    let mut artwork_map: HashMap<String, String> = HashMap::new();
    let mut artwork_order: Vec<String> = Vec::new();
    let mut register_artwork = |url: String| -> Option<String> {
        let file_name = artwork_file_name_for_url(&url)?;
        if !artwork_map.contains_key(&file_name) {
            artwork_map.insert(file_name.clone(), url);
            artwork_order.push(file_name.clone());
        }
        Some(file_name)
    };

    // 1. Primary Continue Watching hero item
    let continue_watching = active_cw.first().map(|top| {
        let is_up_next = is_row_up_next(top);
        let pos_ms = top.resolved_position_ms().max(0);
        let dur_ms = top.resolved_duration_ms().max(0);
        let show_progress = !is_up_next && dur_ms > 0;
        let progress_percent = if show_progress {
            clamp_progress_percent(pos_ms, dur_ms)
        } else {
            0
        };
        let target_cid = target_content_id_for_offline(top);
        let is_offline = completed_content_keys.contains(&content_key(&top.ott, target_cid));
        let artwork_url = pick_progress_artwork_url(top, is_up_next);
        let artwork_file = register_artwork(artwork_url);

        let clean_title = top.title.trim();
        ContinueWatchingWidgetItem {
            ott: normalize_ott(&top.ott),
            title_id: top.title_id.trim().to_string(),
            title: if clean_title.is_empty() {
                "Untitled".to_string()
            } else {
                clean_title.to_string()
            },
            subtitle: format_history_subtitle(top, is_up_next),
            meta_label: if is_up_next {
                String::new()
            } else {
                format_remaining_label(pos_ms, dur_ms)
            },
            cta_label: if is_up_next {
                "Play Next".to_string()
            } else {
                "Resume".to_string()
            },
            is_up_next,
            progress_percent,
            show_progress,
            is_offline,
            artwork_file,
        }
    });

    // 2. Quick Bar summary
    let quick_bar = QuickBarWidgetState {
        has_continue_watching: !active_cw.is_empty(),
        completed_download_count: completed_dls.len(),
    };

    // 3. Up Next & Watchlist merged list (Continue Watching first, then deduplicated bookmarks, max 8)
    let mut seen_titles = HashSet::new();
    let mut watchlist = Vec::with_capacity(MAX_WATCHLIST_WIDGET_ITEMS);

    for row in &active_cw {
        if watchlist.len() >= MAX_WATCHLIST_WIDGET_ITEMS {
            break;
        }
        let t_key = title_key(&row.ott, &row.title_id);
        if !seen_titles.insert(t_key) {
            continue;
        }
        let is_up_next = is_row_up_next(row);
        let pos_ms = row.resolved_position_ms().max(0);
        let dur_ms = row.resolved_duration_ms().max(0);
        let show_progress = !is_up_next && dur_ms > 0;
        let progress_percent = if show_progress {
            clamp_progress_percent(pos_ms, dur_ms)
        } else {
            0
        };
        let target_cid = target_content_id_for_offline(row);
        let is_offline = completed_content_keys.contains(&content_key(&row.ott, target_cid));
        let artwork_url = pick_progress_artwork_url(row, is_up_next);
        let artwork_file = register_artwork(artwork_url);

        let clean_title = row.title.trim();
        watchlist.push(WatchlistWidgetItem {
            ott: normalize_ott(&row.ott),
            title_id: row.title_id.trim().to_string(),
            title: if clean_title.is_empty() {
                "Untitled".to_string()
            } else {
                clean_title.to_string()
            },
            subtitle: format_history_subtitle(row, is_up_next),
            is_continue_watching: true,
            is_up_next,
            progress_percent,
            show_progress,
            is_offline,
            artwork_file,
        });
    }

    let mut sorted_bookmarks: Vec<&WatchlistItem> = bookmarks.iter().collect();
    sorted_bookmarks.sort_by(|a, b| b.added_at.cmp(&a.added_at));

    for item in sorted_bookmarks {
        if watchlist.len() >= MAX_WATCHLIST_WIDGET_ITEMS {
            break;
        }
        let t_key = title_key(&item.ott, &item.title_id);
        if !seen_titles.insert(t_key.clone()) {
            continue;
        }

        let is_offline = completed_title_keys.contains(&t_key);
        let artwork_url = pick_watchlist_artwork_url(item);
        let artwork_file = register_artwork(artwork_url);

        let mut parts = vec![ott_display_name(&item.ott).to_string()];
        let clean_year = item.year.trim();
        if !clean_year.is_empty() {
            parts.push(clean_year.to_string());
        }
        let type_label = if item.kind.eq_ignore_ascii_case("series") {
            "Series"
        } else {
            "Movie"
        };
        parts.push(type_label.to_string());

        let clean_title = item.title.trim();
        watchlist.push(WatchlistWidgetItem {
            ott: normalize_ott(&item.ott),
            title_id: item.title_id.trim().to_string(),
            title: if clean_title.is_empty() {
                "Untitled".to_string()
            } else {
                clean_title.to_string()
            },
            subtitle: parts.join(" · "),
            is_continue_watching: false,
            is_up_next: false,
            progress_percent: 0,
            show_progress: false,
            is_offline,
            artwork_file,
        });
    }

    let artwork_refs: Vec<WidgetArtworkRef> = artwork_order
        .into_iter()
        .filter_map(|file_name| {
            artwork_map
                .remove(&file_name)
                .map(|url| WidgetArtworkRef { file_name, url })
        })
        .collect();

    let snapshot = WidgetSnapshot {
        schema_version: WIDGET_SNAPSHOT_SCHEMA_VERSION,
        updated_at: now_sec,
        continue_watching,
        quick_bar,
        watchlist,
    };

    (snapshot, artwork_refs)
}

/// Compact structural signature of widget-relevant fields so active download progress ticks or
/// sub-percent / sub-minute playback ticks do not trigger redundant disk writes or reloads.
pub fn snapshot_signature(
    history: &[WatchProgress],
    bookmarks: &[WatchlistItem],
    downloads: &[DownloadRecord],
) -> String {
    snapshot_signature_inner(history, bookmarks, downloads, false)
}

fn snapshot_signature_inner(
    history: &[WatchProgress],
    bookmarks: &[WatchlistItem],
    downloads: &[DownloadRecord],
    trust_short_series_progress: bool,
) -> String {
    let mut out = String::with_capacity(256);
    out.push_str("H:");
    for row in active_continue_watching_rows_inner(history, trust_short_series_progress)
        .into_iter()
        .take(MAX_WATCHLIST_WIDGET_ITEMS)
    {
        let is_up_next = is_row_up_next(row);
        let pos_ms = row.resolved_position_ms().max(0);
        let dur_ms = row.resolved_duration_ms().max(0);
        let pct = if !is_up_next && dur_ms > 0 {
            clamp_progress_percent(pos_ms, dur_ms)
        } else {
            0
        };
        let art = pick_progress_artwork_url(row, is_up_next);
        out.push_str(&normalize_ott(&row.ott));
        out.push(':');
        out.push_str(row.title_id.trim());
        out.push(':');
        out.push_str(row.content_id.trim());
        out.push(':');
        out.push_str(row.next_content_id.trim());
        out.push(':');
        out.push_str(&row.next_season_num.to_string());
        out.push('x');
        out.push_str(&row.next_episode_num.to_string());
        out.push(':');
        out.push_str(&pct.to_string());
        out.push(':');
        out.push(if is_up_next { '1' } else { '0' });
        out.push(':');
        // Whole minutes watched drive periodic disk-warm cadence during continuous playback.
        out.push_str(&(pos_ms / 60_000).to_string());
        out.push(':');
        out.push_str(row.title.trim());
        out.push(':');
        out.push_str(row.ep_label.trim());
        out.push(':');
        out.push_str(&art);
        out.push(';');
    }

    out.push_str("|B:");
    let mut sorted_bookmarks: Vec<&WatchlistItem> = bookmarks.iter().collect();
    sorted_bookmarks.sort_by(|a, b| b.added_at.cmp(&a.added_at));
    for item in sorted_bookmarks.into_iter().take(16) {
        out.push_str(&normalize_ott(&item.ott));
        out.push(':');
        out.push_str(item.title_id.trim());
        out.push(':');
        out.push_str(item.title.trim());
        out.push(':');
        out.push_str(item.year.trim());
        out.push(':');
        out.push_str(item.kind.trim());
        out.push(':');
        out.push_str(&pick_watchlist_artwork_url(item));
        out.push(';');
    }

    out.push_str("|D:");
    let mut dl_keys: Vec<String> = completed_offline_downloads(downloads)
        .into_iter()
        .map(|d| {
            format!(
                "{}:{}:{}",
                normalize_ott(&d.ott),
                d.title_id.trim(),
                d.content_id.trim()
            )
        })
        .collect();
    dl_keys.sort();
    for key in dl_keys {
        out.push_str(&key);
        out.push(';');
    }

    out
}

/// Exact signature of every rendered widget field (excluding `updated_at`) plus the sorted set
/// of artwork files currently ready on disk. Used for explicit timeline reloads so pause/close
/// timestamp updates (`30:05` -> `30:45`, `1h 30m left` -> `1h 29m left`) and newly cached
/// artwork always flush cleanly.
pub fn rendered_snapshot_signature(
    snapshot: &WidgetSnapshot,
    ready_artwork_files: &[String],
) -> String {
    let mut normalized = snapshot.clone();
    normalized.updated_at = 0;
    let payload = serde_json::to_string(&normalized).unwrap_or_default();
    let mut sorted_art: Vec<&str> = ready_artwork_files.iter().map(String::as_str).collect();
    sorted_art.sort_unstable();
    sorted_art.dedup();
    format!("{payload}|ART:{}", sorted_art.join(","))
}

/// Structural identity signature (ignoring sub-episode playback position/time labels) used to
/// decide whether a periodic playback tick introduced a new title, episode, Up Next transition,
/// offline status, or watchlist change that warrants an immediate WidgetKit timeline reload.
pub fn structural_snapshot_signature(snapshot: &WidgetSnapshot) -> String {
    let mut out = String::with_capacity(256);
    out.push_str("CW:");
    if let Some(cw) = &snapshot.continue_watching {
        out.push_str(&cw.ott);
        out.push(':');
        out.push_str(&cw.title_id);
        out.push(':');
        out.push_str(&cw.title);
        out.push(':');
        out.push_str(&cw.cta_label);
        out.push(':');
        out.push(if cw.is_up_next { '1' } else { '0' });
        out.push(':');
        out.push(if cw.is_offline { '1' } else { '0' });
        out.push(':');
        if let Some(art) = &cw.artwork_file {
            out.push_str(art);
        }
    }
    out.push_str("|QB:");
    out.push(if snapshot.quick_bar.has_continue_watching {
        '1'
    } else {
        '0'
    });
    out.push(':');
    out.push_str(&snapshot.quick_bar.completed_download_count.to_string());
    out.push_str("|WL:");
    for item in &snapshot.watchlist {
        out.push_str(&item.ott);
        out.push(':');
        out.push_str(&item.title_id);
        out.push(':');
        out.push(if item.is_continue_watching { '1' } else { '0' });
        out.push(if item.is_up_next { '1' } else { '0' });
        out.push(if item.is_offline { '1' } else { '0' });
        out.push(';');
    }
    out
}

fn decode_hex_nibble(b: u8) -> Option<u8> {
    match b {
        b'0'..=b'9' => Some(b - b'0'),
        b'a'..=b'f' => Some(b - b'a' + 10),
        b'A'..=b'F' => Some(b - b'A' + 10),
        _ => None,
    }
}

fn percent_decode_segment(raw: &str) -> Option<String> {
    let bytes = raw.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' {
            if i + 2 >= bytes.len() {
                return None;
            }
            let hi = decode_hex_nibble(bytes[i + 1])?;
            let lo = decode_hex_nibble(bytes[i + 2])?;
            out.push((hi << 4) | lo);
            i += 3;
        } else {
            out.push(bytes[i]);
            i += 1;
        }
    }
    String::from_utf8(out).ok()
}

/// Parses Mirror widget deep-link URLs (`mirror://...`):
/// - `mirror://tab/{home|search|downloads|settings}`
/// - `mirror://detail/{ott}/{titleId}`
/// - `mirror://resume/{ott}/{titleId}`
/// - `mirror://resume-latest`
pub fn parse_widget_url(raw: &str) -> Option<WidgetActionPayload> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    let parsed = Url::parse(trimmed).ok()?;
    if !parsed.scheme().eq_ignore_ascii_case("mirror") {
        return None;
    }
    let host = parsed.host_str()?.to_ascii_lowercase();

    let raw_segments: Vec<&str> = match parsed.path() {
        "" | "/" => Vec::new(),
        _ => parsed.path_segments()?.collect(),
    };

    let mut segments = Vec::with_capacity(raw_segments.len());
    for seg in raw_segments {
        let decoded = percent_decode_segment(seg)?;
        let clean = decoded.trim();
        if clean.is_empty() {
            return None;
        }
        segments.push(clean.to_string());
    }

    match host.as_str() {
        "tab" => {
            if segments.len() != 1 {
                return None;
            }
            let tab = segments[0].to_ascii_lowercase();
            match tab.as_str() {
                "home" | "search" | "downloads" | "settings" => {
                    Some(WidgetActionPayload::OpenTab { tab })
                }
                _ => None,
            }
        }
        "detail" => {
            if segments.len() != 2 {
                return None;
            }
            let ott = Ott::from_str_opt(&segments[0].to_ascii_lowercase())?;
            let title_id = segments[1].clone();
            Some(WidgetActionPayload::OpenDetail {
                ott: ott.as_str().to_string(),
                title_id,
            })
        }
        "resume" => {
            if segments.len() != 2 {
                return None;
            }
            let ott = Ott::from_str_opt(&segments[0].to_ascii_lowercase())?;
            let title_id = segments[1].clone();
            Some(WidgetActionPayload::ResumeItem {
                ott: ott.as_str().to_string(),
                title_id,
            })
        }
        "resume-latest" => {
            if !segments.is_empty() {
                return None;
            }
            Some(WidgetActionPayload::ResumeLatest)
        }
        _ => None,
    }
}

#[derive(Default)]
struct SyncTrackingState {
    last_rendered_sig: String,
    last_periodic_sig: String,
    last_structural_sig: String,
    last_had_reload: bool,
}

#[derive(Default)]
struct SyncScheduleState {
    running: bool,
    pending: bool,
    pending_force: bool,
    pending_reload: bool,
}

/// Coordinates coalesced, signature-deduplicated, non-blocking WidgetKit snapshot synchronization
/// and detached landscape artwork warm-up through `ImageCache`.
pub struct WidgetSyncCoordinator {
    app: AppHandle,
    db: Arc<AppDb>,
    images: Arc<ImageCache>,
    images_dir: PathBuf,
    tracking: Arc<Mutex<SyncTrackingState>>,
    schedule: Arc<Mutex<SyncScheduleState>>,
    warming_urls: Arc<Mutex<HashSet<String>>>,
    publish_lock: Arc<tokio::sync::Mutex<()>>,
}

impl WidgetSyncCoordinator {
    pub fn new(
        app: AppHandle,
        db: Arc<AppDb>,
        images: Arc<ImageCache>,
        images_dir: PathBuf,
    ) -> Self {
        Self {
            app,
            db,
            images,
            images_dir,
            tracking: Arc::new(Mutex::new(SyncTrackingState::default())),
            schedule: Arc::new(Mutex::new(SyncScheduleState::default())),
            warming_urls: Arc::new(Mutex::new(HashSet::new())),
            publish_lock: Arc::new(tokio::sync::Mutex::new(())),
        }
    }

    /// Triggers an asynchronous, coalesced widget snapshot sync that reloads WidgetKit timelines.
    pub fn trigger(&self, force: bool) {
        schedule_widget_sync(
            self.app.clone(),
            Arc::clone(&self.db),
            Arc::clone(&self.images),
            self.images_dir.clone(),
            Arc::clone(&self.tracking),
            Arc::clone(&self.schedule),
            Arc::clone(&self.warming_urls),
            Arc::clone(&self.publish_lock),
            force,
            true,
        );
    }

    /// Triggers a low-budget sync for periodic in-playback ticks: keeps `snapshot.json` warm on
    /// disk at minute/percent cadence without burning WidgetKit's daily reload budget, while still
    /// reloading immediately if the active show/episode/Up Next/Watchlist structure changed.
    pub fn trigger_periodic(&self) {
        schedule_widget_sync(
            self.app.clone(),
            Arc::clone(&self.db),
            Arc::clone(&self.images),
            self.images_dir.clone(),
            Arc::clone(&self.tracking),
            Arc::clone(&self.schedule),
            Arc::clone(&self.warming_urls),
            Arc::clone(&self.publish_lock),
            false,
            false,
        );
    }

    /// Awaits an immediate widget snapshot sync and timeline reload (used by `sync_widgets`).
    pub async fn sync_now(&self, force: bool) -> Result<(), String> {
        let _guard = self.publish_lock.lock().await;
        run_widget_sync(
            &self.app,
            &self.db,
            &self.images,
            &self.images_dir,
            &self.tracking,
            &self.schedule,
            &self.warming_urls,
            &self.publish_lock,
            force,
            true,
        )
        .await
    }
}

#[allow(clippy::too_many_arguments)]
fn schedule_widget_sync(
    app: AppHandle,
    db: Arc<AppDb>,
    images: Arc<ImageCache>,
    images_dir: PathBuf,
    tracking: Arc<Mutex<SyncTrackingState>>,
    schedule: Arc<Mutex<SyncScheduleState>>,
    warming_urls: Arc<Mutex<HashSet<String>>>,
    publish_lock: Arc<tokio::sync::Mutex<()>>,
    force: bool,
    reload_timelines: bool,
) {
    let should_spawn = match schedule.lock() {
        Ok(mut state) => {
            state.pending = true;
            state.pending_force |= force;
            state.pending_reload |= reload_timelines;
            if state.running {
                false
            } else {
                state.running = true;
                true
            }
        }
        Err(_) => return,
    };

    if !should_spawn {
        return;
    }

    tauri::async_runtime::spawn(async move {
        loop {
            let (run_force, run_reload) = match schedule.lock() {
                Ok(mut state) => {
                    if !state.pending {
                        state.running = false;
                        break;
                    }
                    let f = state.pending_force;
                    let r = state.pending_reload;
                    state.pending = false;
                    state.pending_force = false;
                    state.pending_reload = false;
                    (f, r)
                }
                Err(_) => break,
            };

            let _guard = publish_lock.lock().await;
            if let Err(err) = run_widget_sync(
                &app,
                &db,
                &images,
                &images_dir,
                &tracking,
                &schedule,
                &warming_urls,
                &publish_lock,
                run_force,
                run_reload,
            )
            .await
            {
                tracing::warn!("widget sync skipped/failed: {err}");
            }
        }
    });
}

#[allow(clippy::too_many_arguments)]
async fn run_widget_sync(
    app: &AppHandle,
    db: &Arc<AppDb>,
    images: &Arc<ImageCache>,
    images_dir: &std::path::Path,
    tracking: &Arc<Mutex<SyncTrackingState>>,
    schedule: &Arc<Mutex<SyncScheduleState>>,
    warming_urls: &Arc<Mutex<HashSet<String>>>,
    publish_lock: &Arc<tokio::sync::Mutex<()>>,
    force: bool,
    reload_timelines: bool,
) -> Result<(), String> {
    let history = db.continue_watching(24).unwrap_or_default();
    let bookmarks = db.list_watchlist().unwrap_or_default();
    let downloads = db.list_downloads().unwrap_or_default();

    let periodic_sig = snapshot_signature_inner(&history, &bookmarks, &downloads, true);
    let (snapshot, artwork_refs) =
        build_widget_snapshot_inner(&history, &bookmarks, &downloads, Utc::now().timestamp(), true);

    let (ready, missing) = split_ready_artwork(&artwork_refs, images_dir).await;
    let ready_names: Vec<String> = ready.iter().map(|art| art.file_name.clone()).collect();
    let rendered_sig = rendered_snapshot_signature(&snapshot, &ready_names);
    let structural_sig = structural_snapshot_signature(&snapshot);

    let (should_publish, effective_reload) = if force {
        (true, true)
    } else {
        match tracking.lock() {
            Ok(prev) => {
                let structural_changed = prev.last_structural_sig != structural_sig;
                if reload_timelines || structural_changed {
                    let changed = prev.last_rendered_sig != rendered_sig || !prev.last_had_reload;
                    (changed, true)
                } else {
                    let coarse_changed = prev.last_periodic_sig != periodic_sig;
                    (coarse_changed, false)
                }
            }
            Err(_) => (true, reload_timelines),
        }
    };

    if !should_publish {
        return Ok(());
    }

    let active_artwork_files: Vec<String> = artwork_refs
        .iter()
        .map(|art| art.file_name.clone())
        .collect();
    let snapshot_json = serde_json::to_string(&snapshot).map_err(|e| e.to_string())?;

    // Publish the snapshot immediately using artwork already on disk without ever holding
    // `publish_lock` across network artwork fetches or unbounded native IPC calls.
    await_with_timeout(
        WIDGET_SYNC_TIMEOUT,
        "widget snapshot sync",
        app.mirror_widgets().sync_snapshot_async(SyncWidgetsRequest {
            snapshot_json,
            artwork: ready,
            active_artwork_files,
            reload_timelines: effective_reload,
        }),
    )
    .await?;

    if let Ok(mut prev) = tracking.lock() {
        prev.last_rendered_sig = rendered_sig;
        prev.last_periodic_sig = periodic_sig;
        prev.last_structural_sig = structural_sig;
        prev.last_had_reload = effective_reload;
    }

    // Detached artwork warm-up: fetch missing artwork concurrently outside `publish_lock` and
    // schedule a fresh DB-backed sync once any new artwork lands on disk (never re-publishing a
    // stale pre-warm snapshot_json).
    if !missing.is_empty() {
        let mut to_warm = Vec::new();
        if let Ok(mut inflight) = warming_urls.lock() {
            for art in missing {
                if inflight.insert(art.url.clone()) {
                    to_warm.push(art);
                }
            }
        }
        if !to_warm.is_empty() {
            let app_clone = app.clone();
            let db_clone = Arc::clone(db);
            let images_clone = Arc::clone(images);
            let images_dir_clone = images_dir.to_path_buf();
            let tracking_clone = Arc::clone(tracking);
            let schedule_clone = Arc::clone(schedule);
            let warming_clone = Arc::clone(warming_urls);
            let publish_lock_clone = Arc::clone(publish_lock);

            tauri::async_runtime::spawn(async move {
                warm_artwork(&images_clone, &images_dir_clone, &to_warm).await;

                if let Ok(mut inflight) = warming_clone.lock() {
                    for art in &to_warm {
                        inflight.remove(&art.url);
                    }
                }

                let mut any_newly_ready = false;
                for art in &to_warm {
                    let bin_path =
                        images_dir_clone.join(format!("{}.bin", image_cache_hex_key(&art.url)));
                    if artwork_ready_on_disk(&bin_path).await {
                        any_newly_ready = true;
                        break;
                    }
                }

                if any_newly_ready {
                    schedule_widget_sync(
                        app_clone,
                        db_clone,
                        images_clone,
                        images_dir_clone,
                        tracking_clone,
                        schedule_clone,
                        warming_clone,
                        publish_lock_clone,
                        false,
                        true,
                    );
                }
            });
        }
    }

    Ok(())
}

async fn artwork_ready_on_disk(bin_path: &std::path::Path) -> bool {
    tokio::fs::metadata(bin_path)
        .await
        .map(|m| m.is_file() && m.len() > 0)
        .unwrap_or(false)
}

/// Splits artwork refs into transfers already cached on disk and refs still needing a fetch.
async fn split_ready_artwork(
    refs: &[WidgetArtworkRef],
    images_dir: &std::path::Path,
) -> (Vec<WidgetArtworkTransfer>, Vec<WidgetArtworkRef>) {
    let mut ready = Vec::new();
    let mut missing = Vec::new();
    for art in refs {
        let bin_path = images_dir.join(format!("{}.bin", image_cache_hex_key(&art.url)));
        if artwork_ready_on_disk(&bin_path).await {
            ready.push(WidgetArtworkTransfer {
                file_name: art.file_name.clone(),
                source_path: bin_path.to_string_lossy().to_string(),
            });
        } else {
            missing.push(art.clone());
        }
    }
    (ready, missing)
}

/// Warms uncached artworks concurrently under bounded concurrency and a bounded overall timeout.
async fn warm_artwork(
    images: &Arc<ImageCache>,
    images_dir: &std::path::Path,
    refs: &[WidgetArtworkRef],
) {
    let semaphore = Arc::new(tokio::sync::Semaphore::new(4));
    let mut warm_tasks = tokio::task::JoinSet::new();
    for art in refs {
        let hex_key = image_cache_hex_key(&art.url);
        let bin_path = images_dir.join(format!("{hex_key}.bin"));
        let url = art.url.clone();
        let images = Arc::clone(images);
        let images_dir = images_dir.to_path_buf();
        let semaphore = Arc::clone(&semaphore);

        warm_tasks.spawn(async move {
            let Ok(_permit) = semaphore.acquire_owned().await else {
                return;
            };
            if let Ok(Ok((bytes, _ct))) =
                tokio::time::timeout(Duration::from_secs(6), images.get_or_fetch(&url, false)).await
            {
                if !artwork_ready_on_disk(&bin_path).await && !bytes.is_empty() {
                    let _ = tokio::fs::create_dir_all(&images_dir).await;
                    let tmp = bin_path.with_extension("wtmp");
                    if tokio::fs::write(&tmp, &bytes).await.is_ok() {
                        let _ = tokio::fs::rename(&tmp, &bin_path).await;
                    }
                }
            }
        });
    }

    let _ = tokio::time::timeout(Duration::from_secs(10), async {
        while warm_tasks.join_next().await.is_some() {}
    })
    .await;
    warm_tasks.abort_all();
}

/// Wraps an inner `EventSink` so background Up Next updates (`progress-updated`) and completed
/// downloads (`download-updated` with `status == "completed"`) automatically refresh WidgetKit.
pub struct WidgetSyncEventSink {
    inner: Arc<dyn EventSink>,
    widgets: Arc<WidgetSyncCoordinator>,
}

impl WidgetSyncEventSink {
    pub fn new(inner: Arc<dyn EventSink>, widgets: Arc<WidgetSyncCoordinator>) -> Self {
        Self { inner, widgets }
    }
}

impl EventSink for WidgetSyncEventSink {
    fn emit_json(&self, event: &str, payload: Value) {
        let should_sync = should_trigger_widget_sync_for_event(event, &payload);
        self.inner.emit_json(event, payload);
        if should_sync {
            self.widgets.trigger(false);
        }
    }
}

pub fn should_trigger_widget_sync_for_event(event: &str, payload: &Value) -> bool {
    if event == EVENT_PROGRESS_UPDATED {
        return true;
    }
    if event == EVENT_DOWNLOAD_UPDATED {
        return payload
            .get("status")
            .and_then(|v| v.as_str())
            .is_some_and(|s| s.eq_ignore_ascii_case("completed"));
    }
    false
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample_movie_progress(
        ott: &str,
        id: &str,
        title: &str,
        pos_ms: i64,
        dur_ms: i64,
        updated_at: i64,
    ) -> WatchProgress {
        WatchProgress {
            ott: ott.into(),
            content_id: id.into(),
            title_id: id.into(),
            season_id: String::new(),
            title: title.into(),
            ep_label: String::new(),
            ep_title: String::new(),
            poster: format!("https://cdn.example/{id}-poster.jpg"),
            backdrop: format!("https://cdn.example/{id}-backdrop.jpg"),
            position_sec: pos_ms as f64 / 1000.0,
            duration_sec: dur_ms as f64 / 1000.0,
            position_ms: pos_ms,
            duration_ms: dur_ms,
            completed: is_completed_ms(pos_ms, dur_ms),
            updated_at,
            ..WatchProgress::default()
        }
    }

    fn sample_series_progress(
        ott: &str,
        title_id: &str,
        ep_id: &str,
        title: &str,
        ep_label: &str,
        pos_ms: i64,
        dur_ms: i64,
        updated_at: i64,
    ) -> WatchProgress {
        WatchProgress {
            ott: ott.into(),
            content_id: ep_id.into(),
            title_id: title_id.into(),
            season_id: "s1".into(),
            title: title.into(),
            ep_label: ep_label.into(),
            ep_title: "Secrets".into(),
            poster: format!("https://cdn.example/{title_id}-poster.jpg"),
            backdrop: format!("https://cdn.example/{title_id}-backdrop.jpg"),
            position_sec: pos_ms as f64 / 1000.0,
            duration_sec: dur_ms as f64 / 1000.0,
            position_ms: pos_ms,
            duration_ms: dur_ms,
            completed: is_completed_ms(pos_ms, dur_ms),
            updated_at,
            ..WatchProgress::default()
        }
    }

    fn sample_bookmark(ott: &str, title_id: &str, title: &str, added_at: i64) -> WatchlistItem {
        WatchlistItem {
            ott: ott.into(),
            title_id: title_id.into(),
            kind: "series".into(),
            title: title.into(),
            year: "2024".into(),
            poster: format!("https://cdn.example/{title_id}-poster.jpg"),
            backdrop: format!("https://cdn.example/{title_id}-backdrop.jpg"),
            added_at,
        }
    }

    fn sample_download(
        ott: &str,
        title_id: &str,
        content_id: &str,
        status: &str,
        file_exists: bool,
        progress: f64,
    ) -> DownloadRecord {
        DownloadRecord {
            id: format!("dl-{ott}-{content_id}"),
            ott: ott.into(),
            title_id: title_id.into(),
            content_id: content_id.into(),
            title: "Sample".into(),
            ep_label: String::new(),
            poster: String::new(),
            quality: "best".into(),
            audio_lang: "en".into(),
            status: status.into(),
            progress,
            bytes_written: 1024,
            file_path: "/tmp/file".into(),
            file_exists,
            error: String::new(),
            created_at: 1,
            updated_at: 1,
            audio_tracks: Vec::new(),
            subtitle_tracks: Vec::new(),
        }
    }

    #[test]
    fn formats_in_progress_movie_and_filters_finished_titles() {
        let finished_movie = sample_movie_progress("nf", "m-done", "Done", 5_900_000, 6_000_000, 500);
        let mut finished_series =
            sample_series_progress("pv", "s-done", "ep-10", "Finished Show", "S1 E10", 2_950_000, 3_000_000, 400);
        finished_series.series_finished = true;
        let active_movie = sample_movie_progress("nf", "m-active", "Dune", 1_800_000, 7_200_000, 300);
        let dl = sample_download("nf", "m-active", "m-active", "completed", true, 100.0);

        let (snap, art) = build_widget_snapshot(
            &[finished_movie, finished_series, active_movie],
            &[],
            &[dl],
            1_700_000_000,
        );

        assert_eq!(snap.schema_version, 1);
        assert!(snap.quick_bar.has_continue_watching);
        assert_eq!(snap.quick_bar.completed_download_count, 1);

        let cw = snap.continue_watching.expect("active movie visible");
        assert_eq!(cw.ott, "nf");
        assert_eq!(cw.title_id, "m-active");
        assert_eq!(cw.title, "Dune");
        assert_eq!(cw.cta_label, "Resume");
        assert!(!cw.is_up_next);
        assert!(cw.show_progress);
        assert_eq!(cw.progress_percent, 25);
        assert_eq!(cw.meta_label, "1h 30m left");
        assert_eq!(cw.subtitle, "30:00 / 2:00:00");
        assert!(cw.is_offline);
        assert!(cw.artwork_file.is_some());
        assert_eq!(art.len(), 1);
        assert_eq!(art[0].url, "https://cdn.example/m-active-backdrop.jpg");
    }

    #[test]
    fn formats_completed_series_episode_with_next_content_id_as_up_next() {
        let mut ep1 =
            sample_series_progress("nf", "dark", "ep-1", "Dark", "S1 E1", 2_980_000, 3_000_000, 900);
        ep1.next_content_id = "ep-2".into();
        ep1.next_season_id = "s1".into();
        ep1.next_season_num = 1;
        ep1.next_episode_num = 2;
        ep1.next_still_url = "https://cdn.example/dark-ep2-still.jpg".into();

        // Offline badge should match `next_content_id` ("ep-2"), NOT old completed "ep-1".
        let old_ep_dl = sample_download("nf", "dark", "ep-1", "completed", true, 100.0);
        let next_ep_dl = sample_download("nf", "dark", "ep-2", "completed", true, 100.0);

        let (snap_without_next_dl, _) =
            build_widget_snapshot(&[ep1.clone()], &[], &[old_ep_dl.clone()], 1_700_000_000);
        assert!(!snap_without_next_dl.continue_watching.unwrap().is_offline);

        let (snap, art) =
            build_widget_snapshot(&[ep1], &[], &[old_ep_dl, next_ep_dl], 1_700_000_000);
        let cw = snap.continue_watching.expect("up next item");
        assert!(cw.is_up_next);
        assert!(!cw.show_progress);
        assert_eq!(cw.progress_percent, 0);
        assert_eq!(cw.cta_label, "Play Next");
        assert_eq!(cw.subtitle, "Up next · S1 · E2");
        assert_eq!(cw.meta_label, "");
        assert!(cw.is_offline);
        assert_eq!(art[0].url, "https://cdn.example/dark-ep2-still.jpg");
    }

    #[test]
    fn merges_continue_watching_first_then_deduplicated_bookmarks_capped_at_8() {
        let cw1 = sample_series_progress("nf", "show-1", "ep-1", "Dark", "S1 E2", 600_000, 3_000_000, 1000);
        let mut bookmarks = vec![
            sample_bookmark("nf", "show-1", "Dark Duplicate", 9999), // should deduplicate
        ];
        for i in 2..=12 {
            bookmarks.push(sample_bookmark("pv", &format!("bm-{i}"), &format!("Title {i}"), 100 + i as i64));
        }
        // Only downloads with `file_exists == true` count as offline.
        let missing_dl = sample_download("pv", "bm-12", "bm-12", "completed", false, 100.0);
        let valid_dl = sample_download("pv", "bm-11", "bm-11", "completed", true, 100.0);

        let (snap, _) = build_widget_snapshot(&[cw1], &bookmarks, &[missing_dl, valid_dl], 1_700_000_000);
        assert_eq!(snap.watchlist.len(), MAX_WATCHLIST_WIDGET_ITEMS);
        assert!(snap.watchlist[0].is_continue_watching);
        assert_eq!(snap.watchlist[0].title_id, "show-1");
        assert_eq!(snap.watchlist[0].subtitle, "S1 · E2 · 10:00");

        // Second item should be most recently added bookmark (`bm-12`), not duplicate `show-1`
        assert!(!snap.watchlist[1].is_continue_watching);
        assert_eq!(snap.watchlist[1].title_id, "bm-12");
        assert!(!snap.watchlist[1].is_offline);
        assert_eq!(snap.watchlist[1].subtitle, "Prime Video · 2024 · Series");

        // Third item `bm-11` has completed download with `file_exists == true`
        assert_eq!(snap.watchlist[2].title_id, "bm-11");
        assert!(snap.watchlist[2].is_offline);
        assert_eq!(snap.quick_bar.completed_download_count, 1);
    }

    #[test]
    fn snapshot_signature_ignores_download_progress_ticks_and_sub_percent_ticks() {
        let cw_a = sample_movie_progress("nf", "m1", "Dune", 421_000, 1_000_000, 100);
        let cw_b = sample_movie_progress("nf", "m1", "Dune", 423_000, 1_000_000, 200);
        let cw_c = sample_movie_progress("nf", "m1", "Dune", 435_000, 1_000_000, 300);

        let dl_tick_1 = sample_download("nf", "m2", "m2", "downloading", false, 12.4);
        let dl_tick_2 = sample_download("nf", "m2", "m2", "downloading", false, 58.9);
        let dl_done = sample_download("nf", "m2", "m2", "completed", true, 100.0);

        let sig_a = snapshot_signature(&[cw_a.clone()], &[], &[dl_tick_1]);
        let sig_b = snapshot_signature(&[cw_b], &[], &[dl_tick_2]);
        assert_eq!(sig_a, sig_b, "sub-percent + active download ticks must keep signature stable");

        let sig_c = snapshot_signature(&[cw_c], &[], &[]);
        assert_ne!(sig_a, sig_c, "integer percentage change must change signature");

        let sig_done = snapshot_signature(&[cw_a], &[], &[dl_done]);
        assert_ne!(sig_a, sig_done, "download completion must change signature");
    }

    #[test]
    fn snapshot_signature_changes_when_minute_label_changes_within_same_percent() {
        // 1% of a very long title spans many minutes; the "Xm left" label must still refresh.
        let early = sample_movie_progress("nf", "m1", "Dune", 600_000, 100_000_000, 100);
        let same_minute = sample_movie_progress("nf", "m1", "Dune", 630_000, 100_000_000, 150);
        let next_minute = sample_movie_progress("nf", "m1", "Dune", 661_000, 100_000_000, 200);

        let sig_early = snapshot_signature(&[early], &[], &[]);
        assert_eq!(
            sig_early,
            snapshot_signature(&[same_minute], &[], &[]),
            "sub-minute ticks must keep signature stable"
        );
        assert_ne!(
            sig_early,
            snapshot_signature(&[next_minute], &[], &[]),
            "whole-minute change must change signature"
        );
    }

    #[test]
    fn parses_valid_and_rejects_invalid_widget_urls() {
        assert_eq!(
            parse_widget_url("mirror://tab/home"),
            Some(WidgetActionPayload::OpenTab { tab: "home".into() })
        );
        assert_eq!(
            parse_widget_url("MIRROR://tab/DOWNLOADS"),
            Some(WidgetActionPayload::OpenTab {
                tab: "downloads".into()
            })
        );
        assert_eq!(
            parse_widget_url("mirror://tab/search"),
            Some(WidgetActionPayload::OpenTab {
                tab: "search".into()
            })
        );
        assert_eq!(
            parse_widget_url("mirror://tab/settings"),
            Some(WidgetActionPayload::OpenTab {
                tab: "settings".into()
            })
        );
        assert_eq!(
            parse_widget_url("mirror://detail/nf/80100172"),
            Some(WidgetActionPayload::OpenDetail {
                ott: "nf".into(),
                title_id: "80100172".into(),
            })
        );
        assert_eq!(
            parse_widget_url("mirror://resume/PV/show%20id%2F1"),
            Some(WidgetActionPayload::ResumeItem {
                ott: "pv".into(),
                title_id: "show id/1".into(),
            })
        );
        assert_eq!(
            parse_widget_url("mirror://detail/hs/12345"),
            Some(WidgetActionPayload::OpenDetail {
                ott: "hs".into(),
                title_id: "12345".into(),
            })
        );
        assert_eq!(
            parse_widget_url("mirror://resume-latest"),
            Some(WidgetActionPayload::ResumeLatest)
        );
        assert_eq!(
            parse_widget_url("mirror://resume-latest/"),
            Some(WidgetActionPayload::ResumeLatest)
        );

        // Malformed / invalid inputs
        for invalid in [
            "",
            "https://example.com/tab/home",
            "mirror://tab/unknown",
            "mirror://tab/home/extra",
            "mirror://detail/hbo/123",
            "mirror://detail/nf/",
            "mirror://detail/nf/%20%20",
            "mirror://detail/nf/123/extra",
            "mirror://resume/bad/123",
            "mirror://resume/nf/%ZZ",
            "mirror://resume-latest/extra",
            "mirror://unknown/foo",
        ] {
            assert_eq!(parse_widget_url(invalid), None, "expected None for {invalid}");
        }
    }

    #[test]
    fn action_queue_assigns_monotonic_ids_and_takes_once() {
        let queue = WidgetActionQueue::new();
        assert_eq!(queue.take_pending(), None);

        let first = queue.enqueue(WidgetActionPayload::OpenTab {
            tab: "search".into(),
        });
        assert_eq!(first.id, 1);

        let second = queue.enqueue(WidgetActionPayload::ResumeLatest);
        assert_eq!(second.id, 2);

        assert_eq!(queue.take_pending(), Some(second));
        assert_eq!(queue.take_pending(), None);
    }

    #[test]
    fn event_filter_triggers_only_on_progress_updated_or_completed_download() {
        assert!(should_trigger_widget_sync_for_event(
            EVENT_PROGRESS_UPDATED,
            &serde_json::json!({})
        ));
        assert!(should_trigger_widget_sync_for_event(
            EVENT_DOWNLOAD_UPDATED,
            &serde_json::json!({"status": "completed"})
        ));
        assert!(!should_trigger_widget_sync_for_event(
            EVENT_DOWNLOAD_UPDATED,
            &serde_json::json!({"status": "downloading", "progress": 50.0})
        ));
        assert!(!should_trigger_widget_sync_for_event(
            "proxy-no-token",
            &serde_json::json!({})
        ));
    }

    #[test]
    fn rendered_signature_tracks_exact_subtitles_and_ready_artwork_while_structural_ignores_ticks() {
        let at_30_05 = sample_movie_progress("nf", "m1", "Dune", 1_805_000, 7_200_000, 100);
        let at_30_45 = sample_movie_progress("nf", "m1", "Dune", 1_845_000, 7_200_000, 200);
        let other = sample_movie_progress("pv", "m2", "Arrival", 600_000, 6_000_000, 300);

        let (snap_a, art_a) = build_widget_snapshot(&[at_30_05], &[], &[], 1_700_000_000);
        let (snap_b, _) = build_widget_snapshot(&[at_30_45], &[], &[], 1_700_000_040);
        let (snap_other, _) = build_widget_snapshot(&[other], &[], &[], 1_700_000_100);

        let art_file = art_a[0].file_name.clone();
        assert_ne!(
            rendered_snapshot_signature(&snap_a, &[art_file.clone()]),
            rendered_snapshot_signature(&snap_b, &[art_file.clone()]),
            "pause/close timestamp changes within same minute must change rendered signature"
        );
        assert_ne!(
            rendered_snapshot_signature(&snap_a, &[]),
            rendered_snapshot_signature(&snap_a, &[art_file]),
            "newly cached artwork file must change rendered signature"
        );
        assert_eq!(
            structural_snapshot_signature(&snap_a),
            structural_snapshot_signature(&snap_b),
            "same-title progress ticks must keep structural signature stable"
        );
        assert_ne!(
            structural_snapshot_signature(&snap_a),
            structural_snapshot_signature(&snap_other),
            "different active title must change structural signature"
        );
    }

    #[test]
    fn continue_watching_variant_preserves_short_newly_started_series_episode() {
        let just_started_ep2 =
            sample_series_progress("nf", "dark", "ep-2", "Dark", "S1 E2", 2_000, 3_000_000, 900);
        let (raw_snap, _) =
            build_widget_snapshot(&[just_started_ep2.clone()], &[], &[], 1_700_000_000);
        assert!(raw_snap.continue_watching.is_none());

        let (cw_snap, _) = build_widget_snapshot_from_continue_watching(
            &[just_started_ep2],
            &[],
            &[],
            1_700_000_000,
        );
        let cw = cw_snap.continue_watching.expect("short next episode kept");
        assert_eq!(cw.title_id, "dark");
        assert_eq!(cw.subtitle, "S1 · E2 · 00:02");
    }

    #[test]
    fn widget_snapshot_and_action_serialize_as_expected_camel_case_json() {
        let envelope = WidgetActionEnvelope {
            id: 42,
            action: WidgetActionPayload::ResumeItem {
                ott: "nf".into(),
                title_id: "80100172".into(),
            },
        };
        let val = serde_json::to_value(&envelope).unwrap();
        assert_eq!(val["id"], 42);
        assert_eq!(val["action"]["kind"], "resumeItem");
        assert_eq!(val["action"]["ott"], "nf");
        assert_eq!(val["action"]["titleId"], "80100172");
    }

    #[tokio::test]
    async fn await_with_timeout_releases_lock_when_publish_stalls() {
        let lock = Arc::new(tokio::sync::Mutex::new(()));
        let guard = lock.lock().await;
        let err = await_with_timeout(
            Duration::from_millis(25),
            "widget snapshot sync",
            async {
                std::future::pending::<Result<(), &'static str>>().await
            },
        )
        .await
        .expect_err("stalled publish must time out");
        assert!(err.contains("timed out"));
        drop(guard);

        let ok = await_with_timeout(
            Duration::from_millis(250),
            "widget snapshot sync",
            async { Ok::<_, &'static str>(7usize) },
        )
        .await
        .expect("fast publish must succeed");
        assert_eq!(ok, 7);
        assert!(lock.try_lock().is_ok());
    }
}
