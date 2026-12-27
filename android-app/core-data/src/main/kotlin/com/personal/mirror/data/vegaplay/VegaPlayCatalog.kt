package com.personal.mirror.data.vegaplay

import com.personal.mirror.data.api.CatalogRow
import com.personal.mirror.data.api.EpisodeItem
import com.personal.mirror.data.api.EpisodePage
import com.personal.mirror.data.api.HeroSlide
import com.personal.mirror.data.api.HomeFeed
import com.personal.mirror.data.api.LangOption
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.PosterItem
import com.personal.mirror.data.api.SearchItem
import com.personal.mirror.data.api.SeasonInfo
import com.personal.mirror.data.api.TitleDetail
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * VegaPlay as a catalog provider, ported from `crates/mirror-core/src/vegaplay.rs`. It fills the
 * shared catalog types; media stays in the site's own player, see [VegaPlayUrls.player].
 *
 * Ids: a title is its IMDb id (`tt5753856`), a season `tt5753856:2`, an episode `tt5753856:2:3`.
 */
class VegaPlayCatalog(
    private val baseUrl: String = VegaPlayUrls.HOME,
    http: OkHttpClient = OkHttpClient.Builder().callTimeout(18, TimeUnit.SECONDS).build(),
) {
    private val http = http.newBuilder().followRedirects(false).followSslRedirects(false).build()

    /** The spotlight and rows. A row that fails to load is left out. */
    suspend fun home(): HomeFeed = coroutineScope {
        val lists = ROWS.map { (title, key, value) ->
            async { title to attempt { items(fetchObject("api/search.php", key to value)) } }
        }.awaitAll()
        val loaded = lists.mapNotNull { (title, result) ->
            result.getOrNull()?.takeIf { it.isNotEmpty() }?.let { title to it }
        }
        if (loaded.isEmpty()) {
            throw lists.firstNotNullOfOrNull { it.second.exceptionOrNull() }
                ?: IOException("VegaPlay couldn't load its catalog")
        }
        // Alternate the first two rows (movies and series), so the spotlight shows both.
        val heroes = loaded.take(2).map { (_, rows) -> rows.filter { image(it.text("backdrop")).isNotEmpty() } }
        val slider = (0 until (heroes.maxOfOrNull { it.size } ?: 0))
            .flatMap { i -> heroes.mapNotNull { it.getOrNull(i) } }
            .distinctBy { it.text("imdb_id") }
            .take(HERO_SLIDES)
            .map {
                HeroSlide(
                    id = it.text("imdb_id"),
                    ott = Ott.VEGA,
                    img = image(it.text("backdrop")),
                    logo = "",
                    desc = it.text("overview"),
                    rating = ageRating(it.text("age_rating")),
                    title = it.text("title"),
                )
            }
        HomeFeed(
            ott = Ott.VEGA,
            slider = slider,
            rows = loaded.map { (title, rows) ->
                CatalogRow(
                    title = title,
                    isPortrait = true,
                    items = rows.map {
                        PosterItem(
                            id = it.text("imdb_id"),
                            ott = Ott.VEGA,
                            poster = image(it.text("poster")),
                            title = it.text("title"),
                        )
                    },
                )
            },
        )
    }

    suspend fun search(query: String): List<SearchItem> {
        val clean = query.trim().take(120)
        if (clean.isEmpty()) return emptyList()
        return items(fetchObject("api/search.php", "q" to clean)).map {
            SearchItem(
                id = it.text("imdb_id"),
                ott = Ott.VEGA,
                title = it.text("title"),
                poster = image(it.text("poster")),
                isPortrait = true,
            )
        }
    }

    suspend fun title(id: String): TitleDetail {
        if (!VegaPlayUrls.isImdbId(id)) throw IOException("Invalid VegaPlay title")
        val row = items(fetchObject("api/search.php", "q" to id)).firstOrNull { it.text("imdb_id") == id }
            ?: throw IOException("VegaPlay doesn't have this title any more")
        if (row.text("media_type") == "movie") return movie(row)
        val detail = series(fetchSeries(id), id)
        if (detail.episodes != null) return detail
        val season = detail.seasons.first()
        return detail.copy(episodes = EpisodePage(seasonEpisodes(id, season.number, season.episodeCount), null))
    }

    /** Every episode of a season comes at once, so there is only ever one page. */
    suspend fun season(seasonId: String): EpisodePage {
        val (id, number) = VegaPlayUrls.parseSeason(seasonId) ?: throw IOException("Invalid VegaPlay season")
        val items = seasonEpisodes(id, number, 0).ifEmpty {
            val count = series(fetchSeries(id), id).seasons.firstOrNull { it.id == seasonId }?.episodeCount ?: 0
            countedEpisodes(id, number, count)
        }
        if (items.isEmpty()) throw IOException("No episodes are available yet")
        return EpisodePage(items, null)
    }

    private suspend fun fetchSeries(id: String): JSONArray = fetchArray("series/$id", "info" to "1")

    /** Full episode rows, or numbered ones when the site can't supply them. */
    private suspend fun seasonEpisodes(id: String, season: Int, count: Int): List<EpisodeItem> {
        val data = attempt { fetchArray("series/$id", "info" to "1", "tms" to season.toString()) }.getOrNull()
        val listed = data?.takeIf { it.whole(1) == season }?.optJSONArray(2)?.let { episodes(id, season, it) }
        return listed.orEmpty().ifEmpty { countedEpisodes(id, season, count) }
    }

    private fun items(data: JSONObject): List<JSONObject> {
        val rows = data.optJSONArray("items").takeIf { data.opt("ok") == true }
            ?: throw IOException("VegaPlay's catalog is unavailable")
        return (0 until rows.length()).mapNotNull(rows::optJSONObject).filter {
            VegaPlayUrls.isImdbId(it.text("imdb_id")) &&
                it.text("title").isNotEmpty() &&
                it.text("media_type") in setOf("movie", "series")
        }.distinctBy { it.text("imdb_id") }
    }

    private fun movie(row: JSONObject) = TitleDetail(
        id = row.text("imdb_id"),
        ott = Ott.VEGA,
        isSeries = false,
        title = row.text("title"),
        year = row.text("year"),
        rating = ageRating(row.text("age_rating")),
        runtime = row.text("runtime"),
        quality = row.text("quality"),
        desc = row.text("overview"),
        backdrop = image(row.text("backdrop")),
        poster = image(row.text("poster")),
        langs = row.optJSONArray("languages").strings().map { code ->
            LangOption(code.lowercase(), LANGUAGES[code.uppercase()] ?: code)
        },
        seasons = emptyList(),
        selectedSeasonId = "",
        episodes = null,
        suggest = emptyList(),
        epPosterTemplate = "",
        genres = row.optJSONArray("genre_names").strings(),
    )

    /**
     * The provider's compact array keeps season rows at 19:
     * `[number, label, year, overview, _, episode count, languages, episodes or null]`.
     */
    private fun series(data: JSONArray, id: String): TitleDetail {
        val rows = data.optJSONArray(19).takeIf { data.opt(1) == id }
            ?: throw IOException("VegaPlay returned an unexpected series")
        val seasons = (0 until rows.length()).mapNotNull(rows::optJSONArray).mapNotNull { row ->
            val number = row.whole(0)?.takeIf { it <= VegaPlayUrls.MAX_SEASON } ?: return@mapNotNull null
            val listed = row.optJSONArray(7)?.let { episodes(id, number, it) }.orEmpty()
            val counted = row.whole(5)?.takeIf { it <= VegaPlayUrls.MAX_EPISODE } ?: 0
            val count = maxOf(listed.size, counted)
            if (count == 0) return@mapNotNull null
            val label = row.text(1).ifEmpty { if (number == 0) "Specials" else "Season $number" }
            SeasonInfo("$id:$number", number, label, count) to listed
        }
            .distinctBy { it.first.number }
            // Specials sort last, so a series opens on its first real season.
            .sortedWith(compareBy({ it.first.number == 0 }, { it.first.number }))
        val (first, listed) = seasons.firstOrNull() ?: throw IOException("No episodes are available yet")
        return TitleDetail(
            id = id,
            ott = Ott.VEGA,
            isSeries = true,
            title = data.text(2),
            year = data.text(6),
            rating = ageRating(data.text(7)),
            runtime = "",
            quality = data.optJSONArray(11).strings().lastOrNull().orEmpty(),
            desc = data.text(4),
            backdrop = imageFile("w1280", data.text(12)),
            poster = imageFile("w500", data.text(13)),
            langs = data.optJSONArray(10).rows().map { LangOption(it.text(0), it.text(1)) }
                .filter { it.label.isNotEmpty() },
            seasons = seasons.map { it.first },
            selectedSeasonId = first.id,
            episodes = listed.takeIf { it.isNotEmpty() }?.let { EpisodePage(it, null) },
            suggest = emptyList(),
            epPosterTemplate = "",
            genres = data.optJSONArray(9).strings(),
        )
    }

    /** Episode rows are `[number, title, overview, minutes, still, …]`. */
    private fun episodes(id: String, season: Int, rows: JSONArray): List<EpisodeItem> =
        rows.rows().mapNotNull { row ->
            val number = row.whole(0)?.takeIf { it in 1..VegaPlayUrls.MAX_EPISODE } ?: return@mapNotNull null
            EpisodeItem(
                id = "$id:$season:$number",
                num = number,
                title = row.text(1),
                desc = row.text(2),
                runtime = row.whole(3)?.takeIf { it > 0 }?.let { "${it}m" }.orEmpty(),
                still = imageFile("w300", row.text(4)),
            )
        }.distinctBy { it.num }

    private fun countedEpisodes(id: String, season: Int, count: Int): List<EpisodeItem> =
        (1..count).map { EpisodeItem("$id:$season:$it", it, "", "", "", "") }

    /** "NR" says nothing, so it is dropped. */
    private fun ageRating(raw: String): String = if (raw == "NR") "" else raw

    /** A TMDB image, or empty: artwork is never loaded from anywhere else. */
    private fun image(raw: String): String {
        val url = raw.toHttpUrlOrNull() ?: return ""
        val trusted = url.isHttps && url.host == "image.tmdb.org" && url.encodedPath.startsWith("/t/p/")
        return if (trusted) url.toString() else ""
    }

    private fun imageFile(size: String, raw: String): String {
        val file = raw.trimStart('/')
        return if (file.isEmpty() || '/' in file) "" else image("https://image.tmdb.org/t/p/$size/$file")
    }

    private fun JSONObject.text(key: String): String = (opt(key) as? String)?.trim().orEmpty()

    private fun JSONArray.text(index: Int): String = (opt(index) as? String)?.trim().orEmpty()

    private fun JSONArray?.strings(): List<String> =
        if (this == null) emptyList() else (0 until length()).map { text(it) }.filter { it.isNotEmpty() }

    private fun JSONArray?.rows(): List<JSONArray> =
        if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONArray)

    /** A non-negative JSON integer, or null. */
    private fun JSONArray.whole(index: Int): Int? = (opt(index) as? Int)?.takeIf { it >= 0 }

    private suspend fun fetchObject(path: String, vararg query: Pair<String, String>): JSONObject =
        fetch(path, query).let { body -> parse { JSONObject(body) } }

    private suspend fun fetchArray(path: String, vararg query: Pair<String, String>): JSONArray =
        fetch(path, query).let { body -> parse { JSONArray(body) } }

    private fun <T> parse(block: () -> T): T = try {
        block()
    } catch (e: JSONException) {
        throw IOException("VegaPlay sent an invalid response", e)
    }

    /** [runCatching] that lets cancellation through. */
    private suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private suspend fun fetch(path: String, query: Array<out Pair<String, String>>): String {
        val url = "${baseUrl.trimEnd('/')}/$path".toHttpUrl().newBuilder()
            .apply { query.forEach { (key, value) -> addQueryParameter(key, value) } }
            .build()
        return http.newCall(Request.Builder().url(url).build()).await().use { response ->
            if (!response.isSuccessful) throw IOException("VegaPlay returned HTTP ${response.code}")
            withContext(Dispatchers.IO) {
                val source = response.body?.source() ?: throw IOException("Empty VegaPlay response")
                if (source.request(MAX_BYTES + 1)) throw IOException("VegaPlay response is too large")
                source.readUtf8()
            }
        }
    }

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) cont.resume(response) else response.close()
            }
        })
    }

    private companion object {
        const val MAX_BYTES = 4_000_000L
        const val HERO_SLIDES = 6

        /** Home rows, as the site's own catalog filters. */
        val ROWS = listOf(
            Triple("Movies", "type", "movie"),
            Triple("Series", "type", "series"),
            Triple("Hollywood", "industry", "hollywood"),
            Triple("Bollywood", "industry", "bollywood"),
            Triple("South Indian", "tag", "south"),
            Triple("Korean", "industry", "korean"),
            Triple("Action", "genre", "action"),
            Triple("Comedy", "genre", "comedy"),
        )

        val LANGUAGES = mapOf(
            "EN" to "English", "HI" to "Hindi", "TA" to "Tamil", "TE" to "Telugu", "ML" to "Malayalam",
            "KN" to "Kannada", "MR" to "Marathi", "BN" to "Bengali", "PA" to "Punjabi", "GU" to "Gujarati",
            "BHO" to "Bhojpuri", "JA" to "Japanese", "KO" to "Korean", "ZH" to "Chinese", "DE" to "German",
            "FR" to "French", "ES" to "Spanish", "IT" to "Italian", "PT" to "Portuguese", "AR" to "Arabic",
            "TH" to "Thai", "ID" to "Indonesian", "TR" to "Turkish", "NL" to "Dutch", "PL" to "Polish",
            "FI" to "Finnish", "HU" to "Hungarian",
        )
    }
}
