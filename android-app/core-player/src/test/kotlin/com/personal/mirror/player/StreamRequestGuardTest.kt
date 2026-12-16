package com.personal.mirror.player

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
class StreamRequestGuardTest {
    @Test
    fun cancellingSupersededSameIdRequestPropagatesCancellationAndPreservesActiveRetryState() = runTest {
        val guard = StreamRequestGuard()
        val contentId = "1:sub:1"
        val firstStarted = CompletableDeferred<Unit>()
        val secondResult = CompletableDeferred<String>()
        var firstCancellationPropagated = false
        var firstCallbacks = 0
        var activeError: String? = null
        var activeStream: String? = null

        val token1 = guard.begin(contentId, isAnimeRecovery = true)
        assertTrue(guard.isAnimeRecoveryInFlight)

        val job1 = launch {
            try {
                guard.execute(
                    token = token1,
                    currentContentId = { contentId },
                    block = {
                        firstStarted.complete(Unit)
                        CompletableDeferred<String>().await()
                    },
                    onSuccess = {
                        firstCallbacks++
                        activeStream = it
                    },
                    onFailure = { err ->
                        firstCallbacks++
                        activeError = err.message
                    },
                )
            } catch (ce: CancellationException) {
                firstCancellationPropagated = true
                throw ce
            }
        }
        firstStarted.await()

        // Same-ID retry/recovery supersedes job1 before cancelling it.
        val token2 = guard.begin(contentId, isAnimeRecovery = true)
        job1.cancel()

        val job2 = launch {
            guard.execute(
                token = token2,
                currentContentId = { contentId },
                block = { secondResult.await() },
                onSuccess = { activeStream = it },
                onFailure = { activeError = it.message },
            )
        }
        advanceUntilIdle()

        assertTrue(job1.isCancelled)
        assertTrue(firstCancellationPropagated)
        assertEquals(0, firstCallbacks)
        assertNull(activeError)
        assertTrue(guard.isAnimeRecoveryInFlight)

        secondResult.complete("fallback-stream")
        advanceUntilIdle()

        assertTrue(job2.isCompleted)
        assertEquals("fallback-stream", activeStream)
        assertNull(activeError)
        assertFalse(guard.isAnimeRecoveryInFlight)
    }

    @Test
    fun staleSameIdSuccessAndFailureAreIgnoredAndChainedRecoveryCanStartOnSuccess() = runTest {
        val guard = StreamRequestGuard()
        val contentId = "1:sub:1"
        val token1 = guard.begin(contentId, isAnimeRecovery = true)
        val token2 = guard.begin(contentId, isAnimeRecovery = true)
        val events = mutableListOf<String>()

        guard.execute(
            token = token1,
            currentContentId = { contentId },
            block = { "stale-stream" },
            onSuccess = { events.add("stale-success:$it") },
            onFailure = { events.add("stale-failure:${it.message}") },
        )
        guard.execute(
            token = token1,
            currentContentId = { contentId },
            block = { throw IllegalStateException("stale-error") },
            onSuccess = { events.add("stale-success-2") },
            onFailure = { events.add("stale-failure-2:${it.message}") },
        )

        assertTrue(events.isEmpty())
        assertTrue(guard.isAnimeRecoveryInFlight)

        var recoveryInFlightDuringSuccess = true
        var chainedToken: StreamRequestGuard.Token? = null
        guard.execute(
            token = token2,
            currentContentId = { contentId },
            block = { "fresh-stream" },
            onSuccess = {
                events.add("fresh-success:$it")
                recoveryInFlightDuringSuccess = guard.isAnimeRecoveryInFlight
                // Simulates applyResolvedStream triggering another anime provider fallback.
                chainedToken = guard.begin(contentId, isAnimeRecovery = true)
            },
            onFailure = { events.add("fresh-failure:${it.message}") },
        )

        assertEquals(listOf("fresh-success:fresh-stream"), events)
        assertFalse(recoveryInFlightDuringSuccess)
        assertTrue(guard.isAnimeRecoveryInFlight)
        assertTrue(guard.isCurrent(chainedToken!!, contentId))
    }

    @Test
    fun externalCancellationOfActiveRecoveryClearsInFlightFlagWithoutCallingFailure() = runTest {
        val guard = StreamRequestGuard()
        val contentId = "1:sub:2"
        val started = CompletableDeferred<Unit>()
        var failureCalled = false
        var propagated = false

        val token = guard.begin(contentId, isAnimeRecovery = true)
        val job = launch {
            try {
                guard.execute(
                    token = token,
                    currentContentId = { contentId },
                    block = {
                        started.complete(Unit)
                        CompletableDeferred<String>().await()
                    },
                    onSuccess = { failureCalled = true },
                    onFailure = { failureCalled = true },
                )
            } catch (ce: CancellationException) {
                propagated = true
                throw ce
            }
        }
        started.await()
        job.cancel()
        advanceUntilIdle()

        assertTrue(propagated)
        assertFalse(failureCalled)
        assertFalse(guard.isAnimeRecoveryInFlight)
    }

    @Test
    fun invalidateDropsActiveRequestSoStaleResultsAreIgnored() = runTest {
        val guard = StreamRequestGuard()
        val contentId = "1:sub:3"
        val token = guard.begin(contentId, isAnimeRecovery = true)
        var called = false

        guard.invalidate()
        assertFalse(guard.isAnimeRecoveryInFlight)

        guard.execute(
            token = token,
            currentContentId = { contentId },
            block = { "late-stream" },
            onSuccess = { called = true },
            onFailure = { called = true },
        )
        guard.execute(
            token = token,
            currentContentId = { contentId },
            block = { throw IllegalStateException("late-failure") },
            onSuccess = { called = true },
            onFailure = { called = true },
        )

        assertFalse(called)
        assertFalse(guard.isAnimeRecoveryInFlight)
    }
}
