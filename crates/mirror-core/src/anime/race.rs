use super::media_cache::{Hit, MediaCache};
use super::types::{AnimeStream, MIME_HLS};
use reqwest::Client;
use std::{
    collections::HashMap,
    sync::Mutex,
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
};

#[derive(Default)]
pub struct RaceState {
    pub(crate) media: std::sync::Arc<MediaCache>,
    costs: Mutex<HashMap<String, u64>>,
    cache: Mutex<HashMap<String, (Instant, AnimeStream)>>,
}

impl RaceState {
    pub(crate) fn with_cache(media: std::sync::Arc<MediaCache>) -> Self {
        Self {
            media,
            ..Self::default()
        }
    }

    pub fn cost(&self, name: &str) -> u64 {
        self.costs
            .lock()
            .unwrap()
            .get(name)
            .copied()
            .unwrap_or(1000)
    }

    pub fn record(&self, name: &str, elapsed: Duration, ok: bool) {
        let mut scores = self.costs.lock().unwrap();
        let value = scores.entry(name.to_owned()).or_insert(1000);
        let sample = if ok {
            (elapsed.as_millis() as u64).clamp(1, 5000)
        } else {
            8000
        };
        *value = (*value + sample) / 2;
    }

    pub fn cached(&self, key: &str) -> Option<AnimeStream> {
        self.cache
            .lock()
            .unwrap()
            .get(key)
            .filter(|(expires, _)| *expires > Instant::now())
            .map(|(_, s)| s.clone())
    }

    pub fn save(&self, key: String, stream: AnimeStream) {
        let Ok(url) = url::Url::parse(&stream.url) else {
            return;
        };
        let now = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default()
            .as_secs();
        let ttl = url
            .query_pairs()
            .filter(|(k, _)| matches!(k.as_ref(), "expires" | "expire" | "exp"))
            .filter_map(|(_, v)| v.parse::<u64>().ok())
            .map(|x| if x >= 10_000_000_000 { x / 1000 } else { x })
            .min()
            .map(|exp| exp.saturating_sub(now + 15))
            .unwrap_or(120)
            .min(120);
        if ttl == 0 {
            return;
        }
        let mut cache = self.cache.lock().unwrap();
        if cache.len() >= 32 {
            cache.clear();
        }
        cache.insert(key, (Instant::now() + Duration::from_secs(ttl), stream));
    }
}

/// Quality tiers offered by a master playlist. Widescreen encodes count by width, so
/// 1920x816 is 1080p.
pub fn manifest_heights(text: &str) -> Vec<u32> {
    text.lines()
        .filter(|l| l.starts_with("#EXT-X-STREAM-INF:"))
        .filter_map(|l| {
            let (w, h) = l
                .split_once("RESOLUTION=")?
                .1
                .split(',')
                .next()?
                .split_once('x')?;
            Some(crate::tracks::effective_quality_height(
                w.trim().parse().ok()?,
                h.trim().parse().ok()?,
            ))
        })
        .collect()
}

fn manifest_height(text: &str) -> u32 {
    manifest_heights(text).into_iter().max().unwrap_or(0)
}

/// Height named in the URL (`…1080p…`) or stated by the source.
pub fn height_hint(stream: &AnimeStream) -> u32 {
    if stream.height > 0 {
        return stream.height;
    }
    [2160, 1440, 1080, 720, 480, 360]
        .into_iter()
        .find(|h| stream.url.contains(&format!("{h}p")))
        .unwrap_or(0)
}

pub(crate) async fn probe(
    http: &Client,
    stream: &AnimeStream,
    cache: &MediaCache,
    timeout: Duration,
) -> Option<bytes::Bytes> {
    if let Some(hit) = cache.get(&stream.url, &stream.referer, &stream.headers, true) {
        return Some(hit.body);
    }
    let mut resp = crate::proxy::apply_session_headers(
        http.get(&stream.url).timeout(timeout),
        &stream.referer,
        &stream.headers,
    )
    .send()
    .await
    .ok()?
    .error_for_status()
    .ok()?;
    let expires = MediaCache::expiry(&resp, &stream.url, true);
    let body = bytes::Bytes::from(super::http::read_bounded_body(&mut resp).await.ok()?);
    if let Some(expiry) = expires {
        cache.put(
            &stream.url,
            &stream.referer,
            &stream.headers,
            expiry,
            Hit {
                body: body.clone(),
                final_url: resp.url().to_string(),
                content_type: "application/vnd.apple.mpegurl",
            },
            true,
        );
    }
    Some(body)
}

pub(crate) async fn height_with_cache(
    http: &Client,
    stream: &AnimeStream,
    cache: &MediaCache,
) -> u32 {
    let hint = height_hint(stream);
    if stream.mime_type != MIME_HLS && !stream.url.contains(".m3u8") {
        return hint;
    }
    match probe(http, stream, cache, Duration::from_millis(450)).await {
        Some(bytes) => match manifest_height(&String::from_utf8_lossy(&bytes)) {
            0 => hint,
            h => h,
        },
        None => hint,
    }
}

pub async fn height(http: &Client, stream: &AnimeStream) -> u32 {
    height_with_cache(http, stream, &MediaCache::default()).await
}

#[test]
fn reads_only_video_variants() {
    assert_eq!(manifest_height("#EXT-X-STREAM-INF:BANDWIDTH=42,RESOLUTION=854x480\na\n#EXT-X-STREAM-INF:RESOLUTION=1920x1080,CODECS=x\nb"),1080);
    assert_eq!(manifest_height("#EXTINF:10\n480p.ts"), 0);
}

#[test]
fn widescreen_variants_count_as_their_tier() {
    let m = "#EXT-X-STREAM-INF:RESOLUTION=1920x816\na\n#EXT-X-STREAM-INF:RESOLUTION=1280x544\nb";
    assert_eq!(manifest_heights(m), vec![1080, 720]);
}
