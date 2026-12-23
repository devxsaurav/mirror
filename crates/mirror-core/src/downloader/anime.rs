use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::Arc;
use std::time::{Duration, Instant};

use chrono::Utc;
use futures_util::stream::{self, StreamExt};
use reqwest::header::{CONTENT_ENCODING, CONTENT_RANGE, CONTENT_TYPE, RANGE};
use serde::{Deserialize, Serialize};
use tokio::io::AsyncWriteExt;
use tokio::sync::{Mutex, RwLock};

use crate::anime::types::{is_hls, is_mp4};
use crate::anime::{
    parse_episode_id, AnimeService, AnimeStream, AnimeSubtitle, MIME_HLS, MIME_MP4,
};
use crate::db::{DownloadRecord, DownloadedSubtitleTrack};
use crate::events::emit_typed;
use crate::hls::{parse_hls_master_for_quality, parse_hls_media_playlist, HlsMediaTrack};
use crate::proxy::apply_session_headers;
use crate::tracks::clean_track_label;

use super::remux::{
    sidecar_subs_dir_for, ControlSignal, LocalMediaPlaylistMeta, RemuxAudioTrack, RemuxMediaMeta,
    RemuxOutcome, RemuxRequest, RemuxSubtitleTrack,
};
use super::{
    fetch_and_merge_subtitle_track_with_headers, fetch_playlist_text_with_headers,
    fetch_segment_to_file_with_headers, hls_output_dir_for, make_track_slug,
    merge_refreshed_segment_urls_with_maps, staging_dir_for, wait_for_stop, DownloadManager,
    DownloadOutcome, ExpectedAudioTrack, FetchErr, ResolvedAudioPlan,
    PARALLEL_SEGMENTS_PER_DOWNLOAD,
};

pub(super) const ANIME_META_FILENAME: &str = ".mirror-anime-source.json";
const MAX_AUTO_PROVIDER_ATTEMPTS: usize = 8;
const MAX_ANIME_TOKEN_REFRESHES: usize = 2;

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct AnimeDownloadMeta {
    #[serde(default)]
    pub requested_provider: Option<String>,
    #[serde(default)]
    pub resolved_provider: Option<String>,
    #[serde(default)]
    pub exclude_providers: Vec<String>,
}

pub(super) fn normalize_provider(raw: Option<&str>) -> Option<String> {
    let clean = raw?.trim().to_ascii_lowercase();
    if clean.is_empty() || clean == "auto" {
        None
    } else {
        Some(clean)
    }
}

pub(super) fn write_anime_meta(stage_dir: &Path, meta: &AnimeDownloadMeta) {
    if std::fs::create_dir_all(stage_dir).is_err() {
        return;
    }
    let Ok(json) = serde_json::to_vec(meta) else {
        return;
    };
    let dest = stage_dir.join(ANIME_META_FILENAME);
    let tmp = stage_dir.join(format!("{ANIME_META_FILENAME}.tmp"));
    if std::fs::write(&tmp, json).is_ok() {
        let _ = std::fs::rename(&tmp, &dest);
    }
}

fn read_anime_meta(stage_dir: &Path) -> AnimeDownloadMeta {
    let Ok(bytes) = std::fs::read(stage_dir.join(ANIME_META_FILENAME)) else {
        return AnimeDownloadMeta::default();
    };
    serde_json::from_slice(&bytes).unwrap_or_default()
}

fn cleanup_anime_meta_in_dir(dir: Option<&Path>) {
    if let Some(d) = dir {
        let _ = std::fs::remove_file(d.join(ANIME_META_FILENAME));
    }
}

fn has_partial_media_files(stage_dir: &Path) -> bool {
    let Ok(entries) = std::fs::read_dir(stage_dir) else {
        return false;
    };
    for entry in entries.flatten() {
        let name = entry.file_name();
        if name == ANIME_META_FILENAME || name == ".mirror-anime-source.json.tmp" {
            continue;
        }
        if entry.metadata().is_ok_and(|m| m.is_file() && m.len() > 0) {
            return true;
        }
    }
    false
}

fn clear_partial_media_files(stage_dir: &Path, subs_dir: &Path) {
    if let Ok(entries) = std::fs::read_dir(stage_dir) {
        for entry in entries.flatten() {
            let name = entry.file_name();
            if name == ANIME_META_FILENAME || name == ".mirror-anime-source.json.tmp" {
                continue;
            }
            let p = entry.path();
            if p.is_dir() {
                let _ = std::fs::remove_dir_all(p);
            } else {
                let _ = std::fs::remove_file(p);
            }
        }
    }
    let _ = std::fs::remove_dir_all(subs_dir);
}

fn mp4_path_for(file_path: &str) -> PathBuf {
    let p = Path::new(file_path);
    if p.extension()
        .and_then(|e| e.to_str())
        .is_some_and(|ext| ext.eq_ignore_ascii_case("m3u8"))
    {
        if let Some(folder) = p.parent() {
            if let Some(name) = folder.file_name() {
                return folder
                    .parent()
                    .unwrap_or_else(|| Path::new("."))
                    .join(format!("{}.mp4", name.to_string_lossy()));
            }
        }
    }
    p.to_path_buf()
}

fn external_anime_subtitles_to_hls(subtitles: &[AnimeSubtitle]) -> Vec<HlsMediaTrack> {
    subtitles
        .iter()
        .filter(|s| !s.url.trim().is_empty())
        .map(|s| {
            let lang = s.language.trim().to_string();
            let name = clean_track_label(
                (!s.label.trim().is_empty()).then_some(s.label.as_str()),
                (!lang.is_empty()).then_some(lang.as_str()),
            );
            HlsMediaTrack {
                group_id: "ext-subs".to_string(),
                lang,
                name,
                is_default: s.default,
                autoselect: s.default,
                forced: false,
                url: s.url.trim().to_string(),
            }
        })
        .collect()
}

fn merge_subtitle_tracks(
    master_subs: Vec<HlsMediaTrack>,
    external_subs: &[AnimeSubtitle],
) -> Vec<HlsMediaTrack> {
    let mut seen = HashSet::new();
    let mut out = Vec::with_capacity(master_subs.len() + external_subs.len());
    for t in master_subs
        .into_iter()
        .chain(external_anime_subtitles_to_hls(external_subs))
    {
        if seen.insert(t.url.clone()) {
            out.push(t);
        }
    }
    out
}

enum AnimeAttempt {
    Done(DownloadOutcome),
    Retryable(String),
}

fn is_control_stopped(rx: &tokio::sync::watch::Receiver<ControlSignal>) -> Option<DownloadOutcome> {
    match *rx.borrow() {
        ControlSignal::Pause => Some(DownloadOutcome::Paused),
        ControlSignal::Cancel => Some(DownloadOutcome::Cancelled),
        ControlSignal::Run => None,
    }
}

pub(super) async fn run_anime_download(
    mgr: &Arc<DownloadManager>,
    anime: Arc<AnimeService>,
    rec_task: &mut DownloadRecord,
    ctrl_rx: &mut tokio::sync::watch::Receiver<ControlSignal>,
) -> DownloadOutcome {
    if let Err(err) = parse_episode_id(&rec_task.content_id) {
        return DownloadOutcome::Failed(format!("Invalid anime episode ID: {err}"));
    }

    let stage_dir = staging_dir_for(&rec_task.file_path, &rec_task.id);
    let subs_dir = sidecar_subs_dir_for(&rec_task.file_path, &rec_task.id);
    let mut meta = read_anime_meta(&stage_dir);
    let requested = normalize_provider(meta.requested_provider.as_deref());
    let mut excluded: Vec<String> = meta
        .exclude_providers
        .iter()
        .filter_map(|p| normalize_provider(Some(p)))
        .collect();
    excluded.sort();
    excluded.dedup();

    let resume_hint = if requested.is_none() && has_partial_media_files(&stage_dir) {
        normalize_provider(meta.resolved_provider.as_deref()).filter(|p| !excluded.contains(p))
    } else {
        None
    };

    let max_attempts = if requested.is_some() {
        1
    } else {
        MAX_AUTO_PROVIDER_ATTEMPTS
    };
    let mut last_err: Option<String> = None;

    for attempt in 0..max_attempts {
        if let Some(outcome) = is_control_stopped(ctrl_rx) {
            return outcome;
        }

        let using_resume_hint = attempt == 0 && requested.is_none() && resume_hint.is_some();
        let pin = requested.as_deref().or(if using_resume_hint {
            resume_hint.as_deref()
        } else {
            None
        });

        let resolve_res = tokio::select! {
            res = anime.resolve_with_options(&rec_task.content_id, pin, &excluded) => res,
            _ = wait_for_stop(ctrl_rx) => {
                return is_control_stopped(ctrl_rx).unwrap_or(DownloadOutcome::Paused);
            }
        };

        let (_media, stream) = match resolve_res {
            Ok(pair) => pair,
            Err(err) => {
                let msg = err.to_string();
                if using_resume_hint {
                    if let Some(hint) = resume_hint.clone() {
                        if !excluded.contains(&hint) {
                            excluded.push(hint);
                        }
                    }
                    clear_partial_media_files(&stage_dir, &subs_dir);
                    meta.resolved_provider = None;
                    meta.exclude_providers = excluded.clone();
                    write_anime_meta(&stage_dir, &meta);
                    last_err = Some(msg);
                    continue;
                }
                return DownloadOutcome::Failed(last_err.unwrap_or_else(|| {
                    if let Some(p) = requested.as_deref() {
                        format!("Source '{p}' unavailable: {msg}")
                    } else {
                        format!("Stream resolve failed: {msg}")
                    }
                }));
            }
        };

        let resolved_key =
            normalize_provider(Some(&stream.provider)).unwrap_or_else(|| stream.provider.clone());
        let prev_resolved = normalize_provider(meta.resolved_provider.as_deref());
        if prev_resolved.as_deref() != Some(resolved_key.as_str()) {
            if has_partial_media_files(&stage_dir) {
                clear_partial_media_files(&stage_dir, &subs_dir);
            }
            meta.resolved_provider = Some(resolved_key.clone());
            write_anime_meta(&stage_dir, &meta);
        }

        let is_mp4_stream = stream.mime_type.eq_ignore_ascii_case(MIME_MP4)
            || (!stream.mime_type.eq_ignore_ascii_case(MIME_HLS) && is_mp4(&stream.url));
        let is_hls_stream = stream.mime_type.eq_ignore_ascii_case(MIME_HLS) || is_hls(&stream.url);

        let attempt_res = if is_mp4_stream {
            download_anime_mp4(mgr, &stream, rec_task, &stage_dir, ctrl_rx).await
        } else if is_hls_stream {
            download_anime_hls(mgr, &anime, &stream, rec_task, &stage_dir, ctrl_rx).await
        } else {
            AnimeAttempt::Retryable(format!(
                "Source '{}' returned an unsupported stream format.",
                stream.provider
            ))
        };

        match attempt_res {
            AnimeAttempt::Done(outcome) => {
                if let DownloadOutcome::Completed { ref final_path, .. } = outcome {
                    if final_path
                        .extension()
                        .and_then(|e| e.to_str())
                        .is_some_and(|e| e.eq_ignore_ascii_case("m3u8"))
                    {
                        cleanup_anime_meta_in_dir(final_path.parent());
                    }
                }
                return outcome;
            }
            AnimeAttempt::Retryable(reason) => {
                if requested.is_some() {
                    return DownloadOutcome::Failed(reason);
                }
                if !excluded.contains(&resolved_key) {
                    excluded.push(resolved_key);
                }
                clear_partial_media_files(&stage_dir, &subs_dir);
                meta.resolved_provider = None;
                meta.exclude_providers = excluded.clone();
                write_anime_meta(&stage_dir, &meta);
                last_err = Some(reason);
            }
        }
    }

    DownloadOutcome::Failed(
        last_err.unwrap_or_else(|| "No downloadable source available for this episode.".into()),
    )
}

pub(super) fn media_headers(
    origin: &str,
    url: &str,
    headers: &HashMap<String, String>,
) -> HashMap<String, String> {
    let same_origin = url::Url::parse(origin)
        .ok()
        .zip(url::Url::parse(url).ok())
        .is_some_and(|(a, b)| a.origin() == b.origin());
    headers
        .iter()
        .filter(|(key, _)| match key.trim().to_ascii_lowercase().as_str() {
            "host"
            | "range"
            | "content-length"
            | "transfer-encoding"
            | "connection"
            | "proxy-authorization"
            | "accept-encoding" => false,
            "user-agent" | "origin" | "referer" | "accept" => true,
            _ => same_origin,
        })
        .map(|(k, v)| (k.clone(), v.clone()))
        .collect()
}

fn complete_range(value: &str, offset: u64) -> Option<u64> {
    let (range, total) = value.trim().strip_prefix("bytes ")?.split_once('/')?;
    let (start, end) = range.split_once('-')?;
    let total = total.parse::<u64>().ok()?;
    (start.parse::<u64>().ok()? == offset
        && total > offset
        && end.parse::<u64>().ok()?.checked_add(1)? == total)
        .then_some(total)
}

fn source_id(url: &str) -> Vec<u8> {
    use sha2::{Digest, Sha256};
    Sha256::digest(url.as_bytes()).to_vec()
}

async fn download_anime_mp4(
    mgr: &Arc<DownloadManager>,
    stream: &AnimeStream,
    rec_task: &mut DownloadRecord,
    stage_dir: &Path,
    ctrl_rx: &mut tokio::sync::watch::Receiver<ControlSignal>,
) -> AnimeAttempt {
    if let Err(e) = tokio::fs::create_dir_all(stage_dir).await {
        return AnimeAttempt::Done(DownloadOutcome::Failed(format!(
            "failed to create staging folder: {e}"
        )));
    }

    let mp4_path = mp4_path_for(&rec_task.file_path);
    let subs_dir = sidecar_subs_dir_for(&mp4_path.to_string_lossy(), &rec_task.id);
    let part_path = stage_dir.join("video.mp4.part");

    // Download external subtitles first while provider tokens/headers are fresh.
    let sub_tracks = external_anime_subtitles_to_hls(&stream.subtitles);
    let mut downloaded_subs: Vec<DownloadedSubtitleTrack> = Vec::new();
    let mut subs_bytes = 0u64;
    if !sub_tracks.is_empty() {
        if let Err(e) = tokio::fs::create_dir_all(&subs_dir).await {
            tracing::warn!("Failed creating anime subtitle folder: {e}");
        } else {
            let mut used_slugs = HashSet::new();
            for sub in sub_tracks {
                if let Some(outcome) = is_control_stopped(ctrl_rx) {
                    return AnimeAttempt::Done(outcome);
                }
                let slug = make_track_slug(&sub.lang, &sub.name, &mut used_slugs);
                let id = format!("sub_{slug}");
                let filename = format!("{id}.vtt");
                let dest = subs_dir.join(&filename);
                match fetch_and_merge_subtitle_track_with_headers(
                    mgr.client.http_client(),
                    &sub,
                    &stream.referer,
                    &media_headers(&stream.url, &sub.url, &stream.headers),
                )
                .await
                {
                    Ok(vtt) => {
                        let tmp = dest.with_extension("part");
                        if tokio::fs::write(&tmp, vtt.as_bytes()).await.is_ok()
                            && tokio::fs::rename(&tmp, &dest).await.is_ok()
                        {
                            subs_bytes += vtt.len() as u64;
                            downloaded_subs.push(DownloadedSubtitleTrack {
                                id,
                                lang: sub.lang,
                                name: sub.name,
                                is_default: sub.is_default,
                                forced: sub.forced,
                                file_path: filename,
                            });
                        } else {
                            let _ = tokio::fs::remove_file(&tmp).await;
                        }
                    }
                    Err(e) => {
                        tracing::warn!(
                            "Skipping anime MP4 subtitle '{}' ({}): {e}",
                            sub.name,
                            sub.lang
                        );
                    }
                }
            }
        }
    }

    let identity_file = stage_dir.join(".mp4-source");
    let identity = source_id(&stream.url);
    if tokio::fs::read(&identity_file).await.ok().as_ref() != Some(&identity) {
        if let Err(e) = tokio::fs::remove_file(&part_path).await {
            if e.kind() != std::io::ErrorKind::NotFound {
                return AnimeAttempt::Done(DownloadOutcome::Failed(e.to_string()));
            }
        }
        if let Err(e) = tokio::fs::write(identity_file, identity).await {
            return AnimeAttempt::Done(DownloadOutcome::Failed(e.to_string()));
        }
    }
    // Stream MP4 bytes to part_path (supporting Range resume when server honors 206).
    let mut allow_range_retry = true;
    loop {
        if let Some(outcome) = is_control_stopped(ctrl_rx) {
            return AnimeAttempt::Done(outcome);
        }

        let existing_len = tokio::fs::metadata(&part_path)
            .await
            .ok()
            .filter(|m| m.is_file())
            .map(|m| m.len())
            .unwrap_or(0);

        let mut req = apply_session_headers(
            mgr.client.stream_client().get(&stream.url),
            &stream.referer,
            &media_headers(&stream.url, &stream.url, &stream.headers),
        );
        if existing_len > 0 {
            req = req.header(RANGE, format!("bytes={existing_len}-"));
        }

        let resp = match tokio::select! {
            res = req.send() => res,
            _ = wait_for_stop(ctrl_rx) => {
                return AnimeAttempt::Done(is_control_stopped(ctrl_rx).unwrap_or(DownloadOutcome::Paused));
            }
        } {
            Ok(r) => r,
            Err(e) => {
                return AnimeAttempt::Retryable(format!(
                    "Source '{}' download failed: {e}",
                    stream.provider
                ));
            }
        };

        let status = resp.status();
        if status.as_u16() == 416 && existing_len > 0 && allow_range_retry {
            allow_range_retry = false;
            let _ = tokio::fs::remove_file(&part_path).await;
            continue;
        }
        if !status.is_success() {
            return AnimeAttempt::Retryable(format!(
                "Source '{}' rejected download (HTTP {}). Try another source.",
                stream.provider,
                status.as_u16()
            ));
        }

        let ct = resp
            .headers()
            .get(CONTENT_TYPE)
            .and_then(|v| v.to_str().ok())
            .unwrap_or("")
            .to_ascii_lowercase();
        if ct.contains("text/html") || ct.contains("application/json") || ct.contains("mpegurl") {
            let _ = tokio::fs::remove_file(&part_path).await;
            return AnimeAttempt::Retryable(format!(
                "Source '{}' returned an unsupported media response.",
                stream.provider
            ));
        }

        let is_compressed = resp.headers().get(CONTENT_ENCODING).is_some();
        let append = status.as_u16() == 206;
        let mut written = if append { existing_len } else { 0 };
        let expected_total = if append {
            let total = resp
                .headers()
                .get(CONTENT_RANGE)
                .and_then(|v| v.to_str().ok())
                .and_then(|cr| complete_range(cr, existing_len));
            if total.is_none() || is_compressed {
                let _ = tokio::fs::remove_file(&part_path).await;
                if existing_len > 0 && allow_range_retry {
                    allow_range_retry = false;
                    continue;
                }
                return AnimeAttempt::Retryable("Incomplete media range from source".into());
            }
            total
        } else {
            resp.content_length()
        };

        let open_res = if append {
            tokio::fs::OpenOptions::new()
                .create(true)
                .append(true)
                .open(&part_path)
                .await
        } else {
            tokio::fs::File::create(&part_path).await
        };
        let mut file = match open_res {
            Ok(f) => f,
            Err(e) => {
                return AnimeAttempt::Done(DownloadOutcome::Failed(format!(
                    "failed opening MP4 part file: {e}"
                )));
            }
        };

        let mut body = resp.bytes_stream();
        let mut last_emit = Instant::now() - Duration::from_secs(1);

        loop {
            let next_chunk = tokio::select! {
                item = body.next() => item,
                _ = wait_for_stop(ctrl_rx) => {
                    let _ = file.flush().await;
                    return AnimeAttempt::Done(is_control_stopped(ctrl_rx).unwrap_or(DownloadOutcome::Paused));
                }
            };
            match next_chunk {
                Some(Ok(bytes)) => {
                    if let Err(e) = file.write_all(&bytes).await {
                        return AnimeAttempt::Done(DownloadOutcome::Failed(format!(
                            "disk write error: {e}"
                        )));
                    }
                    written += bytes.len() as u64;
                    if last_emit.elapsed() >= Duration::from_millis(250) {
                        last_emit = Instant::now();
                        rec_task.bytes_written = written + subs_bytes;
                        rec_task.progress = match expected_total {
                            Some(total) if total > 0 => {
                                ((written as f64 / total as f64) * 90.0 + 5.0).clamp(5.0, 95.0)
                            }
                            _ => 50.0,
                        };
                        rec_task.updated_at = Utc::now().timestamp();
                        mgr.persist_existing(rec_task);
                    }
                }
                Some(Err(e)) => {
                    let _ = file.flush().await;
                    return AnimeAttempt::Retryable(format!(
                        "Source '{}' stream interrupted: {e}",
                        stream.provider
                    ));
                }
                None => break,
            }
        }

        if let Err(e) = file.flush().await {
            return AnimeAttempt::Done(DownloadOutcome::Failed(format!("disk flush error: {e}")));
        }
        drop(file);

        if written == 0 {
            let _ = tokio::fs::remove_file(&part_path).await;
            return AnimeAttempt::Retryable(format!(
                "Source '{}' returned an empty video file.",
                stream.provider
            ));
        }
        if let Some(total) = expected_total {
            if written != total {
                return AnimeAttempt::Retryable(format!(
                    "Source '{}' closed connection early ({written}/{total} bytes).",
                    stream.provider
                ));
            }
        }

        if let Some(parent) = mp4_path.parent().filter(|p| !p.as_os_str().is_empty()) {
            if let Err(e) = tokio::fs::create_dir_all(parent).await {
                return AnimeAttempt::Done(DownloadOutcome::Failed(format!(
                    "failed creating download folder: {e}"
                )));
            }
        }
        if tokio::fs::rename(&part_path, &mp4_path).await.is_err() {
            if let Err(e) = tokio::fs::copy(&part_path, &mp4_path).await {
                return AnimeAttempt::Done(DownloadOutcome::Failed(format!(
                    "failed finalizing MP4 file: {e}"
                )));
            }
            let _ = tokio::fs::remove_file(&part_path).await;
        }

        return AnimeAttempt::Done(DownloadOutcome::Completed {
            final_path: mp4_path,
            audio_tracks: Vec::new(),
            subtitle_tracks: downloaded_subs,
        });
    }
}

struct AnimeHlsPlan {
    video_init_map_url: Option<String>,
    video_media_sequence: u64,
    video_segs: Vec<(f64, String)>,
    audio_tracks: Vec<ResolvedAudioPlan>,
    subtitle_tracks: Vec<HlsMediaTrack>,
    referer: String,
    headers: HashMap<String, String>,
}

fn anime_preferred_audio_lang(raw: &str) -> &str {
    match raw.trim().to_ascii_lowercase().as_str() {
        "sub" => "ja",
        "dub" => "en",
        _ => raw.trim(),
    }
}

async fn resolve_anime_hls_plan(
    mgr: &DownloadManager,
    stream: &AnimeStream,
    preferred_audio_lang: &str,
    preferred_quality: &str,
) -> Result<AnimeHlsPlan, String> {
    let (master_text, master_final) = fetch_playlist_text_with_headers(
        mgr.client.http_client(),
        &stream.url,
        &stream.referer,
        &media_headers(&stream.url, &stream.url, &stream.headers),
    )
    .await
    .map_err(|e| match e {
        FetchErr::TokenExpired(code) => format!(
            "Source '{}' rejected playlist (HTTP {code}). Try another source.",
            stream.provider
        ),
        FetchErr::Other(msg) => format!("Source '{}' playlist failed: {msg}", stream.provider),
    })?;

    let Some(parsed_master) = parse_hls_master_for_quality(
        &master_text,
        &master_final,
        preferred_audio_lang,
        preferred_quality,
    ) else {
        return Err(format!(
            "Source '{}' returned an unsupported or invalid playlist.",
            stream.provider
        ));
    };

    let (video_m3u8, video_final) = fetch_playlist_text_with_headers(
        mgr.client.http_client(),
        &parsed_master.video_url,
        &stream.referer,
        &media_headers(&stream.url, &parsed_master.video_url, &stream.headers),
    )
    .await
    .map_err(|e| match e {
        FetchErr::TokenExpired(code) => format!(
            "Source '{}' rejected video playlist (HTTP {code}). Try another source.",
            stream.provider
        ),
        FetchErr::Other(msg) => {
            format!("Source '{}' video playlist failed: {msg}", stream.provider)
        }
    })?;

    let parsed_video = parse_hls_media_playlist(&video_m3u8, &video_final);
    if parsed_video.is_encrypted()
        || parsed_video.has_byterange
        || (parsed_video.init_map_url.is_some() && !mgr.remuxer.supports_local_fmp4())
    {
        return Err(format!(
            "Source '{}' uses encrypted or unsupported HLS, which isn't supported for offline download. Try Auto or another source.",
            stream.provider
        ));
    }

    let video_segs: Vec<(f64, String)> = parsed_video
        .segments
        .into_iter()
        .map(|s| (s.duration_sec, s.url))
        .collect();
    if video_segs.is_empty() {
        return Err(format!(
            "Source '{}' has no downloadable video segments.",
            stream.provider
        ));
    }

    let total_declared_audio = parsed_master.audio_tracks.len();
    let mut resolved_audio = Vec::with_capacity(total_declared_audio);
    for track in parsed_master.audio_tracks {
        match fetch_playlist_text_with_headers(
            mgr.client.http_client(),
            &track.url,
            &stream.referer,
            &media_headers(&stream.url, &track.url, &stream.headers),
        )
        .await
        {
            Ok((atext, afinal)) => {
                let parsed_audio = parse_hls_media_playlist(&atext, &afinal);
                if parsed_audio.is_encrypted()
                    || parsed_audio.has_byterange
                    || (parsed_audio.init_map_url.is_some() && !mgr.remuxer.supports_local_fmp4())
                {
                    return Err(format!(
                        "Source '{}' uses encrypted or unsupported audio HLS, which isn't supported for offline download. Try Auto or another source.",
                        stream.provider
                    ));
                }
                let segs: Vec<(f64, String)> = parsed_audio
                    .segments
                    .into_iter()
                    .map(|s| (s.duration_sec, s.url))
                    .collect();
                if !segs.is_empty() {
                    resolved_audio.push(ResolvedAudioPlan {
                        track,
                        init_map_url: parsed_audio.init_map_url,
                        media_sequence: parsed_audio.media_sequence,
                        segs,
                    });
                }
            }
            Err(e) => {
                tracing::warn!(
                    "Skipping anime audio track '{}' ({}): {e}",
                    track.name,
                    track.lang
                );
            }
        }
    }

    if total_declared_audio > 0 && resolved_audio.is_empty() {
        return Err(format!(
            "Source '{}' audio playlist failed to load.",
            stream.provider
        ));
    }
    if !resolved_audio.is_empty() && !resolved_audio.iter().any(|a| a.track.is_default) {
        resolved_audio[0].track.is_default = true;
    }

    let subtitle_tracks = merge_subtitle_tracks(parsed_master.subtitle_tracks, &stream.subtitles);
    Ok(AnimeHlsPlan {
        video_init_map_url: parsed_video.init_map_url,
        video_media_sequence: parsed_video.media_sequence,
        video_segs,
        audio_tracks: resolved_audio,
        subtitle_tracks,
        referer: stream.referer.clone(),
        headers: stream.headers.clone(),
    })
}

async fn download_anime_hls(
    mgr: &Arc<DownloadManager>,
    anime: &Arc<AnimeService>,
    stream: &AnimeStream,
    rec_task: &mut DownloadRecord,
    stage_dir: &Path,
    ctrl_rx: &mut tokio::sync::watch::Receiver<ControlSignal>,
) -> AnimeAttempt {
    let anime_audio_pref = anime_preferred_audio_lang(&rec_task.audio_lang);
    let plan = tokio::select! {
        res = resolve_anime_hls_plan(mgr, stream, anime_audio_pref, &rec_task.quality) => match res {
            Ok(p) => p,
            Err(reason) => return AnimeAttempt::Retryable(reason),
        },
        _ = wait_for_stop(ctrl_rx) => {
            return AnimeAttempt::Done(is_control_stopped(ctrl_rx).unwrap_or(DownloadOutcome::Paused));
        }
    };

    if let Err(e) = tokio::fs::create_dir_all(stage_dir).await {
        return AnimeAttempt::Done(DownloadOutcome::Failed(format!(
            "failed to create staging folder: {e}"
        )));
    }
    let _ = tokio::fs::remove_file(stage_dir.join("video.mp4.part")).await;

    let hls_output_dir = mgr
        .remuxer
        .output_is_hls_folder()
        .then(|| hls_output_dir_for(&rec_task.file_path));

    let expected_video_count = plan.video_segs.len();
    let expected_audio: Vec<ExpectedAudioTrack> = plan
        .audio_tracks
        .iter()
        .map(|a| ExpectedAudioTrack {
            lang: a.track.lang.clone(),
            name: a.track.name.clone(),
            seg_count: a.segs.len(),
            has_init_map: a.init_map_url.is_some(),
        })
        .collect();
    let had_separate_audio = !plan.audio_tracks.is_empty();

    #[derive(Clone, Copy)]
    enum SegOwner {
        Video,
        Audio(usize),
    }
    struct SegJob {
        idx: usize,
        owner: SegOwner,
        name: String,
        dest: PathBuf,
    }

    let total_audio_segs: usize = expected_audio.iter().map(|a| a.seg_count).sum();
    let mut initial_urls = Vec::with_capacity(plan.video_segs.len() + total_audio_segs);
    let mut jobs = Vec::with_capacity(plan.video_segs.len() + total_audio_segs);
    let mut video_files: Vec<(f64, String)> = Vec::with_capacity(plan.video_segs.len());
    let mut planned_audio_tracks: Vec<RemuxAudioTrack> =
        Vec::with_capacity(plan.audio_tracks.len());

    let video_init_map_url = plan.video_init_map_url;
    let video_has_init_map = video_init_map_url.is_some();
    let video_media_sequence = plan.video_media_sequence;
    let video_segs = plan.video_segs;
    let mut planned_audio_metas = Vec::new();
    let video_init_map_name = if let Some(init_url) = video_init_map_url {
        let name = "v_init.mp4".to_string();
        let dest = stage_dir.join(&name);
        let job_idx = initial_urls.len();
        initial_urls.push(init_url);
        jobs.push(SegJob {
            idx: job_idx,
            owner: SegOwner::Video,
            name: name.clone(),
            dest,
        });
        Some(name)
    } else {
        None
    };

    let video_ext = if video_has_init_map { "m4s" } else { "ts" };
    for (idx, (dur, u)) in video_segs.into_iter().enumerate() {
        let name = format!("v_{idx:05}.{video_ext}");
        let dest = stage_dir.join(&name);
        video_files.push((dur, name.clone()));
        let job_idx = initial_urls.len();
        initial_urls.push(u);
        jobs.push(SegJob {
            idx: job_idx,
            owner: SegOwner::Video,
            name,
            dest,
        });
    }

    let mut used_audio_slugs = HashSet::new();
    for (track_idx, audio_plan) in plan.audio_tracks.into_iter().enumerate() {
        let slug = make_track_slug(
            &audio_plan.track.lang,
            &audio_plan.track.name,
            &mut used_audio_slugs,
        );
        let audio_has_init = audio_plan.init_map_url.is_some();
        let audio_init_map_name = if let Some(init_url) = audio_plan.init_map_url {
            let name = format!("a_{slug}_init.mp4");
            let dest = stage_dir.join(&name);
            let job_idx = initial_urls.len();
            initial_urls.push(init_url);
            jobs.push(SegJob {
                idx: job_idx,
                owner: SegOwner::Audio(track_idx),
                name: name.clone(),
                dest,
            });
            Some(name)
        } else {
            None
        };
        let audio_ext = if audio_has_init { "m4s" } else { "ts" };
        let mut seg_files = Vec::with_capacity(audio_plan.segs.len());
        for (seg_idx, (dur, u)) in audio_plan.segs.into_iter().enumerate() {
            let name = format!("a_{slug}_{seg_idx:05}.{audio_ext}");
            let dest = stage_dir.join(&name);
            seg_files.push((dur, name.clone()));
            let job_idx = initial_urls.len();
            initial_urls.push(u);
            jobs.push(SegJob {
                idx: job_idx,
                owner: SegOwner::Audio(track_idx),
                name,
                dest,
            });
        }
        planned_audio_tracks.push(RemuxAudioTrack {
            id: format!("audio_{slug}"),
            lang: audio_plan.track.lang,
            name: audio_plan.track.name,
            is_default: audio_plan.track.is_default,
            segments: seg_files,
        });
        planned_audio_metas.push(LocalMediaPlaylistMeta {
            init_map_name: audio_init_map_name,
            media_sequence: audio_plan.media_sequence,
        });
    }
    let subtitle_plans = plan.subtitle_tracks;
    let total_work_units = (jobs.len() + subtitle_plans.len()).max(1);
    let completed_units = Arc::new(AtomicUsize::new(0));
    let bytes_total = Arc::new(AtomicU64::new(0));
    let last_emit = Arc::new(Mutex::new(Instant::now() - Duration::from_secs(1)));

    let mut pending_jobs = Vec::with_capacity(jobs.len());
    for job in jobs {
        if let Ok(meta) = tokio::fs::metadata(&job.dest).await {
            if meta.is_file() && meta.len() > 0 {
                completed_units.fetch_add(1, Ordering::Relaxed);
                bytes_total.fetch_add(meta.len(), Ordering::Relaxed);
                continue;
            }
        }
        if let Some(ref out_dir) = hls_output_dir {
            if let Ok(meta) = tokio::fs::metadata(out_dir.join(&job.name)).await {
                if meta.is_file() && meta.len() > 0 {
                    completed_units.fetch_add(1, Ordering::Relaxed);
                    bytes_total.fetch_add(meta.len(), Ordering::Relaxed);
                    continue;
                }
            }
        }
        pending_jobs.push(job);
    }

    {
        let done = completed_units.load(Ordering::Relaxed);
        rec_task.progress = ((done as f64 / total_work_units as f64) * 95.0).clamp(0.0, 95.0);
        rec_task.bytes_written = bytes_total.load(Ordering::Relaxed);
        rec_task.updated_at = Utc::now().timestamp();
        if *ctrl_rx.borrow() == ControlSignal::Run {
            mgr.persist_existing(rec_task);
        }
    }

    let shared_urls = Arc::new(RwLock::new(initial_urls));
    let shared_referer = Arc::new(RwLock::new(plan.referer));
    let shared_headers = Arc::new(RwLock::new((stream.url.clone(), plan.headers)));
    let refresh_epoch = Arc::new(AtomicUsize::new(0));
    let total_refreshes = Arc::new(AtomicUsize::new(0));
    let refresh_lock = Arc::new(Mutex::new(()));
    let auth_failed = Arc::new(AtomicBool::new(false));
    let auth_error: Arc<Mutex<Option<String>>> = Arc::new(Mutex::new(None));
    let first_error: Arc<Mutex<Option<String>>> = Arc::new(Mutex::new(None));
    let failed_audio_tracks: Arc<Mutex<HashSet<usize>>> = Arc::new(Mutex::new(HashSet::new()));
    let expected_audio_arc = Arc::new(expected_audio);
    let rec_snapshot = Arc::new(Mutex::new(rec_task.clone()));

    // Download master + external subtitles first while provider headers/tokens are fresh.
    let mut downloaded_subtitles: Vec<RemuxSubtitleTrack> = Vec::new();
    if !subtitle_plans.is_empty() {
        let mut used_sub_slugs = HashSet::new();
        let active_referer = shared_referer.read().await.clone();
        let active_headers = shared_headers.read().await.clone();
        let planned_subs: Vec<(String, HlsMediaTrack)> = subtitle_plans
            .into_iter()
            .map(|sub| {
                let slug = make_track_slug(&sub.lang, &sub.name, &mut used_sub_slugs);
                (slug, sub)
            })
            .collect();

        for (slug, sub_track) in planned_subs {
            if let Some(outcome) = is_control_stopped(ctrl_rx) {
                return AnimeAttempt::Done(outcome);
            }
            let id = format!("sub_{slug}");
            let filename = format!("{id}.vtt");
            let dest = stage_dir.join(&filename);
            let existing_len = tokio::fs::metadata(&dest)
                .await
                .ok()
                .filter(|m| m.is_file() && m.len() > 0)
                .map(|m| m.len())
                .or_else(|| {
                    hls_output_dir.as_ref().and_then(|out_dir| {
                        std::fs::metadata(out_dir.join(&filename))
                            .ok()
                            .filter(|m| m.is_file() && m.len() > 0)
                            .map(|m| m.len())
                    })
                });
            if let Some(len) = existing_len {
                bytes_total.fetch_add(len, Ordering::Relaxed);
                downloaded_subtitles.push(RemuxSubtitleTrack {
                    id,
                    lang: sub_track.lang,
                    name: sub_track.name,
                    is_default: sub_track.is_default,
                    forced: sub_track.forced,
                    filename,
                });
            } else {
                let subtitle_headers =
                    media_headers(&active_headers.0, &sub_track.url, &active_headers.1);
                match tokio::select! {
                    res = fetch_and_merge_subtitle_track_with_headers(
                        mgr.client.http_client(),
                        &sub_track,
                        &active_referer,
                        &subtitle_headers,
                    ) => res,
                    _ = wait_for_stop(ctrl_rx) => {
                        return AnimeAttempt::Done(is_control_stopped(ctrl_rx).unwrap_or(DownloadOutcome::Paused));
                    }
                } {
                    Ok(vtt) => {
                        let tmp = dest.with_extension("part");
                        if tokio::fs::write(&tmp, vtt.as_bytes()).await.is_ok()
                            && tokio::fs::rename(&tmp, &dest).await.is_ok()
                        {
                            bytes_total.fetch_add(vtt.len() as u64, Ordering::Relaxed);
                            downloaded_subtitles.push(RemuxSubtitleTrack {
                                id,
                                lang: sub_track.lang,
                                name: sub_track.name,
                                is_default: sub_track.is_default,
                                forced: sub_track.forced,
                                filename,
                            });
                        } else {
                            let _ = tokio::fs::remove_file(&tmp).await;
                        }
                    }
                    Err(e) => {
                        tracing::warn!(
                            "Skipping anime subtitle track '{}' ({}): {e}",
                            sub_track.name,
                            sub_track.lang
                        );
                    }
                }
            }
            let done = completed_units.fetch_add(1, Ordering::Relaxed) + 1;
            let mut r = rec_snapshot.lock().await;
            r.bytes_written = bytes_total.load(Ordering::Relaxed);
            r.progress = ((done as f64 / total_work_units as f64) * 95.0).clamp(1.0, 95.0);
            r.updated_at = Utc::now().timestamp();
            if *ctrl_rx.borrow() == ControlSignal::Run {
                mgr.persist_existing(&r);
            }
        }
    }

    let provider_name = stream.provider.clone();
    let content_id_owned = rec_task.content_id.clone();
    let audio_pref_owned = anime_preferred_audio_lang(&rec_task.audio_lang).to_string();
    let quality_owned = rec_task.quality.clone();
    let ctrl_for_stream = ctrl_rx.clone();
    let mut work = stream::iter(pending_jobs)
        .map(|job| {
            let mgr_c = Arc::clone(mgr);
            let anime_c = Arc::clone(anime);
            let stream_client = mgr.client.stream_client().clone();
            let urls_arc = Arc::clone(&shared_urls);
            let ref_arc = Arc::clone(&shared_referer);
            let hdr_arc = Arc::clone(&shared_headers);
            let epoch_arc = Arc::clone(&refresh_epoch);
            let total_ref_arc = Arc::clone(&total_refreshes);
            let ref_lock = Arc::clone(&refresh_lock);
            let auth_flag = Arc::clone(&auth_failed);
            let auth_err_arc = Arc::clone(&auth_error);
            let first_err = Arc::clone(&first_error);
            let failed_audio = Arc::clone(&failed_audio_tracks);
            let expected_audio = Arc::clone(&expected_audio_arc);
            let completed = Arc::clone(&completed_units);
            let bytes = Arc::clone(&bytes_total);
            let last_emit = Arc::clone(&last_emit);
            let rec_arc = Arc::clone(&rec_snapshot);
            let db = Arc::clone(&mgr.db);
            let events = Arc::clone(&mgr.events);
            let prov_name = provider_name.clone();
            let content_id = content_id_owned.clone();
            let audio_pref = audio_pref_owned.clone();
            let quality = quality_owned.clone();
            let mut ctrl = ctrl_for_stream.clone();

            async move {
                if *ctrl.borrow() != ControlSignal::Run {
                    return;
                }
                if auth_flag.load(Ordering::Acquire) || first_err.lock().await.is_some() {
                    return;
                }
                if let SegOwner::Audio(track_idx) = job.owner {
                    if failed_audio.lock().await.contains(&track_idx) {
                        completed.fetch_add(1, Ordering::Relaxed);
                        return;
                    }
                }

                let mut last_seg_err = String::new();
                let mut io_attempts = 0usize;
                while io_attempts < 3 {
                    if *ctrl.borrow() != ControlSignal::Run
                        || auth_flag.load(Ordering::Acquire)
                        || first_err.lock().await.is_some()
                    {
                        return;
                    }
                    let epoch_before = epoch_arc.load(Ordering::Acquire);
                    let seg_url = urls_arc
                        .read()
                        .await
                        .get(job.idx)
                        .cloned()
                        .unwrap_or_default();
                    if seg_url.is_empty() {
                        if let SegOwner::Audio(track_idx) = job.owner {
                            failed_audio.lock().await.insert(track_idx);
                            completed.fetch_add(1, Ordering::Relaxed);
                        }
                        return;
                    }
                    let referer = ref_arc.read().await.clone();
                    let headers = { let h = hdr_arc.read().await; media_headers(&h.0, &seg_url, &h.1) };

                    match fetch_segment_to_file_with_headers(
                        &stream_client,
                        &seg_url,
                        &referer,
                        &headers,
                        &job.dest,
                    )
                    .await
                    {
                        Ok(sz) => {
                            let done = completed.fetch_add(1, Ordering::Relaxed) + 1;
                            let total_b = bytes.fetch_add(sz, Ordering::Relaxed) + sz;
                            let mut guard = last_emit.lock().await;
                            if done == total_work_units
                                || guard.elapsed() >= Duration::from_millis(250)
                            {
                                *guard = Instant::now();
                                drop(guard);
                                let mut r = rec_arc.lock().await;
                                r.progress = ((done as f64 / total_work_units as f64) * 95.0)
                                    .clamp(1.0, 95.0);
                                r.bytes_written = total_b;
                                r.updated_at = Utc::now().timestamp();
                                if *ctrl.borrow() == ControlSignal::Run
                                    && db.update_download_if_exists(&r).unwrap_or(false)
                                {
                                    emit_typed(events.as_ref(), "download-updated", &*r);
                                }
                            }
                            return;
                        }
                        Err(FetchErr::TokenExpired(code)) => {
                            let mut refreshed = false;
                            {
                                let _guard = ref_lock.lock().await;
                                if *ctrl.borrow() != ControlSignal::Run
                                    || auth_flag.load(Ordering::Acquire)
                                    || first_err.lock().await.is_some()
                                {
                                    return;
                                }
                                if epoch_arc.load(Ordering::Acquire) != epoch_before {
                                    refreshed = true;
                                } else if total_ref_arc.load(Ordering::Relaxed)
                                    < MAX_ANIME_TOKEN_REFRESHES
                                {
                                    total_ref_arc.fetch_add(1, Ordering::Relaxed);
                                    let refresh_res = tokio::select! {
                                        res = anime_c.resolve_provider(&prov_name, &content_id) => res,
                                        _ = wait_for_stop(&mut ctrl) => return,
                                    };
                                    if let Ok((_m, fresh_stream)) = refresh_res {
                                        if let Ok(fresh_plan) =
                                            resolve_anime_hls_plan(&mgr_c, &fresh_stream, &audio_pref, &quality).await
                                        {
                                            if let Ok((combined, dropped_audio)) =
                                                merge_refreshed_segment_urls_with_maps(
                                                    fresh_plan.video_init_map_url,
                                                    fresh_plan.video_segs,
                                                    fresh_plan.audio_tracks,
                                                    video_has_init_map,
                                                    expected_video_count,
                                                    &expected_audio,
                                                )
                                            {
                                                if !dropped_audio.is_empty() {
                                                    let mut fg = failed_audio.lock().await;
                                                    for idx in dropped_audio {
                                                        fg.insert(idx);
                                                    }
                                                }
                                                *urls_arc.write().await = combined;
                                                *ref_arc.write().await = fresh_plan.referer;
                                                *hdr_arc.write().await = (fresh_stream.url, fresh_plan.headers);
                                                epoch_arc.fetch_add(1, Ordering::Release);
                                                refreshed = true;
                                            }
                                        }
                                    }
                                }
                            }
                            if !refreshed {
                                let mut g = auth_err_arc.lock().await;
                                if g.is_none() {
                                    *g = Some(format!(
                                        "Source '{prov_name}' rejected download (HTTP {code}). Try another source."
                                    ));
                                }
                                auth_flag.store(true, Ordering::Release);
                                return;
                            }
                            tokio::time::sleep(Duration::from_millis(200)).await;
                        }
                        Err(FetchErr::Other(e)) => {
                            last_seg_err = e;
                            io_attempts += 1;
                            if io_attempts < 3 {
                                tokio::time::sleep(Duration::from_millis(250 * io_attempts as u64))
                                    .await;
                            }
                        }
                    }
                }

                match job.owner {
                    SegOwner::Video => {
                        let mut g = first_err.lock().await;
                        if g.is_none() {
                            *g = Some(last_seg_err);
                        }
                    }
                    SegOwner::Audio(track_idx) => {
                        tracing::warn!(
                            "Anime audio track #{track_idx} segment '{}' failed ({last_seg_err})",
                            job.name
                        );
                        failed_audio.lock().await.insert(track_idx);
                        completed.fetch_add(1, Ordering::Relaxed);
                    }
                }
            }
        })
        .buffer_unordered(PARALLEL_SEGMENTS_PER_DOWNLOAD);

    loop {
        tokio::select! {
            item = work.next() => {
                if item.is_none() {
                    break;
                }
            }
            _ = wait_for_stop(ctrl_rx) => break,
        }
    }
    drop(work);

    {
        let r = rec_snapshot.lock().await;
        rec_task.progress = r.progress;
        rec_task.bytes_written = r.bytes_written;
    }

    if let Some(outcome) = is_control_stopped(ctrl_rx) {
        return AnimeAttempt::Done(outcome);
    }

    if let Some(err) = auth_error.lock().await.clone() {
        return AnimeAttempt::Retryable(err);
    }
    if let Some(err) = first_error.lock().await.clone() {
        return AnimeAttempt::Retryable(format!(
            "Source '{provider_name}' segment download failed: {err}"
        ));
    }

    let failed_audio_set = failed_audio_tracks.lock().await.clone();
    let mut surviving_audio_tracks: Vec<RemuxAudioTrack> = planned_audio_tracks
        .into_iter()
        .enumerate()
        .filter(|(idx, _)| !failed_audio_set.contains(idx))
        .map(|(_, track)| track)
        .collect();
    if had_separate_audio && surviving_audio_tracks.is_empty() {
        return AnimeAttempt::Retryable(format!(
            "Source '{provider_name}' audio tracks failed to download."
        ));
    }
    if !surviving_audio_tracks.is_empty() && !surviving_audio_tracks.iter().any(|t| t.is_default) {
        surviving_audio_tracks[0].is_default = true;
    }

    rec_task.progress = 96.0;
    rec_task.bytes_written = bytes_total.load(Ordering::Relaxed);
    rec_task.updated_at = Utc::now().timestamp();
    mgr.persist_existing(rec_task);

    let req = RemuxRequest {
        download_id: &rec_task.id,
        stage_dir,
        video_segments: &video_files,
        audio_tracks: &surviving_audio_tracks,
        subtitle_tracks: &downloaded_subtitles,
        output_path: Path::new(&rec_task.file_path),
    };

    let surviving_audio_metas = planned_audio_metas
        .into_iter()
        .enumerate()
        .filter(|(idx, _)| !failed_audio_set.contains(idx))
        .map(|(_, meta)| meta)
        .collect();
    let media_meta = RemuxMediaMeta {
        video: LocalMediaPlaylistMeta {
            init_map_name: video_init_map_name,
            media_sequence: video_media_sequence,
        },
        audio: surviving_audio_metas,
    };

    match mgr.remuxer.remux_with_meta(req, &media_meta, ctrl_rx).await {
        RemuxOutcome::Completed {
            final_path,
            audio_tracks,
            subtitle_tracks,
        } => AnimeAttempt::Done(DownloadOutcome::Completed {
            final_path,
            audio_tracks,
            subtitle_tracks,
        }),
        RemuxOutcome::Paused => AnimeAttempt::Done(DownloadOutcome::Paused),
        RemuxOutcome::Cancelled => AnimeAttempt::Done(DownloadOutcome::Cancelled),
        RemuxOutcome::Failed(err) => AnimeAttempt::Done(DownloadOutcome::Failed(err)),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use axum::http::{HeaderMap, StatusCode};
    use axum::response::{IntoResponse, Response};
    use axum::routing::get;
    use axum::Router;
    use uuid::Uuid;

    use crate::anime::http::build_http_client;
    use crate::anime::metadata::AniListClient;
    use crate::anime::providers::{AnimeProvider, BoxFuture};
    use crate::anime::types::{AnimeError, AudioEdition, Media, SkipRanges};
    use crate::db::AppDb;
    use crate::downloader::{needs_otp_verification, EnqueueDownloadRequest, NoRemuxHlsRemuxer};
    use crate::events::{EventSink, NoopEventSink};
    use crate::netmirror::NetMirrorClient;

    struct StubAnimeProvider {
        name: &'static str,
        supports_dub: bool,
        stream: AnimeStream,
    }

    impl AnimeProvider for StubAnimeProvider {
        fn name(&self) -> &str {
            self.name
        }

        fn label(&self) -> &str {
            self.name
        }

        fn supports_dub(&self) -> bool {
            self.supports_dub
        }

        fn resolve<'a>(
            &'a self,
            _media: &'a Media,
            _episode: i32,
            _audio: AudioEdition,
        ) -> BoxFuture<'a, Result<AnimeStream, AnimeError>> {
            let s = self.stream.clone();
            Box::pin(async move { Ok(s) })
        }
    }

    async fn setup_mgr(
        tmp: &Path,
        providers: Vec<Arc<dyn AnimeProvider>>,
        enable_anime: bool,
    ) -> (Arc<AppDb>, Arc<DownloadManager>) {
        let dl_dir = tmp.join("downloads");
        std::fs::create_dir_all(&dl_dir).unwrap();
        let db = Arc::new(
            AppDb::open_in_memory()
                .unwrap()
                .with_default_download_dir(dl_dir.to_string_lossy().to_string()),
        );
        let client = Arc::new(NetMirrorClient::new());
        let images = Arc::new(crate::cache::ImageCache::new(
            tmp.join("imgs"),
            client.stream_client().clone(),
        ));
        let proxy = crate::proxy::start_proxy_server(Arc::clone(&client), Arc::clone(&db), images)
            .await
            .unwrap();
        let events: Arc<dyn EventSink> = Arc::new(NoopEventSink);

        let mut media = Media {
            id: 21,
            episodes: Some(12),
            status: Some("FINISHED".into()),
            ..Default::default()
        };
        media.title.english = Some("One Piece".into());
        let metadata = Arc::new(AniListClient::new(
            "http://127.0.0.1:1/unused",
            build_http_client(),
        ));
        metadata.remember(&[media]);
        let anime = Arc::new(AnimeService {
            metadata,
            prefix_search: None,
            episode_metadata: None,
            skip_client: None,
            providers,
            http: build_http_client(),
            timeout: Some(Duration::from_secs(5)),
            concurrent: false,
            race: Default::default(),
        });

        let mut mgr = DownloadManager::new(
            Arc::clone(&db),
            client,
            proxy,
            Arc::new(NoRemuxHlsRemuxer),
            events,
        );
        if enable_anime {
            mgr = mgr.with_anime(anime);
        }
        (db, Arc::new(mgr))
    }

    async fn wait_terminal(db: &AppDb, id: &str) -> DownloadRecord {
        for _ in 0..200 {
            let rec = db.get_download(id).unwrap().unwrap();
            if !matches!(rec.status.as_str(), "queued" | "downloading") {
                return rec;
            }
            tokio::time::sleep(Duration::from_millis(25)).await;
        }
        panic!("timed out waiting for download {id}");
    }

    fn anime_req(content_id: &str, provider: Option<&str>) -> EnqueueDownloadRequest {
        EnqueueDownloadRequest {
            ott: "anime".into(),
            title_id: "21".into(),
            content_id: content_id.into(),
            title: "One Piece".into(),
            ep_label: "S1 E1".into(),
            poster: String::new(),
            quality: "best".into(),
            audio_lang: "sub".into(),
            duration_hint_sec: 1440.0,
            provider: provider.map(ToString::to_string),
            exclude_providers: Vec::new(),
        }
    }

    #[tokio::test]
    async fn desktop_mode_without_anime_still_requires_token_and_skips_anime() {
        let tmp = std::env::temp_dir().join(format!("mirror-anime-desk-{}", Uuid::new_v4()));
        let (db, mgr) = setup_mgr(&tmp, Vec::new(), false).await;

        let err = mgr.enqueue(anime_req("21:sub:1", None)).await.unwrap_err();
        assert_eq!(err, "NO_TOKEN");

        db.set_token("tok").unwrap();
        let skipped = mgr
            .enqueue_batch(vec![anime_req("21:sub:1", None)])
            .await
            .unwrap();
        assert!(skipped.is_empty());

        let _ = std::fs::remove_dir_all(&tmp);
    }

    #[tokio::test]
    async fn keyless_anime_hls_sends_headers_saves_ass_subs_and_keeps_sub_dub_separate() {
        let check_headers = |headers: &HeaderMap| -> bool {
            headers.get("authorization").and_then(|v| v.to_str().ok())
                == Some("Bearer anime-secret")
                && headers.get("referer").and_then(|v| v.to_str().ok())
                    == Some("https://provider.example/")
        };

        let app = Router::new()
            .route(
                "/sub/master.m3u8",
                get(move |h: HeaderMap| async move {
                    if !check_headers(&h) {
                        return (StatusCode::FORBIDDEN, "bad headers").into_response();
                    }
                    "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1200000\nvideo.m3u8\n".into_response()
                }),
            )
            .route(
                "/sub/video.m3u8",
                get(move |h: HeaderMap| async move {
                    if !check_headers(&h) {
                        return (StatusCode::FORBIDDEN, "bad headers").into_response();
                    }
                    "#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:5.0,\nv0.m4s\n#EXT-X-ENDLIST\n".into_response()
                }),
            )
            .route(
                "/sub/init.mp4",
                get(|| async { "INIT" }),
            )
            .route(
                "/sub/v0.m4s",
                get(move |h: HeaderMap| async move {
                    if !check_headers(&h) {
                        return (StatusCode::FORBIDDEN, "bad headers").into_response();
                    }
                    b"SUB_VIDEO_SEG".as_slice().into_response()
                }),
            )
            .route(
                "/sub/en.ass",
                get(move |h: HeaderMap| async move {
                    if !check_headers(&h) {
                        return (StatusCode::FORBIDDEN, "bad headers").into_response();
                    }
                    "[Script Info]\n[Events]\nDialogue: 0,0:00:01.00,0:00:03.50,Default,,0,0,0,,{\\i1}Sub line{\\i0}\n".into_response()
                }),
            );

        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        tokio::spawn(async move {
            let _ = axum::serve(listener, app).await;
        });

        let mut hdrs = HashMap::new();
        hdrs.insert("Authorization".into(), "Bearer anime-secret".into());
        let provider = Arc::new(StubAnimeProvider {
            name: "stub-hls",
            supports_dub: true,
            stream: AnimeStream {
                url: format!("http://127.0.0.1:{port}/sub/master.m3u8"),
                referer: "https://provider.example/".into(),
                headers: hdrs,
                mime_type: MIME_HLS.into(),
                subtitles: vec![AnimeSubtitle {
                    url: format!("http://127.0.0.1:{port}/sub/en.ass"),
                    label: "English".into(),
                    language: "en".into(),
                    mime_type: "text/x-ssa".into(),
                    default: true,
                }],
                skip_ranges: SkipRanges::default(),
                chapter_url: None,
                provider: String::new(),
                failed_providers: Vec::new(),
            },
        });

        let tmp = std::env::temp_dir().join(format!("mirror-anime-hls-{}", Uuid::new_v4()));
        let (db, mgr) = setup_mgr(&tmp, vec![provider], true).await;

        let sub_dl = mgr.enqueue(anime_req("21:sub:1", None)).await.unwrap();
        let dub_dl = mgr.enqueue(anime_req("21:dub:1", None)).await.unwrap();
        assert_ne!(sub_dl.id, dub_dl.id);
        assert_eq!(sub_dl.audio_lang, "sub");
        assert_eq!(dub_dl.audio_lang, "dub");
        assert!(sub_dl.file_path.contains("(sub)"));
        assert!(dub_dl.file_path.contains("(dub)"));

        let sub_done = wait_terminal(&db, &sub_dl.id).await;
        let dub_done = wait_terminal(&db, &dub_dl.id).await;
        assert_eq!(sub_done.status, "completed", "err={}", sub_done.error);
        assert_eq!(dub_done.status, "completed", "err={}", dub_done.error);
        assert!(sub_done.file_exists && dub_done.file_exists);
        assert_eq!(sub_done.subtitle_tracks.len(), 1);
        assert!(sub_done.subtitle_tracks[0].is_default);

        let sub_dir = Path::new(&sub_done.file_path).parent().unwrap();
        let video = std::fs::read_to_string(sub_dir.join("video.m3u8")).unwrap();
        assert!(video.contains("#EXT-X-MAP:URI=\"v_init.mp4\""));
        assert_eq!(std::fs::read(sub_dir.join("v_init.mp4")).unwrap(), b"INIT");
        assert!(sub_dir.join("v_00000.m4s").exists());
        assert!(!sub_dir.join(ANIME_META_FILENAME).exists());
        let vtt =
            std::fs::read_to_string(sub_dir.join(&sub_done.subtitle_tracks[0].file_path)).unwrap();
        assert!(vtt.starts_with("WEBVTT\n\n"));
        assert!(vtt.contains("00:00:01.000 --> 00:00:03.500\nSub line"));

        // Deleting sub must not affect dub.
        mgr.delete(&sub_done.id, true).await.unwrap();
        assert!(!Path::new(&sub_done.file_path).exists());
        assert!(Path::new(&dub_done.file_path).exists());

        let _ = std::fs::remove_dir_all(&tmp);
    }

    #[tokio::test]
    async fn encrypted_hls_falls_back_in_auto_and_fails_cleanly_when_pinned() {
        let app = Router::new()
            .route(
                "/enc.m3u8",
                get(|| async {
                    "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n#EXTINF:5.0,\nv0.ts\n#EXT-X-ENDLIST\n"
                }),
            )
            .route(
                "/ok.m3u8",
                get(|| async { "#EXTM3U\n#EXTINF:5.0,\nv0.ts\n#EXT-X-ENDLIST\n" }),
            )
            .route("/v0.ts", get(|| async { b"CLEAR_SEG".as_slice() }));

        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        tokio::spawn(async move {
            let _ = axum::serve(listener, app).await;
        });

        let enc = Arc::new(StubAnimeProvider {
            name: "enc-src",
            supports_dub: false,
            stream: AnimeStream {
                url: format!("http://127.0.0.1:{port}/enc.m3u8"),
                referer: String::new(),
                headers: HashMap::new(),
                mime_type: MIME_HLS.into(),
                subtitles: Vec::new(),
                skip_ranges: SkipRanges::default(),
                chapter_url: None,
                provider: String::new(),
                failed_providers: Vec::new(),
            },
        });
        let ok = Arc::new(StubAnimeProvider {
            name: "ok-src",
            supports_dub: false,
            stream: AnimeStream {
                url: format!("http://127.0.0.1:{port}/ok.m3u8"),
                referer: String::new(),
                headers: HashMap::new(),
                mime_type: MIME_HLS.into(),
                subtitles: Vec::new(),
                skip_ranges: SkipRanges::default(),
                chapter_url: None,
                provider: String::new(),
                failed_providers: Vec::new(),
            },
        });

        let tmp = std::env::temp_dir().join(format!("mirror-anime-enc-{}", Uuid::new_v4()));
        let (db, mgr) = setup_mgr(&tmp, vec![enc, ok], true).await;

        let auto_dl = mgr.enqueue(anime_req("21:sub:1", None)).await.unwrap();
        let auto_done = wait_terminal(&db, &auto_dl.id).await;
        assert_eq!(auto_done.status, "completed", "err={}", auto_done.error);
        assert!(auto_done.file_exists);

        let pinned_dl = mgr
            .enqueue(anime_req("21:sub:2", Some("enc-src")))
            .await
            .unwrap();
        let pinned_done = wait_terminal(&db, &pinned_dl.id).await;
        assert_eq!(pinned_done.status, "failed");
        assert!(!pinned_done.file_exists);
        assert!(pinned_done.error.contains("encrypted or unsupported"));
        assert!(!needs_otp_verification(&pinned_done));

        let _ = std::fs::remove_dir_all(&tmp);
    }

    #[test]
    fn provider_credentials_stay_on_source_origin() {
        let h = HashMap::from([
            ("Authorization".into(), "private".into()),
            ("Range".into(), "bad".into()),
        ]);
        assert_eq!(
            media_headers("https://a.test", "https://a.test/foo", &h).len(),
            1
        );
        assert!(media_headers("https://a.test", "https://b.test/foo", &h).is_empty());
    }

    #[test]
    fn only_complete_matching_ranges_can_finish_mp4() {
        assert_eq!(complete_range("bytes 6-15/16", 6), Some(16));
        assert_eq!(complete_range("bytes 6-15/16", 0), None);
        assert_eq!(complete_range("bytes 0-5/16", 0), None);
        assert_eq!(complete_range("bytes 6-15/*", 6), None);
    }

    #[tokio::test]
    async fn direct_mp4_download_supports_headers_range_resume_sidecar_subs_and_rejects_html() {
        let payload = b"0123456789ABCDEF";
        let app = Router::new()
            .route(
                "/video.mp4",
                get(move |headers: HeaderMap| async move {
                    if headers.get("x-anime").and_then(|v| v.to_str().ok()) != Some("ok") {
                        return (StatusCode::FORBIDDEN, "forbidden").into_response();
                    }
                    if let Some(range) = headers.get("range").and_then(|v| v.to_str().ok()) {
                        if range == "bytes=6-" {
                            return Response::builder()
                                .status(StatusCode::PARTIAL_CONTENT)
                                .header("content-type", "video/mp4")
                                .header("content-range", format!("bytes 6-15/{}", payload.len()))
                                .body(axum::body::Body::from(&payload[6..]))
                                .unwrap();
                        }
                    }
                    (
                        StatusCode::OK,
                        [("content-type", "video/mp4")],
                        payload.as_slice(),
                    )
                        .into_response()
                }),
            )
            .route(
                "/bad.mp4",
                get(|| async {
                    (
                        StatusCode::OK,
                        [("content-type", "text/html")],
                        "<html>err</html>",
                    )
                }),
            )
            .route(
                "/sub.srt",
                get(|| async { "1\n00:00:01,000 --> 00:00:02,000\nMP4 sub cue\n" }),
            );

        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        tokio::spawn(async move {
            let _ = axum::serve(listener, app).await;
        });

        let mut hdrs = HashMap::new();
        hdrs.insert("X-Anime".into(), "ok".into());
        let mp4 = Arc::new(StubAnimeProvider {
            name: "mp4-src",
            supports_dub: true,
            stream: AnimeStream {
                url: format!("http://127.0.0.1:{port}/video.mp4"),
                referer: "https://mp4.example/".into(),
                headers: hdrs,
                mime_type: MIME_MP4.into(),
                subtitles: vec![AnimeSubtitle {
                    url: format!("http://127.0.0.1:{port}/sub.srt"),
                    label: "English".into(),
                    language: "en".into(),
                    mime_type: "application/x-subrip".into(),
                    default: true,
                }],
                skip_ranges: SkipRanges::default(),
                chapter_url: None,
                provider: String::new(),
                failed_providers: Vec::new(),
            },
        });
        let bad = Arc::new(StubAnimeProvider {
            name: "bad-html",
            supports_dub: false,
            stream: AnimeStream {
                url: format!("http://127.0.0.1:{port}/bad.mp4"),
                referer: String::new(),
                headers: HashMap::new(),
                mime_type: MIME_MP4.into(),
                subtitles: Vec::new(),
                skip_ranges: SkipRanges::default(),
                chapter_url: None,
                provider: String::new(),
                failed_providers: Vec::new(),
            },
        });

        let tmp = std::env::temp_dir().join(format!("mirror-anime-mp4-{}", Uuid::new_v4()));
        let (db, mgr) = setup_mgr(&tmp, vec![bad, mp4], true).await;

        let dl = mgr.enqueue(anime_req("21:sub:1", None)).await.unwrap();
        let done = wait_terminal(&db, &dl.id).await;
        assert_eq!(done.status, "completed", "err={}", done.error);
        assert!(done.file_path.ends_with(".mp4"), "path={}", done.file_path);
        assert_eq!(std::fs::read(&done.file_path).unwrap(), payload);
        assert_eq!(done.subtitle_tracks.len(), 1);
        let subs_dir = sidecar_subs_dir_for(&done.file_path, &done.id);
        let sub_text =
            std::fs::read_to_string(subs_dir.join(&done.subtitle_tracks[0].file_path)).unwrap();
        assert!(sub_text.contains("MP4 sub cue"));

        // Verify HTTP Range resume appends cleanly from a partial part file.
        let stage_res = tmp.join("downloads").join(".mirror-tmp").join("dl-range");
        std::fs::create_dir_all(&stage_res).unwrap();
        std::fs::write(stage_res.join("video.mp4.part"), &payload[..6]).unwrap();
        std::fs::write(
            stage_res.join(".mp4-source"),
            source_id(&format!("http://127.0.0.1:{port}/video.mp4")),
        )
        .unwrap();
        let paused_path = tmp
            .join("downloads")
            .join("One Piece - S1 E1 (sub) [dl-ran]")
            .join("master.m3u8");
        db.upsert_download(&DownloadRecord {
            id: "dl-range".into(),
            ott: "anime".into(),
            title_id: "21".into(),
            content_id: "21:sub:2".into(),
            title: "One Piece".into(),
            ep_label: "S1 E2".into(),
            poster: String::new(),
            quality: "best".into(),
            audio_lang: "sub".into(),
            status: "paused".into(),
            progress: 30.0,
            bytes_written: 6,
            file_path: paused_path.to_string_lossy().to_string(),
            file_exists: false,
            error: String::new(),
            created_at: 2,
            updated_at: 2,
            audio_tracks: Vec::new(),
            subtitle_tracks: Vec::new(),
        })
        .unwrap();
        write_anime_meta(
            &stage_res,
            &AnimeDownloadMeta {
                requested_provider: Some("mp4-src".into()),
                resolved_provider: Some("mp4-src".into()),
                exclude_providers: Vec::new(),
            },
        );
        mgr.resume("dl-range").await.unwrap();
        let range_done = wait_terminal(&db, "dl-range").await;
        assert_eq!(range_done.status, "completed", "err={}", range_done.error);
        assert_eq!(std::fs::read(&range_done.file_path).unwrap(), payload);

        let _ = std::fs::remove_dir_all(&tmp);
    }

    #[tokio::test]
    async fn anime_http_403_never_flags_otp_verification() {
        let app = Router::new().route(
            "/deny.m3u8",
            get(|| async { (StatusCode::FORBIDDEN, "forbidden") }),
        );
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        tokio::spawn(async move {
            let _ = axum::serve(listener, app).await;
        });

        let deny = Arc::new(StubAnimeProvider {
            name: "deny-src",
            supports_dub: false,
            stream: AnimeStream {
                url: format!("http://127.0.0.1:{port}/deny.m3u8"),
                referer: String::new(),
                headers: HashMap::new(),
                mime_type: MIME_HLS.into(),
                subtitles: Vec::new(),
                skip_ranges: SkipRanges::default(),
                chapter_url: None,
                provider: String::new(),
                failed_providers: Vec::new(),
            },
        });

        let tmp = std::env::temp_dir().join(format!("mirror-anime-403-{}", Uuid::new_v4()));
        let (db, mgr) = setup_mgr(&tmp, vec![deny], true).await;

        let dl = mgr
            .enqueue(anime_req("21:sub:1", Some("deny-src")))
            .await
            .unwrap();
        let done = wait_terminal(&db, &dl.id).await;
        assert_eq!(done.status, "failed");
        assert!(done.error.contains("HTTP 403"));
        assert!(!done.error.to_ascii_lowercase().contains("session expired"));
        assert!(!needs_otp_verification(&done));

        let _ = std::fs::remove_dir_all(&tmp);
    }

    #[tokio::test]
    async fn test_anime_hls_download_honors_quality_and_audio_edition() {
        use axum::http::StatusCode;
        use axum::routing::get;
        use axum::Router;
        use std::sync::atomic::AtomicUsize;

        let hits_720 = Arc::new(AtomicUsize::new(0));
        let hits_720_c = Arc::clone(&hits_720);
        let hits_1080 = Arc::new(AtomicUsize::new(0));
        let hits_1080_c = Arc::clone(&hits_1080);

        let app = Router::new()
            .route(
                "/master.m3u8",
                get(|| async {
                    "#EXTM3U\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",LANGUAGE=\"eng\",NAME=\"English\",DEFAULT=YES,URI=\"audio_en.m3u8\"\n\
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",LANGUAGE=\"jpn\",NAME=\"Japanese\",DEFAULT=NO,URI=\"audio_ja.m3u8\"\n\
#EXT-X-STREAM-INF:BANDWIDTH=600000,AUDIO=\"aac\",RESOLUTION=854x480\n\
480p.m3u8\n\
#EXT-X-STREAM-INF:BANDWIDTH=1200000,AUDIO=\"aac\",RESOLUTION=1280x720\n\
720p.m3u8\n\
#EXT-X-STREAM-INF:BANDWIDTH=2800000,AUDIO=\"aac\",RESOLUTION=1920x1080\n\
1080p.m3u8\n"
                }),
            )
            .route(
                "/480p.m3u8",
                get(|| async { "#EXTM3U\n#EXTINF:4.0,\nv480.ts\n#EXT-X-ENDLIST\n" }),
            )
            .route(
                "/720p.m3u8",
                get(|| async { "#EXTM3U\n#EXTINF:4.0,\nv720.ts\n#EXT-X-ENDLIST\n" }),
            )
            .route(
                "/1080p.m3u8",
                get(|| async { "#EXTM3U\n#EXTINF:4.0,\nv1080.ts\n#EXT-X-ENDLIST\n" }),
            )
            .route(
                "/audio_en.m3u8",
                get(|| async { "#EXTM3U\n#EXTINF:4.0,\naen.ts\n#EXT-X-ENDLIST\n" }),
            )
            .route(
                "/audio_ja.m3u8",
                get(|| async { "#EXTM3U\n#EXTINF:4.0,\naja.ts\n#EXT-X-ENDLIST\n" }),
            )
            .route(
                "/v720.ts",
                get(move || {
                    let hits = Arc::clone(&hits_720_c);
                    async move {
                        let n = hits.fetch_add(1, Ordering::Relaxed);
                        if n == 0 {
                            (StatusCode::FORBIDDEN, "expired")
                        } else {
                            (StatusCode::OK, "ANIME720")
                        }
                    }
                }),
            )
            .route(
                "/v1080.ts",
                get(move || {
                    let hits = Arc::clone(&hits_1080_c);
                    async move {
                        hits.fetch_add(1, Ordering::Relaxed);
                        (StatusCode::OK, "ANIME1080")
                    }
                }),
            )
            .route("/v480.ts", get(|| async { "ANIME480" }))
            .route("/aen.ts", get(|| async { "AEN" }))
            .route("/aja.ts", get(|| async { "AJA" }));

        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        tokio::spawn(async move {
            let _ = axum::serve(listener, app).await;
        });

        let provider = Arc::new(StubAnimeProvider {
            name: "stub-q",
            supports_dub: true,
            stream: AnimeStream {
                url: format!("http://127.0.0.1:{port}/master.m3u8"),
                referer: String::new(),
                headers: HashMap::new(),
                mime_type: MIME_HLS.into(),
                subtitles: Vec::new(),
                skip_ranges: SkipRanges::default(),
                chapter_url: None,
                provider: String::new(),
                failed_providers: Vec::new(),
            },
        });

        let tmp = std::env::temp_dir().join(format!("mirror-anime-q-{}", Uuid::new_v4()));
        let (db, mgr) = setup_mgr(&tmp, vec![provider], true).await;

        let mut req = anime_req("21:sub:1", Some("stub-q"));
        req.quality = "720p".into();
        let dl = mgr.enqueue(req).await.unwrap();
        let done = wait_terminal(&db, &dl.id).await;
        assert_eq!(done.status, "completed", "err={}", done.error);
        assert!(hits_720.load(Ordering::Relaxed) >= 2);
        assert_eq!(hits_1080.load(Ordering::Relaxed), 0);
        let out_dir = Path::new(&done.file_path).parent().unwrap();
        assert_eq!(std::fs::read(out_dir.join("v_00000.ts")).unwrap(), b"ANIME720");
        assert_eq!(done.audio_tracks[0].lang, "jpn");
        assert!(done.audio_tracks[0].is_default);

        // Best preserves highest tier and dub prefers English
        let stream = AnimeStream {
            url: format!("http://127.0.0.1:{port}/master.m3u8"),
            referer: String::new(),
            headers: HashMap::new(),
            mime_type: MIME_HLS.into(),
            subtitles: Vec::new(),
            skip_ranges: SkipRanges::default(),
            chapter_url: None,
            provider: "stub-q".into(),
            failed_providers: Vec::new(),
        };
        let best_plan = resolve_anime_hls_plan(
            &mgr,
            &stream,
            anime_preferred_audio_lang("dub"),
            "best",
        )
        .await
        .unwrap();
        assert!(best_plan.video_segs[0].1.ends_with("/v1080.ts"));
        assert_eq!(best_plan.audio_tracks[0].track.lang, "eng");
        assert!(best_plan.audio_tracks[0].track.is_default);

        let _ = std::fs::remove_dir_all(&tmp);
    }
}
