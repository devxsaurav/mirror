use std::collections::HashMap;
use std::path::PathBuf;

use rusqlite::Connection;

use super::*;

fn progress(title_id: &str, position_ms: i64) -> WatchProgress {
    WatchProgress {
        ott: "nf".into(),
        content_id: title_id.into(),
        title_id: title_id.into(),
        title: title_id.into(),
        position_ms,
        duration_ms: 3_600_000,
        ..Default::default()
    }
}

fn bookmark(title_id: &str) -> WatchlistItem {
    WatchlistItem {
        ott: "nf".into(),
        title_id: title_id.into(),
        kind: "movie".into(),
        title: title_id.into(),
        year: String::new(),
        poster: String::new(),
        backdrop: String::new(),
        added_at: 0,
    }
}

fn new_profile(name: &str, pin: Option<&str>) -> NewProfile {
    NewProfile {
        name: name.into(),
        pin: pin.map(Into::into),
        ..Default::default()
    }
}

fn add(db: &AppDb, name: &str, pin: Option<&str>) -> String {
    db.create_profile(&new_profile(name, pin))
        .unwrap()
        .profile
        .id
}

fn main_id(db: &AppDb) -> String {
    db.profile_id().expect("an active profile")
}

fn temp_db() -> PathBuf {
    let dir = std::env::temp_dir().join(format!("mirror-profiles-{}", uuid::Uuid::new_v4()));
    std::fs::create_dir_all(&dir).unwrap();
    dir.join("mirror.db")
}

/// The pre-profile schema, including a legacy seconds-only progress table.
const LEGACY: &str = "
CREATE TABLE kv (key TEXT PRIMARY KEY, value TEXT NOT NULL);
INSERT INTO kv VALUES ('usertoken', 'secret-token');
CREATE TABLE watch_progress (
    ott TEXT NOT NULL, content_id TEXT NOT NULL, title_id TEXT NOT NULL,
    season_id TEXT NOT NULL DEFAULT '', title TEXT NOT NULL,
    ep_label TEXT NOT NULL DEFAULT '', ep_title TEXT NOT NULL DEFAULT '',
    poster TEXT NOT NULL DEFAULT '', backdrop TEXT NOT NULL DEFAULT '',
    position_sec REAL NOT NULL DEFAULT 0, duration_sec REAL NOT NULL DEFAULT 0,
    completed INTEGER NOT NULL DEFAULT 0, updated_at INTEGER NOT NULL,
    PRIMARY KEY (ott, content_id));
INSERT INTO watch_progress (ott, content_id, title_id, title, position_sec, duration_sec, updated_at)
    VALUES ('nf', 'm1', 'm1', 'Movie', 120.5, 3600, 1700000000);
CREATE TABLE watchlist (
    ott TEXT NOT NULL, title_id TEXT NOT NULL, kind TEXT NOT NULL DEFAULT 'movie',
    title TEXT NOT NULL, year TEXT NOT NULL DEFAULT '', poster TEXT NOT NULL DEFAULT '',
    backdrop TEXT NOT NULL DEFAULT '', added_at INTEGER NOT NULL, PRIMARY KEY (ott, title_id));
INSERT INTO watchlist (ott, title_id, title, added_at) VALUES ('nf', 'm1', 'Movie', 5);
CREATE TABLE track_prefs (
    ott TEXT NOT NULL, title_id TEXT NOT NULL, audio_lang TEXT, sub_lang TEXT,
    sub_offset_ms INTEGER NOT NULL DEFAULT 0, updated_at INTEGER NOT NULL,
    PRIMARY KEY (ott, title_id));
INSERT INTO track_prefs VALUES ('nf', 'm1', 'hi', 'en', 100, 5);
CREATE TABLE title_aspect_ratings (
    ott TEXT NOT NULL, title_id TEXT NOT NULL, title TEXT NOT NULL,
    imdb_id TEXT NOT NULL DEFAULT '', aspect TEXT NOT NULL, rating INTEGER NOT NULL,
    updated_at INTEGER NOT NULL, PRIMARY KEY (ott, title_id, aspect));
INSERT INTO title_aspect_ratings VALUES ('nf', 'm1', 'Movie', 'tt1', 'suspense', 2, 5);
CREATE TABLE dismissed_recommendations (
    dismiss_key TEXT PRIMARY KEY, title TEXT NOT NULL,
    imdb_id TEXT NOT NULL DEFAULT '', updated_at INTEGER NOT NULL);
INSERT INTO dismissed_recommendations VALUES ('tt9', 'Nope', 'tt9', 5);
CREATE TABLE rec_feedback (
    id INTEGER PRIMARY KEY AUTOINCREMENT, imdb_id TEXT NOT NULL DEFAULT '', ott TEXT NOT NULL,
    title_id TEXT NOT NULL, top_aspect TEXT NOT NULL DEFAULT '', action TEXT NOT NULL,
    created_at INTEGER NOT NULL);
INSERT INTO rec_feedback (imdb_id, ott, title_id, top_aspect, action, created_at)
    VALUES ('tt1', 'nf', 'm1', 'suspense', 'open', 5);
";

fn assert_legacy_library(db: &AppDb) {
    let profiles = db.list_profiles().unwrap();
    assert_eq!(profiles.len(), 1);
    assert_eq!(profiles[0].name, "Main");
    assert_eq!(profiles[0].avatar_id, "fox");
    assert!(!profiles[0].locked);
    assert_eq!(db.profile_id().as_deref(), Some(profiles[0].id.as_str()));
    assert_eq!(
        db.get_progress("nf", "m1").unwrap().unwrap().position_ms,
        120_500
    );
    assert!(db.is_in_watchlist("nf", "m1").unwrap());
    assert_eq!(
        db.get_track_pref("nf", "m1")
            .unwrap()
            .unwrap()
            .audio_lang
            .as_deref(),
        Some("hi")
    );
    assert_eq!(
        db.get_title_aspect_ratings("nf", "m1")
            .unwrap()
            .get("suspense"),
        Some(&2)
    );
    assert!(db.list_dismissed_keys().unwrap().contains("tt9"));
    assert!(db
        .get_feedback_aspect_boosts()
        .unwrap()
        .contains_key("suspense"));
    assert_eq!(db.get_token().unwrap().as_deref(), Some("secret-token"));
}

#[test]
fn upgrade_moves_the_library_into_main_and_is_idempotent() {
    let path = temp_db();
    Connection::open(&path)
        .unwrap()
        .execute_batch(LEGACY)
        .unwrap();
    let first = {
        let db = AppDb::open(&path).unwrap();
        assert_legacy_library(&db);
        main_id(&db)
    };
    let db = AppDb::open(&path).unwrap();
    assert_legacy_library(&db);
    assert_eq!(main_id(&db), first);
    let _ = std::fs::remove_dir_all(path.parent().unwrap());
}

#[test]
fn interrupted_upgrade_rolls_back_and_can_be_retried() {
    let path = temp_db();
    let raw = Connection::open(&path).unwrap();
    raw.execute_batch(LEGACY).unwrap();
    // Collides with a table the rebuild needs, after earlier tables were already replaced.
    raw.execute_batch("CREATE TABLE rec_feedback_profiled (x INTEGER);")
        .unwrap();
    assert!(AppDb::open(&path).is_err());

    let version: i64 = raw
        .query_row("PRAGMA user_version", [], |r| r.get(0))
        .unwrap();
    assert_eq!(version, 0);
    let profile_columns: i64 = raw
        .query_row(
            "SELECT COUNT(*) FROM pragma_table_info('watch_progress') WHERE name = 'profile_id'",
            [],
            |r| r.get(0),
        )
        .unwrap();
    assert_eq!(profile_columns, 0);
    raw.execute_batch("DROP TABLE rec_feedback_profiled;")
        .unwrap();
    drop(raw);

    assert_legacy_library(&AppDb::open(&path).unwrap());
    let _ = std::fs::remove_dir_all(path.parent().unwrap());
}

#[test]
fn identical_titles_stay_isolated_between_profiles() {
    let db = AppDb::open_in_memory().unwrap();
    let main = main_id(&db);
    let other = add(&db, "Guest", None);
    db.upsert_progress(&progress("m1", 600_000)).unwrap();
    db.add_watchlist(&bookmark("m1")).unwrap();
    db.save_track_pref(&TrackPref {
        ott: "nf".into(),
        title_id: "m1".into(),
        audio_lang: Some("hi".into()),
        sub_lang: None,
        sub_offset_ms: 0,
    })
    .unwrap();
    db.save_title_aspect_ratings("nf", "m1", "M", "tt1", &HashMap::from([("cast".into(), 2)]))
        .unwrap();
    db.dismiss_recommendation("tt2", "No", "tt2").unwrap();
    db.record_rec_feedback("tt1", "nf", "m1", "cast", "open")
        .unwrap();
    db.set_profile_value("searchRecents", "[\"dark\"]").unwrap();

    db.unlock_profile(&other, None).unwrap();
    assert!(db.get_progress("nf", "m1").unwrap().is_none());
    assert!(db.title_progress("nf", "m1").unwrap().is_empty());
    assert!(db.continue_watching(10).unwrap().is_empty());
    assert!(db.all_watch_progress(10).unwrap().is_empty());
    assert!(!db.is_in_watchlist("nf", "m1").unwrap());
    assert!(db.list_watchlist().unwrap().is_empty());
    assert!(db.get_track_pref("nf", "m1").unwrap().is_none());
    assert!(db.all_track_prefs().unwrap().is_empty());
    assert!(db.get_title_aspect_ratings("nf", "m1").unwrap().is_empty());
    assert!(db.get_positively_rated_titles(5).unwrap().is_empty());
    assert!(db.get_decayed_aspect_priors(45.0).unwrap().is_empty());
    assert!(db.list_dismissed_keys().unwrap().is_empty());
    assert!(db.get_feedback_aspect_boosts().unwrap().is_empty());
    assert!(db.get_profile_value("searchRecents").unwrap().is_none());
    let stats = db.taste_stats().unwrap();
    assert_eq!((stats.rated_titles, stats.dismissed_titles), (0, 0));

    // The same keys can be written independently, and clearing only affects the viewer.
    db.upsert_progress(&progress("m1", 60_000)).unwrap();
    assert!(db.toggle_watchlist(&bookmark("m1")).unwrap());
    db.dismiss_recommendation("tt2", "No", "tt2").unwrap();
    db.clear_taste_history().unwrap();
    db.clear_history().unwrap();
    db.unlock_profile(&main, None).unwrap();
    assert_eq!(
        db.get_progress("nf", "m1").unwrap().unwrap().position_ms,
        600_000
    );
    assert!(db.is_in_watchlist("nf", "m1").unwrap());
    assert_eq!(db.taste_stats().unwrap().dismissed_titles, 1);
}

#[test]
fn another_viewers_newer_plays_cannot_push_my_title_out() {
    let db = AppDb::open_in_memory().unwrap();
    let main = main_id(&db);
    let other = add(&db, "Guest", None);
    let mut mine = progress("mine", 600_000);
    mine.updated_at = 1_000;
    db.merge_remote_progress(&mine).unwrap();
    db.unlock_profile(&other, None).unwrap();
    for i in 0..121 {
        db.upsert_progress(&progress(&format!("t{i}"), 600_000))
            .unwrap();
    }
    db.unlock_profile(&main, None).unwrap();
    let cw = db.continue_watching(10).unwrap();
    assert_eq!(cw.len(), 1);
    assert_eq!(cw[0].title_id, "mine");
}

#[test]
fn hiding_keeps_progress_until_new_playback() {
    let db = AppDb::open_in_memory().unwrap();
    db.upsert_progress(&progress("m1", 600_000)).unwrap();
    db.remove_continue_watching("nf", "m1").unwrap();
    assert!(db.continue_watching(10).unwrap().is_empty());
    assert_eq!(
        db.get_progress("nf", "m1").unwrap().unwrap().position_ms,
        600_000
    );
    assert_eq!(db.history(10, 0).unwrap().len(), 1);

    // Background refreshes repeat the same position or only resolve Up Next.
    db.upsert_progress(&progress("m1", 600_000)).unwrap();
    db.mark_series_finished("nf", "nothing").unwrap();
    let mut stale = progress("m1", 700_000);
    stale.updated_at = 1_000;
    db.merge_remote_progress(&stale).unwrap();
    assert!(db.continue_watching(10).unwrap().is_empty());

    db.upsert_progress(&progress("m1", 660_000)).unwrap();
    assert_eq!(db.continue_watching(10).unwrap().len(), 1);
}

#[test]
fn history_is_one_row_per_title_and_removal_keeps_bookmarks() {
    let db = AppDb::open_in_memory().unwrap();
    for (content, ts) in [("e1", 100), ("e2", 300)] {
        let mut row = progress("show", 600_000);
        row.content_id = content.into();
        row.season_id = "s1".into();
        row.updated_at = ts;
        db.merge_remote_progress(&row).unwrap();
    }
    let mut film = progress("film", 3_600_000);
    film.updated_at = 200;
    db.merge_remote_progress(&film).unwrap();
    db.add_watchlist(&bookmark("show")).unwrap();

    let history = db.history(10, 0).unwrap();
    let ids: Vec<_> = history.iter().map(|r| r.content_id.as_str()).collect();
    assert_eq!(ids, ["e2", "film"]);
    assert_eq!(db.history(1, 1).unwrap()[0].content_id, "film");

    db.remove_from_history("nf", "show").unwrap();
    assert!(db.title_progress("nf", "show").unwrap().is_empty());
    assert!(db.is_in_watchlist("nf", "show").unwrap());
    // A periodic TV history import must not bring the removed title back.
    let mut old = progress("show", 600_000);
    old.updated_at = 300;
    assert!(!db.merge_remote_progress(&old).unwrap());
    db.clear_history().unwrap();
    assert!(db.history(10, 0).unwrap().is_empty());
    assert!(!db.merge_remote_progress(&film).unwrap());
}

#[test]
fn names_avatars_and_deletion_are_validated() {
    let db = AppDb::open_in_memory().unwrap();
    let main = main_id(&db);
    assert!(db.create_profile(&new_profile("  ", None)).is_err());
    assert!(db.create_profile(&new_profile(" main ", None)).is_err());
    assert!(db
        .create_profile(&new_profile(&"x".repeat(41), None))
        .is_err());
    let zoe = db
        .create_profile(&new_profile("  Zoë  ", None))
        .unwrap()
        .profile;
    assert_eq!((zoe.name.as_str(), zoe.avatar_id.as_str()), ("Zoë", "fox"));
    assert!(db.create_profile(&new_profile("ZOË", None)).is_err());

    let jpeg = "data:image/jpeg;base64,/9j/4AAQSkZJRg==";
    let edited = db.update_profile(&zoe.id, None, None, Some(jpeg)).unwrap();
    assert_eq!(edited.avatar_id, jpeg);
    let too_big = format!("data:image/jpeg;base64,/9j/{}", "A".repeat(128 * 1024));
    for bad in [
        "https://example.com/a.jpg",
        "data:image/png;base64,iVBORw0KGgo=",
        "data:image/jpeg;base64,aGVsbG8=",
        "data:image/jpeg;base64,!!!",
        "../fox",
        "",
        too_big.as_str(),
    ] {
        assert!(
            db.update_profile(&zoe.id, None, None, Some(bad)).is_err(),
            "{:.40}",
            bad
        );
    }

    assert!(db.delete_profile(&zoe.id, "Main", None).is_err());
    db.unlock_profile(&zoe.id, None).unwrap();
    db.upsert_progress(&progress("m1", 600_000)).unwrap();
    let pinned = db.pin().unwrap();
    db.delete_profile(&zoe.id, "Zoë", None).unwrap();
    assert!(db.current_session().is_none());
    assert!(matches!(db.list_watchlist(), Err(DbError::NoProfile)));
    assert!(matches!(
        pinned.upsert_progress(&progress("m1", 1)),
        Err(DbError::ProfileNotFound)
    ));
    assert!(matches!(
        db.delete_profile(&main, "Main", None),
        Err(DbError::LastProfile)
    ));
    let conn = db.conn.lock().unwrap();
    let orphans: i64 = conn
        .query_row("SELECT COUNT(*) FROM watch_progress", [], |r| r.get(0))
        .unwrap();
    assert_eq!(orphans, 0);
}

#[test]
fn cold_start_only_auto_selects_a_sole_unlocked_profile() {
    let path = temp_db();
    let (main, locked) = {
        let db = AppDb::open(&path).unwrap();
        let main = main_id(&db);
        (main, add(&db, "Kid", Some("1234")))
    };
    {
        let db = AppDb::open(&path).unwrap();
        assert!(db.current_session().is_none());
        assert!(matches!(db.continue_watching(5), Err(DbError::NoProfile)));
        assert_eq!(
            db.profile_state().unwrap().last_profile_id.as_deref(),
            Some(main.as_str())
        );
        db.unlock_profile(&locked, Some("1234")).unwrap();
        db.delete_profile(&main, "Main", None).unwrap();
    }
    let db = AppDb::open(&path).unwrap();
    assert!(
        db.current_session().is_none(),
        "a single locked profile still needs its PIN"
    );
    assert_eq!(
        db.profile_state().unwrap().last_profile_id.as_deref(),
        Some(locked.as_str())
    );
    let _ = std::fs::remove_dir_all(path.parent().unwrap());
}

#[test]
fn locked_profiles_require_the_pin_to_open_and_manage() {
    let db = AppDb::open_in_memory().unwrap();
    for bad in ["123", "12345", "12a4", "１２３４"] {
        assert!(db.create_profile(&new_profile("Kid", Some(bad))).is_err());
    }
    let kid = add(&db, "Kid", Some("1234"));
    assert!(db
        .list_profiles()
        .unwrap()
        .iter()
        .any(|p| p.id == kid && p.locked));
    let stored: String = db
        .conn
        .lock()
        .unwrap()
        .query_row("SELECT pin_hash FROM profiles WHERE id = ?1", [&kid], |r| {
            r.get(0)
        })
        .unwrap();
    assert!(stored.starts_with("$argon2id$v=19$m=19456,t=2,p=1$"));
    assert!(!stored.contains("1234"));

    assert!(matches!(
        db.unlock_profile(&kid, None),
        Err(DbError::PinRequired)
    ));
    assert!(matches!(
        db.unlock_profile(&kid, Some("0000")),
        Err(DbError::WrongPin { .. })
    ));
    assert!(matches!(
        db.update_profile(&kid, None, Some("K"), None),
        Err(DbError::PinRequired)
    ));
    assert!(matches!(
        db.delete_profile(&kid, "Kid", None),
        Err(DbError::PinRequired)
    ));
    assert!(matches!(
        db.set_profile_pin(&kid, None, None, false),
        Err(DbError::PinRequired)
    ));
    db.unlock_profile(&kid, Some("1234")).unwrap();
    db.set_profile_pin(&kid, Some("1234"), Some("9999"), false)
        .unwrap();
    assert!(db.unlock_profile(&kid, Some("1234")).is_err());
    db.unlock_profile(&kid, Some("9999")).unwrap();
    db.set_profile_pin(&kid, Some("9999"), None, false).unwrap();
    db.unlock_profile(&kid, None).unwrap();
    // Without a lock there is no code to check, so recovery must not set one.
    assert!(db
        .recover_profile(&kid, "AAAA-AAAA-AAAA", Some("0000"))
        .is_err());
    assert!(db.list_profiles().unwrap().iter().all(|p| !p.locked));
}

#[test]
fn retry_delays_persist_and_recovery_codes_work_once() {
    let path = temp_db();
    let db = AppDb::open(&path).unwrap();
    let created = db
        .create_profile(&NewProfile {
            with_recovery_code: true,
            ..new_profile("Kid", Some("1234"))
        })
        .unwrap();
    let id = created.profile.id;
    let code = created.recovery_code.expect("recovery code");
    for _ in 0..4 {
        assert!(matches!(
            db.unlock_profile(&id, Some("0000")),
            Err(DbError::WrongPin { retry_after_sec: 0 })
        ));
    }
    assert!(matches!(
        db.unlock_profile(&id, Some("0000")),
        Err(DbError::WrongPin {
            retry_after_sec: 30
        })
    ));
    drop(db);
    let db = AppDb::open(&path).unwrap();
    assert!(matches!(
        db.unlock_profile(&id, Some("1234")),
        Err(DbError::PinDelayed { .. })
    ));
    assert!(matches!(
        db.recover_profile(&id, &code, None),
        Err(DbError::PinDelayed { .. })
    ));
    db.conn
        .lock()
        .unwrap()
        .execute("UPDATE profiles SET retry_at = 0", [])
        .unwrap();
    db.recover_profile(&id, &code.to_lowercase(), Some("5555"))
        .unwrap();
    assert_eq!(main_or_active(&db), id);
    assert!(matches!(
        db.recover_profile(&id, &code, None),
        Err(DbError::WrongPin { .. })
    ));
    db.unlock_profile(&id, Some("5555")).unwrap();
    let _ = std::fs::remove_dir_all(path.parent().unwrap());
}

fn main_or_active(db: &AppDb) -> String {
    db.current_session().expect("session").profile_id
}

#[test]
fn switching_invalidates_sessions_but_keeps_late_writes_with_their_owner() {
    let db = AppDb::open_in_memory().unwrap();
    let main = main_id(&db);
    let other = add(&db, "Guest", None);
    let session = db.current_session().unwrap();
    let pinned = db.for_session(&session).unwrap();
    let playback = db.begin_playback().unwrap();

    db.unlock_profile(&other, None).unwrap();
    assert!(!db.is_session_current(&session));
    assert!(matches!(
        db.for_session(&session),
        Err(DbError::StaleSession)
    ));
    pinned.upsert_progress(&progress("late", 600_000)).unwrap();
    db.for_playback(&playback)
        .unwrap()
        .upsert_progress(&progress("cast", 600_000))
        .unwrap();
    assert!(db.history(10, 0).unwrap().is_empty());
    assert_eq!(pinned.history(10, 0).unwrap().len(), 2);
    db.end_playback(&playback);
    assert!(db.for_playback(&playback).is_err());

    db.lock_session();
    assert!(db.pin().is_err());
    assert!(db.begin_playback().is_err());
    db.unlock_profile(&main, None).unwrap();
    assert!(
        !db.is_session_current(&session),
        "returning does not revive an old session"
    );
    assert_eq!(db.history(10, 0).unwrap().len(), 2);
}

#[test]
fn only_locked_profiles_relock_after_five_minutes_in_background() {
    let db = AppDb::open_in_memory().unwrap();
    let kid = add(&db, "Kid", Some("1234"));
    let t = 1_000_000;

    db.background_at(t);
    assert!(!db.foreground_at(t + 3_600, false), "Main has no lock");
    assert!(db.current_session().is_some());

    db.unlock_profile(&kid, Some("1234")).unwrap();
    db.background_at(t);
    assert!(!db.foreground_at(t + 299, false));
    db.background_at(t);
    assert!(
        !db.foreground_at(t + 900, true),
        "playback or PiP keeps it open"
    );
    db.background_at(t);
    assert!(db.foreground_at(t + 300, false));
    assert!(db.current_session().is_none());
}

#[test]
fn personal_settings_are_per_profile_and_the_rest_is_shared() {
    let db = AppDb::open_in_memory().unwrap();
    let main = main_id(&db);
    let other = add(&db, "Guest", None);
    let mut settings = db.get_settings().unwrap();
    settings.default_audio_lang = "hi".into();
    settings.tmdb_api_key = "shared-key".into();
    db.save_settings(&settings).unwrap();

    db.unlock_profile(&other, None).unwrap();
    let theirs = db.get_settings().unwrap();
    assert_eq!(theirs.default_audio_lang, "en");
    assert_eq!(theirs.tmdb_api_key, "shared-key");

    db.lock_session();
    let mut locked = db.get_settings().unwrap();
    assert_eq!(locked.default_audio_lang, "en");
    locked.default_audio_lang = "ta".into();
    locked.download_dir = "/tmp/shared".into();
    db.save_settings(&locked).unwrap();

    db.unlock_profile(&main, None).unwrap();
    let mine = db.get_settings().unwrap();
    assert_eq!(mine.default_audio_lang, "hi");
    assert_eq!(mine.download_dir, "/tmp/shared");
}

#[test]
fn upgrade_copies_personal_settings_to_main_only() {
    let path = temp_db();
    let raw = Connection::open(&path).unwrap();
    raw.execute_batch(LEGACY).unwrap();
    let legacy = AppSettings {
        default_audio_lang: "hi".into(),
        smart_recommendations: true,
        ..Default::default()
    };
    raw.execute(
        "INSERT INTO kv VALUES ('settings', ?1)",
        [serde_json::to_string(&legacy).unwrap()],
    )
    .unwrap();
    drop(raw);

    let db = AppDb::open(&path).unwrap();
    let main = db.get_settings().unwrap();
    assert_eq!(main.default_audio_lang, "hi");
    assert!(main.smart_recommendations);
    let other = add(&db, "Guest", None);
    db.unlock_profile(&other, None).unwrap();
    let theirs = db.get_settings().unwrap();
    assert_eq!(theirs.default_audio_lang, "en");
    assert!(!theirs.smart_recommendations);
    let _ = std::fs::remove_dir_all(path.parent().unwrap());
}

#[test]
fn personal_lists_use_profile_indexes() {
    let db = AppDb::open_in_memory().unwrap();
    let conn = db.conn.lock().unwrap();
    for query in [
        "SELECT * FROM watch_progress WHERE profile_id = 'a' ORDER BY updated_at DESC LIMIT 120",
        "SELECT * FROM watch_progress WHERE profile_id = 'a' AND ott = 'nf' AND title_id = 't'",
        "SELECT * FROM watchlist WHERE profile_id = 'a' ORDER BY added_at DESC",
    ] {
        let plan: String = conn
            .query_row(&format!("EXPLAIN QUERY PLAN {query}"), [], |r| r.get(3))
            .unwrap();
        assert!(plan.contains("USING INDEX"), "{query}: {plan}");
    }
}
