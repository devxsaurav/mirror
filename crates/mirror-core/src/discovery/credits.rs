use super::*;

const QUERY: &str =
    include_str!("../../../../android-app/core-data/src/main/resources/cast.sparql");

#[derive(Debug, Serialize, Deserialize)]
pub struct CastMember {
    name: String,
    photo: Option<String>,
    character: Option<String>,
}

impl DiscoveryService {
    pub async fn title_cast(
        &self,
        title: &str,
        year: &str,
        kind: ImdbTitleKind,
    ) -> Vec<CastMember> {
        let Some(year) = parse_strict_title_year(year, kind) else {
            return vec![];
        };
        let name = normalize_title(title);
        let today = Utc::now().date_naive();
        if name.is_empty() || year > today.year() {
            return vec![];
        }
        let key = format!("credits:v1:{}:{year}:{name}", kind.as_str());
        if let Ok(Some(raw)) = self.db.get_catalog_cache(&key) {
            if let Ok(cast) = serde_json::from_str(&raw) {
                return cast;
            }
        }
        let Ok(cast) = self
            .fetch_cast(title.trim(), &name, year, kind, today)
            .await
        else {
            return vec![];
        };
        let ttl = if cast.is_empty() {
            IMDB_MISS_FRESH_TTL_SEC
        } else {
            IMDB_HIT_FRESH_TTL_SEC
        };
        if let Ok(raw) = serde_json::to_string(&cast) {
            let _ = self.db.set_catalog_cache(&key, &raw, ttl);
        }
        cast
    }

    async fn fetch_cast(
        &self,
        title: &str,
        name: &str,
        year: i32,
        kind: ImdbTitleKind,
        today: NaiveDate,
    ) -> Result<Vec<CastMember>, String> {
        let search = format!(
            "{}/catalog/{}/top/search={}.json",
            self.base_url,
            kind.as_str(),
            encode_path_value(title)
        );
        let data = self.fetch_json_bounded(&search).await?;
        let metas = data["metas"].as_array().ok_or("Missing search results")?;
        let matches = collect_strict_search_candidates(metas, kind, name, year, today);
        let [item] = matches.exact_year.as_slice() else {
            return Ok(vec![]);
        };
        if !valid_imdb_id(&item.imdb_id) || !matches.missing_year.is_empty() {
            return Ok(vec![]);
        }
        let query = QUERY.replace("IMDB_ID", &item.imdb_id);
        let url = format!(
            "https://query.wikidata.org/sparql?format=json&query={}",
            encode_path_value(&query)
        );
        let data = self.fetch_json_bounded(&url).await?;
        let rows = data["results"]["bindings"]
            .as_array()
            .ok_or("Missing credits")?;
        Ok(parse_cast(rows))
    }
}

fn parse_cast(rows: &[Value]) -> Vec<CastMember> {
    let mut seen = HashSet::new();
    rows.iter()
        .filter_map(|row| {
            let field = |key: &str| {
                row[key]["value"]
                    .as_str()
                    .map(str::trim)
                    .filter(|v| !v.is_empty())
            };
            let id = field("actor")?;
            let name = field("actorLabel")?;
            if id.rsplit('/').next() == Some(name) || !seen.insert(id) {
                return None;
            }
            let photo = field("photo").and_then(|url| {
                let path = url
                    .strip_prefix("http://")
                    .or_else(|| url.strip_prefix("https://"))?;
                path.starts_with("commons.wikimedia.org/wiki/Special:FilePath/")
                    .then(|| format!("https://{path}?width=250"))
            });
            Some(CastMember {
                name: name.into(),
                photo,
                character: field("role").map(str::to_owned),
            })
        })
        .collect()
}

#[test]
fn credits_deduplicate_and_keep_missing_portraits() {
    use serde_json::json;
    let actor = json!({"actor":{"value":"entity/Q1"},"actorLabel":{"value":"One"},"role":{"value":"Lead"},"photo":{"value":"http://commons.wikimedia.org/wiki/Special:FilePath/A.jpg"}});
    let cast = parse_cast(&[
        actor.clone(),
        actor,
        json!({"actor":{"value":"entity/Q2"},"actorLabel":{"value":"Two"},"photo":{"value":"https://other.example/p.jpg"}}),
        json!({"actor":{"value":"entity/Q3"},"actorLabel":{"value":"Q3"}}),
    ]);
    assert_eq!(cast.len(), 2);
    assert_eq!(cast[0].character.as_deref(), Some("Lead"));
    assert_eq!(
        cast[0].photo.as_deref(),
        Some("https://commons.wikimedia.org/wiki/Special:FilePath/A.jpg?width=250")
    );
    assert!(cast[1].photo.is_none());
}
