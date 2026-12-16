package com.personal.mirror.data.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExploreDiscoveryLogicTest {

    private fun movie(
        id: String,
        title: String = "Movie $id",
        poster: String = "https://images.metahub.space/poster/medium/$id/img",
        rating: Double? = 7.8,
        genres: List<String> = listOf("Action"),
    ) = DiscoveryMovie(
        imdbId = id,
        title = title,
        year = "2024",
        poster = poster,
        genres = genres,
        imdbRating = rating,
        overview = "Overview for $title",
    )

    @Test
    fun defaultAllGenresBuildsTrendingHighlyRatedAndMultipleGenreShelves() {
        val shelves = ExploreDiscoveryLogic.buildShelves(selectedGenre = null)

        assertTrue("Expected Trending, Highly rated, and multiple genre shelves", shelves.size >= 6)
        assertEquals(ExploreShelfKind.TRENDING, shelves[0].kind)
        assertEquals(DiscoveryMode.TRENDING, shelves[0].mode)
        assertNull(shelves[0].genre)
        assertEquals("Trending", shelves[0].title)

        assertEquals(ExploreShelfKind.TOP_RATED, shelves[1].kind)
        assertEquals(DiscoveryMode.TOP_RATED, shelves[1].mode)
        assertNull(shelves[1].genre)
        assertEquals("Highly rated", shelves[1].title)
        assertTrue(shelves[1].subtitle.contains("7.0+"))

        val genreShelves = shelves.drop(2)
        assertTrue(genreShelves.all { it.kind == ExploreShelfKind.GENRE && it.mode == DiscoveryMode.TRENDING })
        assertEquals(genreShelves.size, genreShelves.map { it.genre }.distinct().size)
        assertTrue(genreShelves.all { it.genre in MovieDiscovery.genres })
    }

    @Test
    fun selectedGenreNarrowsBothRankingsAndHidesStackedGenreShelves() {
        val shelves = ExploreDiscoveryLogic.buildShelves(selectedGenre = "comedy")

        assertEquals(2, shelves.size)
        assertEquals(ExploreShelfKind.TRENDING, shelves[0].kind)
        assertEquals(DiscoveryMode.TRENDING, shelves[0].mode)
        assertEquals("Comedy", shelves[0].genre)
        assertEquals("Trending in Comedy", shelves[0].title)

        assertEquals(ExploreShelfKind.TOP_RATED, shelves[1].kind)
        assertEquals(DiscoveryMode.TOP_RATED, shelves[1].mode)
        assertEquals("Comedy", shelves[1].genre)
        assertEquals("Highly rated in Comedy", shelves[1].title)
    }

    @Test
    fun clearingOrAdultGenreFallsBackToAllGenresDefault() {
        assertNull(ExploreDiscoveryLogic.normalizeSelectedGenre(null))
        assertNull(ExploreDiscoveryLogic.normalizeSelectedGenre(""))
        assertNull(ExploreDiscoveryLogic.normalizeSelectedGenre("All"))
        assertNull(ExploreDiscoveryLogic.normalizeSelectedGenre("Adult"))
        assertEquals("Sci-Fi", ExploreDiscoveryLogic.normalizeSelectedGenre("sci-fi"))

        val resetShelves = ExploreDiscoveryLogic.buildShelves(selectedGenre = "All")
        assertTrue(resetShelves.size > 2)
        assertNull(resetShelves[0].genre)
        assertNull(resetShelves[1].genre)
    }

    @Test
    fun deduplicateShelvesAvoidsRepeatedIdsAndPostersInGenreShelvesWhilePreservingRankings() {
        val shelves = ExploreDiscoveryLogic.buildShelves(
            selectedGenre = null,
            availableGenres = listOf("Action", "Sci-Fi"),
        )
        val trendingId = shelves[0].id
        val topRatedId = shelves[1].id
        val actionId = shelves[2].id
        val sciFiId = shelves[3].id

        val sharedPoster = "https://images.metahub.space/poster/medium/shared/img"
        val raw = mapOf(
            trendingId to listOf(
                movie("tt0000001", rating = 8.9),
                movie("tt0000002", poster = sharedPoster, rating = 7.4),
            ),
            topRatedId to listOf(
                movie("tt0000001", rating = 8.9), // Same blockbuster belongs in both rankings
                movie("tt0000003", rating = 8.7),
            ),
            actionId to listOf(
                movie("tt0000001"), // Duplicate ID from Trending/Highly rated -> excluded
                movie("tt0000099", poster = sharedPoster), // Duplicate poster URL -> excluded
                movie("tt0000010"),
                movie("tt0000011"),
                movie("tt0000012"),
                movie("tt0000013"),
                movie("tt0000014"),
                movie("tt0000015"),
            ),
            sciFiId to listOf(
                movie("tt0000010"), // Duplicate ID from Action shelf -> excluded
                movie("tt0000020"),
                movie("tt0000021"),
                movie("tt0000022"),
                movie("tt0000023"),
                movie("tt0000024"),
                movie("tt0000025"),
            ),
        )

        val deduped = ExploreDiscoveryLogic.deduplicateShelves(shelves, raw)

        // Both ranking shelves remain faithful to their respective order
        assertEquals(listOf("tt0000001", "tt0000002"), deduped[trendingId]?.map { it.imdbId })
        assertEquals(listOf("tt0000001", "tt0000003"), deduped[topRatedId]?.map { it.imdbId })

        // Action omits both repeated IMDb ID and repeated poster URL
        val actionIds = deduped[actionId]!!.map { it.imdbId }
        assertFalse("tt0000001" in actionIds)
        assertFalse("tt0000099" in actionIds)
        assertEquals(listOf("tt0000010", "tt0000011", "tt0000012", "tt0000013", "tt0000014", "tt0000015"), actionIds)

        // Sci-Fi omits titles already shown in Action
        val sciFiIds = deduped[sciFiId]!!.map { it.imdbId }
        assertFalse("tt0000010" in sciFiIds)
        assertEquals(listOf("tt0000020", "tt0000021", "tt0000022", "tt0000023", "tt0000024", "tt0000025"), sciFiIds)
    }

    @Test
    fun deduplicateShelvesBackfillsSparseGenreShelfWithoutFabricatingForEmptyShelf() {
        val unique = ExploreDiscoveryLogic.selectUniqueShelfMovies(
            candidates = listOf(
                movie("tt0000001"),
                movie("tt0000002"),
                movie("tt0000003"),
                movie("tt0000004"),
            ),
            priorImdbIds = setOf("tt0000001", "tt0000002"),
            minShelfSize = 3,
            maxShelfSize = 10,
        )
        // Fresh items come first, then backfilled up to minShelfSize so the shelf stays usable
        assertEquals(listOf("tt0000003", "tt0000004", "tt0000001"), unique.map { it.imdbId })

        // Genuinely empty shelf remains empty
        assertTrue(
            ExploreDiscoveryLogic.selectUniqueShelfMovies(
                candidates = emptyList(),
                priorImdbIds = setOf("tt0000001"),
            ).isEmpty(),
        )
    }

    @Test
    fun boundedCacheEvictsOldestEntriesAndRefreshesRecency() {
        val cache = LinkedHashMap<String, Int>()
        val order = ArrayList<String>()

        ExploreDiscoveryLogic.putBoundedCache(cache, order, "a", 1, maxEntries = 2)
        ExploreDiscoveryLogic.putBoundedCache(cache, order, "b", 2, maxEntries = 2)
        // Touch "a" again so "b" becomes least recently used
        ExploreDiscoveryLogic.putBoundedCache(cache, order, "a", 10, maxEntries = 2)
        ExploreDiscoveryLogic.putBoundedCache(cache, order, "c", 3, maxEntries = 2)

        assertEquals(setOf("a", "c"), cache.keys)
        assertEquals(10, cache["a"])
        assertEquals(3, cache["c"])
    }

    @Test
    fun clearGenreFilterUsesConciseLabelAndSelectedGenreAccessibleName() {
        assertEquals("Clear filter", ExploreDiscoveryLogic.CLEAR_GENRE_FILTER_LABEL)
        assertEquals("Clear Action filter", ExploreDiscoveryLogic.clearGenreFilterDescription("Action"))
        assertEquals("Clear Sci-Fi filter", ExploreDiscoveryLogic.clearGenreFilterDescription(" Sci-Fi "))
        assertEquals("Clear filter", ExploreDiscoveryLogic.clearGenreFilterDescription("   "))
    }
}
