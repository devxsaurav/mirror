package com.personal.mirror.player

import com.personal.mirror.data.api.EpisodeItem
import com.personal.mirror.data.api.Ott

data class PlayRequest(
    val ott: Ott,
    val titleId: String,
    val title: String,
    val isSeries: Boolean,
    val poster: String,
    val backdrop: String,
    val contentId: String,
    val seasonId: String,
    val seasonNum: Int,
    val episodeNum: Int,
    val episodeTitle: String,
    val stillUrl: String,
    val startPositionMs: Long,
    val queue: List<EpisodeItem> = emptyList(),
    val audioLangOverride: String = "",
    val subtitleLangOverride: String = "",
)
