pub(super) static RANGES: AtomicUsize = AtomicUsize::new(4);
pub(super) static OVERLAP: std::sync::atomic::AtomicBool =
    std::sync::atomic::AtomicBool::new(false);

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
#[ignore]
async fn bench_anime_transfer() {
    let bytes = Arc::new(
        (0..64 * 1024 * 1024usize)
            .map(|i| (i % 251) as u8)
            .collect::<Vec<_>>(),
    );
    for cap in [4, 8] {
        let data = bytes.clone();
        let slots = Arc::new(tokio::sync::Semaphore::new(cap));
        let app = Router::new().route(
            "/a.mp4",
            get(move |headers: HeaderMap| {
                let data = data.clone();
                let slots = slots.clone();
                async move {
                    let _slot = slots.acquire().await.unwrap();
                    tokio::time::sleep(Duration::from_millis(80)).await;
                    mp4_range(&data, &headers)
                }
            }),
        );
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let url = format!("http://{}/a.mp4", listener.local_addr().unwrap());
        let server = tokio::spawn(async move { axum::serve(listener, app).await.unwrap() });
        let rig = Rig::new(vec![]).await;
        for i in 0..8 {
            for count in if i % 2 == 0 { [4, 8] } else { [8, 4] } {
                RANGES.store(count, Ordering::Relaxed);
                let stage = rig.dir.join("stage");
                std::fs::create_dir_all(&stage).unwrap();
                let (_tx, mut rx) = tokio::sync::watch::channel(ControlSignal::Run);
                let start = std::time::Instant::now();
                let result = engine::download_mp4_chunked(
                    &rig.mgr,
                    &url,
                    "",
                    &HashMap::new(),
                    &stage,
                    0,
                    &mut DownloadRecord::default(),
                    &mut rx,
                )
                .await;
                let elapsed = start.elapsed().as_micros();
                let engine::Mp4End::Complete(path) = result else {
                    panic!("incomplete")
                };
                assert_eq!(std::fs::read(path).unwrap().as_slice(), bytes.as_slice());
                std::fs::remove_dir_all(stage).unwrap();
                if i > 0 {
                    println!("trial,mp4-cap{cap},{i},{count},{elapsed}");
                }
            }
        }
        server.abort();
    }
    let app = Router::new()
        .route(
            "/main.m3u8",
            get(|| async { "#EXTM3U\n#EXTINF:1350,\ns.ts\n#EXT-X-ENDLIST\n" }),
        )
        .route(
            "/s.ts",
            get(|| async {
                tokio::time::sleep(Duration::from_millis(250)).await;
                "payload"
            }),
        )
        .route(
            "/chapters.vtt",
            get(|| async {
                tokio::time::sleep(Duration::from_millis(180)).await;
                include_str!("../anime/fixtures/chapters.vtt")
            }),
        );
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let base = format!("http://{}", listener.local_addr().unwrap());
    let server = tokio::spawn(async move { axum::serve(listener, app).await.unwrap() });
    for i in 0..8 {
        for overlap in if i % 2 == 0 {
            [false, true]
        } else {
            [true, false]
        } {
            OVERLAP.store(overlap, Ordering::Relaxed);
            let stream = AnimeStream {
                url: format!("{base}/main.m3u8"),
                mime_type: MIME_HLS.into(),
                chapter_url: Some(format!("{base}/chapters.vtt")),
                ..Default::default()
            };
            let rig = Rig::new(vec![("fixture", stream)]).await;
            let start = std::time::Instant::now();
            let rec = rig.finish(&rig.enqueue("best", &[]).await).await;
            let elapsed = start.elapsed().as_micros();
            assert_eq!(rec.status, "completed", "{}", rec.error);
            assert!(rec.details.skip_ranges.intro.is_some());
            assert!(rec.details.skip_ranges.outro.is_some());
            if i > 0 {
                println!("trial,chapters,{i},{overlap},{elapsed}");
            }
        }
    }
    server.abort();
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
#[ignore]
async fn bench_anime_transfer_selection() {
    OVERLAP.store(false, Ordering::Relaxed);
    // Both sources serve identical bytes. The first master is faster on A.
    for (label, a_ms, b_ms) in [("slow-first", 120, 35), ("fast-first", 35, 120)] {
        let app = Router::new().route(
            "/{source}/{name}",
            get(
                move |UrlPath((source, name)): UrlPath<(String, String)>| async move {
                    let a = source == "a";
                    if name == "list.m3u8" {
                        tokio::time::sleep(Duration::from_millis(if a { 5 } else { 30 })).await;
                        let mut body = String::from("#EXTM3U\n");
                        for i in 0..48 {
                            body.push_str(&format!("#EXTINF:4,\n{i}.ts\n"));
                        }
                        body.push_str("#EXT-X-ENDLIST\n");
                        return body.into_response();
                    }
                    tokio::time::sleep(Duration::from_millis(if a { a_ms } else { b_ms })).await;
                    let i: u8 = name.trim_end_matches(".ts").parse().unwrap();
                    vec![i; 64 * 1024].into_response()
                },
            ),
        );
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let base = format!("http://{}", listener.local_addr().unwrap());
        let server = tokio::spawn(async move { axum::serve(listener, app).await.unwrap() });
        for i in 0..8 {
            for probe in if i % 2 == 0 {
                [false, true]
            } else {
                [true, false]
            } {
                let source = |name| AnimeStream {
                    url: format!("{base}/{name}/list.m3u8"),
                    mime_type: MIME_HLS.into(),
                    ..Default::default()
                };
                let rig = Rig::new(vec![("a", source("a")), ("b", source("b"))]).await;
                let start = std::time::Instant::now();
                let svc = rig.mgr.anime.as_ref().unwrap();
                let (_, offers) = svc.offers("21:sub:1", None, None, &[]).await.unwrap();
                assert_eq!(offers.len(), 2);
                assert_eq!(offers[0].stream.provider, "a");
                let mut pin = None;
                if probe {
                    let http = rig.mgr.client.stream_client();
                    let sample = |index: usize| {
                        let url = offers[index].stream.url.replace("list.m3u8", "0.ts");
                        async move {
                            let body = http.get(url).send().await.unwrap().bytes().await.unwrap();
                            assert_eq!(body.len(), 64 * 1024);
                            index
                        }
                    };
                    let winner = tokio::select! { idx = sample(0) => idx, idx = sample(1) => idx };
                    pin = Some(offers[winner].stream.provider.clone());
                }
                let id = rig
                    .mgr
                    .enqueue(EnqueueDownloadRequest {
                        ott: "anime".into(),
                        title_id: "21".into(),
                        content_id: "21:sub:1".into(),
                        title: "Test".into(),
                        quality: "best".into(),
                        provider: pin,
                        ..Default::default()
                    })
                    .await
                    .unwrap()
                    .id;
                let rec = rig.finish(&id).await;
                let elapsed = start.elapsed().as_micros();
                assert_eq!(rec.status, "completed", "{}", rec.error);
                let dir = Path::new(&rec.file_path).parent().unwrap();
                for n in 0..48u8 {
                    assert_eq!(
                        std::fs::read(dir.join(format!("v_{n:05}.ts"))).unwrap(),
                        vec![n; 64 * 1024]
                    );
                }
                if i > 0 {
                    println!("trial,{label},{i},{probe},{elapsed}");
                }
            }
        }
        server.abort();
    }
}
