//! Local viewer profiles: schema migration, sessions, PIN locks and ownership of late work.

use std::collections::HashMap;
use std::sync::{Arc, MutexGuard};

use argon2::password_hash::{PasswordHash, PasswordHasher, PasswordVerifier, SaltString};
use argon2::Argon2;
use base64::{engine::general_purpose::STANDARD, Engine};
use chrono::Utc;
use rusqlite::{params, Connection, OptionalExtension, TransactionBehavior};
use serde::{Deserialize, Serialize};

use super::{AppDb, AppSettings, DbError};

pub const DEFAULT_AVATAR_ID: &str = "fox";
const MAX_AVATAR_BYTES: usize = 128 * 1024;
const MAX_NAME_CHARS: usize = 40;
const RELOCK_AFTER_SEC: i64 = 300;
const FREE_PIN_ATTEMPTS: u32 = 5;
const MAX_PIN_DELAY_SEC: u64 = 3600;
const SCHEMA_VERSION: i64 = 1;
const JPEG_PREFIX: &str = "data:image/jpeg;base64,";

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ProfileSummary {
    pub id: String,
    pub name: String,
    pub avatar_id: String,
    pub locked: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ProfileState {
    pub profiles: Vec<ProfileSummary>,
    pub active_profile_id: Option<String>,
    pub last_profile_id: Option<String>,
    pub generation: u64,
}

/// A verified selection. It goes stale as soon as the viewer switches or locks.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ProfileSession {
    pub profile_id: String,
    pub generation: u64,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct NewProfile {
    pub name: String,
    pub avatar_id: Option<String>,
    pub pin: Option<String>,
    pub with_recovery_code: bool,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct CreatedProfile {
    pub profile: ProfileSummary,
    /// Shown once; only its verifier is stored.
    pub recovery_code: Option<String>,
}

#[derive(Default)]
pub(super) struct SessionState {
    active: Option<String>,
    generation: u64,
    backgrounded_at: Option<i64>,
    /// Playback session id to owning profile id.
    playbacks: HashMap<String, String>,
}

#[derive(Clone, Copy)]
enum Secret {
    Pin,
    Recovery,
}

struct Lock {
    pin_hash: Option<String>,
    recovery_hash: Option<String>,
    failures: u32,
    retry_at: i64,
}

fn invalid(message: &str) -> DbError {
    DbError::InvalidProfile(message.to_string())
}

fn clean_name(name: &str) -> Result<String, DbError> {
    let name = name.trim();
    if name.is_empty() {
        return Err(invalid("enter a name"));
    }
    if name.chars().count() > MAX_NAME_CHARS || name.chars().any(char::is_control) {
        return Err(invalid("use a shorter name"));
    }
    Ok(name.to_string())
}

fn check_avatar(avatar: &str) -> Result<(), DbError> {
    let valid = match avatar.strip_prefix(JPEG_PREFIX) {
        Some(data) => {
            avatar.len() <= MAX_AVATAR_BYTES
                && STANDARD
                    .decode(data)
                    .is_ok_and(|bytes| bytes.starts_with(&[0xff, 0xd8, 0xff]))
        }
        None => {
            !avatar.is_empty()
                && avatar.len() <= 64
                && avatar
                    .bytes()
                    .all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'-' || b == b'_')
        }
    };
    if valid {
        Ok(())
    } else {
        Err(invalid("unsupported avatar"))
    }
}

fn check_pin(pin: &str) -> Result<(), DbError> {
    if pin.len() == 4 && pin.bytes().all(|b| b.is_ascii_digit()) {
        Ok(())
    } else {
        Err(invalid("a PIN is four digits"))
    }
}

/// Argon2id with the library defaults (19 MiB, 2 passes), which match OWASP's minimum.
fn hash_secret(secret: &str) -> Result<String, DbError> {
    let salt =
        SaltString::encode_b64(uuid::Uuid::new_v4().as_bytes()).map_err(|_| DbError::Hash)?;
    Argon2::default()
        .hash_password(secret.as_bytes(), &salt)
        .map(|hash| hash.to_string())
        .map_err(|_| DbError::Hash)
}

fn secret_matches(secret: &str, stored: &str) -> bool {
    PasswordHash::new(stored).is_ok_and(|hash| {
        Argon2::default()
            .verify_password(secret.as_bytes(), &hash)
            .is_ok()
    })
}

fn normalize_recovery(code: &str) -> String {
    code.chars()
        .filter(char::is_ascii_alphanumeric)
        .map(|c| c.to_ascii_uppercase())
        .collect()
}

/// 12 symbols (60 bits) without the look-alikes I, O, 0 and 1.
fn new_recovery_code() -> String {
    const ALPHABET: &[u8; 32] = b"ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    let random = uuid::Uuid::new_v4();
    let mut code = String::new();
    // Bytes 6 and 8 of a v4 UUID carry fixed version bits.
    let symbols = random
        .as_bytes()
        .iter()
        .enumerate()
        .filter(|(i, _)| *i != 6 && *i != 8)
        .take(12);
    for (n, (_, byte)) in symbols.enumerate() {
        if n > 0 && n % 4 == 0 {
            code.push('-');
        }
        code.push(ALPHABET[usize::from(byte % 32)] as char);
    }
    code
}

fn delay_after(failures: u32) -> u64 {
    if failures < FREE_PIN_ATTEMPTS {
        0
    } else {
        (30u64 << (failures - FREE_PIN_ATTEMPTS).min(7)).min(MAX_PIN_DELAY_SEC)
    }
}

/// Copies the viewer-specific fields of `from` onto `to`; every other setting is shared.
pub(super) fn copy_personal_settings(from: &AppSettings, to: &mut AppSettings) {
    to.default_audio_lang.clone_from(&from.default_audio_lang);
    to.default_sub_lang.clone_from(&from.default_sub_lang);
    to.subtitle_style = from.subtitle_style.clone();
    to.anime_audio_pref.clone_from(&from.anime_audio_pref);
    to.anime_skip_intro.clone_from(&from.anime_skip_intro);
    to.anime_skip_outro.clone_from(&from.anime_skip_outro);
    to.auto_next = from.auto_next;
    to.skip_intro = from.skip_intro;
    to.smart_recommendations = from.smart_recommendations;
    to.personalize_recommendations = from.personalize_recommendations;
}

/// Every table holding rows that belong to one viewer.
const PERSONAL_TABLES: [&str; 9] = [
    "watch_progress",
    "watchlist",
    "track_prefs",
    "title_aspect_ratings",
    "dismissed_recommendations",
    "rec_feedback",
    "hidden_continue_watching",
    "removed_history",
    "profile_kv",
];

/// `(table, column and key definitions, copied columns)` for the pre-profile tables.
const REBUILDS: [(&str, &str, &str); 6] = [
    (
        "watch_progress",
        "ott TEXT NOT NULL, content_id TEXT NOT NULL, title_id TEXT NOT NULL,
         season_id TEXT NOT NULL DEFAULT '', title TEXT NOT NULL,
         ep_label TEXT NOT NULL DEFAULT '', ep_title TEXT NOT NULL DEFAULT '',
         poster TEXT NOT NULL DEFAULT '', backdrop TEXT NOT NULL DEFAULT '',
         position_sec REAL NOT NULL DEFAULT 0, duration_sec REAL NOT NULL DEFAULT 0,
         position_ms INTEGER NOT NULL DEFAULT 0, duration_ms INTEGER NOT NULL DEFAULT 0,
         completed INTEGER NOT NULL DEFAULT 0, updated_at INTEGER NOT NULL,
         next_content_id TEXT NOT NULL DEFAULT '', next_season_id TEXT NOT NULL DEFAULT '',
         next_season_num INTEGER NOT NULL DEFAULT 0, next_episode_num INTEGER NOT NULL DEFAULT 0,
         next_episode_title TEXT NOT NULL DEFAULT '', next_still_url TEXT NOT NULL DEFAULT '',
         series_finished INTEGER NOT NULL DEFAULT 0,
         PRIMARY KEY (profile_id, ott, content_id)",
        "ott, content_id, title_id, season_id, title, ep_label, ep_title, poster, backdrop,
         position_sec, duration_sec, position_ms, duration_ms, completed, updated_at,
         next_content_id, next_season_id, next_season_num, next_episode_num,
         next_episode_title, next_still_url, series_finished",
    ),
    (
        "watchlist",
        "ott TEXT NOT NULL, title_id TEXT NOT NULL, kind TEXT NOT NULL DEFAULT 'movie',
         title TEXT NOT NULL, year TEXT NOT NULL DEFAULT '', poster TEXT NOT NULL DEFAULT '',
         backdrop TEXT NOT NULL DEFAULT '', added_at INTEGER NOT NULL,
         PRIMARY KEY (profile_id, ott, title_id)",
        "ott, title_id, kind, title, year, poster, backdrop, added_at",
    ),
    (
        "track_prefs",
        "ott TEXT NOT NULL, title_id TEXT NOT NULL, audio_lang TEXT, sub_lang TEXT,
         sub_offset_ms INTEGER NOT NULL DEFAULT 0, updated_at INTEGER NOT NULL,
         PRIMARY KEY (profile_id, ott, title_id)",
        "ott, title_id, audio_lang, sub_lang, sub_offset_ms, updated_at",
    ),
    (
        "title_aspect_ratings",
        "ott TEXT NOT NULL, title_id TEXT NOT NULL, title TEXT NOT NULL,
         imdb_id TEXT NOT NULL DEFAULT '', aspect TEXT NOT NULL, rating INTEGER NOT NULL,
         updated_at INTEGER NOT NULL, PRIMARY KEY (profile_id, ott, title_id, aspect)",
        "ott, title_id, title, imdb_id, aspect, rating, updated_at",
    ),
    (
        "dismissed_recommendations",
        "dismiss_key TEXT NOT NULL, title TEXT NOT NULL, imdb_id TEXT NOT NULL DEFAULT '',
         updated_at INTEGER NOT NULL, PRIMARY KEY (profile_id, dismiss_key)",
        "dismiss_key, title, imdb_id, updated_at",
    ),
    (
        "rec_feedback",
        "id INTEGER PRIMARY KEY AUTOINCREMENT, imdb_id TEXT NOT NULL DEFAULT '',
         ott TEXT NOT NULL, title_id TEXT NOT NULL, top_aspect TEXT NOT NULL DEFAULT '',
         action TEXT NOT NULL, created_at INTEGER NOT NULL",
        "id, imdb_id, ott, title_id, top_aspect, action, created_at",
    ),
];

/// Moves the single-viewer library into an unlocked "Main" profile. The version is recorded in
/// the same transaction, so an interrupted upgrade leaves the old schema untouched.
pub(super) fn migrate(conn: &mut Connection) -> Result<(), DbError> {
    let tx = conn.transaction_with_behavior(TransactionBehavior::Immediate)?;
    let version: i64 = tx.query_row("PRAGMA user_version", [], |r| r.get(0))?;
    if version >= SCHEMA_VERSION {
        return Ok(());
    }
    tx.execute_batch(
        "CREATE TABLE profiles (
             id TEXT PRIMARY KEY, name TEXT NOT NULL, avatar_id TEXT NOT NULL,
             created_at INTEGER NOT NULL, pin_hash TEXT, recovery_hash TEXT,
             pin_failures INTEGER NOT NULL DEFAULT 0, retry_at INTEGER NOT NULL DEFAULT 0,
             settings_json TEXT);
         CREATE TABLE hidden_continue_watching (
             profile_id TEXT NOT NULL, ott TEXT NOT NULL, title_id TEXT NOT NULL,
             hidden_at INTEGER NOT NULL, PRIMARY KEY (profile_id, ott, title_id));
         CREATE TABLE removed_history (
             profile_id TEXT NOT NULL, ott TEXT NOT NULL, title_id TEXT NOT NULL,
             removed_at INTEGER NOT NULL, PRIMARY KEY (profile_id, ott, title_id));
         CREATE TABLE profile_kv (
             profile_id TEXT NOT NULL, key TEXT NOT NULL, value TEXT NOT NULL,
             PRIMARY KEY (profile_id, key));",
    )?;
    let main = uuid::Uuid::new_v4().to_string();
    tx.execute(
        "INSERT INTO profiles (id, name, avatar_id, created_at, settings_json)
         VALUES (?1, 'Main', ?2, ?3, (SELECT value FROM kv WHERE key = 'settings'))",
        params![main, DEFAULT_AVATAR_ID, Utc::now().timestamp()],
    )?;

    for (table, definition, columns) in REBUILDS {
        tx.execute_batch(&format!(
            "CREATE TABLE {table}_profiled (profile_id TEXT NOT NULL, {definition});"
        ))?;
        let copied = tx.execute(
            &format!(
                "INSERT INTO {table}_profiled (profile_id, {columns})
                 SELECT ?1, {columns} FROM {table}"
            ),
            [&main],
        )?;
        let existing: i64 =
            tx.query_row(&format!("SELECT COUNT(*) FROM {table}"), [], |r| r.get(0))?;
        if usize::try_from(existing) != Ok(copied) {
            return Err(DbError::Migration(table));
        }
        tx.execute_batch(&format!(
            "DROP TABLE {table}; ALTER TABLE {table}_profiled RENAME TO {table};"
        ))?;
    }

    tx.execute_batch(
        "CREATE INDEX idx_progress_recent ON watch_progress(profile_id, updated_at DESC);
         CREATE INDEX idx_progress_by_title ON watch_progress(profile_id, ott, title_id);
         CREATE INDEX idx_watchlist_recent ON watchlist(profile_id, added_at DESC);
         CREATE INDEX idx_ratings_recent ON title_aspect_ratings(profile_id, updated_at DESC);
         CREATE INDEX idx_feedback_recent ON rec_feedback(profile_id, created_at DESC);",
    )?;
    tx.pragma_update(None, "user_version", SCHEMA_VERSION)?;
    tx.commit()?;
    Ok(())
}

fn exists(conn: &Connection, id: &str) -> Result<bool, DbError> {
    Ok(conn
        .query_row("SELECT 1 FROM profiles WHERE id = ?1", [id], |_| Ok(()))
        .optional()?
        .is_some())
}

fn summaries(conn: &Connection) -> Result<Vec<ProfileSummary>, DbError> {
    let mut stmt = conn.prepare(
        "SELECT id, name, avatar_id, pin_hash IS NOT NULL FROM profiles
         ORDER BY created_at, rowid",
    )?;
    let rows = stmt.query_map([], |r| {
        Ok(ProfileSummary {
            id: r.get(0)?,
            name: r.get(1)?,
            avatar_id: r.get(2)?,
            locked: r.get(3)?,
        })
    })?;
    Ok(rows.collect::<Result<_, _>>()?)
}

fn summary(conn: &Connection, id: &str) -> Result<ProfileSummary, DbError> {
    summaries(conn)?
        .into_iter()
        .find(|p| p.id == id)
        .ok_or(DbError::ProfileNotFound)
}

fn ensure_unique_name(conn: &Connection, name: &str, except: &str) -> Result<(), DbError> {
    let wanted = name.to_lowercase();
    if summaries(conn)?
        .iter()
        .any(|p| p.id != except && p.name.to_lowercase() == wanted)
    {
        return Err(invalid("that name is already used"));
    }
    Ok(())
}

impl AppDb {
    fn conn(&self) -> Result<MutexGuard<'_, Connection>, DbError> {
        self.conn.lock().map_err(|_| DbError::Lock)
    }

    /// Lock order is connection, then session.
    fn session(&self) -> MutexGuard<'_, SessionState> {
        self.session
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
    }

    fn pin_gate(&self) -> Result<MutexGuard<'_, ()>, DbError> {
        self.pin_gate.lock().map_err(|_| DbError::Lock)
    }

    /// The connection and the profile personal queries must be filtered by. Fails closed.
    pub(super) fn scope(&self) -> Result<(MutexGuard<'_, Connection>, String), DbError> {
        let conn = self.conn()?;
        let id = match &self.owner {
            Some(owner) if exists(&conn, owner)? => owner.clone(),
            Some(_) => return Err(DbError::ProfileNotFound),
            None => self.session().active.clone().ok_or(DbError::NoProfile)?,
        };
        Ok((conn, id))
    }

    fn bound(&self, owner: String) -> AppDb {
        AppDb {
            conn: Arc::clone(&self.conn),
            default_download_dir: self.default_download_dir.clone(),
            session: Arc::clone(&self.session),
            pin_gate: Arc::clone(&self.pin_gate),
            owner: Some(owner),
        }
    }

    fn activate(&self, conn: &Connection, id: &str) -> Result<ProfileSession, DbError> {
        conn.execute(
            "INSERT INTO kv (key, value) VALUES ('profiles.last_selected', ?1)
             ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            [id],
        )?;
        let mut session = self.session();
        if session.active.as_deref() != Some(id) {
            session.active = Some(id.to_string());
            session.generation += 1;
        }
        Ok(ProfileSession {
            profile_id: id.to_string(),
            generation: session.generation,
        })
    }

    /// Cold start: only a sole, unlocked profile is selected without asking.
    pub(super) fn auto_select(&self) -> Result<(), DbError> {
        let conn = self.conn()?;
        if let [only] = summaries(&conn)?.as_slice() {
            if !only.locked {
                self.activate(&conn, &only.id)?;
            }
        }
        Ok(())
    }

    pub fn list_profiles(&self) -> Result<Vec<ProfileSummary>, DbError> {
        summaries(&*self.conn()?)
    }

    pub fn profile_state(&self) -> Result<ProfileState, DbError> {
        let conn = self.conn()?;
        let profiles = summaries(&conn)?;
        let last: Option<String> = conn
            .query_row(
                "SELECT value FROM kv WHERE key = 'profiles.last_selected'",
                [],
                |r| r.get(0),
            )
            .optional()?;
        let session = self.session();
        Ok(ProfileState {
            last_profile_id: last.filter(|id| profiles.iter().any(|p| &p.id == id)),
            profiles,
            active_profile_id: session.active.clone(),
            generation: session.generation,
        })
    }

    /// Checks a PIN or recovery code, persisting the retry delay. The caller holds `pin_gate`.
    fn verify(&self, id: &str, kind: Secret, secret: Option<&str>) -> Result<Lock, DbError> {
        let lock = self
            .conn()?
            .query_row(
                "SELECT pin_hash, recovery_hash, pin_failures, retry_at
                 FROM profiles WHERE id = ?1",
                [id],
                |r| {
                    Ok(Lock {
                        pin_hash: r.get(0)?,
                        recovery_hash: r.get(1)?,
                        failures: r.get(2)?,
                        retry_at: r.get(3)?,
                    })
                },
            )
            .optional()?
            .ok_or(DbError::ProfileNotFound)?;
        if lock.pin_hash.is_none() {
            return Ok(lock);
        }
        let secret = secret.ok_or(DbError::PinRequired)?;
        let now = Utc::now().timestamp();
        if lock.retry_at > now {
            return Err(DbError::PinDelayed {
                retry_after_sec: ((lock.retry_at - now) as u64).min(MAX_PIN_DELAY_SEC),
            });
        }
        // Count the attempt before hashing so killing the app cannot skip the delay.
        let failures = lock.failures.saturating_add(1);
        let delay = delay_after(failures);
        self.conn()?.execute(
            "UPDATE profiles SET pin_failures = ?2, retry_at = ?3 WHERE id = ?1",
            params![id, failures, now + delay as i64],
        )?;
        let stored = match kind {
            Secret::Pin => &lock.pin_hash,
            Secret::Recovery => &lock.recovery_hash,
        };
        if !stored.as_deref().is_some_and(|h| secret_matches(secret, h)) {
            return Err(DbError::WrongPin {
                retry_after_sec: delay,
            });
        }
        self.conn()?.execute(
            "UPDATE profiles SET pin_failures = 0, retry_at = 0 WHERE id = ?1",
            [id],
        )?;
        Ok(lock)
    }

    /// Creates a profile without switching to it. Hashing is slow: call off the UI thread.
    pub fn create_profile(&self, new: &NewProfile) -> Result<CreatedProfile, DbError> {
        let name = clean_name(&new.name)?;
        let avatar = new.avatar_id.as_deref().unwrap_or(DEFAULT_AVATAR_ID);
        check_avatar(avatar)?;
        let pin_hash = match new.pin.as_deref() {
            Some(pin) => {
                check_pin(pin)?;
                Some(hash_secret(pin)?)
            }
            None => None,
        };
        let recovery_code = (new.with_recovery_code && pin_hash.is_some()).then(new_recovery_code);
        let recovery_hash = recovery_code
            .as_deref()
            .map(|code| hash_secret(&normalize_recovery(code)))
            .transpose()?;

        let conn = self.conn()?;
        ensure_unique_name(&conn, &name, "")?;
        let id = uuid::Uuid::new_v4().to_string();
        conn.execute(
            "INSERT INTO profiles (id, name, avatar_id, created_at, pin_hash, recovery_hash)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
            params![
                id,
                name,
                avatar,
                Utc::now().timestamp(),
                pin_hash,
                recovery_hash
            ],
        )?;
        Ok(CreatedProfile {
            profile: summary(&conn, &id)?,
            recovery_code,
        })
    }

    pub fn update_profile(
        &self,
        id: &str,
        current_pin: Option<&str>,
        name: Option<&str>,
        avatar_id: Option<&str>,
    ) -> Result<ProfileSummary, DbError> {
        let name = name.map(clean_name).transpose()?;
        avatar_id.map(check_avatar).transpose()?;
        let _gate = self.pin_gate()?;
        self.verify(id, Secret::Pin, current_pin)?;
        let conn = self.conn()?;
        if let Some(name) = &name {
            ensure_unique_name(&conn, name, id)?;
        }
        conn.execute(
            "UPDATE profiles SET name = COALESCE(?2, name), avatar_id = COALESCE(?3, avatar_id)
             WHERE id = ?1",
            params![id, name, avatar_id],
        )?;
        summary(&conn, id)
    }

    /// Adds, changes or (with `new_pin: None`) removes a lock. Returns a new recovery code if asked.
    pub fn set_profile_pin(
        &self,
        id: &str,
        current_pin: Option<&str>,
        new_pin: Option<&str>,
        with_recovery_code: bool,
    ) -> Result<Option<String>, DbError> {
        new_pin.map(check_pin).transpose()?;
        let _gate = self.pin_gate()?;
        self.verify(id, Secret::Pin, current_pin)?;
        let pin_hash = new_pin.map(hash_secret).transpose()?;
        let code = (with_recovery_code && new_pin.is_some()).then(new_recovery_code);
        let recovery_hash = code
            .as_deref()
            .map(|code| hash_secret(&normalize_recovery(code)))
            .transpose()?;
        // Changing the PIN keeps an existing recovery code unless a new one was requested.
        self.conn()?.execute(
            "UPDATE profiles SET pin_hash = ?2,
                 recovery_hash = CASE WHEN ?2 IS NULL THEN NULL ELSE COALESCE(?3, recovery_hash) END,
                 pin_failures = 0, retry_at = 0
             WHERE id = ?1",
            params![id, pin_hash, recovery_hash],
        )?;
        Ok(code)
    }

    /// Removes a profile and its personal rows. Downloads are shared and stay.
    pub fn delete_profile(
        &self,
        id: &str,
        confirm_name: &str,
        current_pin: Option<&str>,
    ) -> Result<(), DbError> {
        let _gate = self.pin_gate()?;
        {
            let conn = self.conn()?;
            let profile = summary(&conn, id)?;
            if summaries(&conn)?.len() <= 1 {
                return Err(DbError::LastProfile);
            }
            if profile.name != confirm_name.trim() {
                return Err(invalid("the name does not match"));
            }
        }
        self.verify(id, Secret::Pin, current_pin)?;
        let mut conn = self.conn()?;
        let tx = conn.transaction()?;
        for table in PERSONAL_TABLES {
            tx.execute(&format!("DELETE FROM {table} WHERE profile_id = ?1"), [id])?;
        }
        tx.execute("DELETE FROM profiles WHERE id = ?1", [id])?;
        tx.commit()?;
        let mut session = self.session();
        session.playbacks.retain(|_, owner| owner != id);
        if session.active.as_deref() == Some(id) {
            session.active = None;
            session.generation += 1;
        }
        Ok(())
    }

    /// Selects a profile after checking its lock.
    pub fn unlock_profile(&self, id: &str, pin: Option<&str>) -> Result<ProfileSession, DbError> {
        let _gate = self.pin_gate()?;
        self.verify(id, Secret::Pin, pin)?;
        self.activate(&*self.conn()?, id)
    }

    /// Unlocks with the single-use recovery code, replacing or removing the PIN.
    pub fn recover_profile(
        &self,
        id: &str,
        recovery_code: &str,
        new_pin: Option<&str>,
    ) -> Result<ProfileSession, DbError> {
        new_pin.map(check_pin).transpose()?;
        let _gate = self.pin_gate()?;
        let lock = self.verify(
            id,
            Secret::Recovery,
            Some(&normalize_recovery(recovery_code)),
        )?;
        if lock.pin_hash.is_none() {
            return Err(invalid("this profile has no PIN"));
        }
        let pin_hash = new_pin.map(hash_secret).transpose()?;
        let conn = self.conn()?;
        conn.execute(
            "UPDATE profiles SET pin_hash = ?2, recovery_hash = NULL WHERE id = ?1",
            params![id, pin_hash],
        )?;
        self.activate(&conn, id)
    }

    /// Returns to the picker. Work already bound to a profile keeps its owner.
    pub fn lock_session(&self) {
        let mut session = self.session();
        if session.active.take().is_some() {
            session.generation += 1;
        }
    }

    pub fn current_session(&self) -> Option<ProfileSession> {
        let session = self.session();
        session.active.clone().map(|profile_id| ProfileSession {
            profile_id,
            generation: session.generation,
        })
    }

    pub fn is_session_current(&self, expected: &ProfileSession) -> bool {
        self.current_session().as_ref() == Some(expected)
    }

    /// Changes on every switch and lock; lets caches reject stale results.
    pub fn session_generation(&self) -> u64 {
        self.session().generation
    }

    /// The profile this handle reads and writes.
    pub fn profile_id(&self) -> Option<String> {
        self.owner.clone().or_else(|| self.session().active.clone())
    }

    /// A handle for a caller that proves its view is still the current one.
    pub fn for_session(&self, expected: &ProfileSession) -> Result<AppDb, DbError> {
        if self.is_session_current(expected) {
            Ok(self.bound(expected.profile_id.clone()))
        } else {
            Err(DbError::StaleSession)
        }
    }

    /// A handle that keeps writing to today's owner even after the viewer switches.
    pub fn pin(&self) -> Result<AppDb, DbError> {
        let (conn, id) = self.scope()?;
        drop(conn);
        Ok(self.bound(id))
    }

    pub fn begin_playback(&self) -> Result<String, DbError> {
        let (_conn, owner) = self.scope()?;
        let id = uuid::Uuid::new_v4().to_string();
        self.session().playbacks.insert(id.clone(), owner);
        Ok(id)
    }

    pub fn for_playback(&self, playback_id: &str) -> Result<AppDb, DbError> {
        let owner = self.session().playbacks.get(playback_id).cloned();
        owner
            .map(|owner| self.bound(owner))
            .ok_or(DbError::StaleSession)
    }

    pub fn end_playback(&self, playback_id: &str) {
        self.session().playbacks.remove(playback_id);
    }

    pub fn app_backgrounded(&self) {
        self.background_at(Utc::now().timestamp());
    }

    /// Returns true when a locked profile was relocked. Playback and PiP do not count as away.
    pub fn app_foregrounded(&self, playback_active: bool) -> bool {
        self.foreground_at(Utc::now().timestamp(), playback_active)
    }

    // Wall-clock time: monotonic clocks can stop while a device sleeps.
    pub(super) fn background_at(&self, now: i64) {
        self.session().backgrounded_at.get_or_insert(now);
    }

    pub(super) fn foreground_at(&self, now: i64, playback_active: bool) -> bool {
        let Some(since) = self.session().backgrounded_at.take() else {
            return false;
        };
        if playback_active || now - since < RELOCK_AFTER_SEC {
            return false;
        }
        let locked = self.current_session().is_some_and(|current| {
            self.list_profiles().map_or(true, |profiles| {
                profiles
                    .iter()
                    .any(|p| p.id == current.profile_id && p.locked)
            })
        });
        if locked {
            self.lock_session();
        }
        locked
    }

    pub fn get_profile_value(&self, key: &str) -> Result<Option<String>, DbError> {
        let (conn, profile) = self.scope()?;
        Ok(conn
            .query_row(
                "SELECT value FROM profile_kv WHERE profile_id = ?1 AND key = ?2",
                params![profile, key],
                |r| r.get(0),
            )
            .optional()?)
    }

    pub fn set_profile_value(&self, key: &str, value: &str) -> Result<(), DbError> {
        let (conn, profile) = self.scope()?;
        conn.execute(
            "INSERT INTO profile_kv (profile_id, key, value) VALUES (?1, ?2, ?3)
             ON CONFLICT(profile_id, key) DO UPDATE SET value = excluded.value",
            params![profile, key, value],
        )?;
        Ok(())
    }
}
