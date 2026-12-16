use std::collections::HashMap;
use std::sync::Mutex;
use std::time::{Duration, Instant};

use reqwest::{Client, Method};
use serde::Deserialize;
use url::Url;

use crate::netmirror::{Episode, EpisodePage};

use super::http::request_bytes_timeout;
use super::matching::plain;
use super::types::{valid_url, AudioEdition, Media};

pub const EPISODES_PER_PAGE: i32 = 50;
const MAX_EPISODES: i32 = 10_000;

#[derive(Debug, Clone, Deserialize)]
pub struct EpisodeInfo {
    #[serde(default)]
    pub title: HashMap<String, Option<String>>,
    #[serde(default)]
    pub summary: Option<String>,
    #[serde(default)]
    pub overview: Option<String>,
    #[serde(default)]
    pub image: Option<String>,
    #[serde(default)]
    pub length: Option<i32>,
    #[serde(default, rename = "episodeNumber")]
    pub episode_number: Option<i32>,
}

struct CachedEpisodes {
    items: Option<HashMap<String, EpisodeInfo>>,
    until: Instant,
}

/// Optional keyless AniZip episode metadata client (`https://api.ani.zip/mappings`).
/// Failures never block episode listing or playback.
pub struct EpisodeMetadataClient {
    url: String,
    http: Client,
    cache: Mutex<HashMap<i32, CachedEpisodes>>,
}

impl EpisodeMetadataClient {
    pub fn new(url: impl Into<String>, http: Client) -> Self {
        Self {
            url: url.into(),
            http,
            cache: Mutex::new(HashMap::new()),
        }
    }

    pub async fn get(&self, anilist_id: i32) -> Option<HashMap<String, EpisodeInfo>> {
        if self.url.trim().is_empty() {
            return None;
        }
        if let Ok(guard) = self.cache.lock() {
            if let Some(entry) = guard.get(&anilist_id) {
                if Instant::now() < entry.until {
                    return entry.items.clone();
                }
            }
        }

        let mut u = Url::parse(&self.url).ok()?;
        u.query_pairs_mut()
            .append_pair("anilist_id", &anilist_id.to_string());

        #[derive(Deserialize)]
        struct Mappings {
            #[serde(default)]
            anilist_id: i32,
        }
        #[derive(Deserialize)]
        struct Resp {
            #[serde(default)]
            mappings: Option<Mappings>,
            #[serde(default)]
            episodes: HashMap<String, EpisodeInfo>,
        }

        let mut ttl = Duration::from_secs(60);
        let mut items: Option<HashMap<String, EpisodeInfo>> = None;

        if let Ok(bytes) = request_bytes_timeout(
            &self.http,
            Method::GET,
            u.as_str(),
            None,
            None,
            Duration::from_secs(5),
        )
        .await
        {
            if let Ok(resp) = serde_json::from_slice::<Resp>(&bytes) {
                if resp
                    .mappings
                    .as_ref()
                    .is_some_and(|m| m.anilist_id == anilist_id)
                {
                    items = Some(resp.episodes);
                    ttl = Duration::from_secs(1800);
                }
            }
        }

        if let Ok(mut guard) = self.cache.lock() {
            if guard.len() > 1000 {
                guard.clear();
            }
            guard.insert(
                anilist_id,
                CachedEpisodes {
                    items: items.clone(),
                    until: Instant::now() + ttl,
                },
            );
        }

        items
    }
}

/// Builds a paginated slice of released episodes for `media` and `audio` without network calls.
pub fn build_episode_page(media: &Media, audio: AudioEdition, page: i32) -> EpisodePage {
    let total = media.aired().min(MAX_EPISODES);
    let page = page.max(1);
    let start = (page - 1) * EPISODES_PER_PAGE + 1;
    let runtime = if media.duration_mins() > 0 {
        format!("{} min", media.duration_mins())
    } else {
        String::new()
    };
    let still = media.poster();
    let mut items = Vec::new();

    if total > 0 && start <= total {
        let end = (start + EPISODES_PER_PAGE - 1).min(total);
        for ep in start..=end {
            items.push(Episode {
                id: format!("{}:{}:{ep}", media.id, audio.as_str()),
                num: ep,
                title: format!("Episode {ep}"),
                desc: String::new(),
                runtime: runtime.clone(),
                still: still.clone(),
            });
        }
    }

    let next_page = if start + EPISODES_PER_PAGE <= total {
        Some(page + 1)
    } else {
        None
    };

    EpisodePage { items, next_page }
}

/// Enriches a generated episode page with AniZip episode titles, summaries, stills, and lengths.
pub fn apply_episode_metadata(page: &mut EpisodePage, info: &HashMap<String, EpisodeInfo>) {
    for ep in &mut page.items {
        let Some(v) = info.get(&ep.num.to_string()) else {
            continue;
        };
        for lang in ["en", "x-jat", "ja"] {
            if let Some(raw_title) = v.title.get(lang).and_then(|opt| opt.as_deref()) {
                let cleaned = plain(raw_title);
                if !cleaned.is_empty() {
                    ep.title = cleaned;
                    break;
                }
            }
        }
        if let Some(summary) = v.summary.as_deref() {
            ep.desc = plain(summary);
        }
        // TVDB may use a different numbering scheme; only borrow its artwork/overview
        // when its episodeNumber matches the release-local episode number.
        if v.episode_number == Some(ep.num) {
            if ep.desc.is_empty() {
                if let Some(overview) = v.overview.as_deref() {
                    ep.desc = plain(overview);
                }
            }
            if let Some(img) = v.image.as_deref() {
                if valid_url(img) {
                    ep.still = img.to_string();
                }
            }
        }
        if let Some(len) = v.length {
            if len > 0 {
                ep.runtime = format!("{len} min");
            }
        }
    }
}
