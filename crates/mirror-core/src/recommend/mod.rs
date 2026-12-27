pub mod embedder;
pub mod scorer;
pub mod sources;

use std::collections::{HashMap, HashSet};
use std::path::Path;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, RwLock};

use chrono::Utc;
use futures_util::stream::{self, StreamExt};
use serde::{Deserialize, Serialize};

use crate::db::{AppDb, TasteStats};
use crate::netmirror::{NetMirrorClient, Ott, SearchItem, TitleDetail};

use self::embedder::{Model2VecManager, SemanticModelStatus};
use self::scorer::{
    countries_for_lang, rank_candidates, select_aspects_for_title, AspectDef, FilterOptions,
    ScoredCandidate, UserTasteContext,
};
use self::sources::{
    fetch_cinemeta_genre_deep, fetch_cinemeta_meta, fetch_wikidata_neighbors,
    fetch_wikipedia_sections, map_to_cinemeta_genre, normalize_title, parse_year_num,
    search_cinemeta_best, CandidateMeta,
};

const MIRROR_MEM_CAP: usize = 2048;
const GENRE_POOL_TTL_SEC: i64 = 1800;
const SHELVES_TTL_SEC: i64 = 600;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RecommendedTitle {
    pub ott: String,
    pub id: String,
    pub imdb_id: String,
    pub title: String,
    pub year: String,
    pub poster: String,
    pub imdb_rating: f64,
    pub reasons: Vec<String>,
    pub top_aspect: String,
    pub watched: bool,
    pub in_watchlist: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TitleRecommendationsResponse {
    pub anchor_imdb_id: String,
    pub aspects: Vec<AspectDef>,
    pub ratings: HashMap<String, i32>,
    pub items: Vec<RecommendedTitle>,
    pub personalized: bool,
    pub semantic_model: SemanticModelStatus,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DiscoverShelf {
    pub id: String,
    pub title: String,
    pub subtitle: String,
    pub items: Vec<RecommendedTitle>,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TitleRecommendRequest {
    pub ott: String,
    pub title_id: String,
    pub title: String,
    pub year: String,
    pub kind: String,
    pub genres: Vec<String>,
    pub desc: String,
    /// When `Some`, persists these ratings for (ott, title_id) and re-scores.
    /// When `None`, loads previously saved ratings for (ott, title_id).
    pub ratings: Option<HashMap<String, i32>>,
    #[serde(default)]
    pub filters: FilterOptions,
    pub personalize_override: Option<bool>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
struct MirrorMatchCache {
    found: bool,
    ott: String,
    id: String,
    poster: String,
    title: String,
}

type GenrePoolCache = HashMap<String, (i64, Vec<CandidateMeta>)>;
/// Expiry, viewing session and the shelves built for it.
type ShelvesCache = Option<(i64, u64, Vec<DiscoverShelf>)>;

/// What a shelf request started with, so its result cannot cross a profile switch.
struct ShelfView {
    db: AppDb,
    generation: u64,
    epoch: u64,
}

const SESSION_CHANGED: &str = "profile session changed";

pub struct Recommender {
    client: Arc<NetMirrorClient>,
    db: Arc<AppDb>,
    embedder: Arc<Model2VecManager>,
    mirror_cache: Arc<RwLock<HashMap<String, MirrorMatchCache>>>,
    genre_pool_cache: Arc<RwLock<GenrePoolCache>>,
    shelves_cache: Arc<RwLock<ShelvesCache>>,
    shelves_epoch: AtomicU64,
}

impl Recommender {
    pub fn new(client: Arc<NetMirrorClient>, db: Arc<AppDb>, data_dir: &Path) -> Self {
        Self {
            client,
            db,
            embedder: Arc::new(Model2VecManager::new(data_dir)),
            mirror_cache: Arc::new(RwLock::new(HashMap::new())),
            genre_pool_cache: Arc::new(RwLock::new(HashMap::new())),
            shelves_cache: Arc::new(RwLock::new(None)),
            shelves_epoch: AtomicU64::new(0),
        }
    }

    fn view(&self) -> Result<ShelfView, String> {
        let generation = self.db.session_generation();
        let epoch = self.shelves_epoch.load(Ordering::SeqCst);
        let db = self.db.pin().map_err(|e| e.to_string())?;
        Ok(ShelfView {
            db,
            generation,
            epoch,
        })
    }

    fn ensure_current(&self, view: &ShelfView) -> Result<(), String> {
        if self.db.session_generation() == view.generation {
            Ok(())
        } else {
            Err(SESSION_CHANGED.into())
        }
    }

    fn cached_shelves(&self, view: &ShelfView) -> Option<Vec<DiscoverShelf>> {
        let guard = self.shelves_cache.read().ok()?;
        let (expires, generation, shelves) = guard.as_ref()?;
        (*expires > Utc::now().timestamp() && *generation == view.generation)
            .then(|| shelves.clone())
    }

    /// Errors after a switch; skips caching if the library changed while computing.
    fn store_shelves(&self, view: &ShelfView, shelves: &[DiscoverShelf]) -> Result<(), String> {
        if let Ok(mut guard) = self.shelves_cache.write() {
            self.ensure_current(view)?;
            if self.shelves_epoch.load(Ordering::SeqCst) == view.epoch {
                let expires = Utc::now().timestamp() + SHELVES_TTL_SEC;
                *guard = Some((expires, view.generation, shelves.to_vec()));
            }
        }
        Ok(())
    }

    pub fn invalidate_shelves_cache(&self) {
        self.shelves_epoch.fetch_add(1, Ordering::SeqCst);
        if let Ok(mut g) = self.shelves_cache.write() {
            *g = None;
        }
    }

    pub fn invalidate_all_caches(&self) {
        self.invalidate_shelves_cache();
        if let Ok(mut g) = self.mirror_cache.write() {
            g.clear();
        }
        if let Ok(mut g) = self.genre_pool_cache.write() {
            g.clear();
        }
    }

    pub fn semantic_model_status(&self) -> SemanticModelStatus {
        self.embedder.status()
    }

    pub async fn download_semantic_model(&self) -> Result<SemanticModelStatus, String> {
        self.embedder
            .download_now(self.client.stream_client())
            .await
    }

    pub fn taste_stats(&self) -> Result<TasteStats, String> {
        self.db.taste_stats().map_err(|e| e.to_string())
    }

    pub fn clear_taste_history(&self) -> Result<TasteStats, String> {
        self.db.clear_taste_history().map_err(|e| e.to_string())?;
        self.invalidate_shelves_cache();
        self.db.taste_stats().map_err(|e| e.to_string())
    }

    pub fn clear_title_ratings(&self, ott: &str, title_id: &str) -> Result<(), String> {
        self.db
            .clear_title_aspect_ratings(ott, title_id)
            .map_err(|e| e.to_string())?;
        self.invalidate_shelves_cache();
        Ok(())
    }

    pub fn dismiss_title(
        &self,
        imdb_id: &str,
        title: &str,
        ott: &str,
        title_id: &str,
        top_aspect: &str,
    ) -> Result<(), String> {
        let key = if !imdb_id.trim().is_empty() {
            imdb_id.trim().to_string()
        } else {
            normalize_title(title)
        };
        if !key.is_empty() {
            self.db
                .dismiss_recommendation(&key, title, imdb_id)
                .map_err(|e| e.to_string())?;
        }
        let _ = self
            .db
            .record_rec_feedback(imdb_id, ott, title_id, top_aspect, "dismiss");
        self.invalidate_shelves_cache();
        Ok(())
    }

    pub fn record_open_feedback(
        &self,
        imdb_id: &str,
        ott: &str,
        title_id: &str,
        top_aspect: &str,
    ) -> Result<(), String> {
        self.db
            .record_rec_feedback(imdb_id, ott, title_id, top_aspect, "open")
            .map_err(|e| e.to_string())
    }

    async fn fetch_genre_pool_cached(&self, kind: &str, genre: &str) -> Vec<CandidateMeta> {
        let key = format!("{kind}:{genre}");
        let now = Utc::now().timestamp();
        if let Ok(guard) = self.genre_pool_cache.read() {
            if let Some((exp, items)) = guard.get(&key) {
                if *exp > now {
                    return items.clone();
                }
            }
        }
        let items =
            fetch_cinemeta_genre_deep(self.client.http_client(), &self.db, kind, genre).await;
        if !items.is_empty() {
            if let Ok(mut guard) = self.genre_pool_cache.write() {
                if guard.len() >= 48 {
                    guard.retain(|_, (exp, _)| *exp > now);
                }
                guard.insert(key, (now + GENRE_POOL_TTL_SEC, items.clone()));
            }
        }
        items
    }

    async fn fetch_genres_parallel(
        &self,
        kind: &str,
        genres: &[&'static str],
    ) -> Vec<CandidateMeta> {
        let g0 = genres.first().copied();
        let g1 = genres.get(1).copied();
        let g2 = genres.get(2).copied();

        let (c0, c1, c2) = tokio::join!(
            async {
                match g0 {
                    Some(g) => self.fetch_genre_pool_cached(kind, g).await,
                    None => Vec::new(),
                }
            },
            async {
                match g1 {
                    Some(g) => self.fetch_genre_pool_cached(kind, g).await,
                    None => Vec::new(),
                }
            },
            async {
                match g2 {
                    Some(g) => self.fetch_genre_pool_cached(kind, g).await,
                    None => Vec::new(),
                }
            },
        );
        let mut out = Vec::with_capacity(c0.len() + c1.len() + c2.len());
        out.extend(c0);
        out.extend(c1);
        out.extend(c2);
        out
    }

    /// Main smart-stateful hybrid recommender for a title's "More like this" section.
    pub async fn recommend_for_title(
        &self,
        req: TitleRecommendRequest,
    ) -> Result<TitleRecommendationsResponse, String> {
        let settings = self.db.get_settings().unwrap_or_default();
        if !settings.smart_recommendations {
            return Ok(TitleRecommendationsResponse {
                anchor_imdb_id: String::new(),
                aspects: Vec::new(),
                ratings: HashMap::new(),
                items: Vec::new(),
                personalized: false,
                semantic_model: self.embedder.status(),
            });
        }

        // Everything below reads and writes the viewer who asked.
        let view = self.view()?;

        // Lazily kick off background download of potion-base-8M (~29 MB) on first enabled use.
        self.embedder
            .ensure_background_download(self.client.stream_client().clone());

        let personalize = req
            .personalize_override
            .unwrap_or(settings.personalize_recommendations);

        let http = self.client.http_client();
        let cm_kind = if req.kind == "series" {
            "series"
        } else {
            "movie"
        };

        // Resolve known genres upfront so Cinemeta genre pools run IN PARALLEL with anchor metadata!
        let initial_source_genres: &[String] = if !req.filters.selected_genres.is_empty() {
            &req.filters.selected_genres
        } else {
            &req.genres
        };
        let mut initial_cm_genres: Vec<&'static str> = initial_source_genres
            .iter()
            .filter_map(|g| map_to_cinemeta_genre(g))
            .collect();
        initial_cm_genres.dedup();
        initial_cm_genres.truncate(3);

        // 1. Fetch anchor metadata, Wikipedia plot/reception, AND candidate genre pools concurrently
        let (cm_anchor, (wiki_plot, wiki_rec), initial_pool, embedder) = tokio::join!(
            search_cinemeta_best(http, &self.db, &req.title, &req.year, cm_kind),
            fetch_wikipedia_sections(http, &self.db, &req.title, &req.year, cm_kind),
            async {
                if initial_cm_genres.is_empty() {
                    Vec::new()
                } else {
                    self.fetch_genres_parallel(cm_kind, &initial_cm_genres)
                        .await
                }
            },
            self.embedder.get_if_ready_async(),
        );

        let mut anchor = cm_anchor.unwrap_or_else(|| CandidateMeta {
            imdb_id: String::new(),
            kind: cm_kind.to_string(),
            title: req.title.clone(),
            year: req.year.clone(),
            genres: req.genres.clone(),
            description: req.desc.clone(),
            ..Default::default()
        });
        if anchor.genres.is_empty() {
            anchor.genres = req.genres.clone();
        }
        if anchor.description.is_empty() {
            anchor.description = req.desc.clone();
        }
        anchor.wiki_plot = wiki_plot;
        anchor.wiki_reception = wiki_rec;

        let aspects = select_aspects_for_title(&anchor.genres);

        // 2. Load or save per-title chip ratings
        let ratings = match req.ratings {
            Some(map) => {
                let _ = view.db.save_title_aspect_ratings(
                    &req.ott,
                    &req.title_id,
                    &req.title,
                    &anchor.imdb_id,
                    &map,
                );
                self.invalidate_shelves_cache();
                map
            }
            None => view
                .db
                .get_title_aspect_ratings(&req.ott, &req.title_id)
                .unwrap_or_default(),
        };

        // 3. Populate candidate pool (only fetch fallback genres if initial_cm_genres was empty)
        let mut pool_map: HashMap<String, CandidateMeta> = HashMap::new();
        let genre_items = if !initial_pool.is_empty() {
            initial_pool
        } else {
            let mut cm_genres: Vec<&'static str> = anchor
                .genres
                .iter()
                .filter_map(|g| map_to_cinemeta_genre(g))
                .collect();
            cm_genres.dedup();
            if cm_genres.is_empty() {
                cm_genres.push("Thriller");
                cm_genres.push("Drama");
            }
            cm_genres.truncate(3);
            self.fetch_genres_parallel(cm_kind, &cm_genres).await
        };

        for item in genre_items {
            if !item.imdb_id.is_empty() {
                pool_map.entry(item.imdb_id.clone()).or_insert(item);
            }
        }

        // Only query slow Wikidata SPARQL graph when user explicitly asks for Cast or Director similarity
        let people_active = ratings.get("cast").copied().unwrap_or(0) > 0
            || ratings.get("director").copied().unwrap_or(0) > 0;
        if people_active && !anchor.imdb_id.is_empty() {
            let wd = fetch_wikidata_neighbors(http, &self.db, &anchor.imdb_id).await;
            if !wd.studio.is_empty() {
                anchor.studio = wd.studio.clone();
            }
            let missing_wd: Vec<String> = wd
                .neighbor_imdb_ids
                .into_iter()
                .filter(|id| !pool_map.contains_key(id))
                .take(6)
                .collect();
            if !missing_wd.is_empty() {
                let futs = missing_wd.into_iter().map(|id| {
                    let http = http.clone();
                    let db = Arc::clone(&self.db);
                    async move { fetch_cinemeta_meta(&http, &db, cm_kind, &id).await }
                });
                let fetched = futures_util::future::join_all(futs).await;
                for item in fetched.into_iter().flatten() {
                    pool_map.entry(item.imdb_id.clone()).or_insert(item);
                }
            }
        }

        let mut candidates: Vec<CandidateMeta> = pool_map.into_values().collect();

        // 4. Build smart-stateful user context from local SQLite
        let taste = self.build_taste_context(&view.db, personalize);

        // First-pass ranking (fast, <5ms) with hard genre gate & filters
        let mut ranked = rank_candidates(
            &anchor,
            &candidates,
            &ratings,
            &req.filters,
            &taste,
            embedder.as_deref(),
        );

        // Enrich top 5 candidates with single-request Wikipedia reception when craft axes are active
        let craft_active = ratings.get("dialogue").copied().unwrap_or(0) != 0
            || ratings.get("visuals").copied().unwrap_or(0) != 0
            || ratings.get("suspense").copied().unwrap_or(0) != 0
            || ratings.get("scares").copied().unwrap_or(0) != 0
            || ratings.get("twist").copied().unwrap_or(0) != 0
            || ratings.get("atmosphere").copied().unwrap_or(0) != 0;
        if craft_active && !ranked.is_empty() {
            let top_ids: HashSet<String> = ranked
                .iter()
                .take(5)
                .map(|r| r.meta.imdb_id.clone())
                .collect();
            let wiki_futs = candidates
                .iter()
                .enumerate()
                .filter(|(_, c)| top_ids.contains(&c.imdb_id) && c.wiki_reception.is_empty())
                .map(|(idx, c)| {
                    let http = http.clone();
                    let db = Arc::clone(&self.db);
                    let t = c.title.clone();
                    let y = c.year.clone();
                    let k = c.kind.clone();
                    async move {
                        let (p, r) = fetch_wikipedia_sections(&http, &db, &t, &y, &k).await;
                        (idx, p, r)
                    }
                });
            let enriched = futures_util::future::join_all(wiki_futs).await;
            let mut changed = false;
            for (idx, p, r) in enriched {
                if !p.is_empty() || !r.is_empty() {
                    candidates[idx].wiki_plot = p;
                    candidates[idx].wiki_reception = r;
                    changed = true;
                }
            }
            if changed {
                ranked = rank_candidates(
                    &anchor,
                    &candidates,
                    &ratings,
                    &req.filters,
                    &taste,
                    embedder.as_deref(),
                );
            }
        }

        // 5. Verify NetMirror playability with rank-ordered streaming early-stop
        let items = self
            .resolve_playable_batch(&ranked, &req.ott, &req.title_id, 12)
            .await;

        self.ensure_current(&view)?;
        Ok(TitleRecommendationsResponse {
            anchor_imdb_id: anchor.imdb_id,
            aspects,
            ratings,
            items,
            personalized: personalize,
            semantic_model: self.embedder.status(),
        })
    }

    /// Mood-clustered "Picked for you" shelves for DiscoverView (verified playable on Mirror).
    /// Strictly gated: returns empty unless Smart Suggestions + Personalize are enabled AND user has history.
    pub async fn discover_shelves(&self) -> Result<Vec<DiscoverShelf>, String> {
        let settings = self.db.get_settings().unwrap_or_default();
        if !settings.smart_recommendations || !settings.personalize_recommendations {
            return Ok(Vec::new());
        }

        let view = self.view()?;
        if let Some(cached) = self.cached_shelves(&view) {
            return Ok(cached);
        }

        // Gather ONLY real tuned titles or real watch history (never trigger on empty/watchlist-only state!)
        let rated_titles = view.db.get_positively_rated_titles(6).unwrap_or_default();
        let watch_history: Vec<_> = view
            .db
            .all_watch_progress(40)
            .unwrap_or_default()
            .into_iter()
            .filter(|w| w.completed || w.position_sec >= 120.0)
            .collect();

        if rated_titles.is_empty() && watch_history.is_empty() {
            return Ok(Vec::new());
        }

        self.embedder
            .ensure_background_download(self.client.stream_client().clone());

        let http = self.client.http_client();
        let taste = self.build_taste_context(&view.db, true);

        let mut raw_anchors: Vec<(String, String, String, String, String)> = Vec::new();
        let mut seen_norm = HashSet::new();

        for r in rated_titles {
            let n = normalize_title(&r.title);
            if !n.is_empty() && seen_norm.insert(n) {
                raw_anchors.push((r.ott, r.title_id, r.title, String::new(), "movie".into()));
            }
        }
        for w in watch_history {
            let n = normalize_title(&w.title);
            if !n.is_empty() && seen_norm.insert(n) {
                let kind = if !w.ep_label.is_empty() {
                    "series"
                } else {
                    "movie"
                };
                raw_anchors.push((w.ott, w.title_id, w.title, String::new(), kind.into()));
            }
            if raw_anchors.len() >= 6 {
                break;
            }
        }

        if raw_anchors.is_empty() {
            return Ok(Vec::new());
        }

        // Resolve up to 4 anchor titles on Cinemeta + load embedder in parallel
        let anchor_futs = raw_anchors
            .into_iter()
            .take(4)
            .map(|(ott, tid, title, year, kind)| {
                let http = http.clone();
                let db = Arc::clone(&self.db);
                async move {
                    let meta = search_cinemeta_best(&http, &db, &title, &year, &kind).await;
                    meta.map(|m| (ott, tid, m))
                }
            });
        let (resolved_raw, embedder) = tokio::join!(
            futures_util::future::join_all(anchor_futs),
            self.embedder.get_if_ready_async(),
        );
        let resolved_anchors: Vec<(String, String, CandidateMeta)> =
            resolved_raw.into_iter().flatten().collect();

        if resolved_anchors.is_empty() {
            return Ok(Vec::new());
        }

        // Cluster anchors into up to 2 distinct mood shelves by primary genre so moods don't blur
        let mut chosen_anchors: Vec<(String, String, CandidateMeta)> = Vec::new();
        let mut used_primary_genres: HashSet<String> = HashSet::new();
        for a in resolved_anchors {
            let primary =
                a.2.genres
                    .first()
                    .map(|g| g.to_lowercase())
                    .unwrap_or_else(|| "general".into());
            if used_primary_genres.insert(primary) {
                chosen_anchors.push(a);
            }
            if chosen_anchors.len() >= 2 {
                break;
            }
        }

        let mut shelves = Vec::new();
        let mut global_used_ids: HashSet<String> = HashSet::new();

        for (idx, (ott, tid, anchor)) in chosen_anchors.into_iter().enumerate() {
            let cm_kind = if anchor.kind == "series" {
                "series"
            } else {
                "movie"
            };
            let mut cm_genres: Vec<&'static str> = anchor
                .genres
                .iter()
                .take(2)
                .filter_map(|g| map_to_cinemeta_genre(g))
                .collect();
            cm_genres.dedup();
            if cm_genres.is_empty() {
                cm_genres.push("Thriller");
            }

            let genre_items = self.fetch_genres_parallel(cm_kind, &cm_genres).await;
            let mut pool_map: HashMap<String, CandidateMeta> = HashMap::new();
            for item in genre_items {
                if !item.imdb_id.is_empty() && !global_used_ids.contains(&item.imdb_id) {
                    pool_map.entry(item.imdb_id.clone()).or_insert(item);
                }
            }
            let candidates: Vec<CandidateMeta> = pool_map.into_values().collect();
            let saved_ratings = view
                .db
                .get_title_aspect_ratings(&ott, &tid)
                .unwrap_or_default();

            let ranked = rank_candidates(
                &anchor,
                &candidates,
                &saved_ratings,
                &FilterOptions::default(),
                &taste,
                embedder.as_deref(),
            );
            let unseen_ranked: Vec<ScoredCandidate> =
                ranked.into_iter().filter(|r| !r.watched).collect();

            let items = self
                .resolve_playable_batch(&unseen_ranked, &ott, &tid, 10)
                .await;
            if items.len() >= 3 {
                for it in &items {
                    if !it.imdb_id.is_empty() {
                        global_used_ids.insert(it.imdb_id.clone());
                    }
                }
                let subtitle = if !saved_ratings.is_empty() {
                    let liked: Vec<&str> = saved_ratings
                        .iter()
                        .filter(|(_, &v)| v > 0)
                        .map(|(k, _)| k.as_str())
                        .take(2)
                        .collect();
                    if !liked.is_empty() {
                        format!("Tuned for {}", liked.join(" & "))
                    } else {
                        anchor
                            .genres
                            .iter()
                            .take(2)
                            .cloned()
                            .collect::<Vec<_>>()
                            .join(" · ")
                    }
                } else {
                    anchor
                        .genres
                        .iter()
                        .take(2)
                        .cloned()
                        .collect::<Vec<_>>()
                        .join(" · ")
                };

                shelves.push(DiscoverShelf {
                    id: format!("for-you-{idx}-{}", anchor.imdb_id),
                    title: format!("Because you liked {}", anchor.title),
                    subtitle,
                    items,
                });
            }
        }

        self.store_shelves(&view, &shelves)?;
        Ok(shelves)
    }

    fn build_taste_context(&self, db: &AppDb, personalize: bool) -> UserTasteContext {
        let now = Utc::now().timestamp();
        let all_prog = db.all_watch_progress(200).unwrap_or_default();
        let mut completed_norm_titles = HashSet::new();
        let mut abandoned_texts = Vec::new();

        for p in all_prog {
            let norm = normalize_title(&p.title);
            if norm.is_empty() {
                continue;
            }
            let ratio = if p.duration_sec > 60.0 {
                p.position_sec / p.duration_sec
            } else {
                0.0
            };
            if p.completed || ratio >= 0.85 {
                completed_norm_titles.insert(norm);
            } else if personalize
                && p.position_sec >= 300.0
                && ratio > 0.0
                && ratio < 0.25
                && (now - p.updated_at) > 7 * 86_400
            {
                let cache_key = format!("title:{}:{}", p.ott, p.title_id);
                if let Ok(Some(raw)) = self.db.get_catalog_cache(&cache_key) {
                    if let Ok(detail) = serde_json::from_str::<TitleDetail>(&raw) {
                        abandoned_texts.push(format!(
                            "{} {}",
                            detail.genres.join(" "),
                            detail.desc
                        ));
                    }
                }
            }
        }

        let watchlist_norm_titles: HashSet<String> = db.list_watchlist()
            .unwrap_or_default()
            .into_iter()
            .map(|w| normalize_title(&w.title))
            .filter(|s| !s.is_empty())
            .collect();

        let dismissed_keys = db.list_dismissed_keys().unwrap_or_default();

        let (learned_aspect_priors, feedback_boosts, preferred_countries) = if personalize {
            let priors = db.get_decayed_aspect_priors(45.0).unwrap_or_default();
            let fb = db.get_feedback_aspect_boosts().unwrap_or_default();
            let mut countries = HashSet::new();
            let settings = db.get_settings().unwrap_or_default();
            for c in countries_for_lang(&settings.default_audio_lang) {
                countries.insert((*c).to_string());
            }
            for tp in db.all_track_prefs().unwrap_or_default() {
                if let Some(lang) = tp.audio_lang {
                    for c in countries_for_lang(&lang) {
                        countries.insert((*c).to_string());
                    }
                }
            }
            (priors, fb, countries)
        } else {
            (HashMap::new(), HashMap::new(), HashSet::new())
        };

        UserTasteContext {
            personalize,
            learned_aspect_priors,
            feedback_boosts,
            completed_norm_titles,
            watchlist_norm_titles,
            dismissed_keys,
            abandoned_texts,
            preferred_countries,
        }
    }

    async fn resolve_playable_batch(
        &self,
        ranked: &[ScoredCandidate],
        anchor_ott: &str,
        anchor_title_id: &str,
        target_count: usize,
    ) -> Vec<RecommendedTitle> {
        let mut results = Vec::with_capacity(target_count);
        let mut seen_nm = HashSet::new();

        // Stream top 48 candidates at concurrency 12 in STRICT rank order and stop the instant we hit target_count.
        let mut resolved_stream = stream::iter(ranked.iter().take(48).cloned())
            .map(|cand| {
                let client = Arc::clone(&self.client);
                let db = Arc::clone(&self.db);
                let mem_cache = Arc::clone(&self.mirror_cache);
                let preferred_ott = anchor_ott.to_string();
                async move {
                    let matched =
                        resolve_on_mirror(&client, &db, &mem_cache, &cand.meta, &preferred_ott)
                            .await?;
                    Some((cand, matched))
                }
            })
            .buffered(12);

        while let Some(entry) = resolved_stream.next().await {
            let Some((cand, nm)) = entry else {
                continue;
            };
            if nm.ott == anchor_ott && nm.id == anchor_title_id {
                continue;
            }
            let dedup = format!("{}:{}", nm.ott, nm.id);
            if !seen_nm.insert(dedup) {
                continue;
            }
            results.push(RecommendedTitle {
                ott: nm.ott,
                id: nm.id,
                imdb_id: cand.meta.imdb_id,
                title: cand.meta.title,
                year: cand.meta.year,
                poster: if !nm.poster.is_empty() {
                    nm.poster
                } else {
                    cand.meta.poster
                },
                imdb_rating: cand.meta.imdb_rating,
                reasons: cand.reasons,
                top_aspect: cand.top_aspect,
                watched: cand.watched,
                in_watchlist: cand.in_watchlist,
            });
            if results.len() >= target_count {
                break;
            }
        }

        results
    }
}

async fn resolve_on_mirror(
    client: &NetMirrorClient,
    db: &AppDb,
    mem_cache: &RwLock<HashMap<String, MirrorMatchCache>>,
    cand: &CandidateMeta,
    preferred_ott: &str,
) -> Option<MirrorMatchCache> {
    let norm = normalize_title(&cand.title);
    if norm.is_empty() {
        return None;
    }
    let cache_key = format!("nm_play:{norm}:{}", cand.year.trim());

    // 1. Hot in-memory lookup
    if let Ok(guard) = mem_cache.read() {
        if let Some(cached) = guard.get(&cache_key) {
            return cached.found.then_some(cached.clone());
        }
    }

    // 2. SQLite lookup
    if let Ok(Some(raw)) = db.get_catalog_cache(&cache_key) {
        if let Ok(cached) = serde_json::from_str::<MirrorMatchCache>(&raw) {
            if let Ok(mut guard) = mem_cache.write() {
                if guard.len() >= MIRROR_MEM_CAP {
                    guard.clear();
                }
                guard.insert(cache_key, cached.clone());
            }
            return cached.found.then_some(cached);
        }
    }

    // 3. Preferred-OTT-first search (1 HTTP call when present on current OTT instead of 3!)
    let items = if let Some(pref) = Ott::from_str_opt(preferred_ott).filter(|o| o.is_netmirror()) {
        let pref_items = client.search(pref, &cand.title).await.unwrap_or_default();
        let has_exact_pref = pref_items
            .iter()
            .any(|it| normalize_title(&it.title) == norm);
        if has_exact_pref {
            pref_items
        } else {
            let others: [Ott; 2] = match pref {
                Ott::Nf => [Ott::Pv, Ott::Hs],
                Ott::Pv => [Ott::Nf, Ott::Hs],
                Ott::Hs | Ott::Anime | Ott::Vega => [Ott::Nf, Ott::Pv],
            };
            let (a, b) = tokio::join!(
                client.search(others[0], &cand.title),
                client.search(others[1], &cand.title),
            );
            let mut combined = pref_items;
            if let Ok(list) = a {
                combined.extend(list);
            }
            if let Ok(list) = b {
                combined.extend(list);
            }
            combined
        }
    } else {
        client.search_all(&cand.title).await
    };

    let best = pick_best_mirror_match(&items, &norm, preferred_ott);

    // If a title has multiple versions / remakes, verify year on the best match when ambiguous
    let final_match = if let Some(hit) = best {
        if let Some(target_year) = parse_year_num(&cand.year) {
            let exact_count = items
                .iter()
                .filter(|it| normalize_title(&it.title) == norm)
                .count();
            if exact_count > 1 {
                if let Some(ott_enum) = Ott::from_str_opt(&hit.ott).filter(|o| !o.is_anime()) {
                    let t_cache = format!("title:{}:{}", hit.ott, hit.id);
                    let year_ok = if let Ok(Some(raw)) = db.get_catalog_cache(&t_cache) {
                        serde_json::from_str::<TitleDetail>(&raw)
                            .ok()
                            .and_then(|d| parse_year_num(&d.year))
                            .map(|y| (y - target_year).abs() <= 2)
                            .unwrap_or(true)
                    } else if let Ok(detail) = client.title(ott_enum, &hit.id).await {
                        if let Ok(json) = serde_json::to_string(&detail) {
                            let _ = db.set_catalog_cache(&t_cache, &json, 1800);
                        }
                        parse_year_num(&detail.year)
                            .map(|y| (y - target_year).abs() <= 2)
                            .unwrap_or(true)
                    } else {
                        true
                    };
                    if year_ok {
                        Some(hit)
                    } else {
                        None
                    }
                } else {
                    Some(hit)
                }
            } else {
                Some(hit)
            }
        } else {
            Some(hit)
        }
    } else {
        None
    };

    let entry = match final_match {
        Some(m) => MirrorMatchCache {
            found: true,
            ott: m.ott,
            id: m.id,
            poster: m.poster,
            title: m.title,
        },
        None => MirrorMatchCache {
            found: false,
            ott: String::new(),
            id: String::new(),
            poster: String::new(),
            title: String::new(),
        },
    };

    if let Ok(mut guard) = mem_cache.write() {
        if guard.len() >= MIRROR_MEM_CAP {
            guard.clear();
        }
        guard.insert(cache_key.clone(), entry.clone());
    }

    if let Ok(json) = serde_json::to_string(&entry) {
        let ttl = if entry.found { 24 * 3600 } else { 6 * 3600 };
        let _ = db.set_catalog_cache(&cache_key, &json, ttl);
    }

    entry.found.then_some(entry)
}

fn pick_best_mirror_match(
    items: &[SearchItem],
    target_norm: &str,
    preferred_ott: &str,
) -> Option<SearchItem> {
    let mut best: Option<(f64, SearchItem)> = None;
    for item in items {
        let item_norm = normalize_title(&item.title);
        if item_norm.is_empty() {
            continue;
        }
        let mut score = if item_norm == target_norm {
            10.0
        } else if item_norm.starts_with(target_norm) && (item_norm.len() - target_norm.len()) <= 6 {
            7.0
        } else {
            continue;
        };

        if item.ott == preferred_ott {
            score += 0.5;
        }
        match &best {
            Some((bs, _)) if score <= *bs => {}
            _ => best = Some((score, item.clone())),
        }
    }
    best.map(|(_, item)| item)
}

#[cfg(test)]
mod profile_cache_tests {
    use super::*;
    use crate::db::NewProfile;

    #[test]
    fn a_switch_discards_cached_and_outgoing_shelves() {
        let db = Arc::new(AppDb::open_in_memory().unwrap());
        let main = db.profile_id().unwrap();
        let guest = db
            .create_profile(&NewProfile { name: "Guest".into(), ..Default::default() })
            .unwrap()
            .profile
            .id;
        let client = Arc::new(NetMirrorClient::new());
        let recommender = Recommender::new(client, Arc::clone(&db), &std::env::temp_dir());
        let shelf = vec![DiscoverShelf {
            id: "s".into(),
            title: "Because you liked Dark".into(),
            subtitle: String::new(),
            items: Vec::new(),
        }];

        let view = recommender.view().unwrap();
        recommender.store_shelves(&view, &shelf).unwrap();
        assert!(recommender.cached_shelves(&recommender.view().unwrap()).is_some());

        db.unlock_profile(&guest, None).unwrap();
        assert!(recommender.cached_shelves(&recommender.view().unwrap()).is_none());
        assert!(recommender.store_shelves(&view, &shelf).is_err());
        assert!(recommender.cached_shelves(&recommender.view().unwrap()).is_none());

        // An invalidation while computing must not be overwritten by the older result.
        db.unlock_profile(&main, None).unwrap();
        let view = recommender.view().unwrap();
        recommender.invalidate_shelves_cache();
        recommender.store_shelves(&view, &shelf).unwrap();
        assert!(recommender.cached_shelves(&recommender.view().unwrap()).is_none());
    }
}
