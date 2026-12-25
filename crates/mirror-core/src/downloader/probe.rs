//! Tells the download picker what a title really offers: qualities, languages and measured sizes.

use std::collections::HashMap;
use std::sync::Arc;
use std::time::{Duration, Instant};

use futures_util::future::join_all;
use reqwest::header::{CONTENT_RANGE, RANGE};
use serde::{Deserialize, Serialize};

use crate::anime::{MIME_HLS, MIME_MP4};
use crate::anime::race::manifest_heights;
use crate::hls::{parse_hls_master_for_quality, parse_hls_media_playlist, ParsedHlsSegment};
use crate::netmirror::Ott;
use crate::proxy::apply_session_headers;

use super::anime::media_headers;
use super::{
    encode_request_url, fetch_playlist_text_with_headers, resolve_netmirror, DownloadManager,
    DownloadOutcome,
};

const CACHE_TTL: Duration = Duration::from_secs(300);
const SAMPLE_POINTS: [f64; 3] = [0.2, 0.5, 0.8];

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ProbeQuality {
    /// 0 when the source doesn't state a resolution.
    pub height: u32,
    /// Video size (plus any audio inside it); 0 when it couldn't be measured.
    pub bytes: u64,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ProbeAudio {
    pub lang: String,
    pub name: String,
    pub is_default: bool,
    pub bytes: u64,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DownloadProbe {
    pub source: String,
    /// Highest first.
    pub qualities: Vec<ProbeQuality>,
    /// Separately selectable languages; empty when audio is part of the video.
    pub audio: Vec<ProbeAudio>,
    pub subtitle_count: usize,
    pub duration_sec: f64,
}

struct Origin<'a> {
    http: &'a reqwest::Client,
    url: String,
    referer: String,
    headers: HashMap<String, String>,
}

impl Origin<'_> {
    async fn text(&self, url: &str) -> Option<(String, String)> {
        let h = media_headers(&self.url, url, &self.headers);
        fetch_playlist_text_with_headers(self.http, url, &self.referer, &h)
            .await
            .ok()
    }

    /// File size from a one-byte range request.
    async fn size(&self, url: &str) -> Option<u64> {
        let h = media_headers(&self.url, url, &self.headers);
        let req = self
            .http
            .get(encode_request_url(url))
            .header(RANGE, "bytes=0-0");
        let resp = apply_session_headers(req, &self.referer, &h)
            .send()
            .await
            .ok()?;
        if !resp.status().is_success() {
            return None;
        }
        match resp.headers().get(CONTENT_RANGE) {
            Some(r) => r.to_str().ok()?.rsplit_once('/')?.1.parse().ok(),
            None => resp.content_length(),
        }
    }

    /// Extrapolates a playlist's size from a few of its segments.
    async fn playlist_size(&self, segs: &[ParsedHlsSegment]) -> u64 {
        let picks = SAMPLE_POINTS.map(|p| ((segs.len() as f64 * p) as usize).min(segs.len() - 1));
        let sizes = join_all(picks.iter().map(|&i| self.size(&segs[i].url))).await;
        let (mut bytes, mut secs) = (0.0, 0.0);
        for (i, size) in picks.iter().zip(sizes) {
            if let Some(size) = size {
                bytes += size as f64;
                secs += segs[*i].duration_sec;
            }
        }
        if secs <= 0.0 {
            return 0;
        }
        let total: f64 = segs.iter().map(|s| s.duration_sec).sum();
        (bytes / secs * total) as u64
    }

    async fn playlist(&self, url: &str) -> Option<(u64, f64)> {
        let (text, final_url) = self.text(url).await?;
        let segs = parse_hls_media_playlist(&text, &final_url).segments;
        if segs.is_empty() {
            return None;
        }
        let secs = segs.iter().map(|s| s.duration_sec).sum();
        Some((self.playlist_size(&segs).await, secs))
    }

    async fn hls(&self, source: String, extra_subs: usize) -> Result<DownloadProbe, String> {
        let (text, final_url) = self
            .text(&self.url)
            .await
            .ok_or("Couldn't load this title's stream details.")?;
        let mut heights = manifest_heights(&text);
        heights.sort_unstable_by(|a, b| b.cmp(a));
        heights.dedup();
        if heights.is_empty() {
            heights.push(0);
        }
        let parse = |h: u32| {
            let q = if h == 0 { "best".into() } else { format!("{h}p") };
            parse_hls_master_for_quality(&text, &final_url, "", &q)
        };
        let best = parse(heights[0]).ok_or("This title's stream can't be read.")?;
        let videos = join_all(heights.iter().map(|&h| {
            let url = parse(h).map(|m| m.video_url);
            async move { self.playlist(&url?).await }
        }));
        // Renditions share one bitrate in practice, so a single language is representative.
        let audio = async {
            match best.audio_tracks.first() {
                Some(t) => self.playlist(&t.url).await,
                None => None,
            }
        };
        let (videos, audio) = tokio::join!(videos, audio);
        if videos.iter().all(Option::is_none) {
            return Err("Couldn't load this title's stream details.".into());
        }
        let audio_bytes = audio.map_or(0, |(b, _)| b);
        Ok(DownloadProbe {
            source,
            duration_sec: videos.iter().flatten().map(|(_, s)| *s).fold(0.0, f64::max),
            qualities: heights
                .into_iter()
                .zip(videos)
                .filter_map(|(height, v)| {
                    v.map(|(bytes, _)| ProbeQuality { height, bytes })
                })
                .collect(),
            audio: best
                .audio_tracks
                .into_iter()
                .map(|t| ProbeAudio {
                    lang: t.lang,
                    name: t.name,
                    is_default: t.is_default,
                    bytes: audio_bytes,
                })
                .collect(),
            subtitle_count: best.subtitle_tracks.len() + extra_subs,
        })
    }
}

impl DownloadManager {
    /// Looks up real qualities, languages and sizes for one movie or episode.
    pub async fn probe(
        self: &Arc<Self>,
        ott: &str,
        content_id: &str,
        provider: Option<&str>,
    ) -> Result<DownloadProbe, String> {
        let ott = Ott::from_str_opt(ott).ok_or("Unknown catalog")?;
        let provider = super::anime::normalize_provider(provider);
        let key = format!(
            "{}|{content_id}|{}",
            ott.as_str(),
            provider.as_deref().unwrap_or_default()
        );
        let cache = || self.probes.lock().unwrap_or_else(|e| e.into_inner());
        if let Some((at, hit)) = cache().get(&key) {
            if at.elapsed() < CACHE_TTL {
                return Ok(hit.clone());
            }
        }

        let http = self.client.http_client();
        let probe = if ott.is_anime() {
            let anime = self
                .anime
                .as_ref()
                .ok_or("Anime downloads are not enabled on this platform")?;
            let (_, stream) = anime
                .resolve_for_download(content_id, "best", provider.as_deref(), &[])
                .await
                .map_err(|e| e.to_string())?;
            let subs = stream.subtitles.len();
            let origin = Origin {
                http,
                url: stream.url.clone(),
                referer: stream.referer.clone(),
                headers: stream.headers.clone(),
            };
            if stream.mime_type.eq_ignore_ascii_case(MIME_MP4) {
                let files: Vec<(u32, String)> = if stream.variants.is_empty() {
                    vec![(stream.height, stream.url.clone())]
                } else {
                    stream
                        .variants
                        .iter()
                        .map(|v| (v.height, v.url.clone()))
                        .collect()
                };
                let sizes = join_all(files.iter().map(|(_, u)| origin.size(u))).await;
                DownloadProbe {
                    source: stream.provider,
                    qualities: files
                        .into_iter()
                        .zip(sizes)
                        .map(|((height, _), bytes)| ProbeQuality {
                            height,
                            bytes: bytes.unwrap_or(0),
                        })
                        .collect(),
                    subtitle_count: subs,
                    ..Default::default()
                }
            } else {
                debug_assert!(stream.mime_type.eq_ignore_ascii_case(MIME_HLS));
                origin.hls(stream.provider, subs).await?
            }
        } else {
            let (url, referer) =
                resolve_netmirror(self, ott, content_id)
                    .await
                    .map_err(|e| match e {
                        DownloadOutcome::Failed(e) => e,
                        _ => "NO_TOKEN".to_string(),
                    })?;
            let origin = Origin {
                http,
                url,
                referer,
                headers: HashMap::new(),
            };
            origin.hls(String::new(), 0).await?
        };

        let mut c = cache();
        c.retain(|_, (at, _)| at.elapsed() < CACHE_TTL);
        c.insert(key, (Instant::now(), probe.clone()));
        Ok(probe)
    }
}
