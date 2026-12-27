//! VegaPlay as a catalog provider. Browse, search and details use the shared catalog types;
//! media stays in the site's own embedded player, addressed by [`player_url`].
//!
//! Ids: a title is its IMDb id (`tt5753856`), a season `tt5753856:2`, an episode `tt5753856:2:3`.
use crate::netmirror::{
    Episode, EpisodePage, Home, Lang, Ott, Poster, Row, SearchItem, Season, Slide, TitleDetail,
};
use serde_json::Value;
use std::{collections::HashSet, sync::OnceLock, time::Duration};

const ROOT: &str = "https://vegaplay.im";
const MAX_SEASON: u32 = 999;
const MAX_EPISODE: u32 = 9999;
const MAX_BYTES: usize = 4_000_000;
const HERO_SLIDES: usize = 6;

/// Home rows, as the site's own catalog filters.
const ROWS: [(&str, &str, &str); 8] = [
    ("Movies", "type", "movie"),
    ("Series", "type", "series"),
    ("Hollywood", "industry", "hollywood"),
    ("Bollywood", "industry", "bollywood"),
    ("South Indian", "tag", "south"),
    ("Korean", "industry", "korean"),
    ("Action", "genre", "action"),
    ("Comedy", "genre", "comedy"),
];

fn valid(id: &str) -> bool {
    id.strip_prefix("tt")
        .is_some_and(|n| (7..=10).contains(&n.len()) && n.bytes().all(|b| b.is_ascii_digit()))
}

fn number(raw: &str, max: u32) -> Option<u32> {
    if raw.is_empty() || !raw.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    raw.parse().ok().filter(|n| *n <= max)
}

/// The site's player-only page for a movie (`tt…`) or an episode (`tt…:season:episode`).
pub fn player_url(content_id: &str) -> Result<String, String> {
    let parts: Vec<&str> = content_id.split(':').collect();
    if valid(parts[0]) {
        match parts[1..] {
            [] => return Ok(format!("{ROOT}/{}", parts[0])),
            [s, e] => {
                if let (Some(s), Some(e @ 1..)) = (number(s, MAX_SEASON), number(e, MAX_EPISODE)) {
                    return Ok(format!("{ROOT}/series/{}/s-{s:02}/ep-{e:02}", parts[0]));
                }
            }
            _ => {}
        }
    }
    Err("Invalid VegaPlay title or episode.".into())
}

fn string(v: &Value) -> String {
    v.as_str().unwrap_or_default().trim().to_owned()
}

fn strings(v: &Value) -> Vec<String> {
    v.as_array()
        .map(|a| a.iter().map(string).filter(|s| !s.is_empty()).collect())
        .unwrap_or_default()
}

/// A TMDB image, or empty: artwork is never loaded from anywhere else.
fn image(raw: &str) -> String {
    url::Url::parse(raw)
        .ok()
        .filter(|u| {
            u.scheme() == "https"
                && u.host_str() == Some("image.tmdb.org")
                && u.path().starts_with("/t/p/")
        })
        .map(|u| u.to_string())
        .unwrap_or_default()
}

fn image_file(size: &str, file: &Value) -> String {
    let file = string(file);
    let file = file.trim_start_matches('/');
    if file.is_empty() || file.contains('/') {
        return String::new();
    }
    image(&format!("https://image.tmdb.org/t/p/{size}/{file}"))
}

/// "NR" says nothing, so it is dropped.
fn age_rating(v: &Value) -> String {
    Some(string(v)).filter(|r| r != "NR").unwrap_or_default()
}

fn language(code: &str) -> Lang {
    let label = match code.to_ascii_uppercase().as_str() {
        "EN" => "English",
        "HI" => "Hindi",
        "TA" => "Tamil",
        "TE" => "Telugu",
        "ML" => "Malayalam",
        "KN" => "Kannada",
        "MR" => "Marathi",
        "BN" => "Bengali",
        "PA" => "Punjabi",
        "GU" => "Gujarati",
        "BHO" => "Bhojpuri",
        "JA" => "Japanese",
        "KO" => "Korean",
        "ZH" => "Chinese",
        "DE" => "German",
        "FR" => "French",
        "ES" => "Spanish",
        "IT" => "Italian",
        "PT" => "Portuguese",
        "AR" => "Arabic",
        "TH" => "Thai",
        "ID" => "Indonesian",
        "TR" => "Turkish",
        "NL" => "Dutch",
        "PL" => "Polish",
        "FI" => "Finnish",
        "HU" => "Hungarian",
        _ => code,
    };
    Lang {
        code: code.to_ascii_lowercase(),
        label: label.to_owned(),
    }
}

/// The usable rows of a search or filter response.
fn items(data: &Value) -> Result<Vec<&Value>, String> {
    let rows = data["items"]
        .as_array()
        .filter(|_| data["ok"] == true)
        .ok_or("VegaPlay’s catalog is unavailable.")?;
    let mut seen = HashSet::new();
    Ok(rows
        .iter()
        .filter(|v| {
            let id = v["imdb_id"].as_str().unwrap_or_default();
            valid(id)
                && !string(&v["title"]).is_empty()
                && matches!(v["media_type"].as_str(), Some("movie" | "series"))
                && seen.insert(id.to_owned())
        })
        .collect())
}

fn ott() -> String {
    Ott::Vega.as_str().to_owned()
}

fn build_home(lists: Vec<(&str, Value)>) -> Result<Home, String> {
    let mut rows = Vec::new();
    let mut heroes: Vec<Vec<Slide>> = Vec::new();
    for (title, data) in &lists {
        let Ok(found) = items(data) else { continue };
        if found.is_empty() {
            continue;
        }
        heroes.push(
            found
                .iter()
                .filter(|v| !image(&string(&v["backdrop"])).is_empty())
                .map(|v| Slide {
                    id: string(&v["imdb_id"]),
                    ott: ott(),
                    img: image(&string(&v["backdrop"])),
                    logo: String::new(),
                    desc: string(&v["overview"]),
                    rating: age_rating(&v["age_rating"]),
                    title: Some(string(&v["title"])),
                })
                .collect(),
        );
        rows.push(Row {
            title: (*title).to_owned(),
            layout: "v".into(),
            items: found
                .iter()
                .map(|v| Poster {
                    id: string(&v["imdb_id"]),
                    ott: ott(),
                    poster: image(&string(&v["poster"])),
                    title: Some(string(&v["title"])),
                })
                .collect(),
        });
    }
    if rows.is_empty() {
        return Err("VegaPlay couldn’t load its catalog.".into());
    }
    // Alternate the first two rows (movies and series), so the spotlight shows both.
    let mut slider: Vec<Slide> = Vec::new();
    let longest = heroes.iter().take(2).map(Vec::len).max().unwrap_or(0);
    for i in 0..longest {
        for slide in heroes.iter().take(2).filter_map(|list| list.get(i)) {
            if slider.len() < HERO_SLIDES && !slider.iter().any(|s| s.id == slide.id) {
                slider.push(slide.clone());
            }
        }
    }
    Ok(Home {
        ott: ott(),
        slider,
        rows,
    })
}

fn build_search(data: &Value) -> Result<Vec<SearchItem>, String> {
    Ok(items(data)?
        .into_iter()
        .map(|v| SearchItem {
            id: string(&v["imdb_id"]),
            ott: ott(),
            title: string(&v["title"]),
            poster: image(&string(&v["poster"])),
        })
        .collect())
}

fn build_movie(v: &Value) -> TitleDetail {
    TitleDetail {
        id: string(&v["imdb_id"]),
        ott: ott(),
        kind: "movie".into(),
        title: string(&v["title"]),
        year: string(&v["year"]),
        rating: age_rating(&v["age_rating"]),
        runtime: string(&v["runtime"]),
        quality: string(&v["quality"]),
        desc: string(&v["overview"]),
        backdrop: image(&string(&v["backdrop"])),
        poster: image(&string(&v["poster"])),
        langs: strings(&v["languages"]).iter().map(|c| language(c)).collect(),
        imdb_rating: String::new(),
        genres: strings(&v["genre_names"]),
        more_details: Vec::new(),
        seasons: Vec::new(),
        season_id: String::new(),
        episodes: None,
        suggest: Vec::new(),
    }
}

fn whole(v: &Value, max: u32) -> Option<u32> {
    v.as_u64().and_then(|n| u32::try_from(n).ok()).filter(|n| *n <= max)
}

/// Episode rows are `[number, title, overview, minutes, still, …]`.
fn build_episodes(id: &str, season: u32, rows: &Value) -> Vec<Episode> {
    let mut seen = HashSet::new();
    rows.as_array()
        .into_iter()
        .flatten()
        .filter_map(|ep| {
            let num = whole(&ep[0], MAX_EPISODE).filter(|n| *n > 0 && seen.insert(*n))?;
            Some(Episode {
                id: format!("{id}:{season}:{num}"),
                num: num as i32,
                title: string(&ep[1]),
                desc: string(&ep[2]),
                runtime: whole(&ep[3], 9999)
                    .filter(|m| *m > 0)
                    .map(|m| format!("{m}m"))
                    .unwrap_or_default(),
                still: image_file("w300", &ep[4]),
            })
        })
        .collect()
}

/// Bare numbered episodes, for seasons the site only gives a count for.
fn counted_episodes(id: &str, season: u32, count: i32) -> Vec<Episode> {
    (1..=count)
        .map(|num| Episode {
            id: format!("{id}:{season}:{num}"),
            num,
            title: String::new(),
            desc: String::new(),
            runtime: String::new(),
            still: String::new(),
        })
        .collect()
}

/// The provider's compact array keeps season rows at 19:
/// `[number, label, year, overview, _, episode count, languages, episodes or null]`.
fn build_series(v: &Value, id: &str) -> Result<TitleDetail, String> {
    let rows = v[19]
        .as_array()
        .filter(|_| v[1] == id)
        .ok_or("VegaPlay returned an unexpected series.")?;
    let mut lists = Vec::new();
    for row in rows {
        let Some(num) = whole(&row[0], MAX_SEASON) else {
            continue;
        };
        let listed = build_episodes(id, num, &row[7]);
        let count = (listed.len() as u32).max(whole(&row[5], MAX_EPISODE).unwrap_or(0));
        if count == 0 || lists.iter().any(|(s, _): &(Season, _)| s.number == num as i32) {
            continue;
        }
        let label = Some(string(&row[1])).filter(|l| !l.is_empty()).unwrap_or_else(|| {
            if num == 0 { "Specials".into() } else { format!("Season {num}") }
        });
        lists.push((
            Season {
                id: format!("{id}:{num}"),
                number: num as i32,
                label,
                episodes: count as i32,
                editions: Vec::new(),
            },
            listed,
        ));
    }
    // Specials sort last, so a series opens on its first real season.
    lists.sort_by_key(|(s, _)| (s.number == 0, s.number));
    let Some((first, listed)) = lists.first() else {
        return Err("No episodes are available yet.".into());
    };
    let season_id = first.id.clone();
    let episodes = (!listed.is_empty()).then(|| EpisodePage {
        items: listed.clone(),
        next_page: None,
    });
    Ok(TitleDetail {
        id: id.to_owned(),
        ott: ott(),
        kind: "series".into(),
        title: string(&v[2]),
        year: string(&v[6]),
        rating: age_rating(&v[7]),
        runtime: String::new(),
        quality: strings(&v[11]).pop().unwrap_or_default(),
        desc: string(&v[4]),
        backdrop: image_file("w1280", &v[12]),
        poster: image_file("w500", &v[13]),
        langs: v[10]
            .as_array()
            .into_iter()
            .flatten()
            .map(|l| Lang {
                code: string(&l[0]),
                label: string(&l[1]),
            })
            .filter(|l| !l.label.is_empty())
            .collect(),
        imdb_rating: String::new(),
        genres: strings(&v[9]),
        more_details: Vec::new(),
        seasons: lists.into_iter().map(|(s, _)| s).collect(),
        season_id,
        episodes,
        suggest: Vec::new(),
    })
}

/// Messages stay clear of the words the apps read as "this device is offline":
/// one unreachable provider must not lock the other catalogs.
async fn fetch(path: &str, params: &[(&str, &str)]) -> Result<Value, String> {
    static CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
    let client = match CLIENT.get() {
        Some(client) => client,
        None => {
            let built = reqwest::Client::builder()
                .redirect(reqwest::redirect::Policy::none())
                .timeout(Duration::from_secs(18))
                .build()
                .map_err(|_| "Couldn’t start VegaPlay.")?;
            CLIENT.get_or_init(|| built)
        }
    };
    let mut response = client
        .get(format!("{ROOT}{path}"))
        .query(params)
        .send()
        .await
        .map_err(|_| "VegaPlay didn’t respond. Try again.")?;
    if !response.status().is_success() {
        return Err(format!("VegaPlay returned {}.", response.status()));
    }
    let mut bytes = Vec::new();
    while let Some(chunk) = response
        .chunk()
        .await
        .map_err(|_| "Incomplete VegaPlay response.")?
    {
        if bytes.len() + chunk.len() > MAX_BYTES {
            return Err("VegaPlay response too large.".into());
        }
        bytes.extend_from_slice(&chunk)
    }
    serde_json::from_slice(&bytes).map_err(|_| "Invalid VegaPlay response.".into())
}

/// The spotlight and rows. A row that fails to load is left out.
pub async fn home() -> Result<Home, String> {
    let lists = futures_util::future::join_all(ROWS.iter().map(|(title, key, value)| async move {
        let data = fetch("/api/search.php", &[(*key, *value)]).await;
        data.map(|d| (*title, d))
    }))
    .await;
    if let Some(Err(first)) = lists.iter().find(|_| lists.iter().all(Result::is_err)) {
        return Err(first.clone());
    }
    build_home(lists.into_iter().flatten().collect())
}

pub async fn search(query: &str) -> Result<Vec<SearchItem>, String> {
    let q: String = query.trim().chars().take(120).collect();
    if q.is_empty() {
        return Ok(Vec::new());
    }
    build_search(&fetch("/api/search.php", &[("q", &q)]).await?)
}

pub async fn title(id: &str) -> Result<TitleDetail, String> {
    if !valid(id) {
        return Err("Invalid VegaPlay title.".into());
    }
    let found = fetch("/api/search.php", &[("q", id)]).await?;
    let row = items(&found)?
        .into_iter()
        .find(|v| v["imdb_id"] == id)
        .ok_or("VegaPlay doesn’t have this title any more.")?;
    if row["media_type"] == "movie" {
        return Ok(build_movie(row));
    }
    let mut detail = build_series(&fetch(&format!("/series/{id}"), &[("info", "1")]).await?, id)?;
    if detail.episodes.is_none() {
        let count = detail.seasons.first().map_or(0, |s| s.episodes);
        detail.episodes = Some(EpisodePage {
            items: season_episodes(id, detail.seasons[0].number as u32, count).await,
            next_page: None,
        });
    }
    Ok(detail)
}

/// Full episode rows, or numbered ones when the site can't supply them.
async fn season_episodes(id: &str, season: u32, count: i32) -> Vec<Episode> {
    let listed = fetch(
        &format!("/series/{id}"),
        &[("info", "1"), ("tms", &season.to_string())],
    )
    .await
    .ok()
    .filter(|v| v[1] == season)
    .map(|v| build_episodes(id, season, &v[2]))
    .unwrap_or_default();
    if listed.is_empty() {
        counted_episodes(id, season, count)
    } else {
        listed
    }
}

/// Every episode of a season comes at once, so there is only ever one page.
pub async fn season(season_id: &str) -> Result<EpisodePage, String> {
    let (id, num) = season_id
        .split_once(':')
        .and_then(|(id, n)| Some((id, number(n, MAX_SEASON)?)))
        .filter(|(id, _)| valid(id))
        .ok_or("Invalid VegaPlay season.")?;
    let mut items = season_episodes(id, num, 0).await;
    if items.is_empty() {
        let series = build_series(&fetch(&format!("/series/{id}"), &[("info", "1")]).await?, id)?;
        let count = series
            .seasons
            .iter()
            .find(|s| s.id == season_id)
            .map_or(0, |s| s.episodes);
        items = counted_episodes(id, num, count);
    }
    if items.is_empty() {
        return Err("No episodes are available yet.".into());
    }
    Ok(EpisodePage {
        items,
        next_page: None,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn strict_player_routes() {
        assert_eq!(player_url("tt5753856").unwrap(), "https://vegaplay.im/tt5753856");
        assert_eq!(
            player_url("tt5753856:2:102").unwrap(),
            "https://vegaplay.im/series/tt5753856/s-02/ep-102"
        );
        assert!(player_url("tt5753856:0:1").is_ok());
        for bad in [
            "", "tt5753856/..", "tt5753856:1", "tt5753856:1:0", "tt5753856:+1:1",
            "tt5753856:1:1:1", "tt5753856:1000:1", "tt5753856:1:../x",
        ] {
            assert!(player_url(bad).is_err(), "{bad}");
        }
    }

    fn item(id: &str, kind: &str) -> Value {
        json!({"imdb_id": id, "title": id, "media_type": kind, "year": "2020", "overview": "About",
            "age_rating": "NR", "languages": ["EN", "XX"], "genre_names": ["Drama"], "runtime": "2h 1m",
            "poster": "https://image.tmdb.org/t/p/w500/p.jpg",
            "backdrop": "https://image.tmdb.org/t/p/w1280/b.jpg"})
    }

    #[test]
    fn home_has_titled_portrait_rows_and_a_mixed_spotlight() {
        let list = |rows: Vec<Value>| json!({"ok": true, "items": rows});
        let home = build_home(vec![
            ("Movies", list(vec![item("tt0000001", "movie"), item("tt0000002", "movie")])),
            ("Series", list(vec![item("tt0000003", "series"), item("tt1", "series")])),
            ("Korean", list(vec![])),
            ("Action", json!({"ok": false})),
        ])
        .unwrap();
        assert_eq!(home.ott, "vega");
        assert_eq!(home.rows.iter().map(|r| r.title.as_str()).collect::<Vec<_>>(), ["Movies", "Series"]);
        assert!(home.rows.iter().all(|r| r.layout == "v" && r.items.iter().all(|i| i.title.is_some())));
        assert_eq!(
            home.slider.iter().map(|s| s.id.as_str()).collect::<Vec<_>>(),
            ["tt0000001", "tt0000003", "tt0000002"]
        );
        assert!(home.slider[0].rating.is_empty());
        assert!(build_home(vec![("Movies", json!({"ok": false}))]).is_err());
    }

    #[test]
    fn movie_details_fill_the_shared_shape() {
        let d = build_movie(&item("tt0000001", "movie"));
        assert_eq!((d.kind.as_str(), d.runtime.as_str()), ("movie", "2h 1m"));
        assert_eq!(d.langs.iter().map(|l| l.label.as_str()).collect::<Vec<_>>(), ["English", "XX"]);
        assert!(d.seasons.is_empty() && d.episodes.is_none());
    }

    #[test]
    fn series_opens_on_its_first_real_season() {
        let mut v = Value::Array(vec![Value::Null; 20]);
        v[1] = json!("tt5753856");
        v[2] = json!("Dark");
        v[12] = json!("back.jpg");
        v[13] = json!("../evil.jpg");
        v[19] = json!([
            [0, "Specials", null, null, 1, 1, null, null],
            [2, "", null, null, 1, 1, null, [[3, "Return", "Plot", 54, "s.jpg"], [3, "Twice"], [0, "Zero"]]],
            [1, "Season 1", null, null, 1, 2, null, null],
            ["x"]
        ]);
        assert!(build_series(&v, "tt1111111").is_err());
        let d = build_series(&v, "tt5753856").unwrap();
        assert_eq!(d.seasons.iter().map(|s| s.number).collect::<Vec<_>>(), [1, 2, 0]);
        assert_eq!(d.seasons[1].label, "Season 2");
        assert_eq!(d.season_id, "tt5753856:1");
        assert!(d.episodes.is_none());
        assert_eq!(d.backdrop, "https://image.tmdb.org/t/p/w1280/back.jpg");
        assert!(d.poster.is_empty());

        let eps = build_episodes("tt5753856", 2, &v[19][1][7]);
        assert_eq!(eps.len(), 1);
        assert_eq!((eps[0].id.as_str(), eps[0].runtime.as_str()), ("tt5753856:2:3", "54m"));
        assert!(player_url(&eps[0].id).is_ok());
        assert_eq!(counted_episodes("tt5753856", 1, 2)[1].id, "tt5753856:1:2");
    }

    #[test]
    fn rejects_bad_data() {
        assert!(image("https://image.tmdb.org.evil.example/t/p/x").is_empty());
        assert!(build_search(&json!({"ok": true, "items": []})).unwrap().is_empty());
        assert!(build_search(&json!({"ok": false, "items": []})).is_err());
        assert!(build_search(&json!("blocked")).is_err());
    }

    #[tokio::test]
    #[ignore = "live VegaPlay"]
    async fn live_catalog() {
        let (home, found, movie, show, second) = tokio::join!(
            home(), search("dark"), title("tt27730178"), title("tt5753856"), season("tt5753856:2")
        );
        let home = home.unwrap();
        assert_eq!(home.rows.len(), ROWS.len());
        assert_eq!(home.slider.len(), HERO_SLIDES);
        assert!(found.unwrap().iter().any(|i| i.id == "tt5753856"));
        assert_eq!(movie.unwrap().kind, "movie");
        let show = show.unwrap();
        let first = show.episodes.unwrap().items;
        assert_eq!((first.len(), first[0].title.as_str()), (10, "Secrets"));
        assert!(!first[0].still.is_empty());
        assert_eq!(second.unwrap().items.len(), 8);
    }
}
