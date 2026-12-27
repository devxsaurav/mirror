use std::collections::HashMap;
use std::sync::{Mutex, RwLock};
use std::time::Duration;

use reqwest::header::{HeaderMap, HeaderName, HeaderValue, USER_AGENT};
use reqwest::Url;
use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};
use thiserror::Error;

use crate::discovery::parse_explicit_imdb_rating_text;
use super::types::*;
use super::wire::*;

pub const DEFAULT_BASE_URL: &str = "https://tv.imgcdn.kim/newtv/";
pub const STREAM_REFERER: &str = "https://net52.cc";
pub const REQUESTED_WITH: &str = "NetmirrorNewTV v1.0";
pub const API_USER_AGENT: &str =
    "Mozilla/5.0 (X11; Linux x86_64; rv:130.0) Gecko/20100101 Firefox/130.0 /OS.GatuNewTV v1.0";

fn default_base_url() -> String {
    DEFAULT_BASE_URL.to_string()
}

fn default_requested_with() -> String {
    REQUESTED_WITH.to_string()
}

fn default_api_user_agent() -> String {
    API_USER_AGENT.to_string()
}

fn default_stream_referer() -> String {
    STREAM_REFERER.to_string()
}

/// Configurable NetMirror upstream API endpoints and headers (parity with Android `AppPrefs`).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ApiConfig {
    #[serde(default = "default_base_url")]
    pub base_url: String,
    #[serde(default = "default_requested_with")]
    pub requested_with: String,
    #[serde(default = "default_api_user_agent")]
    pub user_agent: String,
    #[serde(default = "default_stream_referer")]
    pub stream_referer: String,
}

impl Default for ApiConfig {
    fn default() -> Self {
        Self {
            base_url: default_base_url(),
            requested_with: default_requested_with(),
            user_agent: default_api_user_agent(),
            stream_referer: default_stream_referer(),
        }
    }
}

impl ApiConfig {
    /// Trims whitespace, validates URLs and headers, falls back to compiled defaults
    /// for blank/invalid fields, strips query/fragment from `base_url`, and ensures
    /// `base_url` ends with a trailing `/`.
    pub fn normalized(&self) -> Self {
        let base_url = {
            let trimmed = self.base_url.trim();
            let has_triple_slash = trimmed.to_ascii_lowercase().starts_with("http:///")
                || trimmed.to_ascii_lowercase().starts_with("https:///");
            if has_triple_slash {
                DEFAULT_BASE_URL.to_string()
            } else {
                Url::parse(trimmed)
                    .ok()
                    .filter(|u| {
                        matches!(u.scheme(), "http" | "https")
                            && u.host_str().is_some_and(|h| !h.is_empty())
                    })
                    .map(|mut u| {
                        u.set_query(None);
                        u.set_fragment(None);
                        let mut s = u.to_string();
                        if !s.ends_with('/') {
                            s.push('/');
                        }
                        s
                    })
                    .unwrap_or_else(|| DEFAULT_BASE_URL.to_string())
            }
        };
        let requested_with = {
            let v = self.requested_with.trim();
            if v.is_empty() {
                REQUESTED_WITH.to_string()
            } else {
                v.to_string()
            }
        };
        let user_agent = {
            let v = self.user_agent.trim();
            if v.is_empty() {
                API_USER_AGENT.to_string()
            } else {
                v.to_string()
            }
        };
        let stream_referer = {
            let v = self.stream_referer.trim();
            if v.is_empty() || HeaderValue::from_str(v).is_err() {
                STREAM_REFERER.to_string()
            } else {
                v.to_string()
            }
        };
        Self {
            base_url,
            requested_with,
            user_agent,
            stream_referer,
        }
    }
}

#[derive(Debug, Error)]
pub enum NetMirrorError {
    #[error("upstream error: {0}")]
    Upstream(String),
    #[error("network error on {route}: {source}")]
    Http {
        route: String,
        #[source]
        source: reqwest::Error,
    },
    #[error("upstream HTTP {status} on {route}")]
    Status { route: String, status: u16 },
    #[error("decode error on {route}: {source}")]
    Decode {
        route: String,
        #[source]
        source: serde_json::Error,
    },
    #[error("title not found: {ott}/{id}")]
    NotFound { ott: String, id: String },
    #[error("no valid usertoken — OTP login required")]
    NoToken,
    #[error("invalid OTP: {0}")]
    BadOtp(String),
    #[error("invalid OTT platform: {0}")]
    InvalidOtt(String),
}

pub struct NetMirrorClient {
    pub(crate) anime_cache: std::sync::Arc<crate::anime::media_cache::MediaCache>,
    config: RwLock<ApiConfig>,
    http: reqwest::Client,
    stream_http: reqwest::Client,
    /// Maps OTT -> ep_poster template (episodes.php omits templates, so we reuse post.php's).
    stills: Mutex<HashMap<String, String>>,
}

impl NetMirrorClient {
    pub fn new() -> Self {
        Self::with_api_config(ApiConfig::default())
    }

    pub fn with_base_url(base_url: impl Into<String>) -> Self {
        Self::with_api_config(ApiConfig {
            base_url: base_url.into(),
            ..ApiConfig::default()
        })
    }

    pub fn with_api_config(config: ApiConfig) -> Self {
        let http = reqwest::Client::builder()
            .connect_timeout(Duration::from_secs(6))
            .timeout(Duration::from_secs(12))
            .tcp_nodelay(true)
            .tcp_keepalive(Duration::from_secs(15))
            .pool_max_idle_per_host(12)
            .pool_idle_timeout(Duration::from_secs(30))
            .http2_adaptive_window(true)
            .http2_keep_alive_interval(Duration::from_secs(20))
            .http2_keep_alive_timeout(Duration::from_secs(10))
            .build()
            .expect("reqwest api client");

        // Dedicated high-throughput client for HLS segments & artwork (no whole-body timeout).
        let stream_http = reqwest::Client::builder()
            .connect_timeout(Duration::from_secs(8))
            .read_timeout(Duration::from_secs(25))
            .tcp_nodelay(true)
            .tcp_keepalive(Duration::from_secs(15))
            .pool_max_idle_per_host(24)
            .pool_idle_timeout(Duration::from_secs(45))
            .http2_adaptive_window(true)
            .http2_keep_alive_interval(Duration::from_secs(20))
            .http2_keep_alive_timeout(Duration::from_secs(10))
            .build()
            .expect("reqwest stream client");

        Self {
            anime_cache: Default::default(),
            config: RwLock::new(config.normalized()),
            http,
            stream_http,
            stills: Mutex::new(HashMap::new()),
        }
    }

    pub fn api_config(&self) -> ApiConfig {
        self.config
            .read()
            .map(|g| g.clone())
            .unwrap_or_else(|e| e.into_inner().clone())
    }

    pub fn update_api_config(&self, config: ApiConfig) {
        let normalized = config.normalized();
        match self.config.write() {
            Ok(mut g) => *g = normalized,
            Err(e) => *e.into_inner() = normalized,
        }
    }

    pub fn base_url(&self) -> String {
        self.api_config().base_url
    }

    pub fn stream_referer(&self) -> String {
        self.api_config().stream_referer
    }

    pub fn http_client(&self) -> &reqwest::Client {
        &self.http
    }

    pub fn stream_client(&self) -> &reqwest::Client {
        &self.stream_http
    }

    async fn get_json<T: DeserializeOwned>(
        &self,
        ott: Option<&str>,
        route: &str,
        query: &[(&str, &str)],
        extra_headers: &[(&str, &str)],
    ) -> Result<T, NetMirrorError> {
        let cfg = self.api_config();
        let mut url = format!("{}{}", cfg.base_url, route);
        if !query.is_empty() {
            let encoded = url::form_urlencoded::Serializer::new(String::new())
                .extend_pairs(query.iter().copied())
                .finish();
            url.push('?');
            url.push_str(&encoded);
        }

        let mut headers = HeaderMap::new();
        headers.insert(
            HeaderName::from_static("x-requested-with"),
            HeaderValue::from_str(&cfg.requested_with)
                .unwrap_or_else(|_| HeaderValue::from_static(REQUESTED_WITH)),
        );
        headers.insert(
            USER_AGENT,
            HeaderValue::from_str(&cfg.user_agent)
                .unwrap_or_else(|_| HeaderValue::from_static(API_USER_AGENT)),
        );
        if let Some(o) = ott {
            if let Ok(v) = HeaderValue::from_str(o) {
                headers.insert(HeaderName::from_static("ott"), v);
            }
        }
        for (k, v) in extra_headers {
            if let (Ok(name), Ok(val)) = (
                HeaderName::from_bytes(k.as_bytes()),
                HeaderValue::from_str(v),
            ) {
                headers.insert(name, val);
            }
        }

        let resp = self
            .http
            .get(&url)
            .headers(headers)
            .send()
            .await
            .map_err(|source| NetMirrorError::Http {
                route: route.to_string(),
                source,
            })?;

        let status = resp.status().as_u16();
        if status != 200 {
            return Err(NetMirrorError::Status {
                route: route.to_string(),
                status,
            });
        }

        let bytes = resp.bytes().await.map_err(|source| NetMirrorError::Http {
            route: route.to_string(),
            source,
        })?;

        serde_json::from_slice(&bytes).map_err(|source| NetMirrorError::Decode {
            route: route.to_string(),
            source,
        })
    }

    pub async fn home(&self, ott: Ott) -> Result<Home, NetMirrorError> {
        if ott == Ott::Vega {
            return crate::vegaplay::home().await.map_err(NetMirrorError::Upstream);
        }
        if ott.is_anime() {
            return Err(NetMirrorError::InvalidOtt(ott.as_str().to_string()));
        }
        let ott_s = ott.as_str();
        let raw: RawHome = self.get_json(Some(ott_s), "main.php", &[], &[]).await?;
        let wide = if !raw.imgcdn_h.0.is_empty() {
            raw.imgcdn_h.0.as_str()
        } else {
            raw.imgcdn.0.as_str()
        };

        let slider = raw
            .slider
            .into_iter()
            .filter(|s| !s.id.0.is_empty())
            .map(|s| Slide {
                id: s.id.0,
                ott: ott_s.to_string(),
                img: s.img.0,
                logo: s.namelogo.0,
                desc: s.desc.0,
                rating: s.ua.0,
                title: None,
            })
            .collect();

        let mut rows = Vec::new();
        for p in raw.post {
            let (layout, tmpl) = if p.row.0 == "v" {
                ("v", raw.imgcdn_v.0.as_str())
            } else {
                ("h", wide)
            };
            let items: Vec<Poster> = p
                .ids
                .0
                .split(',')
                .map(str::trim)
                .filter(|id| !id.is_empty())
                .map(|id| Poster {
                    id: id.to_string(),
                    ott: ott_s.to_string(),
                    poster: fill_template(tmpl, id),
                    title: None,
                })
                .collect();
            if !items.is_empty() {
                rows.push(Row {
                    title: p.cate.0,
                    layout: layout.to_string(),
                    items,
                });
            }
        }

        Ok(Home {
            ott: ott_s.to_string(),
            slider,
            rows,
        })
    }

    pub async fn search(&self, ott: Ott, query: &str) -> Result<Vec<SearchItem>, NetMirrorError> {
        if ott == Ott::Vega {
            return crate::vegaplay::search(query).await.map_err(NetMirrorError::Upstream);
        }
        if ott.is_anime() {
            return Err(NetMirrorError::InvalidOtt(ott.as_str().to_string()));
        }
        let ott_s = ott.as_str();
        let raw: RawSearch = self
            .get_json(Some(ott_s), "search.php", &[("s", query)], &[])
            .await?;

        let items = raw
            .search_result
            .into_iter()
            .filter(|r| !r.id.0.is_empty())
            .map(|r| SearchItem {
                poster: fill_template(&raw.imgcdn.0, &r.id.0),
                id: r.id.0,
                ott: ott_s.to_string(),
                title: r.t.0,
            })
            .collect();
        Ok(items)
    }

    /// Parallel cross-OTT search across Netflix, Prime Video, and Hotstar.
    pub async fn search_all(&self, query: &str) -> Vec<SearchItem> {
        let (nf, pv, hs) = tokio::join!(
            self.search(Ott::Nf, query),
            self.search(Ott::Pv, query),
            self.search(Ott::Hs, query),
        );
        let mut out = Vec::new();
        // Interleave top results across platforms so no single OTT monopolizes above the fold.
        let mut lists: [Vec<SearchItem>; 3] = [
            nf.unwrap_or_default(),
            pv.unwrap_or_default(),
            hs.unwrap_or_default(),
        ];
        let max_len = lists.iter().map(Vec::len).max().unwrap_or(0);
        for i in 0..max_len {
            for list in &mut lists {
                if i < list.len() {
                    out.push(list[i].clone());
                }
            }
        }
        out
    }

    pub async fn title(&self, ott: Ott, id: &str) -> Result<TitleDetail, NetMirrorError> {
        if ott == Ott::Vega {
            return crate::vegaplay::title(id).await.map_err(NetMirrorError::Upstream);
        }
        if ott.is_anime() {
            return Err(NetMirrorError::InvalidOtt(ott.as_str().to_string()));
        }
        let ott_s = ott.as_str();
        let raw: RawPost = self
            .get_json(Some(ott_s), "post.php", &[("id", id)], &[])
            .await?;

        let kind = match raw.kind.0.as_str() {
            "m" => "movie",
            "t" => "series",
            _ => {
                return Err(NetMirrorError::NotFound {
                    ott: ott_s.to_string(),
                    id: id.to_string(),
                })
            }
        };

        let still_tmpl = raw.ep_poster.0.clone();
        if let Ok(mut guard) = self.stills.lock() {
            guard.insert(ott_s.to_string(), still_tmpl.clone());
        }

        let main_id = if raw.main_id.0.is_empty() {
            id.to_string()
        } else {
            raw.main_id.0
        };

        let langs = raw
            .lang
            .into_iter()
            .filter(|l| !l.l.0.is_empty())
            .map(|l| Lang {
                code: l.s.0,
                label: l.l.0,
            })
            .collect();

        let mut imdb_rating = String::new();
        let mut genres = Vec::new();
        let mut more_details = Vec::new();
        for md in raw.moredetails.into_iter().chain(raw.more_details) {
            if md.k.0.is_empty() || md.v.0.is_empty() {
                continue;
            }
            let kl = md.k.0.to_lowercase();
            if is_explicit_imdb_detail_key(&md.k.0) {
                if imdb_rating.is_empty() && parse_explicit_imdb_rating_text(&md.v.0).is_some() {
                    imdb_rating = md.v.0.clone();
                }
            } else if kl.contains("genre") && genres.is_empty() {
                genres =
                    md.v.0
                        .split(',')
                        .map(|g| g.trim().to_string())
                        .filter(|g| !g.is_empty())
                        .take(6)
                        .collect();
            } else {
                more_details.push(DetailFact {
                    key: md.k.0,
                    value: md.v.0,
                });
            }
        }

        if imdb_rating.is_empty() {
            for candidate in [
                raw.imdb_rating.0.as_str(),
                raw.imdb_rating_camel.0.as_str(),
                raw.imdb.0.as_str(),
            ] {
                if parse_explicit_imdb_rating_text(candidate).is_some() {
                    imdb_rating = candidate.trim().to_string();
                    break;
                }
            }
        }

        let suggest = raw
            .suggest
            .into_iter()
            .filter(|s| !s.id.0.is_empty())
            .map(|s| Poster {
                poster: fill_template(&raw.morelike_poster.0, &s.id.0),
                id: s.id.0,
                ott: ott_s.to_string(),
                title: None,
            })
            .collect();

        let mut seasons = Vec::new();
        let mut season_id = String::new();
        let mut episodes = None;

        if kind == "series" {
            for (idx, s) in raw.season.into_iter().enumerate() {
                let (label, number, ep_count) = parse_season_label(&s.s.0, idx);
                if s.selected {
                    season_id = s.id.0.clone();
                }
                seasons.push(Season {
                    id: s.id.0,
                    number,
                    label,
                    episodes: ep_count,
                    editions: Vec::new(),
                });
            }
            if season_id.is_empty() {
                if let Some(first) = seasons.first() {
                    season_id = first.id.clone();
                }
            }
            episodes = Some(build_episode_page(
                raw.episodes,
                raw.next_page_show.0,
                raw.next_page.0,
                &still_tmpl,
            ));
        }

        Ok(TitleDetail {
            backdrop: fill_template(&raw.main_poster.0, &main_id),
            poster: fill_template(&raw.morelike_poster.0, &main_id),
            id: main_id,
            ott: ott_s.to_string(),
            kind: kind.to_string(),
            title: raw.title.0,
            year: raw.year.0,
            rating: raw.ua.0,
            runtime: raw.runtime.0,
            quality: raw.hdsd.0,
            desc: raw.desc.0,
            langs,
            imdb_rating,
            genres,
            more_details,
            seasons,
            season_id,
            episodes,
            suggest,
        })
    }

    pub async fn season(
        &self,
        ott: Ott,
        season_id: &str,
        page: i32,
    ) -> Result<EpisodePage, NetMirrorError> {
        if ott == Ott::Vega {
            return crate::vegaplay::season(season_id).await.map_err(NetMirrorError::Upstream);
        }
        if ott.is_anime() {
            return Err(NetMirrorError::InvalidOtt(ott.as_str().to_string()));
        }
        let ott_s = ott.as_str();
        let page_str = page.max(1).to_string();
        let raw: RawEpisodesResp = self
            .get_json(
                Some(ott_s),
                "episodes.php",
                &[("id", season_id), ("page", &page_str)],
                &[],
            )
            .await?;

        let tmpl = self
            .stills
            .lock()
            .ok()
            .and_then(|g| g.get(ott_s).cloned())
            .unwrap_or_default();

        Ok(build_episode_page(
            raw.episodes,
            raw.next_page_show.0,
            raw.next_page.0,
            &tmpl,
        ))
    }

    pub async fn resolve(
        &self,
        ott: Ott,
        content_id: &str,
        usertoken: &str,
    ) -> Result<ResolvedStream, NetMirrorError> {
        if !ott.is_netmirror() {
            return Err(NetMirrorError::InvalidOtt(ott.as_str().to_string()));
        }
        if usertoken.trim().is_empty() {
            return Err(NetMirrorError::NoToken);
        }
        let ott_s = ott.as_str();
        let raw: RawPlayer = self
            .get_json(
                Some(ott_s),
                "player.php",
                &[("id", content_id)],
                &[("usertoken", usertoken.trim())],
            )
            .await?;

        if raw.status.0 == "otp" || !has_valid_stream_token(&raw.video_link.0) {
            return Err(NetMirrorError::NoToken);
        }

        let referer = if raw.referer.0.is_empty() {
            self.stream_referer()
        } else {
            raw.referer.0
        };

        Ok(ResolvedStream {
            url: raw.video_link.0,
            referer,
            title: raw.title.0,
            ep: raw.ep.0,
            ep_title: raw.ep_title.0,
        })
    }

    pub async fn otp_image(&self) -> Result<String, NetMirrorError> {
        let raw: RawOtp = self.get_json(None, "otp.php", &[], &[]).await?;
        Ok(raw.pub_msg_img.img.0)
    }

    pub async fn otp_login(&self, code: &str) -> Result<String, NetMirrorError> {
        let raw: RawOtp = self
            .get_json(None, "otp.php", &[], &[("otp", code.trim())])
            .await?;
        if raw.status.0 != "ok" || raw.usertoken.0.is_empty() {
            let msg = if raw.error_msg.0.is_empty() {
                "Invalid OTP".to_string()
            } else {
                raw.error_msg.0
            };
            return Err(NetMirrorError::BadOtp(msg));
        }
        Ok(raw.usertoken.0)
    }
}

impl Default for NetMirrorClient {
    fn default() -> Self {
        Self::new()
    }
}

fn is_explicit_imdb_detail_key(key: &str) -> bool {
    let normalized = key.trim().trim_end_matches(':').trim().to_ascii_lowercase();
    normalized == "imdb"
        || normalized.contains("imdb rating")
        || normalized.contains("imdb score")
}

fn has_valid_stream_token(link: &str) -> bool {
    let trimmed = link.trim();
    if trimmed.is_empty() {
        return false;
    }
    let token = Url::parse(trimmed)
        .ok()
        .and_then(|u| {
            u.query_pairs()
                .find(|(k, _)| k == "in")
                .map(|(_, v)| v.trim().to_string())
        })
        .or_else(|| {
            trimmed.split_once("in=").map(|(_, rest)| {
                rest.split(['&', '#'])
                    .next()
                    .unwrap_or("")
                    .trim()
                    .to_string()
            })
        });

    match token {
        Some(t) if !t.is_empty() => !t.to_ascii_lowercase().starts_with("unknown"),
        _ => false,
    }
}

fn build_episode_page(
    raw_episodes: Vec<Option<RawEpisode>>,
    next_page_show: i32,
    next_page: i32,
    still_tmpl: &str,
) -> EpisodePage {
    let items = raw_episodes
        .into_iter()
        .flatten()
        .filter(|e| !e.id.0.is_empty())
        .map(|e| Episode {
            still: fill_template(still_tmpl, &e.id.0),
            id: e.id.0,
            num: e.ep.0,
            title: e.t.0,
            desc: e.ep_desc.0,
            runtime: episode_runtime(&e.info),
        })
        .collect();

    let next = if next_page_show == 1 && next_page > 0 {
        Some(next_page)
    } else {
        None
    };

    EpisodePage {
        items,
        next_page: next,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_fill_template_and_season_parsing() {
        let url = fill_template(
            "https://imgcdn.kim/poster/341/------------------.jpg",
            "81234567",
        );
        assert_eq!(url, "https://imgcdn.kim/poster/341/81234567.jpg");

        let (label, num, eps) = parse_season_label("Season 2 (8 EP)", 0);
        assert_eq!(label, "Season 2");
        assert_eq!(num, 2);
        assert_eq!(eps, 8);
    }

    #[test]
    fn test_loose_wire_deserialization_netflix_movie() {
        let json = r#"{
            "main_id": 81234567,
            "title": "  Inception ",
            "type": "m",
            "year": 2010,
            "ua": "U/A 13+",
            "runtime": "2h 28m",
            "hdsd": "HD",
            "desc": "Dream heist.",
            "main_poster": "https://imgcdn.kim/poster/c/------------------.jpg",
            "morelike_poster": "https://imgcdn.kim/poster/341/------------------.jpg",
            "episodes": [null],
            "nextPageShow": null,
            "nextPage": "0",
            "suggest": [{"id": 999}]
        }"#;
        let raw: RawPost = serde_json::from_str(json).expect("should deserialize loose JSON");
        assert_eq!(raw.main_id.0, "81234567");
        assert_eq!(raw.title.0, "Inception");
        assert_eq!(raw.year.0, "2010");
        assert_eq!(raw.episodes.len(), 1);
        assert!(raw.episodes[0].is_none());
        assert_eq!(raw.next_page_show.0, 0);
    }

    #[test]
    fn test_search_miss_string_or_null() {
        let json = r#"{"imgcdn": "https://imgcdn.kim/poster/341/------------------.jpg", "searchResult": "No Result Found!"}"#;
        let raw: RawSearch = serde_json::from_str(json).expect("should handle string searchResult");
        assert!(raw.search_result.is_empty());
    }

    #[test]
    fn test_episode_runtime_across_otts() {
        let nf = vec![
            LooseString("E1".into()),
            LooseString("S1".into()),
            LooseString("38m".into()),
        ];
        let pv = vec![
            LooseString("Jun 23, 2026".into()),
            LooseString("U/A 16".into()),
            LooseString("1h 5m".into()),
        ];
        assert_eq!(episode_runtime(&nf), "38m");
        assert_eq!(episode_runtime(&pv), "1h 5m");
    }

    #[test]
    fn test_token_issued_at() {
        let tok =
            "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa::bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb::1759038420::ni";
        assert_eq!(token_issued_at(tok), Some(1759038420));
        assert_eq!(token_issued_at("invalid"), None);
    }

    #[test]
    fn test_has_valid_stream_token() {
        assert!(has_valid_stream_token(
            "https://tv.imgcdn.kim/newtv/hls/nf/123.m3u8?in=abc::def::1790701931::ni::t"
        ));
        assert!(!has_valid_stream_token(
            "https://tv.imgcdn.kim/newtv/hls/nf/123.m3u8"
        ));
        assert!(!has_valid_stream_token(
            "https://tv.imgcdn.kim/newtv/hls/nf/123.m3u8?in="
        ));
        assert!(!has_valid_stream_token(
            "https://tv.imgcdn.kim/newtv/hls/nf/123.m3u8?in=unknown::ni"
        ));
        assert!(!has_valid_stream_token(
            "https://tv.imgcdn.kim/newtv/hls/nf/123.m3u8?in=UNKNOWN::ni"
        ));
    }

    #[test]
    fn test_api_config_normalization_and_live_update() {
        let cfg = ApiConfig {
            base_url: "  https://mirror.example.com/api ".into(),
            requested_with: "  ".into(),
            user_agent: "CustomUA/1.0".into(),
            stream_referer: " https://ref.example.com ".into(),
        }
        .normalized();
        assert_eq!(cfg.base_url, "https://mirror.example.com/api/");
        assert_eq!(cfg.requested_with, REQUESTED_WITH);
        assert_eq!(cfg.user_agent, "CustomUA/1.0");
        assert_eq!(cfg.stream_referer, "https://ref.example.com");

        let client = NetMirrorClient::new();
        assert_eq!(client.base_url(), DEFAULT_BASE_URL);
        client.update_api_config(cfg.clone());
        assert_eq!(client.api_config(), cfg);
        assert_eq!(client.stream_referer(), "https://ref.example.com");
    }

    #[test]
    fn test_api_config_normalized_rejects_invalid_urls_and_headers() {
        // Strips query/fragment and ensures trailing slash
        let with_qf = ApiConfig {
            base_url: "https://mirror.example.com/api?foo=1#frag".into(),
            stream_referer: "https://ref.example.com".into(),
            ..ApiConfig::default()
        }
        .normalized();
        assert_eq!(with_qf.base_url, "https://mirror.example.com/api/");
        assert_eq!(with_qf.stream_referer, "https://ref.example.com");

        // Rejects non-http(s) schemes, malformed URLs, missing host, and invalid header values
        for bad_url in [
            "ftp://mirror.example.com/api",
            "javascript:alert(1)",
            "not a url",
            "http:///no-host",
            "https:///no-host",
            "   ",
        ] {
            let cfg = ApiConfig {
                base_url: bad_url.into(),
                ..ApiConfig::default()
            }
            .normalized();
            assert_eq!(cfg.base_url, DEFAULT_BASE_URL, "bad_url={bad_url}");
        }

        let bad_ref = ApiConfig {
            stream_referer: "https://evil.example\r\nX-Injected: 1".into(),
            ..ApiConfig::default()
        }
        .normalized();
        assert_eq!(bad_ref.stream_referer, STREAM_REFERER);
    }

    #[tokio::test]
    async fn test_title_preserves_explicit_provider_imdb_without_confusing_other_ratings() {
        use axum::extract::Query;
        use axum::routing::get;
        use axum::Router;

        let router = Router::new().route(
            "/post.php",
            get(|Query(params): Query<HashMap<String, String>>| async move {
                match params.get("id").map(String::as_str) {
                    Some("pv_with_imdb") => serde_json::json!({
                        "main_id": "pv_with_imdb",
                        "title": "Obsession",
                        "type": "m",
                        "year": "2026",
                        "ua": "U/A 18+ [A]",
                        "runtime": "1h 50m",
                        "hdsd": "HD",
                        "desc": "Thriller.",
                        "moredetails": [
                            {"k": "IMDB Rating", "v": "8"},
                            {"k": "IMDB Genres", "v": "Horror, Thriller"},
                            {"k": "Rating", "v": "95%"}
                        ]
                    })
                    .to_string(),
                    Some("pv_series_moredetails_imdb") => serde_json::json!({
                        "main_id": "pv_series_moredetails_imdb",
                        "title": "Breaking Bad",
                        "type": "t",
                        "year": "2008-2013",
                        "ua": "TV-MA",
                        "runtime": "49m",
                        "hdsd": "HD",
                        "desc": "Chemistry teacher turns to crime.",
                        "more_details": {"IMDb Score": "9.5/10", "Genre": "Crime, Drama"},
                        "season": [{"s": "Season 1 (7 EP)", "id": "s1", "selected": true}],
                        "episodes": []
                    })
                    .to_string(),
                    Some("hs_series_top_level_imdb") => serde_json::json!({
                        "main_id": "hs_series_top_level_imdb",
                        "title": "Fargo",
                        "type": "t",
                        "year": "2014-",
                        "ua": "U/A 16+",
                        "imdbRating": "8.9",
                        "runtime": "53m",
                        "hdsd": "HD",
                        "desc": "Anthology crime drama.",
                        "moredetails": [
                            {"k": "IMDb", "v": "tt2802850"},
                            {"k": "Rating", "v": "96%"}
                        ],
                        "season": [{"s": "Season 1 (10 EP)", "id": "s1", "selected": true}],
                        "episodes": []
                    })
                    .to_string(),
                    _ => serde_json::json!({
                        "main_id": "nf_no_imdb",
                        "title": "No Imdb Movie",
                        "type": "m",
                        "year": "2024",
                        "ua": "U/A 16+",
                        "imdb": "tt0133093",
                        "runtime": "2h",
                        "hdsd": "HD",
                        "desc": "Drama.",
                        "moredetails": [
                            {"k": "IMDb Rating", "v": "0.0"},
                            {"k": "Rating", "v": "92%"},
                            {"k": "Genre", "v": "Drama"}
                        ]
                    })
                    .to_string(),
                }
            }),
        );

        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        tokio::spawn(async move {
            let _ = axum::serve(listener, router).await;
        });

        let client = NetMirrorClient::with_base_url(format!("http://127.0.0.1:{port}/"));

        let with_imdb = client.title(Ott::Pv, "pv_with_imdb").await.unwrap();
        assert_eq!(with_imdb.imdb_rating, "8");
        assert_eq!(with_imdb.rating, "U/A 18+ [A]");
        assert!(with_imdb.more_details.iter().all(|f| !f.key.to_lowercase().contains("imdb")));

        let series_moredetails = client
            .title(Ott::Pv, "pv_series_moredetails_imdb")
            .await
            .unwrap();
        assert_eq!(series_moredetails.kind, "series");
        assert_eq!(series_moredetails.imdb_rating, "9.5/10");
        assert_eq!(series_moredetails.rating, "TV-MA");
        assert!(series_moredetails.more_details.is_empty());

        let series_top_level = client
            .title(Ott::Hs, "hs_series_top_level_imdb")
            .await
            .unwrap();
        assert_eq!(series_top_level.kind, "series");
        assert_eq!(series_top_level.imdb_rating, "8.9");
        assert_eq!(series_top_level.rating, "U/A 16+");
        assert_eq!(series_top_level.more_details.len(), 1);
        assert_eq!(series_top_level.more_details[0].key, "Rating");

        let without_imdb = client.title(Ott::Nf, "nf_no_imdb").await.unwrap();
        assert_eq!(without_imdb.imdb_rating, "");
        assert_eq!(without_imdb.rating, "U/A 16+");
        assert_eq!(without_imdb.more_details.len(), 1);
        assert_eq!(without_imdb.more_details[0].key, "Rating");
    }
}
