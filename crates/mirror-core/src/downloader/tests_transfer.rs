//! End-to-end transfer tests: a real `DownloadManager` against a local server.

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use aes::cipher::{block_padding::Pkcs7, BlockEncryptMut, KeyIvInit};
use axum::extract::{Path as UrlPath, State};
use axum::http::{HeaderMap, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::routing::get;
use axum::Router;

use super::*;
use crate::anime::providers::BoxFuture;
use crate::anime::{
    AnimeError, AnimeProvider, AnimeStream, AudioEdition, Media, SkipRanges, SkipSegment,
    StreamVariant, MIME_HLS, MIME_MP4,
};
use crate::events::NoopEventSink;

#[path = "bench_transfer.rs"]
mod bench;

const KEY: [u8; 16] = *b"0123456789abcdef";

type Handler = dyn Fn(&str, &HeaderMap, usize) -> Response + Send + Sync;

struct Server {
    base: String,
    hits: Arc<Mutex<HashMap<String, usize>>>,
}

impl Server {
    /// `handler(path, headers, nth_request_for_path)`
    async fn start(
        handler: impl Fn(&str, &HeaderMap, usize) -> Response + Send + Sync + 'static,
    ) -> Self {
        let hits: Arc<Mutex<HashMap<String, usize>>> = Default::default();
        let state: (Arc<Handler>, _) = (Arc::new(handler), Arc::clone(&hits));
        let app = Router::new()
            .route(
                "/{*p}",
                get(
                    |State((h, hits)): State<(
                        Arc<Handler>,
                        Arc<Mutex<HashMap<String, usize>>>,
                    )>,
                     UrlPath(p): UrlPath<String>,
                     headers: HeaderMap| async move {
                        let n = {
                            let mut g = hits.lock().unwrap();
                            let e = g.entry(p.clone()).or_default();
                            *e += 1;
                            *e
                        };
                        h(&p, &headers, n)
                    },
                ),
            )
            .with_state(state);
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let base = format!("http://{}", listener.local_addr().unwrap());
        tokio::spawn(async move { axum::serve(listener, app).await.unwrap() });
        Self { base, hits }
    }

    fn hits(&self, path: &str) -> usize {
        self.hits.lock().unwrap().get(path).copied().unwrap_or(0)
    }
}

struct Source {
    name: &'static str,
    stream: AnimeStream,
}

impl AnimeProvider for Source {
    fn name(&self) -> &str {
        self.name
    }
    fn label(&self) -> &str {
        self.name
    }
    fn resolve<'a>(
        &'a self,
        _: &'a Media,
        _: i32,
        _: AudioEdition,
    ) -> BoxFuture<'a, Result<AnimeStream, AnimeError>> {
        Box::pin(async { Ok(self.stream.clone()) })
    }
}

struct Rig {
    dir: PathBuf,
    db: Arc<AppDb>,
    mgr: Arc<DownloadManager>,
}

impl Drop for Rig {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.dir);
    }
}

impl Rig {
    async fn new(sources: Vec<(&'static str, AnimeStream)>) -> Self {
        let dir = std::env::temp_dir().join(format!("mirror-transfer-{}", Uuid::new_v4()));
        std::fs::create_dir_all(dir.join("dl")).unwrap();
        let db = Arc::new(
            AppDb::open_in_memory()
                .unwrap()
                .with_default_download_dir(dir.join("dl").to_string_lossy().to_string()),
        );
        let client = Arc::new(NetMirrorClient::new());
        let images = Arc::new(crate::cache::ImageCache::new(
            dir.join("img"),
            client.stream_client().clone(),
        ));
        let proxy = crate::proxy::start_proxy_server(Arc::clone(&client), Arc::clone(&db), images)
            .await
            .unwrap();
        let mut anime = AnimeService::for_client(&client);
        anime.skip_client = None;
        let mut media = Media {
            id: 21,
            episodes: Some(12),
            status: Some("FINISHED".into()),
            ..Default::default()
        };
        media.title.english = Some("Test".into());
        anime.metadata.remember(&[media]);
        anime.providers = sources
            .into_iter()
            .map(|(name, stream)| Arc::new(Source { name, stream }) as Arc<dyn AnimeProvider>)
            .collect();
        let mgr = Arc::new(
            DownloadManager::new(
                Arc::clone(&db),
                client,
                proxy,
                Arc::new(NoRemuxHlsRemuxer),
                Arc::new(NoopEventSink),
            )
            .with_anime(Arc::new(anime)),
        );
        Self { dir, db, mgr }
    }

    async fn enqueue(&self, quality: &str, langs: &[&str]) -> String {
        self.mgr
            .enqueue(EnqueueDownloadRequest {
                ott: "anime".into(),
                title_id: "21".into(),
                content_id: "21:sub:1".into(),
                title: "Test".into(),
                quality: quality.into(),
                audio_langs: langs.iter().map(|l| l.to_string()).collect(),
                ..Default::default()
            })
            .await
            .unwrap()
            .id
    }

    async fn finish(&self, id: &str) -> DownloadRecord {
        for _ in 0..500 {
            let rec = self.db.get_download(id).unwrap().unwrap();
            if !matches!(rec.status.as_str(), "queued" | "downloading") {
                return rec;
            }
            tokio::time::sleep(Duration::from_millis(20)).await;
        }
        panic!("download did not finish");
    }
}

fn hls(server: &Server, path: &str) -> AnimeStream {
    AnimeStream {
        url: format!("{}/{path}", server.base),
        mime_type: MIME_HLS.into(),
        ..Default::default()
    }
}

fn status(code: u16) -> Response {
    StatusCode::from_u16(code).unwrap().into_response()
}

fn encrypt(plain: &[u8], iv: u128) -> Vec<u8> {
    cbc::Encryptor::<aes::Aes128>::new(&KEY.into(), &iv.to_be_bytes().into())
        .encrypt_padded_vec_mut::<Pkcs7>(plain)
}

const MULTI: &str = "#EXTM3U\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"Japanese\",LANGUAGE=\"ja\",DEFAULT=YES,URI=\"ja.m3u8\"\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"English\",LANGUAGE=\"en\",URI=\"en.m3u8\"\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"Hindi\",LANGUAGE=\"hi\",URI=\"hi.m3u8\"\n\
#EXT-X-STREAM-INF:BANDWIDTH=1,RESOLUTION=1920x1080,AUDIO=\"a\"\nv.m3u8\n";

fn multi_audio(p: &str) -> Response {
    match p {
        "m.m3u8" => MULTI.into_response(),
        p if p.ends_with(".m3u8") => {
            let t = p.trim_end_matches(".m3u8");
            format!("#EXTM3U\n#EXTINF:4,\n{t}0.ts\n#EXTINF:4,\n{t}1.ts\n#EXT-X-ENDLIST\n")
                .into_response()
        }
        p => p.to_string().into_response(),
    }
}

fn names(rec: &DownloadRecord) -> Vec<&str> {
    rec.audio_tracks.iter().map(|t| t.name.as_str()).collect()
}

#[tokio::test]
async fn aes128_segments_are_decrypted_with_explicit_and_sequence_ivs() {
    let server = Server::start(|p, _, _| match p {
        "v.m3u8" => "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:7\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF:4,\ns7\n#EXTINF:4,\ns8\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\",IV=0xFF\n#EXTINF:4,\nsx\n#EXT-X-KEY:METHOD=NONE\n#EXTINF:4,\nplain\n#EXT-X-ENDLIST\n".into_response(),
        "k" => KEY.to_vec().into_response(),
        "s7" => encrypt(b"seven", 7).into_response(),
        "s8" => encrypt(b"eight", 8).into_response(),
        "sx" => encrypt(b"explicit", 255).into_response(),
        "plain" => "plain".into_response(),
        _ => status(404),
    })
    .await;
    let rig = Rig::new(vec![("enc", hls(&server, "v.m3u8"))]).await;
    let rec = rig.finish(&rig.enqueue("best", &[]).await).await;
    assert_eq!(rec.status, "completed", "{}", rec.error);
    let dir = Path::new(&rec.file_path).parent().unwrap();
    for (i, want) in ["seven", "eight", "explicit", "plain"].iter().enumerate() {
        let got = std::fs::read(dir.join(format!("v_{i:05}.ts"))).unwrap();
        assert_eq!(got, want.as_bytes());
    }
    assert!(!std::fs::read_to_string(dir.join("video.m3u8"))
        .unwrap()
        .contains("EXT-X-KEY"));
    assert_eq!(server.hits("k"), 1, "the key is fetched once");
    assert_eq!(rec.details.source, "enc");
}

#[tokio::test]
async fn keeps_every_language_by_default_and_only_the_chosen_ones_otherwise() {
    let server = Server::start(|p, _, _| multi_audio(p)).await;
    let rig = Rig::new(vec![("s", hls(&server, "m.m3u8"))]).await;
    let all = rig.finish(&rig.enqueue("1080p", &[]).await).await;
    assert_eq!(names(&all), ["Japanese", "English", "Hindi"]);
    assert_eq!(all.details.height, 1080);

    let rig = Rig::new(vec![("s", hls(&server, "m.m3u8"))]).await;
    let some = rig.finish(&rig.enqueue("1080p", &["en", "hi"]).await).await;
    assert_eq!(names(&some), ["English", "Hindi"]);
    assert_eq!(some.details.audio_langs, ["en", "hi"]);
    assert!(some.audio_tracks[0].is_default);

    // None of the chosen languages exist: keep the original audio instead of silence.
    let rig = Rig::new(vec![("s", hls(&server, "m.m3u8"))]).await;
    let none = rig.finish(&rig.enqueue("1080p", &["fr"]).await).await;
    assert_eq!(names(&none), ["Japanese"]);
}

#[tokio::test]
async fn unavailable_language_is_reported_and_flaky_one_is_recovered() {
    let server = Server::start(|p, _, n| match (p, n) {
        ("hi.m3u8", _) => status(500),
        // An empty 200 must be retried, not saved.
        ("v1.ts", 1) => "".into_response(),
        ("en.m3u8", 1) | ("en1.ts", 1..=3) | ("v0.ts", 1..=3) => status(503),
        _ => multi_audio(p),
    })
    .await;
    let rig = Rig::new(vec![("s", hls(&server, "m.m3u8"))]).await;
    let rec = rig.finish(&rig.enqueue("1080p", &[]).await).await;
    assert_eq!(rec.status, "completed", "{}", rec.error);
    assert_eq!(names(&rec), ["Japanese", "English"]);
    assert_eq!(rec.details.missing_audio, ["Hindi"]);
}

#[tokio::test]
async fn expired_links_are_refreshed_without_refetching_finished_segments() {
    let expired = Arc::new(AtomicUsize::new(0));
    let e = Arc::clone(&expired);
    let server = Server::start(move |p, _, n| match (p, n) {
        ("v1.ts", 1) => {
            e.fetch_add(1, Ordering::Relaxed);
            status(403)
        }
        _ => multi_audio(p),
    })
    .await;
    let rig = Rig::new(vec![("s", hls(&server, "m.m3u8"))]).await;
    let rec = rig.finish(&rig.enqueue("1080p", &[]).await).await;
    assert_eq!(rec.status, "completed", "{}", rec.error);
    assert_eq!(expired.load(Ordering::Relaxed), 1);
    assert_eq!(server.hits("v0.ts"), 1);
    assert_eq!(
        server.hits("m.m3u8"),
        2,
        "one shared master per epoch, including a fresh one after 403"
    );
}

#[tokio::test]
async fn throttled_server_is_given_time_then_finishes() {
    let server = Server::start(|p, _, n| {
        if p == "v0.ts" && n <= 2 {
            return (StatusCode::TOO_MANY_REQUESTS, [("retry-after", "0")]).into_response();
        }
        multi_audio(p)
    })
    .await;
    let rig = Rig::new(vec![("s", hls(&server, "m.m3u8"))]).await;
    let rec = rig.finish(&rig.enqueue("1080p", &[]).await).await;
    assert_eq!(rec.status, "completed", "{}", rec.error);
}

fn mp4_bytes() -> Vec<u8> {
    (0..20_000_000u32).map(|i| (i % 251) as u8).collect()
}

fn mp4_range(data: &[u8], h: &HeaderMap) -> Response {
    let Some((a, b)) = h
        .get("range")
        .and_then(|r| r.to_str().ok()?.strip_prefix("bytes=")?.split_once('-'))
    else {
        return ([("content-type", "video/mp4")], data.to_vec()).into_response();
    };
    let a: usize = a.parse().unwrap();
    let b = b.parse().unwrap_or(data.len() - 1).min(data.len() - 1);
    (
        StatusCode::PARTIAL_CONTENT,
        [
            ("content-type", "video/mp4".to_string()),
            ("content-range", format!("bytes {a}-{b}/{}", data.len())),
        ],
        data[a..=b].to_vec(),
    )
        .into_response()
}

#[tokio::test]
async fn mp4_is_fetched_in_chunks_at_the_requested_quality() {
    let data = Arc::new(mp4_bytes());
    let d = Arc::clone(&data);
    let server = Server::start(move |p, h, n| match p {
        // One chunk fails once and must be retried in place.
        "720.mp4" if n == 3 => status(502),
        "720.mp4" => mp4_range(&d, h),
        _ => status(404),
    })
    .await;
    let url = |q: u32| format!("{}/{q}.mp4", server.base);
    let stream = AnimeStream {
        url: url(1080),
        height: 1080,
        mime_type: MIME_MP4.into(),
        variants: [1080, 720, 360]
            .map(|height| StreamVariant {
                height,
                url: url(height),
            })
            .to_vec(),
        skip_ranges: SkipRanges {
            intro: Some(SkipSegment {
                start_ms: 1000,
                end_ms: 90_000,
                source: String::new(),
            }),
            outro: None,
        },
        ..Default::default()
    };
    let rig = Rig::new(vec![("gg", stream)]).await;
    let rec = rig.finish(&rig.enqueue("720p", &[]).await).await;
    assert_eq!(rec.status, "completed", "{}", rec.error);
    assert_eq!(rec.details.height, 720);
    assert!(rec.details.skip_ranges.intro.is_some());
    assert!(std::fs::read(&rec.file_path).unwrap() == *data);
    assert!(server.hits("720.mp4") >= 4);
}

#[tokio::test]
async fn mp4_chunks_resume_from_saved_state() {
    let data = Arc::new(mp4_bytes());
    let d = Arc::clone(&data);
    let server = Server::start(move |_, h, _| mp4_range(&d, h)).await;
    let rig = Rig::new(vec![]).await;
    let stage = rig.dir.join("stage");
    std::fs::create_dir_all(&stage).unwrap();
    // A previous single-connection attempt got a bit past the first chunk.
    std::fs::write(stage.join("video.mp4.part"), &data[..9_000_000]).unwrap();
    let mut rec = DownloadRecord::default();
    let (_tx, mut rx) = tokio::sync::watch::channel(ControlSignal::Run);
    let url = format!("{}/a.mp4", server.base);
    let end = engine::download_mp4_chunked(
        &rig.mgr,
        &url,
        "",
        &HashMap::new(),
        &stage,
        0,
        &mut rec,
        &mut rx,
    )
    .await;
    let engine::Mp4End::Complete(path) = end else {
        panic!("expected a finished file");
    };
    assert!(std::fs::read(path).unwrap() == *data);
    assert_eq!(server.hits("a.mp4"), 3, "size probe + the two missing chunks");
}

#[tokio::test]
async fn probe_reports_qualities_languages_and_measured_sizes() {
    let server = Server::start(|p, h, _| match p {
        "v0.ts" | "v1.ts" => mp4_range(&vec![0; 40_000], h),
        "ja0.ts" | "ja1.ts" => mp4_range(&vec![0; 1000], h),
        _ => multi_audio(p),
    })
    .await;
    let rig = Rig::new(vec![("s", hls(&server, "m.m3u8"))]).await;
    let p = rig.mgr.probe("anime", "21:sub:1", None).await.unwrap();
    assert_eq!(p.source, "s");
    assert_eq!(
        p.qualities,
        [ProbeQuality {
            height: 1080,
            bytes: 80_000
        }]
    );
    assert_eq!(p.audio.len(), 3);
    assert_eq!(p.audio[2].bytes, 2000);
    assert_eq!(p.duration_sec, 8.0);
}

#[tokio::test]
async fn refetching_adds_missing_languages_and_never_loses_the_finished_file() {
    let hindi_up = Arc::new(AtomicUsize::new(0));
    let up = Arc::clone(&hindi_up);
    let server = Server::start(move |p, _, _| match (p, up.load(Ordering::Relaxed)) {
        ("hi.m3u8", 0) => status(500),
        ("m.m3u8", 1) => status(500),
        _ => multi_audio(p),
    })
    .await;
    let rig = Rig::new(vec![("s", hls(&server, "m.m3u8"))]).await;
    let id = rig.enqueue("1080p", &[]).await;
    assert_eq!(rig.finish(&id).await.details.missing_audio, ["Hindi"]);

    // The source is down: the attempt fails but the file stays playable.
    hindi_up.store(1, Ordering::Relaxed);
    rig.mgr.redownload(&id).await.unwrap();
    let kept = rig.finish(&id).await;
    assert_eq!(kept.status, "completed");
    assert!(kept.file_exists);
    assert_eq!(kept.details.missing_audio, ["Hindi"]);

    hindi_up.store(2, Ordering::Relaxed);
    let before = server.hits("v0.ts");
    rig.mgr.redownload(&id).await.unwrap();
    let full = rig.finish(&id).await;
    assert_eq!(names(&full), ["Japanese", "English", "Hindi"]);
    assert!(full.details.missing_audio.is_empty());
    assert_eq!(server.hits("v0.ts"), before, "existing video is reused");
}

#[tokio::test]
async fn cancelled_refetch_keeps_the_finished_file() {
    let server = Server::start(|p, _, _| multi_audio(p)).await;
    let rig = Rig::new(vec![("s", hls(&server, "m.m3u8"))]).await;
    let id = rig.enqueue("1080p", &[]).await;
    rig.finish(&id).await;
    rig.mgr.redownload(&id).await.unwrap();
    rig.mgr.cancel(&id).await;
    let rec = rig.finish(&id).await;
    assert_eq!(rec.status, "completed");
    assert!(Path::new(&rec.file_path).exists());
}

#[tokio::test]
async fn anime_preload_playback_and_download_share_one_complete_segment() {
    let server = Server::start(|path, _, _| match path {
        "master.m3u8" => {
            "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=1280x720\nv.m3u8\n"
                .into_response()
        }
        "v.m3u8" => "#EXTM3U\n#EXTINF:4,\ns.ts\n#EXT-X-ENDLIST\n".into_response(),
        "s.ts" => vec![17u8; 200_000].into_response(),
        _ => status(404),
    })
    .await;
    let source = hls(&server, "master.m3u8");
    let rig = Rig::new(vec![("fixture", source.clone())]).await;
    let proxy = &rig.mgr.proxy;
    rig.mgr
        .anime
        .as_ref()
        .unwrap()
        .resolve("21:sub:1")
        .await
        .unwrap();
    let (id, master) = proxy
        .register_session(crate::proxy::StreamSession::netmirror(
            Ott::Anime,
            "21:sub:1".into(),
            source.url,
            String::new(),
        ))
        .await;
    let http = rig.mgr.client.http_client();
    let manifest = http.get(master).send().await.unwrap().text().await.unwrap();
    assert!(manifest.contains("#EXT-X-STREAM-INF"));
    let encoded = crate::hls::encode_proxy_url(&format!("{}/s.ts", server.base));
    let segment = format!("{}/hls/{id}/seg.ts?u={encoded}", proxy.base_url());
    for _ in 0..2 {
        let bytes = http
            .get(&segment)
            .send()
            .await
            .unwrap()
            .bytes()
            .await
            .unwrap();
        assert_eq!(bytes.as_ref(), vec![17u8; 200_000]);
    }
    let rec = rig.finish(&rig.enqueue("720p", &[]).await).await;
    assert_eq!(rec.status, "completed", "{}", rec.error);
    let dir = Path::new(&rec.file_path).parent().unwrap();
    assert_eq!(
        std::fs::read(dir.join("v_00000.ts")).unwrap(),
        vec![17u8; 200_000]
    );
    assert_eq!(server.hits("master.m3u8"), 1);
    assert_eq!(server.hits("s.ts"), 1);
}

#[tokio::test]
async fn encrypted_segments_cross_streaming_boundaries() {
    let server = Server::start(|p, _, _| match p {
        "v.m3u8" => "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF:4,\na.ts\n#EXTINF:4,\nb.ts\n#EXT-X-ENDLIST\n".into_response(),
        "k" => KEY.to_vec().into_response(),
        "a.ts" => encrypt(&vec![8; 65536], 0).into_response(),
        "b.ts" => encrypt(&vec![9; 131079], 1).into_response(),
        _ => status(404),
    }).await;
    let rig = Rig::new(vec![("enc", hls(&server, "v.m3u8"))]).await;
    let rec = rig.finish(&rig.enqueue("best", &[]).await).await;
    assert_eq!(rec.status, "completed", "{}", rec.error);
    let dir = Path::new(&rec.file_path).parent().unwrap();
    assert_eq!(
        std::fs::read(dir.join("v_00000.ts")).unwrap(),
        vec![8; 65536]
    );
    assert_eq!(
        std::fs::read(dir.join("v_00001.ts")).unwrap(),
        vec![9; 131079]
    );
}
