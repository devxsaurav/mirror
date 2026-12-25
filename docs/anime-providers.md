# Direct anime providers

Android, TV and desktop call public provider APIs from the device. They require no user account, API key or server setup. Public services receive the device IP, AniList ID, requested episode and audio edition. Availability and quality vary by title and network.

- Miruro at `https://api.hiyori.tv` supplies episode mappings and watch URLs. Mirror caches mappings for five minutes and checks the AniList ID, episode, audio and provider path before requesting streams.
- AnimePahe and AllManga use the watch routes published by `https://anivexa-api-nine.vercel.app`. Each is a separate candidate for recovery.
- The built-in site adapters remain available if a public service fails. Only direct HLS or MP4 results qualify for native playback.

## Playback behavior

Automatic resolution starts four providers and adds four more every 250 ms. Recent latency and failures affect the next race. A 1080p or higher result can win immediately. Lower or unknown quality gets up to 450 ms for another provider to improve on it. The original adaptive master stays intact. Quality menus reflect the tracks actually offered by the winning stream. A single-resolution source cannot supply missing renditions.

The in-memory episode cache holds up to 32 entries for two minutes or until 15 seconds before a recognized signed expiry, whichever comes first. Recovery bypasses the cache. Online players can resolve the next episode during the final minute. No episode video is downloaded by the resolver.

## Sources with one file per quality

AnimeGG serves separate MP4 files, which can't adapt like HLS. The app picks a starting file from the recent streaming speed, or 720p when nothing has been measured. If playback buffers for 8 seconds within a minute it continues from the same position at a lower quality, dropping two levels when the connection is far too slow. It doesn't climb back mid-episode, because every switch costs a pause on slow hosts. A manual choice turns this off. iOS steps down one level after 10 seconds of continuous buffering.

## Download behavior

Downloads keep comparing sources for up to eight seconds after the first usable one. The closest match to the requested quality wins, then working subtitles for the Sub edition, then the number of audio languages. Listed subtitles are test-fetched because some servers refuse them. Sources that ship several languages in one file save all of them unless the viewer narrows the choice.
