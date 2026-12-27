# Mirror profiles

Proposed design for desktop, iOS, Android mobile and Android TV. Profiles live on each device and work offline. Pairing a TV does not create a shared account.

## First run and switching

- Upgrade existing installations into one unlocked profile called Main. Preserve its library and open Home as usual. Offer “Make it yours” in the profile menu. New profiles start empty.
- When there are multiple profiles, show “Who’s watching?” on cold launch. Focus the last viewer without selecting them. A single locked profile opens the PIN screen. Keep Switch profile accessible from the home avatar and Settings. Back from a locked prompt returns to the picker.
- Use the same avatar grid on desktop and TV, with clear keyboard and D-pad focus, a visible name and a lock icon with an accessible label. On phones use a full-screen launch picker and a sheet for switching. Keep Manage profiles separate from selection.
- Add profile opens a live avatar preview, name field, avatar chooser and optional lock. Suggest unused editable names such as Me, Family, Guest, Movie Night and Weekend. Guest is persistent. Trim whitespace, support Unicode and reject empty or duplicate names. Offer quick suggestions on TV to avoid typing.
- Start with 12 original bundled illustrations in three sets (animals, space and cinema). Use distinct silhouettes such as a fox, owl, planet and popcorn tub. Store stable asset IDs and fall back to initials. Pick an unused avatar by default. Bundled avatars work offline without photo permissions.
- In Create profile and Edit profile, offer “Use image URL” beside the presets. Let viewers paste a public HTTPS image link, select Preview and confirm the square crop. If loading fails, keep the current avatar and offer Retry or Choose a preset.
- Fetch only on explicit preview, without app credentials. Validate each redirect, reject private network destinations and limit download size, decoded dimensions and request time. Accept static JPEG, PNG and WebP. Save a resized thumbnail in app-private storage and discard the URL. Use the local image offline and on every launch. Remove it when replaced or when the profile is deleted.
- Require the current PIN to manage a locked profile. Confirm deletion by name, explain what will disappear and prevent deleting the last profile. Deleting a profile leaves shared downloads intact.

## Library semantics

| Viewer action | Expected result |
| --- | --- |
| Play the same episode as another viewer | Resume at my position with my watched markers and next episode |
| Finish a movie | Leave Continue Watching and remain in History |
| Hide from Continue Watching | Preserve progress and History. Show again after new playback |
| Remove from History | Explain that this also resets resume and watched markers for that title. Preserve bookmarks |
| Clear history or import a list | Affect only the selected profile and name it in the confirmation |

Use a recent-title History view with last watched time and expandable episode progress where available. Avoid implying that legacy records contain a log of every replay. The Rust remove_continue_watching method currently deletes title progress. Replace that behavior with a profile-specific hidden flag or dismissal record. Do not let background refresh clear it.

## Storage and migration

- Desktop and iOS share [AppDb](../crates/mirror-core/src/db/mod.rs). Android mobile and TV share [MirrorDatabase](../android-app/core-data/src/main/kotlin/com/personal/mirror/data/local/MirrorDatabase.kt) and [LocalRepository](../android-app/core-data/src/main/kotlin/com/personal/mirror/data/local/LocalRepository.kt).
- Add a profiles table with stable random ID, display name, avatar ID, creation time and optional lock metadata. Expose only ID, name, avatar and lock status to the picker. Store last selection separately from unlock state.
- Rebuild personal tables in a transaction. Create Main once, copy existing rows with its ID, validate counts, replace tables and recreate indexes. Update conflict targets, joins, grouping, updates and deletes. Fail closed if profile context is missing. Test Android v3 and the earlier v4 beta schema before choosing a version above both. Preserve mobile-only tables.
- Prefix Rust watch_progress and Android episode_progress keys with profile ID, retaining provider and content or episode ID. Do the same for Rust watchlist and Android bookmarks and watch_history with provider and title ID. Index recent lists by profile and descending timestamp. Add title lookups by profile, provider and title ID.
- Isolate search recents, recommendation inputs, ratings, dismissals, personalized caches and language/track choices. Keep provider credentials, TV pairing, catalog metadata and artwork shared. All profiles on a device see and manage one download library and queue. Keep existing downloads unchanged, with no per-profile references. Playback progress remains personal.

## Privacy and asynchronous work

Use native PIN verification with a salted adaptive hash through a maintained library, persistent retry delays and masked numeric input. Offer a four-digit PIN with confirmation. Measure verification on low-memory TV hardware off the UI thread. Keep unlock state in memory. Relock on switch, cold start and after five minutes in the background, excluding active playback and picture-in-picture. A PIN deters casual access. It cannot encrypt public files or protect against device administrators. Offer an optional offline recovery code at setup, stored as a verifier. No silent PIN reset via Settings.

See [OWASP password storage guidance](https://cheatsheetseries.owasp.org/cheatsheets/Password_Storage_Cheat_Sheet.html) and [login throttling](https://cheatsheetseries.owasp.org/cheatsheets/Authentication_Cheat_Sheet.html#login-throttling).

1. Bind library operations to a verified native profile session. Capture the owner when starting playback or imports. Never resolve a late save against the currently visible viewer.
2. On switch, cover personal UI immediately, flush outgoing playback, invalidate the session, cancel reads and clear navigation, detail state and personal caches. Reject stale responses using a session generation. Unlock the destination before loading any personal rows. Guard deep links and widget actions too.
3. Bind cast progress to an opaque playback session ID in [Rust](../crates/mirror-core/src/cast/manager.rs) and [Android](../android-app/core-cast/src/main/kotlin/com/personal/mirror/cast/CastModels.kt). Keep the sender’s profile mapping local. Require explicit TV viewer selection for local history or use temporary playback with no TV history. Never match by display name or send a profile PIN. For legacy peers, disable ambiguous progress imports and explain the limitation.
4. Redact Android widgets for locked profiles, clear stale artwork and refresh on switch. Check notifications, recent-app snapshots and TV launcher surfaces for the same leaks.

## Backend checks before rollout

- Apply the profile filter in SQL before sorting and limiting results. Rust currently reads the latest 120 progress rows for Continue Watching. Test that 121 newer plays by another viewer cannot push a title out of my list.
- Give the Rust table rebuild a migration version recorded in the same transaction. Run legacy column upgrades first. Target Android schema v5 to avoid collision with beta v4. Migrate personal settings outside SQLite with a retry-safe copy to Main, including Android anime preferences.
- Keep the owner attached through Rust Up Next resolution, desktop MPV, iOS AVPlayer and Android’s queued writes. On Android, publish empty library flows before loading the new viewer. In the [Rust recommender](../crates/mirror-core/src/recommend/mod.rs), prevent an outgoing request from repopulating the shelves cache after a switch.
- Handle bulk TV history separately from live casting. The [existing client](../crates/mirror-core/src/cast/client.rs) calls `/v1/history` without viewer context. Disable bulk imports until both devices explicitly link unlocked profiles. A paired controller must never receive a locked viewer’s history through the legacy endpoint.

## Client behavior to test

| Scenario | Expected behavior |
| --- | --- |
| A viewer changes profiles during an OTP prompt | Keep the device login but discard the previous viewer’s pending playback. Check incoming TV casts against the lock before launching the player. |
| A viewer switches during the Android Undo countdown | Resolve the removal against the original profile only. Clear the snackbar and pending removal state before displaying the new library. |
| A desktop progress event arrives after switching | Check the session before refreshing the library and again before rendering results. Include the profile in Up Next job keys so two viewers watching the same episode cannot suppress each other’s updates. |
| Two viewers share a downloaded movie | Manual deletion or enabled auto-delete removes the file for everyone. The delete prompt says “Delete this download for all profiles on this device?” |
| A viewer locks or leaves a profile | Clear Discord activity on desktop and TV. Default sharing to off for new profiles and offer a per-profile opt-in. Replace locked widgets with “Open Mirror” and require selection before following a saved link. |
| A paired phone reconnects while the TV picker is open | Return no personal history. The existing TV handler exposes up to 30 recent titles even without a new cast. Test reconnect and periodic refresh independently. |

## Delivery and validation

1. Land migrations and scoped repository tests on both stacks. Exercise upgrades twice, interrupted migrations, identical titles across profiles, clear/delete isolation and untouched credentials.
2. Wire native sessions, playback and cast ownership before exposing profile creation. Test delayed writes, autoplay, switch during playback, offline resume, imports and legacy TVs.
3. Ship picker, editor, PIN and History together. Test keyboard, remote, screen reader, large text, reboot, retry delays, recovery and locked deep links.
4. Benchmark cold launch, switch-to-first-personal-row time and peak memory against the current build on a low-RAM TV and a phone. Query profile metadata only at launch, reuse catalog caches, page History and check query plans with large libraries. Verify no previous viewer artwork or titles appear even for one frame.

## Repeatable Android device checks

Run `scripts/test-profile-devices.sh PHONE_SERIAL TV_SERIAL` from the repository root with two distinct devices available to ADB. The script installs isolated library test APKs. It does not modify the Mirror apps or their databases.

- On each device, the test creates a PIN-protected viewer, rejects a wrong PIN, unlocks, delivers a late playback save, switches back to Main and reopens SQLite. It reports elapsed time in milliseconds for repository startup, PIN unlock and switching to the saved row. The PSS reading is a single memory sample after unlock.
- The phone and TV then run the production cast client and server over temporary ADB port mappings. A simulated player echoes the playback ID. The test checks pairing, playback, progress ownership, empty bulk history and stop.
- Measure full launch and peak memory separately on low-memory hardware. Use the actual TV app on Wi-Fi to check discovery, video decoding, OTP and reconnection.
