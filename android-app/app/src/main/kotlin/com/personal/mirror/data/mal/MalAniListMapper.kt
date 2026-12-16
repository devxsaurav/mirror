package com.personal.mirror.data.mal

import com.personal.mirror.data.anime.AnimeConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.ceil

/**
 * Keyless AniList GraphQL client that maps MyAnimeList anime IDs to canonical AniList IDs
 * using batched `idMal_in` queries (`perPage: 50`) while respecting AniList rate-limit headers
 * (`Retry-After`, `X-RateLimit-Remaining`, `X-RateLimit-Reset`, `X-RateLimit-Limit`).
 *
 * Never logs personal info or list contents.
 */
class MalAniListMapper(
    baseHttpClient: OkHttpClient,
    private val endpointUrl: String = AnimeConfig.DEFAULT_ANILIST_URL,
    private val batchSize: Int = DEFAULT_BATCH_SIZE,
    private val minBatchIntervalMs: Long = DEFAULT_MIN_BATCH_INTERVAL_MS,
    private val maxRateLimitWaitMs: Long = DEFAULT_MAX_RATE_LIMIT_WAIT_MS,
    private val maxRateLimitRetries: Int = DEFAULT_MAX_RATE_LIMIT_RETRIES,
    private val maxTransientRetries: Int = DEFAULT_MAX_TRANSIENT_RETRIES,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val delayFn: suspend (Long) -> Unit = { delay(it) },
) {
    private val httpClient: OkHttpClient = baseHttpClient.newBuilder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .build()

    private data class RawHttpResult(
        val code: Int,
        val body: String,
        val retryAfterSec: Int?,
        val rateLimitLimit: Int?,
        val rateLimitRemaining: Int?,
        val rateLimitResetSec: Long?,
    )

    private sealed class BatchFetchOutcome {
        data class Success(val matches: List<AniListMalMatch>) : BatchFetchOutcome()
        data object Failed : BatchFetchOutcome()
    }

    /**
     * Maps the supplied [entries] to AniList metadata in batches of up to [batchSize].
     * Partial batch failures are preserved as retryable [MalSkippedItem] entries so succeeded
     * batches are never lost.
     */
    suspend fun mapEntries(
        entries: List<MalExportEntry>,
        onProgress: (MalMappingProgress) -> Unit = {},
    ): MalMappingResult {
        if (entries.isEmpty()) {
            return MalMappingResult(matchedByMalId = emptyMap(), skipped = emptyList())
        }

        val uniqueEntries = LinkedHashMap<Int, MalExportEntry>(entries.size)
        for (entry in entries) {
            if (entry.malId > 0 && !uniqueEntries.containsKey(entry.malId)) {
                uniqueEntries[entry.malId] = entry
            }
        }
        val orderedEntries = uniqueEntries.values.toList()
        val batches = orderedEntries.chunked(batchSize.coerceIn(1, MAX_PER_PAGE))
        val matched = LinkedHashMap<Int, AniListMalMatch>(orderedEntries.size)
        val skipped = mutableListOf<MalSkippedItem>()

        var dynamicIntervalMs = minBatchIntervalMs.coerceAtLeast(0L)
        var nextAllowedAtMs = 0L
        var processed = 0

        batches.forEachIndexed { batchIndex, batchEntries ->
            val currentBatch = batchIndex + 1
            onProgress(
                MalMappingProgress(
                    processedCount = processed,
                    totalCount = orderedEntries.size,
                    currentBatch = currentBatch,
                    totalBatches = batches.size,
                    rateLimitWaitSeconds = 0,
                ),
            )

            val outcome = fetchBatchWithPagination(
                malIds = batchEntries.map { it.malId },
                getNextAllowedAtMs = { nextAllowedAtMs },
                setNextAllowedAtMs = { nextAllowedAtMs = it },
                getDynamicIntervalMs = { dynamicIntervalMs },
                setDynamicIntervalMs = { dynamicIntervalMs = it },
                onRateLimitWait = { waitSec ->
                    onProgress(
                        MalMappingProgress(
                            processedCount = processed,
                            totalCount = orderedEntries.size,
                            currentBatch = currentBatch,
                            totalBatches = batches.size,
                            rateLimitWaitSeconds = waitSec,
                        ),
                    )
                },
            )

            when (outcome) {
                is BatchFetchOutcome.Success -> {
                    val batchByMalId = HashMap<Int, AniListMalMatch>(outcome.matches.size)
                    for (m in outcome.matches) {
                        if (m.malId > 0 && m.anilistId > 0 && !batchByMalId.containsKey(m.malId)) {
                            batchByMalId[m.malId] = m
                        }
                    }
                    for (entry in batchEntries) {
                        val hit = batchByMalId[entry.malId]
                        if (hit != null) {
                            matched[entry.malId] = hit
                        } else {
                            skipped.add(MalSkippedItem(entry = entry, reason = MalSkipReason.NOT_FOUND_ON_ANILIST))
                        }
                    }
                }
                BatchFetchOutcome.Failed -> {
                    for (entry in batchEntries) {
                        skipped.add(MalSkippedItem(entry = entry, reason = MalSkipReason.LOOKUP_FAILED))
                    }
                }
            }

            processed += batchEntries.size
            onProgress(
                MalMappingProgress(
                    processedCount = processed,
                    totalCount = orderedEntries.size,
                    currentBatch = currentBatch,
                    totalBatches = batches.size,
                    rateLimitWaitSeconds = 0,
                ),
            )
        }

        return MalMappingResult(matchedByMalId = matched, skipped = skipped)
    }

    private suspend fun fetchBatchWithPagination(
        malIds: List<Int>,
        getNextAllowedAtMs: () -> Long,
        setNextAllowedAtMs: (Long) -> Unit,
        getDynamicIntervalMs: () -> Long,
        setDynamicIntervalMs: (Long) -> Unit,
        onRateLimitWait: (Int) -> Unit,
    ): BatchFetchOutcome {
        val collected = mutableListOf<AniListMalMatch>()
        var page = 1
        while (page <= MAX_PAGES_PER_BATCH) {
            val pageData = executeGraphQlPageWithRetry(
                malIds = malIds,
                page = page,
                getNextAllowedAtMs = getNextAllowedAtMs,
                setNextAllowedAtMs = setNextAllowedAtMs,
                getDynamicIntervalMs = getDynamicIntervalMs,
                setDynamicIntervalMs = setDynamicIntervalMs,
                onRateLimitWait = onRateLimitWait,
            ) ?: return BatchFetchOutcome.Failed

            val pageObj = pageData.optJSONObject("Page")
            val mediaArr = pageObj?.optJSONArray("media")
            collected.addAll(parseMatchArray(mediaArr))

            val hasNextPage = pageObj?.optJSONObject("pageInfo")?.optBoolean("hasNextPage", false) == true
            if (!hasNextPage) break
            page++
        }
        return BatchFetchOutcome.Success(collected)
    }

    private suspend fun executeGraphQlPageWithRetry(
        malIds: List<Int>,
        page: Int,
        getNextAllowedAtMs: () -> Long,
        setNextAllowedAtMs: (Long) -> Unit,
        getDynamicIntervalMs: () -> Long,
        setDynamicIntervalMs: (Long) -> Unit,
        onRateLimitWait: (Int) -> Unit,
    ): JSONObject? {
        val idsArray = JSONArray()
        for (id in malIds) {
            idsArray.put(id)
        }
        val payload = JSONObject()
            .put("query", BATCH_QUERY)
            .put(
                "variables",
                JSONObject()
                    .put("ids", idsArray)
                    .put("page", page),
            )
            .toString()

        var rateLimitAttempt = 0
        var transientAttempt = 0

        while (true) {
            val now = clockMs()
            val waitBeforeRequest = getNextAllowedAtMs() - now
            if (waitBeforeRequest > 0L) {
                if (waitBeforeRequest >= 1_000L) {
                    onRateLimitWait(ceil(waitBeforeRequest / 1000.0).toInt().coerceAtLeast(1))
                }
                delayFn(waitBeforeRequest)
            }

            val raw = try {
                postJson(payload)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: IOException) {
                if (transientAttempt < maxTransientRetries) {
                    val backoff = (1_000L shl transientAttempt).coerceAtMost(maxRateLimitWaitMs)
                    transientAttempt++
                    delayFn(backoff)
                    continue
                }
                return null
            }

            updatePacingFromHeaders(
                raw = raw,
                setNextAllowedAtMs = setNextAllowedAtMs,
                getDynamicIntervalMs = getDynamicIntervalMs,
                setDynamicIntervalMs = setDynamicIntervalMs,
            )

            if (raw.code == 429) {
                if (rateLimitAttempt >= maxRateLimitRetries) {
                    return null
                }
                val waitMs = computeRateLimitWaitMs(raw, rateLimitAttempt)
                rateLimitAttempt++
                onRateLimitWait(ceil(waitMs / 1000.0).toInt().coerceAtLeast(1))
                setNextAllowedAtMs(clockMs() + waitMs)
                continue
            }

            if (raw.code in 500..599) {
                if (transientAttempt >= maxTransientRetries) {
                    return null
                }
                val backoff = (1_000L shl transientAttempt).coerceAtMost(maxRateLimitWaitMs)
                transientAttempt++
                delayFn(backoff)
                continue
            }

            if (raw.code !in 200..299) {
                return null
            }

            val envelope = runCatching { JSONObject(raw.body) }.getOrNull() ?: return null
            val errors = envelope.optJSONArray("errors")
            if (errors != null && errors.length() > 0) {
                val firstErr = errors.optJSONObject(0)
                val status = firstErr?.optInt("status", 0) ?: 0
                val msg = optCleanString(firstErr, "message").lowercase()
                if (status == 429 || msg.contains("too many requests") || msg.contains("rate limit")) {
                    if (rateLimitAttempt >= maxRateLimitRetries) return null
                    val waitMs = computeRateLimitWaitMs(raw, rateLimitAttempt)
                    rateLimitAttempt++
                    onRateLimitWait(ceil(waitMs / 1000.0).toInt().coerceAtLeast(1))
                    setNextAllowedAtMs(clockMs() + waitMs)
                    continue
                }
                return null
            }

            return envelope.optJSONObject("data")
        }
    }

    private fun updatePacingFromHeaders(
        raw: RawHttpResult,
        setNextAllowedAtMs: (Long) -> Unit,
        getDynamicIntervalMs: () -> Long,
        setDynamicIntervalMs: (Long) -> Unit,
    ) {
        val now = clockMs()
        val limit = raw.rateLimitLimit
        if (limit != null && limit > 0) {
            val safePerReq = ceil(60_000.0 / limit.toDouble()).toLong() + 150L
            val tuned = safePerReq.coerceIn(minBatchIntervalMs.coerceAtLeast(0L), 2_500L)
            if (tuned > getDynamicIntervalMs()) {
                setDynamicIntervalMs(tuned)
            }
        }

        val remaining = raw.rateLimitRemaining
        if (remaining != null && remaining <= PROACTIVE_REMAINING_THRESHOLD) {
            val resetMs = raw.rateLimitResetSec?.let { resetEpochSec ->
                (resetEpochSec * 1000L) - now + 500L
            }
            val pauseMs = when {
                resetMs != null && resetMs > 0L -> resetMs.coerceIn(1_000L, maxRateLimitWaitMs)
                else -> 2_500L.coerceAtMost(maxRateLimitWaitMs)
            }
            setNextAllowedAtMs(now + pauseMs)
        } else {
            val interval = getDynamicIntervalMs()
            if (interval > 0L) {
                setNextAllowedAtMs(now + interval)
            }
        }
    }

    private fun computeRateLimitWaitMs(raw: RawHttpResult, attempt: Int): Long {
        val retryAfter = raw.retryAfterSec
        if (retryAfter != null && retryAfter > 0) {
            return (retryAfter * 1000L).coerceIn(1_000L, maxRateLimitWaitMs)
        }
        val resetSec = raw.rateLimitResetSec
        if (resetSec != null) {
            val untilReset = (resetSec * 1000L) - clockMs() + 500L
            if (untilReset > 0L) {
                return untilReset.coerceIn(1_000L, maxRateLimitWaitMs)
            }
        }
        return (2_000L shl attempt).coerceIn(1_000L, maxRateLimitWaitMs)
    }

    private suspend fun postJson(jsonBody: String): RawHttpResult = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(endpointUrl)
            .header("User-Agent", AnimeConfig.BROWSER_USER_AGENT)
            .header("Accept", "application/json")
            .post(jsonBody.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val call = httpClient.newCall(request)
        call.awaitResponse().use { resp ->
            val text = readBoundedBody(resp)
            RawHttpResult(
                code = resp.code,
                body = text,
                retryAfterSec = resp.header("Retry-After")?.trim()?.toIntOrNull(),
                rateLimitLimit = resp.header("X-RateLimit-Limit")?.trim()?.toIntOrNull(),
                rateLimitRemaining = resp.header("X-RateLimit-Remaining")?.trim()?.toIntOrNull(),
                rateLimitResetSec = resp.header("X-RateLimit-Reset")?.trim()?.toLongOrNull(),
            )
        }
    }

    private fun readBoundedBody(resp: Response): String {
        val body = resp.body ?: return ""
        val input = body.byteStream()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > MAX_RESPONSE_BYTES) {
                throw IOException("AniList response exceeded size cap")
            }
            out.write(buf, 0, n)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    companion object {
        const val DEFAULT_BATCH_SIZE = 50
        const val MAX_PER_PAGE = 50
        const val MAX_PAGES_PER_BATCH = 3
        const val DEFAULT_MIN_BATCH_INTERVAL_MS = 700L
        const val DEFAULT_MAX_RATE_LIMIT_WAIT_MS = 65_000L
        const val DEFAULT_MAX_RATE_LIMIT_RETRIES = 3
        const val DEFAULT_MAX_TRANSIENT_RETRIES = 2
        const val PROACTIVE_REMAINING_THRESHOLD = 2
        const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024 // 4 MiB

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        const val BATCH_QUERY =
            "query(\$ids:[Int],\$page:Int){" +
                "Page(page:\$page,perPage:50){" +
                "pageInfo{hasNextPage}" +
                "media(idMal_in:\$ids,type:ANIME,isAdult:false){" +
                "id idMal " +
                "title{english romaji native} " +
                "coverImage{large} bannerImage " +
                "format episodes averageScore " +
                "startDate{year}" +
                "}}}"

        internal fun parseMatchArray(arr: JSONArray?): List<AniListMalMatch> {
            if (arr == null) return emptyList()
            return buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optInt("id", 0)
                    val idMal = obj.optInt("idMal", 0)
                    if (id <= 0 || idMal <= 0) continue
                    val titleObj = obj.optJSONObject("title")
                    val coverObj = obj.optJSONObject("coverImage")
                    val startObj = obj.optJSONObject("startDate")
                    val displayTitle = optCleanString(titleObj, "english")
                        .ifBlank { optCleanString(titleObj, "romaji") }
                        .ifBlank { optCleanString(titleObj, "native") }
                    val year = startObj?.optInt("year", 0)?.takeIf { it > 0 }?.toString().orEmpty()
                    add(
                        AniListMalMatch(
                            anilistId = id,
                            malId = idMal,
                            title = displayTitle,
                            coverImage = optCleanString(coverObj, "large"),
                            bannerImage = optCleanString(obj, "bannerImage"),
                            format = optCleanString(obj, "format"),
                            episodes = obj.optInt("episodes", 0).coerceAtLeast(0),
                            averageScore = obj.optInt("averageScore", 0).coerceAtLeast(0),
                            year = year,
                        ),
                    )
                }
            }
        }

        private fun optCleanString(obj: JSONObject?, key: String): String {
            if (obj == null || !obj.has(key) || obj.isNull(key)) return ""
            val v = obj.opt(key) ?: return ""
            if (v === JSONObject.NULL) return ""
            return v.toString().trim()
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
