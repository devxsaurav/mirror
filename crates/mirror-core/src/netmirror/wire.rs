use std::sync::OnceLock;

use regex::Regex;
use serde::de::DeserializeOwned;
use serde::{Deserialize, Deserializer};
use serde_json::Value;

pub const ID_PLACEHOLDER: &str = "------------------";

/// Accepts JSON string, number, bool, or null, trimming outer whitespace.
#[derive(Debug, Clone, Default)]
pub struct LooseString(pub String);

impl<'de> Deserialize<'de> for LooseString {
    fn deserialize<D>(deserializer: D) -> Result<Self, D::Error>
    where
        D: Deserializer<'de>,
    {
        let val = Value::deserialize(deserializer)?;
        let s = match val {
            Value::Null => String::new(),
            Value::String(s) => s.trim().to_string(),
            Value::Number(n) => n.to_string(),
            Value::Bool(b) => b.to_string(),
            other => other.to_string(),
        };
        Ok(LooseString(s))
    }
}

/// Accepts JSON int, numeric string, or null (as 0).
#[derive(Debug, Clone, Copy, Default)]
pub struct LooseInt(pub i32);

impl<'de> Deserialize<'de> for LooseInt {
    fn deserialize<D>(deserializer: D) -> Result<Self, D::Error>
    where
        D: Deserializer<'de>,
    {
        let val = Value::deserialize(deserializer)?;
        let n = match val {
            Value::Null => 0,
            Value::Number(num) => num.as_i64().unwrap_or(0) as i32,
            Value::String(s) => s.trim().parse::<i32>().unwrap_or(0),
            Value::Bool(b) => i32::from(b),
            _ => 0,
        };
        Ok(LooseInt(n))
    }
}

/// Deserializes an array field that might be null, missing, or a non-array error string.
fn vec_or_empty<'de, D, T>(deserializer: D) -> Result<Vec<T>, D::Error>
where
    D: Deserializer<'de>,
    T: DeserializeOwned,
{
    let val = Value::deserialize(deserializer)?;
    match val {
        Value::Array(arr) => {
            let mut out = Vec::with_capacity(arr.len());
            for item in arr {
                if let Ok(parsed) = serde_json::from_value::<T>(item) {
                    out.push(parsed);
                }
            }
            Ok(out)
        }
        _ => Ok(Vec::new()),
    }
}

#[derive(Debug, Deserialize)]
pub struct RawHome {
    #[serde(default)]
    pub imgcdn: LooseString,
    #[serde(default)]
    pub imgcdn_h: LooseString,
    #[serde(default)]
    pub imgcdn_v: LooseString,
    #[serde(default, deserialize_with = "vec_or_empty")]
    pub slider: Vec<RawSlide>,
    #[serde(default, deserialize_with = "vec_or_empty")]
    pub post: Vec<RawRow>,
}

#[derive(Debug, Deserialize)]
pub struct RawSlide {
    #[serde(default)]
    pub id: LooseString,
    #[serde(default)]
    pub img: LooseString,
    #[serde(default)]
    pub desc: LooseString,
    #[serde(default)]
    pub ua: LooseString,
    #[serde(default)]
    pub namelogo: LooseString,
}

#[derive(Debug, Deserialize)]
pub struct RawRow {
    #[serde(default)]
    pub ids: LooseString,
    #[serde(default)]
    pub cate: LooseString,
    #[serde(default)]
    pub row: LooseString,
}

#[derive(Debug, Deserialize)]
pub struct RawSearch {
    #[serde(default)]
    pub imgcdn: LooseString,
    #[serde(default, rename = "searchResult", deserialize_with = "vec_or_empty")]
    pub search_result: Vec<RawSearchItem>,
}

#[derive(Debug, Deserialize)]
pub struct RawSearchItem {
    #[serde(default)]
    pub id: LooseString,
    #[serde(default)]
    pub t: LooseString,
}

#[derive(Debug, Deserialize)]
pub struct RawPost {
    #[serde(default)]
    pub main_id: LooseString,
    #[serde(default)]
    pub title: LooseString,
    #[serde(default, rename = "type")]
    pub kind: LooseString,
    #[serde(default)]
    pub year: LooseString,
    #[serde(default)]
    pub ua: LooseString,
    #[serde(default)]
    pub imdb: LooseString,
    #[serde(default)]
    pub imdb_rating: LooseString,
    #[serde(default, rename = "imdbRating")]
    pub imdb_rating_camel: LooseString,
    #[serde(default)]
    pub runtime: LooseString,
    #[serde(default)]
    pub hdsd: LooseString,
    #[serde(default)]
    pub desc: LooseString,
    #[serde(default)]
    pub main_poster: LooseString,
    #[serde(default)]
    pub ep_poster: LooseString,
    #[serde(default)]
    pub morelike_poster: LooseString,
    #[serde(default, deserialize_with = "vec_or_empty")]
    pub lang: Vec<RawLang>,
    #[serde(default, deserialize_with = "detail_facts")]
    pub moredetails: Vec<RawMoreDetail>,
    #[serde(default, deserialize_with = "detail_facts")]
    pub more_details: Vec<RawMoreDetail>,
    #[serde(default, deserialize_with = "vec_or_empty")]
    pub season: Vec<RawSeason>,
    #[serde(default, deserialize_with = "vec_or_empty")]
    pub episodes: Vec<Option<RawEpisode>>,
    #[serde(default, rename = "nextPageShow")]
    pub next_page_show: LooseInt,
    #[serde(default, rename = "nextPage")]
    pub next_page: LooseInt,
    #[serde(default, deserialize_with = "vec_or_empty")]
    pub suggest: Vec<RawSuggest>,
}

#[derive(Debug, Deserialize)]
pub struct RawLang {
    #[serde(default)]
    pub l: LooseString,
    #[serde(default)]
    pub s: LooseString,
}

#[derive(Debug, Deserialize)]
pub struct RawMoreDetail {
    #[serde(default)]
    pub k: LooseString,
    #[serde(default)]
    pub v: LooseString,
}

// Providers return either a list of {k, v} pairs or a map keyed by fact name.
fn detail_facts<'de, D: Deserializer<'de>>(de: D) -> Result<Vec<RawMoreDetail>, D::Error> {
    Ok(match Value::deserialize(de)? {
        Value::Object(map) => map.into_iter().filter_map(|(key, value)| {
            let v = serde_json::from_value(value).ok()?;
            Some(RawMoreDetail { k: LooseString(key), v })
        }).collect(),
        Value::Array(items) => items.into_iter()
            .filter_map(|item| serde_json::from_value(item).ok())
            .collect(),
        _ => Vec::new(),
    })
}

#[derive(Debug, Deserialize)]
pub struct RawSeason {
    #[serde(default)]
    pub s: LooseString,
    #[serde(default)]
    pub id: LooseString,
    #[serde(default)]
    pub selected: bool,
}

#[derive(Debug, Deserialize)]
pub struct RawEpisode {
    #[serde(default)]
    pub id: LooseString,
    #[serde(default)]
    pub t: LooseString,
    #[serde(default)]
    pub ep: LooseInt,
    #[serde(default)]
    pub ep_desc: LooseString,
    #[serde(default, deserialize_with = "vec_or_empty")]
    pub info: Vec<LooseString>,
}

#[derive(Debug, Deserialize)]
pub struct RawEpisodesResp {
    #[serde(default, deserialize_with = "vec_or_empty")]
    pub episodes: Vec<Option<RawEpisode>>,
    #[serde(default, rename = "nextPageShow")]
    pub next_page_show: LooseInt,
    #[serde(default, rename = "nextPage")]
    pub next_page: LooseInt,
}

#[derive(Debug, Deserialize)]
pub struct RawSuggest {
    #[serde(default)]
    pub id: LooseString,
}

#[derive(Debug, Deserialize)]
pub struct RawPlayer {
    #[serde(default)]
    pub status: LooseString,
    #[serde(default)]
    pub video_link: LooseString,
    #[serde(default)]
    pub referer: LooseString,
    #[serde(default)]
    pub title: LooseString,
    #[serde(default)]
    pub ep: LooseString,
    #[serde(default)]
    pub ep_title: LooseString,
}

#[derive(Debug, Deserialize)]
pub struct RawOtp {
    #[serde(default)]
    pub status: LooseString,
    #[serde(default)]
    pub usertoken: LooseString,
    #[serde(default)]
    pub error_msg: LooseString,
    #[serde(default)]
    pub pub_msg_img: RawPubMsgImg,
}

#[derive(Debug, Default, Deserialize)]
pub struct RawPubMsgImg {
    #[serde(default)]
    pub img: LooseString,
}

pub fn fill_template(tmpl: &str, id: &str) -> String {
    if tmpl.is_empty() || id.is_empty() {
        return String::new();
    }
    tmpl.replacen(ID_PLACEHOLDER, id, 1)
}

pub fn parse_season_label(s: &str, index: usize) -> (String, i32, i32) {
    static SEASON_LABEL_RE: OnceLock<Regex> = OnceLock::new();
    static SEASON_NUM_RE: OnceLock<Regex> = OnceLock::new();

    let label_re = SEASON_LABEL_RE
        .get_or_init(|| Regex::new(r"^(.*?)\s*\((\d+)\s*EP\)\s*$").expect("valid regex"));
    let num_re = SEASON_NUM_RE.get_or_init(|| Regex::new(r"(\d+)").expect("valid regex"));

    let mut label = s.to_string();
    let mut episodes = 0;
    if let Some(caps) = label_re.captures(s) {
        if let Some(m1) = caps.get(1) {
            label = m1.as_str().trim().to_string();
        }
        if let Some(m2) = caps.get(2) {
            episodes = m2.as_str().parse::<i32>().unwrap_or(0);
        }
    }

    let mut number = (index as i32) + 1;
    if let Some(m) = num_re.find(&label) {
        if let Ok(parsed) = m.as_str().parse::<i32>() {
            number = parsed;
        }
    }
    (label, number, episodes)
}

pub fn episode_runtime(info: &[LooseString]) -> String {
    static RUNTIME_RE: OnceLock<Regex> = OnceLock::new();
    let re = RUNTIME_RE.get_or_init(|| Regex::new(r"^(\d+h\s*)?(\d+m)?$").expect("valid regex"));

    let Some(last) = info.last() else {
        return String::new();
    };
    if !last.0.is_empty() && re.is_match(&last.0) {
        last.0.clone()
    } else {
        String::new()
    }
}
