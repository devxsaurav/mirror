package com.personal.mirror.data.api

import com.personal.mirror.data.anime.AnimeService
import com.personal.mirror.data.vegaplay.VegaPlayCatalog
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class NetMirrorClient(
    private val configProvider: () -> ApiConfig,
    private val tokenProvider: () -> String,
    private val http: OkHttpClient = defaultHttpClient(),
    private val animeService: AnimeService? = null,
    private val vegaPlay: VegaPlayCatalog? = null,
) {
    private val stillTemplates = ConcurrentHashMap<Ott, String>()
    private val homeCache = ConcurrentHashMap<Ott, HomeFeed>()
    private val fallbackAnimeService: AnimeService by lazy {
        AnimeService.createDefault(http = http)
    }

    private fun requireAnime(): AnimeService = animeService ?: fallbackAnimeService

    private fun requireVegaPlay(): VegaPlayCatalog =
        vegaPlay ?: throw NetMirrorException.InvalidArgument("VegaPlay is not set up")

    fun observeAnimeDelivery(url: String, bytes: Long, elapsedMs: Long) =
        requireAnime().observeDelivery(url, bytes, elapsedMs)

    /** Reuse the winning probe only for the exact master GET. Variants and segments pass through. */
    fun animePlaybackClient(client: OkHttpClient, stream: StreamInfo): OkHttpClient {
        val service = requireAnime()
        if (service.cachedMaster(stream) == null) return client
        return client.newBuilder().addInterceptor { chain ->
            val req = chain.request()
            val match = req.method == "GET" && req.url.toString() == stream.url &&
                req.header("Range") == null && stream.headers.all { (k, v) -> req.header(k) == v } &&
                (stream.referer.isBlank() || req.header("Referer") == stream.referer)
            val text = if (match) service.cachedMaster(stream) else null
            if (text == null) chain.proceed(req)
            else okhttp3.Response.Builder().request(req).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(200).message("OK").header("Content-Type", "application/vnd.apple.mpegurl")
                .body(text.toResponseBody()).build()
        }.build()
    }

    fun clearCache() {
        homeCache.clear()
        animeService?.clearCache()
    }

    suspend fun home(ott: Ott, forceRefresh: Boolean = false): HomeFeed {
        if (!forceRefresh) {
            homeCache[ott]?.let { return it }
        }
        if (ott == Ott.ANIME) {
            val feed = requireAnime().home()
            homeCache[ott] = feed
            return feed
        }
        if (ott == Ott.VEGA) return requireVegaPlay().home().also { homeCache[ott] = it }
        val json = getJson(ott, "main.php")
        val wide = json.looseString("imgcdn_h").ifEmpty { json.looseString("imgcdn") }
        val tall = json.looseString("imgcdn_v").ifEmpty { wide }

        val slider = buildList {
            val arr = json.optJSONArray("slider") ?: return@buildList
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.looseString("id")
                if (id.isEmpty()) continue
                add(
                    HeroSlide(
                        id = id,
                        ott = ott,
                        img = obj.looseString("img"),
                        logo = obj.looseString("namelogo"),
                        desc = obj.looseString("desc"),
                        rating = obj.looseString("ua"),
                    ),
                )
            }
        }

        val rows = buildList {
            val arr = json.optJSONArray("post") ?: return@buildList
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val rowLayout = obj.looseString("row")
                val isTall = rowLayout == "v" || ott == Ott.HS
                val tmpl = if (rowLayout == "v") tall else wide
                val ids = obj.looseString("ids")
                    .split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                if (ids.isEmpty()) continue
                add(
                    CatalogRow(
                        title = obj.looseString("cate").ifEmpty { "Featured" },
                        isPortrait = isTall,
                        items = ids.map { id ->
                            PosterItem(
                                id = id,
                                ott = ott,
                                poster = fillTemplate(tmpl, id),
                            )
                        },
                    ),
                )
            }
        }

        val feed = HomeFeed(ott = ott, slider = slider, rows = rows)
        homeCache[ott] = feed
        return feed
    }

    suspend fun search(ott: Ott, query: String): List<SearchItem> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (ott == Ott.ANIME) {
            return requireAnime().search(trimmed)
        }
        if (ott == Ott.VEGA) return requireVegaPlay().search(trimmed)
        suspend fun request() = getJson(ott, "search.php", mapOf("s" to trimmed))
        val json = try {
            request()
        } catch (failure: Exception) {
            if (failure !is IOException &&
                !(failure is NetMirrorException.Upstream && failure.statusCode in 500..599)
            ) throw failure
            delay(200)
            request()
        }
        val imgTmpl = json.looseString("imgcdn")
        val arr = json.optJSONArray("searchResult") ?: return emptyList()
        val isPortrait = ott == Ott.HS || imgTmpl.contains("/v/")
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.looseString("id")
                if (id.isEmpty()) continue
                add(
                    SearchItem(
                        id = id,
                        ott = ott,
                        title = obj.looseString("t"),
                        poster = fillTemplate(imgTmpl, id),
                        isPortrait = isPortrait,
                    ),
                )
            }
        }
    }

    fun searchPlatforms(): List<Ott> =
        Ott.entries.filter {
            when (it) {
                Ott.ANIME -> animeService != null
                Ott.VEGA -> vegaPlay != null
                else -> true
            }
        }

    suspend fun unifiedSearch(
        query: String,
        onUpdate: (UnifiedSearchResult) -> Unit = {},
    ): UnifiedSearchResult {
        val trimmed = query.trim()
        return collectSearchResults(trimmed, searchPlatforms(), { search(it, trimmed) }, onUpdate)
    }

    suspend fun title(ott: Ott, id: String): TitleDetail {
        if (ott == Ott.ANIME) {
            return requireAnime().title(id)
        }
        if (ott == Ott.VEGA) return requireVegaPlay().title(id)
        val json = getJson(ott, "post.php", mapOf("id" to id))
        val type = json.looseString("type")
        val isSeries = when (type) {
            "m" -> false
            "t" -> true
            else -> throw NetMirrorException.NotFound("${ott.code} title $id not found")
        }

        val epPosterTmpl = json.looseString("ep_poster")
        if (epPosterTmpl.isNotEmpty()) {
            stillTemplates[ott] = epPosterTmpl
        }

        val mainId = json.looseString("main_id").ifEmpty { id }
        val mainPosterTmpl = json.looseString("main_poster")
        val morelikeTmpl = json.looseString("morelike_poster")

        val langs = buildList {
            val arr = json.optJSONArray("lang") ?: return@buildList
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val code = obj.looseString("s")
                val label = obj.looseString("l")
                if (label.isNotEmpty()) add(LangOption(code = code, label = label))
            }
        }

        val suggest = buildList {
            val arr = json.optJSONArray("suggest") ?: return@buildList
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val sid = obj.looseString("id")
                if (sid.isNotEmpty()) {
                    add(PosterItem(id = sid, ott = ott, poster = fillTemplate(morelikeTmpl, sid)))
                }
            }
        }

        val seasons = mutableListOf<SeasonInfo>()
        var selectedSeasonId = ""
        if (isSeries) {
            val sArr = json.optJSONArray("season")
            if (sArr != null) {
                for (i in 0 until sArr.length()) {
                    val obj = sArr.optJSONObject(i) ?: continue
                    val sid = obj.looseString("id")
                    if (sid.isEmpty()) continue
                    val (label, num, epCount) = parseSeasonLabel(obj.looseString("s"), i)
                    seasons.add(SeasonInfo(id = sid, number = num, label = label, episodeCount = epCount))
                    if (obj.optBoolean("selected", false)) {
                        selectedSeasonId = sid
                    }
                }
            }
            if (selectedSeasonId.isEmpty() && seasons.isNotEmpty()) {
                selectedSeasonId = seasons.first().id
            }
        }

        val episodes = if (isSeries) parseEpisodes(json, epPosterTmpl) else null

        return TitleDetail(
            id = mainId,
            ott = ott,
            isSeries = isSeries,
            title = json.looseString("title"),
            year = json.looseString("year"),
            rating = json.looseString("ua"),
            runtime = json.looseString("runtime"),
            quality = json.looseString("hdsd"),
            desc = json.looseString("desc"),
            backdrop = fillTemplate(mainPosterTmpl, mainId),
            poster = fillTemplate(morelikeTmpl, mainId).ifEmpty { fillTemplate(mainPosterTmpl, mainId) },
            langs = langs,
            seasons = seasons,
            selectedSeasonId = selectedSeasonId,
            episodes = episodes,
            suggest = suggest,
            epPosterTemplate = epPosterTmpl,
            imdbRating = extractExplicitImdbRating(json),
        )
    }

    suspend fun season(ott: Ott, seasonId: String, page: Int = 1): EpisodePage {
        if (ott == Ott.ANIME) {
            return requireAnime().season(seasonId, page)
        }
        if (ott == Ott.VEGA) return requireVegaPlay().season(seasonId)
        val json = getJson(ott, "episodes.php", mapOf("id" to seasonId, "page" to page.toString()))
        val tmpl = stillTemplates[ott].orEmpty()
        return parseEpisodes(json, tmpl)
    }

    suspend fun resolve(ott: Ott, contentId: String): StreamInfo {
        if (ott == Ott.ANIME) {
            return requireAnime().resolve(contentId)
        }
        if (ott.embeddedOnly) throw NetMirrorException.InvalidArgument("VegaPlay plays in its own page")
        val token = tokenProvider().trim()
        if (token.isEmpty()) {
            throw NetMirrorException.NoToken()
        }
        val json = getJson(
            ott = ott,
            route = "player.php",
            query = mapOf("id" to contentId),
            extraHeaders = mapOf("usertoken" to token),
        )
        val status = json.looseString("status")
        val link = json.looseString("video_link")
        if (status == "otp" || !hasValidStreamToken(link)) {
            throw NetMirrorException.NoToken()
        }
        val referer = json.looseString("referer").ifEmpty { configProvider().streamReferer }
        return StreamInfo(url = link, referer = referer)
    }

    /** Like [resolve], but picks the anime source that best delivers [qualityHeight]. */
    suspend fun resolveForDownload(
        ott: Ott,
        contentId: String,
        qualityHeight: Int,
        pinnedProvider: String = "",
        excludedProviders: List<String> = emptyList(),
    ): StreamInfo = if (ott == Ott.ANIME) {
        requireAnime().resolveForDownload(contentId, qualityHeight, pinnedProvider, excludedProviders)
    } else {
        resolve(ott, contentId)
    }

    suspend fun recoverStream(ott: Ott, contentId: String, failed: StreamInfo): StreamInfo {
        if (ott == Ott.ANIME) {
            return requireAnime().recover(contentId, failed)
        }
        return resolve(ott, contentId)
    }

    suspend fun recoverStream(ott: Ott, contentId: String, failedProviders: List<String>): StreamInfo {
        if (ott == Ott.ANIME) {
            return requireAnime().recover(contentId, failedProviders)
        }
        return resolve(ott, contentId)
    }

    suspend fun skipTimes(ott: Ott, contentId: String, stream: StreamInfo, durationMs: Long): SkipRanges {
        if (ott != Ott.ANIME) return SkipRanges()
        return requireAnime().skipTimes(contentId, stream, durationMs)
    }

    suspend fun loginImage(): String {
        val json = getJson(ott = null, route = "otp.php")
        val pubMsg = json.optJSONObject("pub_msg_img")
        return pubMsg?.looseString("img").orEmpty()
    }

    suspend fun login(otp: String): String {
        val code = otp.trim()
        val json = getJson(
            ott = null,
            route = "otp.php",
            extraHeaders = mapOf("otp" to code),
        )
        val status = json.looseString("status")
        val token = json.looseString("usertoken")
        if (status == "ok" && token.isNotEmpty()) {
            return token
        }
        val err = json.looseString("error_msg").ifEmpty { "Invalid OTP code" }
        throw NetMirrorException.BadOtp(err)
    }

    private suspend fun getJson(
        ott: Ott?,
        route: String,
        query: Map<String, String> = emptyMap(),
        extraHeaders: Map<String, String> = emptyMap(),
    ): JSONObject = withContext(Dispatchers.IO) {
        val cfg = configProvider()
        val baseUrl = (cfg.normalizedBaseUrl + route).toHttpUrlOrNull()
            ?: throw IOException("Invalid API base URL: ${cfg.baseUrl}")
        val urlBuilder = baseUrl.newBuilder()
        for ((k, v) in query) {
            urlBuilder.addQueryParameter(k, v)
        }

        val reqBuilder = Request.Builder()
            .url(urlBuilder.build())
            .header("x-requested-with", cfg.requestedWith)
            .header("User-Agent", cfg.userAgent)
        if (ott != null) {
            reqBuilder.header("ott", ott.code)
        }
        for ((k, v) in extraHeaders) {
            reqBuilder.header(k, v)
        }

        http.newCall(reqBuilder.build()).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw NetMirrorException.Upstream(resp.code, "$route failed with HTTP ${resp.code}")
            }
            val trimmed = bodyStr.trim()
            if (!trimmed.startsWith("{")) {
                throw NetMirrorException.Upstream(resp.code, "$route returned unexpected body: ${trimmed.take(80)}")
            }
            JSONObject(trimmed)
        }
    }

    private fun parseEpisodes(json: JSONObject, stillTmpl: String): EpisodePage {
        val items = mutableListOf<EpisodeItem>()
        val arr = json.optJSONArray("episodes")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.looseString("id")
                if (id.isEmpty()) continue
                val infoArr = obj.optJSONArray("info")
                items.add(
                    EpisodeItem(
                        id = id,
                        num = obj.looseInt("ep"),
                        title = obj.looseString("t"),
                        desc = obj.looseString("ep_desc"),
                        runtime = extractEpisodeRuntime(infoArr),
                        still = fillTemplate(stillTmpl, id),
                    ),
                )
            }
        }
        val nextShow = json.looseInt("nextPageShow")
        val nextPage = if (nextShow == 1) json.looseInt("nextPage").takeIf { it > 0 } else null
        return EpisodePage(items = items, nextPage = nextPage)
    }

    companion object {
        private const val ID_PLACEHOLDER = "------------------"
        private val seasonLabelRe = Regex("""^(.*?)\s*\((\d+)\s*EP\)\s*$""")
        private val seasonNumRe = Regex("""(\d+)""")
        private val runtimeRe = Regex("""^(\d+h\s*)?(\d+m)?$""")
        private val imdbKeySeparatorRe = Regex("""[_\-\s]+""")
        private val explicitImdbValueRe = Regex(
            """^(?:imdb\s*:?\s*)?(?:[★⭐]\s*)?(\d{1,2}(?:\.\d{1,2})?)(?:\s*/\s*10(?:\.0)?)?(?:\s*[★⭐])?$""",
            RegexOption.IGNORE_CASE,
        )

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .build()

        internal fun hasValidStreamToken(link: String): Boolean {
            if (link.isBlank()) return false
            val token = link.toHttpUrlOrNull()?.queryParameter("in")?.trim()
                ?: Regex("""[?&]in=([^&#]*)""").find(link)?.groupValues?.getOrNull(1)?.trim()
                ?: return false
            if (token.isEmpty()) return false
            return !token.startsWith("unknown", ignoreCase = true)
        }

        internal fun fillTemplate(tmpl: String, id: String): String {
            if (tmpl.isEmpty() || id.isEmpty()) return ""
            return tmpl.replaceFirst(ID_PLACEHOLDER, id)
        }

        internal fun parseSeasonLabel(raw: String, index: Int): Triple<String, Int, Int> {
            var label = raw.trim()
            var episodes = 0
            val match = seasonLabelRe.matchEntire(label)
            if (match != null) {
                label = match.groupValues[1].trim()
                episodes = match.groupValues[2].toIntOrNull() ?: 0
            }
            val number = seasonNumRe.find(label)?.groupValues?.get(1)?.toIntOrNull() ?: (index + 1)
            return Triple(label.ifEmpty { "Season $number" }, number, episodes)
        }

        internal fun extractEpisodeRuntime(info: JSONArray?): String {
            if (info == null || info.length() == 0) return ""
            val last = info.opt(info.length() - 1)
            if (last == null || last === JSONObject.NULL) return ""
            val str = last.toString().trim()
            return if (str.isNotEmpty() && runtimeRe.matches(str)) str else ""
        }

        internal fun extractExplicitImdbRating(json: JSONObject): String {
            fun validValue(raw: String): String? {
                val trimmed = raw.trim()
                val match = explicitImdbValueRe.matchEntire(trimmed) ?: return null
                val score = match.groupValues[1].toDoubleOrNull() ?: return null
                if (!score.isFinite() || score < 1.0 || score > 10.0) return null
                return trimmed
            }

            fun isExplicitImdbKey(rawKey: String): Boolean {
                val norm = imdbKeySeparatorRe.replace(rawKey.trim().trimEnd(':').lowercase(Locale.US), " ")
                return norm == "imdb" ||
                    norm == "imdb rating" ||
                    norm == "imdbrating" ||
                    norm == "imdb score" ||
                    norm == "imdbscore" ||
                    norm == "imdb ratings" ||
                    norm == "imdbratings"
            }

            val arr = json.optJSONArray("moredetails") ?: json.optJSONArray("more_details")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val key = obj.looseString("k")
                        .ifEmpty { obj.looseString("key") }
                        .ifEmpty { obj.looseString("label") }
                    if (!isExplicitImdbKey(key)) continue
                    val value = obj.looseString("v").ifEmpty { obj.looseString("value") }
                    validValue(value)?.let { return it }
                }
            }
            val mapObj = json.optJSONObject("moredetails") ?: json.optJSONObject("more_details")
            if (mapObj != null) {
                val keys = mapObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    if (!isExplicitImdbKey(key)) continue
                    validValue(mapObj.looseString(key))?.let { return it }
                }
            }
            val topKeys = json.keys()
            while (topKeys.hasNext()) {
                val key = topKeys.next()
                if (!isExplicitImdbKey(key)) continue
                validValue(json.looseString(key))?.let { return it }
            }
            return ""
        }

        private fun JSONObject.looseString(key: String): String {
            if (!has(key) || isNull(key)) return ""
            val v = opt(key) ?: return ""
            if (v === JSONObject.NULL) return ""
            return v.toString().trim()
        }

        private fun JSONObject.looseInt(key: String): Int {
            val s = looseString(key)
            if (s.isEmpty()) return 0
            return s.toIntOrNull() ?: s.toDoubleOrNull()?.toInt() ?: 0
        }
    }
}

internal suspend fun collectSearchResults(
    query: String,
    platforms: List<Ott>,
    search: suspend (Ott) -> List<SearchItem>,
    onUpdate: (UnifiedSearchResult) -> Unit,
): UnifiedSearchResult = coroutineScope {
    val perOtt = mutableMapOf<Ott, List<SearchItem>>()
    val failed = linkedSetOf<Ott>()
    val pending = mutableMapOf<Ott, Deferred<List<SearchItem>?>>()
    fun snapshot(): UnifiedSearchResult {
        // Keep platform order stable regardless of network completion order.
        val lists = platforms.mapNotNull { perOtt[it] }
        val merged = buildList {
            repeat(lists.maxOfOrNull { it.size } ?: 0) { index ->
                for (list in lists) list.getOrNull(index)?.let { add(it) }
            }
        }
        val remaining = platforms.filterTo(linkedSetOf()) { it in pending }
        return UnifiedSearchResult(
            query = query,
            items = merged,
            countsByOtt = perOtt.mapValues { it.value.size },
            failedOtts = failed.toSet(),
            pendingOtts = remaining,
        )
    }

    if (query.isBlank() || platforms.isEmpty()) return@coroutineScope snapshot()
    platforms.forEach { ott ->
        pending[ott] = async {
            try {
                search(ott)
            } catch (_: TimeoutCancellationException) {
                // A provider's own timeout (e.g. Kitsu) must not cancel other results.
                currentCoroutineContext().ensureActive()
                null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
    }
    onUpdate(snapshot())
    while (pending.isNotEmpty()) {
        val (ott, items) = select<Pair<Ott, List<SearchItem>?>> {
            for ((platform, response) in pending) {
                response.onAwait { platform to it }
            }
        }
        pending.remove(ott)
        if (items == null) failed.add(ott) else perOtt[ott] = items
        onUpdate(snapshot())
    }
    snapshot()
}
