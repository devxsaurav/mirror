package com.personal.mirror.data.anime

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

/**
 * Callers asking for the same [K] at the same time share one run of the work. A caller that is
 * cancelled only stops waiting; the work is cancelled once nobody is left waiting for it.
 */
internal class SingleFlight<K : Any, V> {
    private class Flight<V> {
        lateinit var result: Deferred<V>
        var waiters = 0
    }

    private val lock = Any()
    private val flights = HashMap<K, Flight<V>>()

    /**
     * [block] gets `publish`, which runs its argument only if this run has not been detached in the
     * meantime, so that superseded work cannot write into a cache.
     */
    suspend fun join(key: K, block: suspend (publish: (() -> Unit) -> Unit) -> V): V {
        val flight = synchronized(lock) {
            val running = flights[key]?.takeUnless { it.result.isCompleted }
            val joined = running ?: Flight<V>().also { new ->
                // Not tied to the first caller, which may leave while others are still waiting.
                new.result = CoroutineScope(SupervisorJob() + Dispatchers.Default).async(start = CoroutineStart.LAZY) {
                    block { write -> synchronized(lock) { if (flights[key] === new) write() } }
                }
                flights[key] = new
            }
            joined.waiters++
            joined
        }
        try {
            return flight.result.await()
        } finally {
            synchronized(lock) {
                flight.waiters--
                if (flight.waiters == 0 || flight.result.isCompleted) {
                    if (flights[key] === flight) flights.remove(key)
                    if (!flight.result.isCompleted) flight.result.cancel()
                }
            }
        }
    }

    /** Later callers start afresh. Those already waiting still get their answer. */
    fun detach(predicate: (K) -> Boolean = { true }) {
        synchronized(lock) { flights.keys.removeAll(predicate) }
    }
}
