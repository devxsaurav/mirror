package com.personal.mirror.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive

/**
 * Tracks monotonic request identity for asynchronous stream resolution and anime fallback
 * recovery so cancelled or stale same-ID jobs can never mutate active playback or retry state.
 */
class StreamRequestGuard {
    data class Token(
        val id: Long,
        val contentId: String,
        val isAnimeRecovery: Boolean,
    )

    private val lock = Any()
    private var nextId: Long = 0L
    private var activeToken: Token? = null

    val isAnimeRecoveryInFlight: Boolean
        get() = synchronized(lock) { activeToken?.isAnimeRecovery == true }

    fun begin(contentId: String, isAnimeRecovery: Boolean = false): Token = synchronized(lock) {
        val token = Token(
            id = ++nextId,
            contentId = contentId,
            isAnimeRecovery = isAnimeRecovery,
        )
        activeToken = token
        token
    }

    fun invalidate() = synchronized(lock) {
        ++nextId
        activeToken = null
    }

    fun isCurrent(token: Token, currentContentId: String?): Boolean = synchronized(lock) {
        activeToken == token && currentContentId == token.contentId
    }

    fun completeIfCurrent(token: Token, currentContentId: String?): Boolean = synchronized(lock) {
        if (activeToken != token || currentContentId != token.contentId) return false
        if (token.isAnimeRecovery) {
            activeToken = token.copy(isAnimeRecovery = false)
        }
        true
    }

    fun clearIfCancelled(token: Token) = synchronized(lock) {
        if (activeToken == token) {
            activeToken = null
        }
    }

    suspend fun <T> execute(
        token: Token,
        currentContentId: () -> String?,
        block: suspend () -> T,
        onSuccess: (T) -> Unit,
        onFailure: (Throwable) -> Unit,
    ) {
        val value = try {
            val result = block()
            currentCoroutineContext().ensureActive()
            result
        } catch (ce: CancellationException) {
            clearIfCancelled(token)
            throw ce
        } catch (err: Throwable) {
            if (!currentCoroutineContext().isActive) {
                clearIfCancelled(token)
                currentCoroutineContext().ensureActive()
            }
            if (completeIfCurrent(token, currentContentId())) {
                onFailure(err)
            }
            return
        }
        if (completeIfCurrent(token, currentContentId())) {
            onSuccess(value)
        }
    }
}
