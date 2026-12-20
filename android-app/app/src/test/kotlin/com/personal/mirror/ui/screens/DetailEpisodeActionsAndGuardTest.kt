package com.personal.mirror.ui.screens

import com.personal.mirror.data.api.EpisodeItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DetailEpisodeActionsAndGuardTest {
    private val onePiecePage21 = (1001..1050).map { num ->
        EpisodeItem(
            id = "21:sub:$num",
            num = num,
            title = "Episode $num",
            desc = "",
            runtime = "24 min",
            still = "",
        )
    }

    @Test
    fun animeJumpAndGridSelectionAlwaysTargetActionCardInsteadOfDistantRow() {
        val gridJump = resolveEpisodeScrollTarget(
            isAnime = true,
            targetedCardShown = true,
            episodes = onePiecePage21,
            targetEpisodeId = "21:sub:1048",
            isGrid = true,
            gridColumns = 5,
            hasLoadEarlierItem = true,
        )
        assertEquals(EpisodeScrollTarget(index = 3, expectedKey = "anime_targeted_ep"), gridJump)

        val listJump = resolveEpisodeScrollTarget(
            isAnime = true,
            targetedCardShown = true,
            episodes = onePiecePage21,
            targetEpisodeId = "21:sub:1048",
            isGrid = false,
            gridColumns = 5,
            hasLoadEarlierItem = true,
        )
        assertEquals(EpisodeScrollTarget(index = 3, expectedKey = "anime_targeted_ep"), listJump)
    }

    @Test
    fun scrollTargetFallsBackToExactRowAndKeyWhenNoTargetedCardIsShown() {
        // Episode 1011 is index 10 -> row 2 (starts at index 10 = ep 1011) in 5-col grid -> header(3) + 2 = 5
        val gridFallback = resolveEpisodeScrollTarget(
            isAnime = true,
            targetedCardShown = false,
            episodes = onePiecePage21,
            targetEpisodeId = "21:sub:1012",
            isGrid = true,
            gridColumns = 5,
            hasLoadEarlierItem = true,
        )
        assertEquals(EpisodeScrollTarget(index = 5, expectedKey = "ep_grid_21:sub:1011"), gridFallback)

        val nonAnimeWithLoadEarlier = resolveEpisodeScrollTarget(
            isAnime = false,
            targetedCardShown = false,
            episodes = onePiecePage21,
            targetEpisodeId = "21:sub:1003",
            isGrid = false,
            gridColumns = 5,
            hasLoadEarlierItem = true,
        )
        assertEquals(EpisodeScrollTarget(index = 6, expectedKey = "ep_21:sub:1003"), nonAnimeWithLoadEarlier)

        val nonAnimeWithoutLoadEarlier = resolveEpisodeScrollTarget(
            isAnime = false,
            targetedCardShown = false,
            episodes = onePiecePage21,
            targetEpisodeId = "21:sub:1003",
            isGrid = false,
            gridColumns = 5,
            hasLoadEarlierItem = false,
        )
        assertEquals(EpisodeScrollTarget(index = 5, expectedKey = "ep_21:sub:1003"), nonAnimeWithoutLoadEarlier)

        val animeWithCastCard = resolveEpisodeScrollTarget(
            isAnime = true,
            targetedCardShown = true,
            episodes = onePiecePage21,
            targetEpisodeId = "21:sub:1048",
            isGrid = true,
            gridColumns = 5,
            hasLoadEarlierItem = true,
            hasCastItem = true,
        )
        assertEquals(EpisodeScrollTarget(index = 4, expectedKey = "anime_targeted_ep"), animeWithCastCard)

        val nonAnimeWithCastRow = resolveEpisodeScrollTarget(
            isAnime = false,
            targetedCardShown = false,
            episodes = onePiecePage21,
            targetEpisodeId = "21:sub:1003",
            isGrid = false,
            gridColumns = 5,
            hasLoadEarlierItem = false,
            hasCastItem = true,
        )
        assertEquals(EpisodeScrollTarget(index = 6, expectedKey = "ep_21:sub:1003"), nonAnimeWithCastRow)

        assertNull(
            resolveEpisodeScrollTarget(
                isAnime = false,
                targetedCardShown = false,
                episodes = onePiecePage21,
                targetEpisodeId = "21:sub:9999",
                isGrid = false,
                gridColumns = 5,
                hasLoadEarlierItem = false,
            ),
        )
    }

    @Test
    fun rangeRequestSupersededByJumpIgnoresStaleSuccessAndFailureAndPreservesJumpState() = runTest {
        val guard = EpisodePageRequestGuard()
        val seasonId = "21:sub"
        val rangeStarted = CompletableDeferred<Unit>()
        val jumpDeferred = CompletableDeferred<String>()
        val events = mutableListOf<String>()
        var rangeCancellationPropagated = false
        var jumping = false
        var loading = true
        var episodesError: String? = null
        var loadedPage = ""

        val rangeToken = guard.begin(seasonId, page = 2, kind = EpisodeRequestKind.RANGE)
        assertTrue(guard.isInFlight(seasonId, page = 2, kind = EpisodeRequestKind.RANGE))
        assertFalse(guard.isInFlight(seasonId, page = 5, kind = EpisodeRequestKind.RANGE))

        val rangeJob = launch {
            try {
                guard.execute(
                    token = rangeToken,
                    currentSeasonId = { seasonId },
                    block = {
                        rangeStarted.complete(Unit)
                        CompletableDeferred<String>().await()
                    },
                    onSuccess = {
                        events.add("stale-range-success:$it")
                        loadedPage = it
                    },
                    onFailure = { err ->
                        events.add("stale-range-failure:${err.message}")
                        episodesError = err.message
                    },
                    onComplete = { loading = false },
                )
            } catch (ce: CancellationException) {
                rangeCancellationPropagated = true
                throw ce
            }
        }
        rangeStarted.await()

        // Jump supersedes in-flight range request before cancelling it.
        val jumpToken = guard.begin(seasonId, page = 21, kind = EpisodeRequestKind.JUMP, episodeNum = 1011)
        rangeJob.cancel()
        loading = false
        jumping = true

        assertTrue(guard.isInFlight(seasonId, page = 21, kind = EpisodeRequestKind.JUMP, episodeNum = 1011))
        assertFalse(guard.isInFlight(seasonId, page = 21, kind = EpisodeRequestKind.JUMP, episodeNum = 1012))

        val jumpJob = launch {
            guard.execute(
                token = jumpToken,
                currentSeasonId = { seasonId },
                block = { jumpDeferred.await() },
                onSuccess = {
                    events.add("jump-success:$it")
                    loadedPage = it
                },
                onFailure = { err ->
                    events.add("jump-failure:${err.message}")
                    episodesError = err.message
                },
                onComplete = { jumping = false },
            )
        }
        advanceUntilIdle()

        assertTrue(rangeCancellationPropagated)
        assertTrue(events.isEmpty())
        assertTrue(jumping)
        assertFalse(loading)
        assertNull(episodesError)
        assertTrue(guard.hasActiveRequest())

        jumpDeferred.complete("page-21")
        advanceUntilIdle()

        assertTrue(jumpJob.isCompleted)
        assertEquals(listOf("jump-success:page-21"), events)
        assertEquals("page-21", loadedPage)
        assertFalse(jumping)
        assertNull(episodesError)
        assertFalse(guard.hasActiveRequest())
    }

    @Test
    fun staleJumpErrorAndSuccessAreDroppedWhenSupersededByRangeOrSeasonChange() = runTest {
        val guard = EpisodePageRequestGuard()
        var currentSeasonId = "21:sub"
        val events = mutableListOf<String>()

        val jumpToken = guard.begin("21:sub", page = 21, kind = EpisodeRequestKind.JUMP, episodeNum = 1011)
        val rangeToken = guard.begin("21:sub", page = 3, kind = EpisodeRequestKind.RANGE)

        // Late non-cancellation failure from superseded jump must be ignored.
        guard.execute(
            token = jumpToken,
            currentSeasonId = { currentSeasonId },
            block = { throw IllegalStateException("timeout") },
            onSuccess = { events.add("stale-jump-success") },
            onFailure = { events.add("stale-jump-failure") },
            onComplete = { events.add("stale-jump-complete") },
        )
        assertTrue(events.isEmpty())
        assertTrue(guard.hasActiveRequest())

        // Audio edition / season switches while range request is in flight.
        currentSeasonId = "21:dub"
        guard.execute(
            token = rangeToken,
            currentSeasonId = { currentSeasonId },
            block = { "sub-page-3" },
            onSuccess = { events.add("stale-season-success") },
            onFailure = { events.add("stale-season-failure") },
            onComplete = { events.add("stale-season-complete") },
        )
        assertTrue(events.isEmpty())
        assertFalse(guard.hasActiveRequest())
    }

    @Test
    fun invalidateAndExternalCancellationClearActiveFlagWithoutEmittingErrors() = runTest {
        val guard = EpisodePageRequestGuard()
        val seasonId = "21:sub"
        val started = CompletableDeferred<Unit>()
        var callbacks = 0
        var propagated = false

        val token = guard.begin(seasonId, page = 4, kind = EpisodeRequestKind.RANGE)
        val job = launch {
            try {
                guard.execute(
                    token = token,
                    currentSeasonId = { seasonId },
                    block = {
                        started.complete(Unit)
                        CompletableDeferred<String>().await()
                    },
                    onSuccess = { callbacks++ },
                    onFailure = { callbacks++ },
                    onComplete = { callbacks++ },
                )
            } catch (ce: CancellationException) {
                propagated = true
                throw ce
            }
        }
        started.await()
        guard.invalidate()
        job.cancel()
        advanceUntilIdle()

        assertTrue(propagated)
        assertEquals(0, callbacks)
        assertFalse(guard.hasActiveRequest())

        val lateToken = guard.begin(seasonId, page = 5, kind = EpisodeRequestKind.RANGE)
        guard.invalidate()
        guard.execute(
            token = lateToken,
            currentSeasonId = { seasonId },
            block = { throw IllegalStateException("late") },
            onSuccess = { callbacks++ },
            onFailure = { callbacks++ },
            onComplete = { callbacks++ },
        )
        assertEquals(0, callbacks)
        assertFalse(guard.hasActiveRequest())
    }
}
