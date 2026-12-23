# Mirror UI/UX audit, 23 December 2026

Covers desktop, iOS/iPadOS, Android, Android TV and the website on `feature/ui-ux-enhancements` (v0.5.2). No app code was changed.

**How to read the evidence tag**
- **Seen**: reproduced on screen. Desktop and iOS web UI ran in Chromium with sample data. Android and TV ran as fresh debug builds in emulators.
- **Code**: read and confirmed in source, not reproduced.
- **Reported**: found by a Gemini Helium auditor with file and line, not independently rechecked.

iOS native pieces (AVPlayer overlay, widgets) could not be run on this Linux machine.

## Who uses Mirror

A viewer who sideloaded a free app. They are not a developer. They open Mirror for one of three jobs:

1. **Resume** what they were watching.
2. **Find** a known title and play it in the right language.
3. **Decide** what to watch tonight.

Sources are third-party and fail often. So the moments that decide whether Mirror feels good are: a stream that fails, a list you come back to, and choosing Sub/Dub, language or quality. Those are where the worst problems are.

## Fix first

### 1. A failed stream gives a raw error for 2.6 seconds, then nothing
**Critical, desktop and iOS, Seen.** When a movie or show cannot be resolved, a toast reads `Playback failed: HTTP 403 Forbidden: ...` and disappears. There is no Retry and no next step. Anime gets a proper recovery screen; movies and shows do not.
`desktop/src/App.tsx:625`, `ios/src/App.tsx:519`

**Fix:** open the existing player error screen for every catalog, not only anime. Copy: "This source isn't responding. Try again, or check another platform." Buttons: **Try again**, **Search other platforms**, **Back**. Put the raw error behind "Show details".

### 2. Going back loses your search
**Critical, desktop and iOS, Seen.** Search "dune", open a result, press Back: the box is empty. On iOS the same happens after visiting any other tab. Watchlist filter and scroll go too (Code).
`desktop/src/App.tsx:1209-1275`, `ios/src/App.tsx:1027-1135`

**Fix:** keep Search and Watchlist mounted behind the detail page, as Explore already is. On iOS, keep every visited tab mounted and hidden.

### 3. Back skips the title you came from
**High, desktop and iOS, Code.** Open A, then B from "More like this", press Back: you land on Home, not A. Android and TV already keep a stack.
`packages/mirror-client/src/stores/catalogStore.ts:46-48`

**Fix:** replace `detailTarget` with a `detailStack`: push on open, pop on Back, clear on tab change. Add left-edge swipe back on iOS.

### 4. Desktop light theme is unreadable
**Critical for Linux users with a light system theme, Seen.** Downloads, Settings and Watchlist show an empty black bar where the title should be. "Watchlist", "Download show" and "Cast to TV" on the title page are almost invisible.
Cause: `desktop/src/index.css` lists colour classes one by one to override them and misses variants such as `bg-[#08080a]/92`. No component uses the tokens.

**Fix now:** ignore light mode and force dark until tokens land. **Fix properly:** see "Design system" below, then delete the override block.

### 5. Tapping once can delete a whole series
**High, Android, Code.** The bin icon sits beside the expand arrow and deletes every episode at once, with no confirmation or undo. Desktop "Cancel" also discards a part-finished download instantly.
`android-app/.../DownloadsScreen.kt:777`, `MainActivity.kt:1184`, `desktop/src/components/DownloadsView.tsx:586`

**Fix:** move series delete into the ⋮ menu and confirm: "Delete 12 episodes? This frees 4.2 GB." Confirm cancelling only past 10%. Use a 5-second **Undo** for removing Continue Watching and watchlist items.

### 6. On TV you cannot tell what is focused
**High, TV, Seen.** Three focus styles exist: white fill (chips, rail), white ring (cards), amber ring (primary buttons). White fill is also used for "primary button" and "selected tab". At launch both **Netflix** and **Watch** are solid white, and only one has focus. In Settings, moving onto "Off" makes it look chosen while "On" is the real value.

**Fix:** one rule everywhere. Focus = 2.5dp white ring plus slight scale. Selected = grey fill plus a check. Primary = white fill with no ring until focused.

### 7. A community pop-up blocks first use
**High, Android (Seen) and iOS (Code).** "STAY CONNECTED / Mirror community" covers Home shortly after launch, before the user has watched anything. On iOS it returns with every version.
`ios/src/App.tsx:656-677`, `android-app/.../CommunityComponents.kt`

**Fix:** remove the automatic pop-up. Keep the links in Settings. If you want a prompt, show one dismissible card on Home after the third finished playback.

### 8. The same step has about ten names
**High, all apps, Seen.** Playback verification is called "Playback OTP session", "Refresh OTP", "Verify & Resume", "Session verified", "Streaming Session", "Enter OTP to Unlock", "Unlock Playback", "Playback Access", "Sign in to stream" and "Unlock Streaming". "Sign in" is the most misleading, because there is no account.

**Fix:** one name: **Verify playback**. States: "Verified" and "Verification needed". Explain it once: "Type the 6 digits in the picture. This keeps streaming unlocked." Remove "OTP", "session", "token" and "NetMirror" from visible text.

## All platforms

| # | Severity | Problem | Fix |
|---|---|---|---|
| A1 | High, Seen | Developer language in normal screens: "Uses --hwdec=auto-safe", "Auto races all keyless sources", "Pre-resolves next episode", "tv_standard · 25–60s buffer (48 MB cap)", "X-Requested-With" | See the copy table. Move server fields into a closed **Advanced** section at the end of Settings |
| A2 | High, Seen | Raw errors reach the screen. A failed desktop title page shows only a request URL, with no Retry | One shared error mapper per codebase. Every error states what happened and offers one action |
| A3 | High, Seen on web | Cast photos sit above Episodes on series pages, so episodes start below the fold | Series order: Play, synopsis, **Episodes**, More like this, Cast. Movies may keep Cast higher |
| A4 | High, Code | Anime Sub/Dub cannot be changed on the desktop or iOS title page. It is only a label | Add a Sub/Dub switch beside the season picker. It changes this title only |
| A5 | Medium, Seen | Saved titles are "Watchlist" on desktop, iOS and TV but "Bookmarks" on Android. iOS has no page for them, only a Home row | Use **Watchlist** everywhere. Add "See all" on iOS |
| A6 | Medium, Seen | Continue Watching shows time left on desktop ("41:40 left") but position on iOS and Android ("15:00") | Use "42 min left" everywhere |
| A7 | Medium, Seen | "Watch" plays immediately on desktop and iOS, but opens the title page on Android | Same word, same action: play, or resume |
| A8 | Medium, Seen | Explore is movies only, though Mirror also has series and anime | Label it "Movies" now. Add Series and Anime later |
| A9 | Medium, Code | Desktop and iOS downloads are always "best" quality, with no choice or size. Android asks | Reuse Android's sheet: quality, language, estimated size |

## Desktop

| # | Severity | Problem | Fix |
|---|---|---|---|
| D1 | High, Seen | At the 420px minimum window, the sidebar takes half the width and arrows cover "Watch now" and "Details" | Set `minWidth` 760, `minHeight` 480, and collapse the sidebar below 900px |
| D2 | High, Code | Ctrl+, during playback closes the player and opens Settings | Ignore it in the player, or return to the video afterwards |
| D3 | High, Code | Subtitle sync changes are not saved unless you also switch track | Save `subOffsetMs` on change, debounced (`VideoPlayer.tsx:3447`) |
| D4 | High, Code | Subtitle Higher/Lower moves 1px per click over a 28–180px range | Step 8px for position, 2px for size |
| D5 | High, Code | "Skip outro" and "Up next" share one position (`right-8 bottom-28 z-30`) and can overlap | Hide Skip while Up next is visible |
| D6 | Medium, Seen | Three searches on Home: sidebar box, sidebar item, header box | Keep the sidebar item and Ctrl+K. Remove both boxes |
| D7 | Medium, Seen | The search field shows two clear buttons and two focus borders | Hide `::-webkit-search-cancel-button`. Remove the inner outline because the shell already shows focus |
| D8 | Medium, Code | Search results do not say which platform each copy is on. iOS does | Add `OttBadge` to the card caption |
| D9 | Medium, Seen | Title page has five equal actions, "Cast" also means actors, and the cast and mpv icons look alike on every episode row | Keep Resume, Watchlist, Download. Put TV and mpv under ⋯. Say "Play on TV" |
| D10 | Medium, Seen | Failed downloads appear under "Offline library" | Use iOS's "Needs attention" group |
| D11 | Medium, Seen | Page text scrolls visibly behind the floating Back button | Add a solid bar once scrolled |
| D12 | Medium, Code | Switching season or platform leaves old content clickable with no loading state | Show skeletons, or dim and block the old list |
| D13 | Medium, Reported | Up to 19 player controls are visible at once | Bottom bar: play, seek, volume, time, audio and subtitles, settings, fullscreen. Rest under ⋯ |
| D14 | Medium, Seen | Settings mixes viewer options with ffmpeg, Discord IDs and API headers | Order: Playback, Audio & subtitles, Anime, Downloads, TV, Updates, Advanced |
| D15 | Medium, Code | Two "Skip intro" settings. The Playback one does not affect anime | One control: Button, Automatic, Off. Apply it to everything |

## iOS and iPadOS

| # | Severity | Problem | Fix |
|---|---|---|---|
| I1 | High, Seen | In landscape on a phone the hero fills the screen and hides the Watch button | Hero height `min(360px, 58dvh)`; detail backdrop `min(260px, 42dvh)` |
| I2 | High, Code | No offline state. Offline users with saved files meet errors on Home | Banner: "You're offline. Your downloads still work." Button: **Open Downloads** |
| I3 | High, Code | Native subtitles sit 32pt from the bottom, where the scrubber appears. Sub/Dub and CC pills stay on screen | Lift subtitles with the controls. Fade pills after 3.5s. Check on a device |
| I4 | Medium, Code | The 44px ✕ on Continue Watching sits on the resume card and removes at once | Move it to a long-press or ⋯ menu, with Undo |
| I5 | Medium, Seen | iPad Settings is a narrow column pushed to the left | Centre it, or use two columns from 1024px |
| I6 | Medium, Seen | Hero has a Next arrow but no position dots, Previous or swipe | Add dots and swipe. Drop the arrow on phones |
| I7 | Medium, Reported | Server address fields drop to 13px on iPad, which can trigger focus zoom | Keep 16px |
| I8 | Low, Code | Launch screen is removed before its fade can run | Keep it mounted until its exit finishes |

## Android

| # | Severity | Problem | Fix |
|---|---|---|---|
| N1 | High, Code | The player button labels the **subtitle** language as audio: "Audio · ES" (`PlayerActivity.kt:2374`) | "Subtitles · ES", or "Audio & subtitles" |
| N2 | High, Code | The player has no Back handler for its side panels, so Back should leave the video instead of closing the panel | Add `BackHandler(openPanel != NONE)`. Confirm on a device |
| N3 | High, Seen | Screen readers hear the row name for every poster: "Blockbuster Indian Movies" three times | Fetch or cache titles. Until then use "Item 2 of 20", as TV does |
| N4 | High, Reported | The seek bar has no screen-reader support and controls hide after 4s regardless | Add progress semantics. Do not auto-hide with TalkBack on |
| N5 | Medium, Seen | The update notice appears three ways on Settings: card, banner and dot. The banner covers every tab and shows the APK filename | One banner on Home only. Copy: "Mirror 0.5.3 is ready." Keep the card in Settings |
| N6 | Medium, Code | If a bookmark lookup fails, it is saved as "Saved Title" (`MainActivity.kt:1097`) | Do not save. Show "Couldn't save this. Try again." |
| N7 | Medium, Seen | Two Cast buttons on the title page | Remove the one in the header |
| N8 | Medium, Code | Red confirm buttons have 2.96:1 contrast | Dark text `#0B0B0D` gives 5.92:1 |
| N9 | Medium, Seen | "Browse Home" has a refresh icon | Use the home icon, or none |
| N10 | Medium, Code | Pages and tabs switch with a hard cut | 180ms fade. Respect the system animation setting |
| N11 | Medium, Reported | Library is fixed at two columns on tablets | `GridCells.Adaptive(160.dp)` |
| N12 | Medium, Code | Search has no keyboard padding, so the last results can sit under the keyboard | Add `imePadding()` |

## Android TV

| # | Severity | Problem | Fix |
|---|---|---|---|
| T1 | High, Code | With controls open, Up always goes to the timeline, so the visible Skip Intro button cannot be reached | Route Up from the right-hand buttons to Skip while it is showing |
| T2 | High, Code | Audio language offers only Default, English, Hindi, Tamil and Telugu. No Japanese, though Mirror has anime | Share Android's 11-language list |
| T3 | High, Code | If one platform fails but another returns results, TV search does not say so | "Couldn't check Hotstar. Retry" above the results |
| T4 | High, Code | "Intro & Outro Skip" shows only the intro value and overwrites both | Two rows, or merge the setting on every platform |
| T5 | Medium, Code | The hero keeps changing while you browse Continue Watching | Rotate only until the first key press |
| T6 | Medium, Seen | "Phone Remote" in the menu opens "Connect Device", which refers to "TV Remote" | Use "Phone remote" for all three |
| T7 | Medium, Seen | Permanent amber dots on two menu icons, even when nothing is wrong | Show a dot only when playback is blocked |
| T8 | Medium, Seen | The opening menu lets page text show through beside the labels | Make the panel fully opaque |
| T9 | Medium, Seen | Search hint: "Press ▼ for QWERTY keyboard, or OK to type…" | "Press Down for the keyboard" |
| T10 | Medium, Code | Focused cards gain 2.5dp padding, so artwork shrinks as you move | Draw the ring outside the layout |
| T11 | Medium, Reported | 12.5sp is the second most used size, too small from a sofa | Minimum 14sp |
| T12 | Low, Seen | Empty Watchlist has no button | Add "Browse Home" |

## Website

| # | Severity | Problem | Fix |
|---|---|---|---|
| W1 | High, Seen | Downloads have no install help, although macOS warns on first open and iPhone needs a signing app. The README explains both | Add "How to install" under each platform, 2–3 steps |
| W2 | High, Seen | Visitors must know EXE from MSI, or DEB from RPM | Detect the device and show one main button. Put the rest under "Other downloads" |
| W3 | Medium, Seen | Generic AI look: gold serif italic word in every heading, version pill, amber glow, "Open by design." | Drop the italics, pill and glow. Let the app screenshot lead |
| W4 | Medium, Code | Website uses Arial and `#f3bb57`; the app uses Geist and `#e5a93b` | Use the app's font and amber |
| W5 | Medium, Seen | Anime providers are listed by name as a benefit | "Watch in Sub or Dub. If one source fails, Mirror tries another." |
| W6 | Low, Code | No link preview tags, and fallback links still point to v0.5.1 | Add Open Graph tags. Update fallbacks during release |

## Design system

The base look is good: near-black, one amber accent, real artwork. The drift comes from values typed by hand.

| | In use today | Use instead |
|---|---|---|
| Web text sizes | About 21 on desktop, including 11, 11.5, 12, 12.5, 13 and 13.5px | 11, 12, 13, 14, 17, 22, 38px |
| Phone text sizes | 8 theme styles plus one-offs from 9 to 30sp | 11, 12, 14, 15, 19, 24sp |
| TV text sizes | 12.5 to 38sp | 14, 16, 18, 24, 32sp |
| Colours (desktop components) | 54 hex values used 1,091 times, 0 token uses | The tokens in `tokens.css` |
| Amber | `#e5a93b`, `#e5a93c`, `#f3ca74`, `#eab54f`; site `#f3bb57` | `#e5a93b` |
| White text | `#f4f4f6` and `#f3f2ee` | Pick one: `#f4f4f6` |
| Phone corner radii | 16 values | 6, 10, 14dp, full |
| Switches | White on desktop, amber on iOS | White. Keep amber for progress and "needs attention" |

**Pick one meaning per colour.** White = main action. Grey = selected. Amber = progress or needs attention. Red = destructive.

**AI-looking patterns to remove**
- Small spaced capitals above headings: "STAY CONNECTED", "PLAYBACK & MEDIA", "PAIRING PIN", "BROWSE BY GENRE". Use sentence case.
- Badge clusters. The title page shows platform, IMDb, age and HD as boxes. Use plain text with dots, as Android does.
- Monospace for ordinary text such as "1 ready · 1.30 GB" and "Resume 15:00". Use Geist with tabular numbers.
- Icons in tinted boxes on every settings row, and cards inside cards.

**Motion**
- Menus, drawers and dialogs animate in but vanish on close. Add a 120–140ms exit.
- Progress bars and pull-to-refresh animate width or height. Animate transform instead.

## Copy to replace

| Now | Use |
|---|---|
| Playback failed: HTTP 403 Forbidden… | This source isn't responding. Try again. |
| Playback OTP session / Refresh OTP | Playback verification / Verify again |
| Enter OTP to Unlock | Verify playback |
| Stream token updated | Playback verified |
| Pre-resolves next episode with a 10s countdown | Plays the next episode after 10 seconds |
| Uses --hwdec=auto-safe when playing in mpv | Smoother video in mpv, using your graphics card |
| Auto races all keyless sources and falls back on errors | Picks the fastest source that works |
| Also forwarded when casting to Mirror TV | Also used on your TV |
| Download show (2S) | Download all episodes |
| Remuxing MP4… | Finishing download… |
| Upstream API Endpoint / Server & Endpoint | Custom server |
| Mirror TV LAN cast | Your TV |

## Suggested order

1. **Trust:** 1, 2, 3, 5, 7, N1, N2, N6, D2 to D5, T1. Mostly small, separate changes.
2. **Words:** 8, A1, A2 and the copy table. No layout risk.
3. **Tokens:** web first, then delete the light-theme overrides (4). Then Android and TV focus (6).
4. **Structure:** A3, A4, A9, D6, D9, D14, offline on iOS, website install help.

## Keep

- Search that shows fast platforms first and names the ones that failed (desktop).
- Explore remembering your row, scroll position and focus.
- Keyboard seeking that shows only a thin progress bar.
- TV pairing with QR code and PIN, and confirm dialogs that default to Cancel.
- Android's episode range picker and download quality sheet.
- iOS Downloads layout, with "Needs attention" kept separate.

## Checked and dropped or changed

- "The TV pairing screen overflows": it fits at the default size. With "Rename TV" open is untested.
- "No loading state when pressing Watch now": false. The button shows a spinner.
- "Home on TV has no starting focus": normal launch does. The failed-load case is untested.
- Several auditor "Critical" ratings were lowered, because a workaround exists or only some users are affected.

Not tested: playing a real stream, casting to a real TV, large system fonts, TalkBack or VoiceOver by ear, and iOS on a device.
