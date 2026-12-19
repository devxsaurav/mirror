package com.personal.mirror.data.anime

import com.personal.mirror.data.api.NetMirrorException

data class AnimeTitle(
    val english: String = "",
    val romaji: String = "",
    val nativeTitle: String = "",
)

data class AnimeStartDate(
    val year: Int = 0,
    val month: Int = 0,
    val day: Int = 0,
)

data class AnimeRelationEdge(
    val relationType: String,
    val nodeId: Int,
    val nodeType: String,
    val nodeFormat: String,
)

data class AnimeMedia(
    val id: Int,
    val idMal: Int = 0,
    val title: AnimeTitle = AnimeTitle(),
    val synonyms: List<String> = emptyList(),
    val description: String = "",
    val coverImageLarge: String = "",
    val coverImageExtraLarge: String = "",
    val coverImageMedium: String = "",
    val bannerImage: String = "",
    val format: String = "",
    val status: String = "",
    val episodes: Int = 0,
    val duration: Int = 0,
    val averageScore: Int = 0,
    val genres: List<String> = emptyList(),
    val startDate: AnimeStartDate = AnimeStartDate(),
    val relations: List<AnimeRelationEdge> = emptyList(),
    val nextAiringEpisode: Int? = null,
) {
    fun displayName(): String = title.english.ifBlank { title.romaji }.ifBlank { title.nativeTitle }

    fun allTitles(): List<String> = buildList {
        if (title.romaji.isNotBlank()) add(title.romaji)
        if (title.english.isNotBlank()) add(title.english)
        if (title.nativeTitle.isNotBlank()) add(title.nativeTitle)
        for (syn in synonyms) {
            if (syn.isNotBlank()) add(syn)
        }
    }

    fun validBannerImage(): String = AnimeParsing.firstValidHttpUrl(bannerImage)

    fun posterImage(): String = AnimeParsing.firstValidHttpUrl(
        coverImageExtraLarge,
        coverImageLarge,
        coverImageMedium,
    )

    fun heroImage(): String = AnimeParsing.firstValidHttpUrl(
        bannerImage,
        coverImageExtraLarge,
        coverImageLarge,
        coverImageMedium,
    )

    /**
     * Returns the count of released episodes using AniList release metadata.
     * Unreleased titles return 0; airing titles return `nextAiringEpisode - 1`.
     */
    fun airedEpisodes(): Int {
        if (status == "NOT_YET_RELEASED") return 0
        val next = nextAiringEpisode
        if (next != null) return (next - 1).coerceAtLeast(0)
        return episodes.coerceAtLeast(0)
    }

    fun isSerialFormat(): Boolean = format == "TV" || format == "TV_SHORT" || format == "ONA"
}

/**
 * Canonical anime identifiers anchored strictly to AniList IDs so provider outages
 * or fallback swaps never mutate watch history, resume state, or bookmarks:
 * - Title ID:   `<anilistId>`
 * - Season ID:  `<anilistId>:<sub|dub>`
 * - Episode ID: `<anilistId>:<sub|dub>:<episodeNum>`
 */
data class AnimeCanonicalId(
    val anilistId: Int,
    val audio: String = AUDIO_SUB,
    val episode: Int = 1,
) {
    fun toTitleId(): String = anilistId.toString()
    fun toSeasonId(): String = "$anilistId:$audio"
    fun toEpisodeId(): String = "$anilistId:$audio:$episode"
    fun withAudio(nextAudio: String): AnimeCanonicalId = copy(audio = normalizeAudio(nextAudio))

    companion object {
        const val AUDIO_SUB = "sub"
        const val AUDIO_DUB = "dub"

        fun normalizeAudio(raw: String?): String =
            if (raw.equals(AUDIO_DUB, ignoreCase = true)) AUDIO_DUB else AUDIO_SUB

        fun isValidAudio(raw: String): Boolean = raw == AUDIO_SUB || raw == AUDIO_DUB

        fun parseTitleId(raw: String): AnimeCanonicalId = parse(raw, expectedParts = 1)

        fun parseSeasonId(raw: String): AnimeCanonicalId = parse(raw, expectedParts = 2)

        fun parseEpisodeId(raw: String): AnimeCanonicalId = parse(raw, expectedParts = 3)

        fun parse(raw: String, expectedParts: Int): AnimeCanonicalId {
            val parts = raw.trim().split(":")
            if (parts.size != expectedParts) {
                throw NetMirrorException.InvalidArgument("Invalid anime ID")
            }
            val id = parts[0].toIntOrNull()
            if (id == null || id < 1) {
                throw NetMirrorException.InvalidArgument("Invalid AniList ID")
            }
            var audio = AUDIO_SUB
            var episode = 1
            if (expectedParts > 1) {
                audio = parts[1]
                if (!isValidAudio(audio)) {
                    throw NetMirrorException.InvalidArgument("Invalid anime audio edition")
                }
            }
            if (expectedParts > 2) {
                val ep = parts[2].toIntOrNull()
                if (ep == null || ep < 1) {
                    throw NetMirrorException.InvalidArgument("Invalid anime episode number")
                }
                episode = ep
            }
            return AnimeCanonicalId(anilistId = id, audio = audio, episode = episode)
        }

        fun formatSeasonId(anilistId: Int, audio: String): String =
            "$anilistId:${normalizeAudio(audio)}"

        fun formatEpisodeId(anilistId: Int, audio: String, episode: Int): String =
            "$anilistId:${normalizeAudio(audio)}:$episode"

        fun audioFromSeasonOrEpisodeId(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.trim().split(":")
            if (parts.size < 2) return null
            val code = parts[1].lowercase()
            return if (isValidAudio(code)) code else null
        }

        fun toggleAudioOnEpisodeId(episodeId: String, targetAudio: String): String? {
            val parsed = runCatching { parseEpisodeId(episodeId) }.getOrNull() ?: return null
            return parsed.withAudio(targetAudio).toEpisodeId()
        }

        fun toggleAudioOnSeasonId(seasonId: String, targetAudio: String): String? {
            val parsed = runCatching { parseSeasonId(seasonId) }.getOrNull() ?: return null
            return parsed.withAudio(targetAudio).toSeasonId()
        }

        fun audioOf(raw: String?): String? = audioFromSeasonOrEpisodeId(raw)

        fun withAudio(raw: String, targetAudio: String): String {
            val clean = raw.trim()
            if (clean.isEmpty()) return clean
            val parts = clean.split(":")
            return when (parts.size) {
                2 -> toggleAudioOnSeasonId(clean, targetAudio) ?: clean
                3 -> toggleAudioOnEpisodeId(clean, targetAudio) ?: clean
                else -> clean
            }
        }
    }
}

data class AnimeConfig(
    val aniListUrl: String = DEFAULT_ANILIST_URL,
    val kitsuSearchUrl: String = DEFAULT_KITSU_SEARCH_URL,
    val aniZipEpisodesUrl: String = DEFAULT_ANIZIP_EPISODES_URL,
    val aniSkipUrl: String = DEFAULT_ANISKIP_URL,
    val animeGgUrl: String = DEFAULT_ANIMEGG_URL,
    val aniNekoUrl: String = DEFAULT_ANINEKO_URL,
    val aniKotoUrl: String = DEFAULT_ANIKOTO_URL,
    val aniZoneUrl: String = DEFAULT_ANIZONE_URL,
    val aniBdUrl: String = DEFAULT_ANIBD_URL,
    val senshiUrl: String = DEFAULT_SENSHI_URL,
    val senshiSourcesUrl: String = DEFAULT_SENSHI_SOURCES_URL,
    val kaaUrl: String = DEFAULT_KAA_URL,
    val animeDunyaUrl: String = DEFAULT_ANIMEDUNYA_URL,
    val aniDbAppUrl: String = DEFAULT_ANIDBAPP_URL,
    val animeNoSubUrl: String = DEFAULT_ANIMENOSUB_URL,
    val animeOnsenUrl: String = DEFAULT_ANIMEONSEN_URL,
    val aniWavesUrl: String = DEFAULT_ANIWAVES_URL,
) {
    companion object {
        const val BROWSER_USER_AGENT =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36"

        const val DEFAULT_ANILIST_URL = "https://graphql.anilist.co"
        const val DEFAULT_KITSU_SEARCH_URL = "https://kitsu.io/api/edge/anime"
        const val DEFAULT_ANIZIP_EPISODES_URL = "https://api.ani.zip/mappings"
        const val DEFAULT_ANISKIP_URL = "https://api.aniskip.com/v2/skip-times"

        const val DEFAULT_ANIMEGG_URL = "https://www.animegg.org"
        const val DEFAULT_ANINEKO_URL = "https://anineko.to"
        const val DEFAULT_ANIKOTO_URL = "https://anikototv.to"
        const val DEFAULT_ANIZONE_URL = "https://anizone.to"
        const val DEFAULT_ANIBD_URL = "https://epeng.animeapps.top"
        const val DEFAULT_SENSHI_URL = "https://senshi.to"
        const val DEFAULT_SENSHI_SOURCES_URL = "https://s.vidcloud.se"
        const val DEFAULT_KAA_URL = "https://kaa.lt"
        const val DEFAULT_ANIMEDUNYA_URL = "https://anime-dunya.com"
        const val DEFAULT_ANIDBAPP_URL = "https://anidb.app"
        const val DEFAULT_ANIMENOSUB_URL = "https://animenosub.to"
        const val DEFAULT_ANIMEONSEN_URL = "https://www.animeonsen.xyz"
        const val DEFAULT_ANIWAVES_URL = "https://aniwaves.ru"
    }
}
