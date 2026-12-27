//! Playback resume resolution, Up Next episode progression, and Continue Watching
//! visibility semantics (ported from Android `WatchProgressLogic.kt` and
//! `PlaybackResumeResolver.kt`).

use std::collections::{HashMap, HashSet};
use std::future::Future;
use std::pin::Pin;
use std::sync::{Arc, Mutex, OnceLock};

use regex::Regex;
use serde::{Deserialize, Serialize};

use crate::anime::AnimeService;
use crate::db::{AppDb, DbError, WatchProgress};
use crate::events::{emit_typed, EventSink};
use crate::netmirror::{
    Episode, EpisodePage, NetMirrorClient, NetMirrorError, Ott, Season, TitleDetail,
};
use crate::tracks::{format_time_ms, is_completed_ms};

/// Event emitted when background Up Next / series-finished resolution updates watch progress.
pub const EVENT_PROGRESS_UPDATED: &str = "progress-updated";

pub type BoxFuture<'a, T> = Pin<Box<dyn Future<Output = T> + Send + 'a>>;

/// Minimal episode/catalog source abstraction so Up Next resolution works with
/// both the live `NetMirrorClient` and deterministic in-memory mocks in tests.
pub trait EpisodeCatalogSource: Send + Sync {
    fn fetch_title<'a>(
        &'a self,
        ott: Ott,
        title_id: &'a str,
    ) -> BoxFuture<'a, Result<TitleDetail, NetMirrorError>>;

    fn fetch_season<'a>(
        &'a self,
        ott: Ott,
        season_id: &'a str,
        page: i32,
    ) -> BoxFuture<'a, Result<EpisodePage, NetMirrorError>>;
}

impl EpisodeCatalogSource for NetMirrorClient {
    fn fetch_title<'a>(
        &'a self,
        ott: Ott,
        title_id: &'a str,
    ) -> BoxFuture<'a, Result<TitleDetail, NetMirrorError>> {
        Box::pin(self.title(ott, title_id))
    }

    fn fetch_season<'a>(
        &'a self,
        ott: Ott,
        season_id: &'a str,
        page: i32,
    ) -> BoxFuture<'a, Result<EpisodePage, NetMirrorError>> {
        Box::pin(self.season(ott, season_id, page))
    }
}

/// Catalog source that consults SQLite's `catalog_cache` before hitting `NetMirrorClient` or `AnimeService`.
pub struct CachedEpisodeSource {
    client: Arc<NetMirrorClient>,
    db: Arc<AppDb>,
    anime: Option<Arc<AnimeService>>,
}

impl CachedEpisodeSource {
    pub fn new(client: Arc<NetMirrorClient>, db: Arc<AppDb>) -> Self {
        Self {
            client,
            db,
            anime: None,
        }
    }

    pub fn with_anime(
        client: Arc<NetMirrorClient>,
        db: Arc<AppDb>,
        anime: Arc<AnimeService>,
    ) -> Self {
        Self {
            client,
            db,
            anime: Some(anime),
        }
    }
}

impl EpisodeCatalogSource for CachedEpisodeSource {
    fn fetch_title<'a>(
        &'a self,
        ott: Ott,
        title_id: &'a str,
    ) -> BoxFuture<'a, Result<TitleDetail, NetMirrorError>> {
        Box::pin(async move {
            let cache_key = format!("title:{}:{}", ott.as_str(), title_id);
            if let Ok(Some(raw)) = self.db.get_catalog_cache(&cache_key) {
                if let Ok(detail) = serde_json::from_str::<TitleDetail>(&raw) {
                    return Ok(detail);
                }
            }
            let fresh = if ott.is_anime() {
                let Some(anime) = &self.anime else {
                    return Err(NetMirrorError::InvalidOtt("anime".into()));
                };
                anime
                    .title(title_id)
                    .await
                    .map_err(|e| NetMirrorError::Upstream(e.to_string()))?
            } else {
                self.client.title(ott, title_id).await?
            };
            if let Ok(json) = serde_json::to_string(&fresh) {
                let _ = self.db.set_catalog_cache(&cache_key, &json, 1800);
            }
            Ok(fresh)
        })
    }

    fn fetch_season<'a>(
        &'a self,
        ott: Ott,
        season_id: &'a str,
        page: i32,
    ) -> BoxFuture<'a, Result<EpisodePage, NetMirrorError>> {
        Box::pin(async move {
            if ott.is_anime() {
                let Some(anime) = &self.anime else {
                    return Err(NetMirrorError::InvalidOtt("anime".into()));
                };
                anime
                    .season(season_id, page)
                    .await
                    .map_err(|e| NetMirrorError::Upstream(e.to_string()))
            } else {
                self.client.season(ott, season_id, page).await
            }
        })
    }
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct NextEpisodeRef {
    pub content_id: String,
    pub season_id: String,
    pub season_num: i32,
    pub episode_num: i32,
    pub episode_title: String,
    pub still_url: String,
}

#[derive(Debug, Clone, PartialEq)]
pub enum NextEpisodeResolution {
    Next {
        next: NextEpisodeRef,
        queue: Vec<Episode>,
    },
    SeriesFinished,
    Unknown,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WatchHistoryEntry {
    pub ott: String,
    pub title_id: String,
    pub title: String,
    pub is_series: bool,
    pub poster: String,
    pub backdrop: String,
    pub last_content_id: String,
    pub last_season_id: String,
    pub last_season_num: i32,
    pub last_episode_num: i32,
    pub last_episode_title: String,
    pub position_ms: i64,
    pub duration_ms: i64,
    pub updated_at: i64,
    pub next_content_id: String,
    pub next_season_id: String,
    pub next_season_num: i32,
    pub next_episode_num: i32,
    pub next_episode_title: String,
    pub next_still_url: String,
    pub series_finished: bool,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct EpisodeProgressEntry {
    pub ott: String,
    pub title_id: String,
    pub episode_id: String,
    pub season_id: String,
    pub season_num: i32,
    pub episode_num: i32,
    pub episode_title: String,
    pub still_url: String,
    pub position_ms: i64,
    pub duration_ms: i64,
    pub updated_at: i64,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SeriesPrimaryCta {
    pub label: String,
    pub content_id: String,
    pub season_id: String,
    pub season_num: i32,
    pub episode_num: i32,
    pub episode_title: String,
    pub still_url: String,
    pub start_position_ms: i64,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PlaybackLaunchTarget {
    pub content_id: String,
    pub season_id: String,
    pub season_num: i32,
    pub episode_num: i32,
    pub episode_title: String,
    pub still_url: String,
    pub start_position_ms: i64,
    pub is_series: bool,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SavedPlaybackState {
    pub content_id: String,
    pub season_id: String,
    pub season_num: i32,
    pub episode_num: i32,
    pub episode_title: String,
    pub still_url: String,
    pub position_ms: i64,
    pub saved_at_ms: i64,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ResolvedPlaybackTarget {
    pub content_id: String,
    pub season_id: String,
    pub season_num: i32,
    pub episode_num: i32,
    pub episode_title: String,
    pub still_url: String,
    pub start_position_ms: i64,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ResolveResumeRequest {
    pub ott: String,
    pub title_id: String,
    #[serde(default)]
    pub is_restoring_instance: bool,
    #[serde(default)]
    pub is_offline: bool,
    pub intent_target: PlaybackLaunchTarget,
    #[serde(default)]
    pub saved_state: Option<SavedPlaybackState>,
    #[serde(default)]
    pub fallback_still_url: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ResolveSeriesCtaRequest {
    pub ott: String,
    pub title_id: String,
    #[serde(default)]
    pub selected_season: Option<Season>,
    #[serde(default)]
    pub episodes: Vec<Episode>,
    #[serde(default)]
    pub default_still_url: String,
}

fn season_num_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?i)\bS(\d+)").expect("valid season regex"))
}

fn episode_num_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?i)\bE(\d+)").expect("valid episode regex"))
}

/// Parses `(season_num, episode_num)` from labels like `"S2 E6"`, `"S2 · E6"`, `"S01E03"`, or `"E4"`.
pub fn parse_ep_label_numbers(ep_label: &str) -> (i32, i32) {
    let trimmed = ep_label.trim();
    if trimmed.is_empty() {
        return (0, 0);
    }
    let s_num = season_num_regex()
        .captures(trimmed)
        .and_then(|c| c.get(1))
        .and_then(|m| m.as_str().parse::<i32>().ok())
        .unwrap_or(0);
    let e_num = episode_num_regex()
        .captures(trimmed)
        .and_then(|c| c.get(1))
        .and_then(|m| m.as_str().parse::<i32>().ok())
        .or_else(|| {
            // Handle compact "S1E4" where E is not preceded by a word boundary
            let lower = trimmed.to_ascii_lowercase();
            let pos = lower.rfind('e')?;
            let digits: String = lower[pos + 1..]
                .chars()
                .take_while(|ch| ch.is_ascii_digit())
                .collect();
            digits.parse::<i32>().ok()
        })
        .unwrap_or(0);
    (s_num, e_num)
}

fn normalize_epoch_ms(ts: i64) -> i64 {
    if ts <= 0 {
        0
    } else if ts < 10_000_000_000 {
        ts.saturating_mul(1000)
    } else {
        ts
    }
}

fn normalized_ms_for_completion(row: &WatchProgress) -> (i64, i64) {
    let pos_ms = row.resolved_position_ms().max(0);
    let dur_ms = row.resolved_duration_ms().max(0);
    if row.completed && !is_completed_ms(pos_ms, dur_ms) {
        let synthetic_dur = dur_ms.max(pos_ms).max(1_000);
        (synthetic_dur, synthetic_dur)
    } else {
        (pos_ms, dur_ms)
    }
}

/// Converts a SQLite `WatchProgress` row into a `WatchHistoryEntry` for `resume.rs` logic.
pub fn watch_progress_to_history_entry(row: &WatchProgress) -> WatchHistoryEntry {
    let (s_num, e_num) = parse_ep_label_numbers(&row.ep_label);
    let (position_ms, duration_ms) = normalized_ms_for_completion(row);
    WatchHistoryEntry {
        ott: row.ott.clone(),
        title_id: row.title_id.clone(),
        title: row.title.clone(),
        is_series: row.is_series(),
        poster: row.poster.clone(),
        backdrop: row.backdrop.clone(),
        last_content_id: row.content_id.clone(),
        last_season_id: row.season_id.clone(),
        last_season_num: s_num,
        last_episode_num: e_num,
        last_episode_title: row.ep_title.clone(),
        position_ms,
        duration_ms,
        updated_at: normalize_epoch_ms(row.updated_at),
        next_content_id: row.next_content_id.clone(),
        next_season_id: row.next_season_id.clone(),
        next_season_num: row.next_season_num,
        next_episode_num: row.next_episode_num,
        next_episode_title: row.next_episode_title.clone(),
        next_still_url: row.next_still_url.clone(),
        series_finished: row.series_finished,
    }
}

/// Converts a SQLite `WatchProgress` row into an `EpisodeProgressEntry`.
pub fn watch_progress_to_episode_entry(row: &WatchProgress) -> EpisodeProgressEntry {
    let (s_num, e_num) = parse_ep_label_numbers(&row.ep_label);
    let (position_ms, duration_ms) = normalized_ms_for_completion(row);
    EpisodeProgressEntry {
        ott: row.ott.clone(),
        title_id: row.title_id.clone(),
        episode_id: row.content_id.clone(),
        season_id: row.season_id.clone(),
        season_num: s_num,
        episode_num: e_num,
        episode_title: row.ep_title.clone(),
        still_url: row.backdrop.clone(),
        position_ms,
        duration_ms,
        updated_at: normalize_epoch_ms(row.updated_at),
    }
}

/// Determines whether a watch-history entry should appear in Continue Watching:
/// - Movies remain visible until completed.
/// - Series remain visible mid-episode AND after completing an episode (to surface "Up next"),
///   leaving Continue Watching only once `series_finished` is true.
pub fn is_continue_watching_visible(entry: &WatchHistoryEntry) -> bool {
    let completed = is_completed_ms(entry.position_ms, entry.duration_ms);
    if !entry.is_series {
        return !completed;
    }
    if !completed {
        return true;
    }
    !entry.series_finished
}

/// Applies the shared Continue Watching visibility rules to a SQLite `WatchProgress` row:
/// - Completed movies are hidden.
/// - Finished series (`series_finished`) are hidden.
/// - Completed series episodes are visible only once a next episode has been resolved ("Up Next").
/// - In-progress titles require at least 5s watched (or an explicitly queued Up Next row).
pub fn is_progress_continue_watching_visible(row: &WatchProgress) -> bool {
    let entry = watch_progress_to_history_entry(row);
    if !is_continue_watching_visible(&entry) {
        return false;
    }
    let pos_ms = row.resolved_position_ms().max(0);
    let dur_ms = row.resolved_duration_ms().max(0);
    let completed = row.completed || is_completed_ms(pos_ms, dur_ms);
    if completed {
        !row.next_content_id.trim().is_empty()
    } else {
        let is_up_next_queued = pos_ms == 0 && dur_ms == 0 && !row.ep_label.is_empty();
        pos_ms >= 5_000 || is_up_next_queued
    }
}

/// Finds the episode immediately following `current_content_id` / `current_episode_num`.
pub fn find_next_episode_in_list(
    episodes: &[Episode],
    current_content_id: &str,
    current_episode_num: i32,
) -> Option<Episode> {
    if episodes.is_empty() {
        return None;
    }
    if !current_content_id.is_empty() {
        if let Some(idx) = episodes.iter().position(|e| e.id == current_content_id) {
            return episodes.get(idx + 1).cloned();
        }
    }
    if current_episode_num > 0 {
        return episodes
            .iter()
            .find(|e| e.num > current_episode_num)
            .cloned();
    }
    None
}

/// Resolves the next episode after a watched episode across pagination boundaries and seasons.
pub async fn resolve_next_episode_from_api(
    api: &NetMirrorClient,
    ott: Ott,
    title_id: &str,
    last_season_id: &str,
    last_season_num: i32,
    last_content_id: &str,
    last_episode_num: i32,
) -> NextEpisodeResolution {
    resolve_next_episode_from_source(
        api,
        ott,
        title_id,
        last_season_id,
        last_season_num,
        last_content_id,
        last_episode_num,
    )
    .await
}

/// Resolves the next episode using any `EpisodeCatalogSource` (live API or test mock).
pub async fn resolve_next_episode_from_source(
    source: &dyn EpisodeCatalogSource,
    ott: Ott,
    title_id: &str,
    last_season_id: &str,
    last_season_num: i32,
    last_content_id: &str,
    last_episode_num: i32,
) -> NextEpisodeResolution {
    let Ok(detail) = source.fetch_title(ott, title_id).await else {
        return NextEpisodeResolution::Unknown;
    };
    if detail.kind != "series" || detail.seasons.is_empty() {
        return NextEpisodeResolution::Unknown;
    }

    let mut ordered_seasons = detail.seasons.clone();
    ordered_seasons.sort_by_key(|s| s.number);

    let current_season_idx = if !last_season_id.is_empty() {
        ordered_seasons
            .iter()
            .position(|s| {
                s.id == last_season_id
                    || s.editions.iter().any(|ed| ed.id == last_season_id)
            })
            .or_else(|| {
                if last_season_num > 0 {
                    ordered_seasons
                        .iter()
                        .position(|s| s.number == last_season_num)
                } else {
                    None
                }
            })
    } else if last_season_num > 0 {
        ordered_seasons
            .iter()
            .position(|s| s.number == last_season_num)
    } else {
        None
    };

    let Some(current_season_idx) = current_season_idx else {
        return NextEpisodeResolution::Unknown;
    };

    let current_season = &ordered_seasons[current_season_idx];
    // Preserve audio edition (e.g. "<id>:dub") when advancing anime episodes.
    let active_edition_code = current_season
        .editions
        .iter()
        .find(|ed| ed.id == last_season_id)
        .map(|ed| ed.code.as_str());
    let current_season_fetch_id = if !last_season_id.is_empty() && active_edition_code.is_some() {
        last_season_id
    } else {
        current_season.id.as_str()
    };

    // Jump directly to the current anime episode, even past the sequential lookup limit.
    let start_page = if ott.is_anime() && last_episode_num > 0 {
        (last_episode_num - 1) / crate::anime::episodes::EPISODES_PER_PAGE + 1
    } else {
        1
    };
    let cached_page = detail.episodes.as_ref().filter(|_| {
        start_page == 1 && detail.season_id == current_season_fetch_id
    });
    let first_page = if let Some(page) = cached_page {
        page.clone()
    } else {
        let Ok(page) = source.fetch_season(ott, current_season_fetch_id, start_page).await else {
            return NextEpisodeResolution::Unknown;
        };
        page
    };

    let mut loaded = first_page.items;
    let mut next_page_num = first_page.next_page;
    let mut pages_fetched = 1usize;

    loop {
        if let Some(next_ep) = find_next_episode_in_list(&loaded, last_content_id, last_episode_num)
        {
            return NextEpisodeResolution::Next {
                next: NextEpisodeRef {
                    content_id: next_ep.id,
                    season_id: current_season_fetch_id.to_string(),
                    season_num: current_season.number,
                    episode_num: next_ep.num,
                    episode_title: next_ep.title,
                    still_url: next_ep.still,
                },
                queue: loaded,
            };
        }
        let Some(page_to_load) = next_page_num else {
            break;
        };
        if pages_fetched >= 10 {
            return NextEpisodeResolution::Unknown;
        }
        let Ok(page) = source
            .fetch_season(ott, current_season_fetch_id, page_to_load)
            .await
        else {
            return NextEpisodeResolution::Unknown;
        };
        if page.items.is_empty() {
            break;
        }
        loaded.extend(page.items);
        next_page_num = page.next_page;
        pages_fetched += 1;
    }

    let found_last_episode = !loaded.is_empty()
        && ((!last_content_id.is_empty() && loaded.iter().any(|e| e.id == last_content_id))
            || (last_episode_num > 0 && loaded.iter().any(|e| e.num == last_episode_num)));
    if !found_last_episode {
        return NextEpisodeResolution::Unknown;
    }

    let Some(next_season) = ordered_seasons.get(current_season_idx + 1) else {
        return NextEpisodeResolution::SeriesFinished;
    };

    let next_season_fetch_id = active_edition_code
        .and_then(|code| next_season.editions.iter().find(|ed| ed.code == code))
        .map(|ed| ed.id.as_str())
        .unwrap_or(next_season.id.as_str());

    let next_season_page = if detail.season_id == next_season_fetch_id {
        if let Some(ep_page) = detail.episodes {
            ep_page
        } else {
            let Ok(p) = source.fetch_season(ott, next_season_fetch_id, 1).await else {
                return NextEpisodeResolution::Unknown;
            };
            p
        }
    } else {
        let Ok(p) = source.fetch_season(ott, next_season_fetch_id, 1).await else {
            return NextEpisodeResolution::Unknown;
        };
        p
    };

    let Some(first_ep) = next_season_page.items.first().cloned() else {
        return NextEpisodeResolution::Unknown;
    };
    NextEpisodeResolution::Next {
        next: NextEpisodeRef {
            content_id: first_ep.id,
            season_id: next_season_fetch_id.to_string(),
            season_num: next_season.number,
            episode_num: first_ep.num,
            episode_title: first_ep.title,
            still_url: first_ep.still,
        },
        queue: next_season_page.items,
    }
}

/// Returns true when a persisted progress row represents a completed series episode
/// whose Up Next target (or `series_finished` state) has not yet been resolved.
pub fn should_resolve_next_episode(row: &WatchProgress) -> bool {
    if !row.is_series() || row.title_id.trim().is_empty() || row.content_id.trim().is_empty() {
        return false;
    }
    let pos_ms = row.resolved_position_ms().max(0);
    let dur_ms = row.resolved_duration_ms().max(0);
    let completed = row.completed || is_completed_ms(pos_ms, dur_ms);
    completed && row.next_content_id.trim().is_empty() && !row.series_finished
}

/// Resolves and persists the next episode (or `series_finished`) for a completed episode row.
pub async fn resolve_and_persist_next_episode(
    db: &AppDb,
    source: &dyn EpisodeCatalogSource,
    progress: &WatchProgress,
) -> NextEpisodeResolution {
    // Bind to the current viewer before the first await.
    let Ok(db) = db.pin() else {
        return NextEpisodeResolution::Unknown;
    };
    let Some(ott) = Ott::from_str_opt(&progress.ott) else {
        return NextEpisodeResolution::Unknown;
    };
    let (season_num, episode_num) = parse_ep_label_numbers(&progress.ep_label);
    let res = resolve_next_episode_from_source(
        source,
        ott,
        &progress.title_id,
        &progress.season_id,
        season_num,
        &progress.content_id,
        episode_num,
    )
    .await;

    // Guard against races where the episode was unmarked as watched while resolving
    if let Ok(Some(current)) = db.get_progress(&progress.ott, &progress.content_id) {
        let cur_completed = current.completed
            || is_completed_ms(
                current.resolved_position_ms().max(0),
                current.resolved_duration_ms().max(0),
            );
        if !cur_completed {
            return NextEpisodeResolution::Unknown;
        }
    }

    match &res {
        NextEpisodeResolution::Next { next, .. } => {
            let _ = db.save_next_episode(&progress.ott, &progress.content_id, next);
        }
        NextEpisodeResolution::SeriesFinished => {
            let _ = db.mark_series_finished(&progress.ott, &progress.content_id);
        }
        NextEpisodeResolution::Unknown => {}
    }
    res
}

/// Persists `progress` and awaits next-episode resolution when needed (useful in tests and
/// synchronous workflows).
pub async fn save_progress_and_resolve_next(
    db: &AppDb,
    source: &dyn EpisodeCatalogSource,
    progress: &WatchProgress,
) -> Result<Option<NextEpisodeResolution>, DbError> {
    let db = &db.pin()?;
    db.upsert_progress(progress)?;
    let saved = db
        .get_progress(&progress.ott, &progress.content_id)?
        .unwrap_or_else(|| progress.clone());
    if !should_resolve_next_episode(&saved) {
        return Ok(None);
    }
    Ok(Some(
        resolve_and_persist_next_episode(db, source, &saved).await,
    ))
}

/// Persists `progress` synchronously and, if it is a completed series episode without a
/// persisted Up Next target, spawns a deduplicated background task to resolve and save it.
/// Returns `Ok(true)` when a background resolution task was spawned.
pub fn save_progress_and_spawn_up_next<S: EpisodeCatalogSource + 'static>(
    db: Arc<AppDb>,
    source: Arc<S>,
    inflight: Arc<Mutex<HashSet<String>>>,
    events: Option<Arc<dyn EventSink>>,
    progress: &WatchProgress,
) -> Result<bool, DbError> {
    let db = Arc::new(db.pin()?);
    db.upsert_progress(progress)?;
    let saved = db
        .get_progress(&progress.ott, &progress.content_id)?
        .unwrap_or_else(|| progress.clone());
    if !should_resolve_next_episode(&saved) {
        return Ok(false);
    }

    let profile_id = db.profile_id().unwrap_or_default();
    let key = format!("{profile_id}:{}:{}", saved.ott, saved.content_id);
    if let Ok(mut guard) = inflight.lock() {
        if !guard.insert(key.clone()) {
            return Ok(false);
        }
    }

    tokio::spawn(async move {
        let res = resolve_and_persist_next_episode(&db, source.as_ref(), &saved).await;
        if let Ok(mut guard) = inflight.lock() {
            guard.remove(&key);
        }
        if !matches!(res, NextEpisodeResolution::Unknown) {
            if let Some(sink) = events {
                emit_typed(
                    sink.as_ref(),
                    EVENT_PROGRESS_UPDATED,
                    &serde_json::json!({
                        "ott": saved.ott,
                        "titleId": saved.title_id,
                        "contentId": saved.content_id,
                        "profileId": profile_id,
                    }),
                );
            }
        }
    });

    Ok(true)
}

/// Loads all episode pages of `season_id` needed to include `target_episode_id` and its follower.
pub async fn load_season_queue_containing(
    api: &NetMirrorClient,
    ott: Ott,
    season_id: &str,
    target_episode_id: &str,
) -> Vec<Episode> {
    if season_id.is_empty() {
        return Vec::new();
    }
    let Ok(first_page) = api.season(ott, season_id, 1).await else {
        return Vec::new();
    };
    let mut loaded = first_page.items;
    let mut next_page_num = first_page.next_page;
    let mut pages_fetched = 1usize;

    while let Some(page_num) = next_page_num {
        if pages_fetched >= 10 {
            break;
        }
        if let Some(idx) = loaded.iter().position(|e| e.id == target_episode_id) {
            if idx + 1 < loaded.len() {
                break;
            }
        }
        let Ok(page) = api.season(ott, season_id, page_num).await else {
            break;
        };
        if page.items.is_empty() {
            break;
        }
        loaded.extend(page.items);
        next_page_num = page.next_page;
        pages_fetched += 1;
    }
    loaded
}

fn format_cta_label(s_num: i32, e_num: i32, resume_pos_ms: i64) -> String {
    if resume_pos_ms > 0 {
        format!(
            "Resume S{s_num} · E{e_num} ({})",
            format_time_ms(resume_pos_ms)
        )
    } else {
        format!("Play S{s_num} · E{e_num}")
    }
}

fn non_empty_or(primary: &str, fallback: &str) -> String {
    if !primary.is_empty() {
        primary.to_string()
    } else {
        fallback.to_string()
    }
}

/// Computes the primary Play / Resume / Up Next CTA for a series detail screen.
pub fn resolve_series_primary_cta(
    selected_season: Option<&Season>,
    episodes: &[Episode],
    history_entry: Option<&WatchHistoryEntry>,
    episode_progress: &HashMap<String, EpisodeProgressEntry>,
    default_still_url: &str,
) -> Option<SeriesPrimaryCta> {
    if let Some(hist) = history_entry.filter(|h| h.is_series) {
        let completed = is_completed_ms(hist.position_ms, hist.duration_ms);
        if !completed && !hist.last_content_id.is_empty() {
            let s_num = hist.last_season_num.max(1);
            let e_num = hist.last_episode_num.max(1);
            let resume_pos = if hist.position_ms > 5_000 {
                hist.position_ms
            } else {
                0
            };
            return Some(SeriesPrimaryCta {
                label: format_cta_label(s_num, e_num, resume_pos),
                content_id: hist.last_content_id.clone(),
                season_id: hist.last_season_id.clone(),
                season_num: s_num,
                episode_num: e_num,
                episode_title: hist.last_episode_title.clone(),
                still_url: default_still_url.to_string(),
                start_position_ms: resume_pos,
            });
        }

        if completed {
            if !hist.next_content_id.is_empty() {
                let resume_pos = episode_progress
                    .get(&hist.next_content_id)
                    .filter(|p| {
                        p.position_ms > 5_000 && !is_completed_ms(p.position_ms, p.duration_ms)
                    })
                    .map(|p| p.position_ms)
                    .unwrap_or(0);
                let s_num = hist.next_season_num.max(1);
                let e_num = hist.next_episode_num.max(1);
                return Some(SeriesPrimaryCta {
                    label: format_cta_label(s_num, e_num, resume_pos),
                    content_id: hist.next_content_id.clone(),
                    season_id: hist.next_season_id.clone(),
                    season_num: s_num,
                    episode_num: e_num,
                    episode_title: hist.next_episode_title.clone(),
                    still_url: non_empty_or(&hist.next_still_url, default_still_url),
                    start_position_ms: resume_pos,
                });
            }

            if let Some(season) = selected_season.filter(|s| s.id == hist.last_season_id) {
                if let Some(next_ep) = find_next_episode_in_list(
                    episodes,
                    &hist.last_content_id,
                    hist.last_episode_num,
                ) {
                    let resume_pos = episode_progress
                        .get(&next_ep.id)
                        .filter(|p| {
                            p.position_ms > 5_000 && !is_completed_ms(p.position_ms, p.duration_ms)
                        })
                        .map(|p| p.position_ms)
                        .unwrap_or(0);
                    let s_num = season.number.max(1);
                    let e_num = next_ep.num.max(1);
                    return Some(SeriesPrimaryCta {
                        label: format_cta_label(s_num, e_num, resume_pos),
                        content_id: next_ep.id,
                        season_id: season.id.clone(),
                        season_num: s_num,
                        episode_num: e_num,
                        episode_title: next_ep.title,
                        still_url: non_empty_or(&next_ep.still, default_still_url),
                        start_position_ms: resume_pos,
                    });
                }
            }

            if hist.series_finished {
                if let Some(first) = episodes.first() {
                    let s_num = selected_season.map(|s| s.number.max(1)).unwrap_or(1);
                    let e_num = first.num.max(1);
                    return Some(SeriesPrimaryCta {
                        label: format!("Watch Again · S{s_num} · E{e_num}"),
                        content_id: first.id.clone(),
                        season_id: selected_season.map(|s| s.id.clone()).unwrap_or_default(),
                        season_num: s_num,
                        episode_num: e_num,
                        episode_title: first.title.clone(),
                        still_url: non_empty_or(&first.still, default_still_url),
                        start_position_ms: 0,
                    });
                }
            }
        }
    }

    if let Some(latest) = episode_progress.values().max_by_key(|p| p.updated_at) {
        let latest_completed = is_completed_ms(latest.position_ms, latest.duration_ms);
        if !latest_completed {
            let s_num = latest.season_num.max(1);
            let e_num = latest.episode_num.max(1);
            let resume_pos = if latest.position_ms > 5_000 {
                latest.position_ms
            } else {
                0
            };
            return Some(SeriesPrimaryCta {
                label: format_cta_label(s_num, e_num, resume_pos),
                content_id: latest.episode_id.clone(),
                season_id: latest.season_id.clone(),
                season_num: s_num,
                episode_num: e_num,
                episode_title: latest.episode_title.clone(),
                still_url: non_empty_or(&latest.still_url, default_still_url),
                start_position_ms: resume_pos,
            });
        } else if let Some(season) = selected_season.filter(|s| s.id == latest.season_id) {
            if let Some(next_ep) =
                find_next_episode_in_list(episodes, &latest.episode_id, latest.episode_num)
            {
                let s_num = season.number.max(1);
                let e_num = next_ep.num.max(1);
                return Some(SeriesPrimaryCta {
                    label: format!("Play S{s_num} · E{e_num}"),
                    content_id: next_ep.id,
                    season_id: season.id.clone(),
                    season_num: s_num,
                    episode_num: e_num,
                    episode_title: next_ep.title,
                    still_url: non_empty_or(&next_ep.still, default_still_url),
                    start_position_ms: 0,
                });
            }
        }
    }

    let first = episodes.first()?;
    let s_num = selected_season.map(|s| s.number.max(1)).unwrap_or(1);
    let e_num = first.num.max(1);
    let resume_pos = episode_progress
        .get(&first.id)
        .filter(|p| p.position_ms > 5_000 && !is_completed_ms(p.position_ms, p.duration_ms))
        .map(|p| p.position_ms)
        .unwrap_or(0);
    Some(SeriesPrimaryCta {
        label: format_cta_label(s_num, e_num, resume_pos),
        content_id: first.id.clone(),
        season_id: selected_season.map(|s| s.id.clone()).unwrap_or_default(),
        season_num: s_num,
        episode_num: e_num,
        episode_title: first.title.clone(),
        still_url: non_empty_or(&first.still, default_still_url),
        start_position_ms: resume_pos,
    })
}

#[derive(Debug, Clone, Copy)]
struct DbProgress {
    position_ms: i64,
    duration_ms: i64,
    updated_at: i64,
}

fn best_db_progress_for_content(
    content_id: &str,
    watch_history: Option<&WatchHistoryEntry>,
    episode_progress: Option<&EpisodeProgressEntry>,
) -> Option<DbProgress> {
    if content_id.trim().is_empty() {
        return None;
    }
    let ep_match = episode_progress
        .filter(|e| e.episode_id == content_id)
        .map(|e| DbProgress {
            position_ms: e.position_ms.max(0),
            duration_ms: e.duration_ms.max(0),
            updated_at: e.updated_at,
        });
    let hist_match = watch_history
        .filter(|h| h.last_content_id == content_id)
        .map(|h| DbProgress {
            position_ms: h.position_ms.max(0),
            duration_ms: h.duration_ms.max(0),
            updated_at: h.updated_at,
        });

    match (ep_match, hist_match) {
        (None, h) => h,
        (e, None) => e,
        (Some(e), Some(h)) => {
            if e.updated_at > h.updated_at {
                Some(e)
            } else if h.updated_at > e.updated_at {
                Some(h)
            } else if e.position_ms >= h.position_ms {
                Some(e)
            } else {
                Some(h)
            }
        }
    }
}

/// Deterministic resolver for deciding which episode and millisecond timestamp a player
/// should start at across both fresh launches and process/session restoration.
pub fn resolve_playback_resume(
    is_restoring_instance: bool,
    intent_target: &PlaybackLaunchTarget,
    saved_state: Option<&SavedPlaybackState>,
    watch_history: Option<&WatchHistoryEntry>,
    episode_progress: Option<&EpisodeProgressEntry>,
    fallback_still_url: &str,
) -> ResolvedPlaybackTarget {
    if !is_restoring_instance {
        let intent_pos = intent_target.start_position_ms.max(0);
        let resolved_pos = if intent_pos > 0 {
            match best_db_progress_for_content(
                &intent_target.content_id,
                watch_history,
                episode_progress,
            ) {
                Some(db_match)
                    if !is_completed_ms(db_match.position_ms, db_match.duration_ms)
                        && db_match.position_ms > intent_pos =>
                {
                    db_match.position_ms
                }
                _ => intent_pos,
            }
        } else {
            0
        };
        return ResolvedPlaybackTarget {
            content_id: intent_target.content_id.clone(),
            season_id: intent_target.season_id.clone(),
            season_num: intent_target.season_num,
            episode_num: intent_target.episode_num,
            episode_title: intent_target.episode_title.clone(),
            still_url: intent_target.still_url.clone(),
            start_position_ms: resolved_pos,
        };
    }

    let valid_saved = saved_state.filter(|s| !s.content_id.trim().is_empty());
    let mut base = if let Some(s) = valid_saved {
        ResolvedPlaybackTarget {
            content_id: s.content_id.clone(),
            season_id: s.season_id.clone(),
            season_num: s.season_num,
            episode_num: s.episode_num,
            episode_title: s.episode_title.clone(),
            still_url: if s.still_url.trim().is_empty() {
                fallback_still_url.to_string()
            } else {
                s.still_url.clone()
            },
            start_position_ms: s.position_ms.max(0),
        }
    } else {
        ResolvedPlaybackTarget {
            content_id: intent_target.content_id.clone(),
            season_id: intent_target.season_id.clone(),
            season_num: intent_target.season_num,
            episode_num: intent_target.episode_num,
            episode_title: intent_target.episode_title.clone(),
            still_url: if intent_target.still_url.trim().is_empty() {
                fallback_still_url.to_string()
            } else {
                intent_target.still_url.clone()
            },
            start_position_ms: intent_target.start_position_ms.max(0),
        }
    };

    let has_saved = valid_saved.is_some();
    let saved_at_ms = valid_saved.map(|s| s.saved_at_ms).unwrap_or(0);

    if intent_target.is_series {
        if let Some(hist) = watch_history {
            if hist.is_series
                && !hist.last_content_id.trim().is_empty()
                && hist.last_content_id != base.content_id
                && (!has_saved || hist.updated_at > saved_at_ms)
            {
                let db_pos = hist.position_ms.max(0);
                let db_dur = hist.duration_ms.max(0);
                if !is_completed_ms(db_pos, db_dur) {
                    let ep_still = episode_progress
                        .filter(|e| e.episode_id == hist.last_content_id)
                        .map(|e| e.still_url.as_str())
                        .unwrap_or("");
                    return ResolvedPlaybackTarget {
                        content_id: hist.last_content_id.clone(),
                        season_id: hist.last_season_id.clone(),
                        season_num: hist.last_season_num,
                        episode_num: hist.last_episode_num,
                        episode_title: hist.last_episode_title.clone(),
                        still_url: if ep_still.trim().is_empty() {
                            fallback_still_url.to_string()
                        } else {
                            ep_still.to_string()
                        },
                        start_position_ms: db_pos,
                    };
                } else if !hist.next_content_id.trim().is_empty() {
                    return ResolvedPlaybackTarget {
                        content_id: hist.next_content_id.clone(),
                        season_id: hist.next_season_id.clone(),
                        season_num: hist.next_season_num,
                        episode_num: hist.next_episode_num,
                        episode_title: hist.next_episode_title.clone(),
                        still_url: if hist.next_still_url.trim().is_empty() {
                            fallback_still_url.to_string()
                        } else {
                            hist.next_still_url.clone()
                        },
                        start_position_ms: 0,
                    };
                }
            }
        }
    }

    if let Some(db_match) =
        best_db_progress_for_content(&base.content_id, watch_history, episode_progress)
    {
        if !is_completed_ms(db_match.position_ms, db_match.duration_ms) {
            let db_pos = db_match.position_ms;
            let base_pos = base.start_position_ms;
            base.start_position_ms = if !has_saved {
                if db_pos > 0 {
                    db_pos
                } else {
                    base_pos
                }
            } else if db_match.updated_at > saved_at_ms
                || (db_match.updated_at == saved_at_ms && db_pos > base_pos)
                || (base_pos <= 0 && db_pos > 0)
            {
                db_pos
            } else {
                base_pos
            };
        }
    }

    base
}

/// Resolves the resume position for launching an offline downloaded movie or series episode.
pub fn resolve_downloaded_start_position_ms(
    is_series: bool,
    content_id: &str,
    watch_history: Option<&WatchHistoryEntry>,
    episode_progress: Option<&EpisodeProgressEntry>,
) -> i64 {
    if is_series {
        let Some(db_match) =
            best_db_progress_for_content(content_id, watch_history, episode_progress)
        else {
            return 0;
        };
        return if !is_completed_ms(db_match.position_ms, db_match.duration_ms) {
            db_match.position_ms
        } else {
            0
        };
    }
    let Some(hist) = watch_history else {
        return 0;
    };
    let pos = hist.position_ms.max(0);
    if !is_completed_ms(pos, hist.duration_ms.max(0)) {
        pos
    } else {
        0
    }
}

/// Resolves the authoritative playback target and start position against SQLite progress.
pub fn resolve_resume_target_from_db(
    db: &AppDb,
    req: &ResolveResumeRequest,
) -> Result<ResolvedPlaybackTarget, DbError> {
    let progress_map = db.title_progress(&req.ott, &req.title_id)?;
    let latest_history = progress_map.values().max_by_key(|p| p.updated_at).map(|p| {
        let mut h = watch_progress_to_history_entry(p);
        if req.intent_target.is_series {
            h.is_series = true;
        }
        h
    });

    let candidate_ep_id = if req.is_restoring_instance {
        let saved_id = req
            .saved_state
            .as_ref()
            .map(|s| s.content_id.trim())
            .filter(|s| !s.is_empty());
        let saved_at = req.saved_state.as_ref().map(|s| s.saved_at_ms).unwrap_or(0);
        if req.intent_target.is_series {
            if let Some(hist) = latest_history.as_ref() {
                if !hist.last_content_id.trim().is_empty()
                    && (saved_id.is_none() || hist.updated_at > saved_at)
                {
                    hist.last_content_id.as_str()
                } else {
                    saved_id.unwrap_or(&req.intent_target.content_id)
                }
            } else {
                saved_id.unwrap_or(&req.intent_target.content_id)
            }
        } else {
            saved_id.unwrap_or(&req.intent_target.content_id)
        }
    } else {
        req.intent_target.content_id.as_str()
    };

    let episode_progress = progress_map
        .get(candidate_ep_id)
        .map(watch_progress_to_episode_entry);

    let fallback_still = if req.fallback_still_url.trim().is_empty() {
        req.intent_target.still_url.as_str()
    } else {
        req.fallback_still_url.as_str()
    };

    if req.is_offline && !req.is_restoring_instance {
        let start_position_ms = resolve_downloaded_start_position_ms(
            req.intent_target.is_series,
            &req.intent_target.content_id,
            latest_history.as_ref(),
            episode_progress.as_ref(),
        );
        return Ok(ResolvedPlaybackTarget {
            content_id: req.intent_target.content_id.clone(),
            season_id: req.intent_target.season_id.clone(),
            season_num: req.intent_target.season_num,
            episode_num: req.intent_target.episode_num,
            episode_title: req.intent_target.episode_title.clone(),
            still_url: if req.intent_target.still_url.trim().is_empty() {
                fallback_still.to_string()
            } else {
                req.intent_target.still_url.clone()
            },
            start_position_ms,
        });
    }

    Ok(resolve_playback_resume(
        req.is_restoring_instance,
        &req.intent_target,
        req.saved_state.as_ref(),
        latest_history.as_ref(),
        episode_progress.as_ref(),
        fallback_still,
    ))
}

/// Computes the primary Play / Resume / Up Next CTA for a series directly from SQLite progress.
pub fn resolve_series_primary_cta_from_db(
    db: &AppDb,
    req: &ResolveSeriesCtaRequest,
) -> Result<Option<SeriesPrimaryCta>, DbError> {
    let progress_map = db.title_progress(&req.ott, &req.title_id)?;
    let history_entry = progress_map.values().max_by_key(|p| p.updated_at).map(|p| {
        let mut h = watch_progress_to_history_entry(p);
        h.is_series = true;
        h
    });
    let episode_progress: HashMap<String, EpisodeProgressEntry> = progress_map
        .iter()
        .map(|(k, v)| (k.clone(), watch_progress_to_episode_entry(v)))
        .collect();

    Ok(resolve_series_primary_cta(
        req.selected_season.as_ref(),
        &req.episodes,
        history_entry.as_ref(),
        &episode_progress,
        &req.default_still_url,
    ))
}

#[cfg(test)]
mod tests {
    use super::*;
    use axum::extract::Query;
    use axum::routing::get;
    use axum::Router;
    use std::net::SocketAddr;
    use tokio::net::TcpListener;

    fn sample_season() -> Season {
        Season {
            id: "s2".into(),
            number: 2,
            label: "Season 2".into(),
            episodes: 8,
            editions: Vec::new(),
        }
    }

    fn sample_episodes() -> Vec<Episode> {
        (1..=8)
            .map(|n| Episode {
                id: format!("s2_e{n}"),
                num: n,
                title: format!("Episode {n}"),
                desc: String::new(),
                runtime: "45m".into(),
                still: format!("https://img/s2_e{n}.jpg"),
            })
            .collect()
    }

    fn movie_history(pos_ms: i64, dur_ms: i64, updated_at: i64) -> WatchHistoryEntry {
        WatchHistoryEntry {
            ott: "nf".into(),
            title_id: "mov_1".into(),
            title: "Sample Movie".into(),
            is_series: false,
            last_content_id: "mov_1".into(),
            position_ms: pos_ms,
            duration_ms: dur_ms,
            updated_at,
            ..Default::default()
        }
    }

    fn series_history(last_ep: i32, pos_ms: i64, dur_ms: i64) -> WatchHistoryEntry {
        WatchHistoryEntry {
            ott: "nf".into(),
            title_id: "show1".into(),
            title: "Sample Show".into(),
            is_series: true,
            last_content_id: format!("s2_e{last_ep}"),
            last_season_id: "s2".into(),
            last_season_num: 2,
            last_episode_num: last_ep,
            last_episode_title: format!("Episode {last_ep}"),
            position_ms: pos_ms,
            duration_ms: dur_ms,
            updated_at: 1_000,
            ..Default::default()
        }
    }

    #[test]
    fn test_continue_watching_visibility_rules() {
        let mut completed_movie = series_history(6, 2_650_000, 2_700_000);
        completed_movie.is_series = false;
        assert!(!is_continue_watching_visible(&completed_movie));

        let mut in_progress_movie = completed_movie.clone();
        in_progress_movie.position_ms = 600_000;
        assert!(is_continue_watching_visible(&in_progress_movie));

        let completed_ep_with_next = WatchHistoryEntry {
            next_content_id: "s2_e7".into(),
            next_season_id: "s2".into(),
            next_season_num: 2,
            next_episode_num: 7,
            ..series_history(6, 2_650_000, 2_700_000)
        };
        assert!(is_continue_watching_visible(&completed_ep_with_next));

        let finished_series = WatchHistoryEntry {
            series_finished: true,
            ..series_history(8, 2_650_000, 2_700_000)
        };
        assert!(!is_continue_watching_visible(&finished_series));
    }

    #[test]
    fn test_resolve_series_primary_cta_variants() {
        let s2 = sample_season();
        let eps = sample_episodes();
        let empty = HashMap::new();

        // Persisted next episode after S2 E6 completed
        let hist_with_next = WatchHistoryEntry {
            next_content_id: "s2_e7".into(),
            next_season_id: "s2".into(),
            next_season_num: 2,
            next_episode_num: 7,
            next_episode_title: "Episode 7".into(),
            ..series_history(6, 2_650_000, 2_700_000)
        };
        let cta_a =
            resolve_series_primary_cta(Some(&s2), &eps, Some(&hist_with_next), &empty, "").unwrap();
        assert_eq!(cta_a.label, "Play S2 · E7");
        assert_eq!(cta_a.content_id, "s2_e7");
        assert_eq!(cta_a.start_position_ms, 0);

        // Local season lookup fallback when next_content_id not yet persisted
        let legacy_hist = series_history(6, 2_650_000, 2_700_000);
        let cta_b =
            resolve_series_primary_cta(Some(&s2), &eps, Some(&legacy_hist), &empty, "").unwrap();
        assert_eq!(cta_b.label, "Play S2 · E7");
        assert_eq!(cta_b.content_id, "s2_e7");

        // Mid-episode resume
        let mid_ep = series_history(6, 300_000, 2_700_000);
        let cta_mid =
            resolve_series_primary_cta(Some(&s2), &eps, Some(&mid_ep), &empty, "").unwrap();
        assert_eq!(cta_mid.label, "Resume S2 · E6 (05:00)");
        assert_eq!(cta_mid.start_position_ms, 300_000);

        // Entire series finished -> Watch Again
        let finished = WatchHistoryEntry {
            series_finished: true,
            ..series_history(8, 2_650_000, 2_700_000)
        };
        let cta_fin =
            resolve_series_primary_cta(Some(&s2), &eps, Some(&finished), &empty, "").unwrap();
        assert_eq!(cta_fin.label, "Watch Again · S2 · E1");
        assert_eq!(cta_fin.content_id, "s2_e1");
    }

    #[test]
    fn test_playback_resume_resolver_fresh_and_restore() {
        // Fresh Watch Again respects start_position_ms == 0
        let intent_zero = PlaybackLaunchTarget {
            content_id: "mov_1".into(),
            start_position_ms: 0,
            is_series: false,
            ..Default::default()
        };
        let db_in_prog = movie_history(1_500_000, 7_200_000, 5_000);
        let res_zero =
            resolve_playback_resume(false, &intent_zero, None, Some(&db_in_prog), None, "");
        assert_eq!(res_zero.start_position_ms, 0);

        // Fresh explicit resume upgrades to further non-completed SQLite position
        let intent_resume = PlaybackLaunchTarget {
            content_id: "mov_1".into(),
            start_position_ms: 600_000,
            is_series: false,
            ..Default::default()
        };
        let res_upgrade =
            resolve_playback_resume(false, &intent_resume, None, Some(&db_in_prog), None, "");
        assert_eq!(res_upgrade.start_position_ms, 1_500_000);

        // Restoring prefers newer SQLite position over stale saved state
        let saved = SavedPlaybackState {
            content_id: "mov_1".into(),
            position_ms: 900_000,
            saved_at_ms: 1_000,
            ..Default::default()
        };
        let res_restore = resolve_playback_resume(
            true,
            &intent_zero,
            Some(&saved),
            Some(&db_in_prog),
            None,
            "",
        );
        assert_eq!(res_restore.start_position_ms, 1_500_000);

        // Restoring series advances to next episode if newer SQLite episode completed
        let stale_series_intent = PlaybackLaunchTarget {
            content_id: "ep_1".into(),
            is_series: true,
            ..Default::default()
        };
        let saved_ep2 = SavedPlaybackState {
            content_id: "ep_2".into(),
            position_ms: 600_000,
            saved_at_ms: 1_000,
            ..Default::default()
        };
        let db_ep3_done = WatchHistoryEntry {
            ott: "nf".into(),
            title_id: "show_1".into(),
            is_series: true,
            last_content_id: "ep_3".into(),
            last_episode_num: 3,
            position_ms: 2_650_000,
            duration_ms: 2_700_000,
            updated_at: 5_000,
            next_content_id: "ep_4".into(),
            next_season_id: "s1".into(),
            next_season_num: 1,
            next_episode_num: 4,
            next_episode_title: "Ep 4".into(),
            next_still_url: "https://img/ep_4.jpg".into(),
            ..Default::default()
        };
        let res_adv = resolve_playback_resume(
            true,
            &stale_series_intent,
            Some(&saved_ep2),
            Some(&db_ep3_done),
            None,
            "",
        );
        assert_eq!(res_adv.content_id, "ep_4");
        assert_eq!(res_adv.episode_num, 4);
        assert_eq!(res_adv.start_position_ms, 0);

        // Offline downloaded start position respects completed guard and episode matching
        let ep2_prog = EpisodeProgressEntry {
            episode_id: "ep_2".into(),
            position_ms: 840_000,
            duration_ms: 2_700_000,
            ..Default::default()
        };
        assert_eq!(
            resolve_downloaded_start_position_ms(true, "ep_2", None, Some(&ep2_prog)),
            840_000
        );
        assert_eq!(
            resolve_downloaded_start_position_ms(true, "ep_2", Some(&db_ep3_done), None),
            0
        );
    }

    #[tokio::test]
    async fn test_resolve_next_episode_from_api_pagination_and_seasons() {
        let app = Router::new()
            .route(
                "/post.php",
                get(|| async {
                    r#"{
                      "type": "t",
                      "main_id": "show1",
                      "title": "Sample Show",
                      "ep_poster": "https://img/------------------.jpg",
                      "season": [
                        {"s": "Season 1 (2 EP)", "id": "s1", "selected": false},
                        {"s": "Season 2 (2 EP)", "id": "s2", "selected": true}
                      ],
                      "episodes": [
                        {"id": "s2_e1", "ep": "1", "t": "S2 Ep 1", "ep_desc": "", "info": ["E1","S2","40m"]},
                        {"id": "s2_e2", "ep": "2", "t": "S2 Ep 2", "ep_desc": "", "info": ["E2","S2","40m"]}
                      ],
                      "nextPageShow": 0
                    }"#
                }),
            )
            .route(
                "/episodes.php",
                get(|Query(q): Query<HashMap<String, String>>| async move {
                    let id = q.get("id").map(String::as_str).unwrap_or("");
                    let page = q.get("page").map(String::as_str).unwrap_or("1");
                    match (id, page) {
                        ("s1", "1") => r#"{
                          "episodes": [{"id": "s1_e1", "ep": "1", "t": "S1 Ep 1", "ep_desc": "", "info": ["E1","S1","40m"]}],
                          "nextPageShow": 1,
                          "nextPage": 2
                        }"#,
                        ("s1", "2") => r#"{
                          "episodes": [{"id": "s1_e2", "ep": "2", "t": "S1 Ep 2", "ep_desc": "", "info": ["E2","S1","40m"]}],
                          "nextPageShow": 0
                        }"#,
                        _ => r#"{"episodes":[],"nextPageShow":0}"#,
                    }
                }),
            );

        let listener = TcpListener::bind(SocketAddr::from(([127, 0, 0, 1], 0)))
            .await
            .unwrap();
        let port = listener.local_addr().unwrap().port();
        tokio::spawn(async move {
            let _ = axum::serve(listener, app).await;
        });

        let api = NetMirrorClient::with_base_url(format!("http://127.0.0.1:{port}/"));

        // Cross-page within Season 1
        match resolve_next_episode_from_api(&api, Ott::Nf, "show1", "s1", 1, "s1_e1", 1).await {
            NextEpisodeResolution::Next { next, .. } => assert_eq!(next.content_id, "s1_e2"),
            other => panic!("expected Next, got {other:?}"),
        }

        // Cross-season S1 finale -> S2 E1
        match resolve_next_episode_from_api(&api, Ott::Nf, "show1", "s1", 1, "s1_e2", 2).await {
            NextEpisodeResolution::Next { next, .. } => {
                assert_eq!(next.content_id, "s2_e1");
                assert_eq!(next.season_num, 2);
                assert_eq!(next.episode_num, 1);
            }
            other => panic!("expected Next S2 E1, got {other:?}"),
        }

        // Series finale
        assert_eq!(
            resolve_next_episode_from_api(&api, Ott::Nf, "show1", "s2", 2, "s2_e2", 2).await,
            NextEpisodeResolution::SeriesFinished
        );
    }

    struct MockEpisodeSource {
        titles: HashMap<(String, String), TitleDetail>,
        seasons: HashMap<(String, String, i32), EpisodePage>,
        calls: Mutex<usize>,
    }

    impl MockEpisodeSource {
        fn sample_show() -> Self {
            let mut titles = HashMap::new();
            let mut seasons = HashMap::new();
            titles.insert(
                ("nf".into(), "show1".into()),
                TitleDetail {
                    id: "show1".into(),
                    ott: "nf".into(),
                    kind: "series".into(),
                    title: "Dark".into(),
                    year: "2017".into(),
                    rating: "TV-MA".into(),
                    runtime: "50m".into(),
                    quality: "HD".into(),
                    desc: String::new(),
                    backdrop: "https://img/bg.jpg".into(),
                    poster: "https://img/poster.jpg".into(),
                    langs: Vec::new(),
                    imdb_rating: String::new(),
                    genres: Vec::new(),
                    more_details: Vec::new(),
                    seasons: vec![
                        Season {
                            id: "s1".into(),
                            number: 1,
                            label: "Season 1".into(),
                            episodes: 2,
                            editions: Vec::new(),
                        },
                        Season {
                            id: "s2".into(),
                            number: 2,
                            label: "Season 2".into(),
                            episodes: 1,
                            editions: Vec::new(),
                        },
                    ],
                    season_id: "s1".into(),
                    episodes: Some(EpisodePage {
                        items: vec![Episode {
                            id: "s1_e1".into(),
                            num: 1,
                            title: "Secrets".into(),
                            desc: String::new(),
                            runtime: "50m".into(),
                            still: "https://img/s1_e1.jpg".into(),
                        }],
                        next_page: Some(2),
                    }),
                    suggest: Vec::new(),
                },
            );
            seasons.insert(
                ("nf".into(), "s1".into(), 2),
                EpisodePage {
                    items: vec![Episode {
                        id: "s1_e2".into(),
                        num: 2,
                        title: "Lies".into(),
                        desc: String::new(),
                        runtime: "45m".into(),
                        still: "https://img/s1_e2.jpg".into(),
                    }],
                    next_page: None,
                },
            );
            seasons.insert(
                ("nf".into(), "s2".into(), 1),
                EpisodePage {
                    items: vec![Episode {
                        id: "s2_e1".into(),
                        num: 1,
                        title: "Beginnings and Endings".into(),
                        desc: String::new(),
                        runtime: "52m".into(),
                        still: "https://img/s2_e1.jpg".into(),
                    }],
                    next_page: None,
                },
            );
            Self {
                titles,
                seasons,
                calls: Mutex::new(0),
            }
        }

        fn call_count(&self) -> usize {
            *self.calls.lock().unwrap()
        }
    }

    impl EpisodeCatalogSource for MockEpisodeSource {
        fn fetch_title<'a>(
            &'a self,
            ott: Ott,
            title_id: &'a str,
        ) -> BoxFuture<'a, Result<TitleDetail, NetMirrorError>> {
            *self.calls.lock().unwrap() += 1;
            let res = self
                .titles
                .get(&(ott.as_str().into(), title_id.into()))
                .cloned()
                .ok_or_else(|| NetMirrorError::NotFound {
                    ott: ott.as_str().into(),
                    id: title_id.into(),
                });
            Box::pin(async move { res })
        }

        fn fetch_season<'a>(
            &'a self,
            ott: Ott,
            season_id: &'a str,
            page: i32,
        ) -> BoxFuture<'a, Result<EpisodePage, NetMirrorError>> {
            *self.calls.lock().unwrap() += 1;
            let res = self
                .seasons
                .get(&(ott.as_str().into(), season_id.into(), page))
                .cloned()
                .ok_or_else(|| NetMirrorError::NotFound {
                    ott: ott.as_str().into(),
                    id: season_id.into(),
                });
            Box::pin(async move { res })
        }
    }

    #[tokio::test]
    async fn anime_up_next_after_jump_fetches_only_current_and_following_pages() {
        let mut source = MockEpisodeSource::sample_show();
        let mut detail = source.titles.remove(&("nf".into(), "show1".into())).unwrap();
        detail.season_id = "21:dub".into();
        detail.seasons[0].id = detail.season_id.clone();
        let mut ep = detail.episodes.as_ref().unwrap().items[0].clone();
        source.titles.insert(("anime".into(), "21".into()), detail);
        for (page, num, next_page) in [(21, 1050, Some(22)), (22, 1051, None)] {
            ep.id = format!("21:dub:{num}");
            ep.num = num;
            source.seasons.insert(
                ("anime".into(), "21:dub".into(), page),
                EpisodePage { items: vec![ep.clone()], next_page },
            );
        }
        let result = resolve_next_episode_from_source(
            &source, Ott::Anime, "21", "21:dub", 1, "21:dub:1050", 1050,
        ).await;
        let NextEpisodeResolution::Next { next, .. } = result else {
            panic!("expected next episode on page 22");
        };
        assert_eq!(next.content_id, "21:dub:1051");
        assert_eq!(source.call_count(), 3);
    }

    struct RecordingEventSink {
        events: Mutex<Vec<String>>,
    }

    impl RecordingEventSink {
        fn new() -> Self {
            Self {
                events: Mutex::new(Vec::new()),
            }
        }

        fn names(&self) -> Vec<String> {
            self.events.lock().unwrap().clone()
        }
    }

    impl EventSink for RecordingEventSink {
        fn emit_json(&self, event: &str, _payload: serde_json::Value) {
            self.events.lock().unwrap().push(event.to_string());
        }
    }

    #[test]
    fn test_parse_ep_label_numbers() {
        assert_eq!(parse_ep_label_numbers("S2 E6"), (2, 6));
        assert_eq!(parse_ep_label_numbers("S2 · E6"), (2, 6));
        assert_eq!(parse_ep_label_numbers("S01E03"), (1, 3));
        assert_eq!(parse_ep_label_numbers("E4"), (0, 4));
        assert_eq!(parse_ep_label_numbers(""), (0, 0));
    }

    #[tokio::test]
    async fn test_save_progress_persists_up_next_and_filters_continue_watching() {
        let db = AppDb::open_in_memory().unwrap();
        let source = MockEpisodeSource::sample_show();

        // 1. Mid-episode save does NOT trigger next-episode lookup, shows in Continue Watching.
        let mid_ep = WatchProgress {
            ott: "nf".into(),
            content_id: "s1_e1".into(),
            title_id: "show1".into(),
            season_id: "s1".into(),
            title: "Dark".into(),
            ep_label: "S1 E1".into(),
            ep_title: "Secrets".into(),
            poster: "p.jpg".into(),
            backdrop: "b.jpg".into(),
            position_ms: 600_000,
            duration_ms: 3_000_000,
            ..Default::default()
        };
        assert!(save_progress_and_resolve_next(&db, &source, &mid_ep)
            .await
            .unwrap()
            .is_none());
        assert_eq!(source.call_count(), 0);
        let cw = db.continue_watching(10).unwrap();
        assert_eq!(cw.len(), 1);
        assert_eq!(cw[0].content_id, "s1_e1");
        assert!(cw[0].next_content_id.is_empty());

        // 2. Completing S1 E1 (>=94%) resolves S1 E2 across pagination and keeps show in CW as Up Next.
        let done_e1 = WatchProgress {
            position_ms: 2_850_000, // 95%
            ..mid_ep.clone()
        };
        let res_e1 = save_progress_and_resolve_next(&db, &source, &done_e1)
            .await
            .unwrap();
        assert!(matches!(
            res_e1,
            Some(NextEpisodeResolution::Next { ref next, .. }) if next.content_id == "s1_e2"
        ));
        let cw_e1 = db.continue_watching(10).unwrap();
        assert_eq!(cw_e1.len(), 1);
        assert!(cw_e1[0].completed);
        assert_eq!(cw_e1[0].next_content_id, "s1_e2");
        assert_eq!(cw_e1[0].next_season_num, 1);
        assert_eq!(cw_e1[0].next_episode_num, 2);
        assert!(!cw_e1[0].series_finished);

        // 3. Re-saving completed S1 E1 at 99% preserves persisted next_content_id without refetching.
        let calls_before = source.call_count();
        let done_e1_end = WatchProgress {
            position_ms: 2_980_000,
            ..mid_ep.clone()
        };
        assert!(save_progress_and_resolve_next(&db, &source, &done_e1_end)
            .await
            .unwrap()
            .is_none());
        assert_eq!(source.call_count(), calls_before);
        let row_e1 = db.get_progress("nf", "s1_e1").unwrap().unwrap();
        assert_eq!(row_e1.next_content_id, "s1_e2");

        // 4. Completing S1 finale resolves cross-season S2 E1.
        let done_s1_finale = WatchProgress {
            ott: "nf".into(),
            content_id: "s1_e2".into(),
            title_id: "show1".into(),
            season_id: "s1".into(),
            title: "Dark".into(),
            ep_label: "S1 E2".into(),
            ep_title: "Lies".into(),
            position_ms: 2_680_000,
            duration_ms: 2_700_000, // final 20s of >3m video
            ..Default::default()
        };
        let res_s1_fin = save_progress_and_resolve_next(&db, &source, &done_s1_finale)
            .await
            .unwrap();
        assert!(matches!(
            res_s1_fin,
            Some(NextEpisodeResolution::Next { ref next, .. })
                if next.content_id == "s2_e1" && next.season_num == 2 && next.episode_num == 1
        ));
        let row_s1_fin = db.get_progress("nf", "s1_e2").unwrap().unwrap();
        assert_eq!(row_s1_fin.next_content_id, "s2_e1");
        assert_eq!(row_s1_fin.next_season_id, "s2");
        assert_eq!(row_s1_fin.next_season_num, 2);
        assert_eq!(row_s1_fin.next_episode_num, 1);

        // 5. Completing series finale (S2 E1) marks series_finished and hides it from Continue Watching.
        let done_series_finale = WatchProgress {
            ott: "nf".into(),
            content_id: "s2_e1".into(),
            title_id: "show1".into(),
            season_id: "s2".into(),
            title: "Dark".into(),
            ep_label: "S2 E1".into(),
            ep_title: "Beginnings and Endings".into(),
            position_ms: 3_100_000,
            duration_ms: 3_120_000,
            ..Default::default()
        };
        // Ensure updated_at strictly advances if running within the same second.
        std::thread::sleep(std::time::Duration::from_millis(1100));
        let res_fin = save_progress_and_resolve_next(&db, &source, &done_series_finale)
            .await
            .unwrap();
        assert_eq!(res_fin, Some(NextEpisodeResolution::SeriesFinished));
        let row_fin = db.get_progress("nf", "s2_e1").unwrap().unwrap();
        assert!(row_fin.series_finished);
        assert!(db.continue_watching(10).unwrap().is_empty());

        // 6. Movies: in-progress shown, completed hidden and never triggers series lookup.
        let calls_after_series = source.call_count();
        let movie_mid = WatchProgress {
            ott: "nf".into(),
            content_id: "mov1".into(),
            title_id: "mov1".into(),
            season_id: String::new(),
            title: "Inception".into(),
            ep_label: String::new(),
            position_ms: 1_200_000,
            duration_ms: 7_200_000,
            ..Default::default()
        };
        save_progress_and_resolve_next(&db, &source, &movie_mid)
            .await
            .unwrap();
        assert_eq!(db.continue_watching(10).unwrap().len(), 1);

        let movie_done = WatchProgress {
            position_ms: 7_180_000,
            ..movie_mid
        };
        assert!(save_progress_and_resolve_next(&db, &source, &movie_done)
            .await
            .unwrap()
            .is_none());
        assert_eq!(source.call_count(), calls_after_series);
        assert!(db.continue_watching(10).unwrap().is_empty());
    }

    #[tokio::test]
    async fn test_save_progress_and_spawn_up_next_emits_event_and_persists() {
        let db = Arc::new(AppDb::open_in_memory().unwrap());
        let source = Arc::new(MockEpisodeSource::sample_show());
        let inflight = Arc::new(Mutex::new(HashSet::new()));
        let sink = Arc::new(RecordingEventSink::new());
        let sink_dyn: Arc<dyn EventSink> = sink.clone();

        let done_ep = WatchProgress {
            ott: "nf".into(),
            content_id: "s1_e1".into(),
            title_id: "show1".into(),
            season_id: "s1".into(),
            title: "Dark".into(),
            ep_label: "S1 E1".into(),
            ep_title: "Secrets".into(),
            position_ms: 2_900_000,
            duration_ms: 3_000_000,
            ..Default::default()
        };

        let spawned = save_progress_and_spawn_up_next(
            Arc::clone(&db),
            Arc::clone(&source),
            Arc::clone(&inflight),
            Some(sink_dyn),
            &done_ep,
        )
        .unwrap();
        assert!(spawned);

        // Wait briefly for the spawned tokio task to finish (in-memory mock, no network)
        for _ in 0..40 {
            if let Ok(Some(row)) = db.get_progress("nf", "s1_e1") {
                if !row.next_content_id.is_empty() {
                    break;
                }
            }
            tokio::time::sleep(std::time::Duration::from_millis(10)).await;
        }

        let persisted = db.get_progress("nf", "s1_e1").unwrap().unwrap();
        assert_eq!(persisted.next_content_id, "s1_e2");
        assert_eq!(persisted.next_season_num, 1);
        assert_eq!(persisted.next_episode_num, 2);
        assert_eq!(sink.names(), vec![EVENT_PROGRESS_UPDATED.to_string()]);
    }

    /// Switches the viewer while Up Next is still being looked up.
    struct SwitchingSource {
        inner: MockEpisodeSource,
        db: Arc<AppDb>,
        switch_to: String,
    }

    impl EpisodeCatalogSource for SwitchingSource {
        fn fetch_title<'a>(
            &'a self,
            ott: Ott,
            title_id: &'a str,
        ) -> BoxFuture<'a, Result<TitleDetail, NetMirrorError>> {
            self.db.unlock_profile(&self.switch_to, None).unwrap();
            self.inner.fetch_title(ott, title_id)
        }

        fn fetch_season<'a>(
            &'a self,
            ott: Ott,
            season_id: &'a str,
            page: i32,
        ) -> BoxFuture<'a, Result<EpisodePage, NetMirrorError>> {
            self.inner.fetch_season(ott, season_id, page)
        }
    }

    fn finished_first_episode() -> WatchProgress {
        WatchProgress {
            ott: "nf".into(),
            content_id: "s1_e1".into(),
            title_id: "show1".into(),
            season_id: "s1".into(),
            title: "Dark".into(),
            ep_label: "S1 E1".into(),
            position_ms: 2_900_000,
            duration_ms: 3_000_000,
            ..Default::default()
        }
    }

    #[tokio::test]
    async fn up_next_stays_with_the_viewer_who_played_the_episode() {
        let db = Arc::new(AppDb::open_in_memory().unwrap());
        let owner = db.pin().unwrap();
        let other = db
            .create_profile(&crate::db::NewProfile { name: "Guest".into(), ..Default::default() })
            .unwrap()
            .profile
            .id;
        let source = SwitchingSource {
            inner: MockEpisodeSource::sample_show(),
            db: Arc::clone(&db),
            switch_to: other,
        };
        save_progress_and_resolve_next(&db, &source, &finished_first_episode())
            .await
            .unwrap();
        assert!(db.get_progress("nf", "s1_e1").unwrap().is_none());
        let saved = owner.get_progress("nf", "s1_e1").unwrap().unwrap();
        assert_eq!(saved.next_content_id, "s1_e2");
    }

    #[tokio::test]
    async fn two_viewers_finishing_the_same_episode_each_get_up_next() {
        let db = Arc::new(AppDb::open_in_memory().unwrap());
        let other = db
            .create_profile(&crate::db::NewProfile { name: "Guest".into(), ..Default::default() })
            .unwrap()
            .profile
            .id;
        let source = Arc::new(MockEpisodeSource::sample_show());
        let inflight = Arc::new(Mutex::new(HashSet::new()));
        let spawn = || {
            save_progress_and_spawn_up_next(
                Arc::clone(&db),
                Arc::clone(&source),
                Arc::clone(&inflight),
                None,
                &finished_first_episode(),
            )
            .unwrap()
        };
        assert!(spawn());
        db.unlock_profile(&other, None).unwrap();
        assert!(spawn(), "the first viewer's job must not suppress this one");
    }

    #[test]
    fn test_resolve_resume_and_series_cta_from_db() {
        let db = AppDb::open_in_memory().unwrap();
        let s1 = Season {
            id: "s1".into(),
            number: 1,
            label: "Season 1".into(),
            episodes: 2,
            editions: Vec::new(),
        };
        let eps = vec![
            Episode {
                id: "s1_e1".into(),
                num: 1,
                title: "Secrets".into(),
                desc: String::new(),
                runtime: "50m".into(),
                still: "https://img/s1_e1.jpg".into(),
            },
            Episode {
                id: "s1_e2".into(),
                num: 2,
                title: "Lies".into(),
                desc: String::new(),
                runtime: "45m".into(),
                still: "https://img/s1_e2.jpg".into(),
            },
        ];

        // Unwatched series -> Play S1 · E1
        let cta_fresh = resolve_series_primary_cta_from_db(
            &db,
            &ResolveSeriesCtaRequest {
                ott: "nf".into(),
                title_id: "show1".into(),
                selected_season: Some(s1.clone()),
                episodes: eps.clone(),
                default_still_url: "bg.jpg".into(),
            },
        )
        .unwrap()
        .unwrap();
        assert_eq!(cta_fresh.label, "Play S1 · E1");
        assert_eq!(cta_fresh.content_id, "s1_e1");

        // Mid-episode in DB -> Resume CTA and DB-backed resume upgrades stale launch start position
        db.upsert_progress(&WatchProgress {
            ott: "nf".into(),
            content_id: "s1_e1".into(),
            title_id: "show1".into(),
            season_id: "s1".into(),
            title: "Dark".into(),
            ep_label: "S1 E1".into(),
            ep_title: "Secrets".into(),
            position_ms: 900_000,
            duration_ms: 3_000_000,
            ..Default::default()
        })
        .unwrap();

        let cta_resume = resolve_series_primary_cta_from_db(
            &db,
            &ResolveSeriesCtaRequest {
                ott: "nf".into(),
                title_id: "show1".into(),
                selected_season: Some(s1.clone()),
                episodes: eps.clone(),
                default_still_url: "bg.jpg".into(),
            },
        )
        .unwrap()
        .unwrap();
        assert_eq!(cta_resume.label, "Resume S1 · E1 (15:00)");
        assert_eq!(cta_resume.start_position_ms, 900_000);

        // Fresh launch with stale intent 300s upgrades to DB's 900s
        let resolved_upgrade = resolve_resume_target_from_db(
            &db,
            &ResolveResumeRequest {
                ott: "nf".into(),
                title_id: "show1".into(),
                is_restoring_instance: false,
                is_offline: false,
                intent_target: PlaybackLaunchTarget {
                    content_id: "s1_e1".into(),
                    season_id: "s1".into(),
                    season_num: 1,
                    episode_num: 1,
                    episode_title: "Secrets".into(),
                    still_url: String::new(),
                    start_position_ms: 300_000,
                    is_series: true,
                },
                saved_state: None,
                fallback_still_url: "bg.jpg".into(),
            },
        )
        .unwrap();
        assert_eq!(resolved_upgrade.start_position_ms, 900_000);

        // Explicit start from beginning (0) is respected on online launch
        let resolved_zero = resolve_resume_target_from_db(
            &db,
            &ResolveResumeRequest {
                ott: "nf".into(),
                title_id: "show1".into(),
                is_restoring_instance: false,
                is_offline: false,
                intent_target: PlaybackLaunchTarget {
                    content_id: "s1_e1".into(),
                    season_id: "s1".into(),
                    season_num: 1,
                    episode_num: 1,
                    episode_title: "Secrets".into(),
                    still_url: String::new(),
                    start_position_ms: 0,
                    is_series: true,
                },
                saved_state: None,
                fallback_still_url: "bg.jpg".into(),
            },
        )
        .unwrap();
        assert_eq!(resolved_zero.start_position_ms, 0);

        // Offline launch resolves directly from DB progress
        let resolved_offline = resolve_resume_target_from_db(
            &db,
            &ResolveResumeRequest {
                ott: "nf".into(),
                title_id: "show1".into(),
                is_restoring_instance: false,
                is_offline: true,
                intent_target: PlaybackLaunchTarget {
                    content_id: "s1_e1".into(),
                    season_id: "s1".into(),
                    season_num: 1,
                    episode_num: 1,
                    episode_title: "Secrets".into(),
                    still_url: String::new(),
                    start_position_ms: 0,
                    is_series: true,
                },
                saved_state: None,
                fallback_still_url: "bg.jpg".into(),
            },
        )
        .unwrap();
        assert_eq!(resolved_offline.start_position_ms, 900_000);

        // Completed S1 E1 with persisted S2 E1 Up Next -> Play S2 · E1
        db.upsert_progress(&WatchProgress {
            ott: "nf".into(),
            content_id: "s1_e1".into(),
            title_id: "show1".into(),
            season_id: "s1".into(),
            title: "Dark".into(),
            ep_label: "S1 E1".into(),
            ep_title: "Secrets".into(),
            position_ms: 2_950_000,
            duration_ms: 3_000_000,
            ..Default::default()
        })
        .unwrap();
        db.save_next_episode(
            "nf",
            "s1_e1",
            &NextEpisodeRef {
                content_id: "s2_e1".into(),
                season_id: "s2".into(),
                season_num: 2,
                episode_num: 1,
                episode_title: "Beginnings".into(),
                still_url: "s2_e1.jpg".into(),
            },
        )
        .unwrap();

        let cta_next = resolve_series_primary_cta_from_db(
            &db,
            &ResolveSeriesCtaRequest {
                ott: "nf".into(),
                title_id: "show1".into(),
                selected_season: Some(s1),
                episodes: eps,
                default_still_url: "bg.jpg".into(),
            },
        )
        .unwrap()
        .unwrap();
        assert_eq!(cta_next.label, "Play S2 · E1");
        assert_eq!(cta_next.content_id, "s2_e1");
        assert_eq!(cta_next.start_position_ms, 0);
    }

    #[tokio::test]
    async fn test_resolve_next_episode_unknown_when_season_empty_or_missing_last_episode() {
        let mut source = MockEpisodeSource::sample_show();

        // 1. Empty episode list in S1 must NOT advance to S2
        if let Some(detail) = source.titles.get_mut(&("nf".into(), "show1".into())) {
            detail.episodes = Some(EpisodePage {
                items: Vec::new(),
                next_page: None,
            });
        }
        assert_eq!(
            resolve_next_episode_from_source(&source, Ott::Nf, "show1", "s1", 1, "s1_e2", 2).await,
            NextEpisodeResolution::Unknown
        );

        // 2. Empty episode list in final season S2 must NOT report SeriesFinished
        source.seasons.insert(
            ("nf".into(), "s2".into(), 1),
            EpisodePage {
                items: Vec::new(),
                next_page: None,
            },
        );
        assert_eq!(
            resolve_next_episode_from_source(&source, Ott::Nf, "show1", "s2", 2, "s2_e1", 1).await,
            NextEpisodeResolution::Unknown
        );

        // 3. Non-empty episode list that does NOT contain last_content_id or last_episode_num
        //    must return Unknown rather than jumping seasons or marking SeriesFinished
        let normal_source = MockEpisodeSource::sample_show();
        assert_eq!(
            resolve_next_episode_from_source(
                &normal_source,
                Ott::Nf,
                "show1",
                "s1",
                1,
                "unknown_ep_id",
                99,
            )
            .await,
            NextEpisodeResolution::Unknown
        );
        assert_eq!(
            resolve_next_episode_from_source(
                &normal_source,
                Ott::Nf,
                "show1",
                "s2",
                2,
                "unknown_ep_id",
                99,
            )
            .await,
            NextEpisodeResolution::Unknown
        );
    }
}
