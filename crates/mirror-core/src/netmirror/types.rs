use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Ott {
    Nf,
    Pv,
    Hs,
    Anime,
    Vega,
}

impl Ott {
    pub fn as_str(&self) -> &'static str {
        match self {
            Ott::Nf => "nf",
            Ott::Pv => "pv",
            Ott::Hs => "hs",
            Ott::Anime => "anime",
            Ott::Vega => "vega",
        }
    }

    pub fn display_name(&self) -> &'static str {
        match self {
            Ott::Nf => "Netflix",
            Ott::Pv => "Prime Video",
            Ott::Hs => "Hotstar",
            Ott::Anime => "Anime",
            Ott::Vega => "VegaPlay",
        }
    }

    pub fn from_str_opt(s: &str) -> Option<Self> {
        match s.trim().to_ascii_lowercase().as_str() {
            "nf" | "netflix" => Some(Ott::Nf),
            "pv" | "prime" | "primevideo" => Some(Ott::Pv),
            "hs" | "hotstar" => Some(Ott::Hs),
            "anime" => Some(Ott::Anime),
            "vega" | "vegaplay" => Some(Ott::Vega),
            _ => None,
        }
    }

    pub fn is_anime(self) -> bool {
        matches!(self, Ott::Anime)
    }

    /// Served by NetMirror itself: token playback, casting and native downloads.
    pub fn is_netmirror(self) -> bool {
        matches!(self, Ott::Nf | Ott::Pv | Ott::Hs)
    }

    pub fn netmirror_all() -> [Ott; 3] {
        [Ott::Nf, Ott::Pv, Ott::Hs]
    }

    pub fn all() -> [Ott; 5] {
        [Ott::Nf, Ott::Pv, Ott::Hs, Ott::Anime, Ott::Vega]
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Home {
    pub ott: String,
    pub slider: Vec<Slide>,
    pub rows: Vec<Row>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Slide {
    pub id: String,
    pub ott: String,
    pub img: String,
    pub logo: String,
    pub desc: String,
    pub rating: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub title: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Row {
    pub title: String,
    pub layout: String, // "h" or "v"
    pub items: Vec<Poster>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Poster {
    pub id: String,
    pub ott: String,
    pub poster: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub title: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SearchItem {
    pub id: String,
    pub ott: String,
    pub title: String,
    pub poster: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DetailFact {
    pub key: String,
    pub value: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TitleDetail {
    pub id: String,
    pub ott: String,
    #[serde(rename = "type")]
    pub kind: String, // "movie" or "series"
    pub title: String,
    pub year: String,
    pub rating: String,
    pub runtime: String,
    pub quality: String,
    pub desc: String,
    pub backdrop: String,
    pub poster: String,
    pub langs: Vec<Lang>,
    pub imdb_rating: String,
    pub genres: Vec<String>,
    pub more_details: Vec<DetailFact>,
    pub seasons: Vec<Season>,
    pub season_id: String,
    pub episodes: Option<EpisodePage>,
    pub suggest: Vec<Poster>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Lang {
    pub code: String,
    pub label: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SeasonEdition {
    pub id: String,
    pub code: String,
    pub label: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Season {
    pub id: String,
    pub number: i32,
    pub label: String,
    pub episodes: i32,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub editions: Vec<SeasonEdition>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Episode {
    pub id: String,
    pub num: i32,
    pub title: String,
    pub desc: String,
    pub runtime: String,
    pub still: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct EpisodePage {
    pub items: Vec<Episode>,
    pub next_page: Option<i32>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ResolvedStream {
    pub url: String,
    pub referer: String,
    pub title: String,
    pub ep: String,
    pub ep_title: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TokenStatus {
    pub has_token: bool,
    pub issued_at: Option<i64>,
    pub age_hours: Option<f64>,
}

pub fn token_issued_at(token: &str) -> Option<i64> {
    let parts: Vec<&str> = token.split("::").collect();
    if parts.len() < 3 {
        return None;
    }
    parts[2].parse::<i64>().ok()
}
