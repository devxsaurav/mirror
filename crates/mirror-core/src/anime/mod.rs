//! Keyless anime catalog, metadata, strict-matching provider adapters, and skip-time enrichment.
//!
//! AniList IDs are canonical (`"<id>"`, `"<id>:<sub|dub>"`, `"<id>:<sub|dub>:<episode>"`) and
//! remain strictly decoupled from replaceable stream adapters.

pub mod episodes;
pub mod http;
pub mod mal;
pub mod matching;
pub mod metadata;
pub(crate) mod media_cache;
pub mod offers;
pub mod providers;
pub mod race;
pub mod service;
pub mod skip;
pub mod types;

pub use episodes::{apply_episode_metadata, build_episode_page, EpisodeMetadataClient};
pub use mal::{MalBatchMapResponse, MalMappedAnime, MAX_MAL_BATCH_SIZE};
pub use matching::{
    dice_score, matches_media, normalized, plain, unique_match, Candidate,
};
pub use metadata::{AniListClient, KitsuPrefixSearch};
pub use providers::{
    AniKotoApiProvider, AnimeProvider, ReAnimeProvider, ReferenceKind, ReferenceProvider,
    ScraperKind, ScraperProvider,
};
pub use service::AnimeService;
pub use skip::{parse_chapter_ranges, SkipClient, SkipFields};
pub use types::{
    parse_episode_id, parse_season_id, parse_title_id, AnimeConfig, AnimeError, AnimeProviderInfo,
    AnimeSkipTimesRequest, AnimeStream, AnimeSubtitle, AudioEdition, ExternalSubtitleTrack, Media,
    ResolveAnimePlaybackRequest, SkipRanges, SkipSegment, StreamVariant, MIME_HLS, MIME_MP4,
};

#[cfg(test)]
mod tests;
