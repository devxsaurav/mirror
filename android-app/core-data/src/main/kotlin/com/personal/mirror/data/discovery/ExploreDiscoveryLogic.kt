package com.personal.mirror.data.discovery

import java.util.Locale

enum class ExploreShelfKind {
    TRENDING,
    TOP_RATED,
    GENRE,
}

data class ExploreShelfSpec(
    val id: String,
    val kind: ExploreShelfKind,
    val mode: DiscoveryMode,
    val genre: String?,
    val title: String,
    val subtitle: String,
)

/**
 * Pure Explore shelf planning, cross-shelf poster deduplication, and bounded cache management
 * shared between Mirror phone and Android TV.
 */
object ExploreDiscoveryLogic {
    const val MAX_RANKING_SHELF_ITEMS = 24
    const val MAX_GENRE_SHELF_ITEMS = 18
    const val MIN_GENRE_SHELF_ITEMS = 6
    const val MAX_CACHED_SHELVES = 32
    const val MAX_CONCURRENT_SHELF_LOADS = 3
    const val CLEAR_GENRE_FILTER_LABEL = "Clear filter"

    fun clearGenreFilterDescription(genre: String): String {
        val clean = genre.trim()
        return if (clean.isEmpty()) CLEAR_GENRE_FILTER_LABEL else "Clear $clean filter"
    }

    /**
     * Ordered subset of popular genres stacked below Trending & Highly rated in the default
     * "All genres" view. Every remaining genre in [MovieDiscovery.genres] stays directly
     * reachable from the top genre filter bar.
     */
    val FEATURED_GENRE_SHELVES: List<String> = listOf(
        "Action",
        "Comedy",
        "Drama",
        "Sci-Fi",
        "Thriller",
        "Horror",
        "Animation",
        "Crime",
        "Adventure",
        "Romance",
    )

    fun normalizeSelectedGenre(
        selectedGenre: String?,
        availableGenres: List<String> = MovieDiscovery.genres,
    ): String? {
        val raw = selectedGenre?.trim().orEmpty()
        if (raw.isEmpty() || raw.equals("All", ignoreCase = true)) return null
        if (MovieDiscoveryClient.isAdultGenre(raw)) return null
        val availableByLower = availableGenres.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals("All", ignoreCase = true) && !MovieDiscoveryClient.isAdultGenre(it) }
            .associateBy { it.lowercase(Locale.ROOT) }
        return availableByLower[raw.lowercase(Locale.ROOT)]
    }

    fun featuredGenreShelves(availableGenres: List<String> = MovieDiscovery.genres): List<String> {
        val availableByLower = availableGenres.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals("All", ignoreCase = true) && !MovieDiscoveryClient.isAdultGenre(it) }
            .associateBy { it.lowercase(Locale.ROOT) }

        val curated = FEATURED_GENRE_SHELVES.mapNotNull { candidate ->
            availableByLower[candidate.lowercase(Locale.ROOT)]
        }
        return if (curated.isNotEmpty()) {
            curated
        } else {
            availableByLower.values.take(FEATURED_GENRE_SHELVES.size)
        }
    }

    /**
     * Builds the vertical Explore shelf list:
     * - Always shows separate Trending and Highly rated (7.0+ IMDb) shelves together at the top.
     * - When [selectedGenre] is null ("All"), stacks curated genre shelves below the rankings.
     * - When [selectedGenre] is set, narrows both Trending and Highly rated to that genre and
     *   hides the stacked genre shelves until the filter is cleared.
     */
    fun buildShelves(
        selectedGenre: String?,
        availableGenres: List<String> = MovieDiscovery.genres,
    ): List<ExploreShelfSpec> {
        val cleanGenre = normalizeSelectedGenre(selectedGenre, availableGenres)
        val shelves = ArrayList<ExploreShelfSpec>(if (cleanGenre == null) 12 else 2)

        shelves.add(
            ExploreShelfSpec(
                id = if (cleanGenre == null) "trending_all" else "trending_${cleanGenre.lowercase(Locale.ROOT)}",
                kind = ExploreShelfKind.TRENDING,
                mode = DiscoveryMode.TRENDING,
                genre = cleanGenre,
                title = if (cleanGenre == null) "Trending" else "Trending in $cleanGenre",
                subtitle = "Popular worldwide",
            ),
        )
        shelves.add(
            ExploreShelfSpec(
                id = if (cleanGenre == null) "top_rated_all" else "top_rated_${cleanGenre.lowercase(Locale.ROOT)}",
                kind = ExploreShelfKind.TOP_RATED,
                mode = DiscoveryMode.TOP_RATED,
                genre = cleanGenre,
                title = if (cleanGenre == null) "Highly rated" else "Highly rated in $cleanGenre",
                subtitle = "IMDb 7.0+ among popular",
            ),
        )

        if (cleanGenre == null) {
            featuredGenreShelves(availableGenres).forEach { genre ->
                shelves.add(
                    ExploreShelfSpec(
                        id = "genre_${genre.lowercase(Locale.ROOT)}",
                        kind = ExploreShelfKind.GENRE,
                        mode = DiscoveryMode.TRENDING,
                        genre = genre,
                        title = genre,
                        subtitle = "Popular in $genre",
                    ),
                )
            }
        }

        return shelves
    }

    /**
     * Produces display movie lists per loaded shelf while avoiding repeated posters across
     * stacked genre shelves:
     * - Trending and Highly rated retain exact ranking fidelity (deduped only within each shelf)
     *   so viewers can honestly compare popularity vs. 7.0+ IMDb scores.
     * - Stacked genre shelves exclude movies (by IMDb ID or identical non-blank poster URL) already
     *   shown in Trending, Highly rated, or preceding genre shelves, backfilling up to
     *   [minGenreShelfSize] when needed so smaller genres never become artificially empty.
     */
    fun deduplicateShelves(
        shelves: List<ExploreShelfSpec>,
        rawMoviesByShelfId: Map<String, List<DiscoveryMovie>>,
        minGenreShelfSize: Int = MIN_GENRE_SHELF_ITEMS,
        maxRankingItems: Int = MAX_RANKING_SHELF_ITEMS,
        maxGenreItems: Int = MAX_GENRE_SHELF_ITEMS,
    ): Map<String, List<DiscoveryMovie>> {
        val result = LinkedHashMap<String, List<DiscoveryMovie>>(shelves.size)
        val seenIds = HashSet<String>()
        val seenPosters = HashSet<String>()

        for (shelf in shelves) {
            val raw = rawMoviesByShelfId[shelf.id] ?: continue
            val withinShelf = deduplicateWithinShelf(raw)

            val displayed = when (shelf.kind) {
                ExploreShelfKind.TRENDING,
                ExploreShelfKind.TOP_RATED,
                -> withinShelf.take(maxRankingItems.coerceAtLeast(1))

                ExploreShelfKind.GENRE -> selectUniqueShelfMovies(
                    candidates = withinShelf,
                    priorImdbIds = seenIds,
                    priorPosterUrls = seenPosters,
                    minShelfSize = minGenreShelfSize.coerceAtLeast(0),
                    maxShelfSize = maxGenreItems.coerceAtLeast(1),
                )
            }

            result[shelf.id] = displayed
            for (movie in displayed) {
                val idKey = normalizedImdbKey(movie.imdbId)
                if (idKey.isNotEmpty()) seenIds.add(idKey)
                val posterKey = movie.poster.trim()
                if (posterKey.isNotEmpty()) seenPosters.add(posterKey)
            }
        }

        return result
    }

    fun selectUniqueShelfMovies(
        candidates: List<DiscoveryMovie>,
        priorImdbIds: Set<String>,
        priorPosterUrls: Set<String> = emptySet(),
        minShelfSize: Int = MIN_GENRE_SHELF_ITEMS,
        maxShelfSize: Int = MAX_GENRE_SHELF_ITEMS,
    ): List<DiscoveryMovie> {
        if (candidates.isEmpty() || maxShelfSize <= 0) return emptyList()
        val deduped = deduplicateWithinShelf(candidates)
        val fresh = ArrayList<DiscoveryMovie>(deduped.size)
        val repeated = ArrayList<DiscoveryMovie>()

        for (movie in deduped) {
            val idKey = normalizedImdbKey(movie.imdbId)
            val posterKey = movie.poster.trim()
            val seen = (idKey.isNotEmpty() && idKey in priorImdbIds) ||
                (posterKey.isNotEmpty() && posterKey in priorPosterUrls)
            if (seen) {
                repeated.add(movie)
            } else {
                fresh.add(movie)
            }
        }

        if (fresh.size >= maxShelfSize) {
            return fresh.take(maxShelfSize)
        }
        val targetMin = minShelfSize.coerceAtMost(maxShelfSize)
        if (fresh.size >= targetMin || repeated.isEmpty()) {
            return fresh
        }

        val combined = ArrayList<DiscoveryMovie>(targetMin)
        combined.addAll(fresh)
        for (movie in repeated) {
            if (combined.size >= targetMin) break
            combined.add(movie)
        }
        return combined
    }

    /**
     * Bounded LRU cache insertion for UI-level Explore shelf results.
     */
    fun <K, V> putBoundedCache(
        cache: MutableMap<K, V>,
        accessOrder: MutableList<K>,
        key: K,
        value: V,
        maxEntries: Int = MAX_CACHED_SHELVES,
    ) {
        if (maxEntries <= 0) return
        accessOrder.remove(key)
        accessOrder.add(key)
        cache[key] = value
        while (cache.size > maxEntries && accessOrder.isNotEmpty()) {
            val oldest = accessOrder.removeAt(0)
            if (oldest != key) {
                cache.remove(oldest)
            }
        }
    }

    private fun deduplicateWithinShelf(movies: List<DiscoveryMovie>): List<DiscoveryMovie> {
        if (movies.size <= 1) return movies
        val seenIds = HashSet<String>(movies.size)
        val out = ArrayList<DiscoveryMovie>(movies.size)
        for (movie in movies) {
            val idKey = normalizedImdbKey(movie.imdbId)
            if (idKey.isEmpty() || seenIds.add(idKey)) {
                out.add(movie)
            }
        }
        return out
    }

    private fun normalizedImdbKey(imdbId: String): String =
        imdbId.trim().lowercase(Locale.ROOT)
}
