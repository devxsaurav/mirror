use std::collections::HashMap;
use std::sync::Mutex;
use std::time::{Duration, Instant};

use reqwest::{Client, Method};
use serde::Deserialize;
use url::Url;

use super::http::request_bytes_timeout;
use super::types::{AudioEdition, SkipRanges, SkipSegment};

/// Flexible skip timestamp container used across provider JSON payloads.
/// Malformed optional metadata must never reject a playable source.
#[derive(Debug, Clone, Default, Deserialize)]
pub struct SkipFields {
    #[serde(default)]
    pub intro: Option<serde_json::Value>,
    #[serde(default)]
    pub outro: Option<serde_json::Value>,
    #[serde(default)]
    pub intro_chapter: Option<serde_json::Value>,
    #[serde(default)]
    pub outro_chapter: Option<serde_json::Value>,
    #[serde(default)]
    pub intro_start: Option<serde_json::Value>,
    #[serde(default)]
    pub intro_end: Option<serde_json::Value>,
    #[serde(default)]
    pub outro_start: Option<serde_json::Value>,
    #[serde(default)]
    pub outro_end: Option<serde_json::Value>,
    #[serde(default)]
    pub skip_data: Option<serde_json::Value>,
}

pub fn json_skip_number(val: Option<&serde_json::Value>) -> f64 {
    match val {
        Some(serde_json::Value::Number(n)) => n.as_f64().unwrap_or(f64::NAN),
        Some(serde_json::Value::String(s)) => s.trim().parse::<f64>().unwrap_or(f64::NAN),
        _ => f64::NAN,
    }
}

fn parse_skip_value(val: Option<&serde_json::Value>, source: &str) -> Option<SkipSegment> {
    let v = val?;
    if let Some(arr) = v.as_array() {
        if arr.len() == 2 {
            return SkipSegment::from_seconds(
                json_skip_number(arr.first()),
                json_skip_number(arr.get(1)),
                source,
            );
        }
    }
    if let Some(obj) = v.as_object() {
        return SkipSegment::from_seconds(
            json_skip_number(obj.get("start")),
            json_skip_number(obj.get("end")),
            source,
        );
    }
    None
}

impl SkipFields {
    pub fn to_ranges(&self) -> SkipRanges {
        let mut r = SkipRanges {
            intro: parse_skip_value(self.intro.as_ref(), "provider"),
            outro: parse_skip_value(self.outro.as_ref(), "provider"),
        };
        r = r.fill(SkipRanges {
            intro: parse_skip_value(self.intro_chapter.as_ref(), "provider"),
            outro: parse_skip_value(self.outro_chapter.as_ref(), "provider"),
        });
        r = r.fill(SkipRanges {
            intro: SkipSegment::from_seconds(
                json_skip_number(self.intro_start.as_ref()),
                json_skip_number(self.intro_end.as_ref()),
                "provider",
            ),
            outro: SkipSegment::from_seconds(
                json_skip_number(self.outro_start.as_ref()),
                json_skip_number(self.outro_end.as_ref()),
                "provider",
            ),
        });
        if let Some(nested) = self.skip_data.as_ref().and_then(|v| v.as_object()) {
            r = r.fill(SkipRanges {
                intro: parse_skip_value(nested.get("intro"), "provider"),
                outro: parse_skip_value(nested.get("outro"), "provider"),
            });
        }
        r
    }
}

/// Parses explicit opening/ending WebVTT chapter cues (`intro`/`opening`/`op`,
/// `outro`/`ending`/`ed`/`credits`). Generic chapters are ignored rather than guessed.
pub fn parse_chapter_ranges(text: &str) -> SkipRanges {
    let mut ranges = SkipRanges::default();
    let normalized = text.replace("\r\n", "\n").replace('\r', "\n");
    for block in normalized.split("\n\n") {
        let lines: Vec<&str> = block.trim().lines().collect();
        for (i, line) in lines.iter().enumerate() {
            if !line.contains("-->") || i + 1 >= lines.len() {
                continue;
            }
            let Some((start_s, end_rest)) = line.split_once("-->") else {
                continue;
            };
            let Some(end_s) = end_rest.split_whitespace().next() else {
                continue;
            };
            let seg = SkipSegment::from_seconds(
                parse_chapter_time(start_s.trim()),
                parse_chapter_time(end_s),
                "provider",
            );
            match lines[i + 1].trim().to_ascii_lowercase().as_str() {
                "intro" | "opening" | "op" => {
                    if ranges.intro.is_none() {
                        ranges.intro = seg;
                    }
                }
                "outro" | "ending" | "ending credits" | "ed" | "credits" => {
                    if ranges.outro.is_none() {
                        ranges.outro = seg;
                    }
                }
                _ => {}
            }
        }
    }
    ranges
}

fn parse_chapter_time(s: &str) -> f64 {
    let parts: Vec<&str> = s.split(':').collect();
    if parts.len() != 2 && parts.len() != 3 {
        return f64::NAN;
    }
    let mut total = 0.0_f64;
    for (i, part) in parts.iter().enumerate() {
        let Ok(n) = part.trim().parse::<f64>() else {
            return f64::NAN;
        };
        if !n.is_finite() || n < 0.0 || (i > 0 && n >= 60.0) {
            return f64::NAN;
        }
        total = total * 60.0 + n;
    }
    total
}

struct CachedSkip {
    ranges: SkipRanges,
    until: Instant,
}

/// Keyless AniSkip v2 client (`https://api.aniskip.com/v2/skip-times`).
/// Enriches skip ranges strictly after the player reports real media duration and verifies
/// `|episodeLength - durationSec| <= 2.0` so crowd-sourced timestamps never drift across cuts.
pub struct SkipClient {
    base_url: String,
    http: Client,
    cache: Mutex<HashMap<String, CachedSkip>>,
}

impl SkipClient {
    pub fn new(base_url: impl Into<String>, http: Client) -> Self {
        let base = base_url.into();
        let effective = if base.trim().is_empty() {
            "https://api.aniskip.com/v2/skip-times".to_string()
        } else {
            base
        };
        Self {
            base_url: effective,
            http,
            cache: Mutex::new(HashMap::new()),
        }
    }

    pub async fn get(
        &self,
        mal_id: i32,
        episode: i32,
        audio: AudioEdition,
        duration_ms: i64,
    ) -> SkipRanges {
        if mal_id < 1 || episode < 1 || duration_ms <= 0 {
            return SkipRanges::default();
        }
        let key = format!("{mal_id}:{episode}:{}:{duration_ms}", audio.as_str());
        if let Ok(guard) = self.cache.lock() {
            if let Some(entry) = guard.get(&key) {
                if Instant::now() < entry.until {
                    return entry.ranges.for_duration(duration_ms);
                }
            }
        }

        let duration_sec = (duration_ms as f64) / 1000.0;
        let base = self.base_url.trim_end_matches('/');
        let Ok(mut url) = Url::parse(&format!("{base}/{mal_id}/{episode}")) else {
            return SkipRanges::default();
        };
        url.query_pairs_mut()
            .append_pair("types[]", "op")
            .append_pair("types[]", "ed")
            .append_pair("episodeLength", &format!("{duration_sec:.3}"));

        #[derive(Deserialize)]
        struct Interval {
            #[serde(default, rename = "startTime")]
            start_time: f64,
            #[serde(default, rename = "endTime")]
            end_time: f64,
        }
        #[derive(Deserialize)]
        struct ResultItem {
            #[serde(default)]
            interval: Option<Interval>,
            #[serde(default, rename = "skipType")]
            skip_type: String,
            #[serde(default, rename = "episodeLength")]
            episode_length: f64,
        }
        #[derive(Deserialize)]
        struct Resp {
            #[serde(default)]
            found: bool,
            #[serde(default)]
            results: Vec<ResultItem>,
        }

        let mut ranges = SkipRanges::default();
        let mut ttl = Duration::from_secs(60);

        if let Ok(bytes) = request_bytes_timeout(
            &self.http,
            Method::GET,
            url.as_str(),
            None,
            None,
            Duration::from_secs(3),
        )
        .await
        {
            if let Ok(resp) = serde_json::from_slice::<Resp>(&bytes) {
                ttl = Duration::from_secs(600);
                if resp.found {
                    for item in resp.results {
                        if !item.episode_length.is_finite()
                            || item.episode_length <= 0.0
                            || (item.episode_length - duration_sec).abs() > 2.0
                        {
                            continue;
                        }
                        let Some(iv) = item.interval else {
                            continue;
                        };
                        let seg = SkipSegment::from_seconds(iv.start_time, iv.end_time, "aniskip");
                        if item.skip_type == "op" && ranges.intro.is_none() {
                            ranges.intro = seg;
                        } else if item.skip_type == "ed" && ranges.outro.is_none() {
                            ranges.outro = seg;
                        }
                    }
                    ranges = ranges.for_duration(duration_ms);
                    if !ranges.is_empty() {
                        ttl = Duration::from_secs(24 * 3600);
                    }
                }
            }
        }

        if let Ok(mut guard) = self.cache.lock() {
            if guard.len() >= 128 {
                if let Some(oldest_key) = guard
                    .iter()
                    .min_by_key(|(_, v)| v.until)
                    .map(|(k, _)| k.clone())
                {
                    guard.remove(&oldest_key);
                }
            }
            guard.insert(
                key,
                CachedSkip {
                    ranges: ranges.clone(),
                    until: Instant::now() + ttl,
                },
            );
        }

        ranges
    }
}
