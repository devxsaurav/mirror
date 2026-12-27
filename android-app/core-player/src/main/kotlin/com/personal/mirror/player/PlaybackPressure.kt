package com.personal.mirror.player

import androidx.media3.common.Player

/**
 * How much bandwidth playback needs back from background transfers. Players report here and the
 * downloader reads [downloadCap] before each request.
 */
object PlaybackPressure {
    private const val NORMAL_CAP = 24
    private const val BUFFERING_CAP = 4

    private val buffering = HashSet<Any>()

    fun downloadCap(): Int = synchronized(buffering) {
        if (buffering.isEmpty()) NORMAL_CAP else BUFFERING_CAP
    }

    fun report(owner: Any, isBuffering: Boolean) {
        synchronized(buffering) { if (isBuffering) buffering.add(owner) else buffering.remove(owner) }
    }

    fun release(owner: Any) = report(owner, false)

    /** Keeps [player]'s state reported. Call [release] with the same player when it is released. */
    fun listener(player: Player): Player.Listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) = update()
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = update()
        private fun update() = report(player, player.playbackState == Player.STATE_BUFFERING && player.playWhenReady)
    }
}
