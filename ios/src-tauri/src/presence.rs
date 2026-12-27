//! Decides when a locked profile has been away long enough to relock.
//!
//! Driven by native app and player events: the WebView is suspended in the background and hidden
//! behind the full-screen player, so it can't tell either reliably.

use std::sync::{Mutex, MutexGuard};

use mirror_core::db::AppDb;
use tauri_plugin_mirror_player::PlayerEvent;

/// The core's background timer.
pub trait RelockTimer {
    fn backgrounded(&self);
    /// Stops the timer and returns true when it relocked the viewer.
    fn foregrounded(&self, playback_active: bool) -> bool;
}

impl RelockTimer for AppDb {
    fn backgrounded(&self) {
        self.app_backgrounded();
    }

    fn foregrounded(&self, playback_active: bool) -> bool {
        self.app_foregrounded(playback_active)
    }
}

#[derive(Clone, Default)]
pub struct Playback {
    id: Option<String>,
    /// Playing or in Picture in Picture.
    active: bool,
}

#[derive(Default)]
struct Presence {
    playback: Playback,
    away: bool,
}

#[derive(Default)]
pub struct PlaybackPresence(Mutex<Presence>);

impl PlaybackPresence {
    fn lock(&self) -> MutexGuard<'_, Presence> {
        self.0
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    /// Starts following a new playback. Returns the previous one in case the launch fails.
    pub fn begin(&self, playback_id: &str) -> Playback {
        let next = Playback {
            id: Some(playback_id.to_string()),
            active: false,
        };
        std::mem::replace(&mut self.lock().playback, next)
    }

    pub fn restore(&self, previous: Playback) {
        self.lock().playback = previous;
    }

    pub fn clear(&self) {
        self.lock().playback = Playback::default();
    }

    /// False for events of a replaced or closed session.
    pub fn is_current(&self, event: &PlayerEvent) -> bool {
        event
            .playback_id()
            .is_none_or(|id| self.lock().playback.id.as_deref() == Some(id))
    }

    pub fn observe(&self, timer: &impl RelockTimer, event: &PlayerEvent) {
        let active = match event {
            PlayerEvent::Progress { event, .. } => event.playing || event.picture_in_picture,
            PlayerEvent::Ended { .. } | PlayerEvent::Closed { .. } => false,
            PlayerEvent::Error { .. } | PlayerEvent::AudioSwitch { .. } => return,
        };
        let mut presence = self.lock();
        let id = event.playback_id();
        if id.is_none() || presence.playback.id.as_deref() != id {
            return;
        }
        // Time away counts from when playback stopped, not from when the app was left.
        if presence.away && presence.playback.active && !active {
            timer.foregrounded(true);
            timer.backgrounded();
        }
        presence.playback.active = active;
    }

    pub fn background(&self, timer: &impl RelockTimer) {
        let mut presence = self.lock();
        presence.away = true;
        timer.backgrounded();
    }

    pub fn foreground(&self, timer: &impl RelockTimer) -> bool {
        let mut presence = self.lock();
        presence.away = false;
        timer.foregrounded(presence.playback.active)
    }
}

#[cfg(test)]
mod tests {
    use std::cell::RefCell;

    use tauri_plugin_mirror_player::{
        PlaybackProgressContext, PlayerClosedEvent, PlayerProgressEvent,
    };

    use super::*;

    #[derive(Default)]
    struct Calls(RefCell<Vec<String>>);

    impl Calls {
        fn take(&self) -> Vec<String> {
            self.0.take()
        }
    }

    impl RelockTimer for Calls {
        fn backgrounded(&self) {
            self.0.borrow_mut().push("start".into());
        }

        fn foregrounded(&self, playback_active: bool) -> bool {
            self.0.borrow_mut().push(format!("stop:{playback_active}"));
            false
        }
    }

    fn context(id: &str) -> Option<PlaybackProgressContext> {
        Some(PlaybackProgressContext {
            playback_id: id.into(),
            ..Default::default()
        })
    }

    fn progress(id: &str, playing: bool, picture_in_picture: bool) -> PlayerEvent {
        PlayerEvent::Progress {
            context: context(id),
            event: PlayerProgressEvent {
                position_ms: 1,
                duration_ms: 2,
                playing,
                picture_in_picture,
                reason: String::new(),
            },
        }
    }

    fn closed(id: &str) -> PlayerEvent {
        PlayerEvent::Closed {
            context: context(id),
            event: PlayerClosedEvent {
                position_ms: 1,
                duration_ms: 2,
            },
        }
    }

    #[test]
    fn paused_playback_counts_as_away() {
        let (presence, timer) = (PlaybackPresence::default(), Calls::default());
        presence.begin("a");
        presence.observe(&timer, &progress("a", false, false));
        presence.background(&timer);
        presence.foreground(&timer);
        assert_eq!(timer.take(), ["start", "stop:false"]);
    }

    #[test]
    fn playback_and_picture_in_picture_keep_the_viewer_present() {
        for (playing, pip) in [(true, false), (false, true)] {
            let (presence, timer) = (PlaybackPresence::default(), Calls::default());
            presence.begin("a");
            presence.observe(&timer, &progress("a", playing, pip));
            presence.background(&timer);
            presence.foreground(&timer);
            assert_eq!(timer.take(), ["start", "stop:true"]);
        }
    }

    #[test]
    fn the_timer_restarts_when_playback_stops_in_the_background() {
        let (presence, timer) = (PlaybackPresence::default(), Calls::default());
        presence.begin("a");
        presence.observe(&timer, &progress("a", true, false));
        presence.background(&timer);
        presence.observe(&timer, &closed("a"));
        presence.observe(&timer, &closed("a"));
        assert_eq!(timer.take(), ["start", "stop:true", "start"]);
    }

    #[test]
    fn stale_sessions_cannot_change_the_current_one() {
        let (presence, timer) = (PlaybackPresence::default(), Calls::default());
        presence.begin("old");
        presence.begin("new");
        presence.observe(&timer, &progress("old", true, false));
        assert!(!presence.is_current(&closed("old")));
        assert!(presence.is_current(&closed("new")));
        presence.background(&timer);
        presence.foreground(&timer);
        assert_eq!(timer.take(), ["start", "stop:false"]);

        presence.clear();
        presence.observe(&timer, &progress("new", true, false));
        presence.foreground(&timer);
        assert_eq!(timer.take(), ["stop:false"]);
    }

    #[test]
    fn a_failed_launch_restores_the_previous_playback() {
        let (presence, timer) = (PlaybackPresence::default(), Calls::default());
        presence.begin("a");
        presence.observe(&timer, &progress("a", true, false));
        let previous = presence.begin("b");
        presence.restore(previous);
        presence.foreground(&timer);
        assert_eq!(timer.take(), ["stop:true"]);
    }
}
