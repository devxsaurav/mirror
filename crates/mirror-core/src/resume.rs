//! Playback resume resolution, Up Next episode progression, and Continue Watching
//! visibility semantics (ported from Android `WatchProgressLogic.kt` and
//! `PlaybackResumeResolver.kt`).

use std::collections::HashMap;

use serde::{Deserialize, Serialize};

use crate::netmirror::{Episode, NetMirrorClient, Ott, Season};
use crate::tracks::{format_time_ms, is_completed_ms};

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
    let Ok(detail) = api.title(ott, title_id).await else {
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
            .position(|s| s.id == last_season_id)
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
    let first_page = if detail.season_id == current_season.id {
        if let Some(ep_page) = detail.episodes.clone() {
            ep_page
        } else {
            let Ok(p) = api.season(ott, &current_season.id, 1).await else {
                return NextEpisodeResolution::Unknown;
            };
            p
        }
    } else {
        let Ok(p) = api.season(ott, &current_season.id, 1).await else {
            return NextEpisodeResolution::Unknown;
        };
        p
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
                    season_id: current_season.id.clone(),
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
        let Ok(page) = api.season(ott, &current_season.id, page_to_load).await else {
            return NextEpisodeResolution::Unknown;
        };
        if page.items.is_empty() {
            break;
        }
        loaded.extend(page.items);
        next_page_num = page.next_page;
        pages_fetched += 1;
    }

    let Some(next_season) = ordered_seasons.get(current_season_idx + 1) else {
        return NextEpisodeResolution::SeriesFinished;
    };

    let next_season_page = if detail.season_id == next_season.id {
        if let Some(ep_page) = detail.episodes {
            ep_page
        } else {
            let Ok(p) = api.season(ott, &next_season.id, 1).await else {
                return NextEpisodeResolution::Unknown;
            };
            p
        }
    } else {
        let Ok(p) = api.season(ott, &next_season.id, 1).await else {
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
            season_id: next_season.id.clone(),
            season_num: next_season.number,
            episode_num: first_ep.num,
            episode_title: first_ep.title,
            still_url: first_ep.still,
        },
        queue: next_season_page.items,
    }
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
}
