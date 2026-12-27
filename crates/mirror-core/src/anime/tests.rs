use std::collections::HashMap;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use axum::extract::Query;
use axum::http::{header, HeaderMap, StatusCode};
use axum::response::IntoResponse;
use axum::routing::{get, post};
use axum::Router;
use base64::engine::general_purpose::STANDARD;
use base64::Engine;

use super::episodes::{build_episode_page, EpisodeMetadataClient};
use super::http::{build_http_client, request_bytes, MAX_RESPONSE_BYTES};
use super::matching::{dice_score, normalized, plain, unique_match, Candidate};
use super::metadata::{AniListClient, KitsuPrefixSearch};
use super::providers::{
    convert_api_subtitles, ApiSubtitle,
    episode_offset, AniKotoApiProvider, AnimeProvider, BoxFuture, ReAnimeProvider, ReferenceKind,
    ReferenceProvider, ScraperKind, ScraperProvider,
};
use super::service::AnimeService;
use super::skip::{parse_chapter_ranges, SkipClient, SkipFields};
use super::types::{
    parse_episode_id, parse_season_id, parse_title_id, AnimeConfig, AnimeError, AnimeStream,
    AnimeSubtitle, AudioEdition, Media, NextAiringEpisode, SkipRanges, SkipSegment, MIME_HLS,
    MIME_MP4,
};

const FIXTURE_ANILIST_BEBOP: &str = include_str!("fixtures/anilist_cowboy_bebop.json");
const FIXTURE_ANIZIP_BEBOP: &str = include_str!("fixtures/anizip_cowboy_bebop.json");
const FIXTURE_KITSU_KAGUYA: &str = include_str!("fixtures/kitsu_kaguya.json");
const FIXTURE_ANISKIP_BEBOP_EP1: &str = include_str!("fixtures/aniskip_cowboy_bebop_ep1.json");
const FIXTURE_CHAPTERS_VTT: &str = include_str!("fixtures/chapters.vtt");

async fn spawn_mock_server(router: Router) -> String {
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let port = listener.local_addr().unwrap().port();
    tokio::spawn(async move {
        let _ = axum::serve(listener, router).await;
    });
    format!("http://127.0.0.1:{port}")
}

fn test_media() -> Media {
    let mut m = Media {
        id: 1,
        id_mal: Some(1),
        episodes: Some(26),
        status: Some("FINISHED".into()),
        format: Some("TV".into()),
        duration: Some(24),
        average_score: Some(86),
        ..Default::default()
    };
    m.title.english = Some("Cowboy Bebop".into());
    m.title.romaji = Some("Cowboy Bebop".into());
    m.start_date.year = Some(1998);
    m.cover_image.large = Some("https://cdn.example/cover.jpg".into());
    m
}

fn test_metadata() -> Arc<AniListClient> {
    let md = Arc::new(AniListClient::new("http://127.0.0.1:1/unused", build_http_client()));
    md.remember(&[test_media()]);
    md
}

fn playable_stream() -> AnimeStream {
    AnimeStream {
        url: "https://cdn.example/stream.m3u8".into(),
        referer: "https://cdn.example/".into(),
        headers: HashMap::new(),
        mime_type: MIME_HLS.into(),
        subtitles: Vec::new(),
        skip_ranges: SkipRanges::default(),
        chapter_url: None,
        provider: String::new(),
        failed_providers: Vec::new(),
        ..Default::default()
    }
}

struct FakeProvider {
    name: String,
    handler: Arc<dyn Fn(&Media, i32, AudioEdition) -> BoxFuture<'static, Result<AnimeStream, AnimeError>> + Send + Sync>,
}

impl FakeProvider {
    fn new<F, Fut>(name: &str, f: F) -> Arc<dyn AnimeProvider>
    where
        F: Fn(Media, i32, AudioEdition) -> Fut + Send + Sync + 'static,
        Fut: std::future::Future<Output = Result<AnimeStream, AnimeError>> + Send + 'static,
    {
        Arc::new(Self {
            name: name.to_string(),
            handler: Arc::new(move |m, ep, audio| {
                let m = m.clone();
                Box::pin(f(m, ep, audio))
            }),
        })
    }
}

impl AnimeProvider for FakeProvider {
    fn name(&self) -> &str {
        &self.name
    }

    fn label(&self) -> &str {
        &self.name
    }

    fn resolve<'a>(
        &'a self,
        media: &'a Media,
        episode: i32,
        audio: AudioEdition,
    ) -> BoxFuture<'a, Result<AnimeStream, AnimeError>> {
        let fut = (self.handler)(media, episode, audio);
        Box::pin(async move { fut.await })
    }
}

#[test]
fn test_canonical_id_parsing_validation() {
    assert_eq!(parse_title_id("1").unwrap(), 1);
    assert_eq!(parse_title_id("101921").unwrap(), 101921);
    assert!(parse_title_id("0").is_err());
    assert!(parse_title_id("-1").is_err());
    assert!(parse_title_id("1:sub").is_err());
    assert!(parse_title_id("abc").is_err());

    assert_eq!(parse_season_id("1:sub").unwrap(), (1, AudioEdition::Sub));
    assert_eq!(parse_season_id("1:dub").unwrap(), (1, AudioEdition::Dub));
    assert!(parse_season_id("1:raw").is_err());
    assert!(parse_season_id("1").is_err());

    assert_eq!(
        parse_episode_id("1:dub:3").unwrap(),
        (1, AudioEdition::Dub, 3)
    );
    for bad in ["1", "1:all:2", "0:sub:1", "1:sub:0", "1:sub:2:extra", "1:sub:-2"] {
        assert!(
            matches!(parse_episode_id(bad), Err(AnimeError::InvalidArgument(_))),
            "accepted invalid episode ID {bad:?}"
        );
    }
}

#[test]
fn test_strict_matching_and_kaguya_punctuation() {
    let m = test_media();
    assert!(unique_match(
        &m,
        &[Candidate {
            id: "movie".into(),
            titles: vec!["Cowboy Bebop: The Movie".into()],
        }]
    )
    .is_err());
    assert!(unique_match(
        &m,
        &[
            Candidate {
                id: "one".into(),
                titles: vec!["Cowboy Bebop".into()],
            },
            Candidate {
                id: "two".into(),
                titles: vec!["Cowboy Bebop".into()],
            },
        ]
    )
    .is_err());
    assert_eq!(
        unique_match(
            &m,
            &[Candidate {
                id: "one".into(),
                titles: vec!["COWBOY: BEBOP".into()],
            }]
        )
        .unwrap(),
        "one"
    );

    let mut first = Media {
        id: 101921,
        ..Default::default()
    };
    first.title.romaji =
        Some("Kaguya-sama wa Kokurasetai: Tensaitachi no Renai Zunousen".into());
    let mut second = Media {
        id: 112641,
        ..Default::default()
    };
    second.title.romaji =
        Some("Kaguya-sama wa Kokurasetai?: Tensaitachi no Renai Zunousen".into());
    let cands = vec![
        Candidate {
            id: "season1".into(),
            titles: vec!["Kaguya-sama wa Kokurasetai: Tensai-tachi no Renai Zunousen".into()],
        },
        Candidate {
            id: "season2".into(),
            titles: vec!["Kaguya-sama wa Kokurasetai？: Tensai-tachi no Renai Zunousen".into()],
        },
    ];
    assert_eq!(unique_match(&first, &cands).unwrap(), "season1");
    assert_eq!(unique_match(&second, &cands).unwrap(), "season2");
    assert_eq!(normalized("K-On!!"), "kon!!");
    assert_eq!(plain("<b>Hello &amp; &#39;World&#39;</b>"), "Hello & 'World'");
    assert!((dice_score(&["Cowboy Bebop".into()], "Cowboy Bebop") - 1.0).abs() < 1e-6);
}

#[test]
fn test_episode_paging_and_audio_ids() {
    let mut m = test_media();
    m.episodes = Some(120);
    m.status = Some("RELEASING".into());
    m.next_airing_episode = Some(NextAiringEpisode { episode: 53 });

    let p1 = build_episode_page(&m, AudioEdition::Dub, 1);
    assert_eq!(p1.items.len(), 50);
    assert_eq!(p1.next_page, Some(2));
    assert_eq!(p1.items[0].id, "1:dub:1");

    let p2 = build_episode_page(&m, AudioEdition::Dub, 2);
    assert_eq!(p2.items.len(), 2);
    assert_eq!(p2.next_page, None);
    assert_eq!(p2.items[1].num, 52);

    m.status = Some("NOT_YET_RELEASED".into());
    assert!(build_episode_page(&m, AudioEdition::Sub, 1).items.is_empty());
}

#[test]
fn jump_to_one_piece_1011_preserves_audio_and_release_boundary() {
    let mut media = test_media();
    media.id = 21;
    media.status = Some("RELEASING".into());
    media.episodes = None;
    media.next_airing_episode = Some(NextAiringEpisode { episode: 1012 });

    for edition in [AudioEdition::Sub, AudioEdition::Dub] {
        let page = build_episode_page(&media, edition, 21);
        assert_eq!(page.items.first().unwrap().num, 1001);
        assert_eq!(page.items.len(), 11);
        assert_eq!(page.items[10].id, format!("21:{}:1011", edition.as_str()));
        assert_eq!(page.next_page, None);
    }
}

#[test]
fn test_episode_offset_for_continuous_numbering() {
    let mut eps = HashMap::new();
    for n in 13..=24 {
        eps.insert(n.to_string(), n);
    }
    assert_eq!(episode_offset(&eps, 12, 1), (12, 13));
    assert_eq!(episode_offset(&eps, 12, 12), (12, 24));
    assert_eq!(episode_offset(&eps, 12, 13), (0, 0));
}

#[test]
fn test_default_providers_registered_in_order() {
    let svc = AnimeService::new(AnimeConfig::default());
    let names: Vec<String> = svc.providers_info().into_iter().map(|p| p.name).collect();
    assert_eq!(
        names,
        vec![
            "miruro", "animepahe", "allmanga",
            "reanime",
            "animegg",
            "anineko",
            "anikoto",
            "anizone",
            "anibd",
            "senshi",
            "kaa",
            "animedunya",
            "anidbapp",
            "animenosub",
            "animeonsen",
            "aniwaves",
        ]
    );
}

#[tokio::test]
async fn test_fallback_order_identity_and_recovery() {
    let calls: Arc<Mutex<Vec<String>>> = Arc::new(Mutex::new(Vec::new()));
    let mut providers: Vec<Arc<dyn AnimeProvider>> = Vec::new();
    for name in ["anineko", "anikoto", "reanime", "anizone", "animegg"] {
        let calls_ref = Arc::clone(&calls);
        let pname = name.to_string();
        providers.push(FakeProvider::new(name, move |m, ep, audio| {
            let calls_ref = Arc::clone(&calls_ref);
            let pname = pname.clone();
            async move {
                calls_ref.lock().unwrap().push(pname.clone());
                assert_eq!(m.id, 1);
                assert_eq!(ep, 3);
                assert_eq!(audio, AudioEdition::Dub);
                if pname == "anineko" {
                    return Err(AnimeError::Unavailable("down".into()));
                }
                Ok(playable_stream())
            }
        }));
    }

    let svc = AnimeService {
        metadata: test_metadata(),
        prefix_search: None,
        episode_metadata: None,
        skip_client: None,
        providers,
        http: build_http_client(),
        timeout: Some(Duration::from_secs(2)),
        concurrent: false,
        race: Default::default(),
        offer_cache: Default::default(),
    };

    let (_, stream) = svc.resolve("1:dub:3").await.unwrap();
    assert_eq!(stream.provider, "anikoto");

    let (_, recovered) = svc
        .resolve_with_options(
            "1:dub:3",
            None,
            &["anineko".to_string(), "anikoto".to_string()],
        )
        .await
        .unwrap();
    assert_eq!(recovered.provider, "reanime");

    let recorded = calls.lock().unwrap().clone();
    assert_eq!(recorded, vec!["anineko", "anikoto", "reanime"]);

    // Reject unreleased episode beyond AniList count
    assert!(matches!(
        svc.resolve("1:sub:27").await,
        Err(AnimeError::InvalidArgument(_))
    ));
}

#[tokio::test]
async fn test_concurrent_resolution_cancels_stuck_loser_and_promotes_english_sub() {
    let svc = AnimeService {
        metadata: test_metadata(),
        prefix_search: None,
        episode_metadata: None,
        skip_client: None,
        providers: vec![
            FakeProvider::new("stuck", |_m, _ep, _audio| async move {
                tokio::time::sleep(Duration::from_secs(30)).await;
                Ok(playable_stream())
            }),
            FakeProvider::new("embed", |_m, _ep, _audio| async move {
                Ok(AnimeStream {
                    url: "https://host.example/embed/1".into(),
                    mime_type: String::new(),
                    ..Default::default()
                })
            }),
            FakeProvider::new("healthy", |_m, ep, audio| async move {
                assert_eq!(ep, 19);
                assert_eq!(audio, AudioEdition::Sub);
                let mut s = playable_stream();
                s.subtitles.push(AnimeSubtitle {
                    url: "https://cdn.example/en.vtt".into(),
                    label: "English".into(),
                    language: "en".into(),
                    mime_type: "text/vtt".into(),
                    default: false,
                });
                Ok(s)
            }),
        ],
        http: build_http_client(),
        timeout: Some(Duration::from_secs(2)),
        concurrent: true,
        race: Default::default(),
        offer_cache: Default::default(),
    };

    let started = tokio::time::Instant::now();
    let (_, stream) = svc.resolve("1:sub:19").await.unwrap();
    assert_eq!(stream.provider, "healthy");
    assert!(started.elapsed() < Duration::from_secs(1));
    assert!(stream.subtitles[0].default);
}

#[tokio::test]
async fn test_provider_timeout_is_not_masked_as_missing_source() {
    let svc = AnimeService {
        metadata: test_metadata(),
        prefix_search: None,
        episode_metadata: None,
        skip_client: None,
        providers: vec![FakeProvider::new("slow", |_m, ep, _audio| async move {
            Err(AnimeError::Timeout(ep))
        })],
        http: build_http_client(),
        timeout: Some(Duration::from_secs(2)),
        concurrent: true,
        race: Default::default(),
        offer_cache: Default::default(),
    };
    let err = svc.resolve("1:sub:1").await.unwrap_err();
    assert!(err.is_timeout());
}

#[tokio::test]
async fn test_anilist_metadata_normalization_and_graphql_errors() {
    let app = Router::new().route(
        "/",
        post(|body: axum::Json<serde_json::Value>| async move {
            if body
                .get("variables")
                .and_then(|v| v.get("id"))
                .and_then(|v| v.as_i64())
                == Some(99)
            {
                return (
                    StatusCode::OK,
                    r#"{"errors":[{"message":"rate limited"}]}"#.to_string(),
                );
            }
            (StatusCode::OK, FIXTURE_ANILIST_BEBOP.to_string())
        }),
    );
    let base = spawn_mock_server(app).await;
    let svc = AnimeService {
        metadata: Arc::new(AniListClient::new(base, build_http_client())),
        prefix_search: None,
        episode_metadata: None,
        skip_client: None,
        providers: Vec::new(),
        http: build_http_client(),
        timeout: None,
        concurrent: true,
        race: Default::default(),
        offer_cache: Default::default(),
    };

    let detail = svc.title("1").await.unwrap();
    assert_eq!(detail.id, "1");
    assert_eq!(detail.ott, "anime");
    assert_eq!(detail.season_id, "1:sub");
    assert_eq!(detail.seasons.len(), 1);
    assert_eq!(detail.seasons[0].editions.len(), 2);
    assert_eq!(detail.seasons[0].editions[1].id, "1:dub");
    assert_eq!(detail.episodes.as_ref().unwrap().items[0].id, "1:sub:1");
    assert_eq!(
        detail.desc,
        "Space bounty hunters drifting across the solar system."
    );

    assert!(svc.metadata.get(99).await.is_err());
}

#[tokio::test]
async fn test_related_seasons_exclude_spinoffs_and_preserve_selected_release() {
    let a: Media = serde_json::from_str(
        r#"{"id":1,"format":"TV","episodes":2,"startDate":{"year":2020},"title":{"english":"First"},"relations":{"edges":[{"relationType":"SEQUEL","node":{"id":2,"format":"TV","type":"ANIME"}},{"relationType":"SPIN_OFF","node":{"id":3,"format":"TV","type":"ANIME"}}]}}"#,
    )
    .unwrap();
    let b: Media = serde_json::from_str(
        r#"{"id":2,"format":"TV","episodes":2,"startDate":{"year":2021},"title":{"english":"Second"},"relations":{"edges":[{"relationType":"PREQUEL","node":{"id":1,"format":"TV","type":"ANIME"}}]}}"#,
    )
    .unwrap();
    let md = Arc::new(AniListClient::new("http://127.0.0.1:1/unused", build_http_client()));
    md.remember(&[a, b]);
    let svc = AnimeService {
        metadata: md,
        prefix_search: None,
        episode_metadata: None,
        skip_client: None,
        providers: Vec::new(),
        http: build_http_client(),
        timeout: None,
        concurrent: true,
        race: Default::default(),
        offer_cache: Default::default(),
    };

    let detail = svc.title("2").await.unwrap();
    assert_eq!(detail.seasons.len(), 2);
    assert_eq!(detail.seasons[0].id, "1:sub");
    assert_eq!(detail.seasons[1].editions[1].id, "2:dub");
    assert_eq!(detail.season_id, "2:sub");
    assert_eq!(detail.episodes.unwrap().items[0].id, "2:sub:1");
}

#[tokio::test]
async fn test_kitsu_prefix_search_fallback_and_outage_error() {
    let kitsu_calls = Arc::new(AtomicUsize::new(0));
    let kitsu_calls_route = Arc::clone(&kitsu_calls);

    let app = Router::new()
        .route(
            "/anilist",
            post(|| async { r#"{"data":{"Page":{"media":[]}}}"# }),
        )
        .route(
            "/kitsu",
            get(move |Query(q): Query<HashMap<String, String>>| {
                let c = Arc::clone(&kitsu_calls_route);
                async move {
                    c.fetch_add(1, Ordering::Relaxed);
                    assert!(matches!(
                        q.get("filter[text]").map(String::as_str),
                        Some("kagu") | Some("kaguy")
                    ));
                    FIXTURE_KITSU_KAGUYA
                }
            }),
        )
        .route("/down", post(|| async { StatusCode::SERVICE_UNAVAILABLE }))
        .route("/down-kitsu", get(|| async { StatusCode::SERVICE_UNAVAILABLE }));

    let base = spawn_mock_server(app).await;
    let http = build_http_client();
    let svc = AnimeService {
        metadata: Arc::new(AniListClient::new(format!("{base}/anilist"), http.clone())),
        prefix_search: Some(Arc::new(KitsuPrefixSearch::new(
            format!("{base}/kitsu"),
            http.clone(),
        ))),
        episode_metadata: None,
        skip_client: None,
        providers: Vec::new(),
        http: http.clone(),
        timeout: None,
        concurrent: true,
        race: Default::default(),
        offer_cache: Default::default(),
    };

    for q in ["kagu", "kaguy", "kagu"] {
        let items = svc.search(q).await.unwrap();
        assert_eq!(items.len(), 1);
        assert_eq!(items[0].id, "101921");
        assert_eq!(items[0].ott, "anime");
        assert_eq!(items[0].title, "Kaguya-sama: Love is War");
    }
    assert_eq!(kitsu_calls.load(Ordering::Relaxed), 2);

    let down_svc = AnimeService {
        metadata: Arc::new(AniListClient::new(format!("{base}/down"), http.clone())),
        prefix_search: Some(Arc::new(KitsuPrefixSearch::new(
            format!("{base}/down-kitsu"),
            http.clone(),
        ))),
        episode_metadata: None,
        skip_client: None,
        providers: Vec::new(),
        http,
        timeout: None,
        concurrent: true,
        race: Default::default(),
        offer_cache: Default::default(),
    };
    assert!(down_svc.search("kagu").await.is_err());
}

#[tokio::test]
async fn test_episode_metadata_release_local_and_graceful_failure() {
    let calls = Arc::new(AtomicUsize::new(0));
    let calls_route = Arc::clone(&calls);

    let app = Router::new()
        .route(
            "/mappings",
            get(move |Query(q): Query<HashMap<String, String>>| {
                let c = Arc::clone(&calls_route);
                async move {
                    c.fetch_add(1, Ordering::Relaxed);
                    assert_eq!(q.get("anilist_id").map(String::as_str), Some("1"));
                    FIXTURE_ANIZIP_BEBOP
                }
            }),
        )
        .route("/broken", get(|| async { StatusCode::SERVICE_UNAVAILABLE }));

    let base = spawn_mock_server(app).await;
    let http = build_http_client();
    let svc = AnimeService {
        metadata: test_metadata(),
        prefix_search: None,
        episode_metadata: Some(Arc::new(EpisodeMetadataClient::new(
            format!("{base}/mappings"),
            http.clone(),
        ))),
        skip_client: None,
        providers: Vec::new(),
        http: http.clone(),
        timeout: None,
        concurrent: true,
        race: Default::default(),
        offer_cache: Default::default(),
    };

    for audio in ["sub", "dub"] {
        let p = svc.season(&format!("1:{audio}"), 1).await.unwrap();
        assert_eq!(p.items[0].title, "Asteroid Blues");
        assert_eq!(p.items[0].desc, "Correct summary");
        assert_ne!(p.items[0].still, "https://wrong.example/still.jpg");
        assert_eq!(p.items[0].id, format!("1:{audio}:1"));
        assert_eq!(p.items[1].still, "https://correct.example/still.jpg");
        assert_eq!(p.items[1].desc, "Matched TVDB overview");
        assert_eq!(p.items[2].title, "Episode 3");
    }
    assert_eq!(calls.load(Ordering::Relaxed), 1);

    let broken_svc = AnimeService {
        metadata: test_metadata(),
        prefix_search: None,
        episode_metadata: Some(Arc::new(EpisodeMetadataClient::new(
            format!("{base}/broken"),
            http.clone(),
        ))),
        skip_client: None,
        providers: Vec::new(),
        http,
        timeout: None,
        concurrent: true,
        race: Default::default(),
        offer_cache: Default::default(),
    };
    let fallback_page = broken_svc.season("1:dub", 1).await.unwrap();
    assert_eq!(fallback_page.items.len(), 26);
    assert_eq!(fallback_page.items[0].id, "1:dub:1");
}

#[tokio::test]
async fn test_scraper_providers_neko_gg_and_zone() {
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let port = listener.local_addr().unwrap().port();
    let base = format!("http://127.0.0.1:{port}");
    let base_for_neko = base.clone();

    let app = Router::new()
        // AniNeko
        .route(
            "/browser",
            get(|| async { r#"<a class="nv-anime-thumb" href="/watch/bebop"><h3>Cowboy Bebop</h3></a>"# }),
        )
        .route(
            "/watch/bebop/ep-3",
            get(move || {
                let b = base_for_neko.clone();
                async move {
                    format!(
                        r#"<div class="nv-server-grid" data-id="sub"><button data-video="{b}/neko-sub"></button></div><div class="nv-server-grid" data-id="dub"><button data-video="{b}/neko-dub"></button></div>"#
                    )
                }
            }),
        )
        .route("/neko-sub", get(|| async { "<html>embed only</html>" }))
        .route(
            "/neko-dub",
            get(|| async { r#"const src = "https://cdn.example/master.m3u8?a=1&amp;b=2""# }),
        )
        // AnimeGG
        .route(
            "/search/",
            get(|| async { r#"<a class="mse" href="/series/bebop"><h2>Cowboy Bebop</h2></a>"# }),
        )
        .route(
            "/series/bebop",
            get(|| async {
                r#"<li><a class="anm_det_pop" href="/bebop-episode-3"><strong>Episode 3</strong></a><span class="btn-subbed">Sub</span></li>"#
            }),
        )
        .route(
            "/bebop-episode-3",
            get(|| async {
                r#"<a data-toggle="tab" data-id="123" data-version="subbed">Sub</a><a data-toggle="tab" data-id="999" data-version="dubbed">Dub</a>"#
            }),
        )
        .route(
            "/embed/123",
            get(|| async {
                r#"var videoSources = [{file: '/video/360.mp4', label: '360p'},{file: '/video/1080.mp4', label: '1080p'},{file: '/video/720.mp4', label: '720p'}];"#
            }),
        )
        // AniZone
        .route(
            "/anime",
            get(|| async {
                r#"items: JSON.parse('[{\u0022slug\u0022:\u0022bebop\u0022,\u0022main_title\u0022:\u0022Cowboy Bebop\u0022,\u0022start_year\u0022:1998}]')"#
            }),
        )
        .route(
            "/anime/bebop/3",
            get(|| async {
                r#"vidstackPlayer(JSON.parse('{\u0022src\u0022:\u0022https:\\/\\/cdn.example\\/master.m3u8\u0022,\u0022chapter\u0022:\u0022https://cdn.example/chapters.vtt\u0022,\u0022subtitles\u0022:[{\u0022file\u0022:\u0022https://cdn.example/en.vtt\u0022,\u0022title\u0022:\u0022English\u0022,\u0022language\u0022:\u0022en\u0022,\u0022default\u0022:true},{\u0022file\u0022:\u0022javascript:alert(1)\u0022,\u0022title\u0022:\u0022Bad\u0022}]}'))"#
            }),
        );

    tokio::spawn(async move {
        let _ = axum::serve(listener, app).await;
    });

    let http = build_http_client();
    let media = test_media();

    let neko = ScraperProvider::new(ScraperKind::AniNeko, &base, http.clone());
    let neko_stream = neko.resolve(&media, 3, AudioEdition::Dub).await.unwrap();
    assert_eq!(neko_stream.url, "https://cdn.example/master.m3u8?a=1&b=2");
    assert_eq!(neko_stream.mime_type, MIME_HLS);

    let gg = ScraperProvider::new(ScraperKind::AnimeGG, &base, http.clone());
    let mut gg_stream = gg.resolve(&media, 3, AudioEdition::Sub).await.unwrap();
    assert_eq!(gg_stream.url, format!("{base}/video/1080.mp4"));
    assert_eq!(gg_stream.height, 1080);
    gg_stream.select_variant(Some(720));
    assert_eq!(gg_stream.url, format!("{base}/video/720.mp4"));
    gg_stream.select_variant(Some(480));
    assert_eq!(gg_stream.height, 360);
    assert_eq!(gg_stream.mime_type, MIME_MP4);
    assert!(gg.resolve(&media, 3, AudioEdition::Dub).await.is_err());

    let zone = ScraperProvider::new(ScraperKind::AniZone, &base, http);
    let zone_stream = zone.resolve(&media, 3, AudioEdition::Sub).await.unwrap();
    assert_eq!(zone_stream.url, "https://cdn.example/master.m3u8");
    assert_eq!(zone_stream.subtitles.len(), 1);
    assert_eq!(zone_stream.subtitles[0].language, "en");
    assert_eq!(
        zone_stream.chapter_url.as_deref(),
        Some("https://cdn.example/chapters.vtt")
    );
    assert!(zone.resolve(&media, 3, AudioEdition::Dub).await.is_err());
}

#[tokio::test]
async fn test_reference_and_api_providers_end_to_end() {
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let port = listener.local_addr().unwrap().port();
    let base = format!("http://127.0.0.1:{port}");
    let base_anibd = base.clone();
    let base_onsen = base.clone();

    // Encoded AnimeOnsen cookie: each byte minus 1 so adding 1 yields "secret-tok"
    let raw_tok: Vec<u8> = "secret-tok".bytes().map(|b| b.wrapping_sub(1)).collect();
    let ao_cookie = STANDARD.encode(raw_tok);

    let app = Router::new()
        .route(
            "/miruro/episodes/1",
            get(|| async { r#"{"mappings":{"anilistId":1},"providers":{"bee":{"episodes":{"dub":[{"number":3,"id":"watch/bee/1/dub/anikoto-3"}]}}}}"# }),
        )
        .route(
            "/miruro/watch/bee/1/dub/anikoto-3",
            get(|| async {
                r#"{"audio":"dub","streams":[{"url":"https://cdn.example/master.m3u8","type":"hls"}]}"#
            }),
        )
        // ReAnime
        .route(
            "/anime/1/3/dub",
            get(|| async {
                r#"{"audio":"dub","streams":[{"url":"https://player.example/embed/1","type":"embed"},{"url":"https://cdn.example/reanime.m3u8","type":"hls"}],"subtitles":[{"url":"https://cdn.example/en.vtt","label":"English","lang":"en"}]}"#
            }),
        )
        // AniKoto API
        .route(
            "/search",
            get(|| async {
                r#"{"success":true,"results":{"data":[{"slug":"wrong","title":"Cowboy Bebop Movie"},{"slug":"bebop/ep-1","title":"Cowboy Bebop"}]}}"#
            }),
        )
        .route(
            "/episodes/bebop",
            get(|| async {
                r#"{"success":true,"results":{"episodes":[{"episode_no":3,"server_ids":"opaque+/=","mal_id":"1"}]}}"#
            }),
        )
        .route(
            "/servers",
            get(|| async {
                r#"{"success":true,"results":[{"type":"sub","link_id":"skip"},{"type":"dub","link_id":17},{"type":"dub","link_id":18}]}"#
            }),
        )
        .route(
            "/stream/resolve",
            get(|Query(q): Query<HashMap<String, String>>| async move {
                if q.get("id").map(String::as_str) == Some("17") {
                    r#"{"success":true,"results":{"url":"https://example.com/embed/17","type":"embed"}}"#
                } else {
                    r#"{"success":true,"results":{"url":"https://cdn.example/anikoto-api.m3u8","type":"hls","embedUrl":"https://player.example/embed/18","subtitles":[{"src":"https://cdn.example/en.vtt","srclang":"en","label":"English"}]}}"#
                }
            }),
        )
        // AniBD
        .route(
            "/api2.php",
            get(|| async {
                r#"[{"server_name":"sub","server_data":[{"name":"1","link":"provider-ep"}]}]"#
            }),
        )
        .route(
            "/apilink.php",
            get(move || {
                let b = base_anibd.clone();
                async move { format!(r#"[{{"server":"primary","link":"{b}/anibd-player"}}]"#) }
            }),
        )
        .route(
            "/anibd-player",
            get(|| async { r#"videoUrl: "https://cdn.example/anibd.m3u8""# }),
        )
        // AnimeDunya
        .route(
            "/en/play/1/2",
            get(|| async {
                r#"<script>const state = {"stream":{"source":"https://cdn.example/dunya.m3u8","subtitles":[{"src":"https://cdn.example/en.vtt","label":"English","srclang":"en","default":true}]}};</script>"#
            }),
        )
        // Senshi
        .route(
            "/episode-embeds/1/4",
            get(|| async {
                r#"[{"status":"sub","remote_source_id":"sub-id"},{"status":"dub","remote_source_id":"dub-id"}]"#
            }),
        )
        .route(
            "/_v1/sources",
            get(|| async {
                r#"[{"source":{"src":"https://cdn.example/senshi-dub.m3u8","audio":"dub"},"tracks":[{"vtt_url":"https://cdn.example/en.vtt","label":"English"}]}]"#
            }),
        )
        .route(
            "/episodes/1",
            get(|| async { r#"[{"ep_id":4,"intro":[5,95],"outro":[1320,1410]}]"# }),
        )
        // KAA
        .route(
            "/api/fsearch",
            post(|| async {
                r#"{"result":[{"slug":"cowboy-bebop","title":"Cowboy Bebop","title_en":"Cowboy Bebop","type":"tv","year":1998,"locales":["ja-JP"]}]}"#
            }),
        )
        .route(
            "/api/show/cowboy-bebop",
            get(|| async { r#"{"type":"tv","locales":["ja-JP"]}"# }),
        )
        .route(
            "/api/show/cowboy-bebop/episodes",
            get(|| async {
                r#"{"result":[{"episode_number":1,"slug":"abc123","title":"Session 1"}],"pages":[]}"#
            }),
        )
        .route(
            "/api/show/cowboy-bebop/episode/ep-1-abc123",
            get(|| async {
                r#"{"servers":[{"src":"https://server.example/play?id=stream-id","name":"primary"}]}"#
            }),
        )
        // AniKoto direct + AniWaves direct (shared /filter path distinguished by provider)
        .route(
            "/filter",
            get(|| async {
                r#"<a class="name d-title" href="/watch/cowboy-bebop-123" data-jp="カウボーイビバップ">Cowboy Bebop</a>"#
            }),
        )
        .route(
            "/watch/cowboy-bebop-123",
            get(|| async { r#"<div data-id="23"></div>"# }),
        )
        .route(
            "/ajax/episode/list/23",
            get(|| async {
                r#"{"result":"<a data-id=\"1\" data-num=\"1\" data-ids=\"srv\" data-sub=\"1\"></a>"}"#
            }),
        )
        .route(
            "/ajax/episode/list/123",
            get(|| async {
                r#"{"status":"200","result":"<a data-num=\"1\" data-slug=\"ep-1\" data-ids=\"id1\" data-sub=\"1\"></a>"}"#
            }),
        )
        .route(
            "/ajax/server/list",
            get(|| async {
                r#"{"status":"200","result":"<div data-type=\"sub\"><ul><li data-link-id=\"link1\">Primary</li></ul></div>"}"#
            }),
        )
        .route(
            "/ajax/server",
            get(|| async {
                r#"{"result":{"url":"https://cdn.example/anikoto-site.m3u8","intro":[10,90]}}"#
            }),
        )
        .route(
            "/ajax/sources",
            get(|| async {
                r#"{"status":"200","result":{"url":"https://cdn.example/aniwaves.m3u8"}}"#
            }),
        )
        // AnimeOnsen
        .route(
            "/",
            get(move || {
                let b = base_onsen.clone();
                let c = ao_cookie.clone();
                async move {
                    (
                        StatusCode::OK,
                        [(header::SET_COOKIE, format!("ao.session={c}; Path=/"))],
                        format!(
                            r#"<meta name="ao-api-origin" content="{b}"><meta name="ao-search-origin" content="{b}"><meta name="ao-search-token" content="search-tok">"#
                        ),
                    )
                        .into_response()
                }
            }),
        )
        .route(
            "/multi-search",
            post(|| async {
                r#"{"results":[{"hits":[{"content_id":"ao1","content_title_en":"Cowboy Bebop"}]}]}"#
            }),
        )
        .route(
            "/v4/content/ao1/episodes",
            get(|| async { r#"{"1":{"contentTitle_episode_en":"Asteroid Blues"}}"# }),
        )
        .route(
            "/v4/content/ao1/video/1",
            get(|headers: HeaderMap| async move {
                assert_eq!(
                    headers
                        .get(header::AUTHORIZATION)
                        .and_then(|v| v.to_str().ok()),
                    Some("Bearer secret-tok")
                );
                r#"{"uri":{"stream":"https://cdn.example/onsen.m3u8","subtitles":{"en-US":"https://cdn.example/en.vtt"}},"metadata":{"mal_id":1,"total_episodes":26,"is_movie":false,"episode":[{"skipIntro_s":15,"skipIntro_e":105}],"subtitles":{"en-US":"English"}}}"#
            }),
        );

    tokio::spawn(async move {
        let _ = axum::serve(listener, app).await;
    });

    let http = build_http_client();
    let media = test_media();

    let miruro = ReAnimeProvider::direct(&format!("{base}/miruro"), "miruro", "Miruro", http.clone());
    let stream = miruro.resolve(&media, 3, AudioEdition::Dub).await.unwrap();
    assert_eq!(stream.provider, "miruro");
    assert!(stream.referer.is_empty());
    assert_eq!(stream.url, "https://cdn.example/master.m3u8");

    let reanime = ReAnimeProvider::new(&base, http.clone());
    let s = reanime.resolve(&media, 3, AudioEdition::Dub).await.unwrap();
    assert_eq!(s.url, "https://cdn.example/reanime.m3u8");
    assert_eq!(s.subtitles.len(), 1);

    let ak_api = AniKotoApiProvider::new(&base, http.clone());
    let s = ak_api.resolve(&media, 3, AudioEdition::Dub).await.unwrap();
    assert_eq!(s.url, "https://cdn.example/anikoto-api.m3u8");
    assert_eq!(s.referer, "https://player.example/");
    assert!(AniKotoApiProvider::new("", http.clone())
        .resolve(&media, 1, AudioEdition::Sub)
        .await
        .is_err());

    let anibd = ReferenceProvider::new(ReferenceKind::AniBD, &base, "", http.clone());
    let s = anibd.resolve(&media, 1, AudioEdition::Sub).await.unwrap();
    assert_eq!(s.url, "https://cdn.example/anibd.m3u8");

    let dunya = ReferenceProvider::new(ReferenceKind::AnimeDunya, &base, "", http.clone());
    let s = dunya.resolve(&media, 2, AudioEdition::Sub).await.unwrap();
    assert_eq!(s.url, "https://cdn.example/dunya.m3u8");
    assert_eq!(s.subtitles.len(), 1);
    assert!(dunya.resolve(&media, 2, AudioEdition::Dub).await.is_err());

    let senshi = ReferenceProvider::new(ReferenceKind::Senshi, &base, &base, http.clone());
    let s = senshi.resolve(&media, 4, AudioEdition::Dub).await.unwrap();
    assert_eq!(s.url, "https://cdn.example/senshi-dub.m3u8");
    assert_eq!(s.subtitles.len(), 1);
    let skips = senshi.fetch_episode_skips(1, 4).await;
    assert_eq!(skips.intro.unwrap().start_ms, 5_000);
    assert_eq!(skips.outro.unwrap().end_ms, 1_410_000);

    let kaa = ReferenceProvider::new(ReferenceKind::Kaa, &base, "", http.clone());
    let s = kaa.resolve(&media, 1, AudioEdition::Sub).await.unwrap();
    assert_eq!(s.url, "https://hls.krussdomi.com/manifest/stream-id/master.m3u8");
    assert_eq!(s.referer, "https://krussdomi.com/");

    let anikoto = ReferenceProvider::new(ReferenceKind::AniKoto, &base, "", http.clone());
    let s = anikoto.resolve(&media, 1, AudioEdition::Sub).await.unwrap();
    assert_eq!(s.url, "https://cdn.example/anikoto-site.m3u8");
    assert_eq!(s.skip_ranges.intro.unwrap().end_ms, 90_000);

    let aniwaves = ReferenceProvider::new(ReferenceKind::AniWaves, &base, "", http.clone());
    let s = aniwaves.resolve(&media, 1, AudioEdition::Sub).await.unwrap();
    assert_eq!(s.url, "https://cdn.example/aniwaves.m3u8");

    let onsen = ReferenceProvider::new(ReferenceKind::AnimeOnsen, &base, "", http);
    let s = onsen.resolve(&media, 1, AudioEdition::Sub).await.unwrap();
    assert_eq!(s.url, "https://cdn.example/onsen.m3u8");
    assert_eq!(
        s.headers.get("Authorization").map(String::as_str),
        Some("Bearer secret-tok")
    );
    assert_eq!(s.skip_ranges.intro.unwrap().start_ms, 15_000);
    assert_eq!(s.subtitles.len(), 1);
    assert!(s.subtitles[0].default);
}

#[tokio::test]
async fn test_skip_fields_chapters_and_aniskip_waterfall() {
    let fields: SkipFields = serde_json::from_str(
        r#"{"intro":[10,95.5],"outro":{"start":"1320","end":"1410"},"skip_data":{"intro":[1,2]}}"#,
    )
    .unwrap();
    let parsed = fields.to_ranges();
    assert_eq!(parsed.intro.as_ref().unwrap().start_ms, 10_000);
    assert_eq!(parsed.intro.as_ref().unwrap().end_ms, 95_500);
    assert_eq!(parsed.outro.as_ref().unwrap().start_ms, 1_320_000);
    assert_eq!(parsed.outro.as_ref().unwrap().end_ms, 1_410_000);

    let chap = parse_chapter_ranges(FIXTURE_CHAPTERS_VTT);
    assert_eq!(chap.intro.as_ref().unwrap().start_ms, 0);
    assert_eq!(chap.intro.as_ref().unwrap().end_ms, 90_000);
    assert_eq!(chap.outro.as_ref().unwrap().start_ms, 1_260_000);
    assert_eq!(chap.outro.as_ref().unwrap().end_ms, 1_350_000);

    let app = Router::new()
        .route("/skip/1/1", get(|| async { FIXTURE_ANISKIP_BEBOP_EP1 }))
        .route("/chapters.vtt", get(|| async { FIXTURE_CHAPTERS_VTT }));
    let base = spawn_mock_server(app).await;
    let http = build_http_client();

    let client = SkipClient::new(format!("{base}/skip"), http.clone());
    // Exact duration within 2s tolerance -> accepted
    let hit = client.get(1, 1, AudioEdition::Sub, 1_440_000).await;
    assert_eq!(hit.intro.as_ref().unwrap().source, "aniskip");
    assert_eq!(hit.intro.as_ref().unwrap().start_ms, 12_500);
    assert_eq!(hit.outro.as_ref().unwrap().end_ms, 1_430_000);

    // Mismatched duration (>2s cut difference) -> rejected
    let miss = client.get(1, 1, AudioEdition::Sub, 1_500_000).await;
    assert!(miss.is_empty());

    // Service waterfall: inline intro takes precedence, AniSkip fills missing outro
    let svc = AnimeService {
        metadata: test_metadata(),
        prefix_search: None,
        episode_metadata: None,
        skip_client: Some(Arc::new(SkipClient::new(format!("{base}/skip"), http.clone()))),
        providers: Vec::new(),
        http,
        timeout: None,
        concurrent: true,
        race: Default::default(),
        offer_cache: Default::default(),
    };
    let inline = SkipRanges {
        intro: Some(SkipSegment {
            start_ms: 5_000,
            end_ms: 85_000,
            source: "provider".into(),
        }),
        outro: None,
    };
    let merged = svc
        .skip_times("1:sub:1", 1_440_000, None, Some(&inline), None, None, None)
        .await;
    assert_eq!(merged.intro.unwrap().source, "provider");
    assert_eq!(merged.outro.unwrap().source, "aniskip");
}

#[tokio::test]
async fn test_response_size_bound_rejects_oversized_upstream() {
    let app = Router::new().route(
        "/huge",
        get(|| async { "x".repeat(MAX_RESPONSE_BYTES + 1) }),
    );
    let base = spawn_mock_server(app).await;
    let http = build_http_client();
    let res = request_bytes(
        &http,
        reqwest::Method::GET,
        &format!("{base}/huge"),
        None,
        None,
    )
    .await;
    assert!(res.is_err());
}

#[tokio::test]
#[ignore = "contacts live catalog and streaming providers"]
async fn live_anime_resolution() {
    let service = AnimeService::default();
    let results = service.search("Cowboy Bebop").await.unwrap();
    assert!(results.iter().any(|item| item.id == "1"));
    let (_, stream) = service.resolve("1:sub:1").await.unwrap();
    eprintln!("Resolved {} with {} subtitle tracks", stream.provider, stream.subtitles.len());
    let client = reqwest::Client::builder().timeout(Duration::from_secs(12)).build().unwrap();
    let mut request = client.get(&stream.url).header(header::REFERER, stream.referer);
    for (key, value) in stream.headers {
        request = request.header(key, value);
    }
    let mut response = request.send().await.unwrap().error_for_status().unwrap();
    let mut prefix = Vec::new();
    while prefix.len() < 16 {
        let Some(chunk) = response.chunk().await.unwrap() else { break };
        prefix.extend_from_slice(&chunk);
    }
    assert!(prefix.starts_with(b"#EXTM3U") || prefix.get(4..8) == Some(b"ftyp"));
}

#[tokio::test]
async fn slower_hd_master_beats_sd_and_recovery_bypasses_cache() {
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    let app = Router::new()
        .route("/sd.m3u8", get(|| async {
            "#EXTM3U\n#EXT-X-STREAM-INF:RESOLUTION=854x480\nsd.ts"
        }))
        .route("/hd.m3u8", get(|| async {
            tokio::time::sleep(Duration::from_millis(80)).await;
            "#EXTM3U\n#EXT-X-STREAM-INF:RESOLUTION=1920x1080\nhd.ts"
        }));
    tokio::spawn(async move { axum::serve(listener, app).await.unwrap() });
    let mut svc = AnimeService::default();
    svc.metadata = test_metadata();
    svc.providers = ["sd", "hd"].into_iter().map(|name| {
        FakeProvider::new(name, move |_, _, _| async move {
            Ok(AnimeStream {
                url: format!("http://{addr}/{name}.m3u8"),
                ..playable_stream()
            })
        })
    }).collect();
    assert_eq!(svc.resolve("1:sub:1").await.unwrap().1.provider, "hd");
    assert_eq!(svc.race.cached("1:sub:1").unwrap().provider, "hd");
    let (_, recovered) = svc.resolve_with_options("1:sub:1", None, &["hd".into()]).await.unwrap();
    assert_eq!(recovered.provider, "sd");
}

#[test]
fn artwork_selection_prefers_high_res_posters_and_landscape_banners() {
    let mut media = test_media();
    media.cover_image.extra_large = Some("  https://cdn.example/xl.jpg  ".into());
    media.cover_image.large = Some("https://cdn.example/large.jpg".into());
    media.cover_image.medium = Some("https://cdn.example/medium.jpg".into());
    media.banner_image = Some("https://cdn.example/banner.jpg".into());

    assert_eq!(media.poster(), "https://cdn.example/xl.jpg");
    assert_eq!(media.banner_url().as_deref(), Some("https://cdn.example/banner.jpg"));
    assert_eq!(media.image(), "https://cdn.example/banner.jpg");

    // Episode stills default to landscape banner art when present.
    let ep_page = build_episode_page(&media, AudioEdition::Sub, 1);
    assert_eq!(ep_page.items[0].still, "https://cdn.example/banner.jpg");

    // Invalid/empty extraLarge and banner fall back cleanly.
    media.cover_image.extra_large = Some("javascript:alert(1)".into());
    media.banner_image = Some("   ".into());
    assert_eq!(media.poster(), "https://cdn.example/large.jpg");
    assert_eq!(media.banner_url(), None);
    assert_eq!(media.image(), "https://cdn.example/large.jpg");

    // Medium fallback when extraLarge and large are missing/invalid.
    media.cover_image.large = Some("not-a-url".into());
    assert_eq!(media.poster(), "https://cdn.example/medium.jpg");
    assert_eq!(media.image(), "https://cdn.example/medium.jpg");
}

#[tokio::test]
async fn home_requests_extra_large_and_applies_artwork_fallbacks() {
    let seen_query = Arc::new(std::sync::Mutex::new(String::new()));
    let seen_query_srv = Arc::clone(&seen_query);
    let app = Router::new().route(
        "/graphql",
        post(move |body: String| {
            let seen_query_srv = Arc::clone(&seen_query_srv);
            async move {
                *seen_query_srv.lock().unwrap() = body;
                axum::Json(serde_json::json!({
                    "data": {
                        "trending": {
                            "media": [
                                {
                                    "id": 10,
                                    "title": { "english": "With Banner" },
                                    "coverImage": {
                                        "extraLarge": "https://cdn.example/10-xl.jpg",
                                        "large": "https://cdn.example/10-lg.jpg",
                                        "medium": "https://cdn.example/10-md.jpg"
                                    },
                                    "bannerImage": "https://cdn.example/10-banner.jpg",
                                    "averageScore": 88
                                },
                                {
                                    "id": 11,
                                    "title": { "english": "Banner Only" },
                                    "coverImage": {},
                                    "bannerImage": "https://cdn.example/11-banner.jpg",
                                    "averageScore": 76
                                },
                                {
                                    "id": 12,
                                    "title": { "english": "Poster Only" },
                                    "coverImage": {
                                        "extraLarge": "",
                                        "large": "https://cdn.example/12-lg.jpg",
                                        "medium": "https://cdn.example/12-md.jpg"
                                    },
                                    "bannerImage": "javascript:bad",
                                    "averageScore": 72
                                }
                            ]
                        },
                        "popular": { "media": [] },
                        "airing": { "media": [] }
                    }
                }))
            }
        }),
    );

    let url = spawn_mock_server(app).await;
    let client = AniListClient::new(format!("{url}/graphql"), build_http_client());
    let home = client.home().await.unwrap();

    let query = seen_query.lock().unwrap().clone();
    assert!(query.contains("extraLarge"), "AniList query must request extraLarge");
    assert!(query.contains("medium"), "AniList query must request medium");

    assert_eq!(home.slider[0].img, "https://cdn.example/10-banner.jpg");
    assert_eq!(home.slider[1].img, "https://cdn.example/11-banner.jpg");
    assert_eq!(home.slider[2].img, "https://cdn.example/12-lg.jpg");

    let items = &home.rows[0].items;
    assert_eq!(items[0].poster, "https://cdn.example/10-xl.jpg");
    assert_eq!(items[1].poster, "https://cdn.example/11-banner.jpg");
    assert_eq!(items[2].poster, "https://cdn.example/12-lg.jpg");
}

#[tokio::test]
async fn detail_falls_back_to_episode_still_when_banner_missing() {
    let app = Router::new().route(
        "/mappings",
        get(|| async {
            axum::Json(serde_json::json!({
                "mappings": { "anilist_id": 1 },
                "episodes": {
                    "1": {
                        "episodeNumber": 1,
                        "title": { "en": "Asteroid Blues" },
                        "image": "https://cdn.example/ep1-still.jpg"
                    }
                }
            }))
        }),
    );
    let url = spawn_mock_server(app).await;

    let mut media = test_media();
    media.cover_image.extra_large = Some("https://cdn.example/detail-xl.jpg".into());
    media.cover_image.large = Some("https://cdn.example/detail-lg.jpg".into());
    media.banner_image = None;

    let metadata = test_metadata();
    metadata.remember(std::slice::from_ref(&media));

    let mut svc = AnimeService::default();
    svc.metadata = metadata;
    svc.episode_metadata = Some(Arc::new(EpisodeMetadataClient::new(
        format!("{url}/mappings"),
        build_http_client(),
    )));

    let detail = svc.title("1").await.unwrap();
    assert_eq!(detail.poster, "https://cdn.example/detail-xl.jpg");
    assert_eq!(detail.backdrop, "https://cdn.example/ep1-still.jpg");
}

#[tokio::test]
async fn kitsu_search_prefers_original_poster_then_large_then_medium() {
    let app = Router::new().route(
        "/anime",
        get(|| async {
            axum::Json(serde_json::json!({
                "data": [
                    {
                        "attributes": {
                            "canonicalTitle": "Alpha",
                            "posterImage": {
                                "original": "https://media.kitsu.app/alpha-orig.jpg",
                                "large": "https://media.kitsu.app/alpha-lg.jpg",
                                "medium": "https://media.kitsu.app/alpha-md.jpg"
                            }
                        },
                        "relationships": { "mappings": { "data": [{ "id": "m1" }] } }
                    },
                    {
                        "attributes": {
                            "canonicalTitle": "Beta",
                            "posterImage": {
                                "original": "javascript:bad",
                                "large": "",
                                "medium": "https://media.kitsu.app/beta-md.jpg"
                            }
                        },
                        "relationships": { "mappings": { "data": [{ "id": "m2" }] } }
                    }
                ],
                "included": [
                    {
                        "id": "m1",
                        "type": "mappings",
                        "attributes": { "externalSite": "anilist/anime", "externalId": "101" }
                    },
                    {
                        "id": "m2",
                        "type": "mappings",
                        "attributes": { "externalSite": "anilist/anime", "externalId": "102" }
                    }
                ]
            }))
        }),
    );

    let url = spawn_mock_server(app).await;
    let kitsu = KitsuPrefixSearch::new(format!("{url}/anime"), build_http_client());
    let results = kitsu.search("alpha").await.unwrap();

    assert_eq!(results.len(), 2);
    assert_eq!(results[0].poster, "https://media.kitsu.app/alpha-orig.jpg");
    assert_eq!(results[1].poster, "https://media.kitsu.app/beta-md.jpg");
}

#[test]
fn api_subtitles_tolerate_null_fields() {
    // Miruro sends null for languages it doesn't know; that must not discard the whole reply.
    let subs: Vec<ApiSubtitle> = serde_json::from_str(
        r#"[{"file":"https://cdn.example/en.vtt","label":"English","kind":"captions","default":true,"language":null,"format":null}]"#,
    )
    .unwrap();
    let out = convert_api_subtitles(subs);
    assert_eq!(out.len(), 1);
    assert_eq!(out[0].label, "English");
    assert!(out[0].language.is_empty());
}

/// Opt-in network check. Only reads HLS playlists. Never logs signed URLs or headers.
#[tokio::test]
#[ignore = "contacts live anime catalog and HLS provider"]
async fn live_anime_manifest_timings() {
    use std::time::Instant;
    let service = AnimeService::default();
    let start = Instant::now();
    let (_, stream) = service
        .resolve("1:sub:1")
        .await
        .unwrap_or_else(|_| panic!("resolution failed"));
    let cold = start.elapsed();
    let start = Instant::now();
    let (_, cached) = service
        .resolve("1:sub:1")
        .await
        .unwrap_or_else(|_| panic!("resolution failed"));
    let repeat = start.elapsed();
    println!(
        "provider={} cold_us={} repeat_us={} same_url={}",
        stream.provider,
        cold.as_micros(),
        repeat.as_micros(),
        stream.url == cached.url
    );
    assert!(
        stream.mime_type == MIME_HLS || stream.url.contains(".m3u8"),
        "need an HLS source"
    );
    let http = reqwest::Client::builder()
        .timeout(Duration::from_secs(10))
        .build()
        .unwrap();
    let mut previous = Vec::new();
    for sample in 0..6 {
        let mut request = http.get(&stream.url);
        if !stream.referer.is_empty() {
            request = request.header(header::REFERER, &stream.referer);
        }
        for (key, value) in &stream.headers {
            request = request.header(key, value);
        }
        let start = Instant::now();
        let mut response = request
            .send()
            .await
            .unwrap_or_else(|_| panic!("manifest request failed"));
        assert!(response.status().is_success(), "HTTP {}", response.status());
        let mut body = Vec::new();
        while let Some(chunk) = response
            .chunk()
            .await
            .unwrap_or_else(|_| panic!("manifest body failed"))
        {
            assert!(body.len() + chunk.len() <= 1024 * 1024);
            body.extend_from_slice(&chunk);
        }
        let elapsed = start.elapsed();
        assert!(body.starts_with(b"#EXTM3U"));
        println!(
            "manifest sample={sample} us={} bytes={} unchanged={} master={}",
            elapsed.as_micros(),
            body.len(),
            previous == body,
            String::from_utf8_lossy(&body).contains("#EXT-X-STREAM-INF")
        );
        previous = body;
        tokio::time::sleep(Duration::from_millis(400)).await;
    }
}
