//! Download-mode source selection. Playback races sources and takes the first good answer; a
//! download is kept for good, so it waits a little longer and compares what each one offers.

use std::collections::HashSet;
use std::sync::Arc;
use std::time::{Duration, Instant};

use reqwest::Method;
use tokio::task::JoinSet;

use super::http::request_bytes_timeout;
use super::race::{height_hint, manifest_heights};
use super::service::{is_playable_stream, promote_default_english_subtitle, AnimeService};
use super::types::{parse_episode_id, AnimeError, AnimeStream, AudioEdition, Media, MIME_MP4};
use crate::tracks::{parse_quality_height, quality_rank};

/// How long to keep comparing after the first usable source.
const COMPARE_WINDOW: Duration = Duration::from_secs(8);
/// The same, once a source has the requested quality, several languages and subtitles.
const SATISFIED_WINDOW: Duration = Duration::from_millis(1500);
const OVERALL_TIMEOUT: Duration = Duration::from_secs(30);
const PROBE_TIMEOUT: Duration = Duration::from_secs(6);
const CACHE_TTL: Duration = Duration::from_secs(120);

/// A stream that answered, with what it can deliver.
#[derive(Debug, Clone)]
pub struct Offer {
    pub stream: AnimeStream,
    pub heights: Vec<u32>,
    pub audio_tracks: usize,
    pub subtitles: usize,
    /// False when its playlist couldn't be read. Kept as a last resort, so the download can
    /// still try it and report the real reason.
    pub reachable: bool,
}

impl Offer {
    /// Best delivered quality first. The subtitled edition then prefers working subtitles, and
    /// after that more languages win.
    fn rank(&self, target: Option<u32>, audio: AudioEdition) -> (bool, (u8, i64), bool, usize, bool) {
        let quality = self
            .heights
            .iter()
            .map(|h| quality_rank(*h, target))
            .max()
            .unwrap_or((0, 0));
        (
            self.reachable,
            quality,
            audio == AudioEdition::Sub && self.subtitles > 0,
            self.audio_tracks,
            self.subtitles > 0,
        )
    }

    fn satisfies(&self, target: Option<u32>) -> bool {
        if self.audio_tracks < 2 || self.subtitles == 0 {
            return false;
        }
        match target {
            Some(t) => self.heights.contains(&t),
            None => self.heights.iter().any(|h| *h >= 2160),
        }
    }
}

pub type OfferCache = std::sync::Mutex<Vec<(String, Instant, Vec<Offer>)>>;

fn best_offer(offers: &[Offer], target: Option<u32>, audio: AudioEdition) -> Option<&Offer> {
    // `max_by_key` keeps the last maximum; reversing keeps the source that answered first.
    offers.iter().rev().max_by_key(|o| o.rank(target, audio))
}

// Only observed transfers break a tie. Keep the first candidate when evidence is missing.
fn best_delivery<'a>(
    offers: &'a [Offer],
    target: Option<u32>,
    audio: AudioEdition,
    cache: &super::media_cache::MediaCache,
) -> Option<&'a Offer> {
    let mut winner = best_offer(offers, target, audio)?;
    let Some(rate) = cache.rate(&winner.stream.url) else {
        return Some(winner);
    };
    let mut best = rate * 1.2;
    for candidate in offers {
        if candidate.rank(target, audio) != winner.rank(target, audio) {
            continue;
        }
        if let Some(speed) = cache.rate(&candidate.stream.url) {
            if speed > best {
                winner = candidate;
                best = speed;
            }
        }
    }
    Some(winner)
}

/// Some sources list subtitles their server then refuses to hand out. One file is representative.
async fn subtitles_work(http: &reqwest::Client, stream: &AnimeStream) -> bool {
    let Some(sub) = stream.subtitles.first() else {
        return false;
    };
    let mut headers = crate::downloader::media_headers(&stream.url, &sub.url, &stream.headers);
    if !stream.referer.is_empty() && !headers.keys().any(|k| k.eq_ignore_ascii_case("referer")) {
        headers.insert("Referer".into(), stream.referer.clone());
    }
    request_bytes_timeout(http, Method::GET, &sub.url, None, Some(&headers), PROBE_TIMEOUT)
        .await
        .is_ok_and(|b| !b.is_empty())
}

async fn inspect(
    http: &reqwest::Client,
    stream: AnimeStream,
    cache: &super::media_cache::MediaCache,
) -> Offer {
    let (mut offer, subtitles_ok) = tokio::join!(
        inspect_video(http, stream.clone(), cache),
        subtitles_work(http, &stream)
    );
    if !subtitles_ok {
        offer.subtitles -= offer.stream.subtitles.len();
        offer.stream.subtitles.clear();
    }
    offer
}

async fn inspect_video(
    http: &reqwest::Client,
    stream: AnimeStream,
    cache: &super::media_cache::MediaCache,
) -> Offer {
    if stream.mime_type.eq_ignore_ascii_case(MIME_MP4) {
        let heights = if stream.variants.is_empty() {
            vec![height_hint(&stream)]
        } else {
            stream.variants.iter().map(|v| v.height).collect()
        };
        return Offer {
            subtitles: stream.subtitles.len(),
            audio_tracks: 1,
            heights,
            stream,
            reachable: true,
        };
    }
    let body = super::race::probe(http, &stream, cache, PROBE_TIMEOUT)
        .await
        .unwrap_or_default();
    let text = String::from_utf8_lossy(&body);
    let reachable = text.trim_start().starts_with("#EXTM3U");
    let mut heights = manifest_heights(&text);
    if heights.is_empty() {
        heights.push(height_hint(&stream));
    }
    Offer {
        reachable,
        heights,
        audio_tracks: text.matches("TYPE=AUDIO").count().max(1),
        subtitles: stream.subtitles.len() + text.matches("TYPE=SUBTITLES").count(),
        stream,
    }
}

impl AnimeService {
    /// Resolves the source that best delivers `quality` ("best", "1080p", …).
    pub async fn resolve_for_download(
        &self,
        raw_episode_id: &str,
        quality: &str,
        pin: Option<&str>,
        excluded: &[String],
    ) -> Result<(Media, AnimeStream), AnimeError> {
        let target = parse_quality_height(quality);
        let (media, offers) = self
            .offers(raw_episode_id, target, pin, excluded)
            .await?;
        let (_, audio, ep) = parse_episode_id(raw_episode_id)?;
        let winner = best_delivery(&offers, target, audio, &self.race.media)
            .ok_or_else(|| no_source(ep, audio))?;
        let mut stream = winner.stream.clone();
        stream.select_variant(target);
        promote_default_english_subtitle(&mut stream, audio);
        Ok((media, stream))
    }

    /// Collects what the available sources offer for an episode.
    pub async fn offers(
        &self,
        raw_episode_id: &str,
        target: Option<u32>,
        pin: Option<&str>,
        excluded: &[String],
    ) -> Result<(Media, Vec<Offer>), AnimeError> {
        let (id, audio, ep) = parse_episode_id(raw_episode_id)?;
        let media = self.metadata.get(id).await?;
        if ep > media.aired() {
            return Err(AnimeError::InvalidArgument(
                "episode is not released for this AniList title".into(),
            ));
        }
        let cacheable = pin.is_none() && excluded.is_empty();
        let cache = || self.offer_cache.lock().unwrap_or_else(|e| e.into_inner());
        if cacheable {
            let hit = cache()
                .iter()
                .find(|(k, at, _)| k == raw_episode_id && at.elapsed() < CACHE_TTL)
                .map(|(_, _, o)| o.clone());
            if let Some(offers) = hit {
                return Ok((media, offers));
            }
        }

        let excluded: HashSet<String> = excluded.iter().map(|s| s.to_ascii_lowercase()).collect();
        let mut eligible: Vec<_> = self
            .providers
            .iter()
            .filter(|p| match pin {
                Some(pin) => p.name().eq_ignore_ascii_case(pin.trim()),
                None => !excluded.contains(&p.name().to_ascii_lowercase()),
            })
            .filter(|p| {
                p.is_configured()
                    && match audio {
                        AudioEdition::Sub => p.supports_sub(),
                        AudioEdition::Dub => p.supports_dub(),
                    }
            })
            .cloned()
            .collect();
        eligible.sort_by_key(|p| self.race.cost(p.name()));

        let mut tasks = JoinSet::new();
        for (i, provider) in eligible.into_iter().enumerate() {
            let (media, http, race) = (media.clone(), self.http.clone(), Arc::clone(&self.race));
            tasks.spawn(async move {
                tokio::time::sleep(Duration::from_millis((i / 4) as u64 * 250)).await;
                let start = Instant::now();
                let name = provider.name().to_string();
                let found = provider.candidates(&media, ep, audio).await;
                race.record(&name, start.elapsed(), found.is_ok());
                let streams = found?.into_iter().filter(is_playable_stream).map(|mut s| {
                    s.provider = name.clone();
                    inspect(&http, s, &race.media)
                });
                let offers: Vec<Offer> = futures_util::future::join_all(streams)
                    .await;
                Ok::<_, AnimeError>(offers)
            });
        }

        let mut deadline =
            tokio::time::Instant::now() + self.timeout.unwrap_or(OVERALL_TIMEOUT);
        let mut offers: Vec<Offer> = Vec::new();
        let mut last_err = None;
        while let Ok(Some(done)) = tokio::time::timeout_at(deadline, tasks.join_next()).await {
            match done {
                Ok(Ok(found)) if found.iter().any(|o| o.reachable) => {
                    let window = if found.iter().any(|o| o.satisfies(target)) {
                        SATISFIED_WINDOW
                    } else {
                        COMPARE_WINDOW
                    };
                    deadline = deadline.min(tokio::time::Instant::now() + window);
                    offers.extend(found);
                }
                Ok(Ok(found)) => offers.extend(found),
                Ok(Err(e)) => last_err = Some(e),
                Err(e) => tracing::debug!("anime: source task failed: {e}"),
            }
        }
        if offers.is_empty() {
            return Err(match last_err {
                Some(e) if pin.is_some() => e,
                _ => no_source(ep, audio),
            });
        }
        if cacheable && offers.iter().any(|o| o.reachable) {
            let mut c = cache();
            c.retain(|(k, at, _)| k != raw_episode_id && at.elapsed() < CACHE_TTL);
            c.push((raw_episode_id.to_string(), Instant::now(), offers.clone()));
        }
        Ok((media, offers))
    }
}

fn no_source(ep: i32, audio: AudioEdition) -> AnimeError {
    AnimeError::Unavailable(format!(
        "anime: no available {} source for episode {ep}",
        audio.as_str()
    ))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn offer(name: &str, heights: &[u32], audio: usize) -> Offer {
        Offer {
            stream: AnimeStream {
                provider: name.into(),
                ..Default::default()
            },
            heights: heights.to_vec(),
            audio_tracks: audio,
            subtitles: 0,
            reachable: true,
        }
    }

    #[test]
    fn prefers_measured_speed_only_between_equivalent_offers() {
        let rates = super::super::media_cache::MediaCache::default();
        let mut choices = [offer("a", &[1080], 1), offer("b", &[1080], 1)];
        choices[0].stream.url = "https://a.test/x".into();
        choices[1].stream.url = "https://b.test/y".into();
        let pick = |items: &[Offer]| {
            best_delivery(items, Some(1080), AudioEdition::Sub, &rates)
                .unwrap()
                .stream
                .provider
                .clone()
        };
        for _ in 0..3 {
            rates.observe(&choices[1].stream.url, 524288, Duration::from_millis(80));
        }
        assert_eq!(pick(&choices), "a");
        for _ in 0..3 {
            rates.observe(&choices[0].stream.url, 524288, Duration::from_millis(200));
        }
        assert_eq!(pick(&choices), "b");
        choices[0].subtitles = 1;
        assert_eq!(pick(&choices), "a");
    }

    #[test]
    fn ranks_by_requested_quality_then_languages_then_arrival() {
        let all = [
            offer("sd", &[360], 1),
            offer("hd", &[1080, 720], 1),
            offer("hd_multi", &[1080], 21),
            offer("uhd", &[2160], 1),
            offer("unknown", &[0], 5),
        ];
        let pick = |q| best_offer(&all, q, AudioEdition::Dub).unwrap().stream.provider.clone();
        assert_eq!(pick(Some(1080)), "hd_multi");
        assert_eq!(pick(Some(720)), "hd");
        assert_eq!(pick(Some(480)), "sd");
        assert_eq!(pick(None), "uhd");
        let tie = [offer("first", &[1080], 1), offer("second", &[1080], 1)];
        assert_eq!(best_offer(&tie, None, AudioEdition::Sub).unwrap().stream.provider, "first");

        // Subtitles matter most for the subtitled edition, languages for the dub.
        let mut subbed = offer("subbed", &[1080], 1);
        subbed.subtitles = 9;
        let pair = [offer("multi", &[1080], 21), subbed];
        let pick = |a| best_offer(&pair, Some(1080), a).unwrap().stream.provider.clone();
        assert_eq!(pick(AudioEdition::Sub), "subbed");
        assert_eq!(pick(AudioEdition::Dub), "multi");
    }
}
