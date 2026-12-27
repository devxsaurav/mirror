//! Platform-neutral core library for Mirror clients (Desktop, iOS, and future targets).

pub mod anime;
pub mod cache;
pub mod capabilities;
#[cfg(feature = "cast")]
pub mod cast;
pub mod db;
pub mod device;
pub mod discovery;
pub mod downloader;
pub mod events;
pub mod hls;
pub mod metadata;
pub mod netmirror;
pub mod proxy;
pub mod profile_images;
pub mod recommend;
pub mod resume;
pub mod telemetry;
pub mod tracks;
pub mod updater;
pub mod vegaplay;
