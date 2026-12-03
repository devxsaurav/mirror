package com.personal.mirror.data.local

import com.personal.mirror.data.api.Ott
import org.junit.Assert.assertEquals
import org.junit.Test

class WatchHistoryMergeTest {
    private fun entry(
        ott: Ott = Ott.NF,
        titleId: String,
        posMs: Long,
        updatedAt: Long,
    ) = WatchHistoryEntry(
        ott = ott,
        titleId = titleId,
        title = "Title $titleId",
        isSeries = false,
        poster = "",
        backdrop = "",
        lastContentId = titleId,
        lastSeasonId = "",
        lastSeasonNum = 0,
        lastEpisodeNum = 0,
        lastEpisodeTitle = "",
        positionMs = posMs,
        durationMs = 7_200_000L,
        updatedAt = updatedAt,
    )

    @Test
    fun mergeReplacesExistingTitleAndMovesItToFront() {
        val list = listOf(
            entry(titleId = "B", posMs = 60_000L, updatedAt = 200L),
            entry(titleId = "A", posMs = 10_000L, updatedAt = 100L),
        )
        val updated = entry(titleId = "A", posMs = 45_123L, updatedAt = 300L)

        val merged = mergeWatchHistory(list, updated)

        assertEquals(2, merged.size)
        assertEquals("A", merged[0].titleId)
        assertEquals(45_123L, merged[0].positionMs)
        assertEquals("B", merged[1].titleId)
    }

    @Test
    fun mergeKeepsDifferentOttsDistinctForSameTitleId() {
        val list = listOf(entry(ott = Ott.NF, titleId = "101", posMs = 30_000L, updatedAt = 100L))
        val updated = entry(ott = Ott.PV, titleId = "101", posMs = 90_000L, updatedAt = 200L)

        val merged = mergeWatchHistory(list, updated)

        assertEquals(2, merged.size)
        assertEquals(Ott.PV, merged[0].ott)
        assertEquals(90_000L, merged[0].positionMs)
        assertEquals(Ott.NF, merged[1].ott)
        assertEquals(30_000L, merged[1].positionMs)
    }
}
