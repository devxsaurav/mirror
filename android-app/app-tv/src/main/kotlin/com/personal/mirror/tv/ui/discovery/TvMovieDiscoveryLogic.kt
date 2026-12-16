package com.personal.mirror.tv.ui.discovery

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.SearchItem
import com.personal.mirror.data.api.TitleDetail
import com.personal.mirror.data.api.UnifiedSearchResult
import com.personal.mirror.data.discovery.DiscoveryMode
import com.personal.mirror.data.discovery.DiscoveryMovie
import com.personal.mirror.data.discovery.ExploreDiscoveryLogic
import com.personal.mirror.data.discovery.ExploreShelfSpec
import java.io.IOException
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

data class TvDiscoveryQueryKey(
    val mode: DiscoveryMode,
    val genre: String?,
)

enum class TvDiscoveryMatchConfidence {
    EXACT,
    RELATED,
}

data class TvDiscoveryMatchCandidate(
    val item: SearchItem,
    val confidence: TvDiscoveryMatchConfidence,
    val yearMatched: Boolean = false,
    val yearConflicted: Boolean = false,
)

sealed interface TvDiscoverySearchOutcome {
    data class SingleExact(
        val primary: TvDiscoveryMatchCandidate,
        val others: List<TvDiscoveryMatchCandidate>,
        val failedOtts: Set<Ott>,
    ) : TvDiscoverySearchOutcome

    data class Ambiguous(
        val candidates: List<TvDiscoveryMatchCandidate>,
        val hasExactMatches: Boolean,
        val failedOtts: Set<Ott>,
    ) : TvDiscoverySearchOutcome

    data class Empty(
        val failedOtts: Set<Ott>,
    ) : TvDiscoverySearchOutcome

    data class Error(
        val message: String,
        val isOffline: Boolean,
    ) : TvDiscoverySearchOutcome
}

class TvDiscoveryRequestGate {
    private var seq: Long = 0L

    fun nextToken(): Long {
        seq += 1L
        return seq
    }

    fun isLatest(token: Long): Boolean = token == seq
}

object TvMovieDiscoveryLogic {
    private val movieOtts: Set<Ott> = setOf(Ott.NF, Ott.PV, Ott.HS)
    private val diacriticsRegex = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val nonAlphaNumRegex = Regex("[^a-z0-9]+")
    private val bracketedYearRegex = Regex("""[\(\[]\s*((?:19|20)\d{2})\s*[\)\]]\s*$""")
    private val outOfTenScoreRegex = Regex("""\b(?:10(?:\.0)?|[0-9](?:\.[0-9])?)\s*/\s*10\b""")
    private val bareDecimalScoreRegex = Regex("""^\s*(?:10\.0|[0-9]\.[0-9])\s*$""")
    private val percentScoreRegex = Regex("""^\s*\d{1,3}%\s*$""")
    private val leadingArticleRegex = Regex("""^(?:the|a|an)\s+""")
    private val stopWords = setOf("the", "a", "an", "of", "in", "on", "at", "to", "for", "and", "or")

    fun buildExploreShelves(
        selectedGenre: String?,
        availableGenres: List<String>,
    ): List<ExploreShelfSpec> = ExploreDiscoveryLogic.buildShelves(selectedGenre, availableGenres)

    fun deduplicateExploreShelves(
        shelves: List<ExploreShelfSpec>,
        rawMoviesByShelfId: Map<String, List<DiscoveryMovie>>,
    ): Map<String, List<DiscoveryMovie>> = ExploreDiscoveryLogic.deduplicateShelves(shelves, rawMoviesByShelfId)

    fun genreChoices(availableGenres: List<String>): List<String?> {
        val cleaned = availableGenres.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals("All", ignoreCase = true) }
            .distinctBy { it.lowercase(Locale.US) }
            .toList()
        return listOf<String?>(null) + cleaned
    }

    fun modeLabel(mode: DiscoveryMode): String = when (mode) {
        DiscoveryMode.TRENDING -> "Trending"
        DiscoveryMode.TOP_RATED -> "Highly rated"
    }

    fun modeSubtitle(mode: DiscoveryMode): String = when (mode) {
        DiscoveryMode.TRENDING -> "Popular worldwide"
        DiscoveryMode.TOP_RATED -> "IMDb 7.0+ among popular"
    }

    fun formatImdbScore(rating: Double?): String? {
        if (rating == null || !rating.isFinite() || rating < 1.0 || rating > 10.0) return null
        return String.format(Locale.US, "%.1f", rating)
    }

    fun formatDetailImdbLabel(rating: Double?): String? =
        formatImdbScore(rating)?.let { "IMDb $it/10" }

    fun hasExistingNumericRating(detailRating: String): Boolean {
        val trimmed = detailRating.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.contains("imdb", ignoreCase = true)) return true
        if (trimmed.contains('★') || trimmed.contains('⭐')) return true
        if (outOfTenScoreRegex.containsMatchIn(trimmed)) return true
        if (bareDecimalScoreRegex.matches(trimmed)) return true
        if (percentScoreRegex.matches(trimmed)) return true
        return false
    }

    data class TvDetailMetaLayout(
        val certificate: String?,
        val year: String?,
        val imdbLabel: String?,
        val trailingItems: List<String>,
    )

    fun shouldShowDetailImdbRating(detail: TitleDetail, imdbRating: Double?): Boolean {
        if (detail.ott == Ott.ANIME) return false
        if (formatImdbScore(imdbRating) == null) return false
        return true
    }

    fun buildDetailMetaLayout(detail: TitleDetail, imdbRating: Double?): TvDetailMetaLayout {
        val imdbLabel = if (shouldShowDetailImdbRating(detail, imdbRating)) {
            formatDetailImdbLabel(imdbRating)
        } else {
            null
        }
        val certificate = detail.rating.trim().takeIf {
            it.isNotEmpty() && (imdbLabel == null || !hasExistingNumericRating(it))
        }
        val year = detail.year.trim().takeIf { it.isNotEmpty() }
        val trailing = listOfNotNull(
            detail.runtime.trim().takeIf { it.isNotEmpty() },
            if (detail.isSeries && detail.seasons.isNotEmpty()) {
                if (detail.seasons.size == 1) "1 Season" else "${detail.seasons.size} Seasons"
            } else {
                null
            },
            detail.quality.trim().takeIf { it.isNotEmpty() },
        )
        return TvDetailMetaLayout(
            certificate = certificate,
            year = year,
            imdbLabel = imdbLabel,
            trailingItems = trailing,
        )
    }

    fun accessibleMovieLabel(movie: DiscoveryMovie, index: Int = -1, total: Int = 0): String {
        val parts = buildList {
            add(movie.title.ifBlank { "Movie" })
            movie.year.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
            formatImdbScore(movie.imdbRating)?.let { add("IMDb $it out of 10") }
            if (index >= 0 && total > 0) add("item ${index + 1} of $total")
        }
        return parts.joinToString(", ")
    }

    fun isNetworkOnline(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return@runCatching true
        val active = cm.activeNetwork ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(active) ?: return@runCatching false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(true)

    fun isNetworkLikeError(throwable: Throwable): Boolean {
        var cur: Throwable? = throwable
        while (cur != null) {
            if (cur is IOException) return true
            cur = cur.cause
        }
        return false
    }

    fun fallbackSearchQuery(title: String): String? {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return null
        val cleaned = normalizeTitle(stripBracketedYear(trimmed))
        if (cleaned.isEmpty() || cleaned.equals(trimmed, ignoreCase = true)) return null
        return cleaned
    }

    fun rankMirrorMatches(
        movie: DiscoveryMovie,
        searchResult: UnifiedSearchResult,
        maxCandidates: Int = 12,
    ): TvDiscoverySearchOutcome {
        val includeAnime = movie.genres.any { it.equals("Animation", ignoreCase = true) }
        val failedMovieOtts = searchResult.failedOtts.filterTo(linkedSetOf()) { it in movieOtts }

        val deduped = linkedMapOf<Pair<Ott, String>, SearchItem>()
        for (item in searchResult.items) {
            if (item.ott !in movieOtts && !(includeAnime && item.ott == Ott.ANIME)) continue
            val key = item.ott to item.id
            if (key !in deduped) {
                deduped[key] = item
            }
        }

        if (deduped.isEmpty() && failedMovieOtts.containsAll(movieOtts)) {
            return TvDiscoverySearchOutcome.Error(
                message = "Couldn't reach Mirror catalogs right now.",
                isOffline = false,
            )
        }

        val targetBase = normalizeTitle(stripBracketedYear(movie.title))
        if (targetBase.isEmpty()) {
            return TvDiscoverySearchOutcome.Empty(failedOtts = failedMovieOtts)
        }
        val targetNoArticle = stripLeadingArticle(targetBase)
        val targetYear = movie.year.trim().take(4).toIntOrNull()
        val targetTokens = meaningfulTokens(targetBase)

        data class Scored(
            val candidate: TvDiscoveryMatchCandidate,
            val lengthDelta: Int,
            val originalIndex: Int,
        )

        val scored = mutableListOf<Scored>()
        deduped.values.forEachIndexed { index, item ->
            val candidateYear = extractBracketedYear(item.title)
            val candidateBase = normalizeTitle(stripBracketedYear(item.title))
            if (candidateBase.isEmpty()) return@forEachIndexed

            val candidateNoArticle = stripLeadingArticle(candidateBase)
            val yearMatched = targetYear != null && candidateYear != null && abs(targetYear - candidateYear) <= 1
            val yearConflicted = targetYear != null && candidateYear != null && abs(targetYear - candidateYear) > 1

            val exactTitle = candidateBase == targetBase ||
                (targetNoArticle.length >= 3 && candidateNoArticle == targetNoArticle)

            val confidence = when {
                exactTitle && !yearConflicted -> TvDiscoveryMatchConfidence.EXACT
                exactTitle && yearConflicted -> TvDiscoveryMatchConfidence.RELATED
                isCloseTitleMatch(targetBase, targetTokens, candidateBase) -> TvDiscoveryMatchConfidence.RELATED
                else -> null
            } ?: return@forEachIndexed

            scored.add(
                Scored(
                    candidate = TvDiscoveryMatchCandidate(
                        item = item,
                        confidence = confidence,
                        yearMatched = yearMatched,
                        yearConflicted = yearConflicted,
                    ),
                    lengthDelta = abs(candidateBase.length - targetBase.length),
                    originalIndex = index,
                ),
            )
        }

        val sorted = scored.sortedWith(
            compareBy<Scored>(
                { if (it.candidate.confidence == TvDiscoveryMatchConfidence.EXACT) 0 else 1 },
                { if (it.candidate.yearMatched) 0 else 1 },
                { if (it.candidate.yearConflicted) 1 else 0 },
                { if (it.candidate.item.ott == Ott.ANIME) 1 else 0 },
                { it.lengthDelta },
                { it.originalIndex },
            ),
        ).map { it.candidate }.take(maxCandidates)

        if (sorted.isEmpty()) {
            return TvDiscoverySearchOutcome.Empty(failedOtts = failedMovieOtts)
        }

        val exactMatches = sorted.filter { it.confidence == TvDiscoveryMatchConfidence.EXACT }
        return if (exactMatches.size == 1) {
            val primary = exactMatches.first()
            TvDiscoverySearchOutcome.SingleExact(
                primary = primary,
                others = sorted.filterNot { it.item.ott == primary.item.ott && it.item.id == primary.item.id },
                failedOtts = failedMovieOtts,
            )
        } else {
            TvDiscoverySearchOutcome.Ambiguous(
                candidates = sorted,
                hasExactMatches = exactMatches.isNotEmpty(),
                failedOtts = failedMovieOtts,
            )
        }
    }

    internal fun normalizeTitle(raw: String): String {
        val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFD)
        val noMarks = diacriticsRegex.replace(decomposed, "")
        return noMarks
            .lowercase(Locale.US)
            .replace("&", " and ")
            .replace("'", "")
            .replace("\u2019", "")
            .let { nonAlphaNumRegex.replace(it, " ") }
            .trim()
    }

    internal fun stripBracketedYear(raw: String): String =
        bracketedYearRegex.replace(raw.trim(), "").trim()

    internal fun extractBracketedYear(raw: String): Int? =
        bracketedYearRegex.find(raw.trim())?.groupValues?.getOrNull(1)?.toIntOrNull()

    private fun stripLeadingArticle(normalized: String): String =
        leadingArticleRegex.replace(normalized, "").trim()

    private fun meaningfulTokens(normalized: String): List<String> {
        val all = normalized.split(' ').filter { it.isNotEmpty() }
        val filtered = all.filterNot { it in stopWords }
        return if (filtered.isNotEmpty()) filtered else all
    }

    private fun isCloseTitleMatch(
        targetBase: String,
        targetTokens: List<String>,
        candidateBase: String,
    ): Boolean {
        if (targetTokens.isEmpty()) return false
        val candidateTokens = meaningfulTokens(candidateBase)
        if (candidateTokens.isEmpty()) return false

        if (candidateBase.startsWith("$targetBase ") || targetBase.startsWith("$candidateBase ")) {
            val shorter = minOf(candidateBase.length, targetBase.length)
            if (shorter >= 3) return true
        }

        val targetSet = targetTokens.toSet()
        val candidateSet = candidateTokens.toSet()
        val overlap = targetSet.intersect(candidateSet).size
        if (overlap == 0) return false

        if (targetSet.size >= 2 && overlap == targetSet.size) return true
        if (targetSet.size == 1) {
            val word = targetTokens.first()
            return word.length >= 3 && word in candidateSet
        }
        val union = (targetSet + candidateSet).size
        return overlap >= 2 && (overlap.toDouble() / union.toDouble()) >= 0.45
    }
}
