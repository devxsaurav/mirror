//! Keyless batch mapping from MyAnimeList anime IDs (`idMal`) to canonical AniList metadata.
//!
//! Uses AniList's public GraphQL `idMal_in` query with strict batch caps, bounded response reads,
//! and rate-limit header forwarding (`X-RateLimit-Remaining`, `Retry-After`) so callers can pace
//! imports politely without credentials or personal data logging.

use std::collections::HashSet;
use std::time::Duration;

use reqwest::header::{HeaderMap, HeaderValue, ACCEPT, CONTENT_TYPE, RETRY_AFTER, USER_AGENT};
use serde::{Deserialize, Serialize};

use super::http::{read_bounded_body, USER_AGENT_STR};
use super::metadata::AniListClient;
use super::types::{select_best_artwork, AnimeError, MediaCoverImage, MediaStartDate, MediaTitle};

/// Maximum number of unique MAL IDs accepted in a single AniList `idMal_in` batch request.
pub const MAX_MAL_BATCH_SIZE: usize = 50;

const MAL_BATCH_TIMEOUT: Duration = Duration::from_secs(15);

const MAL_BATCH_QUERY: &str = "query($ids:[Int!]){Page(page:1,perPage:50){media(idMal_in:$ids,type:ANIME,isAdult:false){id idMal title{english romaji native} coverImage{extraLarge large medium} bannerImage format episodes startDate{year}}}}";

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MalMappedAnime {
    pub mal_id: i32,
    pub anilist_id: i32,
    pub title: String,
    pub year: String,
    pub poster: String,
    pub backdrop: String,
    pub episodes: Option<i32>,
    pub format: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MalBatchMapResponse {
    pub matched: Vec<MalMappedAnime>,
    pub rate_limited: bool,
    pub retry_after_sec: Option<u64>,
    pub rate_limit_remaining: Option<u32>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct MalAniListMedia {
    #[serde(default)]
    id: i32,
    #[serde(default)]
    id_mal: Option<i32>,
    #[serde(default)]
    title: MediaTitle,
    #[serde(default)]
    cover_image: MediaCoverImage,
    #[serde(default)]
    banner_image: Option<String>,
    #[serde(default)]
    format: Option<String>,
    #[serde(default)]
    episodes: Option<i32>,
    #[serde(default)]
    start_date: MediaStartDate,
}

impl MalAniListMedia {
    fn display_title(&self) -> String {
        if let Some(en) = self.title.english.as_deref().filter(|s| !s.trim().is_empty()) {
            return en.trim().to_string();
        }
        if let Some(ro) = self.title.romaji.as_deref().filter(|s| !s.trim().is_empty()) {
            return ro.trim().to_string();
        }
        self.title
            .native
            .as_deref()
            .map(str::trim)
            .unwrap_or("")
            .to_string()
    }

    fn poster(&self) -> String {
        self.cover_image.best()
    }

    fn backdrop(&self) -> String {
        select_best_artwork(&[
            self.banner_image.as_deref(),
            self.cover_image.extra_large.as_deref(),
            self.cover_image.large.as_deref(),
            self.cover_image.medium.as_deref(),
        ])
    }
}

fn parse_u64_header(headers: &HeaderMap, name: &str) -> Option<u64> {
    headers
        .get(name)
        .and_then(|v| v.to_str().ok())
        .and_then(|s| s.trim().parse::<u64>().ok())
}

fn parse_u32_header(headers: &HeaderMap, name: &str) -> Option<u32> {
    headers
        .get(name)
        .and_then(|v| v.to_str().ok())
        .and_then(|s| s.trim().parse::<u32>().ok())
}

impl AniListClient {
    /// Batch-maps up to 50 MyAnimeList anime IDs to canonical AniList metadata via `idMal_in`.
    /// Returns rate-limit metadata (`rate_limited`, `retry_after_sec`, `rate_limit_remaining`)
    /// so callers can pace multi-batch imports cleanly.
    pub async fn map_mal_ids(&self, mal_ids: &[i32]) -> Result<MalBatchMapResponse, AnimeError> {
        let mut unique_ids = Vec::with_capacity(mal_ids.len().min(MAX_MAL_BATCH_SIZE));
        let mut seen = HashSet::with_capacity(mal_ids.len().min(MAX_MAL_BATCH_SIZE));
        for &id in mal_ids {
            if id > 0 && seen.insert(id) {
                if unique_ids.len() >= MAX_MAL_BATCH_SIZE {
                    return Err(AnimeError::InvalidArgument(format!(
                        "MAL batch size exceeds maximum of {MAX_MAL_BATCH_SIZE} unique IDs"
                    )));
                }
                unique_ids.push(id);
            }
        }

        if unique_ids.is_empty() {
            return Ok(MalBatchMapResponse {
                matched: Vec::new(),
                rate_limited: false,
                retry_after_sec: None,
                rate_limit_remaining: None,
            });
        }

        let payload = serde_json::json!({
            "query": MAL_BATCH_QUERY,
            "variables": { "ids": unique_ids },
        });
        let body = serde_json::to_vec(&payload)
            .map_err(|e| AnimeError::Upstream(format!("AniList JSON encode: {e}")))?;

        let mut hdrs = HeaderMap::new();
        hdrs.insert(USER_AGENT, HeaderValue::from_static(USER_AGENT_STR));
        hdrs.insert(CONTENT_TYPE, HeaderValue::from_static("application/json"));
        hdrs.insert(ACCEPT, HeaderValue::from_static("application/json"));

        let mut resp = self
            .http
            .post(&self.url)
            .timeout(MAL_BATCH_TIMEOUT)
            .headers(hdrs)
            .body(body)
            .send()
            .await
            .map_err(|e| AnimeError::Upstream(e.to_string()))?;

        let status = resp.status().as_u16();
        let rate_limit_remaining = parse_u32_header(resp.headers(), "x-ratelimit-remaining");
        let retry_after_sec = resp
            .headers()
            .get(RETRY_AFTER)
            .and_then(|v| v.to_str().ok())
            .and_then(|s| s.trim().parse::<u64>().ok())
            .or_else(|| parse_u64_header(resp.headers(), "retry-after"));

        if status == 429 {
            return Ok(MalBatchMapResponse {
                matched: Vec::new(),
                rate_limited: true,
                retry_after_sec: retry_after_sec.map(|s| s.clamp(1, 120)),
                rate_limit_remaining: Some(0),
            });
        }

        if !(200..300).contains(&status) {
            return Err(AnimeError::UpstreamStatus(status));
        }

        let bytes = read_bounded_body(&mut resp).await?;

        #[derive(Deserialize)]
        struct GqlError {
            message: String,
        }
        #[derive(Deserialize)]
        struct Page {
            #[serde(default)]
            media: Vec<MalAniListMedia>,
        }
        #[derive(Deserialize)]
        struct Data {
            #[serde(rename = "Page")]
            page: Option<Page>,
        }
        #[derive(Deserialize)]
        struct Envelope {
            #[serde(default)]
            data: Option<Data>,
            #[serde(default)]
            errors: Vec<GqlError>,
        }

        let env: Envelope = serde_json::from_slice(&bytes)
            .map_err(|e| AnimeError::Upstream(format!("AniList JSON decode: {e}")))?;
        if let Some(first) = env.errors.first() {
            return Err(AnimeError::Upstream(format!("AniList: {}", first.message)));
        }

        let media = env
            .data
            .and_then(|d| d.page)
            .map(|p| p.media)
            .unwrap_or_default();

        let mut matched = Vec::with_capacity(media.len());
        let mut seen_mal = HashSet::with_capacity(media.len());
        for item in media {
            let Some(mal_id) = item.id_mal.filter(|&id| id > 0) else {
                continue;
            };
            if item.id <= 0 || !seen_mal.insert(mal_id) {
                continue;
            }
            let year = item
                .start_date
                .year
                .filter(|&y| y > 0)
                .map(|y| y.to_string())
                .unwrap_or_default();
            matched.push(MalMappedAnime {
                mal_id,
                anilist_id: item.id,
                title: item.display_title(),
                year,
                poster: item.poster(),
                backdrop: item.backdrop(),
                episodes: item.episodes.filter(|&ep| ep > 0),
                format: item.format.unwrap_or_default(),
            });
        }

        Ok(MalBatchMapResponse {
            matched,
            rate_limited: false,
            retry_after_sec,
            rate_limit_remaining,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use axum::http::{HeaderMap as AxumHeaderMap, HeaderValue as AxumHeaderValue, StatusCode};
    use axum::response::IntoResponse;
    use axum::routing::post;
    use axum::Router;

    use crate::anime::http::build_http_client;

    async fn spawn_mock_anilist(router: Router) -> String {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        tokio::spawn(async move {
            let _ = axum::serve(listener, router).await;
        });
        format!("http://127.0.0.1:{port}/graphql")
    }

    #[tokio::test]
    async fn map_mal_ids_deduplicates_and_maps_anilist_response() {
        let router = Router::new().route(
            "/graphql",
            post(|body: String| async move {
                let parsed: serde_json::Value = serde_json::from_str(&body).unwrap();
                let ids = parsed["variables"]["ids"].as_array().unwrap();
                assert_eq!(ids.len(), 2);
                assert_eq!(ids[0], 1);
                assert_eq!(ids[1], 5114);

                let mut headers = AxumHeaderMap::new();
                headers.insert("x-ratelimit-remaining", AxumHeaderValue::from_static("27"));
                (
                    StatusCode::OK,
                    headers,
                    serde_json::json!({
                        "data": {
                            "Page": {
                                "media": [
                                    {
                                        "id": 1,
                                        "idMal": 1,
                                        "title": { "english": "Cowboy Bebop", "romaji": "Cowboy Bebop" },
                                        "coverImage": { "large": "https://cdn.example/bebop.jpg" },
                                        "bannerImage": "https://cdn.example/bebop-banner.jpg",
                                        "format": "TV",
                                        "episodes": 26,
                                        "startDate": { "year": 1998 }
                                    }
                                ]
                            }
                        }
                    })
                    .to_string(),
                )
                    .into_response()
            }),
        );

        let url = spawn_mock_anilist(router).await;
        let client = AniListClient::new(url, build_http_client());
        let resp = client.map_mal_ids(&[1, 0, -5, 1, 5114]).await.unwrap();

        assert!(!resp.rate_limited);
        assert_eq!(resp.rate_limit_remaining, Some(27));
        assert_eq!(resp.matched.len(), 1);
        assert_eq!(resp.matched[0].mal_id, 1);
        assert_eq!(resp.matched[0].anilist_id, 1);
        assert_eq!(resp.matched[0].title, "Cowboy Bebop");
        assert_eq!(resp.matched[0].year, "1998");
        assert_eq!(resp.matched[0].episodes, Some(26));
    }

    #[tokio::test]
    async fn map_mal_ids_surfaces_429_retry_after() {
        let router = Router::new().route(
            "/graphql",
            post(|| async {
                let mut headers = AxumHeaderMap::new();
                headers.insert("retry-after", AxumHeaderValue::from_static("14"));
                (StatusCode::TOO_MANY_REQUESTS, headers, "rate limited").into_response()
            }),
        );

        let url = spawn_mock_anilist(router).await;
        let client = AniListClient::new(url, build_http_client());
        let resp = client.map_mal_ids(&[1, 5114]).await.unwrap();

        assert!(resp.rate_limited);
        assert_eq!(resp.retry_after_sec, Some(14));
        assert_eq!(resp.rate_limit_remaining, Some(0));
        assert!(resp.matched.is_empty());
    }

    #[tokio::test]
    async fn map_mal_ids_validates_empty_and_batch_cap() {
        let client = AniListClient::new("http://127.0.0.1:1/unused", build_http_client());

        let empty = client.map_mal_ids(&[0, -1]).await.unwrap();
        assert!(empty.matched.is_empty());
        assert!(!empty.rate_limited);

        let too_many: Vec<i32> = (1..=51).collect();
        let err = client.map_mal_ids(&too_many).await.unwrap_err();
        assert!(matches!(err, AnimeError::InvalidArgument(_)));
    }
}
