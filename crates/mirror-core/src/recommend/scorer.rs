use std::collections::{HashMap, HashSet};
use std::sync::OnceLock;

use serde::{Deserialize, Serialize};

use super::embedder::{cosine_sim, StaticEmbedder};
use super::sources::{normalize_title, parse_year_num, CandidateMeta};

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AspectDef {
    pub id: String,
    pub label: String,
}

#[derive(Debug, Clone, Default, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct FilterOptions {
    #[serde(default)]
    pub selected_genres: Vec<String>,
    pub mood: Option<String>,
    pub language: Option<String>,
    pub country: Option<String>,
    pub era: Option<String>,
}

#[derive(Debug, Clone)]
pub struct UserTasteContext {
    pub personalize: bool,
    pub learned_aspect_priors: HashMap<String, f64>,
    pub feedback_boosts: HashMap<String, f64>,
    pub completed_norm_titles: HashSet<String>,
    pub watchlist_norm_titles: HashSet<String>,
    pub dismissed_keys: HashSet<String>,
    pub abandoned_texts: Vec<String>,
    pub preferred_countries: HashSet<String>,
}

#[derive(Debug, Clone)]
pub struct ScoredCandidate {
    pub meta: CandidateMeta,
    pub score: f64,
    pub reasons: Vec<String>,
    pub top_aspect: String,
    pub watched: bool,
    pub in_watchlist: bool,
}

/// Returns 6 core genre-aware aspects (balanced 3×2 grid).
pub fn select_aspects_for_title(genres: &[String]) -> Vec<AspectDef> {
    let joined = genres
        .iter()
        .map(|g| g.to_lowercase())
        .collect::<Vec<_>>()
        .join(" ");

    if joined.contains("horror") || joined.contains("thriller") || joined.contains("mystery") {
        vec![
            AspectDef {
                id: "story".into(),
                label: "Story".into(),
            },
            AspectDef {
                id: "suspense".into(),
                label: "Suspense".into(),
            },
            AspectDef {
                id: "scares".into(),
                label: "Scares & Gore".into(),
            },
            AspectDef {
                id: "twist".into(),
                label: "Ending & Twist".into(),
            },
            AspectDef {
                id: "dialogue".into(),
                label: "Dialogue".into(),
            },
            AspectDef {
                id: "cast".into(),
                label: "Cast".into(),
            },
        ]
    } else if joined.contains("sci-fi")
        || joined.contains("science fiction")
        || joined.contains("action")
        || joined.contains("adventure")
        || joined.contains("fantasy")
    {
        vec![
            AspectDef {
                id: "story".into(),
                label: "Story".into(),
            },
            AspectDef {
                id: "visuals".into(),
                label: "CGI & Visuals".into(),
            },
            AspectDef {
                id: "action".into(),
                label: "Action & Scale".into(),
            },
            AspectDef {
                id: "twist".into(),
                label: "Ending & Twist".into(),
            },
            AspectDef {
                id: "dialogue".into(),
                label: "Dialogue".into(),
            },
            AspectDef {
                id: "cast".into(),
                label: "Cast".into(),
            },
        ]
    } else if joined.contains("comedy") {
        vec![
            AspectDef {
                id: "story".into(),
                label: "Story".into(),
            },
            AspectDef {
                id: "humor".into(),
                label: "Humor".into(),
            },
            AspectDef {
                id: "dialogue".into(),
                label: "Dialogue".into(),
            },
            AspectDef {
                id: "emotion".into(),
                label: "Heart & Vibe".into(),
            },
            AspectDef {
                id: "pacing".into(),
                label: "Pacing".into(),
            },
            AspectDef {
                id: "cast".into(),
                label: "Cast".into(),
            },
        ]
    } else {
        vec![
            AspectDef {
                id: "story".into(),
                label: "Story".into(),
            },
            AspectDef {
                id: "dialogue".into(),
                label: "Dialogue".into(),
            },
            AspectDef {
                id: "emotion".into(),
                label: "Emotion".into(),
            },
            AspectDef {
                id: "pacing".into(),
                label: "Pacing".into(),
            },
            AspectDef {
                id: "atmosphere".into(),
                label: "Atmosphere".into(),
            },
            AspectDef {
                id: "cast".into(),
                label: "Cast".into(),
            },
        ]
    }
}

pub fn rating_to_weight(rating: i32) -> f64 {
    match rating {
        -1 => -1.0,
        1 => 0.55,
        2 => 1.0,
        _ => 0.0,
    }
}

pub fn countries_for_lang(lang: &str) -> &'static [&'static str] {
    match lang.trim().to_lowercase().as_str() {
        "en" => &[
            "united states",
            "usa",
            "united kingdom",
            "uk",
            "canada",
            "australia",
            "new zealand",
            "ireland",
        ],
        "hi" | "ta" | "te" | "ml" | "kn" | "bn" | "south_indian" => &["india"],
        "ko" => &["south korea", "korea"],
        "ja" => &["japan"],
        "es" => &["spain", "mexico", "argentina", "colombia", "chile"],
        "fr" => &["france", "belgium"],
        "de" => &["germany", "austria"],
        "it" => &["italy"],
        _ => &[],
    }
}

pub fn countries_for_filter(code: &str) -> &'static [&'static str] {
    match code.trim().to_lowercase().as_str() {
        "us" => &["united states", "usa"],
        "in" => &["india"],
        "kr" => &["south korea", "korea"],
        "jp" => &["japan"],
        "gb" => &["united kingdom", "uk"],
        "au" => &["australia", "new zealand"],
        "eu" => &[
            "france",
            "spain",
            "germany",
            "italy",
            "sweden",
            "denmark",
            "norway",
            "belgium",
            "poland",
            "netherlands",
        ],
        _ => &[],
    }
}

fn country_label(code: &str) -> &'static str {
    match code.trim().to_lowercase().as_str() {
        "us" => "Hollywood",
        "in" | "hi" | "south_indian" => "Indian cinema",
        "kr" | "ko" => "Korean cinema",
        "jp" | "ja" => "Japanese cinema",
        "gb" => "British cinema",
        "au" => "Australian cinema",
        "eu" => "European cinema",
        "es" => "Spanish-language",
        "fr" => "French cinema",
        _ => "",
    }
}

fn matches_era(year_str: &str, era: &str) -> Option<bool> {
    let y = parse_year_num(year_str)?;
    Some(match era {
        "2020s" => y >= 2020,
        "2010s" => (2010..=2019).contains(&y),
        "2000s" => (2000..=2009).contains(&y),
        "classic" => y < 2000,
        _ => true,
    })
}

pub(crate) struct AspectProbes {
    suspense: Option<Vec<f32>>,
    scares: Option<Vec<f32>>,
    twist: Option<Vec<f32>>,
    dialogue: Option<Vec<f32>>,
    visuals_cgi: Option<Vec<f32>>,
    visuals_grounded: Option<Vec<f32>>,
    atmosphere: Option<Vec<f32>>,
    action: Option<Vec<f32>>,
    humor: Option<Vec<f32>>,
    emotion: Option<Vec<f32>>,
    pacing: Option<Vec<f32>>,
    mood_dark: Option<Vec<f32>>,
    mood_mindbending: Option<Vec<f32>>,
    mood_feelgood: Option<Vec<f32>>,
    mood_gritty: Option<Vec<f32>>,
}

impl AspectProbes {
    pub(crate) fn build_from(e: &StaticEmbedder) -> Self {
        Self {
            suspense: e.embed("intense suspense psychological dread paranoia tension eerie unsettling thriller mystery"),
            scares: e.embed("terrifying horror gore visceral brutal frightening jump scares haunted demonic slasher"),
            twist: e.embed("shocking plot twist mind bending ending mystery puzzle unexpected reveal revelation"),
            dialogue: e.embed("sharp witty dialogue acclaimed screenplay clever script compelling conversations character writing"),
            visuals_cgi: e.embed("spectacular visual effects cgi blockbuster futuristic sci-fi spectacle fantasy worldbuilding"),
            visuals_grounded: e.embed("practical effects gritty realistic atmospheric cinematography grounded visceral raw"),
            atmosphere: e.embed("haunting score atmospheric cinematography moody sound design immersive eerie tone"),
            action: e.embed("fast paced action choreography adrenaline chase combat stunts explosive set pieces"),
            humor: e.embed("hilarious sharp humor dark comedy satirical witty funny comedic banter"),
            emotion: e.embed("emotional character driven grief heartfelt moving drama intimate relationships performance"),
            pacing: e.embed("relentless gripping brisk rollercoaster tight tense pacing momentum"),
            mood_dark: e.embed("dark eerie bleak sinister macabre occult nightmare unsettling dread"),
            mood_mindbending: e.embed("mind bending surreal psychological puzzle reality dream labyrinth cerebral twist"),
            mood_feelgood: e.embed("uplifting warm feel good charming joyful cozy heartwarming inspiring"),
            mood_gritty: e.embed("gritty raw crime noir realistic brutal street level grounded tense"),
        }
    }
}

pub fn rank_candidates(
    anchor: &CandidateMeta,
    candidates: &[CandidateMeta],
    explicit_ratings: &HashMap<String, i32>,
    filters: &FilterOptions,
    taste: &UserTasteContext,
    embedder: Option<&StaticEmbedder>,
) -> Vec<ScoredCandidate> {
    let anchor_norm = normalize_title(&anchor.title);
    let anchor_text = combined_story_text(anchor);
    let anchor_tokens = tokenize_keywords(&anchor_text);

    // Hard active genres: user's explicit genre selection OR anchor's own genres
    let active_genres: HashSet<String> = if !filters.selected_genres.is_empty() {
        filters
            .selected_genres
            .iter()
            .map(|g| g.trim().to_lowercase())
            .filter(|g| !g.is_empty())
            .collect()
    } else {
        anchor.genres.iter().map(|g| g.to_lowercase()).collect()
    };

    let anchor_cast: HashSet<String> = anchor.cast.iter().map(|c| c.to_lowercase()).collect();
    let anchor_directors: HashSet<String> =
        anchor.directors.iter().map(|d| d.to_lowercase()).collect();
    let anchor_writers: HashSet<String> = anchor.writers.iter().map(|w| w.to_lowercase()).collect();
    let anchor_studio = anchor.studio.to_lowercase();
    let anchor_year = parse_year_num(&anchor.year);

    let cast_loved = explicit_ratings.get("cast").copied().unwrap_or(0) == 2;
    let director_loved = explicit_ratings.get("director").copied().unwrap_or(0) == 2;

    let probes = embedder.map(|e| e.aspect_probes());
    let anchor_vec = embedder.and_then(|e| e.embed(&anchor_text));

    let abandoned_vecs: Vec<Vec<f32>> = if taste.personalize {
        embedder
            .map(|e| {
                taste
                    .abandoned_texts
                    .iter()
                    .filter_map(|t| e.embed(t))
                    .collect()
            })
            .unwrap_or_default()
    } else {
        Vec::new()
    };

    // Pre-filter candidates (self, dismissed, hard genre gate) BEFORE tokenizing/embedding
    struct SurvivingCandidate<'a> {
        cand: &'a CandidateMeta,
        cand_norm: String,
        cand_genres: HashSet<String>,
        genre_overlap_count: usize,
        cast_overlap: f64,
        director_overlap: f64,
        story_text: String,
        story_tokens: HashSet<String>,
    }

    let mut doc_freq: HashMap<String, usize> = HashMap::new();
    let mut surviving: Vec<SurvivingCandidate<'_>> = Vec::with_capacity(candidates.len());

    for cand in candidates {
        let cand_norm = normalize_title(&cand.title);
        if cand_norm.is_empty()
            || (!anchor.imdb_id.is_empty() && cand.imdb_id == anchor.imdb_id)
            || cand_norm == anchor_norm
        {
            continue;
        }
        if is_dismissed(cand, &cand_norm, &taste.dismissed_keys) {
            continue;
        }

        let cand_genres: HashSet<String> = cand.genres.iter().map(|g| g.to_lowercase()).collect();
        let cast_overlap = weighted_people_overlap(&anchor_cast, &cand.cast);
        let director_overlap = set_overlap_ratio(&anchor_directors, &cand.directors);

        // HARD GENRE GATE: candidates MUST overlap active_genres (prevents Shawshank leaking under Talk to Me!)
        // Only exception: user explicitly Loved Cast or Director AND candidate shares that person.
        let genre_overlap_count = active_genres.intersection(&cand_genres).count();
        if !active_genres.is_empty() && genre_overlap_count == 0 {
            let allow_person_bypass =
                (cast_loved && cast_overlap > 0.0) || (director_loved && director_overlap > 0.0);
            if !allow_person_bypass {
                continue;
            }
        }

        let story_text = combined_story_text(cand);
        let story_tokens = tokenize_keywords(&story_text);
        for t in &story_tokens {
            *doc_freq.entry(t.clone()).or_insert(0) += 1;
        }

        surviving.push(SurvivingCandidate {
            cand,
            cand_norm,
            cand_genres,
            genre_overlap_count,
            cast_overlap,
            director_overlap,
            story_text,
            story_tokens,
        });
    }

    let total_docs = (surviving.len() + 1) as f64;
    let mut scored = Vec::with_capacity(surviving.len());

    for item in surviving {
        let cand = item.cand;
        let cand_norm = item.cand_norm;
        let cand_genres = item.cand_genres;
        let genre_overlap_count = item.genre_overlap_count;
        let cast_overlap = item.cast_overlap;
        let director_overlap = item.director_overlap;

        let watched = taste.completed_norm_titles.contains(&cand_norm);
        let in_watchlist = taste.watchlist_norm_titles.contains(&cand_norm);

        let same_story_and_craft = cand.wiki_plot.is_empty() && cand.wiki_reception.is_empty();
        let cand_vec = embedder.and_then(|e| e.embed(&item.story_text));
        let (cand_craft_lower, cand_craft_vec_owned) = if same_story_and_craft {
            (item.story_text.to_lowercase(), None)
        } else {
            let craft_text = combined_craft_text(cand);
            let vec = embedder.and_then(|e| e.embed(&craft_text));
            (craft_text.to_lowercase(), vec)
        };
        let cand_craft_vec: Option<&[f32]> = if same_story_and_craft {
            cand_vec.as_deref()
        } else {
            cand_craft_vec_owned.as_deref()
        };

        // 1. Base similarity signals
        let lexical_story = idf_jaccard(&anchor_tokens, &item.story_tokens, &doc_freq, total_docs);
        let semantic_story = match (&anchor_vec, &cand_vec) {
            (Some(a), Some(b)) => (cosine_sim(a, b) as f64).max(0.0),
            _ => lexical_story,
        };
        let story_sim = if anchor_vec.is_some() {
            0.65 * semantic_story + 0.35 * lexical_story
        } else {
            lexical_story
        };

        let genre_sim = set_jaccard(&active_genres, &cand_genres);
        // Strong bonus for matching multiple active genres (e.g. BOTH Horror + Thriller)
        let multi_genre_bonus = if active_genres.len() >= 2 && genre_overlap_count >= 2 {
            0.38
        } else if genre_overlap_count >= 1 {
            0.12
        } else {
            -0.35
        };

        let writer_overlap = set_overlap_ratio(&anchor_writers, &cand.writers);
        let studio_match = if !anchor_studio.is_empty()
            && !cand.studio.is_empty()
            && cand.studio.to_lowercase() == anchor_studio
        {
            1.0
        } else {
            0.0
        };

        let rating_norm = if cand.imdb_rating > 0.0 {
            ((cand.imdb_rating - 4.5) / 4.5).clamp(0.0, 1.0)
        } else {
            0.40
        };
        let quality_score = (0.72 * rating_norm + 0.28 * cand.awards_score).clamp(0.0, 1.0);

        let era_bonus = match (anchor_year, parse_year_num(&cand.year)) {
            (Some(ay), Some(cy)) => {
                let diff = (ay - cy).abs();
                if diff <= 6 {
                    0.08
                } else if diff <= 14 {
                    0.04
                } else {
                    0.0
                }
            }
            _ => 0.0,
        };

        // Aspect trait levels in [0, 1] using single lowercased craft text + cached probes
        let suspense_lvl = aspect_level(
            &cand_craft_lower,
            cand_craft_vec,
            probes.and_then(|p| p.suspense.as_deref()),
            &[
                "suspense",
                "tension",
                "dread",
                "thriller",
                "eerie",
                "creepy",
                "haunting",
                "paranoid",
                "unsettling",
                "mystery",
            ],
            &cand_genres,
            &["thriller", "mystery", "horror"],
        );
        let scares_lvl = aspect_level(
            &cand_craft_lower,
            cand_craft_vec,
            probes.and_then(|p| p.scares.as_deref()),
            &[
                "gore",
                "terrifying",
                "brutal",
                "blood",
                "slasher",
                "demon",
                "haunted",
                "possess",
                "nightmare",
                "frightening",
                "scare",
                "horror",
            ],
            &cand_genres,
            &["horror"],
        );
        let twist_lvl = aspect_level(
            &cand_craft_lower,
            cand_craft_vec,
            probes.and_then(|p| p.twist.as_deref()),
            &[
                "twist",
                "shocking",
                "ending",
                "reveal",
                "mystery",
                "puzzle",
                "mind-bending",
                "secret",
                "conspiracy",
                "unpredictable",
            ],
            &cand_genres,
            &["mystery", "thriller"],
        );
        let dialogue_lvl = aspect_level(
            &cand_craft_lower,
            cand_craft_vec,
            probes.and_then(|p| p.dialogue.as_deref()),
            &[
                "dialogue",
                "script",
                "screenplay",
                "witty",
                "writing",
                "written",
                "conversations",
                "banter",
                "character study",
                "sharp",
            ],
            &cand_genres,
            &["drama", "comedy"],
        );
        let cgi_lvl = aspect_level(
            &cand_craft_lower,
            cand_craft_vec,
            probes.and_then(|p| p.visuals_cgi.as_deref()),
            &[
                "cgi",
                "visual effects",
                "vfx",
                "spectacle",
                "sci-fi",
                "futuristic",
                "alien",
                "superhero",
                "fantasy",
                "universe",
            ],
            &cand_genres,
            &["sci-fi", "fantasy", "action", "adventure"],
        );
        let grounded_vis_lvl = aspect_level(
            &cand_craft_lower,
            cand_craft_vec,
            probes.and_then(|p| p.visuals_grounded.as_deref()),
            &[
                "practical",
                "cinematography",
                "atmospheric",
                "gritty",
                "visceral",
                "visuals",
                "lighting",
                "realistic",
                "raw",
            ],
            &cand_genres,
            &["horror", "drama", "crime"],
        );
        let atmosphere_lvl = aspect_level(
            &cand_craft_lower,
            cand_craft_vec,
            probes.and_then(|p| p.atmosphere.as_deref()),
            &[
                "atmosphere",
                "atmospheric",
                "score",
                "soundtrack",
                "moody",
                "eerie",
                "haunting",
                "cinematography",
                "brooding",
                "immersive",
            ],
            &cand_genres,
            &["horror", "sci-fi", "mystery"],
        );
        let action_lvl = aspect_level(
            &cand_craft_lower,
            cand_craft_vec,
            probes.and_then(|p| p.action.as_deref()),
            &[
                "action", "fight", "chase", "combat", "battle", "mission", "heist", "assassin",
                "war", "revenge", "stunt",
            ],
            &cand_genres,
            &["action", "adventure", "war"],
        );
        let humor_lvl = aspect_level(
            &cand_craft_lower,
            cand_craft_vec,
            probes.and_then(|p| p.humor.as_deref()),
            &[
                "comedy",
                "funny",
                "hilarious",
                "witty",
                "satire",
                "humor",
                "humour",
                "laugh",
                "absurd",
                "quirky",
            ],
            &cand_genres,
            &["comedy"],
        );
        let emotion_lvl = aspect_level(
            &cand_craft_lower,
            cand_craft_vec,
            probes.and_then(|p| p.emotion.as_deref()),
            &[
                "grief",
                "family",
                "love",
                "heartfelt",
                "moving",
                "emotional",
                "loss",
                "trauma",
                "bond",
                "friendship",
                "poignant",
            ],
            &cand_genres,
            &["drama", "romance"],
        );
        let pacing_lvl = aspect_level(
            &cand_craft_lower,
            cand_craft_vec,
            probes.and_then(|p| p.pacing.as_deref()),
            &[
                "pacing",
                "relentless",
                "gripping",
                "tight",
                "slow burn",
                "tense",
                "fast paced",
                "intense",
            ],
            &cand_genres,
            &["thriller", "action"],
        );

        let mut contributions: Vec<(&'static str, String, f64)> = Vec::new();

        // Base anchor intent (genre alignment weighted strongly so genre coherence leads)
        let mut anchor_intent = 0.52 * genre_sim
            + multi_genre_bonus
            + 0.42 * story_sim
            + 0.20 * quality_score
            + 0.16 * director_overlap
            + 0.10 * writer_overlap
            + 0.10 * cast_overlap
            + 0.10 * studio_match
            + era_bonus;

        if active_genres.len() >= 2 && genre_overlap_count >= 2 {
            let matched: Vec<String> = cand
                .genres
                .iter()
                .filter(|g| active_genres.contains(&g.to_lowercase()))
                .take(2)
                .cloned()
                .collect();
            if !matched.is_empty() {
                contributions.push(("genre", matched.join(" · "), 0.30));
            }
        }
        if story_sim > 0.28 {
            contributions.push(("story", "Similar premise".into(), 0.36 * story_sim));
        }
        if director_overlap > 0.0 {
            contributions.push(("director", "Same director".into(), 0.36));
        }
        if cast_overlap > 0.0 {
            contributions.push(("cast", "Shared cast".into(), 0.32 * cast_overlap));
        }
        if studio_match > 0.0 && !cand.studio.is_empty() {
            contributions.push(("director", format!("{} style", cand.studio), 0.18));
        }

        // Explicit 4-level aspect weights
        for (aspect, &raw_rating) in explicit_ratings {
            let w = rating_to_weight(raw_rating);
            if w == 0.0 {
                continue;
            }
            let delta = match aspect.as_str() {
                "story" => {
                    if w > 0.0 {
                        let d =
                            w * (0.85 * story_sim + 0.25 * writer_overlap + 0.18 * quality_score);
                        if d > 0.18 {
                            contributions.push(("story", "Similar story".into(), d));
                        }
                        d
                    } else {
                        let d = (-w)
                            * (0.42 * quality_score + 0.20 * (1.0 - story_sim) - 0.50 * story_sim);
                        if quality_score > 0.62 && story_sim < 0.45 {
                            contributions.push(("story", "Fresh story".into(), 0.30));
                        }
                        d
                    }
                }
                "dialogue" => {
                    if w > 0.0 {
                        let d = w
                            * (0.55 * dialogue_lvl + 0.35 * quality_score + 0.25 * writer_overlap);
                        if d > 0.22 {
                            contributions.push(("dialogue", "Sharp dialogue".into(), d));
                        }
                        d
                    } else {
                        let d = (-w)
                            * (0.55 * dialogue_lvl
                                + 0.42 * quality_score
                                + 0.18 * cand.awards_score);
                        if quality_score > 0.60 || dialogue_lvl > 0.52 {
                            contributions.push(("dialogue", "Sharper writing".into(), d));
                        }
                        d
                    }
                }
                "cast" => {
                    if w > 0.0 {
                        let d = w
                            * (1.05 * cast_overlap
                                + 0.45 * director_overlap
                                + 0.18 * quality_score);
                        if cast_overlap > 0.0 {
                            contributions.push(("cast", "Shared cast".into(), d + 0.25));
                        }
                        d
                    } else {
                        -0.85 * cast_overlap * (-w) + 0.10 * quality_score
                    }
                }
                "director" => {
                    if w > 0.0 {
                        let d = w
                            * (1.10 * director_overlap
                                + 0.60 * studio_match
                                + 0.25 * atmosphere_lvl);
                        if director_overlap > 0.0 {
                            contributions.push(("director", "Same director".into(), d + 0.2));
                        }
                        d
                    } else {
                        -0.85 * director_overlap * (-w)
                    }
                }
                "suspense" => {
                    let d = w * (0.82 * suspense_lvl + 0.18 * genre_sim);
                    if w > 0.0 && suspense_lvl > 0.45 {
                        contributions.push(("suspense", "High suspense".into(), d));
                    } else if w < 0.0 && suspense_lvl < 0.38 {
                        contributions.push(("suspense", "Less intense".into(), 0.24));
                    }
                    d
                }
                "scares" => {
                    let d = w * 0.85 * scares_lvl;
                    if w > 0.0 && scares_lvl > 0.48 {
                        contributions.push(("scares", "Heavy scares".into(), d));
                    } else if w < 0.0 && scares_lvl < 0.42 {
                        contributions.push(("scares", "Lighter scares".into(), 0.28));
                    }
                    d
                }
                "twist" => {
                    let d = w * (0.80 * twist_lvl + 0.15 * quality_score);
                    if w > 0.0 && twist_lvl > 0.42 {
                        contributions.push(("twist", "Twisty plot".into(), d));
                    }
                    d
                }
                "atmosphere" => {
                    let d = w * (0.76 * atmosphere_lvl + 0.15 * grounded_vis_lvl);
                    if w > 0.0 && atmosphere_lvl > 0.44 {
                        contributions.push(("atmosphere", "Rich atmosphere".into(), d));
                    }
                    d
                }
                "visuals" => {
                    if w > 0.0 {
                        let vis = cgi_lvl.max(grounded_vis_lvl);
                        let d = w * (0.72 * vis + 0.16 * quality_score);
                        if vis > 0.46 {
                            let tag = if cgi_lvl > grounded_vis_lvl + 0.08 {
                                "Rich VFX"
                            } else {
                                "Strong visuals"
                            };
                            contributions.push(("visuals", tag.into(), d));
                        }
                        d
                    } else {
                        let d = (-w)
                            * (0.45 * grounded_vis_lvl - 0.55 * cgi_lvl + 0.18 * quality_score);
                        if grounded_vis_lvl > cgi_lvl {
                            contributions.push(("visuals", "Grounded visuals".into(), 0.26));
                        }
                        d
                    }
                }
                "action" => {
                    let d = w * 0.78 * action_lvl;
                    if w > 0.0 && action_lvl > 0.45 {
                        contributions.push(("action", "High action".into(), d));
                    }
                    d
                }
                "humor" => {
                    let d = w * 0.78 * humor_lvl;
                    if w > 0.0 && humor_lvl > 0.45 {
                        contributions.push(("humor", "Sharp humor".into(), d));
                    }
                    d
                }
                "emotion" => {
                    let d = w * 0.75 * emotion_lvl;
                    if w > 0.0 && emotion_lvl > 0.45 {
                        contributions.push(("emotion", "Character-driven".into(), d));
                    }
                    d
                }
                "pacing" => {
                    let d = w * (0.68 * pacing_lvl + 0.15 * quality_score);
                    if w > 0.0 && pacing_lvl > 0.45 {
                        contributions.push(("pacing", "Tight pacing".into(), d));
                    }
                    d
                }
                _ => 0.0,
            };

            let cal = 1.0 + taste.feedback_boosts.get(aspect).copied().unwrap_or(0.0);
            anchor_intent += delta * cal;
        }

        // Explicit More-Parameters Filters: Mood / Language / Country / Era
        if let Some(mood) = filters
            .mood
            .as_deref()
            .filter(|s| !s.is_empty() && *s != "any")
        {
            let (mlvl, mtag) = match mood {
                "dark" => (
                    aspect_level(
                        &cand_craft_lower,
                        cand_craft_vec,
                        probes.and_then(|p| p.mood_dark.as_deref()),
                        &[
                            "dark",
                            "eerie",
                            "sinister",
                            "bleak",
                            "occult",
                            "haunting",
                            "dread",
                            "nightmare",
                        ],
                        &cand_genres,
                        &["horror", "thriller"],
                    ),
                    "Dark & eerie",
                ),
                "mindbending" => (
                    aspect_level(
                        &cand_craft_lower,
                        cand_craft_vec,
                        probes.and_then(|p| p.mood_mindbending.as_deref()),
                        &[
                            "mind-bending",
                            "surreal",
                            "psychological",
                            "twist",
                            "dream",
                            "reality",
                            "puzzle",
                            "time",
                        ],
                        &cand_genres,
                        &["sci-fi", "mystery", "thriller"],
                    ),
                    "Mind-bending",
                ),
                "feelgood" => (
                    aspect_level(
                        &cand_craft_lower,
                        cand_craft_vec,
                        probes.and_then(|p| p.mood_feelgood.as_deref()),
                        &[
                            "heartwarming",
                            "uplifting",
                            "feel-good",
                            "warm",
                            "charming",
                            "joyful",
                            "inspiring",
                        ],
                        &cand_genres,
                        &["comedy", "family", "romance"],
                    ),
                    "Feel-good",
                ),
                "emotional" => (emotion_lvl, "Emotional"),
                "gritty" => (
                    aspect_level(
                        &cand_craft_lower,
                        cand_craft_vec,
                        probes.and_then(|p| p.mood_gritty.as_deref()),
                        &[
                            "gritty",
                            "raw",
                            "noir",
                            "brutal",
                            "crime",
                            "realistic",
                            "street",
                            "underworld",
                        ],
                        &cand_genres,
                        &["crime", "thriller"],
                    ),
                    "Gritty",
                ),
                "fastfun" => (action_lvl.max(pacing_lvl), "Fast & fun"),
                _ => (0.0, ""),
            };
            if !mtag.is_empty() {
                anchor_intent += 0.72 * (mlvl - 0.30);
                if mlvl > 0.46 {
                    contributions.push(("mood", mtag.into(), 0.42 * mlvl));
                }
            }
        }

        // Country / Industry filter
        if let Some(c_code) = filters
            .country
            .as_deref()
            .filter(|s| !s.is_empty() && *s != "any")
        {
            let targets = countries_for_filter(c_code);
            let c_low = cand.country.to_lowercase();
            if !targets.is_empty() {
                if targets.iter().any(|t| c_low.contains(t)) {
                    anchor_intent += 0.85;
                    let lbl = country_label(c_code);
                    if !lbl.is_empty() {
                        contributions.push(("country", lbl.into(), 0.45));
                    }
                } else {
                    anchor_intent -= 1.25;
                }
            }
        }

        // Language filter (matched via country/origin metadata in keyless Cinemeta)
        if let Some(l_code) = filters
            .language
            .as_deref()
            .filter(|s| !s.is_empty() && *s != "any")
        {
            let targets = countries_for_lang(l_code);
            let c_low = cand.country.to_lowercase();
            if !targets.is_empty() {
                if targets.iter().any(|t| c_low.contains(t)) {
                    anchor_intent += 0.75;
                    let lbl = country_label(l_code);
                    if !lbl.is_empty() {
                        contributions.push(("language", lbl.into(), 0.38));
                    }
                } else {
                    anchor_intent -= 1.15;
                }
            }
        }

        // Era filter
        if let Some(era) = filters
            .era
            .as_deref()
            .filter(|s| !s.is_empty() && *s != "any")
        {
            match matches_era(&cand.year, era) {
                Some(true) => {
                    anchor_intent += 0.55;
                }
                Some(false) => {
                    anchor_intent -= 1.20;
                }
                None => {}
            }
        }

        // 2. Soft Stateful Personal Prior (strictly capped at 20% influence)
        let mut personal_prior = 0.0;
        if taste.personalize {
            for (aspect, &prior_w) in &taste.learned_aspect_priors {
                if explicit_ratings.get(aspect).copied().unwrap_or(0) != 0 {
                    continue;
                }
                let lvl = match aspect.as_str() {
                    "story" => story_sim,
                    "dialogue" => dialogue_lvl.max(quality_score * 0.8),
                    "suspense" => suspense_lvl,
                    "scares" => scares_lvl,
                    "twist" => twist_lvl,
                    "atmosphere" => atmosphere_lvl,
                    "visuals" => cgi_lvl.max(grounded_vis_lvl),
                    "action" => action_lvl,
                    "humor" => humor_lvl,
                    "emotion" => emotion_lvl,
                    "pacing" => pacing_lvl,
                    _ => 0.0,
                };
                personal_prior += prior_w * (lvl - 0.35);
            }

            if filters.country.is_none()
                && filters.language.is_none()
                && !taste.preferred_countries.is_empty()
                && !cand.country.is_empty()
            {
                let c_low = cand.country.to_lowercase();
                if taste
                    .preferred_countries
                    .iter()
                    .any(|pc| c_low.contains(pc))
                {
                    personal_prior += 0.18;
                }
            }

            if let Some(cv) = cand_vec.as_deref() {
                for av in &abandoned_vecs {
                    let sim = cosine_sim(cv, av) as f64;
                    if sim > 0.72 {
                        personal_prior -= (sim - 0.72) * 1.4;
                    }
                }
            }
            personal_prior = personal_prior.clamp(-0.6, 0.8);
        }

        let mut final_score = if taste.personalize {
            0.80 * anchor_intent + 0.20 * personal_prior
        } else {
            anchor_intent
        };

        if in_watchlist {
            final_score += 0.14;
            contributions.push(("watchlist", "In watchlist".into(), 0.22));
        }
        if watched {
            final_score -= 2.2;
        }
        if cand.imdb_rating >= 7.5 {
            contributions.push(("quality", format!("IMDb {:.1}", cand.imdb_rating), 0.14));
        }

        contributions.sort_by(|a, b| b.2.partial_cmp(&a.2).unwrap_or(std::cmp::Ordering::Equal));
        let top_aspect = contributions
            .first()
            .map(|c| c.0.to_string())
            .unwrap_or_else(|| "story".to_string());

        let mut reasons = Vec::new();
        for (_, label, _) in contributions {
            if !reasons.contains(&label) {
                reasons.push(label);
            }
            if reasons.len() >= 2 {
                break;
            }
        }
        if reasons.is_empty() {
            if let Some(g) = cand.genres.first() {
                reasons.push(g.clone());
            }
        }

        scored.push(ScoredCandidate {
            meta: cand.clone(),
            score: final_score,
            reasons,
            top_aspect,
            watched,
            in_watchlist,
        });
    }

    scored.sort_by(|a, b| {
        b.score
            .partial_cmp(&a.score)
            .unwrap_or(std::cmp::Ordering::Equal)
    });
    scored
}

fn is_dismissed(cand: &CandidateMeta, cand_norm: &str, dismissed: &HashSet<String>) -> bool {
    if dismissed.is_empty() {
        return false;
    }
    if !cand.imdb_id.is_empty() && dismissed.contains(&cand.imdb_id) {
        return true;
    }
    dismissed.contains(cand_norm)
}

fn combined_story_text(m: &CandidateMeta) -> String {
    let mut s = String::with_capacity(m.description.len() + m.wiki_plot.len() + 64);
    s.push_str(&m.genres.join(" "));
    s.push(' ');
    s.push_str(&m.description);
    if !m.wiki_plot.is_empty() {
        s.push(' ');
        s.push_str(&m.wiki_plot);
    }
    s
}

fn combined_craft_text(m: &CandidateMeta) -> String {
    let mut s = String::with_capacity(m.description.len() + m.wiki_reception.len() + 64);
    s.push_str(&m.genres.join(" "));
    s.push(' ');
    s.push_str(&m.description);
    if !m.wiki_reception.is_empty() {
        s.push(' ');
        s.push_str(&m.wiki_reception);
    }
    s
}

fn aspect_level(
    lower: &str,
    text_vec: Option<&[f32]>,
    probe_vec: Option<&[f32]>,
    keywords: &[&str],
    cand_genres: &HashSet<String>,
    genre_hints: &[&str],
) -> f64 {
    let mut kw_hits = 0.0_f64;
    for kw in keywords {
        if lower.contains(kw) {
            kw_hits += sentiment_window_polarity(lower, kw);
        }
    }
    let lex_score = ((kw_hits / 3.0) + 0.15).clamp(0.0, 1.0);
    let genre_bonus = if genre_hints.iter().any(|g| cand_genres.contains(*g)) {
        0.24
    } else {
        0.0
    };

    let sem_score = match (text_vec, probe_vec) {
        (Some(tv), Some(pv)) => ((cosine_sim(tv, pv) as f64 + 0.1) / 0.75).clamp(0.0, 1.0),
        _ => lex_score,
    };

    let blended = if text_vec.is_some() && probe_vec.is_some() {
        0.55 * sem_score + 0.30 * lex_score + genre_bonus
    } else {
        0.78 * lex_score + genre_bonus
    };
    blended.clamp(0.0, 1.0)
}

fn sentiment_window_polarity(lower: &str, kw: &str) -> f64 {
    let Some(pos) = lower.find(kw) else {
        return 0.0;
    };
    let start = lower[..pos]
        .char_indices()
        .rev()
        .nth(36)
        .map(|(i, _)| i)
        .unwrap_or(0);
    let end = lower[pos..]
        .char_indices()
        .nth(kw.len() + 36)
        .map(|(i, _)| pos + i)
        .unwrap_or(lower.len());
    let win = &lower[start..end];

    const NEG: &[&str] = &[
        "weak",
        "bad",
        "poor",
        "terrible",
        "clunky",
        "flat",
        "boring",
        "predictable",
        "generic",
        "awful",
        "lacks",
        "lacking",
        "sluggish",
        "cheesy",
        "underwhelming",
    ];
    const POS: &[&str] = &[
        "sharp",
        "brilliant",
        "acclaimed",
        "praised",
        "stunning",
        "masterful",
        "compelling",
        "gripping",
        "superb",
        "terrifying",
        "clever",
        "intense",
        "tight",
        "smart",
        "excellent",
        "impressive",
        "fresh",
        "inventive",
    ];

    let neg = NEG.iter().any(|w| win.contains(w));
    let pos_w = POS.iter().any(|w| win.contains(w));
    if neg && !pos_w {
        -0.5
    } else if pos_w {
        1.35
    } else {
        0.85
    }
}

fn tokenize_keywords(text: &str) -> HashSet<String> {
    static STOP_WORDS: OnceLock<HashSet<&'static str>> = OnceLock::new();
    let stop = STOP_WORDS.get_or_init(|| {
        [
            "the",
            "and",
            "for",
            "with",
            "that",
            "this",
            "from",
            "into",
            "when",
            "where",
            "while",
            "after",
            "before",
            "about",
            "their",
            "they",
            "them",
            "have",
            "has",
            "been",
            "being",
            "were",
            "was",
            "are",
            "his",
            "her",
            "she",
            "him",
            "who",
            "whom",
            "which",
            "what",
            "will",
            "would",
            "could",
            "should",
            "must",
            "only",
            "just",
            "more",
            "most",
            "some",
            "such",
            "than",
            "then",
            "very",
            "over",
            "under",
            "through",
            "during",
            "film",
            "movie",
            "series",
            "story",
            "follows",
            "young",
            "group",
            "friends",
            "world",
            "life",
            "time",
            "year",
            "years",
            "find",
            "finds",
            "make",
            "makes",
            "take",
            "takes",
            "begins",
            "becomes",
            "discover",
            "discovers",
        ]
        .into_iter()
        .collect()
    });
    let mut out = HashSet::new();
    for raw in text.split(|c: char| !c.is_alphanumeric()) {
        if raw.len() < 3 {
            continue;
        }
        let w = raw.to_lowercase();
        if w.len() >= 3 && !stop.contains(w.as_str()) {
            out.insert(w);
        }
    }
    out
}

fn idf_jaccard(
    a: &HashSet<String>,
    b: &HashSet<String>,
    df: &HashMap<String, usize>,
    total_docs: f64,
) -> f64 {
    if a.is_empty() || b.is_empty() {
        return 0.0;
    }
    let mut inter = 0.0;
    let mut union = 0.0;
    for tok in a.union(b) {
        let count = df.get(tok).copied().unwrap_or(1) as f64;
        let idf = ((total_docs + 1.0) / (count + 1.0)).ln() + 1.0;
        union += idf;
        if a.contains(tok) && b.contains(tok) {
            inter += idf;
        }
    }
    if union <= 1e-9 {
        0.0
    } else {
        (inter / union).clamp(0.0, 1.0)
    }
}

fn set_jaccard(a: &HashSet<String>, b: &HashSet<String>) -> f64 {
    if a.is_empty() || b.is_empty() {
        return 0.0;
    }
    let inter = a.intersection(b).count() as f64;
    let union = a.union(b).count() as f64;
    (inter / union).clamp(0.0, 1.0)
}

fn weighted_people_overlap(anchor_set: &HashSet<String>, cand_list: &[String]) -> f64 {
    if anchor_set.is_empty() || cand_list.is_empty() {
        return 0.0;
    }
    let mut score = 0.0;
    for (idx, person) in cand_list.iter().take(6).enumerate() {
        if anchor_set.contains(&person.to_lowercase()) {
            score += 1.0 / (1.0 + idx as f64 * 0.35);
        }
    }
    score.clamp(0.0, 1.0)
}

fn set_overlap_ratio(anchor_set: &HashSet<String>, cand_list: &[String]) -> f64 {
    if anchor_set.is_empty() || cand_list.is_empty() {
        return 0.0;
    }
    let hits = cand_list
        .iter()
        .filter(|p| anchor_set.contains(&p.to_lowercase()))
        .count();
    if hits > 0 {
        1.0
    } else {
        0.0
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn mk(
        id: &str,
        title: &str,
        genres: &[&str],
        cast: &[&str],
        rating: f64,
        desc: &str,
        rec: &str,
    ) -> CandidateMeta {
        CandidateMeta {
            imdb_id: id.into(),
            kind: "movie".into(),
            title: title.into(),
            year: "2022".into(),
            genres: genres.iter().map(|s| s.to_string()).collect(),
            cast: cast.iter().map(|s| s.to_string()).collect(),
            imdb_rating: rating,
            description: desc.into(),
            wiki_reception: rec.into(),
            ..Default::default()
        }
    }

    fn empty_taste(personalize: bool) -> UserTasteContext {
        UserTasteContext {
            personalize,
            learned_aspect_priors: HashMap::new(),
            feedback_boosts: HashMap::new(),
            completed_norm_titles: HashSet::new(),
            watchlist_norm_titles: HashSet::new(),
            dismissed_keys: HashSet::new(),
            abandoned_texts: Vec::new(),
            preferred_countries: HashSet::new(),
        }
    }

    #[test]
    fn test_hard_genre_gate_blocks_shawshank_under_talk_to_me() {
        let anchor = mk(
            "tt10638522",
            "Talk to Me",
            &["Horror", "Thriller"],
            &["Sophie Wilde"],
            7.1,
            "Friends conjure spirits using an embalmed hand.",
            "Intense suspense and dread.",
        );
        let shawshank = mk(
            "tt0111161",
            "The Shawshank Redemption",
            &["Drama"],
            &["Tim Robbins"],
            9.3,
            "Two imprisoned men bond over a number of years.",
            "Masterful dialogue and acclaimed screenplay.",
        );
        let hereditary = mk(
            "tt7784604",
            "Hereditary",
            &["Horror", "Thriller", "Mystery"],
            &["Toni Collette"],
            7.3,
            "A grieving family is haunted by sinister supernatural forces.",
            "Terrifying suspense and sharp writing.",
        );

        let mut ratings = HashMap::new();
        ratings.insert("dialogue".into(), 2);
        let ranked = rank_candidates(
            &anchor,
            &[shawshank, hereditary],
            &ratings,
            &FilterOptions::default(),
            &empty_taste(false),
            None,
        );
        assert_eq!(ranked.len(), 1);
        assert_eq!(ranked[0].meta.imdb_id, "tt7784604");
    }

    #[test]
    fn test_cast_loved_bypasses_genre_gate_for_same_actor() {
        let anchor = mk(
            "tt10638522",
            "Talk to Me",
            &["Horror", "Thriller"],
            &["Sophie Wilde"],
            7.1,
            "Supernatural hand horror.",
            "",
        );
        let drama_same_actor = mk(
            "tt9990001",
            "Actor Drama",
            &["Drama"],
            &["Sophie Wilde"],
            7.0,
            "Quiet character drama.",
            "",
        );
        let mut ratings = HashMap::new();
        ratings.insert("cast".into(), 2);
        let ranked = rank_candidates(
            &anchor,
            &[drama_same_actor],
            &ratings,
            &FilterOptions::default(),
            &empty_taste(false),
            None,
        );
        assert_eq!(ranked.len(), 1);
        assert_eq!(ranked[0].meta.imdb_id, "tt9990001");
    }

    #[test]
    fn test_country_and_dialogue_quality_scoring() {
        let anchor = mk(
            "tt0001",
            "Generic Thriller",
            &["Thriller", "Mystery"],
            &["Actor A"],
            6.1,
            "A detective investigates a disappearance.",
            "",
        );
        let mut korean = mk(
            "tt0002",
            "Memories of Murder",
            &["Crime", "Thriller", "Mystery"],
            &["Song Kang-ho"],
            8.1,
            "Detectives hunt a serial killer in rural Korea.",
            "Brilliant screenplay and sharp dialogue.",
        );
        korean.country = "South Korea".into();
        let mut us = mk(
            "tt0003",
            "Average Thriller",
            &["Thriller"],
            &["Actor B"],
            5.8,
            "A detective solves a case.",
            "Weak dialogue.",
        );
        us.country = "United States".into();

        let filters = FilterOptions {
            selected_genres: vec!["Thriller".into()],
            country: Some("kr".into()),
            ..Default::default()
        };
        let mut ratings = HashMap::new();
        ratings.insert("dialogue".into(), -1);

        let ranked = rank_candidates(
            &anchor,
            &[us, korean],
            &ratings,
            &filters,
            &empty_taste(false),
            None,
        );
        assert_eq!(ranked[0].meta.imdb_id, "tt0002");
    }
}
