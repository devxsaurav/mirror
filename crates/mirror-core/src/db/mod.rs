use std::collections::{HashMap, HashSet};
use std::path::Path;
use std::sync::{Arc, Mutex};

use chrono::Utc;
use rusqlite::{params, Connection, OptionalExtension};
use serde::{Deserialize, Serialize};
use thiserror::Error;

use crate::netmirror::ApiConfig;
use crate::resume::NextEpisodeRef;
use crate::tracks::is_completed_ms;

mod profiles;
use profiles::{copy_personal_settings, SessionState};
pub use profiles::{
    CreatedProfile, NewProfile, ProfileSession, ProfileState, ProfileSummary, DEFAULT_AVATAR_ID,
};

#[derive(Debug, Error)]
pub enum DbError {
    #[error("sqlite error: {0}")]
    Sqlite(#[from] rusqlite::Error),
    #[error("lock poisoned")]
    Lock,
    #[error("no profile is unlocked")]
    NoProfile,
    #[error("profile not found")]
    ProfileNotFound,
    #[error("{0}")]
    InvalidProfile(String),
    #[error("PIN required")]
    PinRequired,
    #[error("incorrect PIN{}", retry_suffix(*.retry_after_sec))]
    WrongPin { retry_after_sec: u64 },
    #[error("too many attempts; try again in {retry_after_sec}s")]
    PinDelayed { retry_after_sec: u64 },
    #[error("cannot delete the last profile")]
    LastProfile,
    #[error("profile session changed")]
    StaleSession,
    #[error("could not protect the PIN")]
    Hash,
    #[error("profile upgrade could not copy {0}")]
    Migration(&'static str),
}

fn retry_suffix(seconds: u64) -> String {
    if seconds == 0 {
        String::new()
    } else {
        format!("; try again in {seconds}s")
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WatchProgress {
    pub ott: String,
    pub content_id: String,
    pub title_id: String,
    pub season_id: String,
    pub title: String,
    pub ep_label: String,
    pub ep_title: String,
    pub poster: String,
    pub backdrop: String,
    #[serde(default)]
    pub position_sec: f64,
    #[serde(default)]
    pub duration_sec: f64,
    #[serde(default)]
    pub position_ms: i64,
    #[serde(default)]
    pub duration_ms: i64,
    #[serde(default)]
    pub completed: bool,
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

impl WatchProgress {
    /// Returns the effective position in milliseconds (prefers `position_ms` when set,
    /// otherwise converts legacy `position_sec`).
    pub fn resolved_position_ms(&self) -> i64 {
        if self.position_ms > 0 {
            self.position_ms
        } else if self.position_sec.is_finite() && self.position_sec > 0.0 {
            (self.position_sec * 1000.0).round() as i64
        } else {
            0
        }
    }

    /// Returns the effective duration in milliseconds (prefers `duration_ms` when set,
    /// otherwise converts legacy `duration_sec`).
    pub fn resolved_duration_ms(&self) -> i64 {
        if self.duration_ms > 0 {
            self.duration_ms
        } else if self.duration_sec.is_finite() && self.duration_sec > 0.0 {
            (self.duration_sec * 1000.0).round() as i64
        } else {
            0
        }
    }

    /// Returns true when this progress row belongs to a series episode rather than a movie.
    pub fn is_series(&self) -> bool {
        !self.season_id.trim().is_empty()
            || !self.ep_label.trim().is_empty()
            || (!self.title_id.trim().is_empty() && self.content_id != self.title_id)
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WatchlistItem {
    pub ott: String,
    pub title_id: String,
    pub kind: String,
    pub title: String,
    pub year: String,
    pub poster: String,
    pub backdrop: String,
    pub added_at: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TrackPref {
    pub ott: String,
    pub title_id: String,
    pub audio_lang: Option<String>,
    pub sub_lang: Option<String>,
    pub sub_offset_ms: i32,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct SubtitleStyle {
    pub font_size: u32,     // px, default 24
    pub color: String,      // default "#ffffff"
    pub bg_opacity: f32,    // 0.0..1.0, default 0.65
    pub bottom_offset: u32, // px, default 64
    /// 0 is the bottom edge, 100 the top. `None` keeps using `bottom_offset`.
    pub height_percent: Option<u32>,
    pub shadow: bool,
    pub outline: bool,
}

impl Default for SubtitleStyle {
    fn default() -> Self {
        Self {
            font_size: 24,
            color: "#ffffff".to_string(),
            bg_opacity: 0.72,
            bottom_offset: 76,
            height_percent: None,
            shadow: true,
            outline: false,
        }
    }
}

fn default_true() -> bool {
    true
}

fn default_anime_audio_pref() -> String {
    "sub".to_string()
}

fn default_max_downloads() -> u32 {
    3
}

fn default_anime_skip_mode() -> String {
    "manual".to_string()
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AppSettings {
    pub player_engine: String, // "embedded" | "mpv"
    pub hw_accel: bool,
    pub auto_next: bool,
    pub skip_intro: bool,
    pub default_audio_lang: String,
    pub default_sub_lang: String, // "" or "off" or lang code/label
    pub subtitle_style: SubtitleStyle,
    pub tmdb_api_key: String,
    pub download_dir: String,
    #[serde(default)]
    pub smart_recommendations: bool,
    #[serde(default = "default_true")]
    pub personalize_recommendations: bool,
    #[serde(default = "default_true")]
    pub auto_update: bool,
    #[serde(default)]
    pub api_config: ApiConfig,
    #[serde(default = "default_anime_audio_pref")]
    pub anime_audio_pref: String, // "sub" | "dub"
    #[serde(default)]
    pub anime_provider: String, // "" (auto) or provider slug
    #[serde(default = "default_anime_skip_mode")]
    pub anime_skip_intro: String, // "manual" | "auto" | "off"
    #[serde(default = "default_anime_skip_mode")]
    pub anime_skip_outro: String, // "manual" | "auto" | "off"
    /// Simultaneous downloads (1..=6).
    #[serde(default = "default_max_downloads")]
    pub max_concurrent_downloads: u32,
    /// Audio languages preselected for downloads; empty means every available language.
    #[serde(default)]
    pub download_audio_langs: Vec<String>,
}

impl Default for AppSettings {
    fn default() -> Self {
        Self {
            player_engine: "embedded".to_string(),
            hw_accel: true,
            auto_next: true,
            skip_intro: true,
            default_audio_lang: "en".to_string(),
            default_sub_lang: "en".to_string(),
            subtitle_style: SubtitleStyle::default(),
            tmdb_api_key: String::new(),
            download_dir: String::new(),
            smart_recommendations: false,
            personalize_recommendations: true,
            auto_update: true,
            api_config: ApiConfig::default(),
            anime_audio_pref: default_anime_audio_pref(),
            anime_provider: String::new(),
            anime_skip_intro: default_anime_skip_mode(),
            anime_skip_outro: default_anime_skip_mode(),
            max_concurrent_downloads: default_max_downloads(),
            download_audio_langs: Vec::new(),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RatedTitleSummary {
    pub ott: String,
    pub title_id: String,
    pub title: String,
    pub imdb_id: String,
    pub net_score: f64,
    pub updated_at: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TasteStats {
    pub rated_titles: usize,
    pub dismissed_titles: usize,
    pub completed_watches: usize,
    pub learned_aspects: HashMap<String, f64>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DownloadedAudioTrack {
    pub id: String,
    pub lang: String,
    pub name: String,
    #[serde(default)]
    pub is_default: bool,
    #[serde(default)]
    pub file_path: String,
    #[serde(default)]
    pub stream_index: usize,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DownloadedSubtitleTrack {
    pub id: String,
    pub lang: String,
    pub name: String,
    #[serde(default)]
    pub is_default: bool,
    #[serde(default)]
    pub forced: bool,
    #[serde(default)]
    pub file_path: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DownloadRecord {
    pub id: String,
    pub ott: String,
    pub title_id: String,
    pub content_id: String,
    pub title: String,
    pub ep_label: String,
    pub poster: String,
    pub quality: String,
    pub audio_lang: String,
    pub status: String, // queued | downloading | completed | failed | cancelled
    pub progress: f64,  // 0.0..100.0
    pub bytes_written: u64,
    pub file_path: String,
    #[serde(default)]
    pub file_exists: bool,
    pub error: String,
    pub created_at: i64,
    pub updated_at: i64,
    #[serde(default)]
    pub audio_tracks: Vec<DownloadedAudioTrack>,
    #[serde(default)]
    pub subtitle_tracks: Vec<DownloadedSubtitleTrack>,
    #[serde(default, flatten)]
    pub details: DownloadDetails,
    /// Estimated final size. Live only, not persisted.
    #[serde(default)]
    pub bytes_total: u64,
    /// Current transfer speed in bytes per second. Live only, not persisted.
    #[serde(default)]
    pub speed_bps: u64,
}

/// Optional download metadata stored together as one JSON column.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct DownloadDetails {
    /// Audio languages the user kept; empty means all.
    pub audio_langs: Vec<String>,
    /// Languages that were requested but could not be fetched.
    pub missing_audio: Vec<String>,
    /// Provider that served the file (anime).
    pub source: String,
    /// Actual video height that was saved; 0 when unknown.
    pub height: u32,
    /// Set while a finished file is fetched again; it is kept if that attempt fails.
    #[serde(skip_serializing_if = "std::ops::Not::not")]
    pub refetching: bool,
    /// Intro/outro ranges for offline playback.
    pub skip_ranges: crate::anime::SkipRanges,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SkipRange {
    pub ott: String,
    pub title_id: String,
    pub intro_start: f64,
    pub intro_end: f64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SavedTvRecord {
    pub device_id: String,
    pub name: String,
    pub host: String,
    pub port: u16,
    pub pair_token: String,
    pub last_used_at: i64,
}

/// Handle to the shared database. Personal queries are filtered by the active profile, or by
/// `owner` for handles created with `pin`, `for_session` or `for_playback`.
pub struct AppDb {
    conn: Arc<Mutex<Connection>>,
    default_download_dir: String,
    session: Arc<Mutex<SessionState>>,
    pin_gate: Arc<Mutex<()>>,
    owner: Option<String>,
}

impl AppDb {
    pub fn open(path: &Path) -> Result<Self, DbError> {
        if let Some(parent) = path.parent() {
            let _ = std::fs::create_dir_all(parent);
        }
        Self::from_connection(Connection::open(path)?)
    }

    fn from_connection(conn: Connection) -> Result<Self, DbError> {
        let db = Self {
            conn: Arc::new(Mutex::new(conn)),
            default_download_dir: String::new(),
            session: Arc::default(),
            pin_gate: Arc::default(),
            owner: None,
        };
        db.init_schema()?;
        db.auto_select()?;
        Ok(db)
    }

    pub fn with_default_download_dir(mut self, dir: impl Into<String>) -> Self {
        self.default_download_dir = dir.into();
        self
    }

    pub fn default_download_dir(&self) -> &str {
        &self.default_download_dir
    }

    #[cfg(test)]
    pub fn open_in_memory() -> Result<Self, DbError> {
        Self::from_connection(Connection::open_in_memory()?)
    }

    fn init_schema(&self) -> Result<(), DbError> {
        let mut conn = self.conn.lock().map_err(|_| DbError::Lock)?;
        conn.execute_batch(
            "
            PRAGMA journal_mode = WAL;
            PRAGMA synchronous = NORMAL;
            PRAGMA temp_store = MEMORY;
            PRAGMA cache_size = -16000;
            PRAGMA mmap_size = 67108864;

            CREATE TABLE IF NOT EXISTS kv (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS watch_progress (
                ott TEXT NOT NULL,
                content_id TEXT NOT NULL,
                title_id TEXT NOT NULL,
                season_id TEXT NOT NULL DEFAULT '',
                title TEXT NOT NULL,
                ep_label TEXT NOT NULL DEFAULT '',
                ep_title TEXT NOT NULL DEFAULT '',
                poster TEXT NOT NULL DEFAULT '',
                backdrop TEXT NOT NULL DEFAULT '',
                position_sec REAL NOT NULL DEFAULT 0,
                duration_sec REAL NOT NULL DEFAULT 0,
                position_ms INTEGER NOT NULL DEFAULT 0,
                duration_ms INTEGER NOT NULL DEFAULT 0,
                completed INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL,
                next_content_id TEXT NOT NULL DEFAULT '',
                next_season_id TEXT NOT NULL DEFAULT '',
                next_season_num INTEGER NOT NULL DEFAULT 0,
                next_episode_num INTEGER NOT NULL DEFAULT 0,
                next_episode_title TEXT NOT NULL DEFAULT '',
                next_still_url TEXT NOT NULL DEFAULT '',
                series_finished INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (ott, content_id)
            );

            CREATE TABLE IF NOT EXISTS watchlist (
                ott TEXT NOT NULL,
                title_id TEXT NOT NULL,
                kind TEXT NOT NULL DEFAULT 'movie',
                title TEXT NOT NULL,
                year TEXT NOT NULL DEFAULT '',
                poster TEXT NOT NULL DEFAULT '',
                backdrop TEXT NOT NULL DEFAULT '',
                added_at INTEGER NOT NULL,
                PRIMARY KEY (ott, title_id)
            );

            CREATE TABLE IF NOT EXISTS track_prefs (
                ott TEXT NOT NULL,
                title_id TEXT NOT NULL,
                audio_lang TEXT,
                sub_lang TEXT,
                sub_offset_ms INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY (ott, title_id)
            );

            CREATE TABLE IF NOT EXISTS catalog_cache (
                cache_key TEXT PRIMARY KEY,
                payload TEXT NOT NULL,
                expires_at INTEGER NOT NULL
            );

            CREATE TABLE IF NOT EXISTS downloads (
                id TEXT PRIMARY KEY,
                ott TEXT NOT NULL,
                title_id TEXT NOT NULL,
                content_id TEXT NOT NULL,
                title TEXT NOT NULL,
                ep_label TEXT NOT NULL DEFAULT '',
                poster TEXT NOT NULL DEFAULT '',
                quality TEXT NOT NULL DEFAULT 'best',
                audio_lang TEXT NOT NULL DEFAULT '',
                status TEXT NOT NULL,
                progress REAL NOT NULL DEFAULT 0,
                bytes_written INTEGER NOT NULL DEFAULT 0,
                file_path TEXT NOT NULL DEFAULT '',
                error TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                audio_tracks_json TEXT NOT NULL DEFAULT '[]',
                subtitle_tracks_json TEXT NOT NULL DEFAULT '[]',
                details_json TEXT NOT NULL DEFAULT '{}'
            );

            CREATE TABLE IF NOT EXISTS skip_ranges (
                ott TEXT NOT NULL,
                title_id TEXT NOT NULL,
                intro_start REAL NOT NULL,
                intro_end REAL NOT NULL,
                PRIMARY KEY (ott, title_id)
            );

            CREATE TABLE IF NOT EXISTS title_aspect_ratings (
                ott TEXT NOT NULL,
                title_id TEXT NOT NULL,
                title TEXT NOT NULL,
                imdb_id TEXT NOT NULL DEFAULT '',
                aspect TEXT NOT NULL,
                rating INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY (ott, title_id, aspect)
            );

            CREATE TABLE IF NOT EXISTS dismissed_recommendations (
                dismiss_key TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                imdb_id TEXT NOT NULL DEFAULT '',
                updated_at INTEGER NOT NULL
            );

            CREATE TABLE IF NOT EXISTS rec_feedback (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                imdb_id TEXT NOT NULL DEFAULT '',
                ott TEXT NOT NULL,
                title_id TEXT NOT NULL,
                top_aspect TEXT NOT NULL DEFAULT '',
                action TEXT NOT NULL,
                created_at INTEGER NOT NULL
            );

            CREATE TABLE IF NOT EXISTS paired_tvs (
                device_id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                host TEXT NOT NULL,
                port INTEGER NOT NULL DEFAULT 8787,
                pair_token TEXT NOT NULL,
                last_used_at INTEGER NOT NULL DEFAULT 0
            );
            ",
        )?;
        Self::migrate_watch_progress(&conn)?;
        Self::migrate_downloads(&conn)?;
        profiles::migrate(&mut conn)?;
        Ok(())
    }

    /// In-place migration for legacy databases whose `downloads` table predates persisted
    /// multi-audio and subtitle track metadata columns.
    fn migrate_downloads(conn: &Connection) -> Result<(), DbError> {
        let mut stmt = conn.prepare("PRAGMA table_info(downloads)")?;
        let existing_cols: HashSet<String> = stmt
            .query_map([], |r| r.get::<_, String>(1))?
            .flatten()
            .collect();
        drop(stmt);

        let migrations = [
            (
                "audio_tracks_json",
                "ALTER TABLE downloads ADD COLUMN audio_tracks_json TEXT NOT NULL DEFAULT '[]'",
            ),
            (
                "subtitle_tracks_json",
                "ALTER TABLE downloads ADD COLUMN subtitle_tracks_json TEXT NOT NULL DEFAULT '[]'",
            ),
            (
                "details_json",
                "ALTER TABLE downloads ADD COLUMN details_json TEXT NOT NULL DEFAULT '{}'",
            ),
        ];

        for (col, ddl) in migrations {
            if !existing_cols.contains(col) {
                conn.execute(ddl, [])?;
            }
        }
        Ok(())
    }

    /// In-place migration for legacy databases whose `watch_progress` table only stored
    /// `position_sec` / `duration_sec`: adds millisecond + Up Next columns and backfills
    /// existing progress values losslessly.
    fn migrate_watch_progress(conn: &Connection) -> Result<(), DbError> {
        let mut stmt = conn.prepare("PRAGMA table_info(watch_progress)")?;
        let existing_cols: HashSet<String> = stmt
            .query_map([], |r| r.get::<_, String>(1))?
            .flatten()
            .collect();
        drop(stmt);

        let migrations = [
            (
                "position_ms",
                "ALTER TABLE watch_progress ADD COLUMN position_ms INTEGER NOT NULL DEFAULT 0",
            ),
            (
                "duration_ms",
                "ALTER TABLE watch_progress ADD COLUMN duration_ms INTEGER NOT NULL DEFAULT 0",
            ),
            (
                "next_content_id",
                "ALTER TABLE watch_progress ADD COLUMN next_content_id TEXT NOT NULL DEFAULT ''",
            ),
            (
                "next_season_id",
                "ALTER TABLE watch_progress ADD COLUMN next_season_id TEXT NOT NULL DEFAULT ''",
            ),
            (
                "next_season_num",
                "ALTER TABLE watch_progress ADD COLUMN next_season_num INTEGER NOT NULL DEFAULT 0",
            ),
            (
                "next_episode_num",
                "ALTER TABLE watch_progress ADD COLUMN next_episode_num INTEGER NOT NULL DEFAULT 0",
            ),
            (
                "next_episode_title",
                "ALTER TABLE watch_progress ADD COLUMN next_episode_title TEXT NOT NULL DEFAULT ''",
            ),
            (
                "next_still_url",
                "ALTER TABLE watch_progress ADD COLUMN next_still_url TEXT NOT NULL DEFAULT ''",
            ),
            (
                "series_finished",
                "ALTER TABLE watch_progress ADD COLUMN series_finished INTEGER NOT NULL DEFAULT 0",
            ),
        ];

        for (col, ddl) in migrations {
            if !existing_cols.contains(col) {
                conn.execute(ddl, [])?;
            }
        }

        // Losslessly backfill ms columns from legacy seconds columns where ms has not been set yet.
        conn.execute(
            "UPDATE watch_progress
             SET position_ms = CAST(ROUND(MAX(position_sec, 0.0) * 1000.0) AS INTEGER),
                 duration_ms = CAST(ROUND(MAX(duration_sec, 0.0) * 1000.0) AS INTEGER)
             WHERE position_ms = 0 AND duration_ms = 0
               AND (position_sec > 0 OR duration_sec > 0)",
            [],
        )?;

        Ok(())
    }

    pub fn get_kv(&self, key: &str) -> Result<Option<String>, DbError> {
        let conn = self.conn.lock().map_err(|_| DbError::Lock)?;
        let val = conn
            .query_row("SELECT value FROM kv WHERE key = ?1", params![key], |r| {
                r.get::<_, String>(0)
            })
            .optional()?;
        Ok(val)
    }

    pub fn set_kv(&self, key: &str, value: &str) -> Result<(), DbError> {
        let conn = self.conn.lock().map_err(|_| DbError::Lock)?;
        conn.execute(
            "INSERT INTO kv (key, value) VALUES (?1, ?2)
             ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            params![key, value],
        )?;
        Ok(())
    }

    pub fn get_token(&self) -> Result<Option<String>, DbError> {
        self.get_kv("usertoken")
            .map(|opt| opt.filter(|s| !s.trim().is_empty()))
    }

    pub fn set_token(&self, token: &str) -> Result<(), DbError> {
        self.set_kv("usertoken", token.trim())
    }

    /// Never requires a profile: viewer-specific fields read as defaults without one.
    pub fn get_settings(&self) -> Result<AppSettings, DbError> {
        let mut settings = if let Some(raw) = self.get_kv("settings")? {
            serde_json::from_str::<AppSettings>(&raw).unwrap_or_default()
        } else {
            AppSettings::default()
        };
        let personal = match self.scope() {
            Ok((conn, profile)) => conn
                .query_row(
                    "SELECT settings_json FROM profiles WHERE id = ?1",
                    params![profile],
                    |r| r.get::<_, Option<String>>(0),
                )?
                .and_then(|raw| serde_json::from_str::<AppSettings>(&raw).ok())
                .unwrap_or_default(),
            Err(DbError::NoProfile | DbError::ProfileNotFound) => AppSettings::default(),
            Err(e) => return Err(e),
        };
        copy_personal_settings(&personal, &mut settings);
        settings.api_config = settings.api_config.normalized();
        if settings.download_dir.trim().is_empty() && !self.default_download_dir.is_empty() {
            settings.download_dir = self.default_download_dir.clone();
        }
        Ok(settings)
    }

    /// Saves shared fields always, and viewer-specific fields only for the current profile.
    pub fn save_settings(&self, settings: &AppSettings) -> Result<(), DbError> {
        let mut normalized = settings.clone();
        normalized.api_config = normalized.api_config.normalized();
        match self.scope() {
            Ok((conn, profile)) => {
                let json = serde_json::to_string(&normalized).unwrap_or_default();
                conn.execute(
                    "UPDATE profiles SET settings_json = ?2 WHERE id = ?1",
                    params![profile, json],
                )?;
            }
            Err(DbError::NoProfile | DbError::ProfileNotFound) => {}
            Err(e) => return Err(e),
        }
        copy_personal_settings(&AppSettings::default(), &mut normalized);
        let json = serde_json::to_string(&normalized).unwrap_or_default();
        self.set_kv("settings", &json)
    }

    pub fn upsert_progress(&self, item: &WatchProgress) -> Result<(), DbError> {
        let (conn, profile) = self.scope()?;
        let now = Utc::now().timestamp();
        let pos_ms = item.resolved_position_ms().max(0);
        let dur_ms = item.resolved_duration_ms().max(0);
        let pos_sec = (pos_ms as f64) / 1000.0;
        let dur_sec = (dur_ms as f64) / 1000.0;
        let existing: Option<(i64, bool, i64)> = conn
            .query_row(
                "SELECT duration_ms, duration_sec, completed, position_ms
                 FROM watch_progress
                 WHERE ott = ?1 AND content_id = ?2 AND profile_id = ?3",
                params![item.ott, item.content_id, profile],
                |r| {
                    let raw_dur_ms: i64 = r.get(0)?;
                    let raw_dur_sec: f64 = r.get(1)?;
                    let eff_dur = if raw_dur_ms > 0 {
                        raw_dur_ms
                    } else if raw_dur_sec.is_finite() && raw_dur_sec > 0.0 {
                        (raw_dur_sec * 1000.0).round() as i64
                    } else {
                        0
                    };
                    let was_completed = r.get::<_, i32>(2)? != 0;
                    Ok((eff_dur, was_completed, r.get(3)?))
                },
            )
            .optional()?;
        // Repeated reports of the same position are not new playback and keep a title hidden.
        if existing.is_none_or(|(_, _, previous)| (pos_ms - previous).abs() >= 1000) {
            conn.execute(
                "DELETE FROM hidden_continue_watching
                 WHERE profile_id = ?1 AND ott = ?2 AND title_id = ?3",
                params![profile, item.ott, item.title_id],
            )?;
        }
        let (retained_dur_ms, was_completed, _) = existing.unwrap_or((0, false, 0));
        let effective_dur_ms = if dur_ms > 0 { dur_ms } else { retained_dur_ms };
        let completed = if dur_ms == 0 && !item.completed {
            was_completed || is_completed_ms(pos_ms, effective_dur_ms)
        } else {
            item.completed || is_completed_ms(pos_ms, effective_dur_ms)
        };
        conn.execute(
            "INSERT INTO watch_progress (
                ott, content_id, title_id, season_id, title, ep_label, ep_title,
                poster, backdrop, position_sec, duration_sec, position_ms, duration_ms,
                completed, updated_at,
                next_content_id, next_season_id, next_season_num, next_episode_num,
                next_episode_title, next_still_url, series_finished, profile_id
             ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17, ?18, ?19, ?20, ?21, ?22, ?23)
             ON CONFLICT(profile_id, ott, content_id) DO UPDATE SET
                title_id = excluded.title_id,
                season_id = excluded.season_id,
                title = excluded.title,
                ep_label = excluded.ep_label,
                ep_title = excluded.ep_title,
                poster = CASE WHEN excluded.poster != '' THEN excluded.poster ELSE watch_progress.poster END,
                backdrop = CASE WHEN excluded.backdrop != '' THEN excluded.backdrop ELSE watch_progress.backdrop END,
                position_sec = excluded.position_sec,
                duration_sec = CASE WHEN excluded.duration_sec > 0 THEN excluded.duration_sec ELSE watch_progress.duration_sec END,
                position_ms = excluded.position_ms,
                duration_ms = CASE WHEN excluded.duration_ms > 0 THEN excluded.duration_ms ELSE watch_progress.duration_ms END,
                completed = excluded.completed,
                updated_at = excluded.updated_at,
                next_content_id = CASE
                    WHEN excluded.completed = 0 THEN ''
                    WHEN excluded.next_content_id != '' THEN excluded.next_content_id
                    ELSE watch_progress.next_content_id
                END,
                next_season_id = CASE
                    WHEN excluded.completed = 0 THEN ''
                    WHEN excluded.next_season_id != '' THEN excluded.next_season_id
                    ELSE watch_progress.next_season_id
                END,
                next_season_num = CASE
                    WHEN excluded.completed = 0 THEN 0
                    WHEN excluded.next_season_num > 0 THEN excluded.next_season_num
                    ELSE watch_progress.next_season_num
                END,
                next_episode_num = CASE
                    WHEN excluded.completed = 0 THEN 0
                    WHEN excluded.next_episode_num > 0 THEN excluded.next_episode_num
                    ELSE watch_progress.next_episode_num
                END,
                next_episode_title = CASE
                    WHEN excluded.completed = 0 THEN ''
                    WHEN excluded.next_episode_title != '' THEN excluded.next_episode_title
                    ELSE watch_progress.next_episode_title
                END,
                next_still_url = CASE
                    WHEN excluded.completed = 0 THEN ''
                    WHEN excluded.next_still_url != '' THEN excluded.next_still_url
                    ELSE watch_progress.next_still_url
                END,
                series_finished = CASE
                    WHEN excluded.completed = 0 THEN 0
                    WHEN excluded.series_finished != 0 THEN 1
                    ELSE watch_progress.series_finished
                END",
            params![
                item.ott,
                item.content_id,
                item.title_id,
                item.season_id,
                item.title,
                item.ep_label,
                item.ep_title,
                item.poster,
                item.backdrop,
                pos_sec,
                dur_sec,
                pos_ms,
                dur_ms,
                i32::from(completed),
                now,
                item.next_content_id,
                item.next_season_id,
                item.next_season_num,
                item.next_episode_num,
                item.next_episode_title,
                item.next_still_url,
                i32::from(item.series_finished),
                profile,
            ],
        )?;
        Ok(())
    }

    /// Persists a resolved next-episode reference onto an existing watch progress row.
    pub fn save_next_episode(
        &self,
        ott: &str,
        content_id: &str,
        next: &NextEpisodeRef,
    ) -> Result<(), DbError> {
        let (conn, profile) = self.scope()?;
        conn.execute(
            "UPDATE watch_progress
             SET next_content_id = ?3,
                 next_season_id = ?4,
                 next_season_num = ?5,
                 next_episode_num = ?6,
                 next_episode_title = ?7,
                 next_still_url = ?8,
                 series_finished = 0
             WHERE ott = ?1 AND content_id = ?2 AND profile_id = ?9",
            params![
                ott,
                content_id,
                next.content_id,
                next.season_id,
                next.season_num,
                next.episode_num,
                next.episode_title,
                next.still_url,
                profile,
            ],
        )?;
        Ok(())
    }

    /// Marks the given episode/title row as having finished the series (no further episodes).
    pub fn mark_series_finished(&self, ott: &str, content_id: &str) -> Result<(), DbError> {
        let (conn, profile) = self.scope()?;
        conn.execute(
            "UPDATE watch_progress
             SET next_content_id = '',
                 next_season_id = '',
                 next_season_num = 0,
                 next_episode_num = 0,
                 next_episode_title = '',
                 next_still_url = '',
                 series_finished = 1,
                 completed = 1
             WHERE ott = ?1 AND content_id = ?2 AND profile_id = ?3",
            params![ott, content_id, profile],
        )?;
        Ok(())
    }

    /// Fetches a single watch progress row by `(ott, content_id)`.
    pub fn get_progress(
        &self,
        ott: &str,
        content_id: &str,
    ) -> Result<Option<WatchProgress>, DbError> {
        let (conn, profile) = self.scope()?;
        let row = conn
            .query_row(
                "SELECT ott, content_id, title_id, season_id, title, ep_label, ep_title,
                        poster, backdrop, position_sec, duration_sec, position_ms, duration_ms,
                        completed, updated_at,
                        next_content_id, next_season_id, next_season_num, next_episode_num,
                        next_episode_title, next_still_url, series_finished
                 FROM watch_progress
                 WHERE ott = ?1 AND content_id = ?2 AND profile_id = ?3",
                params![ott, content_id, profile],
                row_to_progress,
            )
            .optional()?;
        Ok(row)
    }

    /// Returns the most recent unfinished item (or completed episode with a persisted Up Next
    /// target) per `(ott, title_id)` using the shared resume visibility rules.
    pub fn continue_watching(&self, limit: usize) -> Result<Vec<WatchProgress>, DbError> {
        let (conn, profile) = self.scope()?;
        let mut stmt = conn.prepare(
            "SELECT ott, content_id, title_id, season_id, title, ep_label, ep_title,
                    poster, backdrop, position_sec, duration_sec, position_ms, duration_ms,
                    completed, updated_at,
                    next_content_id, next_season_id, next_season_num, next_episode_num,
                    next_episode_title, next_still_url, series_finished
             FROM watch_progress
             WHERE profile_id = ?1 AND NOT EXISTS (
                 SELECT 1 FROM hidden_continue_watching h
                 WHERE h.profile_id = ?1 AND h.ott = watch_progress.ott
                   AND h.title_id = watch_progress.title_id)
             ORDER BY updated_at DESC
             LIMIT 120",
        )?;
        let rows: Vec<WatchProgress> = stmt
            .query_map(params![profile], row_to_progress)?
            .flatten()
            .collect();

        let mut group_order: Vec<(String, String)> = Vec::new();
        let mut grouped: HashMap<(String, String), Vec<WatchProgress>> = HashMap::new();
        for row in rows {
            let key = (row.ott.clone(), row.title_id.clone());
            if !grouped.contains_key(&key) {
                group_order.push(key.clone());
            }
            grouped.entry(key).or_default().push(row);
        }

        let mut out = Vec::new();
        for key in group_order {
            if out.len() >= limit {
                break;
            }
            let Some(group) = grouped.remove(&key) else {
                continue;
            };
            let Some(newest) = group.first() else {
                continue;
            };
            if crate::resume::is_progress_continue_watching_visible(newest) {
                out.push(newest.clone());
                continue;
            }
            if newest.is_series() {
                let pos_ms = newest.resolved_position_ms().max(0);
                let dur_ms = newest.resolved_duration_ms().max(0);
                let newest_completed = newest.completed || is_completed_ms(pos_ms, dur_ms);
                if !newest_completed && pos_ms < 5_000 {
                    let has_prior_up_next = group[1..].iter().take_while(|older| !older.series_finished).any(|older| {
                        let o_pos = older.resolved_position_ms().max(0);
                        let o_dur = older.resolved_duration_ms().max(0);
                        let o_completed = older.completed || is_completed_ms(o_pos, o_dur);
                        o_completed && !older.next_content_id.trim().is_empty()
                    });
                    if has_prior_up_next {
                        out.push(newest.clone());
                    }
                }
            }
        }
        Ok(out)
    }

    /// Hides a title until it is played again. Progress and History are preserved.
    pub fn remove_continue_watching(&self, ott: &str, title_id: &str) -> Result<(), DbError> {
        let (conn, profile) = self.scope()?;
        conn.execute(
            "INSERT OR REPLACE INTO hidden_continue_watching (profile_id, ott, title_id, hidden_at)
             VALUES (?1, ?2, ?3, ?4)",
            params![profile, ott, title_id, Utc::now().timestamp()],
        )?;
        Ok(())
    }

    /// The most recently watched row of every title, newest first.
    pub fn history(&self, limit: usize, offset: usize) -> Result<Vec<WatchProgress>, DbError> {
        let (conn, profile) = self.scope()?;
        let mut stmt = conn.prepare(
            "SELECT ott, content_id, title_id, season_id, title, ep_label, ep_title,
                    poster, backdrop, position_sec, duration_sec, position_ms, duration_ms,
                    completed, updated_at,
                    next_content_id, next_season_id, next_season_num, next_episode_num,
                    next_episode_title, next_still_url, series_finished
             FROM (SELECT *, ROW_NUMBER() OVER (
                       PARTITION BY ott, title_id ORDER BY updated_at DESC, rowid DESC) AS rank
                   FROM watch_progress WHERE profile_id = ?1)
             WHERE rank = 1
             ORDER BY updated_at DESC, title_id
             LIMIT ?2 OFFSET ?3",
        )?;
        let rows = stmt.query_map(params![profile, limit as i64, offset as i64], row_to_progress)?;
        Ok(rows.collect::<Result<_, _>>()?)
    }

    /// Forgets resume points and watched markers for a title. Bookmarks are preserved.
    pub fn remove_from_history(&self, ott: &str, title_id: &str) -> Result<(), DbError> {
        self.forget_history(Some((ott, title_id)))
    }

    pub fn clear_history(&self) -> Result<(), DbError> {
        self.forget_history(None)
    }

    fn forget_history(&self, title: Option<(&str, &str)>) -> Result<(), DbError> {
        let (mut conn, profile) = self.scope()?;
        let (ott, title_id) = title.unzip();
        let tx = conn.transaction()?;
        // The removal time stops a periodic TV import from restoring what was just removed.
        tx.execute(
            "INSERT OR REPLACE INTO removed_history (profile_id, ott, title_id, removed_at)
             SELECT profile_id, ott, title_id, MAX(MAX(updated_at), ?4) FROM watch_progress
             WHERE profile_id = ?1 AND (?2 IS NULL OR (ott = ?2 AND title_id = ?3))
             GROUP BY ott, title_id",
            params![profile, ott, title_id, Utc::now().timestamp()],
        )?;
        for table in ["watch_progress", "hidden_continue_watching"] {
            tx.execute(
                &format!(
                    "DELETE FROM {table}
                     WHERE profile_id = ?1 AND (?2 IS NULL OR (ott = ?2 AND title_id = ?3))"
                ),
                params![profile, ott, title_id],
            )?;
        }
        tx.commit()?;
        Ok(())
    }

    pub fn title_progress(
        &self,
        ott: &str,
        title_id: &str,
    ) -> Result<HashMap<String, WatchProgress>, DbError> {
        let (conn, profile) = self.scope()?;
        let mut stmt = conn.prepare(
            "SELECT ott, content_id, title_id, season_id, title, ep_label, ep_title,
                    poster, backdrop, position_sec, duration_sec, position_ms, duration_ms,
                    completed, updated_at,
                    next_content_id, next_season_id, next_season_num, next_episode_num,
                    next_episode_title, next_still_url, series_finished
             FROM watch_progress
             WHERE ott = ?1 AND title_id = ?2 AND profile_id = ?3
             ORDER BY updated_at DESC",
        )?;
        let rows = stmt.query_map(params![ott, title_id, profile], row_to_progress)?;
        let mut map = HashMap::new();
        for row in rows.flatten() {
            map.insert(row.content_id.clone(), row);
        }
        Ok(map)
    }

    pub fn list_watchlist(&self) -> Result<Vec<WatchlistItem>, DbError> {
        let (conn, profile) = self.scope()?;
        let mut stmt = conn.prepare(
            "SELECT ott, title_id, kind, title, year, poster, backdrop, added_at
             FROM watchlist WHERE profile_id = ?1 ORDER BY added_at DESC",
        )?;
        let rows = stmt.query_map(params![profile], |r| {
            Ok(WatchlistItem {
                ott: r.get(0)?,
                title_id: r.get(1)?,
                kind: r.get(2)?,
                title: r.get(3)?,
                year: r.get(4)?,
                poster: r.get(5)?,
                backdrop: r.get(6)?,
                added_at: r.get(7)?,
            })
        })?;
        Ok(rows.flatten().collect())
    }

    /// Imports may finish after a user has bookmarked the same title in another view.
    pub fn add_watchlist(&self, item: &WatchlistItem) -> Result<bool, DbError> {
        let (conn, profile) = self.scope()?;
        Ok(conn.execute(
            "INSERT INTO watchlist (ott, title_id, kind, title, year, poster, backdrop, added_at, profile_id)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)
             ON CONFLICT(profile_id, ott, title_id) DO NOTHING",
            params![
                item.ott, item.title_id, item.kind, item.title, item.year,
                item.poster, item.backdrop, Utc::now().timestamp(), profile,
            ],
        )? == 1)
    }

    pub fn toggle_watchlist(&self, item: &WatchlistItem) -> Result<bool, DbError> {
        let (conn, profile) = self.scope()?;
        let exists: Option<i64> = conn
            .query_row(
                "SELECT 1 FROM watchlist WHERE ott = ?1 AND title_id = ?2 AND profile_id = ?3",
                params![item.ott, item.title_id, profile],
                |r| r.get(0),
            )
            .optional()?;
        if exists.is_some() {
            conn.execute(
                "DELETE FROM watchlist WHERE ott = ?1 AND title_id = ?2 AND profile_id = ?3",
                params![item.ott, item.title_id, profile],
            )?;
            Ok(false)
        } else {
            let now = Utc::now().timestamp();
            conn.execute(
                "INSERT INTO watchlist (ott, title_id, kind, title, year, poster, backdrop, added_at, profile_id)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)",
                params![
                    item.ott,
                    item.title_id,
                    item.kind,
                    item.title,
                    item.year,
                    item.poster,
                    item.backdrop,
                    now,
                    profile,
                ],
            )?;
            Ok(true)
        }
    }

    pub fn is_in_watchlist(&self, ott: &str, title_id: &str) -> Result<bool, DbError> {
        let (conn, profile) = self.scope()?;
        let exists: Option<i64> = conn
            .query_row(
                "SELECT 1 FROM watchlist WHERE ott = ?1 AND title_id = ?2 AND profile_id = ?3",
                params![ott, title_id, profile],
                |r| r.get(0),
            )
            .optional()?;
        Ok(exists.is_some())
    }

    pub fn get_track_pref(&self, ott: &str, title_id: &str) -> Result<Option<TrackPref>, DbError> {
        let (conn, profile) = self.scope()?;
        let pref = conn
            .query_row(
                "SELECT ott, title_id, audio_lang, sub_lang, sub_offset_ms
                 FROM track_prefs WHERE ott = ?1 AND title_id = ?2 AND profile_id = ?3",
                params![ott, title_id, profile],
                |r| {
                    Ok(TrackPref {
                        ott: r.get(0)?,
                        title_id: r.get(1)?,
                        audio_lang: r.get(2)?,
                        sub_lang: r.get(3)?,
                        sub_offset_ms: r.get(4)?,
                    })
                },
            )
            .optional()?;
        Ok(pref)
    }

    pub fn save_track_pref(&self, pref: &TrackPref) -> Result<(), DbError> {
        let (conn, profile) = self.scope()?;
        let now = Utc::now().timestamp();
        conn.execute(
            "INSERT INTO track_prefs (ott, title_id, audio_lang, sub_lang, sub_offset_ms, updated_at, profile_id)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)
             ON CONFLICT(profile_id, ott, title_id) DO UPDATE SET
                audio_lang = COALESCE(excluded.audio_lang, track_prefs.audio_lang),
                sub_lang = COALESCE(excluded.sub_lang, track_prefs.sub_lang),
                sub_offset_ms = excluded.sub_offset_ms,
                updated_at = excluded.updated_at",
            params![
                pref.ott,
                pref.title_id,
                pref.audio_lang,
                pref.sub_lang,
                pref.sub_offset_ms,
                now,
                profile,
            ],
        )?;
        Ok(())
    }

    pub fn get_catalog_cache(&self, key: &str) -> Result<Option<String>, DbError> {
        let conn = self.conn.lock().map_err(|_| DbError::Lock)?;
        let now = Utc::now().timestamp();
        let val = conn
            .query_row(
                "SELECT payload FROM catalog_cache WHERE cache_key = ?1 AND expires_at > ?2",
                params![key, now],
                |r| r.get::<_, String>(0),
            )
            .optional()?;
        Ok(val)
    }

    /// Reads a catalog cache entry even if expired, returning `(payload, is_fresh)`.
    pub fn get_catalog_cache_with_stale(&self, key: &str) -> Result<Option<(String, bool)>, DbError> {
        let conn = self.conn.lock().map_err(|_| DbError::Lock)?;
        let now = Utc::now().timestamp();
        let val = conn
            .query_row(
                "SELECT payload, expires_at FROM catalog_cache WHERE cache_key = ?1",
                params![key],
                |r| {
                    let payload: String = r.get(0)?;
                    let expires_at: i64 = r.get(1)?;
                    Ok((payload, expires_at > now))
                },
            )
            .optional()?;
        Ok(val)
    }

    pub fn set_catalog_cache(&self, key: &str, payload: &str, ttl_sec: i64) -> Result<(), DbError> {
        let conn = self.conn.lock().map_err(|_| DbError::Lock)?;
        let exp = Utc::now().timestamp() + ttl_sec;
        conn.execute(
            "INSERT INTO catalog_cache (cache_key, payload, expires_at) VALUES (?1, ?2, ?3)
             ON CONFLICT(cache_key) DO UPDATE SET payload = excluded.payload, expires_at = excluded.expires_at",
            params![key, payload, exp],
        )?;
        Ok(())
    }

    pub fn clear_catalog_cache(&self) -> Result<(), DbError> {
        let conn = self.conn.lock().map_err(|_| DbError::Lock)?;
        conn.execute("DELETE FROM catalog_cache", [])?;
        Ok(())
    }

    pub fn prune_expired_catalog_cache(&self) -> Result<usize, DbError> {
        let conn = self.conn.lock().map_err(|_| DbError::Lock)?;
        let now = Utc::now().timestamp();
        let deleted = conn.execute(
            "DELETE FROM catalog_cache WHERE expires_at <= ?1",
            params![now],
        )?;
        Ok(deleted)
    }

    pub fn upsert_download(&self, rec: &DownloadRecord) -> Result<(), DbError> {
        let conn = self.conn.lock().map_err(|_| DbError::Lock)?;
        let audio_tracks_json =
            serde_json::to_string(&rec.audio_tracks).unwrap_or_else(|_| "[]".to_string());
        let subtitle_tracks_json =
            serde_json::to_string(&rec.subtitle_tracks).unwrap_or_else(|_| "[]".to_string());
        let details_json = serde_json::to_string(&rec.details).unwrap_or_else(|_| "{}".to_string());
        conn.execute(
            "INSERT INTO downloads (
                id, ott, title_id, content_id, title, ep_label, poster, quality, audio_lang,
                status, progress, bytes_written, file_path, error, created_at, updated_at,
                audio_tracks_json, subtitle_tracks_json, details_json
             ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17, ?18, ?19)
             ON CONFLICT(id) DO UPDATE SET
                status = excluded.status,
                progress = excluded.progress,
                bytes_written = excluded.bytes_written,
                file_path = excluded.file_path,
                error = excluded.error,
                updated_at = excluded.updated_at,
                audio_tracks_json = excluded.audio_tracks_json,
                subtitle_tracks_json = excluded.subtitle_tracks_json,
                quality = excluded.quality,
                audio_lang = excluded.audio_lang,
                details_json = excluded.details_json",
            params![
                rec.id,
                rec.ott,
                rec.title_id,
                rec.content_id,
                rec.title,
                rec.ep_label,
                rec.poster,
                rec.quality,
                rec.audio_lang,
                rec.status,
                rec.progress,
                rec.bytes_written as i64,
                rec.file_path,
                rec.error,
                rec.created_at,
                rec.updated_at,
                audio_tracks_json,
                subtitle_tracks_json,
                details_json,
            ],
        )?;
        Ok(())
    }

    /// Updates an existing download row without resurrecting a row that has been deleted.
    /// Returns `Ok(true)` if the row existed and was updated.
    pub fn update_download_if_exists(&self, rec: &DownloadRecord) -> Result<bool, DbError> {
        let conn = self.conn.lock().map_err(|_| DbError::Lock)?;
        let audio_tracks_json =
            serde_json::to_string(&rec.audio_tracks).unwrap_or_else(|_| "[]".to_string());
        let subtitle_tracks_json =
            serde_json::to_string(&rec.subtitle_tracks).unwrap_or_else(|_| "[]".to_string());
        let details_json = serde_json::to_string(&rec.details).unwrap_or_else(|_| "{}".to_string());
        let affected = conn.execute(
            "UPDATE downloads
             SET status = ?2,
                 progress = ?3,
                 bytes_written = ?4,
                 file_path = ?5,
                 error = ?6,
                 updated_at = ?7,
                 audio_tracks_json = ?8,
                 subtitle_tracks_json = ?9,
                 details_json = ?10
             WHERE id = ?1",
            params![
                rec.id,
                rec.status,
                rec.progress,
                rec.bytes_written as i64,
                rec.file_path,
                rec.error,
                rec.updated_at,
                audio_tracks_json,
                subtitle_tracks_json,
                details_json,
            ],
        )?;
        Ok(affected > 0)
    }

    /// Lightweight progress write used while a transfer is running.
    pub fn update_download_progress(
        &self,
        id: &str,
        progress: f64,
        bytes_written: u64,
    ) -> Result<bool, DbError> {
        let conn = self.conn.lock().map_err(|_| DbError::Lock)?;
        let affected = conn.execute(
            "UPDATE downloads SET progress = ?2, bytes_written = ?3, updated_at = ?4 WHERE id = ?1",
            params![id, progress, bytes_written as i64, Utc::now().timestamp()],
        )?;
        Ok(affected > 0)
    }

    pub fn list_downloads(&self) -> Result<Vec<DownloadRecord>, DbError> {
        let conn = self.conn.lock().map_err(|_| DbError::Lock)?;
        let mut stmt = conn.prepare(
            "SELECT id, ott, title_id, content_id, title, ep_label, poster, quality, audio_lang,
                    status, progress, bytes_written, file_path, error, created_at, updated_at,
                    audio_tracks_json, subtitle_tracks_json, details_json
             FROM downloads ORDER BY created_at DESC",
        )?;
        let rows = stmt.query_map([], row_to_download)?;
        Ok(rows.flatten().collect())
    }

    pub fn get_download(&self, id: &str) -> Result<Option<DownloadRecord>, DbError> {
        let conn = self.conn.lock().map_err(|_| DbError::Lock)?;
        let rec = conn
            .query_row(
                "SELECT id, ott, title_id, content_id, title, ep_label, poster, quality, audio_lang,
                        status, progress, bytes_written, file_path, error, created_at, updated_at,
                        audio_tracks_json, subtitle_tracks_json, details_json
                 FROM downloads WHERE id = ?1",
                params![id],
                row_to_download,
            )
            .optional()?;
        Ok(rec)
    }

    pub fn delete_download(&self, id: &str) -> Result<Option<String>, DbError> {
        let existing = self.get_download(id)?;
        let conn = self.conn.lock().map_err(|_| DbError::Lock)?;
        conn.execute("DELETE FROM downloads WHERE id = ?1", params![id])?;
        Ok(existing.map(|d| d.file_path))
    }

    pub fn mark_interrupted_downloads_paused(&self) -> Result<(), DbError> {
        let conn = self.conn.lock().map_err(|_| DbError::Lock)?;
        conn.execute(
            "UPDATE downloads SET status = 'paused' WHERE status IN ('downloading', 'queued')",
            [],
        )?;
        Ok(())
    }

    pub fn get_skip_range(&self, ott: &str, title_id: &str) -> Result<Option<SkipRange>, DbError> {
        let conn = self.conn.lock().map_err(|_| DbError::Lock)?;
        let res = conn
            .query_row(
                "SELECT ott, title_id, intro_start, intro_end FROM skip_ranges WHERE ott = ?1 AND title_id = ?2",
                params![ott, title_id],
                |r| {
                    Ok(SkipRange {
                        ott: r.get(0)?,
                        title_id: r.get(1)?,
                        intro_start: r.get(2)?,
                        intro_end: r.get(3)?,
                    })
                },
            )
            .optional()?;
        Ok(res)
    }

    pub fn save_skip_range(&self, range: &SkipRange) -> Result<(), DbError> {
        let conn = self.conn.lock().map_err(|_| DbError::Lock)?;
        conn.execute(
            "INSERT INTO skip_ranges (ott, title_id, intro_start, intro_end) VALUES (?1, ?2, ?3, ?4)
             ON CONFLICT(ott, title_id) DO UPDATE SET intro_start = excluded.intro_start, intro_end = excluded.intro_end",
            params![range.ott, range.title_id, range.intro_start, range.intro_end],
        )?;
        Ok(())
    }

    pub fn all_watch_progress(&self, limit: usize) -> Result<Vec<WatchProgress>, DbError> {
        let (conn, profile) = self.scope()?;
        let mut stmt = conn.prepare(
            "SELECT ott, content_id, title_id, season_id, title, ep_label, ep_title,
                    poster, backdrop, position_sec, duration_sec, position_ms, duration_ms,
                    completed, updated_at,
                    next_content_id, next_season_id, next_season_num, next_episode_num,
                    next_episode_title, next_still_url, series_finished
             FROM watch_progress
             WHERE profile_id = ?2
             ORDER BY updated_at DESC
             LIMIT ?1",
        )?;
        let rows = stmt.query_map(params![limit as i64, profile], row_to_progress)?;
        Ok(rows.flatten().collect())
    }

    pub fn all_track_prefs(&self) -> Result<Vec<TrackPref>, DbError> {
        let (conn, profile) = self.scope()?;
        let mut stmt = conn.prepare(
            "SELECT ott, title_id, audio_lang, sub_lang, sub_offset_ms
             FROM track_prefs
             WHERE profile_id = ?1
             ORDER BY updated_at DESC
             LIMIT 100",
        )?;
        let rows = stmt.query_map(params![profile], |r| {
            Ok(TrackPref {
                ott: r.get(0)?,
                title_id: r.get(1)?,
                audio_lang: r.get(2)?,
                sub_lang: r.get(3)?,
                sub_offset_ms: r.get(4)?,
            })
        })?;
        Ok(rows.flatten().collect())
    }

    pub fn get_title_aspect_ratings(
        &self,
        ott: &str,
        title_id: &str,
    ) -> Result<HashMap<String, i32>, DbError> {
        let (conn, profile) = self.scope()?;
        let mut stmt = conn.prepare(
            "SELECT aspect, rating FROM title_aspect_ratings WHERE ott = ?1 AND title_id = ?2 AND profile_id = ?3",
        )?;
        let rows = stmt.query_map(params![ott, title_id, profile], |r| {
            Ok((r.get::<_, String>(0)?, r.get::<_, i32>(1)?))
        })?;
        let mut map = HashMap::new();
        for row in rows.flatten() {
            map.insert(row.0, row.1);
        }
        Ok(map)
    }

    pub fn save_title_aspect_ratings(
        &self,
        ott: &str,
        title_id: &str,
        title: &str,
        imdb_id: &str,
        ratings: &HashMap<String, i32>,
    ) -> Result<(), DbError> {
        let (conn, profile) = self.scope()?;
        let now = Utc::now().timestamp();
        conn.execute(
            "DELETE FROM title_aspect_ratings WHERE ott = ?1 AND title_id = ?2 AND profile_id = ?3",
            params![ott, title_id, profile],
        )?;
        for (aspect, &rating) in ratings {
            let clamped = rating.clamp(-1, 2);
            if clamped == 0 {
                continue;
            }
            conn.execute(
                "INSERT INTO title_aspect_ratings (ott, title_id, title, imdb_id, aspect, rating, updated_at, profile_id)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
                params![ott, title_id, title, imdb_id, aspect, clamped, now, profile],
            )?;
        }
        Ok(())
    }

    pub fn clear_title_aspect_ratings(&self, ott: &str, title_id: &str) -> Result<(), DbError> {
        let (conn, profile) = self.scope()?;
        conn.execute(
            "DELETE FROM title_aspect_ratings WHERE ott = ?1 AND title_id = ?2 AND profile_id = ?3",
            params![ott, title_id, profile],
        )?;
        Ok(())
    }

    /// Time-decayed average aspect weight in [-1.0, 1.0] across all rated titles (45-day half-life).
    pub fn get_decayed_aspect_priors(
        &self,
        half_life_days: f64,
    ) -> Result<HashMap<String, f64>, DbError> {
        let (conn, profile) = self.scope()?;
        let now = Utc::now().timestamp();
        let half_life_sec = (half_life_days.max(1.0)) * 86_400.0;
        let mut stmt = conn.prepare(
            "SELECT aspect, rating, updated_at FROM title_aspect_ratings WHERE profile_id = ?1 ORDER BY updated_at DESC LIMIT 500",
        )?;
        let rows = stmt.query_map(params![profile], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, i32>(1)?,
                r.get::<_, i64>(2)?,
            ))
        })?;

        let mut sums: HashMap<String, (f64, f64)> = HashMap::new();
        for (aspect, rating, ts) in rows.flatten() {
            let val = match rating {
                -1 => -1.0,
                1 => 0.55,
                2 => 1.0,
                _ => 0.0,
            };
            if val == 0.0 {
                continue;
            }
            let age_sec = (now - ts).max(0) as f64;
            let decay = 0.5_f64.powf(age_sec / half_life_sec);
            let entry = sums.entry(aspect).or_insert((0.0, 0.0));
            entry.0 += val * decay;
            entry.1 += decay;
        }

        // Apply slight shrinkage toward 0.0 so 1 single rating doesn't overfit wildly.
        let mut out = HashMap::new();
        for (aspect, (num, den)) in sums {
            let shrunk = num / (den + 1.5);
            if shrunk.abs() > 0.02 {
                out.insert(aspect, shrunk.clamp(-1.0, 1.0));
            }
        }
        Ok(out)
    }

    pub fn get_positively_rated_titles(
        &self,
        limit: usize,
    ) -> Result<Vec<RatedTitleSummary>, DbError> {
        let (conn, profile) = self.scope()?;
        let mut stmt = conn.prepare(
            "SELECT ott, title_id, title, imdb_id,
                    SUM(CASE WHEN rating = 2 THEN 1.0 WHEN rating = 1 THEN 0.55 WHEN rating = -1 THEN -0.6 ELSE 0.0 END) AS net_score,
                    MAX(updated_at) AS last_ts
             FROM title_aspect_ratings
             WHERE profile_id = ?2
             GROUP BY ott, title_id
             HAVING net_score > 0.2
             ORDER BY last_ts DESC
             LIMIT ?1",
        )?;
        let rows = stmt.query_map(params![limit as i64, profile], |r| {
            Ok(RatedTitleSummary {
                ott: r.get(0)?,
                title_id: r.get(1)?,
                title: r.get(2)?,
                imdb_id: r.get(3)?,
                net_score: r.get(4)?,
                updated_at: r.get(5)?,
            })
        })?;
        Ok(rows.flatten().collect())
    }

    pub fn dismiss_recommendation(
        &self,
        dismiss_key: &str,
        title: &str,
        imdb_id: &str,
    ) -> Result<(), DbError> {
        let (conn, profile) = self.scope()?;
        let now = Utc::now().timestamp();
        conn.execute(
            "INSERT INTO dismissed_recommendations (dismiss_key, title, imdb_id, updated_at, profile_id)
             VALUES (?1, ?2, ?3, ?4, ?5)
             ON CONFLICT(profile_id, dismiss_key) DO UPDATE SET updated_at = excluded.updated_at",
            params![dismiss_key, title, imdb_id, now, profile],
        )?;
        Ok(())
    }

    pub fn list_dismissed_keys(&self) -> Result<std::collections::HashSet<String>, DbError> {
        let (conn, profile) = self.scope()?;
        let mut stmt =
            conn.prepare("SELECT dismiss_key, imdb_id FROM dismissed_recommendations WHERE profile_id = ?1")?;
        let rows = stmt.query_map(params![profile], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)))?;
        let mut set = std::collections::HashSet::new();
        for (k, imdb) in rows.flatten() {
            if !k.is_empty() {
                set.insert(k);
            }
            if !imdb.is_empty() {
                set.insert(imdb);
            }
        }
        Ok(set)
    }

    pub fn record_rec_feedback(
        &self,
        imdb_id: &str,
        ott: &str,
        title_id: &str,
        top_aspect: &str,
        action: &str,
    ) -> Result<(), DbError> {
        let (conn, profile) = self.scope()?;
        let now = Utc::now().timestamp();
        conn.execute(
            "INSERT INTO rec_feedback (imdb_id, ott, title_id, top_aspect, action, created_at, profile_id)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)",
            params![imdb_id, ott, title_id, top_aspect, action, now, profile],
        )?;
        Ok(())
    }

    /// Tiny online aspect calibration from local clicks vs dismissals (bounded to [-0.25, +0.25]).
    pub fn get_feedback_aspect_boosts(&self) -> Result<HashMap<String, f64>, DbError> {
        let (conn, profile) = self.scope()?;
        let mut stmt = conn.prepare(
            "SELECT top_aspect, action FROM rec_feedback WHERE profile_id = ?1 ORDER BY created_at DESC LIMIT 200",
        )?;
        let rows = stmt.query_map(params![profile], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)))?;
        let mut counts: HashMap<String, (f64, f64)> = HashMap::new();
        for (aspect, action) in rows.flatten() {
            if aspect.is_empty() {
                continue;
            }
            let e = counts.entry(aspect).or_insert((0.0, 0.0));
            match action.as_str() {
                "open" | "play" => {
                    e.0 += 1.0;
                    e.1 += 1.0;
                }
                "dismiss" => {
                    e.0 -= 1.0;
                    e.1 += 1.0;
                }
                _ => {}
            }
        }
        let mut out = HashMap::new();
        for (aspect, (net, total)) in counts {
            let boost = (net / (total + 4.0)) * 0.25;
            if boost.abs() > 0.01 {
                out.insert(aspect, boost.clamp(-0.25, 0.25));
            }
        }
        Ok(out)
    }

    pub fn taste_stats(&self) -> Result<TasteStats, DbError> {
        let learned_aspects = self.get_decayed_aspect_priors(45.0).unwrap_or_default();
        let (conn, profile) = self.scope()?;
        let rated_titles: i64 = conn
            .query_row(
                "SELECT COUNT(DISTINCT ott || ':' || title_id) FROM title_aspect_ratings WHERE profile_id = ?1",
                params![profile],
                |r| r.get(0),
            )
            .unwrap_or(0);
        let dismissed_titles: i64 = conn
            .query_row("SELECT COUNT(*) FROM dismissed_recommendations WHERE profile_id = ?1", params![profile], |r| {
                r.get(0)
            })
            .unwrap_or(0);
        let completed_watches: i64 = conn
            .query_row(
                "SELECT COUNT(DISTINCT ott || ':' || title_id) FROM watch_progress WHERE completed = 1 AND profile_id = ?1",
                params![profile],
                |r| r.get(0),
            )
            .unwrap_or(0);
        Ok(TasteStats {
            rated_titles: rated_titles.max(0) as usize,
            dismissed_titles: dismissed_titles.max(0) as usize,
            completed_watches: completed_watches.max(0) as usize,
            learned_aspects,
        })
    }

    /// Merges watch progress synced from a paired TV without overwriting newer local progress.
    /// Returns `Ok(true)` if the row was inserted or updated.
    pub fn merge_remote_progress(&self, item: &WatchProgress) -> Result<bool, DbError> {
        let (conn, profile) = self.scope()?;
        let incoming_ts = if item.updated_at > 0 {
            item.updated_at
        } else {
            Utc::now().timestamp()
        };
        let removed_at: Option<i64> = conn
            .query_row(
                "SELECT removed_at FROM removed_history
                 WHERE profile_id = ?1 AND ott = ?2 AND title_id = ?3",
                params![profile, item.ott, item.title_id],
                |r| r.get(0),
            )
            .optional()?;
        if removed_at.is_some_and(|removed| incoming_ts <= removed) {
            return Ok(false);
        }
        let existing: Option<(i64, i64, bool)> = conn
            .query_row(
                "SELECT updated_at, duration_ms, duration_sec, completed
                 FROM watch_progress
                 WHERE ott = ?1 AND content_id = ?2 AND profile_id = ?3",
                params![item.ott, item.content_id, profile],
                |r| {
                    let ts: i64 = r.get(0)?;
                    let raw_dur_ms: i64 = r.get(1)?;
                    let raw_dur_sec: f64 = r.get(2)?;
                    let eff_dur = if raw_dur_ms > 0 {
                        raw_dur_ms
                    } else if raw_dur_sec.is_finite() && raw_dur_sec > 0.0 {
                        (raw_dur_sec * 1000.0).round() as i64
                    } else {
                        0
                    };
                    let was_completed = r.get::<_, i32>(3)? != 0;
                    Ok((ts, eff_dur, was_completed))
                },
            )
            .optional()?;
        let (retained_dur_ms, was_completed) = match existing {
            Some((local_ts, eff_dur, was_done)) => {
                if incoming_ts <= local_ts {
                    return Ok(false);
                }
                (eff_dur, was_done)
            }
            None => (0, false),
        };
        conn.execute(
            "DELETE FROM hidden_continue_watching
             WHERE profile_id = ?1 AND ott = ?2 AND title_id = ?3 AND hidden_at < ?4",
            params![profile, item.ott, item.title_id, incoming_ts],
        )?;
        let pos_ms = item.resolved_position_ms().max(0);
        let dur_ms = item.resolved_duration_ms().max(0);
        let pos_sec = (pos_ms as f64) / 1000.0;
        let dur_sec = (dur_ms as f64) / 1000.0;
        let effective_dur_ms = if dur_ms > 0 { dur_ms } else { retained_dur_ms };
        let completed = if dur_ms == 0 && !item.completed {
            was_completed || is_completed_ms(pos_ms, effective_dur_ms)
        } else {
            item.completed || is_completed_ms(pos_ms, effective_dur_ms)
        };
        conn.execute(
            "INSERT INTO watch_progress (
                ott, content_id, title_id, season_id, title, ep_label, ep_title,
                poster, backdrop, position_sec, duration_sec, position_ms, duration_ms,
                completed, updated_at,
                next_content_id, next_season_id, next_season_num, next_episode_num,
                next_episode_title, next_still_url, series_finished, profile_id
             ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17, ?18, ?19, ?20, ?21, ?22, ?23)
             ON CONFLICT(profile_id, ott, content_id) DO UPDATE SET
                title_id = excluded.title_id,
                season_id = CASE WHEN excluded.season_id != '' THEN excluded.season_id ELSE watch_progress.season_id END,
                title = CASE WHEN excluded.title != '' THEN excluded.title ELSE watch_progress.title END,
                ep_label = CASE WHEN excluded.ep_label != '' THEN excluded.ep_label ELSE watch_progress.ep_label END,
                ep_title = CASE WHEN excluded.ep_title != '' THEN excluded.ep_title ELSE watch_progress.ep_title END,
                poster = CASE WHEN excluded.poster != '' THEN excluded.poster ELSE watch_progress.poster END,
                backdrop = CASE WHEN excluded.backdrop != '' THEN excluded.backdrop ELSE watch_progress.backdrop END,
                position_sec = excluded.position_sec,
                duration_sec = CASE WHEN excluded.duration_sec > 0 THEN excluded.duration_sec ELSE watch_progress.duration_sec END,
                position_ms = excluded.position_ms,
                duration_ms = CASE WHEN excluded.duration_ms > 0 THEN excluded.duration_ms ELSE watch_progress.duration_ms END,
                completed = excluded.completed,
                updated_at = excluded.updated_at,
                next_content_id = CASE
                    WHEN excluded.completed = 0 THEN ''
                    WHEN excluded.next_content_id != '' THEN excluded.next_content_id
                    ELSE watch_progress.next_content_id
                END,
                next_season_id = CASE
                    WHEN excluded.completed = 0 THEN ''
                    WHEN excluded.next_season_id != '' THEN excluded.next_season_id
                    ELSE watch_progress.next_season_id
                END,
                next_season_num = CASE
                    WHEN excluded.completed = 0 THEN 0
                    WHEN excluded.next_season_num > 0 THEN excluded.next_season_num
                    ELSE watch_progress.next_season_num
                END,
                next_episode_num = CASE
                    WHEN excluded.completed = 0 THEN 0
                    WHEN excluded.next_episode_num > 0 THEN excluded.next_episode_num
                    ELSE watch_progress.next_episode_num
                END,
                next_episode_title = CASE
                    WHEN excluded.completed = 0 THEN ''
                    WHEN excluded.next_episode_title != '' THEN excluded.next_episode_title
                    ELSE watch_progress.next_episode_title
                END,
                next_still_url = CASE
                    WHEN excluded.completed = 0 THEN ''
                    WHEN excluded.next_still_url != '' THEN excluded.next_still_url
                    ELSE watch_progress.next_still_url
                END,
                series_finished = CASE
                    WHEN excluded.completed = 0 THEN 0
                    WHEN excluded.series_finished != 0 THEN 1
                    ELSE watch_progress.series_finished
                END",
            params![
                item.ott,
                item.content_id,
                item.title_id,
                item.season_id,
                item.title,
                item.ep_label,
                item.ep_title,
                item.poster,
                item.backdrop,
                pos_sec,
                dur_sec,
                pos_ms,
                dur_ms,
                i32::from(completed),
                incoming_ts,
                item.next_content_id,
                item.next_season_id,
                item.next_season_num,
                item.next_episode_num,
                item.next_episode_title,
                item.next_still_url,
                i32::from(item.series_finished),
                profile,
            ],
        )?;
        Ok(true)
    }

    pub fn list_paired_tvs(&self) -> Result<Vec<SavedTvRecord>, DbError> {
        let conn = self.conn.lock().map_err(|_| DbError::Lock)?;
        let mut stmt = conn.prepare(
            "SELECT device_id, name, host, port, pair_token, last_used_at
             FROM paired_tvs
             ORDER BY last_used_at DESC, name ASC",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok(SavedTvRecord {
                device_id: r.get(0)?,
                name: r.get(1)?,
                host: r.get(2)?,
                port: r.get::<_, i64>(3)?.clamp(1, 65535) as u16,
                pair_token: r.get(4)?,
                last_used_at: r.get(5)?,
            })
        })?;
        Ok(rows.flatten().collect())
    }

    pub fn find_paired_tv(&self, device_id: &str) -> Result<Option<SavedTvRecord>, DbError> {
        let conn = self.conn.lock().map_err(|_| DbError::Lock)?;
        let rec = conn
            .query_row(
                "SELECT device_id, name, host, port, pair_token, last_used_at
                 FROM paired_tvs WHERE device_id = ?1",
                params![device_id],
                |r| {
                    Ok(SavedTvRecord {
                        device_id: r.get(0)?,
                        name: r.get(1)?,
                        host: r.get(2)?,
                        port: r.get::<_, i64>(3)?.clamp(1, 65535) as u16,
                        pair_token: r.get(4)?,
                        last_used_at: r.get(5)?,
                    })
                },
            )
            .optional()?;
        Ok(rec)
    }

    pub fn upsert_paired_tv(&self, tv: &SavedTvRecord) -> Result<(), DbError> {
        let conn = self.conn.lock().map_err(|_| DbError::Lock)?;
        conn.execute(
            "INSERT INTO paired_tvs (device_id, name, host, port, pair_token, last_used_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6)
             ON CONFLICT(device_id) DO UPDATE SET
                name = excluded.name,
                host = excluded.host,
                port = excluded.port,
                pair_token = excluded.pair_token,
                last_used_at = excluded.last_used_at",
            params![
                tv.device_id,
                tv.name,
                tv.host,
                tv.port as i64,
                tv.pair_token,
                tv.last_used_at,
            ],
        )?;
        Ok(())
    }

    pub fn update_paired_tv_endpoint(
        &self,
        device_id: &str,
        host: &str,
        port: u16,
        name: Option<&str>,
    ) -> Result<bool, DbError> {
        let conn = self.conn.lock().map_err(|_| DbError::Lock)?;
        let clean_name = name.map(str::trim).filter(|s| !s.is_empty());
        let rows = if let Some(n) = clean_name {
            conn.execute(
                "UPDATE paired_tvs SET host = ?2, port = ?3, name = ?4 WHERE device_id = ?1",
                params![device_id, host, port as i64, n],
            )?
        } else {
            conn.execute(
                "UPDATE paired_tvs SET host = ?2, port = ?3 WHERE device_id = ?1",
                params![device_id, host, port as i64],
            )?
        };
        Ok(rows > 0)
    }

    pub fn touch_paired_tv(&self, device_id: &str, last_used_at: i64) -> Result<(), DbError> {
        let conn = self.conn.lock().map_err(|_| DbError::Lock)?;
        conn.execute(
            "UPDATE paired_tvs SET last_used_at = ?2 WHERE device_id = ?1",
            params![device_id, last_used_at],
        )?;
        Ok(())
    }

    pub fn delete_paired_tv(&self, device_id: &str) -> Result<(), DbError> {
        let conn = self.conn.lock().map_err(|_| DbError::Lock)?;
        conn.execute(
            "DELETE FROM paired_tvs WHERE device_id = ?1",
            params![device_id],
        )?;
        Ok(())
    }

    pub fn get_active_tv_id(&self) -> Result<Option<String>, DbError> {
        self.get_kv("active_tv_id")
            .map(|opt| opt.filter(|s| !s.trim().is_empty()))
    }

    pub fn set_active_tv_id(&self, device_id: Option<&str>) -> Result<(), DbError> {
        self.set_kv("active_tv_id", device_id.unwrap_or("").trim())
    }

    pub fn clear_taste_history(&self) -> Result<(), DbError> {
        let (mut conn, profile) = self.scope()?;
        let tx = conn.transaction()?;
        for table in ["title_aspect_ratings", "dismissed_recommendations", "rec_feedback"] {
            tx.execute(
                &format!("DELETE FROM {table} WHERE profile_id = ?1"),
                params![profile],
            )?;
        }
        tx.commit()?;
        Ok(())
    }
}

fn row_to_progress(r: &rusqlite::Row<'_>) -> rusqlite::Result<WatchProgress> {
    let raw_pos_sec: f64 = r.get(9)?;
    let raw_dur_sec: f64 = r.get(10)?;
    let raw_pos_ms: i64 = r.get(11)?;
    let raw_dur_ms: i64 = r.get(12)?;

    let position_ms = if raw_pos_ms > 0 {
        raw_pos_ms
    } else if raw_pos_sec.is_finite() && raw_pos_sec > 0.0 {
        (raw_pos_sec * 1000.0).round() as i64
    } else {
        0
    };
    let duration_ms = if raw_dur_ms > 0 {
        raw_dur_ms
    } else if raw_dur_sec.is_finite() && raw_dur_sec > 0.0 {
        (raw_dur_sec * 1000.0).round() as i64
    } else {
        0
    };
    let position_sec = (position_ms as f64) / 1000.0;
    let duration_sec = (duration_ms as f64) / 1000.0;

    Ok(WatchProgress {
        ott: r.get(0)?,
        content_id: r.get(1)?,
        title_id: r.get(2)?,
        season_id: r.get(3)?,
        title: r.get(4)?,
        ep_label: r.get(5)?,
        ep_title: r.get(6)?,
        poster: r.get(7)?,
        backdrop: r.get(8)?,
        position_sec,
        duration_sec,
        position_ms,
        duration_ms,
        completed: r.get::<_, i32>(13)? != 0,
        updated_at: r.get(14)?,
        next_content_id: r.get(15)?,
        next_season_id: r.get(16)?,
        next_season_num: r.get(17)?,
        next_episode_num: r.get(18)?,
        next_episode_title: r.get(19)?,
        next_still_url: r.get(20)?,
        series_finished: r.get::<_, i32>(21)? != 0,
    })
}

fn row_to_download(r: &rusqlite::Row<'_>) -> rusqlite::Result<DownloadRecord> {
    let status: String = r.get(9)?;
    let file_path: String = r.get(12)?;
    let file_exists =
        status == "completed" && !file_path.is_empty() && Path::new(&file_path).exists();
    let audio_tracks_raw: String = r.get(16)?;
    let subtitle_tracks_raw: String = r.get(17)?;
    let audio_tracks: Vec<DownloadedAudioTrack> =
        serde_json::from_str(&audio_tracks_raw).unwrap_or_default();
    let subtitle_tracks: Vec<DownloadedSubtitleTrack> =
        serde_json::from_str(&subtitle_tracks_raw).unwrap_or_default();
    Ok(DownloadRecord {
        id: r.get(0)?,
        ott: r.get(1)?,
        title_id: r.get(2)?,
        content_id: r.get(3)?,
        title: r.get(4)?,
        ep_label: r.get(5)?,
        poster: r.get(6)?,
        quality: r.get(7)?,
        audio_lang: r.get(8)?,
        status,
        progress: r.get(10)?,
        bytes_written: r.get::<_, i64>(11)?.max(0) as u64,
        file_path,
        file_exists,
        error: r.get(13)?,
        created_at: r.get(14)?,
        updated_at: r.get(15)?,
        audio_tracks,
        subtitle_tracks,
        details: serde_json::from_str(&r.get::<_, String>(18)?).unwrap_or_default(),
        bytes_total: 0,
        speed_bps: 0,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_progress_and_continue_watching() {
        let db = AppDb::open_in_memory().unwrap();
        db.upsert_progress(&WatchProgress {
            ott: "nf".into(),
            content_id: "ep1".into(),
            title_id: "show1".into(),
            season_id: "s1".into(),
            title: "Dark".into(),
            ep_label: "S1 E1".into(),
            ep_title: "Secrets".into(),
            poster: "p.jpg".into(),
            backdrop: "b.jpg".into(),
            position_sec: 420.0,
            duration_sec: 3000.0,
            completed: false,
            updated_at: 0,
            ..Default::default()
        })
        .unwrap();

        let cw = db.continue_watching(10).unwrap();
        assert_eq!(cw.len(), 1);
        assert_eq!(cw[0].content_id, "ep1");
        assert_eq!(cw[0].position_ms, 420_000);
        assert_eq!(cw[0].duration_ms, 3_000_000);

        // Mark 95% complete -> drops from continue watching
        db.upsert_progress(&WatchProgress {
            ott: "nf".into(),
            content_id: "ep1".into(),
            title_id: "show1".into(),
            season_id: "s1".into(),
            title: "Dark".into(),
            ep_label: "S1 E1".into(),
            ep_title: "Secrets".into(),
            poster: "p.jpg".into(),
            backdrop: "b.jpg".into(),
            position_sec: 2900.0,
            duration_sec: 3000.0,
            completed: false,
            updated_at: 0,
            ..Default::default()
        })
        .unwrap();

        let cw2 = db.continue_watching(10).unwrap();
        assert!(cw2.is_empty());

        // Persisting Up Next keeps a finished episode visible in Continue Watching
        db.save_next_episode(
            "nf",
            "ep1",
            &NextEpisodeRef {
                content_id: "ep2".into(),
                season_id: "s1".into(),
                season_num: 1,
                episode_num: 2,
                episode_title: "Lies".into(),
                still_url: "still2.jpg".into(),
            },
        )
        .unwrap();
        let cw3 = db.continue_watching(10).unwrap();
        assert_eq!(cw3.len(), 1);
        assert_eq!(cw3[0].next_content_id, "ep2");
        assert_eq!(cw3[0].next_episode_num, 2);

        // Marking the series finished removes it again
        db.mark_series_finished("nf", "ep1").unwrap();
        assert!(db.continue_watching(10).unwrap().is_empty());
    }

    #[test]
    fn test_watchlist_toggle_and_track_prefs() {
        let db = AppDb::open_in_memory().unwrap();
        let item = WatchlistItem {
            ott: "pv".into(),
            title_id: "abc".into(),
            kind: "series".into(),
            title: "The Boys".into(),
            year: "2019".into(),
            poster: "p.jpg".into(),
            backdrop: "b.jpg".into(),
            added_at: 0,
        };
        assert!(db.add_watchlist(&item).unwrap());
        assert!(!db.add_watchlist(&item).unwrap());
        assert!(db.is_in_watchlist("pv", "abc").unwrap());
        assert!(!db.toggle_watchlist(&item).unwrap());
        assert!(!db.is_in_watchlist("pv", "abc").unwrap());
        assert!(db.toggle_watchlist(&item).unwrap());
        assert!(!db.toggle_watchlist(&item).unwrap());

        db.save_track_pref(&TrackPref {
            ott: "pv".into(),
            title_id: "abc".into(),
            audio_lang: Some("en".into()),
            sub_lang: Some("en".into()),
            sub_offset_ms: -250,
        })
        .unwrap();
        let p = db.get_track_pref("pv", "abc").unwrap().unwrap();
        assert_eq!(p.audio_lang.as_deref(), Some("en"));
        assert_eq!(p.sub_offset_ms, -250);
    }

    #[test]
    fn test_taste_state_priors_dismissals_and_clear() {
        let db = AppDb::open_in_memory().unwrap();
        let mut r1 = HashMap::new();
        r1.insert("suspense".into(), 2);
        r1.insert("dialogue".into(), 1);
        r1.insert("visuals".into(), -1);
        db.save_title_aspect_ratings("nf", "101", "Talk to Me", "tt10638522", &r1)
            .unwrap();

        let saved = db.get_title_aspect_ratings("nf", "101").unwrap();
        assert_eq!(saved.get("suspense"), Some(&2));
        assert_eq!(saved.get("visuals"), Some(&-1));

        let priors = db.get_decayed_aspect_priors(45.0).unwrap();
        assert!(priors.get("suspense").copied().unwrap_or(0.0) > 0.25);
        assert!(priors.get("visuals").copied().unwrap_or(0.0) < -0.25);

        db.dismiss_recommendation("tt999", "Skipped Film", "tt999")
            .unwrap();
        assert!(db.list_dismissed_keys().unwrap().contains("tt999"));

        db.record_rec_feedback("tt123", "nf", "202", "suspense", "open")
            .unwrap();
        let fb = db.get_feedback_aspect_boosts().unwrap();
        assert!(fb.get("suspense").copied().unwrap_or(0.0) > 0.0);

        let stats = db.taste_stats().unwrap();
        assert_eq!(stats.rated_titles, 1);
        assert_eq!(stats.dismissed_titles, 1);

        db.clear_taste_history().unwrap();
        let cleared = db.taste_stats().unwrap();
        assert_eq!(cleared.rated_titles, 0);
        assert_eq!(cleared.dismissed_titles, 0);
    }

    #[test]
    fn test_smart_recommendations_default_disabled_and_cache_prune() {
        let db = AppDb::open_in_memory().unwrap();
        let fresh = db.get_settings().unwrap();
        assert!(!fresh.smart_recommendations);

        // Legacy settings JSON without smartRecommendations should default to false
        let legacy = r##"{
            "playerEngine":"embedded",
            "hwAccel":true,
            "autoNext":true,
            "skipIntro":true,
            "defaultAudioLang":"en",
            "defaultSubLang":"en",
            "subtitleStyle":{"fontSize":24,"color":"#ffffff","bgOpacity":0.72,"bottomOffset":76},
            "tmdbApiKey":"",
            "downloadDir":"/tmp",
            "personalizeRecommendations":true
        }"##;
        db.set_kv("settings", legacy).unwrap();
        let loaded = db.get_settings().unwrap();
        assert!(!loaded.smart_recommendations);
        assert!(loaded.personalize_recommendations);

        // Expired cache pruning
        db.set_catalog_cache("expired_key", "{}", -10).unwrap();
        db.set_catalog_cache("live_key", "{}", 300).unwrap();
        let pruned = db.prune_expired_catalog_cache().unwrap();
        assert_eq!(pruned, 1);
        assert!(db.get_catalog_cache("expired_key").unwrap().is_none());
        assert!(db.get_catalog_cache("live_key").unwrap().is_some());
    }

    #[test]
    fn test_paired_tvs_and_merge_remote_progress() {
        let db = AppDb::open_in_memory().unwrap();
        let tv = SavedTvRecord {
            device_id: "tv-1".into(),
            name: "Living Room TV".into(),
            host: "192.168.1.40".into(),
            port: 8787,
            pair_token: "secret-tok-123".into(),
            last_used_at: 1000,
        };
        db.upsert_paired_tv(&tv).unwrap();
        db.set_active_tv_id(Some("tv-1")).unwrap();
        assert_eq!(db.get_active_tv_id().unwrap().as_deref(), Some("tv-1"));
        assert_eq!(db.list_paired_tvs().unwrap().len(), 1);

        db.update_paired_tv_endpoint("tv-1", "192.168.1.99", 8788, Some("Cinema TV"))
            .unwrap();
        let updated = db.find_paired_tv("tv-1").unwrap().unwrap();
        assert_eq!(updated.host, "192.168.1.99");
        assert_eq!(updated.port, 8788);
        assert_eq!(updated.name, "Cinema TV");

        // Merge remote progress respects timestamps
        let remote_new = WatchProgress {
            ott: "nf".into(),
            content_id: "m1".into(),
            title_id: "m1".into(),
            season_id: "".into(),
            title: "Inception".into(),
            ep_label: "".into(),
            ep_title: "".into(),
            poster: "p.jpg".into(),
            backdrop: "b.jpg".into(),
            position_sec: 120.0,
            duration_sec: 7200.0,
            completed: false,
            updated_at: 2_000_000,
            ..Default::default()
        };
        assert!(db.merge_remote_progress(&remote_new).unwrap());

        let remote_older = WatchProgress {
            position_sec: 30.0,
            updated_at: 1_500_000,
            ..remote_new.clone()
        };
        assert!(!db.merge_remote_progress(&remote_older).unwrap());

        let map = db.title_progress("nf", "m1").unwrap();
        assert_eq!(map["m1"].position_sec, 120.0);
        assert_eq!(map["m1"].position_ms, 120_000);

        db.delete_paired_tv("tv-1").unwrap();
        assert!(db.list_paired_tvs().unwrap().is_empty());
    }

    #[test]
    fn test_legacy_watch_progress_migration_to_milliseconds_lossless() {
        let dir = std::env::temp_dir().join(format!(
            "mirror_core_migration_test_{}",
            uuid::Uuid::new_v4()
        ));
        std::fs::create_dir_all(&dir).unwrap();
        let db_path = dir.join("legacy.db");

        // Create a pre-migration database with only position_sec / duration_sec
        {
            let conn = Connection::open(&db_path).unwrap();
            conn.execute_batch(
                "
                CREATE TABLE watch_progress (
                    ott TEXT NOT NULL,
                    content_id TEXT NOT NULL,
                    title_id TEXT NOT NULL,
                    season_id TEXT NOT NULL DEFAULT '',
                    title TEXT NOT NULL,
                    ep_label TEXT NOT NULL DEFAULT '',
                    ep_title TEXT NOT NULL DEFAULT '',
                    poster TEXT NOT NULL DEFAULT '',
                    backdrop TEXT NOT NULL DEFAULT '',
                    position_sec REAL NOT NULL DEFAULT 0,
                    duration_sec REAL NOT NULL DEFAULT 0,
                    completed INTEGER NOT NULL DEFAULT 0,
                    updated_at INTEGER NOT NULL,
                    PRIMARY KEY (ott, content_id)
                );
                INSERT INTO watch_progress (
                    ott, content_id, title_id, season_id, title, ep_label, ep_title,
                    poster, backdrop, position_sec, duration_sec, completed, updated_at
                ) VALUES (
                    'nf', 'ep1', 'show1', 's1', 'Dark', 'S1 E1', 'Secrets',
                    'p.jpg', 'b.jpg', 123.456, 3600.5, 0, 1700000000
                );
                ",
            )
            .unwrap();
        }

        // Opening via AppDb must upgrade the table in-place without losing any data
        let db = AppDb::open(&db_path).unwrap();
        let map = db.title_progress("nf", "show1").unwrap();
        let row = map.get("ep1").expect("legacy row preserved");
        assert_eq!(row.position_ms, 123_456);
        assert_eq!(row.duration_ms, 3_600_500);
        assert!((row.position_sec - 123.456).abs() < 0.001);
        assert!((row.duration_sec - 3600.5).abs() < 0.001);
        assert!(!row.completed);

        // Re-opening is idempotent and does not clobber newer ms values
        db.upsert_progress(&WatchProgress {
            position_ms: 500_250,
            duration_ms: 3_600_500,
            position_sec: 0.0,
            duration_sec: 0.0,
            ..row.clone()
        })
        .unwrap();
        drop(db);

        let db2 = AppDb::open(&db_path).unwrap();
        let row2 = db2
            .title_progress("nf", "show1")
            .unwrap()
            .remove("ep1")
            .unwrap();
        assert_eq!(row2.position_ms, 500_250);
        assert_eq!(row2.duration_ms, 3_600_500);

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn test_api_config_settings_roundtrip_and_defaults() {
        let db = AppDb::open_in_memory().unwrap();
        let default_settings = db.get_settings().unwrap();
        assert_eq!(
            default_settings.api_config.base_url,
            crate::netmirror::DEFAULT_BASE_URL
        );

        let mut custom = default_settings;
        custom.api_config = ApiConfig {
            base_url: "https://custom.mirror.local/api".into(),
            requested_with: "CustomClient v2".into(),
            user_agent: "MirrorTest/2.0".into(),
            stream_referer: "https://ref.local".into(),
        };
        db.save_settings(&custom).unwrap();

        let reloaded = db.get_settings().unwrap();
        assert_eq!(
            reloaded.api_config.base_url,
            "https://custom.mirror.local/api/"
        );
        assert_eq!(reloaded.api_config.requested_with, "CustomClient v2");
        assert_eq!(reloaded.api_config.user_agent, "MirrorTest/2.0");
        assert_eq!(reloaded.api_config.stream_referer, "https://ref.local");
    }

    #[test]
    fn test_continue_watching_keeps_series_visible_when_next_episode_just_started() {
        let db = AppDb::open_in_memory().unwrap();

        // Completed S1 E1 with resolved Up Next = S1 E2
        let ep1_done = WatchProgress {
            ott: "nf".into(),
            content_id: "ep1".into(),
            title_id: "show1".into(),
            season_id: "s1".into(),
            title: "Dark".into(),
            ep_label: "S1 E1".into(),
            ep_title: "Secrets".into(),
            position_ms: 2_900_000,
            duration_ms: 3_000_000,
            completed: true,
            updated_at: 1_000,
            next_content_id: "ep2".into(),
            next_season_id: "s1".into(),
            next_season_num: 1,
            next_episode_num: 2,
            next_episode_title: "Lies".into(),
            ..Default::default()
        };
        assert!(db.merge_remote_progress(&ep1_done).unwrap());

        // Newly started S1 E2 with 2s watched (< 5s threshold) and known duration
        let ep2_started = WatchProgress {
            ott: "nf".into(),
            content_id: "ep2".into(),
            title_id: "show1".into(),
            season_id: "s1".into(),
            title: "Dark".into(),
            ep_label: "S1 E2".into(),
            ep_title: "Lies".into(),
            position_ms: 2_000,
            duration_ms: 2_700_000,
            completed: false,
            updated_at: 2_000,
            ..Default::default()
        };
        assert!(db.merge_remote_progress(&ep2_started).unwrap());

        // Brand-new series with only 2s watched on E1 (no prior completed episode) stays hidden
        let brand_new = WatchProgress {
            ott: "nf".into(),
            content_id: "new_ep1".into(),
            title_id: "show_new".into(),
            season_id: "s1".into(),
            title: "Brand New".into(),
            ep_label: "S1 E1".into(),
            position_ms: 2_000,
            duration_ms: 2_700_000,
            completed: false,
            updated_at: 3_000,
            ..Default::default()
        };
        assert!(db.merge_remote_progress(&brand_new).unwrap());

        let cw = db.continue_watching(10).unwrap();
        assert_eq!(cw.len(), 1);
        assert_eq!(cw[0].title_id, "show1");
        assert_eq!(cw[0].content_id, "ep2");
    }

    #[test]
    fn test_upsert_progress_zero_duration_uses_retained_duration_and_preserves_completion() {
        let db = AppDb::open_in_memory().unwrap();

        // 1. Existing completed episode with Up Next metadata
        let ep1 = WatchProgress {
            ott: "nf".into(),
            content_id: "ep1".into(),
            title_id: "show1".into(),
            season_id: "s1".into(),
            title: "Dark".into(),
            ep_label: "S1 E1".into(),
            ep_title: "Secrets".into(),
            position_ms: 2_900_000,
            duration_ms: 3_000_000,
            ..Default::default()
        };
        db.upsert_progress(&ep1).unwrap();
        db.save_next_episode(
            "nf",
            "ep1",
            &NextEpisodeRef {
                content_id: "ep2".into(),
                season_id: "s1".into(),
                season_num: 1,
                episode_num: 2,
                episode_title: "Lies".into(),
                still_url: "still2.jpg".into(),
            },
        )
        .unwrap();

        // Incoming update with duration_ms == 0 must not clear completed or next_*
        db.upsert_progress(&WatchProgress {
            position_ms: 2_910_000,
            duration_ms: 0,
            completed: false,
            ..ep1.clone()
        })
        .unwrap();
        let saved = db.get_progress("nf", "ep1").unwrap().unwrap();
        assert!(saved.completed);
        assert_eq!(saved.duration_ms, 3_000_000);
        assert_eq!(saved.next_content_id, "ep2");
        assert_eq!(saved.next_episode_num, 2);

        // Even pos_ms = 0, duration_ms = 0 without explicit completion preserves series_finished
        db.mark_series_finished("nf", "ep1").unwrap();
        db.upsert_progress(&WatchProgress {
            position_ms: 0,
            duration_ms: 0,
            completed: false,
            ..ep1.clone()
        })
        .unwrap();
        let finished = db.get_progress("nf", "ep1").unwrap().unwrap();
        assert!(finished.completed);
        assert!(finished.series_finished);

        // 2. Non-completed row receiving pos >= 94% with duration_ms == 0 computes completion
        //    against the retained duration
        let ep2 = WatchProgress {
            ott: "nf".into(),
            content_id: "ep2".into(),
            title_id: "show1".into(),
            season_id: "s1".into(),
            title: "Dark".into(),
            ep_label: "S1 E2".into(),
            position_ms: 600_000,
            duration_ms: 3_000_000,
            ..Default::default()
        };
        db.upsert_progress(&ep2).unwrap();
        assert!(!db.get_progress("nf", "ep2").unwrap().unwrap().completed);

        db.upsert_progress(&WatchProgress {
            position_ms: 2_950_000,
            duration_ms: 0,
            completed: false,
            ..ep2
        })
        .unwrap();
        let ep2_done = db.get_progress("nf", "ep2").unwrap().unwrap();
        assert!(ep2_done.completed);
        assert_eq!(ep2_done.duration_ms, 3_000_000);
    }

    #[test]
    fn test_update_download_if_exists_does_not_resurrect_deleted_row() {
        let db = AppDb::open_in_memory().unwrap();
        let mut rec = DownloadRecord {
            id: "dl-race-1".into(),
            ott: "nf".into(),
            title_id: "t1".into(),
            content_id: "c1".into(),
            title: "Dark".into(),
            ep_label: "S1 E1".into(),
            poster: String::new(),
            quality: "best".into(),
            audio_lang: "en".into(),
            status: "downloading".into(),
            progress: 25.0,
            bytes_written: 1024,
            file_path: "/tmp/dl-race-1.mp4".into(),
            file_exists: false,
            error: String::new(),
            created_at: 100,
            updated_at: 100,
            audio_tracks: Vec::new(),
            subtitle_tracks: Vec::new(),
    ..Default::default()
};
        db.upsert_download(&rec).unwrap();

        rec.progress = 50.0;
        assert!(db.update_download_if_exists(&rec).unwrap());
        assert_eq!(db.get_download("dl-race-1").unwrap().unwrap().progress, 50.0);

        db.delete_download("dl-race-1").unwrap();
        rec.status = "cancelled".into();
        assert!(!db.update_download_if_exists(&rec).unwrap());
        assert!(db.get_download("dl-race-1").unwrap().is_none());
    }

    #[test]
    fn test_download_track_metadata_persistence_and_legacy_migration() {
        let tmp = std::env::temp_dir().join(format!(
            "mirror-db-dl-mig-{}",
            uuid::Uuid::new_v4()
        ));
        std::fs::create_dir_all(&tmp).unwrap();
        let db_path = tmp.join("legacy.db");

        // Create a legacy `downloads` table without audio_tracks_json / subtitle_tracks_json
        {
            let conn = Connection::open(&db_path).unwrap();
            conn.execute_batch(
                "CREATE TABLE downloads (
                    id TEXT PRIMARY KEY,
                    ott TEXT NOT NULL,
                    title_id TEXT NOT NULL,
                    content_id TEXT NOT NULL,
                    title TEXT NOT NULL,
                    ep_label TEXT NOT NULL DEFAULT '',
                    poster TEXT NOT NULL DEFAULT '',
                    quality TEXT NOT NULL DEFAULT 'best',
                    audio_lang TEXT NOT NULL DEFAULT '',
                    status TEXT NOT NULL,
                    progress REAL NOT NULL DEFAULT 0,
                    bytes_written INTEGER NOT NULL DEFAULT 0,
                    file_path TEXT NOT NULL DEFAULT '',
                    error TEXT NOT NULL DEFAULT '',
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                );
                INSERT INTO downloads (
                    id, ott, title_id, content_id, title, status, progress, bytes_written,
                    file_path, created_at, updated_at
                ) VALUES ('legacy-1', 'nf', 't1', 'c1', 'Legacy Movie', 'completed', 100.0, 5000, '', 10, 10);",
            )
            .unwrap();
        }

        // Open with AppDb::open -> migration runs seamlessly and preserves legacy row
        let db = AppDb::open(&db_path).unwrap();
        let legacy = db.get_download("legacy-1").unwrap().expect("legacy row");
        assert_eq!(legacy.title, "Legacy Movie");
        assert!(legacy.audio_tracks.is_empty());
        assert!(legacy.subtitle_tracks.is_empty());

        // Persist a new download with multiple audio and subtitle tracks
        let multi = DownloadRecord {
            id: "multi-1".into(),
            ott: "nf".into(),
            title_id: "t2".into(),
            content_id: "c2".into(),
            title: "Multi Track Movie".into(),
            ep_label: String::new(),
            poster: String::new(),
            quality: "best".into(),
            audio_lang: "hi".into(),
            status: "completed".into(),
            progress: 100.0,
            bytes_written: 123456,
            file_path: "/tmp/multi.mp4".into(),
            file_exists: false,
            error: String::new(),
            created_at: 20,
            updated_at: 20,
            audio_tracks: vec![
                DownloadedAudioTrack {
                    id: "audio_0".into(),
                    lang: "hin".into(),
                    name: "Hindi".into(),
                    is_default: true,
                    file_path: String::new(),
                    stream_index: 0,
                },
                DownloadedAudioTrack {
                    id: "audio_1".into(),
                    lang: "eng".into(),
                    name: "English".into(),
                    is_default: false,
                    file_path: String::new(),
                    stream_index: 1,
                },
            ],
            subtitle_tracks: vec![
                DownloadedSubtitleTrack {
                    id: "sub_0".into(),
                    lang: "en".into(),
                    name: "English".into(),
                    is_default: true,
                    forced: false,
                    file_path: "sub_0.vtt".into(),
                },
                DownloadedSubtitleTrack {
                    id: "sub_1".into(),
                    lang: "hi".into(),
                    name: "Hindi".into(),
                    is_default: false,
                    forced: false,
                    file_path: "sub_1.vtt".into(),
                },
            ],
    ..Default::default()
};
        db.upsert_download(&multi).unwrap();

        let loaded = db.get_download("multi-1").unwrap().expect("multi row");
        assert_eq!(loaded.audio_tracks.len(), 2);
        assert_eq!(loaded.audio_tracks[0].name, "Hindi");
        assert_eq!(loaded.audio_tracks[1].stream_index, 1);
        assert_eq!(loaded.subtitle_tracks.len(), 2);
        assert_eq!(loaded.subtitle_tracks[0].file_path, "sub_0.vtt");
        assert_eq!(loaded.subtitle_tracks[1].lang, "hi");

        let _ = std::fs::remove_dir_all(&tmp);
    }
}

#[cfg(test)]
mod profile_tests;
