package com.personal.mirror.data.anime

import com.personal.mirror.data.api.NetMirrorException
import com.personal.mirror.data.api.StreamInfo
import kotlinx.coroutines.CancellationException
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
            val data = try {
                JSONObject(http.getText("$base/$path", retryTransient = false))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                continue
            }
            if (data.optString("audio", audio) != audio || data.optInt("anilistId", media.id) != media.id ||
                data.optDouble("episode", episode.toDouble()) != episode.toDouble()) continue
            val streams = data.optJSONArray("streams") ?: continue
            val ranked = (0 until streams.length()).mapNotNull { streams.optJSONObject(it) }
                .sortedByDescending { it.optString("quality").removeSuffix("p").toIntOrNull() ?: 0 }
            for (item in ranked) {
                val source = item.optString("url")
                val mime = AnimeParsing.streamMime(item.optString("type"), source)
                if (mime.isEmpty() || !AnimeParsing.validHttpUrl(source)) continue
                val headers = item.optJSONObject("headers") ?: JSONObject()
                return StreamInfo(
                    url = source,
                    referer = item.optString("referer"),
                    headers = headers.keys().asSequence().filter {
                        it.equals("Origin", true) || it.equals("User-Agent", true)
                    }.associateWith { headers.optString(it) },
                    mimeType = mime,
                    subtitles = AnimeParsing.parseSubtitlesJsonArray(data.optJSONArray("subtitles")),
                    provider = name,
                )
            }
        }
        unavailable()
    }

    private fun unavailable(): Nothing =
        throw NetMirrorException.SourceUnavailable("$name returned no matching playable source")
}
