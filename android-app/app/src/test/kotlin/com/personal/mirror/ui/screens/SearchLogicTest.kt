package com.personal.mirror.ui.screens

import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.SearchItem
import com.personal.mirror.data.api.UnifiedSearchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchLogicTest {
    private fun item(
        ott: Ott,
        id: String,
        title: String = id,
        isPortrait: Boolean = defaultPortraitForOtt(ott),
    ) = SearchItem(
        id = id,
        ott = ott,
        title = title,
        poster = "https://example.com/$id.jpg",
        isPortrait = isPortrait,
    )

    @Test
    fun orderSearchPlatformsAlwaysPlacesNetflixThenPrimeThenOthers() {
        val shuffled = listOf(Ott.ANIME, Ott.HS, Ott.PV, Ott.NF, Ott.PV)
        assertEquals(
            listOf(Ott.NF, Ott.PV, Ott.HS, Ott.ANIME),
            orderSearchPlatforms(shuffled),
        )

        val subset = listOf(Ott.HS, Ott.PV, Ott.NF)
        assertEquals(
            listOf(Ott.NF, Ott.PV, Ott.HS),
            orderSearchPlatforms(subset),
        )
    }

    @Test
    fun initialSearchingShowsSkeletonRowsForAllPlatformsInOrder() {
        val rows = buildSearchProviderRows(
            platforms = listOf(Ott.ANIME, Ott.PV, Ott.HS, Ott.NF),
            result = null,
            searching = true,
            filterOtt = null,
        )

        assertEquals(listOf(Ott.NF, Ott.PV, Ott.HS, Ott.ANIME), rows.map { it.ott })
        assertTrue(rows.all { it.status == SearchRowStatus.LOADING })
        assertFalse(rows[0].isPortrait)
        assertFalse(rows[1].isPortrait)
        assertTrue(rows[2].isPortrait)
        assertTrue(rows[3].isPortrait)
        assertEquals(3, rows[0].skeletonCount)
        assertEquals(3, rows[1].skeletonCount)
        assertEquals(4, rows[2].skeletonCount)
        assertEquals(4, rows[3].skeletonCount)
    }

    @Test
    fun fastProviderRendersLoadedRowImmediatelyWhileNetflixIsStillLoading() {
        val partial = UnifiedSearchResult(
            query = "dune",
            items = listOf(
                item(Ott.PV, "pv1", "Dune"),
                item(Ott.PV, "pv2", "Dune: Part Two"),
                item(Ott.HS, "hs1", "Dune Special"),
            ),
            countsByOtt = mapOf(Ott.PV to 2, Ott.HS to 1),
            failedOtts = emptySet(),
            pendingOtts = setOf(Ott.NF, Ott.ANIME),
        )

        val rows = buildSearchProviderRows(
            platforms = listOf(Ott.NF, Ott.PV, Ott.HS, Ott.ANIME),
            result = partial,
            searching = true,
            filterOtt = null,
        )

        assertEquals(listOf(Ott.NF, Ott.PV, Ott.HS, Ott.ANIME), rows.map { it.ott })
        assertEquals(SearchRowStatus.LOADING, rows[0].status)
        assertEquals(3, rows[0].skeletonCount)

        assertEquals(SearchRowStatus.LOADED, rows[1].status)
        assertEquals(listOf("pv1", "pv2"), rows[1].items.map { it.id })
        assertEquals(0, rows[1].skeletonCount)
        assertFalse(rows[1].isPortrait)

        assertEquals(SearchRowStatus.LOADED, rows[2].status)
        assertEquals(listOf("hs1"), rows[2].items.map { it.id })
        assertTrue(rows[2].isPortrait)

        assertEquals(SearchRowStatus.LOADING, rows[3].status)
        assertEquals(4, rows[3].skeletonCount)
    }

    @Test
    fun emptyCompletedProvidersAreOmittedAndDuplicatesPerProviderRemoved() {
        val completed = UnifiedSearchResult(
            query = "dune",
            items = listOf(
                item(Ott.PV, "pv1"),
                item(Ott.PV, "pv1"),
                item(Ott.PV, "pv2"),
            ),
            countsByOtt = mapOf(Ott.NF to 0, Ott.PV to 2, Ott.HS to 0, Ott.ANIME to 0),
            failedOtts = emptySet(),
            pendingOtts = emptySet(),
        )

        val rows = buildSearchProviderRows(
            platforms = listOf(Ott.NF, Ott.PV, Ott.HS, Ott.ANIME),
            result = completed,
            searching = false,
            filterOtt = null,
        )

        assertEquals(listOf(Ott.PV), rows.map { it.ott })
        assertEquals(listOf("pv1", "pv2"), rows.single().items.map { it.id })
    }

    @Test
    fun partialFailureKeepsSuccessfulAndLoadingRowsVisible() {
        val partial = UnifiedSearchResult(
            query = "batman",
            items = listOf(item(Ott.PV, "pv1")),
            countsByOtt = mapOf(Ott.PV to 1),
            failedOtts = setOf(Ott.HS),
            pendingOtts = setOf(Ott.NF, Ott.ANIME),
        )

        val rows = buildSearchProviderRows(
            platforms = listOf(Ott.NF, Ott.PV, Ott.HS, Ott.ANIME),
            result = partial,
            searching = true,
            filterOtt = null,
        )

        assertEquals(
            listOf(
                Ott.NF to SearchRowStatus.LOADING,
                Ott.PV to SearchRowStatus.LOADED,
                Ott.HS to SearchRowStatus.FAILED,
                Ott.ANIME to SearchRowStatus.LOADING,
            ),
            rows.map { it.ott to it.status },
        )
    }

    @Test
    fun rowOrientationUsesLoadedItemsWhenPresent() {
        val result = UnifiedSearchResult(
            query = "show",
            items = listOf(item(Ott.NF, "nf1", isPortrait = true)),
            countsByOtt = mapOf(Ott.NF to 1),
            failedOtts = emptySet(),
            pendingOtts = emptySet(),
        )

        val row = buildSearchProviderRows(
            platforms = listOf(Ott.NF),
            result = result,
            searching = false,
            filterOtt = null,
        ).single()

        assertTrue(row.isPortrait)
    }

    @Test
    fun filterOttLimitsRowsAndOnlyAutoResetsWhenProviderFinishesEmptyWithoutFailure() {
        val pendingSnapshot = UnifiedSearchResult(
            query = "dune",
            items = listOf(item(Ott.NF, "nf1")),
            countsByOtt = mapOf(Ott.NF to 1),
            failedOtts = emptySet(),
            pendingOtts = setOf(Ott.PV),
        )
        assertEquals(Ott.PV, resolveFilterAfterSearchUpdate(Ott.PV, pendingSnapshot))
        val filteredRows = buildSearchProviderRows(
            platforms = listOf(Ott.NF, Ott.PV, Ott.HS),
            result = pendingSnapshot,
            searching = true,
            filterOtt = Ott.PV,
        )
        assertEquals(listOf(Ott.PV to SearchRowStatus.LOADING), filteredRows.map { it.ott to it.status })

        val failedSnapshot = pendingSnapshot.copy(failedOtts = setOf(Ott.PV), pendingOtts = emptySet())
        assertEquals(Ott.PV, resolveFilterAfterSearchUpdate(Ott.PV, failedSnapshot))

        val emptySnapshot = pendingSnapshot.copy(
            countsByOtt = mapOf(Ott.NF to 1, Ott.PV to 0),
            pendingOtts = emptySet(),
        )
        assertNull(resolveFilterAfterSearchUpdate(Ott.PV, emptySnapshot))
        assertNull(resolveFilterAfterSearchUpdate(null, emptySnapshot))
    }

    @Test
    fun staleCallbacksFromOlderRequestOrMismatchedQueryAreIgnored() {
        val first = beginSearch(SearchUiState(), "  dune  ")
        assertEquals("dune", first.activeQuery)
        assertTrue(first.searching)

        val second = beginSearch(first, "batman")
        assertEquals("batman", second.activeQuery)
        assertTrue(second.activeRequestId > first.activeRequestId)
        assertNull(second.result)

        val staleFirstResult = UnifiedSearchResult(
            query = "dune",
            items = listOf(item(Ott.NF, "nf_dune")),
            countsByOtt = mapOf(Ott.NF to 1),
            failedOtts = emptySet(),
            pendingOtts = emptySet(),
        )
        val afterStaleRequestId = applySearchUpdate(
            state = second,
            requestId = first.activeRequestId,
            query = "dune",
            snapshot = staleFirstResult,
            isFinal = true,
        )
        assertEquals(second, afterStaleRequestId)
        assertFalse(shouldRecordSearch(afterStaleRequestId, first.activeRequestId, "dune", staleFirstResult))

        val mismatchedQuerySnapshot = staleFirstResult.copy(query = "dune")
        val afterMismatchedQuery = applySearchUpdate(
            state = second,
            requestId = second.activeRequestId,
            query = "batman",
            snapshot = mismatchedQuerySnapshot,
            isFinal = false,
        )
        assertEquals(second, afterMismatchedQuery)
        assertFalse(shouldRecordSearch(afterMismatchedQuery, second.activeRequestId, "batman", mismatchedQuerySnapshot))

        val validPartial = UnifiedSearchResult(
            query = "batman",
            items = listOf(item(Ott.PV, "pv_batman")),
            countsByOtt = mapOf(Ott.PV to 1),
            failedOtts = emptySet(),
            pendingOtts = setOf(Ott.NF),
        )
        val afterValidPartial = applySearchUpdate(
            state = second,
            requestId = second.activeRequestId,
            query = "batman",
            snapshot = validPartial,
            isFinal = false,
        )
        assertEquals(validPartial, afterValidPartial.result)
        assertTrue(afterValidPartial.searching)
        assertNull(afterValidPartial.error)

        val validFinal = validPartial.copy(pendingOtts = emptySet())
        val afterValidFinal = applySearchUpdate(
            state = afterValidPartial,
            requestId = second.activeRequestId,
            query = "batman",
            snapshot = validFinal,
            isFinal = true,
        )
        assertFalse(afterValidFinal.searching)
        assertEquals(validFinal, afterValidFinal.result)
        assertTrue(shouldRecordSearch(afterValidFinal, second.activeRequestId, "batman", validFinal))
    }

    @Test
    fun clearingQueryBelowMinLengthInvalidatesInFlightRequest() {
        val active = beginSearch(SearchUiState(), "matrix")
        val cleared = beginSearch(active, " m ")

        assertEquals("", cleared.activeQuery)
        assertFalse(cleared.searching)
        assertNull(cleared.result)
        assertNull(cleared.error)
        assertTrue(cleared.activeRequestId > active.activeRequestId)

        val lateResult = UnifiedSearchResult(
            query = "matrix",
            items = listOf(item(Ott.NF, "nf1")),
            countsByOtt = mapOf(Ott.NF to 1),
            failedOtts = emptySet(),
            pendingOtts = emptySet(),
        )
        assertEquals(cleared, applySearchUpdate(cleared, active.activeRequestId, "matrix", lateResult, isFinal = true))
        assertFalse(shouldRecordSearch(cleared, active.activeRequestId, "matrix", lateResult))
    }

    @Test
    fun totalFailureFormatsProvidersInCanonicalOrder() {
        val state = beginSearch(SearchUiState(), "missing")
        val failed = UnifiedSearchResult(
            query = "missing",
            items = emptyList(),
            countsByOtt = emptyMap(),
            failedOtts = setOf(Ott.ANIME, Ott.PV, Ott.NF),
            pendingOtts = emptySet(),
        )

        val updated = applySearchUpdate(state, state.activeRequestId, "missing", failed, isFinal = true)
        assertFalse(updated.searching)
        assertEquals(
            "Couldn't check Netflix, Prime Video, Anime. Please try again.",
            updated.error,
        )
        assertFalse(shouldRecordSearch(updated, state.activeRequestId, "missing", failed))
    }
}
