package com.personal.mirror.data.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import kotlinx.coroutines.withTimeout

@OptIn(ExperimentalCoroutinesApi::class)
class CollectSearchResultsTest {
    private fun item(ott: Ott, id: String) = SearchItem(
        id = id,
        ott = ott,
        title = id,
        poster = "https://example.com/$id.jpg",
        isPortrait = ott == Ott.HS || ott == Ott.ANIME,
    )

    @Test
    fun slowAnimeDoesNotDelayFirstNonEmptyUpdate() = runTest {
        val animeGate = CompletableDeferred<List<SearchItem>>()
        val updates = mutableListOf<UnifiedSearchResult>()

        val job = async {
            collectSearchResults(
                query = "dune",
                platforms = listOf(Ott.NF, Ott.PV, Ott.HS, Ott.ANIME),
                search = { ott ->
                    when (ott) {
                        Ott.VEGA -> emptyList()
                        Ott.NF -> listOf(item(Ott.NF, "nf1"), item(Ott.NF, "nf2"))
                        Ott.PV -> listOf(item(Ott.PV, "pv1"))
                        Ott.HS -> emptyList()
                        Ott.ANIME -> animeGate.await()
                    }
                },
                onUpdate = { updates.add(it) },
            )
        }

        advanceUntilIdle()

        assertTrue("expected collectSearchResults to stay active while anime is pending", job.isActive)
        assertEquals(listOf(4, 3, 2, 1), updates.map { it.pendingOtts.size })
        assertEquals(setOf(Ott.ANIME), updates.last().pendingOtts)
        assertEquals(0, updates.last().countsByOtt[Ott.HS])
        val firstNonEmpty = updates.firstOrNull { it.items.isNotEmpty() }
        assertNotNull("expected a non-empty update before anime completed", firstNonEmpty)
        assertEquals("dune", firstNonEmpty!!.query)
        assertTrue(firstNonEmpty.items.any { it.ott == Ott.NF || it.ott == Ott.PV })
        assertFalse(firstNonEmpty.items.any { it.ott == Ott.ANIME })
        assertFalse(Ott.ANIME in firstNonEmpty.countsByOtt)
        assertFalse(Ott.ANIME in firstNonEmpty.failedOtts)

        animeGate.complete(listOf(item(Ott.ANIME, "an1")))
        advanceUntilIdle()

        val final = job.await()
        assertTrue(final.items.any { it.ott == Ott.ANIME && it.id == "an1" })
        assertEquals(mapOf(Ott.NF to 2, Ott.PV to 1, Ott.HS to 0, Ott.ANIME to 1), final.countsByOtt)
        assertTrue(final.failedOtts.isEmpty())
        assertEquals(final, updates.last())
    }

    @Test
    fun slowNetflixDoesNotDelayPrimeHotstarOrAnimeUpdates() = runTest {
        val netflixGate = CompletableDeferred<List<SearchItem>>()
        val updates = mutableListOf<UnifiedSearchResult>()

        val job = async {
            collectSearchResults(
                query = "dune",
                platforms = listOf(Ott.NF, Ott.PV, Ott.HS, Ott.ANIME),
                search = { ott ->
                    when (ott) {
                        Ott.VEGA -> emptyList()
                        Ott.NF -> netflixGate.await()
                        Ott.PV -> listOf(item(Ott.PV, "pv1"))
                        Ott.HS -> listOf(item(Ott.HS, "hs1"))
                        Ott.ANIME -> listOf(item(Ott.ANIME, "an1"))
                    }
                },
                onUpdate = { updates.add(it) },
            )
        }

        advanceUntilIdle()

        assertTrue("expected search to remain active while Netflix is pending", job.isActive)
        val latest = updates.last()
        assertEquals(setOf(Ott.NF), latest.pendingOtts)
        assertEquals(mapOf(Ott.PV to 1, Ott.HS to 1, Ott.ANIME to 1), latest.countsByOtt)
        assertEquals(listOf("pv1", "hs1", "an1"), latest.items.map { it.id })

        netflixGate.complete(listOf(item(Ott.NF, "nf1")))
        advanceUntilIdle()

        val final = job.await()
        assertTrue(final.pendingOtts.isEmpty())
        assertEquals(listOf("nf1", "pv1", "hs1", "an1"), final.items.map { it.id })
        assertEquals(mapOf(Ott.NF to 1, Ott.PV to 1, Ott.HS to 1, Ott.ANIME to 1), final.countsByOtt)
    }

    @Test
    fun finalResultInterleavesDeterministicallyAcrossPlatforms() = runTest {
        val gates = Ott.entries.associateWith { CompletableDeferred<List<SearchItem>>() }
        val updates = mutableListOf<UnifiedSearchResult>()

        val job = async {
            collectSearchResults(
                query = "dune",
                platforms = listOf(Ott.NF, Ott.PV, Ott.HS, Ott.ANIME),
                search = { ott -> gates.getValue(ott).await() },
                onUpdate = { updates.add(it) },
            )
        }

        // Complete in reverse platform order to ensure final ordering follows `platforms`.
        gates.getValue(Ott.ANIME).complete(listOf(item(Ott.ANIME, "an1"), item(Ott.ANIME, "an2")))
        advanceUntilIdle()
        gates.getValue(Ott.HS).complete(listOf(item(Ott.HS, "hs1"), item(Ott.HS, "hs2")))
        advanceUntilIdle()
        gates.getValue(Ott.PV).complete(listOf(item(Ott.PV, "pv1")))
        advanceUntilIdle()
        gates.getValue(Ott.NF).complete(listOf(item(Ott.NF, "nf1"), item(Ott.NF, "nf2"), item(Ott.NF, "nf3")))
        advanceUntilIdle()

        val final = job.await()
        assertEquals("dune", final.query)
        assertEquals(
            listOf("nf1", "pv1", "hs1", "an1", "nf2", "hs2", "an2", "nf3"),
            final.items.map { it.id },
        )
        assertEquals(
            listOf(Ott.NF, Ott.PV, Ott.HS, Ott.ANIME, Ott.NF, Ott.HS, Ott.ANIME, Ott.NF),
            final.items.map { it.ott },
        )
        assertEquals(mapOf(Ott.NF to 3, Ott.PV to 1, Ott.HS to 2, Ott.ANIME to 2), final.countsByOtt)
        assertTrue(final.failedOtts.isEmpty())
        assertEquals(final, updates.last())
    }

    @Test
    fun failedProvidersAreTrackedAndSuccessfulResultsPreserved() = runTest {
        val updates = mutableListOf<UnifiedSearchResult>()

        val final = collectSearchResults(
            query = "dune",
            platforms = listOf(Ott.NF, Ott.PV, Ott.HS, Ott.ANIME),
            search = { ott ->
                when (ott) {
                    Ott.VEGA -> emptyList()
                    Ott.NF -> listOf(item(Ott.NF, "nf1"), item(Ott.NF, "nf2"))
                    Ott.PV -> throw IOException("timeout")
                    Ott.HS -> throw NetMirrorException.Upstream(503, "unavailable")
                    Ott.ANIME -> listOf(item(Ott.ANIME, "an1"))
                }
            },
            onUpdate = { updates.add(it) },
        )

        assertEquals("dune", final.query)
        assertEquals(setOf(Ott.PV, Ott.HS), final.failedOtts)
        assertEquals(mapOf(Ott.NF to 2, Ott.ANIME to 1), final.countsByOtt)
        assertEquals(listOf("nf1", "an1", "nf2"), final.items.map { it.id })
        assertTrue(updates.isNotEmpty())
        assertEquals(final, updates.last())
    }

    @Test
    fun callerCancellationPropagatesAndCancelsInFlightSearches() = runTest {
        val animeStarted = CompletableDeferred<Unit>()
        var animeCancelled = false
        val updates = mutableListOf<UnifiedSearchResult>()

        val job = async {
            collectSearchResults(
                query = "dune",
                platforms = listOf(Ott.NF, Ott.ANIME),
                search = { ott ->
                    when (ott) {
                        Ott.NF -> listOf(item(Ott.NF, "nf1"))
                        Ott.ANIME -> {
                            animeStarted.complete(Unit)
                            try {
                                awaitCancellation()
                            } finally {
                                animeCancelled = true
                            }
                        }
                        else -> emptyList()
                    }
                },
                onUpdate = { updates.add(it) },
            )
        }

        advanceUntilIdle()
        assertTrue(animeStarted.isCompleted)
        assertTrue(job.isActive)

        job.cancelAndJoin()

        assertTrue(job.isCancelled)
        assertTrue("expected in-flight anime search to be cancelled", animeCancelled)
        assertTrue("cancelled provider must not be recorded as failed", updates.none { Ott.ANIME in it.failedOtts })
    }

    @Test
    fun providerTimeoutDoesNotCancelOtherMatches() = runTest {
        val result = collectSearchResults(
            query = "dune",
            platforms = listOf(Ott.NF, Ott.ANIME),
            search = { ott ->
                if (ott == Ott.ANIME) withTimeout(100) { awaitCancellation() }
                listOf(item(ott, "nf1"))
            },
            onUpdate = {},
        )
        assertEquals(setOf(Ott.ANIME), result.failedOtts)
        assertEquals("nf1", result.items.single().id)
    }

    @Test
    fun providerCancellationExceptionIsPropagated() = runTest {
        val updates = mutableListOf<UnifiedSearchResult>()

        try {
            collectSearchResults(
                query = "dune",
                platforms = listOf(Ott.NF, Ott.PV),
                search = { ott ->
                    when (ott) {
                        Ott.NF -> listOf(item(Ott.NF, "nf1"))
                        Ott.PV -> throw CancellationException("provider cancelled")
                        else -> emptyList()
                    }
                },
                onUpdate = { updates.add(it) },
            )
            fail("Expected CancellationException to propagate")
        } catch (_: CancellationException) {
            // expected
        }

        assertTrue("cancelled provider must not be recorded as failed", updates.none { Ott.PV in it.failedOtts })
    }
}
