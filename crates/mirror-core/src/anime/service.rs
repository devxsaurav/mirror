use std::collections::{HashMap, HashSet};
use std::sync::Arc;
use std::time::Duration;

use reqwest::{Client, Method};
use tokio::task::JoinSet;

use crate::netmirror::{DetailFact, EpisodePage, Home, Lang, SearchItem, Season, SeasonEdition, TitleDetail};

use super::episodes::{apply_episode_metadata, build_episode_page, EpisodeMetadataClient};
use super::http::{build_http_client, request_bytes_timeout};
use super::mal::MalBatchMapResponse;
use super::matching::plain;
use super::metadata::{AniListClient, KitsuPrefixSearch};
use super::providers::{
    AniKotoApiProvider, AnimeProvider, ReAnimeProvider, ReferenceKind, ReferenceProvider,
    ScraperKind, ScraperProvider,
};
use super::skip::{parse_chapter_ranges, SkipClient};
use super::types::{
    format_score, parse_episode_id, parse_season_id, parse_title_id, valid_url, AnimeConfig,
    AnimeError, AnimeProviderInfo, AnimeStream, AudioEdition, Media, SkipRanges, MIME_HLS,
    MIME_MP4,
};

const DEFAULT_CONCURRENT_TIMEOUT: Duration = Duration::from_secs(40);
const DEFAULT_SEQUENTIAL_TIMEOUT: Duration = Duration::from_secs(12);

/// Keyless anime catalog, metadata, stream resolution, and skip-time service.
/// Keeps AniList identities strictly isolated from replaceable stream adapters.
pub struct AnimeService {
    pub race: Arc<super::race::RaceState>,
    pub metadata: Arc<AniListClient>,
    pub prefix_search: Option<Arc<KitsuPrefixSearch>>,
    pub episode_metadata: Option<Arc<EpisodeMetadataClient>>,
    pub skip_client: Option<Arc<SkipClient>>,
    pub providers: Vec<Arc<dyn AnimeProvider>>,
    pub http: Client,
    pub timeout: Option<Duration>,
    pub concurrent: bool,
    pub offer_cache: super::offers::OfferCache,
}

impl Default for AnimeService {
    fn default() -> Self {
        Self::new(AnimeConfig::default())
    }
}

impl AnimeService {
    /// Share the same short-lived media cache with playback and offline transfers.
    pub fn for_client(client: &crate::netmirror::NetMirrorClient) -> Self {
        Self {
            race: Arc::new(super::race::RaceState::with_cache(
                client.anime_cache.clone(),
            )),
            ..Self::default()
        }
    }

    pub fn new(config: AnimeConfig) -> Self {
        let http = build_http_client();
        let metadata = Arc::new(AniListClient::new(config.anilist_url, http.clone()));
        let prefix_search = (!config.search_url.trim().is_empty())
            .then(|| Arc::new(KitsuPrefixSearch::new(config.search_url, http.clone())));
        let episode_metadata = (!config.episodes_url.trim().is_empty())
            .then(|| Arc::new(EpisodeMetadataClient::new(config.episodes_url, http.clone())));
        let skip_client = Some(Arc::new(SkipClient::new(config.aniskip_url, http.clone())));

        let mut providers: Vec<Arc<dyn AnimeProvider>> = vec![
            Arc::new(ReAnimeProvider::direct("https://api.hiyori.tv", "miruro", "Miruro", http.clone())),
            Arc::new(ReAnimeProvider::direct("https://anivexa-api-nine.vercel.app", "animepahe", "AnimePahe", http.clone())),
            Arc::new(ReAnimeProvider::direct("https://anivexa-api-nine.vercel.app", "allmanga", "AllManga", http.clone())),
            Arc::new(ReAnimeProvider::new(config.reanime_url, http.clone())),
            Arc::new(ScraperProvider::new(
                ScraperKind::AnimeGG,
                config.animegg_url,
                http.clone(),
            )),
            Arc::new(ScraperProvider::new(
                ScraperKind::AniNeko,
                config.anineko_url,
                http.clone(),
            )),
            Arc::new(ReferenceProvider::new(
                ReferenceKind::AniKoto,
                config.anikoto_url,
                "",
                http.clone(),
            )),
            Arc::new(ScraperProvider::new(
                ScraperKind::AniZone,
                config.anizone_url,
                http.clone(),
            )),
            Arc::new(ReferenceProvider::new(
                ReferenceKind::AniBD,
                config.anibd_url,
                "",
                http.clone(),
            )),
            Arc::new(ReferenceProvider::new(
                ReferenceKind::Senshi,
                config.senshi_url,
                config.senshi_secondary_url,
                http.clone(),
            )),
            Arc::new(ReferenceProvider::new(
                ReferenceKind::Kaa,
                config.kaa_url,
                "",
                http.clone(),
            )),
            Arc::new(ReferenceProvider::new(
                ReferenceKind::AnimeDunya,
                config.animedunya_url,
                "",
                http.clone(),
            )),
            Arc::new(ReferenceProvider::new(
                ReferenceKind::AniDBApp,
                config.anidbapp_url,
                "",
                http.clone(),
            )),
            Arc::new(ReferenceProvider::new(
                ReferenceKind::AnimeNoSub,
                config.animenosub_url,
                "",
                http.clone(),
            )),
            Arc::new(ReferenceProvider::new(
                ReferenceKind::AnimeOnsen,
                config.animeonsen_url,
                "",
                http.clone(),
            )),
            Arc::new(ReferenceProvider::new(
                ReferenceKind::AniWaves,
                config.aniwaves_url,
                "",
                http.clone(),
            )),
        ];

        if !config.anikoto_api_url.trim().is_empty() {
            providers.push(Arc::new(AniKotoApiProvider::new(
                config.anikoto_api_url,
                http.clone(),
            )));
        }

        Self {
            metadata,
            prefix_search,
            episode_metadata,
            skip_client,
            providers,
            http,
            timeout: None,
            concurrent: true,
            race: Default::default(),
            offer_cache: Default::default(),
        }
    }

    pub fn providers_info(&self) -> Vec<AnimeProviderInfo> {
        self.providers
            .iter()
            .map(|p| AnimeProviderInfo {
                name: p.name().to_string(),
                label: p.label().to_string(),
                supports_sub: p.supports_sub(),
                supports_dub: p.supports_dub(),
                configured: p.is_configured(),
            })
            .collect()
    }

    pub async fn home(&self) -> Result<Home, AnimeError> {
        self.metadata.home().await
    }

    pub async fn map_mal_ids(&self, mal_ids: &[i32]) -> Result<MalBatchMapResponse, AnimeError> {
        self.metadata.map_mal_ids(mal_ids).await
    }

    pub async fn search(&self, query: &str) -> Result<Vec<SearchItem>, AnimeError> {
        let q = query.trim();
        if q.is_empty() {
            return Ok(Vec::new());
        }
        let primary = self.metadata.search(q).await;
        match primary {
            Ok(items) if !items.is_empty() => Ok(items),
            primary_res => {
                let Some(prefix) = &self.prefix_search else {
                    return primary_res;
                };
                match prefix.search(q).await {
                    Ok(fallback) if !fallback.is_empty() => Ok(fallback),
                    Ok(empty) => match primary_res {
                        Err(e) => Err(e),
                        Ok(_) => Ok(empty),
                    },
                    Err(fallback_err) => Err(fallback_err),
                }
            }
        }
    }

    pub async fn title(&self, raw_id: &str) -> Result<TitleDetail, AnimeError> {
        let id = parse_title_id(raw_id)?;
        let media = self.metadata.get(id).await?;
        let releases = self.metadata.releases(&media).await;

        let mut seasons = Vec::with_capacity(releases.len());
        for (idx, rel) in releases.iter().enumerate() {
            let rel_id = rel.id.to_string();
            seasons.push(Season {
                id: format!("{rel_id}:sub"),
                number: (idx + 1) as i32,
                label: rel.name(),
                episodes: rel.aired(),
                editions: vec![
                    SeasonEdition {
                        id: format!("{rel_id}:sub"),
                        code: "sub".to_string(),
                        label: "Subtitled".to_string(),
                    },
                    SeasonEdition {
                        id: format!("{rel_id}:dub"),
                        code: "dub".to_string(),
                        label: "English dub".to_string(),
                    },
                ],
            });
        }

        let mut more_details = Vec::new();
        if !media.format_str().is_empty() {
            more_details.push(DetailFact {
                key: "Format".into(),
                value: media.format_str().replace('_', " "),
            });
        }
        if !media.status_str().is_empty() {
            more_details.push(DetailFact {
                key: "Status".into(),
                value: media.status_str().replace('_', " "),
            });
        }
        if media.aired() > 0 {
            more_details.push(DetailFact {
                key: "Released Episodes".into(),
                value: media.aired().to_string(),
            });
        }
        if media.mal_id() > 0 {
            more_details.push(DetailFact {
                key: "MAL ID".into(),
                value: media.mal_id().to_string(),
            });
        }

        let episodes = self.enriched_episode_page(&media, AudioEdition::Sub, 1).await;
        let poster = {
            let p = media.poster();
            if !p.is_empty() {
                p
            } else {
                media.image()
            }
        };
        let backdrop = media
            .banner_url()
            .or_else(|| {
                episodes
                    .items
                    .iter()
                    .map(|ep| ep.still.trim())
                    .find(|s| !s.is_empty() && *s != poster && valid_url(s))
                    .map(ToString::to_string)
            })
            .unwrap_or_else(|| poster.clone());

        Ok(TitleDetail {
            id: raw_id.to_string(),
            ott: "anime".to_string(),
            kind: "series".to_string(),
            title: media.name(),
            year: if media.year() > 0 {
                media.year().to_string()
            } else {
                String::new()
            },
            rating: format_score(media.average_score_val()),
            runtime: if media.duration_mins() > 0 {
                format!("{} min", media.duration_mins())
            } else {
                String::new()
            },
            quality: String::new(),
            desc: plain(media.description.as_deref().unwrap_or("")),
            backdrop,
            poster,
            langs: vec![
                Lang {
                    code: "sub".into(),
                    label: "Subtitled".into(),
                },
                Lang {
                    code: "dub".into(),
                    label: "English dub".into(),
                },
            ],
            imdb_rating: String::new(),
            genres: media.genres.clone(),
            more_details,
            seasons,
            season_id: format!("{raw_id}:sub"),
            episodes: Some(episodes),
            suggest: Vec::new(),
        })
    }

    pub async fn season(&self, raw_season_id: &str, page: i32) -> Result<EpisodePage, AnimeError> {
        let (id, audio) = parse_season_id(raw_season_id)?;
        if !(1..=201).contains(&page) {
            return Err(AnimeError::InvalidArgument("invalid episode page".into()));
        }
        let media = self.metadata.get(id).await?;
        Ok(self.enriched_episode_page(&media, audio, page).await)
    }

    async fn enriched_episode_page(
        &self,
        media: &Media,
        audio: AudioEdition,
        page: i32,
    ) -> EpisodePage {
        let mut out = build_episode_page(media, audio, page);
        if out.items.is_empty() {
            return out;
        }
        if let Some(ep_meta) = &self.episode_metadata {
            if let Some(info) = ep_meta.get(media.id).await {
                apply_episode_metadata(&mut out, &info);
            }
        }
        out
    }

    /// Resolves a playable stream using the configured race/fallback strategy.
    pub async fn resolve(&self, raw_episode_id: &str) -> Result<(Media, AnimeStream), AnimeError> {
        self.resolve_with_options(raw_episode_id, None, &[]).await
    }

    /// Resolves a playable stream with optional explicit `provider` pinning or `exclude_providers`.
    pub async fn resolve_with_options(
        &self,
        raw_episode_id: &str,
        provider: Option<&str>,
        exclude_providers: &[String],
    ) -> Result<(Media, AnimeStream), AnimeError> {
        if let Some(explicit) = provider
            .map(str::trim)
            .filter(|s| !s.is_empty() && !s.eq_ignore_ascii_case("auto"))
        {
            return self.resolve_provider(explicit, raw_episode_id).await;
        }
        let (id, audio, ep) = parse_episode_id(raw_episode_id)?;
        let media = self.metadata.get(id).await?;
        if ep > media.aired() {
            return Err(AnimeError::InvalidArgument(
                "episode is not released for this AniList title".into(),
            ));
        }

        let excluded: HashSet<String> = exclude_providers
            .iter()
            .map(|s| s.trim().to_ascii_lowercase())
            .filter(|s| !s.is_empty())
            .collect();

        if self.concurrent && excluded.is_empty() {
            if let Some(hit) = self.race.cached(raw_episode_id) {
                return Ok((media, hit));
            }
        }
        let stream = if self.concurrent {
            self.resolve_concurrent(&media, ep, audio, &excluded, exclude_providers)
                .await?
        } else {
            self.resolve_sequential(&media, ep, audio, &excluded, exclude_providers)
                .await?
        };
        if self.concurrent {
            self.race.save(raw_episode_id.to_owned(), stream.clone());
        }
        Ok((media, stream))
    }

    /// Resolves strictly via one named provider (used for manual source selection).
    pub async fn resolve_provider(
        &self,
        provider_name: &str,
        raw_episode_id: &str,
    ) -> Result<(Media, AnimeStream), AnimeError> {
        let (id, audio, ep) = parse_episode_id(raw_episode_id)?;
        let media = self.metadata.get(id).await?;
        if ep > media.aired() {
            return Err(AnimeError::InvalidArgument(
                "episode is not released for this AniList title".into(),
            ));
        }
        let wanted = provider_name.trim().to_ascii_lowercase();
        let Some(provider) = self
            .providers
            .iter()
            .find(|p| p.name().eq_ignore_ascii_case(&wanted))
        else {
            return Err(AnimeError::InvalidArgument(format!(
                "unknown anime provider: {provider_name}"
            )));
        };

        if !provider.is_configured() || (audio == AudioEdition::Dub && !provider.supports_dub()) {
            return Err(AnimeError::Unavailable(format!(
                "{} is unavailable for this audio edition",
                provider.name()
            )));
        }
        let timeout = self.timeout.unwrap_or(DEFAULT_SEQUENTIAL_TIMEOUT);
        let mut stream = tokio::time::timeout(timeout, provider.resolve(&media, ep, audio))
            .await
            .map_err(|_| AnimeError::Timeout(ep))??;

        if !is_playable_stream(&stream) {
            return Err(AnimeError::Unavailable(format!(
                "{}: no playable HLS or MP4 stream",
                provider.name()
            )));
        }
        stream.provider = provider.name().to_string();
        promote_default_english_subtitle(&mut stream, audio);
        Ok((media, stream))
    }

    async fn resolve_sequential(
        &self,
        media: &Media,
        ep: i32,
        audio: AudioEdition,
        excluded: &HashSet<String>,
        raw_excluded: &[String],
    ) -> Result<AnimeStream, AnimeError> {
        let timeout = self.timeout.unwrap_or(DEFAULT_SEQUENTIAL_TIMEOUT);
        let mut any_timed_out = false;

        for provider in &self.providers {
            if !provider.is_configured() || excluded.contains(&provider.name().to_ascii_lowercase())
            {
                continue;
            }
            if audio == AudioEdition::Dub && !provider.supports_dub() {
                continue;
            }
            match tokio::time::timeout(timeout, provider.resolve(media, ep, audio)).await {
                Ok(Ok(mut stream)) if is_playable_stream(&stream) => {
                    stream.provider = provider.name().to_string();
                    stream.failed_providers = raw_excluded.to_vec();
                    promote_default_english_subtitle(&mut stream, audio);
                    return Ok(stream);
                }
                Ok(Ok(_)) => {
                    tracing::debug!(
                        "anime: {} returned non-playable stream for {} ep {} ({})",
                        provider.name(),
                        media.id,
                        ep,
                        audio
                    );
                }
                Ok(Err(e)) => {
                    if e.is_timeout() {
                        any_timed_out = true;
                    }
                    tracing::debug!(
                        "anime: {} failed for {} ep {} ({}): {}",
                        provider.name(),
                        media.id,
                        ep,
                        audio,
                        e
                    );
                }
                Err(_) => {
                    any_timed_out = true;
                    tracing::debug!(
                        "anime: {} timed out for {} ep {} ({})",
                        provider.name(),
                        media.id,
                        ep,
                        audio
                    );
                }
            }
        }

        if any_timed_out {
            Err(AnimeError::Timeout(ep))
        } else {
            Err(AnimeError::Unavailable(format!(
                "anime: no available {} source for episode {ep}",
                audio.as_str()
            )))
        }
    }

    async fn resolve_concurrent(
        &self,
        media: &Media,
        ep: i32,
        audio: AudioEdition,
        excluded: &HashSet<String>,
        raw_excluded: &[String],
    ) -> Result<AnimeStream, AnimeError> {
        let overall_timeout = self.timeout.unwrap_or(DEFAULT_CONCURRENT_TIMEOUT);
        let mut join_set = JoinSet::new();

        let mut eligible = self.providers.clone();
        eligible.sort_by_key(|p| self.race.cost(p.name()));
        for provider in &eligible {
            if audio == AudioEdition::Sub && !provider.supports_sub() { continue; }
            if !provider.is_configured() || excluded.contains(&provider.name().to_ascii_lowercase())
            {
                continue;
            }
            if audio == AudioEdition::Dub && !provider.supports_dub() {
                continue;
            }
            let p = Arc::clone(provider);
            let m = media.clone();
            let http = self.http.clone();
            let race = self.race.clone();
            let delay = Duration::from_millis((join_set.len()/4) as u64 * 250);
            join_set.spawn(async move {
                tokio::time::sleep(delay).await;
                let start = std::time::Instant::now();
                let name = p.name().to_string();
                let res = p.resolve(&m, ep, audio).await.and_then(|s| {
                    if is_playable_stream(&s) {
                        Ok(s)
                    } else {
                        Err(AnimeError::Unavailable("no playable stream".into()))
                    }
                });
                let height = match &res {
                    Ok(s) => super::race::height_with_cache(&http, s, &race.media).await,
                    Err(_) => 0,
                };
                race.record(&name, start.elapsed(), res.is_ok());
                (name, res, height)
            });
        }

        if join_set.is_empty() {
            return Err(AnimeError::Unavailable(format!(
                "anime: no available {} source for episode {ep}",
                audio.as_str()
            )));
        }

        let mut any_timed_out = false;
        let mut deadline = tokio::time::Instant::now() + overall_timeout;
        let mut best = None;
        let mut best_height = 0;

        loop {
            match tokio::time::timeout_at(deadline, join_set.join_next()).await {
                Err(_) if best.is_some() => break,
                Err(_) => {
                    join_set.abort_all();
                    return Err(AnimeError::Timeout(ep));
                }
                Ok(None) => break,
                Ok(Some(Ok((name, Ok(mut stream), height)))) => {
                    if best.is_some() && height <= best_height { continue; }
                    if best.is_none() {
                        deadline = deadline.min(tokio::time::Instant::now() + Duration::from_millis(450));
                    }
                    stream.provider = name;
                    stream.failed_providers = raw_excluded.to_vec();
                    promote_default_english_subtitle(&mut stream, audio);
                    best = Some(stream);
                    best_height = height;
                    if height >= 1080 { break; }
                }
                Ok(Some(Ok((name, Err(err), _)))) => {
                    if err.is_timeout() {
                        any_timed_out = true;
                    }
                    tracing::debug!(
                        "anime: {} failed for {} ep {} ({}): {}",
                        name,
                        media.id,
                        ep,
                        audio,
                        err
                    );
                }
                Ok(Some(Err(join_err))) => {
                    tracing::debug!("anime: provider task failed: {join_err}");
                }
            }
        }

        if let Some(stream) = best { return Ok(stream); }
        if any_timed_out {
            Err(AnimeError::Timeout(ep))
        } else {
            Err(AnimeError::Unavailable(format!(
                "anime: no available {} source for episode {ep}",
                audio.as_str()
            )))
        }
    }

    /// Enriches intro/outro skip segments after the player reports the actual media duration.
    /// Waterfall: inline provider skips -> Senshi episode API -> WebVTT chapters -> AniSkip v2.
    #[allow(clippy::too_many_arguments)]
    pub async fn skip_times(
        &self,
        raw_episode_id: &str,
        duration_ms: i64,
        provider_hint: Option<&str>,
        inline_skips: Option<&SkipRanges>,
        chapter_url: Option<&str>,
        referer: Option<&str>,
        extra_headers: Option<&HashMap<String, String>>,
    ) -> SkipRanges {
        let mut ranges = inline_skips
            .map(|r| r.for_duration(duration_ms))
            .unwrap_or_default();
        let Ok((id, audio, ep)) = parse_episode_id(raw_episode_id) else {
            return ranges;
        };
        if duration_ms <= 0 {
            return ranges;
        }
        let Ok(media) = self.metadata.get(id).await else {
            return ranges;
        };

        if let Some(prov_name) = provider_hint {
            if prov_name.eq_ignore_ascii_case("senshi")
                && media.mal_id() > 0
                && (ranges.intro.is_none() || ranges.outro.is_none())
            {
                if let Some(p) = self
                    .providers
                    .iter()
                    .find(|p| p.name().eq_ignore_ascii_case("senshi"))
                {
                    let senshi_skips = p.fetch_episode_skips(media.mal_id(), ep).await;
                    ranges = ranges.fill(senshi_skips.for_duration(duration_ms));
                }
            }
        }

        if let Some(chap_url) = chapter_url.filter(|u| valid_url(u)) {
            if ranges.intro.is_none() || ranges.outro.is_none() {
                let mut hdrs = extra_headers.cloned().unwrap_or_default();
                if let Some(r) = referer.filter(|s| !s.is_empty()) {
                    hdrs.entry("Referer".to_string())
                        .or_insert_with(|| r.to_string());
                }
                if let Ok(bytes) = request_bytes_timeout(
                    &self.http,
                    Method::GET,
                    chap_url,
                    None,
                    Some(&hdrs),
                    Duration::from_secs(2),
                )
                .await
                {
                    let text = String::from_utf8_lossy(&bytes);
                    ranges = ranges.fill(parse_chapter_ranges(&text).for_duration(duration_ms));
                }
            }
        }

        if let Some(skip_client) = &self.skip_client {
            if media.mal_id() > 0 && (ranges.intro.is_none() || ranges.outro.is_none()) {
                let aniskip = skip_client
                    .get(media.mal_id(), ep, audio, duration_ms)
                    .await;
                ranges = ranges.fill(aniskip);
            }
        }

        ranges
    }
}

pub(super) fn is_playable_stream(stream: &AnimeStream) -> bool {
    valid_url(&stream.url) && (stream.mime_type == MIME_HLS || stream.mime_type == MIME_MP4)
}

pub(super) fn promote_default_english_subtitle(stream: &mut AnimeStream, audio: AudioEdition) {
    if audio != AudioEdition::Sub {
        return;
    }
    if stream.subtitles.iter().any(|s| s.default) {
        return;
    }
    for sub in &mut stream.subtitles {
        let lang = sub.language.trim().to_ascii_lowercase();
        if lang == "en"
            || lang == "eng"
            || lang.starts_with("en-")
            || sub.label.trim().eq_ignore_ascii_case("english")
        {
            sub.default = true;
            break;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::anime::providers::BoxFuture;

    struct StubProvider {
        name: &'static str,
    }

    impl AnimeProvider for StubProvider {
        fn name(&self) -> &str {
            self.name
        }

        fn label(&self) -> &str {
            self.name
        }

        fn resolve<'a>(
            &'a self,
            _media: &'a Media,
            _episode: i32,
            _audio: AudioEdition,
        ) -> BoxFuture<'a, Result<AnimeStream, AnimeError>> {
            Box::pin(async move {
                Ok(AnimeStream {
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
                })
            })
        }
    }

    #[tokio::test]
    async fn resolve_with_options_ignores_auto_pin_and_honors_exclusions() {
        let mut media = Media {
            id: 1,
            episodes: Some(12),
            status: Some("FINISHED".into()),
            ..Default::default()
        };
        media.title.english = Some("Test Anime".into());
        let metadata = Arc::new(AniListClient::new(
            "http://127.0.0.1:1/unused",
            build_http_client(),
        ));
        metadata.remember(&[media]);

        let svc = AnimeService {
            metadata,
            prefix_search: None,
            episode_metadata: None,
            skip_client: None,
            providers: vec![
                Arc::new(StubProvider { name: "first" }),
                Arc::new(StubProvider { name: "second" }),
            ],
            http: build_http_client(),
            timeout: Some(Duration::from_secs(2)),
            concurrent: false,
            race: Default::default(),
            offer_cache: Default::default(),
        };

        let (_, auto_stream) = svc
            .resolve_with_options("1:sub:1", Some("auto"), &[])
            .await
            .unwrap();
        assert_eq!(auto_stream.provider, "first");

        let (_, excluded_stream) = svc
            .resolve_with_options("1:sub:1", Some(" AUTO "), &["first".to_string()])
            .await
            .unwrap();
        assert_eq!(excluded_stream.provider, "second");
        assert_eq!(excluded_stream.failed_providers, vec!["first".to_string()]);
    }
}
