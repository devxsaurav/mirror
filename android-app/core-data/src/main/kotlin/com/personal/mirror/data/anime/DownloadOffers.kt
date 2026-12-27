package com.personal.mirror.data.anime

import com.personal.mirror.data.api.StreamInfo
import com.personal.mirror.data.api.qualityRank
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/** A stream that answered, with what it can deliver. */
internal data class DownloadOffer(
    val stream: StreamInfo,
    val heights: List<Int>,
    val audioTracks: Int,
    val subtitles: Int,
    /** False when its playlist couldn't be read. Kept as a last resort. */
    val reachable: Boolean,
) {
    /** Has the requested quality, several languages and subtitles, so nothing better is likely. */
    fun satisfies(target: Int): Boolean =
        reachable && audioTracks > 1 && subtitles > 0 && if (target in 1..9998) target in heights else heights.any { it >= 2160 }

    companion object {
        /**
         * Best delivered quality first. The subtitled edition then prefers working subtitles, after
         * that more languages win, then whichever answered first.
         */
        fun best(
            offers: List<DownloadOffer>, target: Int, audio: String,
            rate: (String) -> Double? = { null },
        ): DownloadOffer? {
            val rank = compareBy<DownloadOffer> { it.reachable }
                .thenBy { o -> o.heights.maxOfOrNull { qualityRank(it, target) } ?: Int.MIN_VALUE }
                .thenBy { audio == AnimeCanonicalId.AUDIO_SUB && it.subtitles > 0 }
                .thenBy { it.audioTracks }
                .thenBy { it.subtitles > 0 }
            val first = offers.maxWithOrNull(rank) ?: return null
            val baseline = rate(first.stream.url) ?: return first
            // Keep arrival order unless comparable deliveries show a substantial advantage.
            return offers.asSequence().filter { rank.compare(it, first) == 0 }
                .mapNotNull { offer -> rate(offer.stream.url)?.let { offer to it } }
                .filter { it.second > baseline * 1.2 }
                .maxByOrNull { it.second }?.first ?: first
        }

        suspend fun inspect(http: AnimeHttpClient?, manifests: ManifestCache, stream: StreamInfo): DownloadOffer = coroutineScope {
            val works = async { http == null || subtitlesWork(http, stream) }
            val offer = inspectVideo(http, manifests, stream)
            if (works.await()) offer else offer.copy(
                stream = stream.copy(subtitles = emptyList()),
                subtitles = offer.subtitles - stream.subtitles.size,
            )
        }

        /** Some sources list subtitles their server refuses to hand out. One file is representative. */
        private suspend fun subtitlesWork(http: AnimeHttpClient, stream: StreamInfo): Boolean {
            val sub = stream.subtitles.firstOrNull() ?: return false
            val headers = if (stream.referer.isBlank()) emptyMap() else mapOf("Referer" to stream.referer)
            return !AnimeRace.manifest(http, sub.url, headers).isNullOrBlank()
        }

        private suspend fun inspectVideo(http: AnimeHttpClient?, manifests: ManifestCache, stream: StreamInfo): DownloadOffer {
            val isHls = stream.mimeType.equals(AnimeParsing.MIME_HLS, true) ||
                stream.url.substringBefore('?').endsWith(".m3u8", true)
            if (!isHls || http == null) {
                return DownloadOffer(
                    stream = stream,
                    heights = stream.variants.map { it.height }.ifEmpty { listOf(AnimeRace.heightHint(stream)) },
                    audioTracks = 1,
                    subtitles = stream.subtitles.size,
                    reachable = true,
                )
            }
            val headers = stream.headers.toMutableMap()
            if (stream.referer.isNotBlank()) headers.putIfAbsent("Referer", stream.referer)
            val text = manifests.probe(http, stream.url, headers, AnimeRace.PROBE_TIMEOUT_MS).orEmpty()
            return DownloadOffer(
                stream = stream,
                heights = AnimeRace.manifestHeights(text).ifEmpty { listOf(AnimeRace.heightHint(stream)) },
                audioTracks = Regex("TYPE=AUDIO").findAll(text).count().coerceAtLeast(1),
                subtitles = stream.subtitles.size + Regex("TYPE=SUBTITLES").findAll(text).count(),
                reachable = text.trimStart().startsWith("#EXTM3U"),
            )
        }
    }
}
