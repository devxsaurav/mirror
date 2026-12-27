package com.personal.mirror.player

import java.security.MessageDigest
import java.util.Locale

/** Bind playback, preload and offline reads to the same episode and exact request context. */
class AnimeMediaKey(episode: String, referer: String, userAgent: String, headers: Map<String, String>) {
    private val context = buildString {
        fun field(value: String) { append(value.length).append(':').append(value) }
        field(episode)
        field(referer)
        field(userAgent)
        for ((name, value) in headers.entries.sortedBy { it.key.lowercase(Locale.ROOT) }) {
            field(name.lowercase(Locale.ROOT))
            field(value)
        }
    }

    /** Never persist credentials or signed URLs as cache keys. */
    fun key(url: String): String {
        val hash = MessageDigest.getInstance("SHA-256")
        hash.update(context.toByteArray())
        return "anime:" + hash.digest(url.toByteArray()).toHexString()
    }
}
