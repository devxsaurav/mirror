package com.personal.mirror.data.anime

import com.personal.mirror.data.api.NetMirrorException
import com.personal.mirror.data.api.StreamInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

internal fun directAnimeProviders(http: AnimeHttpClient): List<AnimeProvider> {
    val anivexa = "https://anivexa-api-nine.vercel.app"
    return listOf(
        DirectAnimeProvider("miruro", "https://api.hiyori.tv", http),
        DirectAnimeProvider("animepahe", anivexa, http),
        DirectAnimeProvider("allmanga", anivexa, http),
    )
}

internal class DirectAnimeProvider(
    override val name: String,
    private val base: String,
    private val http: AnimeHttpClient,
) : AnimeProvider {
    private val mappings = ConcurrentHashMap<Int, Pair<Long, JSONObject>>()

    private suspend fun paths(id: Int, episode: Int, audio: String): List<String> {
        if (name != "miruro") return listOf("watch/$name/$id/$audio/$name-$episode")
        val now = System.currentTimeMillis()
        val providers = mappings[id]?.takeIf { it.first > now }?.second ?: run {
            val data = JSONObject(http.getText("$base/episodes/$id", retryTransient = false))
            if (data.optJSONObject("mappings")?.optInt("anilistId") != id) unavailable()
            val result = data.getJSONObject("providers")
            if (mappings.size >= 32) mappings.clear()
            mappings[id] = now + 300_000L to result
            result
        }
        return buildList {
            for (key in providers.keys()) {
                if (!key.matches(Regex("[a-zA-Z0-9_-]+"))) continue
                val entries = providers.optJSONObject(key)?.optJSONObject("episodes")?.optJSONArray(audio) ?: continue
                for (i in 0 until entries.length()) {
                    val item = entries.optJSONObject(i) ?: continue
                    val path = item.optString("id")
                    if (item.optDouble("number") == episode.toDouble() &&
                        path.matches(Regex("watch/$key/$id/$audio/[a-zA-Z0-9_-]+"))) add(path)
                }
            }
        }.distinct().take(4)
    }

    override suspend fun resolve(media: AnimeMedia, episode: Int, audio: String): StreamInfo {
        for (path in paths(media.id, episode, audio)) {
            streams(path, media, episode, audio).firstOrNull()?.let { return it }
        }
        unavailable()
    }

    override suspend fun candidates(media: AnimeMedia, episode: Int, audio: String): List<StreamInfo> {
        val found = coroutineScope {
            paths(media.id, episode, audio)
                // The first entries of each server are the ones it recommends; the rest are mirrors.
                .map { path -> async { streams(path, media, episode, audio).take(2) } }
                .awaitAll()
                .flatten()
        }
        return found.ifEmpty { unavailable() }
    }

    /** Playable streams of one watch route, best stated quality first. */
    private suspend fun streams(path: String, media: AnimeMedia, episode: Int, audio: String): List<StreamInfo> {
        val data = try {
            JSONObject(http.getText("$base/$path", retryTransient = false))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return emptyList()
        }
        if (data.optString("audio", audio) != audio || data.optInt("anilistId", media.id) != media.id ||
            data.optDouble("episode", episode.toDouble()) != episode.toDouble()) return emptyList()
        val streams = data.optJSONArray("streams") ?: return emptyList()
        val subtitles = AnimeParsing.parseSubtitlesJsonArray(data.optJSONArray("subtitles"))
        return (0 until streams.length()).mapNotNull { streams.optJSONObject(it) }.mapNotNull { item ->
            val source = item.optString("url")
            val mime = AnimeParsing.streamMime(item.optString("type"), source)
            if (mime.isEmpty() || !AnimeParsing.validHttpUrl(source)) return@mapNotNull null
            val headers = item.optJSONObject("headers") ?: JSONObject()
            StreamInfo(
                url = source,
                referer = if (item.isNull("referer")) "" else item.optString("referer"),
                headers = headers.keys().asSequence().filter {
                    it.equals("Origin", true) || it.equals("User-Agent", true)
                }.associateWith { headers.optString(it) },
                mimeType = mime,
                subtitles = subtitles,
                provider = name,
                height = item.optString("quality").removeSuffix("p").toIntOrNull() ?: 0,
            )
        }.sortedByDescending { it.height }
    }

    private fun unavailable(): Nothing =
        throw NetMirrorException.SourceUnavailable("$name returned no matching playable source")
}
