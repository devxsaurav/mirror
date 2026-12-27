package com.personal.mirror.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.personal.mirror.data.anime.AnimeEpisodeUxLogic
import com.personal.mirror.data.api.PosterItem
import com.personal.mirror.ui.theme.MirrorColors
import com.personal.mirror.ui.theme.MirrorDimens
import com.personal.mirror.ui.theme.TabularNumberStyle
import java.util.Locale

/**
 * Compact HiAnime-inspired status & genre filter chips for Anime Home.
 * Filters operate honestly over the loaded AniList home feed so browsing works offline with zero extra calls.
 */
@Composable
fun AnimeHomeFilterStrip(
    filters: List<String>,
    selectedFilter: String?,
    onSelectFilter: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (filters.isEmpty()) return

    LazyRow(
        contentPadding = PaddingValues(horizontal = MirrorDimens.ScreenHorizontal),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .fillMaxWidth()
            .selectableGroup(),
    ) {
        item(key = "anime_filter_all") {
            AnimeFilterChip(
                label = "All",
                selected = selectedFilter == null,
                onClick = { onSelectFilter(null) },
            )
        }
        items(items = filters, key = { "anime_filter_$it" }) { filter ->
            val selected = selectedFilter.equals(filter, ignoreCase = true)
            AnimeFilterChip(
                label = filter,
                selected = selected,
                onClick = { onSelectFilter(if (selected) null else filter) },
            )
        }
    }
}

@Composable
private fun AnimeFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = Modifier
            .defaultMinSize(minHeight = 40.dp)
            .clip(shape)
            .background(if (selected) MirrorColors.ActionPrimaryBg else MirrorColors.Surface1)
            .border(
                width = 0.75.dp,
                color = if (selected) MirrorColors.ActionPrimaryBg else MirrorColors.Hairline,
                shape = shape,
            )
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 13.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                color = if (selected) MirrorColors.ActionPrimaryFg else MirrorColors.TextSecondary,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            maxLines = 1,
            softWrap = false,
        )
    }
}

/**
 * Header for the filtered Anime Home list with honest scope copy and one-tap reset.
 */
@Composable
fun AnimeFilteredHeader(
    filterLabel: String,
    count: Int,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MirrorDimens.ScreenHorizontal),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = "$filterLabel · $count",
                style = MaterialTheme.typography.titleMedium.merge(TabularNumberStyle),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = "In this collection",
                style = MaterialTheme.typography.labelSmall.copy(color = MirrorColors.TextTertiary),
                maxLines = 1,
            )
        }

        Row(
            modifier = Modifier
                .defaultMinSize(minHeight = 40.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(MirrorColors.Surface2)
                .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(20.dp))
                .clickable(role = Role.Button, onClick = onClear)
                .semantics { contentDescription = "Clear $filterLabel filter" }
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = null,
                tint = MirrorColors.Accent,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = "Clear",
                style = MaterialTheme.typography.labelMedium.copy(
                    color = MirrorColors.TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                ),
                maxLines = 1,
            )
        }
    }
}

/**
 * Portrait anime card for HiAnime-inspired Trending and Airing shelves.
 * Uses strictly real AniList metadata (rank, episode count, airing status, format, score).
 */
@Composable
fun AnimePosterCard(
    item: PosterItem,
    rank: Int? = null,
    showAiringBadge: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val source = remember(item.poster) { PosterSource() }
    val shape = RoundedCornerShape(MirrorDimens.PosterRadius)
    val formatLabel = AnimeEpisodeUxLogic.formatAnimeFormatLabel(item.format)
    val shortScore = item.rating.substringBefore(" /").trim()
    val a11yLabel = buildString {
        if (rank != null) append("Number $rank, ")
        append(item.title.ifBlank { "Anime" })
        if (showAiringBadge && item.isAiring) append(", airing")
        if (item.episodeCount > 0) append(", ${item.episodeCount} episodes")
        if (formatLabel.isNotEmpty()) append(", $formatLabel")
        if (item.rating.isNotEmpty()) append(", score ${item.rating}")
    }

    Column(
        modifier = modifier
            .width(120.dp)
            .clip(shape)
            .semantics(mergeDescendants = true) { contentDescription = a11yLabel }
            .posterClick(source, onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(176.dp)
                .clip(shape)
                .background(MirrorColors.Surface2)
                .border(0.5.dp, MirrorColors.Hairline, shape),
        ) {
            MirrorImage(
                source = source,
                model = item.poster,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )

            if (rank != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xD60B0B0D))
                        .border(
                            0.5.dp,
                            if (rank <= 3) MirrorColors.Accent.copy(alpha = 0.7f) else MirrorColors.Hairline,
                            RoundedCornerShape(6.dp),
                        )
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = String.format(Locale.US, "%02d", rank),
                        style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                            color = if (rank <= 3) MirrorColors.Accent else MirrorColors.TextPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.5.sp,
                        ),
                    )
                }
            }

            if (item.episodeCount > 0 || (showAiringBadge && item.isAiring)) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(Color(0xD60B0B0D))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (showAiringBadge && item.isAiring) {
                        Box(
                            modifier = Modifier
                                .size(5.dp)
                                .clip(CircleShape)
                                .background(MirrorColors.Accent),
                        )
                    }
                    Text(
                        text = if (item.episodeCount > 0) "Ep ${item.episodeCount}" else "Airing",
                        style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                            color = MirrorColors.TextPrimary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 10.sp,
                        ),
                        maxLines = 1,
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        Text(
            text = item.title,
            style = MaterialTheme.typography.bodySmall.copy(
                color = MirrorColors.TextPrimary,
                fontWeight = FontWeight.Medium,
            ),
            minLines = 2,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )

        val metaParts = listOfNotNull(
            shortScore.takeIf { it.isNotEmpty() },
            formatLabel.takeIf { it.isNotEmpty() },
        )
        if (metaParts.isNotEmpty()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.padding(top = 1.dp),
            ) {
                if (shortScore.isNotEmpty()) {
                    Icon(
                        imageVector = Icons.Rounded.Star,
                        contentDescription = null,
                        tint = MirrorColors.Accent,
                        modifier = Modifier.size(11.dp),
                    )
                }
                Text(
                    text = metaParts.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                        color = MirrorColors.TextTertiary,
                        fontSize = 11.sp,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Compact HiAnime-inspired ranked row card used for Anime Home "All-time favourites" and filtered views.
 */
@Composable
fun AnimeCompactRankRow(
    item: PosterItem,
    rank: Int?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val formatLabel = AnimeEpisodeUxLogic.formatAnimeFormatLabel(item.format)
    val a11yLabel = buildString {
        if (rank != null) append("Rank $rank, ")
        append(item.title.ifBlank { "Anime" })
        if (item.isAiring) append(", airing")
        if (formatLabel.isNotEmpty()) append(", $formatLabel")
        if (item.episodeCount > 0) append(", ${item.episodeCount} episodes")
        if (item.rating.isNotEmpty()) append(", score ${item.rating}")
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MirrorDimens.ScreenHorizontal)
            .defaultMinSize(minHeight = 84.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MirrorColors.Surface1)
            .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(10.dp))
            .semantics(mergeDescendants = true) { contentDescription = a11yLabel }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (rank != null) {
            Text(
                text = String.format(Locale.US, "%02d", rank),
                style = MaterialTheme.typography.titleMedium.merge(TabularNumberStyle).copy(
                    color = if (rank <= 3) MirrorColors.Accent else MirrorColors.TextTertiary,
                    fontWeight = FontWeight.Bold,
                ),
                modifier = Modifier.width(26.dp),
                maxLines = 1,
            )
        }

        AsyncImage(
            model = item.poster,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .width(48.dp)
                .height(68.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(MirrorColors.Surface2),
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.Medium,
                    fontSize = 14.5.sp,
                ),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            val metaParts = buildList {
                if (formatLabel.isNotEmpty()) add(formatLabel)
                if (item.episodeCount > 0) add("${item.episodeCount} eps")
                if (item.isAiring) add("Airing")
            }
            if (metaParts.isNotEmpty() || item.rating.isNotEmpty()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (item.rating.isNotEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Star,
                                contentDescription = null,
                                tint = MirrorColors.Accent,
                                modifier = Modifier.size(12.dp),
                            )
                            Text(
                                text = item.rating.substringBefore(" /"),
                                style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                                    color = MirrorColors.TextPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                maxLines = 1,
                            )
                        }
                    }
                    if (metaParts.isNotEmpty()) {
                        Text(
                            text = metaParts.joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                                color = if (item.isAiring) MirrorColors.Accent else MirrorColors.TextSecondary,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            if (item.genres.isNotEmpty()) {
                Text(
                    text = item.genres.take(3).joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = MirrorColors.TextTertiary,
                        fontSize = 11.sp,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
