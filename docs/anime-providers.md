# Direct anime providers

Android, TV and desktop call public provider APIs from the device. They require no user account, API key or server setup. Public services receive the device IP, AniList ID, requested episode and audio edition. Availability and quality vary by title and network.

- Miruro at `https://api.hiyori.tv` supplies episode mappings and watch URLs. Mirror caches mappings for five minutes and checks the AniList ID, episode, audio and provider path before requesting streams.
- AnimePahe and AllManga use the watch routes published by `https://anivexa-api-nine.vercel.app`. Each is a separate candidate for recovery.
- The built-in site adapters remain available if a public service fails. Only direct HLS or MP4 results qualify for native playback.

## Playback behavior

Automatic resolution starts four providers and adds four more every 250 ms. Recent latency and failures affect the next race. A 1080p or higher result can win immediately. Lower or unknown quality gets up to 450 ms for another provider to improve on it. The original adaptive master stays intact. Quality menus reflect the tracks actually offered by the winning stream. A single-resolution source cannot supply missing renditions.

The in-memory episode cache holds up to 32 entries for two minutes or until 15 seconds before a recognized signed expiry, whichever comes first. Recovery bypasses the cache. Online players can resolve the next episode during the final minute. No episode video is downloaded by the resolver.
