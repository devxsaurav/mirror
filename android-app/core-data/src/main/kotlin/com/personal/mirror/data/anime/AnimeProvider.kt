package com.personal.mirror.data.anime

import com.personal.mirror.data.api.StreamInfo

/**
 * Resolves a canonical AniList [AnimeMedia], 1-based [episode], and requested [audio] (`sub` or `dub`)
 * into a direct playable HLS or MP4 [StreamInfo]. Implementations must reject ambiguous title
 * matches and HTML/embed-only responses.
 */
interface AnimeProvider {
    val name: String
    suspend fun resolve(media: AnimeMedia, episode: Int, audio: String): StreamInfo
}
