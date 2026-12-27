//! Local A/B benchmark: anime HLS download throughput against connection caps, with and without
//! a simulated player sharing the same link. Ignored by default.
//!
//! cargo test -p mirror-core --lib downloader::tests_transfer::bench -- --ignored --nocapture
//!
//! `MIRROR_BENCH_REPS` sets the number of paired repetitions (default 5).

use std::sync::atomic::AtomicBool;
use std::time::Instant;

use axum::body::{Body, Bytes};
use futures_util::stream;
use tokio::time::Instant as TokioInstant;

use super::*;

const SEGMENTS: usize = 128;
const SEGMENT_BYTES: usize = 256 * 1024;
const CHUNK: usize = 16 * 1024;
const TTFB: Duration = Duration::from_millis(40);
const CONNECTION_RATE: f64 = 2.0 * 1024.0 * 1024.0;
const LINK_RATE: f64 = 12.0 * 1024.0 * 1024.0;
/// Media time in one player segment: with `SEGMENT_BYTES` this is a 1 MiB/s stream.
const PLAYER_SEGMENT_SEC: f64 = 0.25;
const PLAYER_MAX_BUFFER_SEC: f64 = 0.5;
/// Host and process-wide budget in `limits.rs`.
const BUDGET: usize = 24;
/// (label, cap). The second 12 is an A/A control for run-to-run noise.
const ARMS: [(&str, usize); 5] = [("c2", 2), ("c4", 4), ("c8", 8), ("c12", 12), ("c12-aa", 12)];
const BASELINE: usize = 3;

#[derive(Default)]
struct Wire {
    link_free: Option<TokioInstant>,
    in_flight: usize,
    peak: usize,
    first: Option<Instant>,
    last: Option<Instant>,
}

struct Active(Arc<Mutex<Wire>>);

impl Drop for Active {
    fn drop(&mut self) {
        let mut w = self.0.lock().unwrap();
        w.in_flight -= 1;
        w.last = Some(Instant::now());
    }
}

fn segment(i: usize) -> Vec<u8> {
    (0..SEGMENT_BYTES)
        .map(|b| ((b * 31 + i * 7 + (b >> 8)) % 251) as u8)
        .collect()
}

/// A body paced by its own connection rate and by the link every response shares.
fn paced(wire: Arc<Mutex<Wire>>, data: Bytes, active: Option<Active>) -> Response {
    let len = data.len();
    let start = TokioInstant::now() + TTFB;
    let body = stream::unfold(
        (wire, data, start, active),
        |(wire, mut data, ready, active)| async move {
            if data.is_empty() {
                return None;
            }
            let chunk = data.split_to(CHUNK.min(data.len()));
            let ready = ready + Duration::from_secs_f64(chunk.len() as f64 / CONNECTION_RATE);
            tokio::time::sleep_until(ready).await;
            let sent = {
                let mut w = wire.lock().unwrap();
                let now = TokioInstant::now();
                let slot = w.link_free.map_or(now, |t| t.max(now));
                let sent = slot + Duration::from_secs_f64(chunk.len() as f64 / LINK_RATE);
                w.link_free = Some(sent);
                sent
            };
            tokio::time::sleep_until(sent).await;
            Some((Ok::<_, std::io::Error>(chunk), (wire, data, ready, active)))
        },
    );
    (
        [("content-length", len.to_string())],
        Body::from_stream(body),
    )
        .into_response()
}

#[derive(Default)]
struct Playback {
    fetch_ms: Vec<f64>,
    stall_ms: f64,
}

async fn play(
    url: String,
    stop: Arc<AtomicBool>,
    ready: tokio::sync::oneshot::Sender<()>,
) -> Playback {
    let client = reqwest::Client::new();
    let fetch = || async {
        let at = Instant::now();
        let body = client
            .get(&url)
            .send()
            .await
            .unwrap()
            .bytes()
            .await
            .unwrap();
        assert_eq!(body.len(), SEGMENT_BYTES);
        at.elapsed().as_secs_f64()
    };
    fetch().await;
    ready.send(()).unwrap();
    let mut buffer = PLAYER_SEGMENT_SEC;
    let mut out = Playback::default();
    while !stop.load(Ordering::Relaxed) {
        let dt = fetch().await;
        // A request that outlived the download was only partly contended.
        if stop.load(Ordering::Relaxed) {
            break;
        }
        out.fetch_ms.push(dt * 1000.0);
        out.stall_ms += (dt - buffer).max(0.0) * 1000.0;
        buffer = (buffer - dt).max(0.0) + PLAYER_SEGMENT_SEC;
        if buffer > PLAYER_MAX_BUFFER_SEC {
            tokio::time::sleep(Duration::from_secs_f64(buffer - PLAYER_MAX_BUFFER_SEC)).await;
            buffer = PLAYER_MAX_BUFFER_SEC;
        }
    }
    out
}

struct Sample {
    total_s: f64,
    mib_s: f64,
    peak: usize,
    bytes: usize,
    playback: Option<Playback>,
}

async fn run(cap: usize, contended: bool, fixtures: &Arc<Vec<Bytes>>) -> Sample {
    let wire: Arc<Mutex<Wire>> = Default::default();
    let (w, f) = (Arc::clone(&wire), Arc::clone(fixtures));
    let server = Server::start(move |p, _, _| match p {
        "v.m3u8" => {
            let list: String = (0..SEGMENTS)
                .map(|i| format!("#EXTINF:4,\ns{i}.ts\n"))
                .collect();
            format!("#EXTM3U\n{list}#EXT-X-ENDLIST\n").into_response()
        }
        "player.ts" => paced(Arc::clone(&w), f[0].clone(), None),
        p => {
            let Some(i) = p
                .strip_prefix('s')
                .and_then(|p| p.strip_suffix(".ts")?.parse::<usize>().ok())
            else {
                return status(404);
            };
            {
                let mut s = w.lock().unwrap();
                s.in_flight += 1;
                s.peak = s.peak.max(s.in_flight);
                s.first.get_or_insert_with(Instant::now);
            }
            paced(Arc::clone(&w), f[i].clone(), Some(Active(Arc::clone(&w))))
        }
    })
    .await;
    let rig = Rig::new(vec![("bench", hls(&server, "v.m3u8"))]).await;

    // Production limits are constants; holding part of the shared budget lowers what's left.
    let mut held = Vec::new();
    if cap < 12 {
        for _ in 0..BUDGET - cap {
            held.push(rig.mgr.connections.acquire("127.0.0.1").await);
        }
    }

    let stop = Arc::new(AtomicBool::new(false));
    let player = if contended {
        let (tx, rx) = tokio::sync::oneshot::channel();
        let task = tokio::spawn(play(
            format!("{}/player.ts", server.base),
            Arc::clone(&stop),
            tx,
        ));
        rx.await.unwrap();
        Some(task)
    } else {
        None
    };

    let at = Instant::now();
    let id = rig.enqueue("best", &[]).await;
    let rec = loop {
        let rec = rig.db.get_download(&id).unwrap().unwrap();
        if !matches!(rec.status.as_str(), "queued" | "downloading") {
            break rec;
        }
        assert!(at.elapsed() < Duration::from_secs(120), "download stuck");
        tokio::time::sleep(Duration::from_millis(5)).await;
    };
    let total_s = at.elapsed().as_secs_f64();
    stop.store(true, Ordering::Relaxed);
    let playback = match player {
        Some(task) => Some(task.await.unwrap()),
        None => None,
    };
    drop(held);

    assert_eq!(rec.status, "completed", "{}", rec.error);
    let dir = Path::new(&rec.file_path).parent().unwrap();
    let mut bytes = 0;
    for (i, want) in fixtures.iter().enumerate() {
        let got = std::fs::read(dir.join(format!("v_{i:05}.ts"))).unwrap();
        assert!(got[..] == want[..], "segment {i} differs");
        assert_eq!(
            server.hits(&format!("s{i}.ts")),
            1,
            "segment {i} was retried"
        );
        bytes += got.len();
    }
    let w = wire.lock().unwrap();
    assert!(w.peak <= cap, "cap {cap} exceeded: {}", w.peak);
    let window = w
        .last
        .unwrap()
        .duration_since(w.first.unwrap())
        .as_secs_f64();
    Sample {
        total_s,
        mib_s: bytes as f64 / (1024.0 * 1024.0) / window,
        peak: w.peak,
        bytes,
        playback,
    }
}

fn median(values: &[f64]) -> f64 {
    let mut v = values.to_vec();
    v.sort_by(f64::total_cmp);
    match v.len() {
        0 => f64::NAN,
        n => (v[(n - 1) / 2] + v[n / 2]) / 2.0,
    }
}

fn late_share(p: &Playback) -> f64 {
    let late = p
        .fetch_ms
        .iter()
        .filter(|ms| **ms > PLAYER_SEGMENT_SEC * 1000.0)
        .count();
    100.0 * late as f64 / p.fetch_ms.len().max(1) as f64
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
#[ignore = "benchmark"]
async fn throughput_by_connection_cap() {
    let reps: usize = std::env::var("MIRROR_BENCH_REPS")
        .ok()
        .and_then(|v| v.parse().ok())
        .unwrap_or(5);
    let fixtures = Arc::new(
        (0..SEGMENTS)
            .map(|i| Bytes::from(segment(i)))
            .collect::<Vec<_>>(),
    );
    run(12, false, &fixtures).await;

    let mut results: [[Vec<Sample>; 5]; 2] = Default::default();
    println!(
        "raw,rep,order,playback,arm,cap,peak,bytes,total_s,mib_s,player_n,p50_ms,max_ms,late_pct,stall_ms"
    );
    for rep in 0..reps {
        // Rotate, then reverse every other repetition, so drift doesn't favour one arm.
        let mut order: Vec<usize> = (0..ARMS.len()).collect();
        order.rotate_left(rep % ARMS.len());
        if rep % 2 == 1 {
            order.reverse();
        }
        for (pos, &arm) in order.iter().enumerate() {
            let mut modes = [false, true];
            if (rep + pos) % 2 == 1 {
                modes.reverse();
            }
            for contended in modes {
                let (label, cap) = ARMS[arm];
                let s = run(cap, contended, &fixtures).await;
                let player = s.playback.as_ref().map_or(",,,,".to_string(), |p| {
                    format!(
                        "{},{:.0},{:.0},{:.0},{:.0}",
                        p.fetch_ms.len(),
                        median(&p.fetch_ms),
                        p.fetch_ms.iter().copied().fold(0.0, f64::max),
                        late_share(p),
                        p.stall_ms
                    )
                });
                println!(
                    "raw,{rep},{pos},{},{label},{cap},{},{},{:.3},{:.3},{player}",
                    u8::from(contended),
                    s.peak,
                    s.bytes,
                    s.total_s,
                    s.mib_s
                );
                results[usize::from(contended)][arm].push(s);
            }
        }
    }

    println!("\nsummary,playback,arm,median_total_s,median_mib_s,paired_speed_vs_c12_median,min,max,median_p50_ms,median_late_pct,median_stall_ms");
    for (contended, arms) in results.iter().enumerate() {
        for (arm, samples) in arms.iter().enumerate() {
            let of =
                |f: &dyn Fn(&Sample) -> f64| median(&samples.iter().map(f).collect::<Vec<_>>());
            let ratios: Vec<f64> = samples
                .iter()
                .zip(&arms[BASELINE])
                .map(|(s, base)| base.total_s / s.total_s)
                .collect();
            let player =
                |f: &dyn Fn(&Playback) -> f64| of(&|s| s.playback.as_ref().map_or(f64::NAN, f));
            println!(
                "summary,{contended},{},{:.3},{:.3},{:.3},{:.3},{:.3},{:.0},{:.0},{:.0}",
                ARMS[arm].0,
                of(&|s| s.total_s),
                of(&|s| s.mib_s),
                median(&ratios),
                ratios.iter().copied().fold(f64::INFINITY, f64::min),
                ratios.iter().copied().fold(0.0, f64::max),
                player(&|p| median(&p.fetch_ms)),
                player(&late_share),
                player(&|p| p.stall_ms),
            );
        }
    }
}
