use std::collections::{HashMap, HashSet};
use std::sync::Mutex;
use std::time::{Duration, Instant};

use reqwest::{Client, Method};
use serde::de::DeserializeOwned;
use serde::Deserialize;
use url::Url;

use crate::netmirror::{Home, Poster, Row, SearchItem, Slide};

use super::http::{get_json, request_bytes};
use super::matching::plain;
use super::types::{format_score, select_best_artwork, AnimeError, Media};

const MEDIA_FIELDS: &str = "id idMal title { english romaji native } synonyms description(asHtml:false) coverImage { extraLarge large medium } bannerImage format status episodes duration averageScore genres startDate { year month day } relations { edges { relationType node { id type format } } } nextAiringEpisode { episode }";

struct CachedMedia {
    media: Media,
    until: Instant,
}

pub struct AniListClient {
    pub(crate) url: String,
    pub(crate) http: Client,
    cache: Mutex<HashMap<i32, CachedMedia>>,
}

impl AniListClient {
    pub fn new(url: impl Into<String>, http: Client) -> Self {
        Self {
            url: url.into(),
            http,
            cache: Mutex::new(HashMap::new()),
        }
    }

    pub fn remember(&self, items: &[Media]) {
        let Ok(mut guard) = self.cache.lock() else {
            return;
        };
        if guard.len() > 1000 {
            guard.clear();
        }
        let until = Instant::now() + Duration::from_secs(300);
        for item in items {
            if item.id > 0 {
                guard.insert(
                    item.id,
                    CachedMedia {
                        media: item.clone(),
                        until,
                    },
                );
            }
        }
    }

    async fn query<T: DeserializeOwned>(
        &self,
        graphql: &str,
        variables: serde_json::Value,
    ) -> Result<T, AnimeError> {
        let body = serde_json::json!({
            "query": graphql,
            "variables": variables,
        });
        let bytes = request_bytes(&self.http, Method::POST, &self.url, Some(&body), None).await?;

        #[derive(Deserialize)]
        struct GqlError {
            message: String,
        }
        #[derive(Deserialize)]
        struct Envelope {
            #[serde(default)]
            data: Option<serde_json::Value>,
            #[serde(default)]
            errors: Vec<GqlError>,
        }

        let env: Envelope = serde_json::from_slice(&bytes)
            .map_err(|e| AnimeError::Upstream(format!("AniList JSON decode: {e}")))?;
        if let Some(first) = env.errors.first() {
            return Err(AnimeError::Upstream(format!("AniList: {}", first.message)));
        }
        let data = env
            .data
            .filter(|v| !v.is_null())
            .ok_or_else(|| AnimeError::Upstream("AniList returned no data".into()))?;
        serde_json::from_value(data)
            .map_err(|e| AnimeError::Upstream(format!("AniList data decode: {e}")))
    }

    pub async fn get(&self, id: i32) -> Result<Media, AnimeError> {
        if let Ok(guard) = self.cache.lock() {
            if let Some(cached) = guard.get(&id) {
                if Instant::now() < cached.until {
                    return Ok(cached.media.clone());
                }
            }
        }

        #[derive(Deserialize)]
        struct Resp {
            #[serde(rename = "Media")]
            media: Option<Media>,
        }

        let q = format!("query($id:Int!){{Media(id:$id,type:ANIME){{{MEDIA_FIELDS}}}}}");
        let resp: Resp = self.query(&q, serde_json::json!({ "id": id })).await?;
        let media = resp
            .media
            .ok_or_else(|| AnimeError::NotFound(id.to_string()))?;
        self.remember(std::slice::from_ref(&media));
        Ok(media)
    }

    pub async fn search(&self, query_text: &str) -> Result<Vec<SearchItem>, AnimeError> {
        #[derive(Deserialize)]
        struct Page {
            #[serde(default)]
            media: Vec<Media>,
        }
        #[derive(Deserialize)]
        struct Resp {
            #[serde(rename = "Page")]
            page: Page,
        }

        let q = format!(
            "query($q:String!){{Page(page:1,perPage:30){{media(search:$q,type:ANIME,isAdult:false,sort:SEARCH_MATCH){{{MEDIA_FIELDS}}}}}}}"
        );
        let resp: Resp = self
            .query(&q, serde_json::json!({ "q": query_text }))
            .await?;
        self.remember(&resp.page.media);
        let items = resp
            .page
            .media
            .into_iter()
            .map(|m| SearchItem {
                id: m.id.to_string(),
                ott: "anime".to_string(),
                title: m.name(),
                poster: m.poster(),
            })
            .collect();
        Ok(items)
    }

    pub async fn home(&self) -> Result<Home, AnimeError> {
        #[derive(Deserialize)]
        struct Page {
            #[serde(default)]
            media: Vec<Media>,
        }
        #[derive(Deserialize)]
        struct Resp {
            trending: Page,
            popular: Page,
            airing: Page,
        }

        let q = format!(
            "query {{trending:Page(perPage:18){{media(type:ANIME,isAdult:false,sort:TRENDING_DESC){{{MEDIA_FIELDS}}}}} popular:Page(perPage:18){{media(type:ANIME,isAdult:false,sort:POPULARITY_DESC){{{MEDIA_FIELDS}}}}} airing:Page(perPage:18){{media(type:ANIME,isAdult:false,status:RELEASING,sort:POPULARITY_DESC){{{MEDIA_FIELDS}}}}}}}"
        );
        let resp: Resp = self.query(&q, serde_json::Value::Null).await?;

        let mut slider = Vec::new();
        let mut rows = Vec::new();

        let shelves = [
            ("Trending anime", resp.trending.media),
            ("Airing now", resp.airing.media),
            ("All-time favourites", resp.popular.media),
        ];

        for (shelf_idx, (title, media_list)) in shelves.into_iter().enumerate() {
            self.remember(&media_list);
            let mut items = Vec::with_capacity(media_list.len());
            for (item_idx, m) in media_list.into_iter().enumerate() {
                let id_str = m.id.to_string();
                let name = m.name();
                let image = m.image();
                let poster = {
                    let p = m.poster();
                    if !p.is_empty() {
                        p
                    } else {
                        image.clone()
                    }
                };
                if shelf_idx == 0 && item_idx < 5 {
                    slider.push(Slide {
                        id: id_str.clone(),
                        ott: "anime".to_string(),
                        img: image,
                        logo: String::new(),
                        desc: plain(m.description.as_deref().unwrap_or("")),
                        rating: format_score(m.average_score_val()),
                        title: Some(name.clone()),
                    });
                }
                items.push(Poster {
                    id: id_str,
                    ott: "anime".to_string(),
                    poster,
                    title: Some(name),
                });
            }
            rows.push(Row {
                title: title.to_string(),
                layout: "v".to_string(),
                items,
            });
        }

        Ok(Home {
            ott: "anime".to_string(),
            slider,
            rows,
        })
    }

    /// Follows only direct television/ONA `PREQUEL` and `SEQUEL` edges (up to 20 entries within 8s).
    /// Films, OVAs, specials, and spin-offs remain separate catalog titles.
    pub async fn releases(&self, current: &Media) -> Vec<Media> {
        let is_serial = |f: &str| matches!(f, "TV" | "TV_SHORT" | "ONA");
        if !is_serial(current.format_str()) {
            return vec![current.clone()];
        }

        let deadline = Instant::now() + Duration::from_secs(8);
        let mut items = vec![current.clone()];
        let mut seen = HashSet::new();
        seen.insert(current.id);

        let mut i = 0usize;
        while i < items.len() && items.len() < 20 {
            let edges = items[i].relations.edges.clone();
            for edge in edges {
                let rel = edge.relation_type.as_deref().unwrap_or("");
                let Some(node) = edge.node else {
                    continue;
                };
                if (rel != "PREQUEL" && rel != "SEQUEL")
                    || node.media_type.as_deref() != Some("ANIME")
                    || !is_serial(node.format.as_deref().unwrap_or(""))
                    || !seen.insert(node.id)
                {
                    continue;
                }
                let remaining = deadline.saturating_duration_since(Instant::now());
                if remaining.is_zero() {
                    break;
                }
                if let Ok(Ok(next)) = tokio::time::timeout(remaining, self.get(node.id)).await {
                    items.push(next);
                }
                if items.len() >= 20 {
                    break;
                }
            }
            i += 1;
        }

        items.sort_by(|a, b| {
            let ay = a.start_date.year.unwrap_or(0);
            let by = b.start_date.year.unwrap_or(0);
            if ay == 0 && by != 0 {
                return std::cmp::Ordering::Greater;
            }
            if ay != 0 && by == 0 {
                return std::cmp::Ordering::Less;
            }
            ay.cmp(&by)
                .then_with(|| a.start_date.month.unwrap_or(0).cmp(&b.start_date.month.unwrap_or(0)))
                .then_with(|| a.start_date.day.unwrap_or(0).cmp(&b.start_date.day.unwrap_or(0)))
                .then_with(|| a.id.cmp(&b.id))
        });

        items
    }
}

struct CachedSearch {
    items: Vec<SearchItem>,
    until: Instant,
}

/// Supplements AniList's whole-word search with Kitsu prefix search while strictly preserving
/// canonical AniList IDs via Kitsu's explicit `anilist/anime` mappings.
pub struct KitsuPrefixSearch {
    url: String,
    http: Client,
    cache: Mutex<HashMap<String, CachedSearch>>,
}

impl KitsuPrefixSearch {
    pub fn new(url: impl Into<String>, http: Client) -> Self {
        Self {
            url: url.into(),
            http,
            cache: Mutex::new(HashMap::new()),
        }
    }

    pub async fn search(&self, query_text: &str) -> Result<Vec<SearchItem>, AnimeError> {
        let key = query_text.trim().to_ascii_lowercase();
        if let Ok(guard) = self.cache.lock() {
            if let Some(entry) = guard.get(&key) {
                if Instant::now() < entry.until {
                    return Ok(entry.items.clone());
                }
            }
        }

        let mut u = Url::parse(&self.url)
            .map_err(|e| AnimeError::Upstream(format!("invalid Kitsu URL: {e}")))?;
        u.query_pairs_mut()
            .append_pair("filter[text]", query_text)
            .append_pair("page[limit]", "20")
            .append_pair("include", "mappings");

        #[derive(Deserialize)]
        struct PosterImage {
            #[serde(default)]
            original: String,
            #[serde(default)]
            large: String,
            #[serde(default)]
            medium: String,
        }
        #[derive(Deserialize)]
        struct ItemAttrs {
            #[serde(default, rename = "canonicalTitle")]
            canonical_title: String,
            #[serde(default)]
            titles: HashMap<String, Option<String>>,
            #[serde(default)]
            nsfw: bool,
            #[serde(default, rename = "ageRating")]
            age_rating: Option<String>,
            #[serde(default, rename = "posterImage")]
            poster_image: Option<PosterImage>,
        }
        #[derive(Deserialize)]
        struct MappingRef {
            #[serde(default)]
            id: String,
        }
        #[derive(Deserialize)]
        struct MappingRel {
            #[serde(default)]
            data: Vec<MappingRef>,
        }
        #[derive(Deserialize)]
        struct Relationships {
            #[serde(default)]
            mappings: Option<MappingRel>,
        }
        #[derive(Deserialize)]
        struct DataItem {
            #[serde(default)]
            attributes: Option<ItemAttrs>,
            #[serde(default)]
            relationships: Option<Relationships>,
        }
        #[derive(Deserialize)]
        struct IncludedAttrs {
            #[serde(default, rename = "externalSite")]
            external_site: String,
            #[serde(default, rename = "externalId")]
            external_id: String,
        }
        #[derive(Deserialize)]
        struct IncludedItem {
            #[serde(default)]
            id: String,
            #[serde(default, rename = "type")]
            kind: String,
            #[serde(default)]
            attributes: Option<IncludedAttrs>,
        }
        #[derive(Deserialize)]
        struct Resp {
            #[serde(default)]
            data: Vec<DataItem>,
            #[serde(default)]
            included: Vec<IncludedItem>,
        }

        let out: Resp = tokio::time::timeout(
            Duration::from_secs(8),
            get_json(&self.http, u.as_str()),
        )
        .await
        .map_err(|_| AnimeError::Upstream("Kitsu search timed out".into()))??;

        let mut mapping_ids: HashMap<String, String> = HashMap::new();
        for inc in out.included {
            if inc.kind == "mappings" {
                if let Some(attrs) = inc.attributes {
                    if attrs.external_site == "anilist/anime" {
                        if let Ok(al_id) = attrs.external_id.trim().parse::<i32>() {
                            if al_id > 0 {
                                mapping_ids.insert(inc.id, al_id.to_string());
                            }
                        }
                    }
                }
            }
        }

        let mut items = Vec::new();
        let mut seen = HashSet::new();
        for item in out.data {
            let Some(attrs) = item.attributes else {
                continue;
            };
            if attrs.nsfw || attrs.age_rating.as_deref() == Some("Rx") {
                continue;
            }
            let al_id = item
                .relationships
                .and_then(|r| r.mappings)
                .into_iter()
                .flat_map(|m| m.data)
                .find_map(|m| mapping_ids.get(&m.id).cloned());
            let Some(id) = al_id else {
                continue;
            };
            if !seen.insert(id.clone()) {
                continue;
            }
            let title = attrs
                .titles
                .get("en")
                .and_then(|v| v.as_deref())
                .filter(|s| !s.is_empty())
                .map(ToString::to_string)
                .unwrap_or(attrs.canonical_title);
            let poster = attrs
                .poster_image
                .map(|p| {
                    select_best_artwork(&[
                        Some(p.original.as_str()),
                        Some(p.large.as_str()),
                        Some(p.medium.as_str()),
                    ])
                })
                .unwrap_or_default();
            items.push(SearchItem {
                id,
                ott: "anime".to_string(),
                title,
                poster,
            });
        }

        if let Ok(mut guard) = self.cache.lock() {
            if guard.len() > 500 {
                guard.clear();
            }
            guard.insert(
                key,
                CachedSearch {
                    items: items.clone(),
                    until: Instant::now() + Duration::from_secs(600),
                },
            );
        }

        Ok(items)
    }
}
