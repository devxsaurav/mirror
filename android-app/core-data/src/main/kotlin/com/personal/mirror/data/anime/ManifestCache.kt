package com.personal.mirror.data.anime

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/**
 * Master playlists read moments ago, so that ranking a stream and then building its download offer
 * fetch it once. Reuse requires the same URL and the same request headers.
 */
internal class ManifestCache(private val now: () -> Long = System::currentTimeMillis) {
    private data class Key(val url: String, val headers: Map<String, String>)

    private val lock = Any()
    private val entries = LinkedHashMap<Key, Pair<Long, String>>()
    private var generation = 0

    fun clear() {
        synchronized(lock) {
            generation++
            entries.clear()
        }
    }

    fun peek(url: String, headers: Map<String, String>): String? = synchronized(lock) {
        entries[Key(url, headers.mapKeys { it.key.lowercase(Locale.US) })]?.takeIf { it.first > now() }?.second
    }

    /** Throws like [AnimeHttpClient.getText]. Only master playlists are kept. */
    suspend fun get(http: AnimeHttpClient, url: String, headers: Map<String, String>): String {
        val key = Key(url, headers.mapKeys { it.key.lowercase(Locale.US) })
        val startedIn = synchronized(lock) {
            entries[key]?.let { (until, text) ->
                if (until > now()) return text
                entries.remove(key)
            }
            generation
        }
        val response = http.getResponse(url, headers, retryTransient = false)
        val text = response.body
        if (response.reuseMs <= 0L) return text
        if (text.length <= MAX_CHARS && text.trimStart().startsWith("#EXTM3U") && "#EXT-X-STREAM-INF:" in text) {
            synchronized(lock) {
                val until = AnimeRace.freshUntil(url, now(), minOf(TTL_MS, response.reuseMs))
                if (startedIn == generation && until != null) {
                    entries.remove(key)
                    if (entries.size >= MAX_ENTRIES) entries.remove(entries.keys.first())
                    entries[key] = until to text
                }
            }
        }
        return text
    }

    /** [get] for probes: null when the playlist can't be read in time. */
    suspend fun probe(http: AnimeHttpClient, url: String, headers: Map<String, String>, timeoutMs: Long): String? =
        withTimeoutOrNull(timeoutMs) {
            try {
                get(http, url, headers)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }

    companion object {
        const val TTL_MS = 30_000L
        const val MAX_ENTRIES = 16
        private const val MAX_CHARS = 64 * 1024
    }
}
