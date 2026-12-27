use std::collections::HashSet;

use serde::{Deserialize, Deserializer, Serialize};

fn deserialize_null_default<'de, D, T>(deserializer: D) -> std::result::Result<T, D::Error>
where
    T: Default + Deserialize<'de>,
    D: Deserializer<'de>,
{
    Ok(Option::<T>::deserialize(deserializer)?.unwrap_or_default())
}

pub const EVENT_PLAYER_PROGRESS: &str = "mirror-player-progress";
pub const EVENT_PLAYER_ENDED: &str = "mirror-player-ended";
pub const EVENT_PLAYER_ERROR: &str = "mirror-player-error";
pub const EVENT_PLAYER_CLOSED: &str = "mirror-player-closed";
pub const EVENT_PLAYER_AUDIO_SWITCH: &str = "mirror-player-audio-switch";

pub fn normalize_anime_audio_edition(raw: Option<&str>) -> Option<String> {
    let trimmed = raw?.trim().to_ascii_lowercase();
    match trimmed.as_str() {
        "sub" | "dub" => Some(trimmed),
        _ => None,
    }
}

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
    /// Opaque core ID tying late player events to the profile that started playback.
    #[serde(default, skip_serializing)]
    pub playback_id: String,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct NativeSkipSegment {
    pub start_ms: i64,
    pub end_ms: i64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub source: Option<String>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct NativeSkipRanges {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub intro: Option<NativeSkipSegment>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub outro: Option<NativeSkipSegment>,
}

impl NativeSkipRanges {
    pub fn is_empty(&self) -> bool {
        self.intro.is_none() && self.outro.is_none()
    }

    pub fn normalized(&self) -> Option<Self> {
        let norm_seg = |seg: Option<&NativeSkipSegment>| {
            seg.filter(|s| s.start_ms >= 0 && s.end_ms > s.start_ms + 1000)
                .map(|s| NativeSkipSegment {
                    start_ms: s.start_ms,
                    end_ms: s.end_ms,
                    source: s
                        .source
                        .as_deref()
                        .map(str::trim)
                        .filter(|v| !v.is_empty())
                        .map(ToOwned::to_owned),
                })
        };
        let intro = norm_seg(self.intro.as_ref());
        let outro = norm_seg(self.outro.as_ref());
        if intro.is_none() && outro.is_none() {
            None
        } else {
            Some(Self { intro, outro })
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SetSkipRangesRequest {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub intro_mode: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub outro_mode: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub skip_ranges: Option<NativeSkipRanges>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AudioSwitchFeedbackRequest {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub audio_edition: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub error_message: Option<String>,
}

impl AudioSwitchFeedbackRequest {
    pub fn normalized(&self) -> Self {
        Self {
            audio_edition: normalize_anime_audio_edition(self.audio_edition.as_deref()),
            error_message: self
                .error_message
                .as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(ToOwned::to_owned),
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct NativeSubtitleTrack {
    pub url: String,
    #[serde(default)]
    pub label: String,
    #[serde(default, alias = "lang")]
    pub language: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub mime_type: Option<String>,
    #[serde(default)]
    pub default: bool,
}

impl NativeSubtitleTrack {
    pub fn normalized(&self) -> Option<Self> {
        let url = self.url.trim();
        if url.is_empty() {
            return None;
        }
        Some(Self {
            url: url.to_string(),
            label: self.label.trim().to_string(),
            language: self.language.trim().to_string(),
            mime_type: self
                .mime_type
                .as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(ToOwned::to_owned),
            default: self.default,
        })
    }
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
    pub skip_intro_mode: Option<String>,
    #[serde(default)]
    pub skip_outro_mode: Option<String>,
    #[serde(default)]
    pub skip_ranges: Option<NativeSkipRanges>,
    #[serde(
        default,
        deserialize_with = "deserialize_null_default",
        skip_serializing_if = "Vec::is_empty"
    )]
    pub subtitles: Vec<NativeSubtitleTrack>,
    /// The same video at lower qualities, best first, for stepping down after a stall.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub lower_quality_urls: Vec<String>,
    #[serde(default)]
    pub anime_audio_edition: Option<String>,
    #[serde(default)]
    pub reuse_active_player: bool,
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
    #[serde(skip_serializing_if = "Option::is_none")]
    pub ott: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub anime_audio_edition: Option<String>,
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub reuse_active_player: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub skip_intro_mode: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub skip_outro_mode: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub skip_ranges: Option<NativeSkipRanges>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub subtitles: Vec<NativeSubtitleTrack>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub lower_quality_urls: Vec<String>,
}

impl From<&OpenPlayerRequest> for NativeOpenArgs {
    fn from(req: &OpenPlayerRequest) -> Self {
        let trim_opt = |opt: &Option<String>| {
            opt.as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(ToOwned::to_owned)
        };
        let ott = req
            .context
            .as_ref()
            .map(|ctx| ctx.ott.trim())
            .filter(|s| !s.is_empty())
            .map(ToOwned::to_owned);

        let mut seen_sub_urls = HashSet::new();
        let subtitles: Vec<NativeSubtitleTrack> = req
            .subtitles
            .iter()
            .filter_map(NativeSubtitleTrack::normalized)
            .filter(|track| seen_sub_urls.insert(track.url.clone()))
            .collect();

        Self {
            url: req.url.trim().to_string(),
            start_ms: req.start_ms.max(0),
            title: req.title.clone(),
            subtitle: req.subtitle.clone(),
            artwork_url: trim_opt(&req.artwork_url),
            preferred_audio_lang: trim_opt(&req.preferred_audio_lang),
            preferred_sub_lang: trim_opt(&req.preferred_sub_lang),
            ott,
            anime_audio_edition: normalize_anime_audio_edition(req.anime_audio_edition.as_deref()),
            reuse_active_player: req.reuse_active_player,
            skip_intro_mode: trim_opt(&req.skip_intro_mode),
            skip_outro_mode: trim_opt(&req.skip_outro_mode),
            skip_ranges: req.skip_ranges.as_ref().and_then(NativeSkipRanges::normalized),
            subtitles,
            lower_quality_urls: req.lower_quality_urls.clone(),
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
    pub picture_in_picture: bool,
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

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PlayerAudioSwitchEvent {
    pub audio_edition: String,
    #[serde(default)]
    pub position_ms: i64,
    #[serde(default)]
    pub duration_ms: i64,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct OpenExternalUrlRequest {
    pub url: String,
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
    AudioSwitch {
        context: Option<PlaybackProgressContext>,
        event: PlayerAudioSwitchEvent,
    },
}

impl PlayerEvent {
    pub fn playback_id(&self) -> Option<&str> {
        let (Self::Progress { context, .. }
        | Self::Ended { context, .. }
        | Self::Error { context, .. }
        | Self::Closed { context, .. }
        | Self::AudioSwitch { context, .. }) = self;
        context
            .as_ref()
            .map(|ctx| ctx.playback_id.as_str())
            .filter(|id| !id.is_empty())
    }

    /// Parses a raw JSON payload emitted by the native Swift plugin (`progress`, `ended`, `error`,
    /// `closed`, or `audioSwitch`) and attaches the active playback context.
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
            "audioSwitch" => Ok(Self::AudioSwitch {
                context,
                event: serde_json::from_str(raw_json)?,
            }),
            other => Err(serde::de::Error::custom(format!(
                "unknown native player event `{other}`"
            ))),
        }
    }
}
