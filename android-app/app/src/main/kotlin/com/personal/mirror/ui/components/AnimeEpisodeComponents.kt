package com.personal.mirror.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import com.personal.mirror.data.download.DownloadEntry
import com.personal.mirror.data.download.DownloadStatus
import com.personal.mirror.data.download.LiveDownloadMetrics
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.personal.mirror.data.anime.AnimeEpisodeUxLogic
import com.personal.mirror.data.anime.EpisodeRangePage
import com.personal.mirror.data.anime.EpisodeVisualState
import com.personal.mirror.data.api.EpisodeItem
import com.personal.mirror.data.api.SeasonInfo
import com.personal.mirror.player.TrackLogic
import com.personal.mirror.ui.theme.MirrorColors
import com.personal.mirror.ui.theme.MirrorDimens
import com.personal.mirror.ui.theme.TabularNumberStyle

enum class AnimeEpisodeViewMode {
    GRID,
    LIST,
}

/**
 * Compact header for anime episodes: section title, released episode count, read-only SUB/DUB
 * edition badge (audio switching remains inside the player per docs/anime-contract.md), and an
 * accessible Grid/List view toggle.
 */
@Composable
fun AnimeEpisodeHeaderRow(
    releasedCount: Int,
    activeAudio: String,
    viewMode: AnimeEpisodeViewMode,
    onViewModeChange: (AnimeEpisodeViewMode) -> Unit,
    modifier: Modifier = Modifier,
    availableAudioCodes: List<String> = emptyList(),
    onSelectAudio: ((String) -> Unit)? = null,
) {
    val audioBadge = AnimeEpisodeUxLogic.audioShortBadge(activeAudio)
    val audioFull = AnimeEpisodeUxLogic.audioLabel(activeAudio)
    val canSwitchAudio = onSelectAudio != null && availableAudioCodes.size > 1

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MirrorDimens.ScreenHorizontal),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Episodes",
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .semantics { heading() },
            )
            if (releasedCount > 0) {
                Text(
                    text = "$releasedCount",
                    style = MaterialTheme.typography.labelMedium.merge(TabularNumberStyle).copy(
                        color = MirrorColors.TextTertiary,
                    ),
                    maxLines = 1,
                )
            }
            if (canSwitchAudio) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(MirrorColors.Surface1)
                        .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(8.dp))
                        .selectableGroup()
                        .padding(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    availableAudioCodes.forEach { code ->
                        val selected = code.equals(activeAudio, ignoreCase = true)
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (selected) MirrorColors.Surface3 else Color.Transparent)
                                .selectable(
                                    selected = selected,
                                    role = Role.RadioButton,
                                    onClick = { if (!selected) onSelectAudio(code) },
                                )
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = AnimeEpisodeUxLogic.audioShortBadge(code),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = if (selected) MirrorColors.TextPrimary else MirrorColors.TextSecondary,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                                maxLines = 1,
                            )
                        }
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(MirrorColors.Surface2)
                        .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(6.dp))
                        .semantics {
                            contentDescription = "$audioFull edition."
                        }
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = audioBadge,
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = MirrorColors.TextSecondary,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        maxLines = 1,
                    )
                }
            }
        }

        // Compact Grid / List segmented toggle with accessible touch targets
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(MirrorColors.Surface1)
                .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(10.dp))
                .selectableGroup()
                .padding(2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            ViewModeToggleButton(
                selected = viewMode == AnimeEpisodeViewMode.GRID,
                icon = Icons.Rounded.GridView,
                description = "Compact episode grid view",
                onClick = { onViewModeChange(AnimeEpisodeViewMode.GRID) },
            )
            ViewModeToggleButton(
                selected = viewMode == AnimeEpisodeViewMode.LIST,
                icon = Icons.AutoMirrored.Rounded.FormatListBulleted,
                description = "Detailed episode list view",
                onClick = { onViewModeChange(AnimeEpisodeViewMode.LIST) },
            )
        }
    }
}

@Composable
private fun ViewModeToggleButton(
    selected: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) MirrorColors.Surface3 else Color.Transparent)
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) MirrorColors.TextPrimary else MirrorColors.TextTertiary,
            modifier = Modifier.size(18.dp),
        )
    }
}

/**
 * Horizontal HiAnime-style franchise season chip strip for 2..6 anime releases.
 */
@Composable
fun AnimeSeasonChipStrip(
    seasons: List<SeasonInfo>,
    selectedSeasonId: String?,
    onSelectSeason: (SeasonInfo) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val chipLabels = remember(seasons) {
        val suffix = Regex("""(?i)\bSeason +[0-9]+(?: +(?:Cour|Part) +[0-9]+)?$""")
        val labels = seasons.map { suffix.find(it.label)?.value ?: it.label }
        if (labels.distinct().size == seasons.size) labels else seasons.map { it.label }
    }
    val activeIdx = seasons.indexOfFirst { it.id == selectedSeasonId }.coerceAtLeast(0)

    LaunchedEffect(activeIdx) {
        if (activeIdx > 0) {
            runCatching { listState.animateScrollToItem(activeIdx) }
        }
    }

    LazyRow(
        state = listState,
        contentPadding = PaddingValues(horizontal = MirrorDimens.ScreenHorizontal),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .fillMaxWidth()
            .selectableGroup(),
    ) {
        items(items = seasons, key = { "anime_season_${it.id}" }) { season ->
            val selected = season.id == selectedSeasonId
            val epSuffix = if (season.episodeCount > 0) " · ${season.episodeCount}" else ""
            val shape = RoundedCornerShape(10.dp)
            Box(
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(shape)
                    .background(if (selected) MirrorColors.Surface3 else MirrorColors.Surface1)
                    .border(
                        width = if (selected) 1.dp else 0.75.dp,
                        color = if (selected) MirrorColors.Accent.copy(alpha = 0.8f) else MirrorColors.Hairline,
                        shape = shape,
                    )
                    .selectable(
                        selected = selected,
                        role = Role.Tab,
                        onClick = { if (!selected) onSelectSeason(season) },
                    )
                    .semantics {
                        contentDescription = if (season.episodeCount > 0) {
                            "${season.label}, ${season.episodeCount} episodes"
                        } else {
                            season.label
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "${chipLabels[seasons.indexOf(season)]}$epSuffix",
                    style = MaterialTheme.typography.labelMedium.merge(TabularNumberStyle).copy(
                        color = if (selected) MirrorColors.TextPrimary else MirrorColors.TextSecondary,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Scrollable HiAnime-style 50-episode range selector strip with optional "All" picker button
 * when a long series has more than 4 ranges (e.g. One Piece: 23 ranges).
 */
@Composable
fun AnimeEpisodeRangeBar(
    ranges: List<EpisodeRangePage>,
    onSelectRange: (EpisodeRangePage) -> Unit,
    onOpenAllRanges: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val rowState = rememberLazyListState()
    val activeIdx = ranges.indexOfFirst { it.isActive }.coerceAtLeast(0)

    LaunchedEffect(activeIdx) {
        if (ranges.size > 1) {
            runCatching { rowState.animateScrollToItem(activeIdx) }
        }
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LazyRow(
            state = rowState,
            contentPadding = PaddingValues(
                start = MirrorDimens.ScreenHorizontal,
                end = if (ranges.size > 4) 8.dp else MirrorDimens.ScreenHorizontal,
            ),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .weight(1f)
                .selectableGroup(),
        ) {
            items(items = ranges, key = { "range_${it.page}" }) { range ->
                val shape = RoundedCornerShape(9.dp)
                val desc = buildString {
                    append("Episodes ${range.startEpisode} to ${range.endEpisode}")
                    if (range.containsCurrent) append(", current")
                    if (range.watchedCount > 0) append(", ${range.watchedCount} watched")
                    else if (range.hasInProgress) append(", in progress")
                }
                Row(
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .clip(shape)
                        .background(
                            when {
                                range.isActive -> MirrorColors.ActionPrimaryBg
                                else -> MirrorColors.Surface1
                            },
                        )
                        .border(
                            width = if (range.containsCurrent && !range.isActive) 1.dp else 0.75.dp,
                            color = when {
                                range.isActive -> MirrorColors.ActionPrimaryBg
                                range.containsCurrent -> MirrorColors.Accent.copy(alpha = 0.85f)
                                else -> MirrorColors.Hairline
                            },
                            shape = shape,
                        )
                        .selectable(
                            selected = range.isActive,
                            role = Role.Tab,
                            onClick = { if (!range.isActive) onSelectRange(range) },
                        )
                        .semantics { contentDescription = desc }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    if (range.containsCurrent && !range.isActive) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(MirrorColors.Accent),
                        )
                    } else if (range.watchedCount > 0 && !range.isActive) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = MirrorColors.Success,
                            modifier = Modifier.size(12.dp),
                        )
                    }
                    Text(
                        text = range.label,
                        style = MaterialTheme.typography.labelMedium.merge(TabularNumberStyle).copy(
                            color = if (range.isActive) MirrorColors.ActionPrimaryFg else MirrorColors.TextPrimary,
                            fontWeight = if (range.isActive || range.containsCurrent) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }

        if (ranges.size > 4) {
            Box(
                modifier = Modifier
                    .padding(end = MirrorDimens.ScreenHorizontal)
                    .defaultMinSize(minWidth = 52.dp, minHeight = 48.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(MirrorColors.Surface2)
                    .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(9.dp))
                    .clickable(role = Role.Button, onClick = onOpenAllRanges)
                    .semantics { contentDescription = "Show all ${ranges.size} episode ranges" }
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "All",
                    style = MaterialTheme.typography.labelMedium.copy(
                        color = MirrorColors.Accent,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

/**
 * Full episode range picker bottom sheet for long-running anime (e.g. 23 ranges for One Piece).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AnimeEpisodeRangePickerSheet(
    title: String,
    ranges: List<EpisodeRangePage>,
    onSelectRange: (EpisodeRangePage) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val fontScale = LocalDensity.current.fontScale

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MirrorColors.Surface1,
        shape = RoundedCornerShape(topStart = MirrorDimens.SheetRadius, topEnd = MirrorDimens.SheetRadius),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = MirrorDimens.ScreenHorizontal)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Episode ranges",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.semantics { heading() },
                    )
                    if (title.isNotBlank()) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close episode ranges",
                        tint = MirrorColors.TextSecondary,
                    )
                }
            }

            HorizontalDivider(thickness = 0.75.dp, color = MirrorColors.Hairline)

            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val cols = when {
                    maxWidth < 340.dp || fontScale >= 1.45f -> 2
                    maxWidth >= 520.dp && fontScale < 1.3f -> 4
                    else -> 3
                }
                LazyVerticalGrid(
                    columns = GridCells.Fixed(cols),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(vertical = 4.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 120.dp, max = 340.dp),
                ) {
                    items(items = ranges, key = { "sheet_range_${it.page}" }) { range ->
                        val totalInRange = (range.endEpisode - range.startEpisode + 1).coerceAtLeast(1)
                        val shape = RoundedCornerShape(10.dp)
                        val desc = buildString {
                            append("Episodes ${range.startEpisode} to ${range.endEpisode}")
                            if (range.isActive) append(", showing now")
                            if (range.containsCurrent) append(", current episode")
                            if (range.watchedCount > 0) append(", ${range.watchedCount} of $totalInRange watched")
                            else if (range.hasInProgress) append(", in progress")
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 56.dp)
                                .clip(shape)
                                .background(
                                    when {
                                        range.isActive -> MirrorColors.ActionPrimaryBg
                                        range.containsCurrent -> MirrorColors.AccentMuted.copy(alpha = 0.25f)
                                        else -> MirrorColors.Surface2
                                    },
                                )
                                .border(
                                    width = if (range.containsCurrent && !range.isActive) 1.dp else 0.75.dp,
                                    color = when {
                                        range.isActive -> MirrorColors.ActionPrimaryBg
                                        range.containsCurrent -> MirrorColors.Accent.copy(alpha = 0.85f)
                                        else -> MirrorColors.Hairline
                                    },
                                    shape = shape,
                                )
                                .clickable(role = Role.Button) {
                                    onSelectRange(range)
                                    onDismiss()
                                }
                                .semantics { contentDescription = desc }
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = range.label,
                                style = MaterialTheme.typography.labelLarge.merge(TabularNumberStyle).copy(
                                    color = if (range.isActive) MirrorColors.ActionPrimaryFg else MirrorColors.TextPrimary,
                                    fontSize = 13.sp,
                                ),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val meta = when {
                                range.containsCurrent -> "Current"
                                range.watchedCount >= totalInRange -> "All watched"
                                range.watchedCount > 0 -> "${range.watchedCount}/$totalInRange done"
                                range.hasInProgress -> "In progress"
                                else -> "Range ${range.page}"
                            }
                            Text(
                                text = meta,
                                style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                                    color = when {
                                        range.isActive -> MirrorColors.ActionPrimaryFg.copy(alpha = 0.75f)
                                        range.containsCurrent -> MirrorColors.Accent
                                        range.watchedCount >= totalInRange -> MirrorColors.Success
                                        else -> MirrorColors.TextTertiary
                                    },
                                    fontSize = 10.5.sp,
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Combined search + episode-number jump bar:
 * - Numeric inputs (`1011`, `#42`, `ep 1011`) jump directly to that episode's page across 1..N
 *   without starting playback.
 * - Text queries filter the currently loaded range honestly by episode title/description/number.
 */
@Composable
fun AnimeEpisodeSearchJumpBar(
    input: String,
    onInputChange: (String) -> Unit,
    releasedCount: Int,
    loadedRangeLabel: String?,
    searchMatchCount: Int?,
    errorMessage: String?,
    isJumping: Boolean,
    isNumericJump: Boolean,
    onSubmit: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MirrorDimens.ScreenHorizontal),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = onInputChange,
                placeholder = {
                    Text(
                        text = if (releasedCount > 50) {
                            "Ep # (1–$releasedCount) or search range"
                        } else {
                            "Episode # or title"
                        },
                        style = MaterialTheme.typography.bodyMedium.copy(
                            color = MirrorColors.TextTertiary,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = MirrorColors.TextSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                },
                trailingIcon = {
                    if (input.isNotEmpty() && !isJumping) {
                        IconButton(
                            onClick = onClear,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Clear episode search or number",
                                tint = MirrorColors.TextSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                },
                singleLine = true,
                isError = errorMessage != null,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Text,
                    imeAction = ImeAction.Go,
                ),
                keyboardActions = KeyboardActions(
                    onGo = { onSubmit() },
                ),
                shape = RoundedCornerShape(10.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = MirrorColors.Surface1,
                    unfocusedContainerColor = MirrorColors.Surface1,
                    focusedBorderColor = MirrorColors.Accent,
                    unfocusedBorderColor = MirrorColors.Hairline,
                    errorBorderColor = MirrorColors.Danger,
                    focusedTextColor = MirrorColors.TextPrimary,
                    unfocusedTextColor = MirrorColors.TextPrimary,
                    cursorColor = MirrorColors.Accent,
                ),
                textStyle = MaterialTheme.typography.bodyMedium.merge(TabularNumberStyle),
                modifier = Modifier
                    .weight(1f)
                    .semantics {
                        contentDescription = "Enter episode number 1 to $releasedCount to jump, or search titles in the loaded range"
                    },
            )

            Button(
                onClick = onSubmit,
                enabled = !isJumping,
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MirrorColors.ActionPrimaryBg,
                    contentColor = MirrorColors.ActionPrimaryFg,
                ),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                modifier = Modifier
                    .height(54.dp)
                    .defaultMinSize(minWidth = 56.dp)
                    .semantics {
                        contentDescription = if (isNumericJump) "Jump to episode" else "Apply episode search or jump"
                    },
            ) {
                if (isJumping) {
                    CircularProgressIndicator(
                        color = MirrorColors.ActionPrimaryFg,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(16.dp),
                    )
                } else {
                    Text(
                        text = if (isNumericJump || input.isBlank()) "Go" else "Find",
                        style = MaterialTheme.typography.labelLarge.copy(
                            color = MirrorColors.ActionPrimaryFg,
                        ),
                    )
                }
            }
        }

        // Polite live region for jump errors, active search count, or loaded range status
        when {
            errorMessage != null -> {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.labelSmall.copy(color = MirrorColors.Danger),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            searchMatchCount != null && !loadedRangeLabel.isNullOrBlank() -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "$searchMatchCount ${if (searchMatchCount == 1) "match" else "matches"} in ep $loadedRangeLabel",
                        style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                            color = MirrorColors.TextSecondary,
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    TextButton(
                        onClick = onClear,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Text(
                            text = "Clear",
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = MirrorColors.Accent,
                                fontWeight = FontWeight.SemiBold,
                            ),
                        )
                    }
                }
            }
            !loadedRangeLabel.isNullOrBlank() && releasedCount > 50 -> {
                Text(
                    text = "Showing ep $loadedRangeLabel of $releasedCount · Type # to jump any episode",
                    style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                        color = MirrorColors.TextTertiary,
                    ),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}

/**
 * Action card shown after jumping to or selecting an episode from the grid. Displays the episode
 * details, download state, and Play/Cast/Download actions without auto-starting playback.
 */
@Composable
fun AnimeTargetedEpisodeCard(
    episode: EpisodeItem?,
    visualState: EpisodeVisualState?,
    onPlay: (EpisodeItem) -> Unit,
    onCast: ((EpisodeItem) -> Unit)?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    isJumped: Boolean = true,
    download: DownloadEntry? = null,
    downloadMetrics: LiveDownloadMetrics? = null,
    showDownloadAction: Boolean = false,
    onDownloadClick: (() -> Unit)? = null,
    onPauseDownload: (() -> Unit)? = null,
    onResumeDownload: (() -> Unit)? = null,
    onManageDownload: ((DownloadEntry) -> Unit)? = null,
) {
    AnimatedVisibility(
        visible = episode != null && visualState != null,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
        modifier = modifier,
    ) {
        if (episode == null || visualState == null) return@AnimatedVisibility
        val statusText = when {
            visualState.watched -> "Watched"
            visualState.inProgress -> "${TrackLogic.formatTimeMs(visualState.positionMs)} watched"
            else -> "Ready to play"
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MirrorDimens.ScreenHorizontal)
                .clip(RoundedCornerShape(12.dp))
                .background(MirrorColors.AccentMuted.copy(alpha = 0.22f))
                .border(1.dp, MirrorColors.Accent.copy(alpha = 0.72f), RoundedCornerShape(12.dp))
                .padding(12.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = if (isJumped) "Jumped to Episode ${episode.num}" else "Selected Episode ${episode.num}",
                        style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                            color = MirrorColors.Accent,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    )
                    Text(
                        text = episode.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val meta = buildList {
                        if (episode.runtime.isNotEmpty()) add(episode.runtime)
                        add(statusText)
                    }.joinToString(" · ")
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                            color = MirrorColors.TextSecondary,
                        ),
                    )
                    if (download != null) {
                        val dlColor = when {
                            download.needsOtpVerification -> MirrorColors.Accent
                            download.status == DownloadStatus.FAILED -> MirrorColors.Danger
                            download.status == DownloadStatus.COMPLETED || download.status.isActive -> MirrorColors.Accent
                            else -> MirrorColors.TextSecondary
                        }
                        val dlSummary = downloadStatusInlineSummary(download, downloadMetrics)
                        if (download.needsOtpVerification && onResumeDownload != null) {
                            Box(
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clickable(onClick = onResumeDownload),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                Text(
                                    text = dlSummary,
                                    style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(color = dlColor),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        } else {
                            Text(
                                text = dlSummary,
                                style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(color = dlColor),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = if (isJumped) "Dismiss jumped episode" else "Dismiss selected episode",
                        tint = MirrorColors.TextSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = { onPlay(episode) },
                    shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MirrorColors.ActionPrimaryBg,
                        contentColor = MirrorColors.ActionPrimaryFg,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (visualState.inProgress) "Resume Ep ${episode.num}" else "Play Ep ${episode.num}",
                        style = MaterialTheme.typography.labelLarge.merge(TabularNumberStyle).copy(
                            color = MirrorColors.ActionPrimaryFg,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (onCast != null) {
                    OutlinedButton(
                        onClick = { onCast(episode) },
                        shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                        border = BorderStroke(0.75.dp, MirrorColors.Accent.copy(alpha = 0.65f)),
                        contentPadding = PaddingValues(0.dp),
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CastConnected,
                            contentDescription = "Cast episode ${episode.num} to TV",
                            tint = MirrorColors.Accent,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
                if (
                    showDownloadAction &&
                    onDownloadClick != null &&
                    onPauseDownload != null &&
                    onResumeDownload != null &&
                    onManageDownload != null
                ) {
                    DownloadStatusButton(
                        entry = download,
                        metrics = downloadMetrics,
                        onStartDownload = onDownloadClick,
                        onPause = onPauseDownload,
                        onResume = onResumeDownload,
                        onManage = onManageDownload,
                        modifier = Modifier.size(48.dp),
                    )
                }
            }
        }
    }
}

/**
 * One chunked row of HiAnime-style compact numbered episode tiles.
 * Renders trailing spacers when partial so every tile shares identical width and >= 48dp touch height.
 */
@Composable
fun AnimeEpisodeGridRow(
    rowEpisodes: List<EpisodeItem>,
    columns: Int,
    visualStateFor: (EpisodeItem) -> EpisodeVisualState,
    onEpisodeClick: (EpisodeItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MirrorDimens.ScreenHorizontal),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (col in 0 until columns) {
            val ep = rowEpisodes.getOrNull(col)
            if (ep == null) {
                Spacer(modifier = Modifier.weight(1f))
            } else {
                AnimeEpisodeGridTile(
                    episode = ep,
                    visualState = visualStateFor(ep),
                    onClick = { onEpisodeClick(ep) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun AnimeEpisodeGridTile(
    episode: EpisodeItem,
    visualState: EpisodeVisualState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(9.dp)
    val bgColor = when {
        visualState.isTargeted -> MirrorColors.AccentMuted.copy(alpha = 0.42f)
        visualState.isCurrent -> MirrorColors.Surface3
        visualState.watched -> MirrorColors.Surface1
        else -> MirrorColors.Surface2
    }
    val borderColor = when {
        visualState.isTargeted -> MirrorColors.Accent
        visualState.isCurrent -> MirrorColors.Accent.copy(alpha = 0.85f)
        visualState.inProgress -> MirrorColors.Accent.copy(alpha = 0.45f)
        else -> MirrorColors.Hairline
    }
    val borderWidth = if (visualState.isTargeted || visualState.isCurrent) 1.5.dp else 0.75.dp
    val textColor = when {
        visualState.isTargeted || visualState.isCurrent -> MirrorColors.TextPrimary
        visualState.watched -> MirrorColors.TextSecondary
        else -> MirrorColors.TextPrimary
    }
    val stateDesc = buildList {
        if (visualState.isTargeted) add("Selected")
        if (visualState.isCurrent) add("Current")
        when {
            visualState.watched -> add("Watched")
            visualState.inProgress -> add("${TrackLogic.formatTimeMs(visualState.positionMs)} watched")
        }
    }.joinToString(", ")
    val accessibleTitle = buildString {
        append("Episode ${episode.num}")
        if (episode.title.isNotBlank() && !episode.title.equals("Episode ${episode.num}", ignoreCase = true)) {
            append(", ${episode.title}")
        }
    }

    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .clip(shape)
            .background(bgColor)
            .border(borderWidth, borderColor, shape)
            .clickable(
                role = Role.Button,
                onClickLabel = "Show actions for episode ${episode.num}",
                onClick = onClick,
            )
            .semantics {
                contentDescription = accessibleTitle
                if (stateDesc.isNotEmpty()) stateDescription = stateDesc
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = episode.num.toString(),
            style = MaterialTheme.typography.labelLarge.merge(TabularNumberStyle).copy(
                color = textColor,
                fontWeight = if (visualState.isTargeted || visualState.isCurrent) FontWeight.Bold else FontWeight.Medium,
                textAlign = TextAlign.Center,
            ),
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 10.dp),
        )

        // Non-color status indicators: checkmark for watched, amber dot for current/targeted
        if (visualState.watched && !visualState.isTargeted) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = MirrorColors.Success,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 4.dp, end = 4.dp)
                    .size(11.dp),
            )
        } else if (visualState.isTargeted || visualState.isCurrent) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 5.dp, end = 5.dp)
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(MirrorColors.Accent),
            )
        }

        // Bottom progress bar when partially watched
        if (visualState.inProgress && visualState.progressFraction > 0.01f) {
            ScaleProgressBar(
                progress = visualState.progressFraction.coerceIn(0.08f, 1f),
                color = MirrorColors.Accent,
                trackColor = Color(0x33FFFFFF),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .height(3.dp),
            )
        }
    }
}

/**
 * Bottom Prev/Next range pager for multi-page anime releases so users can step ranges
 * effortlessly without scrolling back to the top.
 */
@Composable
fun AnimeEpisodePaginationFooter(
    prevRange: EpisodeRangePage?,
    nextRange: EpisodeRangePage?,
    loading: Boolean,
    onSelectRange: (EpisodeRangePage) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (prevRange == null && nextRange == null) return

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MirrorDimens.ScreenHorizontal, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        OutlinedButton(
            onClick = { if (prevRange != null) onSelectRange(prevRange) },
            enabled = prevRange != null && !loading,
            shape = RoundedCornerShape(MirrorDimens.ControlRadius),
            border = BorderStroke(0.75.dp, MirrorColors.Hairline),
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = prevRange?.label ?: "Start",
                style = MaterialTheme.typography.labelLarge.merge(TabularNumberStyle),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        OutlinedButton(
            onClick = { if (nextRange != null) onSelectRange(nextRange) },
            enabled = nextRange != null && !loading,
            shape = RoundedCornerShape(MirrorDimens.ControlRadius),
            border = BorderStroke(0.75.dp, MirrorColors.Hairline),
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp),
        ) {
            Text(
                text = nextRange?.label ?: "End",
                style = MaterialTheme.typography.labelLarge.merge(TabularNumberStyle),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(6.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

/**
 * Honest inline error card with Retry action for failed anime season/range fetches.
 */
@Composable
fun AnimeEpisodeErrorCard(
    rangeLabel: String?,
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MirrorDimens.ScreenHorizontal, vertical = 8.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MirrorColors.Surface1)
            .border(0.75.dp, MirrorColors.Danger.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
            .padding(14.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = if (!rangeLabel.isNullOrBlank()) {
                "Couldn't load episodes $rangeLabel"
            } else {
                "Couldn't load episodes"
            },
            style = MaterialTheme.typography.titleMedium.copy(color = MirrorColors.TextPrimary),
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall.copy(color = MirrorColors.TextSecondary),
        )
        OutlinedButton(
            onClick = onRetry,
            shape = RoundedCornerShape(MirrorDimens.ControlRadius),
            border = BorderStroke(0.75.dp, MirrorColors.Hairline),
            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Refresh,
                contentDescription = null,
                tint = MirrorColors.Accent,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = "Retry",
                style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.TextPrimary),
            )
        }
    }
}

/**
 * Grid loading shimmer matching compact numbered episode tile layout.
 */
@Composable
fun AnimeEpisodeGridShimmer(
    columns: Int,
    rows: Int = 4,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MirrorDimens.ScreenHorizontal, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        repeat(rows) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                repeat(columns) {
                    ShimmerBox(
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        cornerRadius = 9.dp,
                    )
                }
            }
        }
    }
}
