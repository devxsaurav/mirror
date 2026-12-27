use serde::{Deserialize, Serialize};

use crate::db::SavedTvRecord;
use crate::netmirror::{
    ApiConfig, API_USER_AGENT, DEFAULT_BASE_URL, REQUESTED_WITH, STREAM_REFERER,
};

pub const SERVICE_TYPE_MDNS: &str = "_mirror-tv._tcp.local.";
pub const PROTOCOL_VERSION: i32 = 1;
pub const DEFAULT_PORT: u16 = 8787;
pub const DISCOVERY_UDP_PORT: u16 = 8788;
pub const DISCOVERY_MAGIC: &str = "MIRROR_TV_DISCOVER_V1";

pub const STATE_IDLE: &str = "idle";
pub const STATE_BUFFERING: &str = "buffering";
pub const STATE_PLAYING: &str = "playing";
pub const STATE_PAUSED: &str = "paused";
pub const STATE_ERROR: &str = "error";
pub const STATE_OTP_REQUIRED: &str = "otp_required";

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct DiscoveredTv {
    pub device_id: String,
    pub name: String,
    pub host: String,
    pub port: u16,
    #[serde(default = "default_protocol_version")]
    pub protocol_version: i32,
    #[serde(default)]
    pub is_manual: bool,
}

fn default_protocol_version() -> i32 {
    PROTOCOL_VERSION
}

/// Public representation of a paired TV sent to the frontend (pairToken stays strictly in Rust).
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct SavedTvDevice {
    pub device_id: String,
    pub name: String,
    pub host: String,
    pub port: u16,
    pub last_used_at: i64,
}

impl From<&SavedTvRecord> for SavedTvDevice {
    fn from(rec: &SavedTvRecord) -> Self {
        Self {
            device_id: rec.device_id.clone(),
            name: rec.name.clone(),
            host: rec.host.clone(),
            port: rec.port,
            last_used_at: rec.last_used_at,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct CastDeviceInfo {
    #[serde(default)]
    pub device_id: String,
    #[serde(default = "default_tv_name")]
    pub device_name: String,
    #[serde(default)]
    pub app_version: String,
    #[serde(default = "default_protocol_version")]
    pub protocol_version: i32,
    #[serde(default = "default_true")]
    pub requires_pairing: bool,
    #[serde(default)]
    pub paired: bool,
}

fn default_tv_name() -> String {
    "Mirror TV".to_string()
}

fn default_true() -> bool {
    true
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct CastPairResult {
    #[serde(default)]
    pub token: String,
    #[serde(default)]
    pub device_id: String,
    #[serde(default = "default_tv_name")]
    pub device_name: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct CastApiConfig {
    pub base_url: String,
    pub requested_with: String,
    pub user_agent: String,
    pub stream_referer: String,
}

impl CastApiConfig {
    pub fn desktop_default() -> Self {
        Self {
            base_url: DEFAULT_BASE_URL.to_string(),
            requested_with: REQUESTED_WITH.to_string(),
            user_agent: API_USER_AGENT.to_string(),
            stream_referer: STREAM_REFERER.to_string(),
        }
    }

    pub fn from_api_config(cfg: &ApiConfig) -> Self {
        let norm = cfg.normalized();
        Self {
            base_url: norm.base_url,
            requested_with: norm.requested_with,
            user_agent: norm.user_agent,
            stream_referer: norm.stream_referer,
        }
    }
}

/// Request from desktop frontend to start playback on the connected TV.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CastPlayRequest {
    pub ott: String,
    pub title_id: String,
    pub title: String,
    #[serde(default)]
    pub is_series: bool,
    #[serde(default)]
    pub poster: String,
    #[serde(default)]
    pub backdrop: String,
    pub content_id: String,
    #[serde(default)]
    pub season_id: String,
    #[serde(default)]
    pub season_num: i32,
    #[serde(default)]
    pub episode_num: i32,
    #[serde(default)]
    pub episode_title: String,
    #[serde(default)]
    pub still_url: String,
    #[serde(default)]
    pub position_ms: i64,
    #[serde(default)]
    pub audio_lang: String,
    #[serde(default)]
    pub subtitle_lang: String,
}

/// Wire payload sent to TV `POST /v1/play`.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CastPlayCommand {
    pub ott: String,
    pub title_id: String,
    pub title: String,
    pub is_series: bool,
    pub poster: String,
    pub backdrop: String,
    pub content_id: String,
    pub season_id: String,
    pub season_num: i32,
    pub episode_num: i32,
    pub episode_title: String,
    pub still_url: String,
    pub position_ms: i64,
    pub audio_lang: String,
    pub subtitle_lang: String,
    /// Opaque id of this playback. It never identifies a viewer profile.
    #[serde(rename = "sessionId", default, skip_serializing_if = "String::is_empty")]
    pub playback_session_id: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub user_token: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub api_config: Option<CastApiConfig>,
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum CastControlAction {
    Play,
    Pause,
    Toggle,
    Seek,
    SeekDelta,
    Next,
    Stop,
    SetAudio,
    SetSubtitle,
    SetQuality,
}

impl CastControlAction {
    pub fn as_code(self) -> &'static str {
        match self {
            Self::Play => "play",
            Self::Pause => "pause",
            Self::Toggle => "toggle",
            Self::Seek => "seek",
            Self::SeekDelta => "seek_delta",
            Self::Next => "next",
            Self::Stop => "stop",
            Self::SetAudio => "set_audio",
            Self::SetSubtitle => "set_subtitle",
            Self::SetQuality => "set_quality",
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CastControlRequest {
    pub action: CastControlAction,
    #[serde(default)]
    pub position_ms: i64,
    #[serde(default)]
    pub delta_ms: i64,
    #[serde(default)]
    pub value: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct CastTrackItem {
    #[serde(default)]
    pub id: String,
    #[serde(default)]
    pub label: String,
    #[serde(default)]
    pub lang: String,
    #[serde(default)]
    pub selected: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct CastPlaybackStatus {
    #[serde(default = "default_idle_state")]
    pub state: String,
    #[serde(default)]
    pub ott: String,
    #[serde(default)]
    pub title_id: String,
    #[serde(default)]
    pub content_id: String,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub episode_label: String,
    #[serde(default)]
    pub is_series: bool,
    #[serde(default)]
    pub season_id: String,
    #[serde(default)]
    pub season_num: i32,
    #[serde(default)]
    pub episode_num: i32,
    #[serde(default)]
    pub episode_title: String,
    #[serde(default)]
    pub position_ms: i64,
    #[serde(default)]
    pub duration_ms: i64,
    #[serde(default)]
    pub has_next: bool,
    #[serde(default)]
    pub poster: String,
    #[serde(default)]
    pub backdrop: String,
    #[serde(default)]
    pub error_message: String,
    #[serde(default)]
    pub max_height: i32,
    #[serde(default)]
    pub audio_tracks: Vec<CastTrackItem>,
    #[serde(default)]
    pub subtitle_tracks: Vec<CastTrackItem>,
    #[serde(default)]
    pub active_subtitle_id: String,
    /// Opaque id of this playback. It never identifies a viewer profile.
    #[serde(rename = "sessionId", default, skip_serializing_if = "String::is_empty")]
    pub playback_session_id: String,
}

fn default_idle_state() -> String {
    STATE_IDLE.to_string()
}

impl Default for CastPlaybackStatus {
    fn default() -> Self {
        Self {
            state: STATE_IDLE.to_string(),
            ott: String::new(),
            title_id: String::new(),
            content_id: String::new(),
            title: String::new(),
            episode_label: String::new(),
            is_series: false,
            season_id: String::new(),
            season_num: 0,
            episode_num: 0,
            episode_title: String::new(),
            position_ms: 0,
            duration_ms: 0,
            has_next: false,
            poster: String::new(),
            backdrop: String::new(),
            error_message: String::new(),
            max_height: 0,
            audio_tracks: Vec::new(),
            subtitle_tracks: Vec::new(),
            active_subtitle_id: String::new(),
            playback_session_id: String::new(),
        }
    }
}

impl CastPlaybackStatus {
    pub fn is_active(&self) -> bool {
        matches!(
            self.state.as_str(),
            STATE_PLAYING | STATE_PAUSED | STATE_BUFFERING
        )
    }

    pub fn is_error(&self) -> bool {
        matches!(self.state.as_str(), STATE_ERROR | STATE_OTP_REQUIRED)
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CastHistoryItem {
    #[serde(default)]
    pub ott: String,
    #[serde(default)]
    pub title_id: String,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub is_series: bool,
    #[serde(default)]
    pub poster: String,
    #[serde(default)]
    pub backdrop: String,
    #[serde(default)]
    pub last_content_id: String,
    #[serde(default)]
    pub last_season_id: String,
    #[serde(default)]
    pub last_season_num: i32,
    #[serde(default)]
    pub last_episode_num: i32,
    #[serde(default)]
    pub last_episode_title: String,
    #[serde(default)]
    pub position_ms: i64,
    #[serde(default)]
    pub duration_ms: i64,
    #[serde(default)]
    pub updated_at: i64,
    #[serde(default)]
    pub next_content_id: String,
    #[serde(default)]
    pub next_season_id: String,
    #[serde(default)]
    pub next_season_num: i32,
    #[serde(default)]
    pub next_episode_num: i32,
    #[serde(default)]
    pub next_episode_title: String,
    #[serde(default)]
    pub next_still_url: String,
    #[serde(default)]
    pub series_finished: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct CastPairingPayload {
    pub hosts: Vec<String>,
    pub port: u16,
    pub pin: String,
    #[serde(default)]
    pub device_id: String,
    #[serde(default = "default_tv_name")]
    pub device_name: String,
}

#[derive(Debug, Clone, Copy, Default, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum TvTokenSyncState {
    #[default]
    Idle,
    AutoSyncing,
    NeedsDesktopOtp,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CastProbeResponse {
    pub info: CastDeviceInfo,
    pub host: String,
    pub port: u16,
    pub saved_device: Option<SavedTvDevice>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct CastSnapshot {
    pub saved_tvs: Vec<SavedTvDevice>,
    pub active_tv: Option<SavedTvDevice>,
    pub discovered_tvs: Vec<DiscoveredTv>,
    pub status: CastPlaybackStatus,
    pub reachable: bool,
    pub is_scanning: bool,
    pub subnet_scan_progress: Option<f32>,
    pub last_subnet_scan_found: Option<usize>,
    pub token_sync_state: TvTokenSyncState,
}
