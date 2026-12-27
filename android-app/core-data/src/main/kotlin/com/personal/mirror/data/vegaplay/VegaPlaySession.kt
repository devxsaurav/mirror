package com.personal.mirror.data.vegaplay

import android.content.Intent
import com.personal.mirror.data.api.EpisodeItem
import com.personal.mirror.data.api.NetMirrorClient
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.local.LocalRepository
import com.personal.mirror.data.local.NextEpisodeRef
import com.personal.mirror.data.local.ProfileSession
import com.personal.mirror.player.PlayRequest

/**
 * What is playing in a [VegaPlayer], kept in step with the site's own episode switching and saved
 * to the viewer's history like any other title.
 */
class VegaPlaySession(
    request: PlayRequest,
    private val local: LocalRepository,
    private val api: NetMirrorClient,
    val owner: ProfileSession,
) {
    var request: PlayRequest = request
        private set
    var episodes: List<EpisodeItem> = request.queue
        private set
    private var last = VegaPlayerState()
    private var savedAtMs = -1L

    val nextEpisode: EpisodeItem?
        get() = episodes.getOrNull(episodes.indexOfFirst { it.id == request.contentId } + 1)
            ?.takeIf { request.isSeries && episodes.any { ep -> ep.id == request.contentId } }

    /** Fills [episodes] when playback was started without its season. */
    suspend fun loadEpisodes() {
        val season = request.seasonId
        if (!request.isSeries || season.isBlank() || episodes.any { it.id == request.contentId }) return
        val loaded = api.season(Ott.VEGA, season).items
        if (request.seasonId != season) return
        episodes = loaded
        applyEpisode(request.seasonNum, request.episodeNum)
    }

    /** Returns true when the player moved to another episode. */
    fun onState(state: VegaPlayerState): Boolean {
        val season = state.season
        val episode = state.episode
        val moved = request.isSeries && season != null && episode != null &&
            (season != request.seasonNum || episode != request.episodeNum)
        if (moved) {
            // The reading already belongs to the new episode, so the old one keeps its last save.
            save()
            applyEpisode(season!!, episode!!)
            savedAtMs = -1
        }
        last = state
        val due = savedAtMs < 0 || kotlin.math.abs(state.positionMs - savedAtMs) >= SAVE_EVERY_MS
        if (state.started && (due || state.paused || state.ended)) save()
        return moved
    }

    fun select(episode: EpisodeItem) {
        save()
        applyEpisode(request.seasonNum, episode.num)
        last = VegaPlayerState()
        savedAtMs = -1
    }

    private fun applyEpisode(season: Int, number: Int) {
        val seasonId = "${request.titleId}:$season"
        if (seasonId != request.seasonId) episodes = emptyList()
        val item = episodes.firstOrNull { it.num == number }
        request = request.copy(
            contentId = "$seasonId:$number",
            seasonId = seasonId,
            seasonNum = season,
            episodeNum = number,
            episodeTitle = item?.title.orEmpty(),
            stillUrl = item?.still?.takeIf { it.isNotBlank() } ?: request.backdrop,
            startPositionMs = 0,
        )
    }

    /** Saves the last reading; safe to call at any time. */
    fun save() {
        val state = last
        if (!state.started || state.durationMs <= 0) return
        val position = if (state.ended) state.durationMs else state.positionMs
        if (position == savedAtMs) return
        savedAtMs = position
        val req = request
        local.recordProgressAsync(
            ott = req.ott,
            titleId = req.titleId,
            title = req.title,
            isSeries = req.isSeries,
            poster = req.poster,
            backdrop = req.backdrop,
            contentId = req.contentId,
            seasonId = req.seasonId,
            seasonNum = req.seasonNum,
            episodeNum = req.episodeNum,
            episodeTitle = req.episodeTitle,
            stillUrl = req.stillUrl,
            positionMs = position,
            durationMs = state.durationMs,
            nextEpisode = nextEpisode?.let {
                NextEpisodeRef(it.id, req.seasonId, req.seasonNum, it.num, it.title, it.still)
            },
            owner = owner,
        )
    }

    /** Where to pick up again after a failure or a recreated screen. */
    val resumeMs: Long get() = if (last.started) last.positionMs else request.startPositionMs

    companion object {
        private const val SAVE_EVERY_MS = 5_000L
        private const val P = "com.personal.mirror.vegaplay."

        fun Intent.putPlayRequest(req: PlayRequest): Intent = this
            .putExtra(P + "titleId", req.titleId)
            .putExtra(P + "title", req.title)
            .putExtra(P + "isSeries", req.isSeries)
            .putExtra(P + "poster", req.poster)
            .putExtra(P + "backdrop", req.backdrop)
            .putExtra(P + "contentId", req.contentId)
            .putExtra(P + "seasonId", req.seasonId)
            .putExtra(P + "seasonNum", req.seasonNum)
            .putExtra(P + "episodeNum", req.episodeNum)
            .putExtra(P + "episodeTitle", req.episodeTitle)
            .putExtra(P + "stillUrl", req.stillUrl)
            .putExtra(P + "startMs", req.startPositionMs)

        /** Null when the intent doesn't hold something VegaPlay can play. */
        fun Intent.playRequest(): PlayRequest? {
            fun text(key: String) = getStringExtra(P + key).orEmpty()
            val contentId = text("contentId")
            if (VegaPlayUrls.player(contentId) == null) return null
            return PlayRequest(
                ott = Ott.VEGA,
                titleId = text("titleId"),
                title = text("title"),
                isSeries = getBooleanExtra(P + "isSeries", false),
                poster = text("poster"),
                backdrop = text("backdrop"),
                contentId = contentId,
                seasonId = text("seasonId"),
                seasonNum = getIntExtra(P + "seasonNum", 0),
                episodeNum = getIntExtra(P + "episodeNum", 0),
                episodeTitle = text("episodeTitle"),
                stillUrl = text("stillUrl"),
                startPositionMs = getLongExtra(P + "startMs", 0),
            )
        }
    }
}
