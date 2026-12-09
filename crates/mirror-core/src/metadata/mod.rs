use std::sync::Arc;

use serde::{Deserialize, Serialize};
use serde_json::Value;

use crate::db::AppDb;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct EnrichedMetadata {
    pub tmdb_id: i64,
    pub rating: f64,
    pub vote_count: i64,
    pub tagline: String,
    pub genres: Vec<String>,
    pub cast: Vec<CastMember>,
    pub trailer_key: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CastMember {
    pub name: String,
    pub character: String,
    pub profile: Option<String>,
}

pub async fn fetch_tmdb_metadata(
    http: &reqwest::Client,
    db: &Arc<AppDb>,
    api_key: &str,
    title: &str,
    year: &str,
    kind: &str,
) -> Result<Option<EnrichedMetadata>, String> {
    let key = api_key.trim();
    if key.is_empty() || title.trim().is_empty() {
        return Ok(None);
    }

    let cache_key = format!("tmdb:{kind}:{}:{}", title.to_lowercase(), year);
    if let Ok(Some(cached)) = db.get_catalog_cache(&cache_key) {
        if let Ok(parsed) = serde_json::from_str::<EnrichedMetadata>(&cached) {
            return Ok(Some(parsed));
        }
    }

    let media_type = if kind == "series" { "tv" } else { "movie" };
    let search_url = format!("https://api.themoviedb.org/3/search/{media_type}");
    let is_bearer = key.len() > 40 || key.contains('.');

    let mut req = http.get(&search_url).query(&[("query", title)]);
    if !year.is_empty() {
        let y_key = if media_type == "tv" {
            "first_air_date_year"
        } else {
            "year"
        };
        req = req.query(&[(y_key, year)]);
    }
    req = if is_bearer {
        req.bearer_auth(key)
    } else {
        req.query(&[("api_key", key)])
    };

    let resp = req
        .send()
        .await
        .map_err(|e| format!("tmdb search failed: {e}"))?;
    if !resp.status().is_success() {
        return Ok(None);
    }

    let search_val: Value = resp.json().await.map_err(|e| e.to_string())?;
    let Some(tmdb_id) = search_val
        .get("results")
        .and_then(|r| r.as_array())
        .and_then(|arr| arr.first())
        .and_then(|first| first.get("id"))
        .and_then(|v| v.as_i64())
    else {
        return Ok(None);
    };

    let detail_url = format!("https://api.themoviedb.org/3/{media_type}/{tmdb_id}");
    let mut dreq = http
        .get(&detail_url)
        .query(&[("append_to_response", "credits,videos")]);
    dreq = if is_bearer {
        dreq.bearer_auth(key)
    } else {
        dreq.query(&[("api_key", key)])
    };

    let dresp = dreq
        .send()
        .await
        .map_err(|e| format!("tmdb detail failed: {e}"))?;
    if !dresp.status().is_success() {
        return Ok(None);
    }

    let detail: Value = dresp.json().await.map_err(|e| e.to_string())?;

    let rating = detail
        .get("vote_average")
        .and_then(|v| v.as_f64())
        .unwrap_or(0.0);
    let vote_count = detail
        .get("vote_count")
        .and_then(|v| v.as_i64())
        .unwrap_or(0);
    let tagline = detail
        .get("tagline")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_string();

    let genres = detail
        .get("genres")
        .and_then(|v| v.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|g| g.get("name").and_then(|n| n.as_str()).map(String::from))
                .collect()
        })
        .unwrap_or_default();

    let cast = detail
        .pointer("/credits/cast")
        .and_then(|v| v.as_array())
        .map(|arr| {
            arr.iter()
                .take(8)
                .filter_map(|c| {
                    let name = c.get("name")?.as_str()?.to_string();
                    let character = c
                        .get("character")
                        .and_then(|v| v.as_str())
                        .unwrap_or("")
                        .to_string();
                    let profile = c
                        .get("profile_path")
                        .and_then(|v| v.as_str())
                        .map(|p| format!("https://image.tmdb.org/t/p/w185{p}"));
                    Some(CastMember {
                        name,
                        character,
                        profile,
                    })
                })
                .collect()
        })
        .unwrap_or_default();

    let trailer_key = detail
        .pointer("/videos/results")
        .and_then(|v| v.as_array())
        .and_then(|arr| {
            arr.iter()
                .find(|v| {
                    v.get("site").and_then(|s| s.as_str()) == Some("YouTube")
                        && v.get("type").and_then(|t| t.as_str()) == Some("Trailer")
                })
                .and_then(|v| v.get("key").and_then(|k| k.as_str()).map(String::from))
        });

    let enriched = EnrichedMetadata {
        tmdb_id,
        rating,
        vote_count,
        tagline,
        genres,
        cast,
        trailer_key,
    };

    if let Ok(json) = serde_json::to_string(&enriched) {
        let _ = db.set_catalog_cache(&cache_key, &json, 7 * 24 * 3600);
    }

    Ok(Some(enriched))
}
