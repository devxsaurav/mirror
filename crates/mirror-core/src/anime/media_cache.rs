//! Short-lived, process-local anime media. Never persist signed URLs or request headers.
use bytes::Bytes;
use reqwest::header::{CACHE_CONTROL, SET_COOKIE, VARY};
use std::collections::{HashMap, VecDeque};
use std::sync::Mutex;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use url::Url;

const MAX_BYTES: usize = 32 * 1024 * 1024;
pub(crate) const MAX_SEGMENT: usize = 8 * 1024 * 1024;
type Headers = HashMap<String, String>;

#[derive(Clone)]
pub(crate) struct Hit {
    pub body: Bytes,
    pub final_url: String,
    pub content_type: &'static str,
}

struct Entry {
    url: String,
    referer: String,
    headers: Headers,
    expires: Instant,
    playlist: bool,
    hit: Hit,
}

#[derive(Default)]
pub(crate) struct MediaCache {
    entries: Mutex<VecDeque<Entry>>,
    last_play: Mutex<Option<Instant>>,
    rates: Mutex<HashMap<String, (Instant, f64, u32)>>,
}

fn lifetime(raw: &str, max: u64) -> Option<Duration> {
    let url = Url::parse(raw).ok()?;
    let now = SystemTime::now().duration_since(UNIX_EPOCH).ok()?.as_secs();
    let mut ttl = max;
    for (key, value) in url.query_pairs() {
        if matches!(key.as_ref(), "exp" | "expires" | "expire") {
            let mut end = value.parse::<u64>().ok()?;
            if end >= 10_000_000_000 {
                end /= 1000;
            }
            ttl = ttl.min(end.saturating_sub(now + 15));
        }
    }
    (ttl > 0).then(|| Duration::from_secs(ttl))
}

impl MediaCache {
    pub fn invalidate_playlists(&self) {
        self.entries.lock().unwrap().retain(|e| !e.playlist);
    }

    pub fn playing(&self) {
        *self.last_play.lock().unwrap() = Some(Instant::now());
    }

    pub fn playback_active(&self) -> bool {
        self.last_play
            .lock()
            .unwrap()
            .is_some_and(|at| at.elapsed() < Duration::from_secs(12))
    }

    pub fn get(&self, url: &str, referer: &str, headers: &Headers, playlist: bool) -> Option<Hit> {
        let mut entries = self.entries.lock().unwrap();
        let now = Instant::now();
        entries.retain(|e| e.expires > now);
        entries
            .iter()
            .rev()
            .find(|e| {
                e.playlist == playlist
                    && e.url == url
                    && e.referer == referer
                    && &e.headers == headers
            })
            .map(|e| e.hit.clone())
    }

    pub fn expiry(response: &reqwest::Response, url: &str, playlist: bool) -> Option<Instant> {
        let h = response.headers();
        if response.status() != reqwest::StatusCode::OK
            || h.contains_key(SET_COOKIE)
            || h.contains_key(VARY)
            || h.contains_key("content-range")
        {
            return None;
        }
        let mut max = if playlist { 75 } else { 120 };
        for value in h.get_all(CACHE_CONTROL) {
            for token in value.to_str().ok()?.to_ascii_lowercase().split(',') {
                let token = token.trim();
                if matches!(
                    token.split('=').next()?,
                    "no-store" | "no-cache" | "private"
                ) {
                    return None;
                }
                if let Some(age) = token.strip_prefix("max-age=") {
                    max = max.min(age.trim_matches('"').parse::<u64>().ok()?);
                }
            }
        }
        let age = h
            .get("age")
            .map_or(Some(0), |s| s.to_str().ok()?.parse::<u64>().ok())?;
        max = max.saturating_sub(age);
        Some(Instant::now() + lifetime(url, max)?.min(lifetime(response.url().as_str(), max)?))
    }

    pub fn put(
        &self,
        url: &str,
        referer: &str,
        headers: &Headers,
        expires: Instant,
        hit: Hit,
        playlist: bool,
    ) {
        if expires <= Instant::now()
            || hit.body.is_empty()
            || hit.body.len() > MAX_SEGMENT
            || headers.keys().any(|k| k.eq_ignore_ascii_case("range"))
        {
            return;
        }
        if playlist {
            if hit.body.len() > 512 * 1024 {
                return;
            }
            let Ok(text) = std::str::from_utf8(&hit.body) else {
                return;
            };
            if !text.trim_start().starts_with("#EXTM3U")
                || !(text.contains("#EXT-X-STREAM-INF:") || text.contains("#EXT-X-ENDLIST"))
            {
                return;
            }
        }
        let mut entries = self.entries.lock().unwrap();
        let now = Instant::now();
        entries.retain(|e| {
            e.expires > now
                && !(e.playlist == playlist
                    && e.url == url
                    && e.referer == referer
                    && &e.headers == headers)
        });
        let mut size = entries.iter().map(|e| e.hit.body.len()).sum::<usize>() + hit.body.len();
        while entries.len() >= 96 || size > MAX_BYTES {
            size -= entries.pop_front().unwrap().hit.body.len();
        }
        entries.push_back(Entry {
            url: url.into(),
            referer: referer.into(),
            headers: headers.clone(),
            expires,
            playlist,
            hit,
        });
    }

    // Use observations only to break otherwise equivalent offers, never to initiate probes.
    pub fn observe(&self, url: &str, bytes: u64, elapsed: Duration) {
        if bytes < 128 * 1024 || elapsed < Duration::from_millis(20) {
            return;
        }
        let Ok(url) = Url::parse(url) else { return };
        let mut rates = self.rates.lock().unwrap();
        rates.retain(|_, (at, ..)| at.elapsed() < Duration::from_secs(300));
        if rates.len() >= 128 {
            rates.clear();
        }
        let sample = bytes as f64 / elapsed.as_secs_f64();
        let value =
            rates
                .entry(url.origin().ascii_serialization())
                .or_insert((Instant::now(), sample, 0));
        *value = (
            Instant::now(),
            value.1 * 0.75 + sample * 0.25,
            value.2.saturating_add(1),
        );
    }

    pub fn rate(&self, url: &str) -> Option<f64> {
        let origin = Url::parse(url).ok()?.origin().ascii_serialization();
        let (time, rate, count) = *self.rates.lock().unwrap().get(&origin)?;
        (count >= 3 && time.elapsed() < Duration::from_secs(300)).then_some(rate)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn exact_identity_only_and_no_live_playlists() {
        let cache = MediaCache::default();
        let url = "https://a.test/x?sig=1";
        let h = HashMap::from([("Cookie".to_string(), "id=1".to_string())]);
        let hit = Hit {
            body: Bytes::from_static(b"#EXTM3U\n#EXTINF:4,\ns.ts"),
            final_url: url.into(),
            content_type: "video/mp2t",
        };
        let expiry = Instant::now() + Duration::from_secs(1);
        cache.put(url, "ref", &h, expiry, hit.clone(), true);
        assert!(cache.get(url, "ref", &h, true).is_none());
        cache.put(url, "ref", &h, expiry, hit, false);
        assert!(cache.get(url, "ref", &h, false).is_some());
        assert!(cache.get(url, "", &h, false).is_none());
        assert!(cache.get(url, "ref", &HashMap::new(), false).is_none());
        assert!(cache
            .get("https://a.test/x?sig=2", "ref", &h, false)
            .is_none());
        assert!(lifetime("https://a.test/x?exp=1", 90).is_none());
    }
}
