pub mod client;
pub mod discovery;
pub mod manager;
pub mod models;

pub use discovery::{format_client_name, DeviceNameProvider, StaticDeviceNameProvider};
pub use manager::DesktopCastManager;
pub use models::*;

#[cfg(test)]
mod tests {
    use std::net::{Ipv4Addr, SocketAddr};
    use std::sync::{Arc, Mutex};

    use axum::extract::State as AxumState;
    use axum::http::{HeaderMap, StatusCode};
    use axum::routing::{get, post};
    use axum::{Json, Router};
    use serde_json::{json, Value};
    use tokio::net::{TcpListener, UdpSocket};

    use crate::cast::client::{
        build_url, format_host_for_url, parse_host_and_port, parse_pairing_uri,
    };
    use crate::cast::discovery::{
        candidate_hosts_for_local_ip, filter_and_sort_lan_interfaces, parse_udp_discovery_reply,
        LanInterfaceInfo,
    };
    use crate::cast::manager::{apply_optimistic_control, DesktopCastManager};
    use crate::cast::models::*;
    use crate::db::AppDb;

    #[derive(Default)]
    struct MockTvState {
        pin: String,
        valid_tokens: Vec<String>,
        status: CastPlaybackStatus,
        last_play: Option<Value>,
        last_control: Option<Value>,
        last_token_sync: Option<Value>,
        history_items: Vec<Value>,
        play_blocked: Option<String>,
    }

    async fn spawn_mock_tv(state: Arc<Mutex<MockTvState>>) -> u16 {
        let app = Router::new()
            .route(
                "/v1/info",
                get(|headers: HeaderMap, AxumState(st): AxumState<Arc<Mutex<MockTvState>>>| async move {
                    if headers.contains_key("origin") {
                        return (StatusCode::FORBIDDEN, Json(json!({"error":"Cross-origin requests are not allowed"})));
                    }
                    let bearer = headers
                        .get("authorization")
                        .and_then(|v| v.to_str().ok())
                        .and_then(|s| s.strip_prefix("Bearer "));
                    let g = st.lock().unwrap();
                    let paired = bearer.is_some_and(|b| g.valid_tokens.iter().any(|t| t == b));
                    (
                        StatusCode::OK,
                        Json(json!({
                            "deviceId": "tv-living-room",
                            "deviceName": "Living Room TV",
                            "appVersion": "0.3.0",
                            "protocolVersion": 1,
                            "requiresPairing": true,
                            "paired": paired
                        })),
                    )
                }),
            )
            .route(
                "/v1/pair",
                post(|headers: HeaderMap, AxumState(st): AxumState<Arc<Mutex<MockTvState>>>, body: String| async move {
                    let ct = headers
                        .get("content-type")
                        .and_then(|v| v.to_str().ok())
                        .unwrap_or("")
                        .to_ascii_lowercase();
                    if !ct.contains("application/json") {
                        return (StatusCode::UNSUPPORTED_MEDIA_TYPE, Json(json!({"error":"Expected application/json"})));
                    }
                    let v: Value = serde_json::from_str(&body).unwrap_or_default();
                    let pin = v.get("pin").and_then(Value::as_str).unwrap_or("");
                    let mut g = st.lock().unwrap();
                    if pin != g.pin {
                        return (StatusCode::FORBIDDEN, Json(json!({"error":"Invalid PIN","attemptsRemaining":4})));
                    }
                    g.pin = "9999".to_string();
                    let tok = "a".repeat(48);
                    g.valid_tokens.push(tok.clone());
                    (
                        StatusCode::OK,
                        Json(json!({
                            "token": tok,
                            "deviceId": "tv-living-room",
                            "deviceName": "Living Room TV"
                        })),
                    )
                }),
            )
            .route(
                "/v1/status",
                get(|headers: HeaderMap, AxumState(st): AxumState<Arc<Mutex<MockTvState>>>| async move {
                    let bearer = headers
                        .get("authorization")
                        .and_then(|v| v.to_str().ok())
                        .and_then(|s| s.strip_prefix("Bearer "));
                    let g = st.lock().unwrap();
                    if !bearer.is_some_and(|b| g.valid_tokens.iter().any(|t| t == b)) {
                        return (StatusCode::UNAUTHORIZED, Json(json!({"error":"Pairing required"})));
                    }
                    (StatusCode::OK, Json(serde_json::to_value(&g.status).unwrap()))
                }),
            )
            .route(
                "/v1/history",
                get(|headers: HeaderMap, AxumState(st): AxumState<Arc<Mutex<MockTvState>>>| async move {
                    let bearer = headers
                        .get("authorization")
                        .and_then(|v| v.to_str().ok())
                        .and_then(|s| s.strip_prefix("Bearer "));
                    let g = st.lock().unwrap();
                    if !bearer.is_some_and(|b| g.valid_tokens.iter().any(|t| t == b)) {
                        return (StatusCode::UNAUTHORIZED, Json(json!({"error":"Pairing required"})));
                    }
                    (StatusCode::OK, Json(json!({"items": g.history_items})))
                }),
            )
            .route(
                "/v1/play",
                post(|headers: HeaderMap, AxumState(st): AxumState<Arc<Mutex<MockTvState>>>, body: String| async move {
                    let bearer = headers
                        .get("authorization")
                        .and_then(|v| v.to_str().ok())
                        .and_then(|s| s.strip_prefix("Bearer "));
                    let mut g = st.lock().unwrap();
                    if !bearer.is_some_and(|b| g.valid_tokens.iter().any(|t| t == b)) {
                        return (StatusCode::UNAUTHORIZED, Json(json!({"error":"Pairing required"})));
                    }
                    if let Some(reason) = g.play_blocked.clone() {
                        return (StatusCode::CONFLICT, Json(json!({"error": reason})));
                    }
                    g.last_play = serde_json::from_str(&body).ok();
                    (StatusCode::OK, Json(json!({"ok": true})))
                }),
            )
            .route(
                "/v1/control",
                post(|headers: HeaderMap, AxumState(st): AxumState<Arc<Mutex<MockTvState>>>, body: String| async move {
                    let bearer = headers
                        .get("authorization")
                        .and_then(|v| v.to_str().ok())
                        .and_then(|s| s.strip_prefix("Bearer "));
                    let mut g = st.lock().unwrap();
                    if !bearer.is_some_and(|b| g.valid_tokens.iter().any(|t| t == b)) {
                        return (StatusCode::UNAUTHORIZED, Json(json!({"error":"Pairing required"})));
                    }
                    g.last_control = serde_json::from_str(&body).ok();
                    (StatusCode::OK, Json(json!({"ok": true})))
                }),
            )
            .route(
                "/v1/token",
                post(|headers: HeaderMap, AxumState(st): AxumState<Arc<Mutex<MockTvState>>>, body: String| async move {
                    let bearer = headers
                        .get("authorization")
                        .and_then(|v| v.to_str().ok())
                        .and_then(|s| s.strip_prefix("Bearer "));
                    let mut g = st.lock().unwrap();
                    if !bearer.is_some_and(|b| g.valid_tokens.iter().any(|t| t == b)) {
                        return (StatusCode::UNAUTHORIZED, Json(json!({"error":"Pairing required"})));
                    }
                    g.last_token_sync = serde_json::from_str(&body).ok();
                    if g.status.state == STATE_OTP_REQUIRED {
                        g.status.state = STATE_IDLE.to_string();
                    }
                    (StatusCode::OK, Json(json!({"ok": true})))
                }),
            )
            .with_state(state);

        let listener = TcpListener::bind(SocketAddr::from(([127, 0, 0, 1], 0)))
            .await
            .unwrap();
        let port = listener.local_addr().unwrap().port();
        tokio::spawn(async move {
            let _ = axum::serve(listener, app).await;
        });
        port
    }

    #[test]
    fn host_and_port_parsing_matches_android_core_cast() {
        assert_eq!(
            parse_host_and_port("192.168.1.42", 8787),
            Some(("192.168.1.42".into(), 8787))
        );
        assert_eq!(
            parse_host_and_port("192.168.1.42:9001", 8787),
            Some(("192.168.1.42".into(), 9001))
        );
        assert_eq!(
            parse_host_and_port("http://192.168.1.42:9001/", 8787),
            Some(("192.168.1.42".into(), 9001))
        );
        assert_eq!(
            parse_host_and_port("[2001:db8::1]:8787", 9999),
            Some(("2001:db8::1".into(), 8787))
        );
        assert_eq!(
            parse_host_and_port("fe80::1%wlan0", 8787),
            Some(("fe80::1".into(), 8787))
        );
        assert_eq!(parse_host_and_port("192.168.1.42:0", 8787), None);
        assert_eq!(parse_host_and_port("192.168.1.42:70000", 8787), None);
        assert_eq!(parse_host_and_port("192.168.1.42", 0), None);
        assert_eq!(
            build_url("fe80::1%wlan0", 8787, "/v1/info"),
            "http://[fe80::1]:8787/v1/info"
        );
        assert_eq!(format_host_for_url("http://192.168.1.42/"), "192.168.1.42");
    }

    #[test]
    fn pairing_uri_round_trips_http_and_deep_links() {
        let http = parse_pairing_uri(
            "http://192.168.1.42:8787/pair?pin=4829&n=Living%20Room%20TV&alt=10.0.0.15",
        )
        .unwrap();
        assert_eq!(http.hosts, vec!["192.168.1.42", "10.0.0.15"]);
        assert_eq!(http.port, 8787);
        assert_eq!(http.pin, "4829");
        assert_eq!(http.device_name, "Living Room TV");

        let deep = parse_pairing_uri(
            "mirror://pair?h=192.168.1.42&p=8787&pin=4829&id=tv-1&n=Den%20TV&alt=10.0.0.15",
        )
        .unwrap();
        assert_eq!(deep.hosts, vec!["192.168.1.42", "10.0.0.15"]);
        assert_eq!(deep.device_id, "tv-1");
        assert_eq!(deep.device_name, "Den TV");

        let intent = parse_pairing_uri(
            "intent://pair?h=192.168.1.42&p=8787&pin=4829&id=tv-2&n=Studio%20TV#Intent;scheme=mirror;package=com.personal.mirror;end",
        )
        .unwrap();
        assert_eq!(intent.hosts, vec!["192.168.1.42"]);
        assert_eq!(intent.port, 8787);
        assert_eq!(intent.pin, "4829");
        assert_eq!(intent.device_id, "tv-2");
        assert_eq!(intent.device_name, "Studio TV");

        assert!(parse_pairing_uri("https://example.com/other").is_none());
        assert!(parse_pairing_uri("mirror://other?h=192.168.1.2").is_none());
        assert!(parse_pairing_uri("not-a-uri").is_none());
    }

    #[test]
    fn lan_interface_filter_and_subnet_candidates() {
        let filtered = filter_and_sort_lan_interfaces(vec![
            LanInterfaceInfo {
                name: "tun0".into(),
                ip: Ipv4Addr::new(10, 8, 0, 2),
                broadcast: None,
            },
            LanInterfaceInfo {
                name: "docker0".into(),
                ip: Ipv4Addr::new(172, 17, 0, 1),
                broadcast: None,
            },
            LanInterfaceInfo {
                name: "vEthernet (WSL)".into(),
                ip: Ipv4Addr::new(172, 24, 16, 1),
                broadcast: None,
            },
            LanInterfaceInfo {
                name: "usb0".into(),
                ip: Ipv4Addr::new(192, 168, 42, 10),
                broadcast: None,
            },
            LanInterfaceInfo {
                name: "wlan0".into(),
                ip: Ipv4Addr::new(192, 168, 1, 42),
                broadcast: None,
            },
            LanInterfaceInfo {
                name: "eth0".into(),
                ip: Ipv4Addr::new(10, 0, 0, 15),
                broadcast: None,
            },
        ]);
        let ips: Vec<String> = filtered.into_iter().map(|i| i.ip.to_string()).collect();
        assert_eq!(ips, vec!["192.168.1.42", "10.0.0.15", "192.168.42.10"]);

        let candidates = candidate_hosts_for_local_ip(Ipv4Addr::new(192, 168, 1, 42));
        assert_eq!(candidates.len(), 253);
        assert!(!candidates.contains(&"192.168.1.42".to_string()));
        assert!(candidates.contains(&"192.168.1.1".to_string()));
        assert!(candidates.contains(&"192.168.1.254".to_string()));
    }

    #[test]
    fn udp_reply_parser_and_optimistic_controls() {
        let reply = br#"{"id":"tv-udp","name":"Bedroom TV","port":8787,"v":1}"#;
        let tv = parse_udp_discovery_reply(reply, "192.168.1.55").unwrap();
        assert_eq!(tv.device_id, "tv-udp");
        assert_eq!(tv.name, "Bedroom TV");
        assert_eq!(tv.host, "192.168.1.55");
        assert_eq!(tv.port, 8787);

        let mut st = CastPlaybackStatus {
            state: STATE_PLAYING.into(),
            position_ms: 30_000,
            duration_ms: 100_000,
            subtitle_tracks: vec![CastTrackItem {
                id: "sub_en".into(),
                label: "English".into(),
                lang: "en".into(),
                selected: false,
            }],
            ..Default::default()
        };
        apply_optimistic_control(
            &mut st,
            &CastControlRequest {
                action: CastControlAction::Toggle,
                position_ms: 0,
                delta_ms: 0,
                value: String::new(),
            },
        );
        assert_eq!(st.state, STATE_PAUSED);

        apply_optimistic_control(
            &mut st,
            &CastControlRequest {
                action: CastControlAction::SeekDelta,
                position_ms: 0,
                delta_ms: 10_000,
                value: String::new(),
            },
        );
        assert_eq!(st.position_ms, 40_000);

        apply_optimistic_control(
            &mut st,
            &CastControlRequest {
                action: CastControlAction::SetSubtitle,
                position_ms: 0,
                delta_ms: 0,
                value: "sub_en".into(),
            },
        );
        assert_eq!(st.active_subtitle_id, "sub_en");
        assert!(st.subtitle_tracks[0].selected);

        apply_optimistic_control(
            &mut st,
            &CastControlRequest {
                action: CastControlAction::SetQuality,
                position_ms: 0,
                delta_ms: 0,
                value: "720".into(),
            },
        );
        assert_eq!(st.max_height, 720);
    }

    fn tv_playing(session_id: &str, title_id: &str, position_ms: i64) -> CastPlaybackStatus {
        CastPlaybackStatus {
            state: STATE_PLAYING.into(),
            ott: "nf".into(),
            title_id: title_id.into(),
            content_id: title_id.into(),
            title: title_id.into(),
            position_ms,
            duration_ms: 3_600_000,
            playback_session_id: session_id.into(),
            ..Default::default()
        }
    }

    #[tokio::test]
    async fn cast_progress_belongs_only_to_the_viewer_who_started_it() {
        let mock = Arc::new(Mutex::new(MockTvState {
            pin: "4829".into(),
            status: tv_playing("", "tv-remote-title", 60_000),
            history_items: vec![json!({
                "ott": "nf", "titleId": "99999", "title": "Dune", "lastContentId": "99999",
                "positionMs": 60000, "durationMs": 180000, "updatedAt": 1700000500000i64
            })],
            ..Default::default()
        }));
        let port = spawn_mock_tv(Arc::clone(&mock)).await;
        let db = Arc::new(AppDb::open_in_memory().unwrap());
        let main = db.profile_id().unwrap();
        let mgr = DesktopCastManager::new_headless(Arc::clone(&db));
        mgr.pair_tv("127.0.0.1", port, "4829").await.unwrap();
        mgr.refresh_status().await;
        tokio::time::sleep(std::time::Duration::from_millis(100)).await;
        // Neither bulk history nor playback this device did not start is imported.
        assert!(db.history(10, 0).unwrap().is_empty());

        mgr.cast_play(CastPlayRequest {
            ott: "nf".into(),
            title_id: "mine".into(),
            title: "mine".into(),
            is_series: false,
            poster: "p.jpg".into(),
            backdrop: "b.jpg".into(),
            content_id: "mine".into(),
            season_id: String::new(),
            season_num: 0,
            episode_num: 0,
            episode_title: String::new(),
            still_url: String::new(),
            position_ms: 0,
            audio_lang: String::new(),
            subtitle_lang: String::new(),
        })
        .await
        .unwrap();
        let play = mock.lock().unwrap().last_play.clone().unwrap();
        let session = play["sessionId"].as_str().unwrap().to_string();
        assert!(!session.is_empty());
        for private in [main.as_str(), "profileId", "profileName", "Main"] {
            assert!(!play.to_string().contains(private));
        }

        let guest = db
            .create_profile(&crate::db::NewProfile { name: "Guest".into(), ..Default::default() })
            .unwrap()
            .profile
            .id;
        db.unlock_profile(&guest, None).unwrap();
        mock.lock().unwrap().status = tv_playing(&session, "mine", 600_000);
        mgr.refresh_status().await;
        assert!(db.history(10, 0).unwrap().is_empty());
        let shown = mgr.snapshot().status;
        assert_eq!(shown.state, STATE_PLAYING);
        assert!(shown.title.is_empty() && shown.title_id.is_empty() && shown.poster.is_empty());

        // A legacy TV echoes nothing and another sender's id is unknown: both are ignored.
        for foreign in ["", "someone-else"] {
            mock.lock().unwrap().status = tv_playing(foreign, "mine", 1_200_000);
            mgr.refresh_status().await;
            let shown = mgr.snapshot().status;
            assert!(shown.title.is_empty() && shown.title_id.is_empty() && shown.poster.is_empty());
        }
        assert!(db.history(10, 0).unwrap().is_empty());

        db.unlock_profile(&main, None).unwrap();
        assert_eq!(db.get_progress("nf", "mine").unwrap().unwrap().position_ms, 600_000);
        assert_eq!(db.history(10, 0).unwrap().len(), 1);
    }

    #[tokio::test]
    async fn full_desktop_to_tv_lifecycle_and_edge_cases() {
        let mock = Arc::new(Mutex::new(MockTvState {
            pin: "4829".into(),
            status: CastPlaybackStatus {
                state: STATE_PLAYING.into(),
                ott: "nf".into(),
                title_id: "81234".into(),
                content_id: "81234".into(),
                title: "Inception".into(),
                position_ms: 42_000,
                duration_ms: 120_000,
                max_height: 1080,
                ..Default::default()
            },
            history_items: vec![
                json!({
                    "ott": "nf",
                    "titleId": "99999",
                    "title": "Dune",
                    "isSeries": false,
                    "poster": "https://img/dune.jpg",
                    "backdrop": "https://img/dune-bg.jpg",
                    "lastContentId": "99999",
                    "lastSeasonId": "",
                    "lastSeasonNum": 0,
                    "lastEpisodeNum": 0,
                    "lastEpisodeTitle": "",
                    "positionMs": 60000,
                    "durationMs": 180000,
                    "updatedAt": 1700000500000i64
                }),
                json!({
                    "ott": "pv",
                    "titleId": "series-1",
                    "title": "The Expanse",
                    "isSeries": true,
                    "poster": "https://img/exp.jpg",
                    "backdrop": "https://img/exp-bg.jpg",
                    "lastContentId": "ep-1",
                    "lastSeasonId": "s1",
                    "lastSeasonNum": 1,
                    "lastEpisodeNum": 1,
                    "lastEpisodeTitle": "Dulcinea",
                    "positionMs": 2650000,
                    "durationMs": 2700000,
                    "updatedAt": 1700000600000i64,
                    "nextContentId": "ep-2",
                    "nextSeasonId": "s1",
                    "nextSeasonNum": 1,
                    "nextEpisodeNum": 2,
                    "nextEpisodeTitle": "The Big Empty",
                    "nextStillUrl": "https://img/ep2.jpg",
                    "seriesFinished": false
                }),
            ],
            ..Default::default()
        }));
        let port = spawn_mock_tv(Arc::clone(&mock)).await;

        let db = Arc::new(AppDb::open_in_memory().unwrap());
        db.set_token("desktop::tok::1700000000::ni").unwrap();
        let mgr = DesktopCastManager::new_headless(Arc::clone(&db));

        // 1. Wrong PIN fails with remaining attempts info
        let bad = mgr.pair_tv("127.0.0.1", port, "0000").await;
        assert!(bad.is_err());
        assert!(bad.unwrap_err().contains("4 left"));

        // 2. Correct PIN pairs, persists device, auto-syncs desktop token & API config, and refreshes status
        let saved = mgr.pair_tv("127.0.0.1", port, "4829").await.unwrap();
        assert_eq!(saved.device_id, "tv-living-room");
        assert_eq!(saved.name, "Living Room TV");

        // Wait briefly for background post-pair token sync & history sync
        tokio::time::sleep(std::time::Duration::from_millis(200)).await;
        {
            let g = mock.lock().unwrap();
            let synced = g
                .last_token_sync
                .as_ref()
                .expect("token should auto-sync on pair");
            assert_eq!(
                synced.get("userToken").and_then(Value::as_str),
                Some("desktop::tok::1700000000::ni")
            );
            assert!(synced.get("apiConfig").is_some());
        }

        assert!(
            db.history(10, 0).unwrap().is_empty(),
            "bulk TV history needs linked profiles"
        );

        // 3. Cast play sends userToken, apiConfig, and track defaults
        mgr.cast_play(CastPlayRequest {
            ott: "pv".into(),
            title_id: "t1".into(),
            title: "Fallout".into(),
            is_series: true,
            poster: "p.jpg".into(),
            backdrop: "b.jpg".into(),
            content_id: "ep1".into(),
            season_id: "s1".into(),
            season_num: 1,
            episode_num: 1,
            episode_title: "The End".into(),
            still_url: "st.jpg".into(),
            position_ms: 15_000,
            audio_lang: String::new(),
            subtitle_lang: String::new(),
        })
        .await
        .unwrap();

        {
            let g = mock.lock().unwrap();
            let play = g.last_play.as_ref().expect("play command received");
            assert_eq!(play.get("contentId").and_then(Value::as_str), Some("ep1"));
            assert_eq!(play.get("positionMs").and_then(Value::as_i64), Some(15_000));
            assert_eq!(play.get("audioLang").and_then(Value::as_str), Some("en"));
        }

        // 4. Control command (seek to 0) round-trips properly
        mgr.send_control(CastControlRequest {
            action: CastControlAction::Seek,
            position_ms: 0,
            delta_ms: 0,
            value: String::new(),
        })
        .await
        .unwrap();
        {
            let g = mock.lock().unwrap();
            let ctrl = g.last_control.as_ref().expect("control command received");
            assert_eq!(ctrl.get("action").and_then(Value::as_str), Some("seek"));
            assert_eq!(ctrl.get("positionMs").and_then(Value::as_i64), Some(0));
        }

        // 5. Revoking token on TV causes 401 -> automatic forget & disconnect
        mock.lock().unwrap().valid_tokens.clear();
        mgr.refresh_status().await;
        let snap = mgr.snapshot();
        assert!(snap.active_tv.is_none());
        assert!(snap.saved_tvs.is_empty());

        // 6. Verify UDP probe reply parsing over loopback socket
        let responder = UdpSocket::bind("127.0.0.1:0").await.unwrap();
        let udp_port = responder.local_addr().unwrap().port();
        tokio::spawn(async move {
            let mut buf = [0u8; 256];
            if let Ok((len, src)) = responder.recv_from(&mut buf).await {
                if std::str::from_utf8(&buf[..len]).unwrap_or("").trim() == DISCOVERY_MAGIC {
                    let reply =
                        json!({"id":"tv-udp-1","name":"Den TV","port":8787,"v":1}).to_string();
                    let _ = responder.send_to(reply.as_bytes(), src).await;
                }
            }
        });
        let probe = UdpSocket::bind("127.0.0.1:0").await.unwrap();
        probe
            .send_to(
                DISCOVERY_MAGIC.as_bytes(),
                SocketAddr::from(([127, 0, 0, 1], udp_port)),
            )
            .await
            .unwrap();
        let mut rbuf = [0u8; 512];
        let (n, src) = tokio::time::timeout(
            std::time::Duration::from_secs(2),
            probe.recv_from(&mut rbuf),
        )
        .await
        .unwrap()
        .unwrap();
        let parsed = parse_udp_discovery_reply(&rbuf[..n], &src.ip().to_string()).unwrap();
        assert_eq!(parsed.device_id, "tv-udp-1");
        assert_eq!(parsed.name, "Den TV");
    }

    #[tokio::test]
    async fn rejects_non_mirror_http_200_and_empty_pair_token() {
        let bogus = Router::new()
            .route(
                "/v1/info",
                get(|| async { (StatusCode::OK, "<html>Router</html>") }),
            )
            .route(
                "/v1/pair",
                post(|| async { (StatusCode::OK, Json(json!({"token": ""}))) }),
            );
        let listener = TcpListener::bind(SocketAddr::from(([127, 0, 0, 1], 0)))
            .await
            .unwrap();
        let port = listener.local_addr().unwrap().port();
        tokio::spawn(async move {
            let _ = axum::serve(listener, bogus).await;
        });

        let client = crate::cast::client::TvCastClient::new();
        assert!(client.fetch_info("127.0.0.1", port, None).await.is_err());
        assert!(client
            .pair("127.0.0.1", port, "1234", "Test")
            .await
            .is_err());
    }
}
