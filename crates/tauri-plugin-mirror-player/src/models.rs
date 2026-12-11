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
        let trim_opt = |opt: &Option<String>| {
            opt.as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(ToOwned::to_owned)
        };

        Self {
            url: req.url.trim().to_string(),
            start_ms: req.start_ms.max(0),
            title: req.title.clone(),
            subtitle: req.subtitle.clone(),
            artwork_url: trim_opt(&req.artwork_url),
            preferred_audio_lang: trim_opt(&req.preferred_audio_lang),
            preferred_sub_lang: trim_opt(&req.preferred_sub_lang),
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
    #[serde(default)]
    pub position_ms: i64,
    #[serde(default)]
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

impl PlayerEvent {
    /// Parses a raw JSON payload emitted by the native Swift plugin (`progress`, `ended`, `error`,
    /// or `closed`) and attaches the active playback context.
    pub fn from_native_json(
        event_name: &str,
        raw_json: &str,
        context: Option<PlaybackProgressContext>,
    ) -> std::result::Result<Self, serde_json::Error> {
        match event_name {
            "progress" => Ok(Self::Progress {
                context,
                event: serde_json::from_str(raw_json)?,
            }),
            "ended" => Ok(Self::Ended {
                context,
                event: serde_json::from_str(raw_json)?,
            }),
            "error" => Ok(Self::Error {
                context,
                event: serde_json::from_str(raw_json)?,
            }),
            "closed" => Ok(Self::Closed {
                context,
                event: serde_json::from_str(raw_json)?,
            }),
            other => Err(serde::de::Error::custom(format!(
                "unknown native player event `{other}`"
            ))),
        }
    }
}
