package com.personal.mirror.data.discovery

import com.personal.mirror.data.api.NetMirrorException
import com.personal.mirror.data.api.Ott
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
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.round

data class DiscoveryMovie(
    val imdbId: String,
    val title: String,
    val year: String,
    val poster: String,
    val genres: List<String>,
    val imdbRating: Double?,
    val overview: String,
)

data class CastMember(
    val name: String,
    val photo: String?,
    val character: String?,
)

enum class DiscoveryMode {
    TRENDING,
    TOP_RATED,
}

/**
 * Thread-safe, keyless global movie discovery and IMDb rating lookup (movies & series) backed by
 * Cinemeta. Uses a dedicated [OkHttpClient] with no app credentials or NetMirror headers so
 * discovery and rating enrichment remain independent of NetMirror catalog loading and auth state.
 */
object MovieDiscovery {
    // Commons rejects generic HTTP library user agents, including OkHttp's default.
    fun portraitRequest(request: okhttp3.Request): okhttp3.Request {
        if (request.url.host != "commons.wikimedia.org") return request
        return request.newBuilder()
            .header("User-Agent", MovieDiscoveryClient.WIKIDATA_USER_AGENT)
            .build()
    }

    val genres: List<String> = listOf(
        "Action",
        "Adventure",
        "Animation",
        "Biography",
        "Comedy",
        "Crime",
        "Documentary",
        "Drama",
        "Family",
        "Fantasy",
        "History",
        "Horror",
        "Mystery",
        "Romance",
        "Sci-Fi",
        "Thriller",
        "War",
        "Western",
    )

    private val defaultClient: MovieDiscoveryClient by lazy { MovieDiscoveryClient() }

    @Volatile
    private var overrideClient: MovieDiscoveryClient? = null

    private fun client(): MovieDiscoveryClient = overrideClient ?: defaultClient

    suspend fun movies(
        mode: DiscoveryMode,
        genre: String? = null,
        forceRefresh: Boolean = false,
    ): List<DiscoveryMovie> =
        client().movies(mode, genre, forceRefresh)

    fun explicitImdbRating(detail: TitleDetail): Double? =
        if (detail.ott == Ott.ANIME) null else MovieDiscoveryClient.normalizeImdbRating(detail.imdbRating)

    fun cachedImdbRating(detail: TitleDetail): Double? =
        client().cachedImdbRating(detail)

    suspend fun imdbRating(detail: TitleDetail): Double? =
        client().imdbRating(detail)

    suspend fun cast(detail: TitleDetail): List<CastMember> =
        client().cast(detail)

    fun clearCache() {
        client().clearCache()
    }

    internal fun configureForTesting(client: MovieDiscoveryClient) {
        overrideClient = client
    }

    internal fun resetForTesting() {
        overrideClient = null
        defaultClient.clearCache()
    }
}

internal class MovieDiscoveryClient(
    baseUrl: String = DEFAULT_BASE_URL,
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    wikidataUrl: String = DEFAULT_WIKIDATA_SPARQL_URL,
) {
    private val normalizedBaseUrl: String = baseUrl.trim().trimEnd('/')
    private val normalizedWikidataUrl: String = wikidataUrl.trim()

    private data class MoviesCacheKey(
        val mode: DiscoveryMode,
        val genre: String?,
    )

    private data class FeedCacheKey(
        val catalog: String,
        val genre: String?,
        val skip: Int,
    )

    private data class LookupCacheKey(
        val mediaType: String,
        val normalizedTitle: String,
        val year: Int,
    )

    private data class CachedEntry<T>(
        val value: T,
        val fetchedAtMs: Long,
        val expiresAtMs: Long,
    )

    private data class ResolvedCandidate(
        val candidate: SearchCandidate,
        val metaFetched: Boolean,
    )

    private data class ResolvedRating(
        val imdbId: String?,
        val imdbRating: Double?,
    )

    private data class SearchCandidate(
        val imdbId: String,
        val title: String,
        val yearInt: Int?,
        val hasDateInfo: Boolean,
        val hasYearConflict: Boolean,
        val imdbRating: Double?,
        val isAdult: Boolean,
    )

    private sealed interface MetaVerification {
        data class Matched(val candidate: SearchCandidate) : MetaVerification
        data object RuledOut : MetaVerification
        data object Uncertain : MetaVerification
    }

    private val moviesCache = ConcurrentHashMap<MoviesCacheKey, CachedEntry<List<DiscoveryMovie>>>()
    private val feedCache = ConcurrentHashMap<FeedCacheKey, CachedEntry<List<DiscoveryMovie>>>()
    private val ratingCache = ConcurrentHashMap<LookupCacheKey, CachedEntry<Double?>>()
    private val imdbIdCache = ConcurrentHashMap<LookupCacheKey, CachedEntry<String?>>()
    private val castCache = ConcurrentHashMap<LookupCacheKey, CachedEntry<List<CastMember>>>()

    fun clearCache() {
        moviesCache.clear()
        feedCache.clear()
        ratingCache.clear()
        imdbIdCache.clear()
        castCache.clear()
    }

    suspend fun movies(
        mode: DiscoveryMode,
        genre: String? = null,
        forceRefresh: Boolean = false,
    ): List<DiscoveryMovie> {
        val rawGenre = genre?.trim().orEmpty()
        if (rawGenre.isNotEmpty() && isAdultGenre(rawGenre)) {
            return emptyList()
        }
        val canonicalGenre = canonicalGenre(genre)
        val cacheKey = MoviesCacheKey(mode = mode, genre = canonicalGenre)
        val now = clockMs()
        val cached = moviesCache[cacheKey]
        if (!forceRefresh && cached != null && now < cached.expiresAtMs) {
            return cached.value
        }

        return try {
            val fresh = when (mode) {
                DiscoveryMode.TRENDING -> fetchTrending(canonicalGenre, now, forceRefresh)
                DiscoveryMode.TOP_RATED -> fetchTopRated(canonicalGenre, now, forceRefresh)
            }
            putBounded(
                cache = moviesCache,
                key = cacheKey,
                entry = CachedEntry(
                    value = fresh,
                    fetchedAtMs = now,
                    expiresAtMs = now + DISCOVERY_TTL_MS,
                ),
                maxEntries = MAX_MOVIES_CACHE_ENTRIES,
                nowMs = now,
            )
            fresh
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            if (cached != null) return cached.value
            throw e
        }
    }

    fun cachedImdbRating(detail: TitleDetail): Double? {
        if (detail.ott == Ott.ANIME) return null
        normalizeImdbRating(detail.imdbRating)?.let { return it }

        val mediaType = mediaTypeFor(detail)
        val normTitle = normalizeTitle(detail.title)
        if (normTitle.isEmpty()) return null
        val targetYear = parseYearInt(detail.year, allowRange = detail.isSeries) ?: return null

        val now = clockMs()
        if (targetYear > currentUtcYmd(now).first) return null

        val cached = ratingCache[LookupCacheKey(mediaType = mediaType, normalizedTitle = normTitle, year = targetYear)]
        return if (cached != null && now < cached.expiresAtMs) cached.value else null
    }

    suspend fun imdbRating(detail: TitleDetail): Double? {
        // Anime titles carry AniList scores, never IMDb scores.
        if (detail.ott == Ott.ANIME) return null

        // 1. Prefer existing explicit IMDb rating parsed from detail payload (never detail.rating / ua).
        normalizeImdbRating(detail.imdbRating)?.let { return it }

        // 2. Fallback to strict Cinemeta lookup for movies & series with exact media type,
        //    exact normalized title, and exact start year.
        val mediaType = mediaTypeFor(detail)
        val normTitle = normalizeTitle(detail.title)
        if (normTitle.isEmpty()) return null
        val targetYear = parseYearInt(detail.year, allowRange = detail.isSeries) ?: return null

        val now = clockMs()
        val nowYmd = currentUtcYmd(now)
        if (targetYear > nowYmd.first) return null

        val cacheKey = LookupCacheKey(mediaType = mediaType, normalizedTitle = normTitle, year = targetYear)
        val cached = ratingCache[cacheKey]
        if (cached != null && now < cached.expiresAtMs) {
            return cached.value
        }

        return try {
            val json = getJsonObject(searchUrl(detail.title, mediaType))
            val resolved = resolveImdbRatingFromSearch(
                metas = json.optJSONArray("metas"),
                mediaType = mediaType,
                targetNormalizedTitle = normTitle,
                targetYear = targetYear,
                nowYmd = nowYmd,
            )
            val idTtl = if (resolved.imdbId != null) RATING_HIT_TTL_MS else RATING_MISS_TTL_MS
            putBounded(
                cache = imdbIdCache,
                key = cacheKey,
                entry = CachedEntry(
                    value = resolved.imdbId,
                    fetchedAtMs = now,
                    expiresAtMs = now + idTtl,
                ),
                maxEntries = MAX_RATING_CACHE_ENTRIES,
                nowMs = now,
            )
            val ttl = if (resolved.imdbRating != null) RATING_HIT_TTL_MS else RATING_MISS_TTL_MS
            putBounded(
                cache = ratingCache,
                key = cacheKey,
                entry = CachedEntry(
                    value = resolved.imdbRating,
                    fetchedAtMs = now,
                    expiresAtMs = now + ttl,
                ),
                maxEntries = MAX_RATING_CACHE_ENTRIES,
                nowMs = now,
            )
            resolved.imdbRating
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            cached?.value
        }
    }

    suspend fun cast(detail: TitleDetail): List<CastMember> {
        if (detail.ott == Ott.ANIME) return emptyList()

        val mediaType = mediaTypeFor(detail)
        val normTitle = normalizeTitle(detail.title)
        if (normTitle.isEmpty()) return emptyList()
        val targetYear = parseYearInt(detail.year, allowRange = detail.isSeries) ?: return emptyList()

        val now = clockMs()
        val nowYmd = currentUtcYmd(now)
        if (targetYear > nowYmd.first) return emptyList()

        val cacheKey = LookupCacheKey(mediaType = mediaType, normalizedTitle = normTitle, year = targetYear)
        val cached = castCache[cacheKey]
        if (cached != null && now < cached.expiresAtMs) {
            return cached.value
        }

        return try {
            val imdbId = resolveUniqueImdbId(
                detail = detail,
                cacheKey = cacheKey,
                now = now,
                nowYmd = nowYmd,
            )
            val members = if (imdbId != null && imdbIdRe.matches(imdbId)) {
                val json = getJsonObject(
                    url = wikidataCastUrl(imdbId),
                    userAgent = WIKIDATA_USER_AGENT,
                    accept = SPARQL_JSON_ACCEPT,
                    label = "Wikidata",
                )
                parseCastBindings(json)
            } else {
                emptyList()
            }
            val ttl = if (members.isNotEmpty()) CAST_HIT_TTL_MS else CAST_MISS_TTL_MS
            putBounded(
                cache = castCache,
                key = cacheKey,
                entry = CachedEntry(
                    value = members,
                    fetchedAtMs = now,
                    expiresAtMs = now + ttl,
                ),
                maxEntries = MAX_CAST_CACHE_ENTRIES,
                nowMs = now,
            )
            members
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            cached?.value ?: emptyList()
        }
    }

    private suspend fun resolveUniqueImdbId(
        detail: TitleDetail,
        cacheKey: LookupCacheKey,
        now: Long,
        nowYmd: Triple<Int, Int, Int>,
    ): String? {
        val cachedId = imdbIdCache[cacheKey]
        if (cachedId != null && now < cachedId.expiresAtMs) {
            return cachedId.value
        }
        val json = getJsonObject(searchUrl(detail.title, cacheKey.mediaType))
        val resolved = resolveUniqueCandidateFromSearch(
            metas = json.optJSONArray("metas"),
            mediaType = cacheKey.mediaType,
            targetNormalizedTitle = cacheKey.normalizedTitle,
            targetYear = cacheKey.year,
            nowYmd = nowYmd,
        )?.candidate?.imdbId
        val ttl = if (resolved != null) RATING_HIT_TTL_MS else RATING_MISS_TTL_MS
        putBounded(
            cache = imdbIdCache,
            key = cacheKey,
            entry = CachedEntry(
                value = resolved,
                fetchedAtMs = now,
                expiresAtMs = now + ttl,
            ),
            maxEntries = MAX_RATING_CACHE_ENTRIES,
            nowMs = now,
        )
        return resolved
    }

    private suspend fun resolveUniqueCandidateFromSearch(
        metas: JSONArray?,
        mediaType: String,
        targetNormalizedTitle: String,
        targetYear: Int,
        nowYmd: Triple<Int, Int, Int>,
    ): ResolvedCandidate? {
        val candidates = collectTitleTypeCandidates(
            metas = metas,
            mediaType = mediaType,
            targetNormalizedTitle = targetNormalizedTitle,
            nowYmd = nowYmd,
        )
        if (candidates.isEmpty()) return null

        val exactYearMatches = ArrayList<SearchCandidate>()
        val undatedCandidates = ArrayList<SearchCandidate>()
        for (candidate in candidates) {
            when {
                candidate.hasYearConflict -> return null
                candidate.yearInt == targetYear -> exactYearMatches.add(candidate)
                candidate.yearInt == null && !candidate.hasDateInfo -> undatedCandidates.add(candidate)
            }
        }

        // Multiple distinct entries already match exact title + start year -> ambiguous.
        if (exactYearMatches.size > 1) return null

        // Too many undated sparse candidates to verify unambiguity safely -> omit uncertain match.
        if (undatedCandidates.size > MAX_SPARSE_META_LOOKUPS) return null

        val verifiedById = LinkedHashMap<String, SearchCandidate>()
        for (match in exactYearMatches) {
            verifiedById[match.imdbId.lowercase(Locale.ROOT)] = match
        }
        val metaFetchedIds = HashSet<String>()

        for (candidate in undatedCandidates) {
            val idKey = candidate.imdbId.lowercase(Locale.ROOT)
            metaFetchedIds.add(idKey)
            val meta = getJsonObject(metaUrl(candidate.imdbId, mediaType)).optJSONObject("meta")
                ?: return null
            when (
                val outcome = evaluateMetaCandidate(
                    meta = meta,
                    expectedImdbId = candidate.imdbId,
                    mediaType = mediaType,
                    targetNormalizedTitle = targetNormalizedTitle,
                    targetYear = targetYear,
                    nowYmd = nowYmd,
                )
            ) {
                is MetaVerification.Matched -> {
                    verifiedById[idKey] = outcome.candidate.copy(
                        isAdult = candidate.isAdult || outcome.candidate.isAdult,
                    )
                }
                MetaVerification.RuledOut -> Unit
                MetaVerification.Uncertain -> return null
            }
        }

        // Require an unambiguous single distinct match for exact type + normalized title + start year.
        if (verifiedById.size != 1) return null
        val single = verifiedById.values.first()
        if (single.isAdult) return null
        return ResolvedCandidate(
            candidate = single,
            metaFetched = single.imdbId.lowercase(Locale.ROOT) in metaFetchedIds,
        )
    }

    private suspend fun resolveImdbRatingFromSearch(
        metas: JSONArray?,
        mediaType: String,
        targetNormalizedTitle: String,
        targetYear: Int,
        nowYmd: Triple<Int, Int, Int>,
    ): ResolvedRating {
        val resolved = resolveUniqueCandidateFromSearch(
            metas = metas,
            mediaType = mediaType,
            targetNormalizedTitle = targetNormalizedTitle,
            targetYear = targetYear,
            nowYmd = nowYmd,
        ) ?: return ResolvedRating(imdbId = null, imdbRating = null)
        val single = resolved.candidate
        if (single.imdbRating != null) {
            return ResolvedRating(imdbId = single.imdbId, imdbRating = single.imdbRating)
        }

        // Cinemeta search often returns only identity/releaseInfo without imdbRating.
        if (resolved.metaFetched) {
            return ResolvedRating(imdbId = single.imdbId, imdbRating = null)
        }
        val meta = getJsonObject(metaUrl(single.imdbId, mediaType)).optJSONObject("meta")
            ?: return ResolvedRating(imdbId = null, imdbRating = null)
        return when (
            val outcome = evaluateMetaCandidate(
                meta = meta,
                expectedImdbId = single.imdbId,
                mediaType = mediaType,
                targetNormalizedTitle = targetNormalizedTitle,
                targetYear = targetYear,
                nowYmd = nowYmd,
            )
        ) {
            is MetaVerification.Matched -> {
                if (single.isAdult || outcome.candidate.isAdult) {
                    ResolvedRating(imdbId = null, imdbRating = null)
                } else {
                    ResolvedRating(
                        imdbId = outcome.candidate.imdbId,
                        imdbRating = outcome.candidate.imdbRating,
                    )
                }
            }
            MetaVerification.RuledOut, MetaVerification.Uncertain -> {
                ResolvedRating(imdbId = null, imdbRating = null)
            }
        }
    }

    private suspend fun fetchTrending(
        genre: String?,
        nowMs: Long,
        forceRefresh: Boolean = false,
    ): List<DiscoveryMovie> {
        val items = fetchFeed(FeedCacheKey(CATALOG_TOP, genre, 0), nowMs, forceRefresh).getOrThrow()
        return deduplicateAndMerge(items).take(MAX_DISCOVERY_ITEMS)
    }

    private suspend fun fetchTopRated(
        genre: String?,
        nowMs: Long,
        forceRefresh: Boolean = false,
    ): List<DiscoveryMovie> = coroutineScope {
        val specs = listOf(
            FeedCacheKey(CATALOG_TOP, genre, 0),
            FeedCacheKey(CATALOG_TOP, genre, PAGE_STEP),
            FeedCacheKey(CATALOG_IMDB_RATING, genre, 0),
            FeedCacheKey(CATALOG_IMDB_RATING, genre, PAGE_STEP),
        )
        val results = specs.map { spec ->
            async { fetchFeed(spec, nowMs, forceRefresh) }
        }.awaitAll()

        val combined = ArrayList<DiscoveryMovie>()
        var succeeded = 0
        var firstError: Throwable? = null
        for (result in results) {
            result.fold(
                onSuccess = { list ->
                    succeeded++
                    combined.addAll(list)
                },
                onFailure = { err ->
                    if (err is CancellationException) throw err
                    if (firstError == null) firstError = err
                },
            )
        }
        if (succeeded == 0) {
            throw firstError ?: IOException("Cinemeta discovery feeds unavailable")
        }

        deduplicateAndMerge(combined)
            .filter { movie ->
                val score = movie.imdbRating
                score != null && score >= TOP_RATED_MIN_RATING
            }
            .withIndex()
            .sortedWith(
                compareByDescending<IndexedValue<DiscoveryMovie>> { it.value.imdbRating ?: 0.0 }
                    .thenBy { it.index },
            )
            .map { it.value }
            .take(MAX_DISCOVERY_ITEMS)
    }

    private suspend fun fetchFeed(
        key: FeedCacheKey,
        nowMs: Long,
        forceRefresh: Boolean = false,
    ): Result<List<DiscoveryMovie>> {
        val cached = feedCache[key]
        if (!forceRefresh && cached != null && nowMs < cached.expiresAtMs) {
            return Result.success(cached.value)
        }
        return try {
            val json = getJsonObject(catalogUrl(key.catalog, key.genre, key.skip))
            val nowYmd = currentUtcYmd(nowMs)
            val parsed = parseCatalogMetas(json.optJSONArray("metas"), nowYmd).filter { movie ->
                key.genre == null || movie.genres.any { it.equals(key.genre, ignoreCase = true) }
            }
            putBounded(
                cache = feedCache,
                key = key,
                entry = CachedEntry(
                    value = parsed,
                    fetchedAtMs = nowMs,
                    expiresAtMs = nowMs + DISCOVERY_TTL_MS,
                ),
                maxEntries = MAX_FEED_CACHE_ENTRIES,
                nowMs = nowMs,
            )
            Result.success(parsed)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    internal fun catalogUrl(catalog: String, genre: String?, skip: Int): String {
        val params = buildList {
            if (!genre.isNullOrBlank()) {
                add("genre=${pathSegmentEncode(genre)}")
            }
            if (skip > 0) {
                add("skip=$skip")
            }
        }
        return if (params.isEmpty()) {
            "$normalizedBaseUrl/catalog/movie/$catalog.json"
        } else {
            "$normalizedBaseUrl/catalog/movie/$catalog/${params.joinToString("&")}.json"
        }
    }

    internal fun searchUrl(query: String, mediaType: String = MEDIA_TYPE_MOVIE): String =
        "$normalizedBaseUrl/catalog/$mediaType/top/search=${pathSegmentEncode(query.trim())}.json"

    internal fun metaUrl(imdbId: String, mediaType: String = MEDIA_TYPE_MOVIE): String =
        "$normalizedBaseUrl/meta/$mediaType/$imdbId.json"

    internal fun wikidataCastUrl(imdbId: String): String {
        val query = buildCastSparqlQuery(imdbId)
        val base = normalizedWikidataUrl.toHttpUrlOrNull()
            ?: throw IOException("Invalid Wikidata SPARQL endpoint URL")
        return base.newBuilder()
            .addQueryParameter("format", "json")
            .addQueryParameter("query", query)
            .build()
            .toString()
    }

    private suspend fun getJsonObject(
        url: String,
        userAgent: String = USER_AGENT,
        accept: String = "application/json",
        label: String = "Cinemeta",
    ): JSONObject = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .header("Accept", accept)
            .header("User-Agent", userAgent)
            .get()
            .build()
        val call = httpClient.newCall(request)
        call.awaitResponse().use { response ->
            if (!response.isSuccessful) {
                throw NetMirrorException.Upstream(
                    response.code,
                    "$label request failed with HTTP ${response.code}",
                )
            }
            val text = readBoundedBody(response, label).trim()
            if (!text.startsWith("{")) {
                throw IOException("$label returned non-JSON payload")
            }
            try {
                JSONObject(text)
            } catch (e: JSONException) {
                throw IOException("$label returned invalid JSON", e)
            }
        }
    }

    private fun readBoundedBody(response: Response, label: String = "Cinemeta"): String {
        val body = response.body ?: return ""
        val input = body.byteStream()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > MAX_RESPONSE_BYTES) {
                throw IOException("$label response exceeded ${MAX_RESPONSE_BYTES / (1024 * 1024)} MiB limit")
            }
            out.write(buf, 0, n)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun <K, V> putBounded(
        cache: ConcurrentHashMap<K, CachedEntry<V>>,
        key: K,
        entry: CachedEntry<V>,
        maxEntries: Int,
        nowMs: Long,
    ) {
        if (cache.size >= maxEntries && !cache.containsKey(key)) {
            val iter = cache.entries.iterator()
            while (iter.hasNext()) {
                if (nowMs >= iter.next().value.expiresAtMs) {
                    iter.remove()
                }
            }
            if (cache.size >= maxEntries) {
                val oldestKey = cache.entries.minByOrNull { it.value.fetchedAtMs }?.key
                if (oldestKey != null) {
                    cache.remove(oldestKey)
                }
            }
        }
        cache[key] = entry
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://v3-cinemeta.strem.io"
        const val DEFAULT_WIKIDATA_SPARQL_URL = "https://query.wikidata.org/sparql"

        private const val CAST_SPARQL_RESOURCE = "cast.sparql"
        private const val IMDB_ID_PLACEHOLDER = "IMDB_ID"
        private const val WIKIDATA_PHOTO_WIDTH = "250"
        private const val SPARQL_JSON_ACCEPT = "application/sparql-results+json"
        internal const val WIKIDATA_USER_AGENT = "Miraal/1.0 (https://github.com/devxsaurav/mirror; Android)"

        private const val CATALOG_TOP = "top"
        private const val CATALOG_IMDB_RATING = "imdbRating"
        internal const val MEDIA_TYPE_MOVIE = "movie"
        internal const val MEDIA_TYPE_SERIES = "series"
        private const val PAGE_STEP = 48
        private const val MAX_DISCOVERY_ITEMS = 60
        private const val MAX_SPARSE_META_LOOKUPS = 4
        private const val TOP_RATED_MIN_RATING = 7.0
        private const val MIN_VALID_IMDB_RATING = 1.0
        private const val MAX_VALID_IMDB_RATING = 10.0

        internal const val DISCOVERY_TTL_MS = 30 * 60 * 1000L
        internal const val RATING_HIT_TTL_MS = 6 * 60 * 60 * 1000L
        internal const val RATING_MISS_TTL_MS = 30 * 60 * 1000L
        internal const val CAST_HIT_TTL_MS = 6 * 60 * 60 * 1000L
        internal const val CAST_MISS_TTL_MS = 30 * 60 * 1000L

        private const val MAX_MOVIES_CACHE_ENTRIES = 64
        private const val MAX_FEED_CACHE_ENTRIES = 128
        private const val MAX_RATING_CACHE_ENTRIES = 256
        private const val MAX_CAST_CACHE_ENTRIES = 256
        private const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024

        private const val USER_AGENT = "MirrorDiscovery/1.0"

        private val castSparqlTemplate: String by lazy {
            val stream = MovieDiscoveryClient::class.java.classLoader?.getResourceAsStream(CAST_SPARQL_RESOURCE)
                ?: MovieDiscoveryClient::class.java.getResourceAsStream("/$CAST_SPARQL_RESOURCE")
                ?: throw IOException("Missing $CAST_SPARQL_RESOURCE resource")
            stream.use { it.readBytes().toString(Charsets.UTF_8) }
        }

        private val imdbIdRe = Regex("""tt[0-9]{7,12}""")
        private val strictRatingRe = Regex(
            """^(?:imdb\s*:?\s*)?(?:[★⭐]\s*)?(\d{1,2}(?:\.\d{1,2})?)(?:\s*/\s*10(?:\.0)?)?(?:\s*[★⭐])?$""",
            RegexOption.IGNORE_CASE,
        )
        private val singleYearOrIsoRe = Regex("""^\s*(\d{4})(?:-\d{2}-\d{2}(?:[T\s].*)?)?\s*$""")
        private val yearRangeRe = Regex(
            """^\s*(\d{4})(?:\s*[-\u2013\u2014\u2212]\s*(?:(\d{4})|present|now|ongoing)?)?\s*$""",
            RegexOption.IGNORE_CASE,
        )
        private val isoDateRe = Regex("""^(\d{4})-(\d{2})-(\d{2})""")
        private val htmlTagRe = Regex("<[^>]*>")
        private val htmlEntityRe = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);")
        private val whitespaceRe = Regex("""\s+""")

        private val ADULT_GENRES = setOf(
            "adult",
            "porn",
            "pornography",
            "erotica",
            "erotic",
            "hentai",
            "x-rated",
            "xxx",
        )

        private val ADULT_CERTIFICATIONS = setOf(
            "nc-17",
            "nc17",
            "x",
            "xxx",
            "18x",
            "ao",
            "r18",
            "r18+",
            "adults only",
            "adult",
        )

        private val UNRELEASED_STATUSES = setOf(
            "upcoming",
            "unreleased",
            "in production",
            "post production",
            "planned",
            "rumored",
            "announced",
        )

        internal fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()

        internal fun canonicalGenre(raw: String?): String? {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty() || trimmed.equals("all", ignoreCase = true)) return null
            return MovieDiscovery.genres.firstOrNull { it.equals(trimmed, ignoreCase = true) } ?: trimmed
        }

        internal fun isAdultGenre(raw: String?): Boolean {
            val lower = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return lower in ADULT_GENRES
        }

        internal fun normalizeImdbRating(raw: Any?): Double? {
            if (raw == null || raw === JSONObject.NULL) return null
            val parsed = when (raw) {
                is Number -> raw.toDouble()
                is String -> {
                    val trimmed = raw.trim()
                    if (trimmed.isEmpty()) return null
                    val match = strictRatingRe.matchEntire(trimmed) ?: return null
                    match.groupValues[1].toDoubleOrNull() ?: return null
                }
                else -> return null
            }
            if (!parsed.isFinite() || parsed < MIN_VALID_IMDB_RATING || parsed > MAX_VALID_IMDB_RATING) {
                return null
            }
            return round(parsed * 10.0) / 10.0
        }

        internal fun normalizeTitle(raw: String): String {
            val plain = plainText(raw)
            if (plain.isEmpty()) return ""
            val decomposed = Normalizer.normalize(plain, Normalizer.Form.NFD)
            val sb = StringBuilder(decomposed.length)
            var lastWasSpace = true
            for (ch in decomposed) {
                when {
                    Character.getType(ch) == Character.NON_SPACING_MARK.toInt() -> continue
                    ch == '\'' || ch == '\u2019' || ch == '\u2018' || ch == '`' -> continue
                    ch == '&' -> {
                        if (!lastWasSpace) sb.append(' ')
                        sb.append("and")
                        sb.append(' ')
                        lastWasSpace = true
                    }
                    Character.isLetterOrDigit(ch) -> {
                        sb.append(ch.lowercaseChar())
                        lastWasSpace = false
                    }
                    else -> {
                        if (!lastWasSpace) {
                            sb.append(' ')
                            lastWasSpace = true
                        }
                    }
                }
            }
            return sb.toString().trim()
        }

        internal fun mediaTypeFor(detail: TitleDetail): String =
            if (detail.isSeries) MEDIA_TYPE_SERIES else MEDIA_TYPE_MOVIE

        internal fun parseYearInt(raw: String?, allowRange: Boolean = false): Int? {
            if (raw.isNullOrBlank()) return null
            val trimmed = raw.trim()
            singleYearOrIsoRe.matchEntire(trimmed)?.let { match ->
                val year = match.groupValues[1].toIntOrNull() ?: return null
                return year.takeIf { it in 1888..2100 }
            }
            if (!allowRange) return null
            val match = yearRangeRe.matchEntire(trimmed) ?: return null
            val startYear = match.groupValues[1].toIntOrNull() ?: return null
            if (startYear !in 1888..2100) return null
            val endRaw = match.groupValues[2]
            if (endRaw.isNotEmpty()) {
                val endYear = endRaw.toIntOrNull() ?: return null
                if (endYear !in 1888..2100 || endYear < startYear) return null
            }
            return startYear
        }

        private fun extractStartYear(obj: JSONObject, isSeries: Boolean): Int? {
            val yearRaw = looseString(obj, "year")
            val releaseInfoRaw = looseString(obj, "releaseInfo")
            val yearParsed = parseYearInt(yearRaw, allowRange = isSeries)
            val releaseInfoParsed = parseYearInt(releaseInfoRaw, allowRange = isSeries)
            if (yearParsed != null && releaseInfoParsed != null && yearParsed != releaseInfoParsed) {
                return null
            }
            if (yearParsed != null) return yearParsed
            if (releaseInfoParsed != null) return releaseInfoParsed
            if (yearRaw.isEmpty() && releaseInfoRaw.isEmpty()) {
                return parseYearInt(looseString(obj, "released"), allowRange = false)
            }
            return null
        }

        internal fun currentUtcYmd(nowMs: Long): Triple<Int, Int, Int> {
            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
            cal.timeInMillis = nowMs
            return Triple(
                cal.get(Calendar.YEAR),
                cal.get(Calendar.MONTH) + 1,
                cal.get(Calendar.DAY_OF_MONTH),
            )
        }

        private fun isFutureIsoDate(raw: String, nowYmd: Triple<Int, Int, Int>): Boolean {
            if (raw.isEmpty()) return false
            val match = isoDateRe.find(raw) ?: return false
            val y = match.groupValues[1].toIntOrNull() ?: return false
            val m = match.groupValues[2].toIntOrNull() ?: return false
            val d = match.groupValues[3].toIntOrNull() ?: return false
            val (ny, nm, nd) = nowYmd
            return y > ny || (y == ny && (m > nm || (m == nm && d > nd)))
        }

        private fun isAdultItem(obj: JSONObject, genres: List<String>): Boolean {
            if (obj.optBoolean("adult", false)) return true
            val adultStr = looseString(obj, "adult").lowercase(Locale.ROOT)
            if (adultStr == "true" || adultStr == "1" || adultStr == "yes") return true
            if (genres.any { isAdultGenre(it) }) return true
            for (certKey in listOf("certification", "rated", "mpaa", "ageRating")) {
                val cert = looseString(obj, certKey).lowercase(Locale.ROOT)
                if (cert in ADULT_CERTIFICATIONS) return true
            }
            return false
        }

        private fun parseCatalogMetas(
            arr: JSONArray?,
            nowYmd: Triple<Int, Int, Int>,
        ): List<DiscoveryMovie> {
            if (arr == null) return emptyList()
            val out = ArrayList<DiscoveryMovie>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val movie = parseDiscoveryMovie(obj, nowYmd) ?: continue
                out.add(movie)
            }
            return out
        }

        private fun parseDiscoveryMovie(
            obj: JSONObject,
            nowYmd: Triple<Int, Int, Int>,
        ): DiscoveryMovie? {
            val type = looseString(obj, "type")
            if (type.isNotEmpty() && !type.equals("movie", ignoreCase = true)) return null

            val imdbId = looseString(obj, "imdb_id").ifEmpty { looseString(obj, "id") }
            val title = plainText(looseString(obj, "name").ifEmpty { looseString(obj, "title") })
            if (!imdbIdRe.matches(imdbId) || title.isEmpty()) return null

            val genres = parseGenres(obj)
            if (isAdultItem(obj, genres)) return null

            val status = looseString(obj, "status").lowercase(Locale.ROOT)
            if (status in UNRELEASED_STATUSES) return null

            val releasedRaw = looseString(obj, "released")
            if (isFutureIsoDate(releasedRaw, nowYmd)) return null

            val imdbRating = normalizeImdbRating(obj.opt("imdbRating"))
            val rawYear = looseString(obj, "year").ifEmpty { looseString(obj, "releaseInfo") }
            val yearInt = parseYearInt(rawYear)

            // Exclude future years, current-year unrated hype entries, and undated unrated stubs.
            val currentYear = nowYmd.first
            when {
                yearInt != null && yearInt > currentYear -> return null
                yearInt != null && yearInt == currentYear && imdbRating == null -> return null
                yearInt == null && imdbRating == null -> return null
            }

            val poster = sanitizeHttpUrl(looseString(obj, "poster"))
            val overview = plainText(
                looseString(obj, "description").ifEmpty { looseString(obj, "overview") },
            )

            return DiscoveryMovie(
                imdbId = imdbId,
                title = title,
                year = yearInt?.toString().orEmpty(),
                poster = poster,
                genres = genres,
                imdbRating = imdbRating,
                overview = overview,
            )
        }

        private fun collectTitleTypeCandidates(
            metas: JSONArray?,
            mediaType: String,
            targetNormalizedTitle: String,
            nowYmd: Triple<Int, Int, Int>,
        ): List<SearchCandidate> {
            if (metas == null) return emptyList()
            val isSeries = mediaType == MEDIA_TYPE_SERIES
            val matchedById = LinkedHashMap<String, SearchCandidate>()
            for (i in 0 until metas.length()) {
                val obj = metas.optJSONObject(i) ?: continue
                val type = looseString(obj, "type")
                if (type.isNotEmpty() && !type.equals(mediaType, ignoreCase = true)) continue

                val imdbId = looseString(obj, "imdb_id").ifEmpty { looseString(obj, "id") }
                val title = plainText(looseString(obj, "name").ifEmpty { looseString(obj, "title") })
                if (!imdbIdRe.matches(imdbId) || title.isEmpty()) continue
                if (normalizeTitle(title) != targetNormalizedTitle) continue

                val status = looseString(obj, "status").lowercase(Locale.ROOT)
                if (status in UNRELEASED_STATUSES) continue
                val releasedRaw = looseString(obj, "released")
                if (isFutureIsoDate(releasedRaw, nowYmd)) continue

                val yearRaw = looseString(obj, "year")
                val releaseInfoRaw = looseString(obj, "releaseInfo")
                val hasDateInfo = yearRaw.isNotEmpty() || releaseInfoRaw.isNotEmpty() || releasedRaw.isNotEmpty()
                val yearInt = extractStartYear(obj, isSeries)

                val genres = parseGenres(obj)
                val adult = isAdultItem(obj, genres)
                val rating = normalizeImdbRating(obj.opt("imdbRating"))
                val key = imdbId.lowercase(Locale.ROOT)
                val existing = matchedById[key]
                if (existing == null) {
                    matchedById[key] = SearchCandidate(
                        imdbId = imdbId,
                        title = title,
                        yearInt = yearInt,
                        hasDateInfo = hasDateInfo,
                        hasYearConflict = false,
                        imdbRating = rating,
                        isAdult = adult,
                    )
                } else {
                    val conflict = existing.hasYearConflict ||
                        (existing.yearInt != null && yearInt != null && existing.yearInt != yearInt)
                    matchedById[key] = existing.copy(
                        yearInt = existing.yearInt ?: yearInt,
                        hasDateInfo = existing.hasDateInfo || hasDateInfo,
                        hasYearConflict = conflict,
                        imdbRating = existing.imdbRating ?: rating,
                        isAdult = existing.isAdult || adult,
                    )
                }
            }
            return matchedById.values.toList()
        }

        private fun evaluateMetaCandidate(
            meta: JSONObject,
            expectedImdbId: String,
            mediaType: String,
            targetNormalizedTitle: String,
            targetYear: Int,
            nowYmd: Triple<Int, Int, Int>,
        ): MetaVerification {
            val isSeries = mediaType == MEDIA_TYPE_SERIES
            val type = looseString(meta, "type")
            if (type.isEmpty()) return MetaVerification.Uncertain
            if (!type.equals(mediaType, ignoreCase = true)) return MetaVerification.RuledOut

            val imdbId = looseString(meta, "imdb_id").ifEmpty { looseString(meta, "id") }
            if (!imdbIdRe.matches(imdbId) || !imdbId.equals(expectedImdbId, ignoreCase = true)) {
                return MetaVerification.Uncertain
            }

            val title = plainText(looseString(meta, "name").ifEmpty { looseString(meta, "title") })
            if (title.isEmpty()) return MetaVerification.Uncertain
            if (normalizeTitle(title) != targetNormalizedTitle) return MetaVerification.RuledOut

            val status = looseString(meta, "status").lowercase(Locale.ROOT)
            if (status in UNRELEASED_STATUSES) return MetaVerification.RuledOut
            if (isFutureIsoDate(looseString(meta, "released"), nowYmd)) return MetaVerification.RuledOut

            val yearInt = extractStartYear(meta, isSeries) ?: return MetaVerification.Uncertain
            if (yearInt != targetYear) return MetaVerification.RuledOut

            val genres = parseGenres(meta)
            val adult = isAdultItem(meta, genres)
            val rating = normalizeImdbRating(meta.opt("imdbRating"))
            return MetaVerification.Matched(
                SearchCandidate(
                    imdbId = imdbId,
                    title = title,
                    yearInt = yearInt,
                    hasDateInfo = true,
                    hasYearConflict = false,
                    imdbRating = rating,
                    isAdult = adult,
                ),
            )
        }

        private fun deduplicateAndMerge(movies: List<DiscoveryMovie>): List<DiscoveryMovie> {
            val byId = LinkedHashMap<String, DiscoveryMovie>(movies.size)
            for (movie in movies) {
                val key = movie.imdbId.trim().lowercase(Locale.ROOT)
                val existing = byId[key]
                if (existing == null) {
                    byId[key] = movie
                } else {
                    byId[key] = existing.copy(
                        year = existing.year.ifEmpty { movie.year },
                        poster = existing.poster.ifEmpty { movie.poster },
                        genres = existing.genres.ifEmpty { movie.genres },
                        imdbRating = existing.imdbRating ?: movie.imdbRating,
                        overview = existing.overview.ifEmpty { movie.overview },
                    )
                }
            }
            return byId.values.toList()
        }

        private fun parseGenres(obj: JSONObject): List<String> {
            val rawVal = obj.opt("genres").takeUnless { it == null || it === JSONObject.NULL }
                ?: obj.opt("genre").takeUnless { it == null || it === JSONObject.NULL }
                ?: return emptyList()
            val seen = LinkedHashSet<String>()
            val result = ArrayList<String>()
            fun addClean(item: String) {
                val trimmed = item.trim()
                if (trimmed.isNotEmpty() && seen.add(trimmed.lowercase(Locale.ROOT))) {
                    result.add(trimmed)
                }
            }
            when (rawVal) {
                is JSONArray -> {
                    for (i in 0 until rawVal.length()) {
                        val v = rawVal.opt(i)
                        if (v != null && v !== JSONObject.NULL) {
                            addClean(v.toString())
                        }
                    }
                }
                is String -> {
                    for (part in rawVal.split(",")) {
                        addClean(part)
                    }
                }
            }
            return result
        }

        internal fun buildCastSparqlQuery(
            imdbId: String,
            template: String = castSparqlTemplate,
        ): String {
            require(imdbIdRe.matches(imdbId)) { "Invalid IMDb id" }
            return template.replace(IMDB_ID_PLACEHOLDER, imdbId)
        }

        internal fun normalizeWikimediaPhotoUrl(raw: String?): String? {
            val sanitized = sanitizeHttpUrl(raw.orEmpty())
            if (sanitized.isEmpty()) return null
            val parsed = sanitized.toHttpUrlOrNull() ?: return null
            val isCommonsFilePath = parsed.host.equals("commons.wikimedia.org", ignoreCase = true) &&
                parsed.encodedPath.startsWith("/wiki/Special:FilePath/", ignoreCase = true)
            if (!isCommonsFilePath) return null
            val builder = parsed.newBuilder().scheme("https")
            if (parsed.queryParameter("width") == null) {
                builder.addQueryParameter("width", WIKIDATA_PHOTO_WIDTH)
            }
            return builder.build().toString()
        }

        internal fun parseCastBindings(json: JSONObject): List<CastMember> {
            val bindings = json.optJSONObject("results")?.optJSONArray("bindings")
                ?: return emptyList()
            val byActor = LinkedHashMap<String, CastMember>(bindings.length())
            for (i in 0 until bindings.length()) {
                val row = bindings.optJSONObject(i) ?: continue
                val actorUri = sparqlBindingValue(row, "actor") ?: continue
                val name = sparqlBindingValue(row, "actorLabel") ?: continue
                if (name == actorUri.substringAfterLast("/")) continue
                val photo = normalizeWikimediaPhotoUrl(sparqlBindingValue(row, "photo"))
                val character = sparqlBindingValue(row, "role")
                val existing = byActor[actorUri]
                if (existing == null) {
                    byActor[actorUri] = CastMember(
                        name = name,
                        photo = photo,
                        character = character,
                    )
                } else if (existing.photo == null && photo != null || existing.character == null && character != null) {
                    byActor[actorUri] = existing.copy(
                        photo = existing.photo ?: photo,
                        character = existing.character ?: character,
                    )
                }
            }
            return byActor.values.toList()
        }

        private fun sparqlBindingValue(obj: JSONObject, key: String): String? {
            val value = obj.optJSONObject(key)?.let { looseString(it, "value") }.orEmpty()
            return value.ifEmpty { null }
        }

        private fun sanitizeHttpUrl(raw: String): String {
            if (raw.isBlank()) return ""
            val parsed = raw.trim().toHttpUrlOrNull() ?: return ""
            val valid = (parsed.scheme == "https" || parsed.scheme == "http") &&
                parsed.host.isNotBlank() &&
                parsed.username.isEmpty() &&
                parsed.password.isEmpty()
            return if (valid) raw.trim() else ""
        }

        private fun pathSegmentEncode(value: String): String =
            URLEncoder.encode(value, "UTF-8").replace("+", "%20")

        private fun looseString(obj: JSONObject, key: String): String {
            if (!obj.has(key) || obj.isNull(key)) return ""
            val v = obj.opt(key) ?: return ""
            if (v === JSONObject.NULL) return ""
            return v.toString().trim()
        }

        private fun plainText(raw: String): String {
            if (raw.isBlank()) return ""
            val noTags = htmlTagRe.replace(raw, " ")
            val unescaped = if (noTags.contains('&')) {
                htmlEntityRe.replace(noTags) { m ->
                    val token = m.groupValues[1]
                    when {
                        token.startsWith("#x", ignoreCase = true) -> {
                            val cp = token.substring(2).toIntOrNull(16)
                            if (cp != null && Character.isValidCodePoint(cp)) {
                                String(Character.toChars(cp))
                            } else {
                                m.value
                            }
                        }
                        token.startsWith("#") -> {
                            val cp = token.substring(1).toIntOrNull()
                            if (cp != null && Character.isValidCodePoint(cp)) {
                                String(Character.toChars(cp))
                            } else {
                                m.value
                            }
                        }
                        else -> when (token.lowercase(Locale.ROOT)) {
                            "amp" -> "&"
                            "lt" -> "<"
                            "gt" -> ">"
                            "quot" -> "\""
                            "apos" -> "'"
                            "nbsp" -> " "
                            else -> m.value
                        }
                    }
                }
            } else {
                noTags
            }
            return whitespaceRe.replace(unescaped, " ").trim()
        }
    }
}

private suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(
        object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) {
                    cont.resume(response)
                } else {
                    response.close()
                }
            }
        },
    )
}
