use serde::{Deserialize, Serialize};

pub const EVENT_PLAYER_PROGRESS: &str = "mirror-player-progress";
pub const EVENT_PLAYER_ENDED: &str = "mirror-player-ended";
pub const EVENT_PLAYER_ERROR: &str = "mirror-player-error";
pub const EVENT_PLAYER_CLOSED: &str = "mirror-player-closed";

/// Playback metadata carried alongside a native player launch so the Rust shell
/// can persist watch progress and spawn Up Next resolution directly from native events.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PlaybackProgressContext {
    pub ott: String,
    pub title_id: String,
    pub content_id: String,
    #[serde(default)]
    pub season_id: String,
    pub title: String,
    #[serde(default)]
    pub ep_label: String,
    #[serde(default)]
    pub ep_title: String,
    #[serde(default)]
    pub poster: String,
    #[serde(default)]
    pub backdrop: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct OpenPlayerRequest {
    pub url: String,
    #[serde(default)]
    pub start_ms: i64,
    pub title: String,
    #[serde(default)]
    pub subtitle: String,
    #[serde(default)]
    pub artwork_url: Option<String>,
    #[serde(default)]
    pub preferred_audio_lang: Option<String>,
    #[serde(default)]
    pub preferred_sub_lang: Option<String>,
    #[serde(default)]
    pub context: Option<PlaybackProgressContext>,
}

/// Minimal payload forwarded across the Tauri iOS plugin bridge to Swift.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct NativeOpenArgs {
    pub url: String,
    pub start_ms: i64,
    pub title: String,
    pub subtitle: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub artwork_url: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub preferred_audio_lang: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub preferred_sub_lang: Option<String>,
}

impl From<&OpenPlayerRequest> for NativeOpenArgs {
    fn from(req: &OpenPlayerRequest) -> Self {
        Self {
            url: req.url.clone(),
            start_ms: req.start_ms.max(0),
            title: req.title.clone(),
            subtitle: req.subtitle.clone(),
            artwork_url: req.artwork_url.clone().filter(|s| !s.trim().is_empty()),
            preferred_audio_lang: req
                .preferred_audio_lang
                .clone()
                .filter(|s| !s.trim().is_empty()),
            preferred_sub_lang: req
                .preferred_sub_lang
                .clone()
                .filter(|s| !s.trim().is_empty()),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PlayerProgressEvent {
    pub position_ms: i64,
    pub duration_ms: i64,
    #[serde(default)]
    pub playing: bool,
    #[serde(default)]
    pub reason: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PlayerEndedEvent {
    pub position_ms: i64,
    pub duration_ms: i64,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PlayerErrorEvent {
    pub message: String,
    #[serde(default)]
    pub code: Option<String>,
    #[serde(default)]
    pub status_code: Option<i32>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PlayerClosedEvent {
    pub position_ms: i64,
    pub duration_ms: i64,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PlayerEvent {
    Progress {
        context: Option<PlaybackProgressContext>,
        event: PlayerProgressEvent,
    },
    Ended {
        context: Option<PlaybackProgressContext>,
        event: PlayerEndedEvent,
    },
    Error {
        context: Option<PlaybackProgressContext>,
        event: PlayerErrorEvent,
    },
    Closed {
        context: Option<PlaybackProgressContext>,
        event: PlayerClosedEvent,
    },
}
