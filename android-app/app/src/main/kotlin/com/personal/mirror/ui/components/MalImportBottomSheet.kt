package com.personal.mirror.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.personal.mirror.data.mal.MalImportExecutionSummary
import com.personal.mirror.data.mal.MalImportOptions
import com.personal.mirror.data.mal.MalImportPlan
import com.personal.mirror.data.mal.MalImportUiState
import com.personal.mirror.data.mal.MalMappingProgress
import com.personal.mirror.data.mal.MalSkippedItem
import com.personal.mirror.ui.theme.MirrorColors
import com.personal.mirror.ui.theme.MirrorDimens
import com.personal.mirror.ui.theme.TabularNumberStyle

private const val MAX_VISIBLE_SKIPPED_ROWS = 25

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MalImportBottomSheet(
    state: MalImportUiState,
    onPickFile: () -> Unit,
    onTogglePlanToWatch: (Boolean) -> Unit,
    onToggleWatching: (Boolean) -> Unit,
    onToggleCompleted: (Boolean) -> Unit,
    onConfirmImport: () -> Unit,
    onRetryFailed: () -> Unit,
    onCancelOperation: () -> Unit,
    onViewImportedList: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val isBusy = state is MalImportUiState.Parsing ||
        state is MalImportUiState.Mapping ||
        (state is MalImportUiState.Preview && state.isApplying)

    ModalBottomSheet(
        onDismissRequest = {
            if (isBusy) {
                onCancelOperation()
            }
            onDismiss()
        },
        sheetState = sheetState,
        containerColor = MirrorColors.Surface1,
        shape = RoundedCornerShape(
            topStart = MirrorDimens.SheetRadius,
            topEnd = MirrorDimens.SheetRadius,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SheetHeader(
                eyebrow = "",
                title = when (state) {
                    is MalImportUiState.Intro -> "Import MyAnimeList"
                    is MalImportUiState.Parsing -> "Reading Export"
                    is MalImportUiState.Mapping -> if (state.isRetrying) "Retrying Lookups" else "Matching on AniList"
                    is MalImportUiState.Preview -> "Preview Import"
                    is MalImportUiState.Completed -> "Import Complete"
                },
                onClose = {
                    if (isBusy) onCancelOperation()
                    onDismiss()
                },
            )

            when (state) {
                is MalImportUiState.Intro -> IntroContent(
                    errorMessage = state.errorMessage,
                    onPickFile = onPickFile,
                    onDismiss = onDismiss,
                )

                is MalImportUiState.Parsing -> ParsingContent(
                    message = state.message,
                    onCancel = onCancelOperation,
                )

                is MalImportUiState.Mapping -> MappingContent(
                    progress = state.progress,
                    isRetrying = state.isRetrying,
                    onCancel = onCancelOperation,
                )

                is MalImportUiState.Preview -> PreviewContent(
                    plan = state.plan,
                    options = state.options,
                    isApplying = state.isApplying,
                    errorMessage = state.errorMessage,
                    onTogglePlanToWatch = onTogglePlanToWatch,
                    onToggleWatching = onToggleWatching,
                    onToggleCompleted = onToggleCompleted,
                    onRetryFailed = onRetryFailed,
                    onPickAnother = onPickFile,
                    onConfirm = onConfirmImport,
                )

                is MalImportUiState.Completed -> CompletedContent(
                    summary = state.summary,
                    onRetryFailed = onRetryFailed,
                    onViewImportedList = onViewImportedList,
                    onDone = onDismiss,
                )
            }
        }
    }
}

@Composable
private fun SheetHeader(
    eyebrow: String,
    title: String,
    onClose: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (eyebrow.isNotBlank()) {
                Text(
                    text = eyebrow,
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = MirrorColors.Accent,
                        fontWeight = FontWeight.SemiBold,
                    ),
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
        }
        IconButton(
            onClick = onClose,
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape),
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Close MyAnimeList import",
                tint = MirrorColors.TextSecondary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun IntroContent(
    errorMessage: String?,
    onPickFile: () -> Unit,
    onDismiss: () -> Unit,
) {
    Text(
        text = "Import your official MyAnimeList anime list export (.xml or .xml.gz) locally. No login, cookies, or API keys needed.",
        style = MaterialTheme.typography.bodyMedium,
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MirrorColors.Surface2)
            .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(12.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "How it works",
            style = MaterialTheme.typography.labelLarge,
        )
        StepLine("1", "Export your Anime List from MyAnimeList (.xml or .xml.gz).")
        StepLine("2", "Mirror sends only anime IDs to AniList to match titles. Your export stays on this device.")
        StepLine("3", "Review the matches, then import. Plan to Watch goes to Watchlist. Watching and Completed go to your MAL list. Your watch history stays unchanged.")
    }

    if (!errorMessage.isNullOrBlank()) {
        ErrorCard(message = errorMessage)
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Button(
            onClick = onPickFile,
            shape = RoundedCornerShape(MirrorDimens.ControlRadius),
            colors = ButtonDefaults.buttonColors(
                containerColor = MirrorColors.ActionPrimaryBg,
                contentColor = MirrorColors.ActionPrimaryFg,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.UploadFile,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "Choose XML or XML.gz File",
                style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.ActionPrimaryFg),
            )
        }
        TextButton(
            onClick = onDismiss,
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp),
        ) {
            Text(
                text = "Cancel",
                style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.TextSecondary),
            )
        }
    }
}

@Composable
private fun StepLine(number: String, text: String) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .padding(top = 1.dp)
                .size(20.dp)
                .clip(CircleShape)
                .background(MirrorColors.Surface3),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = number,
                style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                    color = MirrorColors.TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                ),
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall.copy(color = MirrorColors.TextSecondary),
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ParsingContent(
    message: String,
    onCancel: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MirrorColors.Surface2)
            .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(12.dp))
            .padding(18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CircularProgressIndicator(
            color = MirrorColors.Accent,
            strokeWidth = 2.5.dp,
            modifier = Modifier.size(28.dp),
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium.copy(color = MirrorColors.TextPrimary),
        )
        Text(
            text = "Validating XML safely on-device.",
            style = MaterialTheme.typography.bodySmall,
        )
    }

    OutlinedButton(
        onClick = onCancel,
        shape = RoundedCornerShape(MirrorDimens.ControlRadius),
        border = BorderStroke(0.75.dp, MirrorColors.Hairline),
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp),
    ) {
        Text("Cancel", color = MirrorColors.TextPrimary)
    }
}

@Composable
private fun MappingContent(
    progress: MalMappingProgress,
    isRetrying: Boolean,
    onCancel: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MirrorColors.Surface2)
            .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(12.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (isRetrying) "Retrying failed AniList batches…" else "Matching MAL IDs on AniList…",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = "${progress.processedCount} / ${progress.totalCount}",
                style = MaterialTheme.typography.labelMedium.merge(TabularNumberStyle).copy(
                    color = MirrorColors.TextPrimary,
                ),
            )
        }
        LinearProgressIndicator(
            progress = { progress.fraction },
            color = MirrorColors.Accent,
            trackColor = MirrorColors.Surface3,
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(CircleShape),
        )
        Text(
            text = "Batch ${progress.currentBatch} of ${progress.totalBatches} · Matching titles",
            style = MaterialTheme.typography.bodySmall.merge(TabularNumberStyle),
        )
        if (progress.rateLimitWaitSeconds > 0) {
            Text(
                text = "AniList rate limit reached — pausing ${progress.rateLimitWaitSeconds}s before continuing…",
                style = MaterialTheme.typography.bodySmall.merge(TabularNumberStyle).copy(
                    color = MirrorColors.Accent,
                    fontWeight = FontWeight.Medium,
                ),
            )
        }
    }

    OutlinedButton(
        onClick = onCancel,
        shape = RoundedCornerShape(MirrorDimens.ControlRadius),
        border = BorderStroke(0.75.dp, MirrorColors.Hairline),
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp),
    ) {
        Text("Cancel", color = MirrorColors.TextPrimary)
    }
}

@Composable
private fun PreviewContent(
    plan: MalImportPlan,
    options: MalImportOptions,
    isApplying: Boolean,
    errorMessage: String?,
    onTogglePlanToWatch: (Boolean) -> Unit,
    onToggleWatching: (Boolean) -> Unit,
    onToggleCompleted: (Boolean) -> Unit,
    onRetryFailed: () -> Unit,
    onPickAnother: () -> Unit,
    onConfirm: () -> Unit,
) {
    val actionable = plan.actionableCount(options)
    val summaryMeta = buildList {
        add("${plan.totalMatchedCount} matched on AniList")
        val totalDedup = plan.duplicateMalIdCount + plan.duplicateAniListIdCount
        if (totalDedup > 0) add("$totalDedup duplicate${if (totalDedup == 1) "" else "s"} merged")
        if (plan.ignoredOtherStatusCount > 0) add("${plan.ignoredOtherStatusCount} On-Hold/Dropped ignored")
        if (plan.invalidRowCount > 0) add("${plan.invalidRowCount} invalid row${if (plan.invalidRowCount == 1) "" else "s"} skipped")
    }.joinToString(" · ")

    Text(
        text = summaryMeta,
        style = MaterialTheme.typography.bodySmall.merge(TabularNumberStyle).copy(
            color = MirrorColors.TextSecondary,
        ),
    )

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val ptwDetail = buildList {
            if (plan.newBookmarks.isNotEmpty()) add("${plan.newBookmarks.size} new item${plural(plan.newBookmarks.size)}")
            if (plan.alreadyBookmarkedCount > 0) add("${plan.alreadyBookmarkedCount} already in watchlist")
            if (isEmpty()) add("0 titles in export")
        }.joinToString(" · ")

        ImportCategoryToggleRow(
            title = "Plan to Watch → Watchlist",
            countSummary = ptwDetail,
            note = "Adds directly to Mirror Watchlist.",
            checked = options.includePlanToWatch,
            enabled = !isApplying && plan.totalPlanToWatchMatched > 0,
            onCheckedChange = onTogglePlanToWatch,
        )

        val watchingDetail = buildList {
            if (plan.newWatchingEntries.isNotEmpty()) add("${plan.newWatchingEntries.size} new")
            if (plan.updatedWatchingEntries.isNotEmpty()) add("${plan.updatedWatchingEntries.size} updated")
            if (plan.unchangedWatchingCount > 0) add("${plan.unchangedWatchingCount} already saved")
            if (isEmpty()) add("0 titles in export")
        }.joinToString(" · ")

        ImportCategoryToggleRow(
            title = "Watching → MAL List",
            countSummary = watchingDetail,
            note = "Keeps status & episode count. Watch History stays untouched.",
            checked = options.includeWatching,
            enabled = !isApplying && plan.totalWatchingMatched > 0,
            onCheckedChange = onToggleWatching,
        )

        val completedDetail = buildList {
            if (plan.newCompletedEntries.isNotEmpty()) add("${plan.newCompletedEntries.size} new")
            if (plan.updatedCompletedEntries.isNotEmpty()) add("${plan.updatedCompletedEntries.size} updated")
            if (plan.unchangedCompletedCount > 0) add("${plan.unchangedCompletedCount} already saved")
            if (isEmpty()) add("0 titles in export")
        }.joinToString(" · ")

        ImportCategoryToggleRow(
            title = "Completed → MAL List",
            countSummary = completedDetail,
            note = "Keeps status & episode count. Watch History stays untouched.",
            checked = options.includeCompleted,
            enabled = !isApplying && plan.totalCompletedMatched > 0,
            onCheckedChange = onToggleCompleted,
        )
    }

    val samples = remember(plan, options) { plan.previewSamples(options, limit = 4) }
    if (samples.isNotEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(MirrorColors.Surface2)
                .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(12.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Preview",
                style = MaterialTheme.typography.labelMedium.copy(color = MirrorColors.TextPrimary),
            )
            samples.forEachIndexed { idx, sample ->
                if (idx > 0) {
                    HorizontalDivider(thickness = 0.5.dp, color = MirrorColors.Hairline)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp),
                    ) {
                        Text(
                            text = sample.title,
                            style = MaterialTheme.typography.bodySmall.copy(
                                color = MirrorColors.TextPrimary,
                                fontWeight = FontWeight.Medium,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = sample.detail,
                            style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(MirrorColors.Surface3)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Text(
                            text = sample.destination,
                            style = MaterialTheme.typography.labelSmall.copy(color = MirrorColors.TextPrimary),
                        )
                    }
                }
            }
            if (actionable > samples.size) {
                Text(
                    text = "+${actionable - samples.size} more title${plural(actionable - samples.size)}",
                    style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle),
                )
            }
        }
    }

    if (plan.skipped.isNotEmpty()) {
        SkippedReportCard(
            skipped = plan.skipped,
            retryableCount = plan.retryableSkippedCount,
            onRetryFailed = if (isApplying) null else onRetryFailed,
        )
    }

    if (!errorMessage.isNullOrBlank()) {
        ErrorCard(message = errorMessage)
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        OutlinedButton(
            onClick = onPickAnother,
            enabled = !isApplying,
            shape = RoundedCornerShape(MirrorDimens.ControlRadius),
            border = BorderStroke(0.75.dp, MirrorColors.Hairline),
            modifier = Modifier.height(48.dp),
        ) {
            Text("Other File", color = MirrorColors.TextPrimary)
        }

        Button(
            onClick = onConfirm,
            enabled = actionable > 0 && !isApplying,
            shape = RoundedCornerShape(MirrorDimens.ControlRadius),
            colors = ButtonDefaults.buttonColors(
                containerColor = MirrorColors.ActionPrimaryBg,
                contentColor = MirrorColors.ActionPrimaryFg,
                disabledContainerColor = MirrorColors.Surface3,
                disabledContentColor = MirrorColors.TextTertiary,
            ),
            modifier = Modifier
                .weight(1f)
                .height(48.dp),
        ) {
            if (isApplying) {
                CircularProgressIndicator(
                    color = MirrorColors.ActionPrimaryFg,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(18.dp),
                )
            } else {
                Text(
                    text = if (actionable > 0) "Import $actionable Title${plural(actionable)}" else "Nothing New to Import",
                    style = MaterialTheme.typography.labelLarge.merge(TabularNumberStyle).copy(
                        color = if (actionable > 0) MirrorColors.ActionPrimaryFg else MirrorColors.TextTertiary,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun CompletedContent(
    summary: MalImportExecutionSummary,
    onRetryFailed: () -> Unit,
    onViewImportedList: () -> Unit,
    onDone: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MirrorColors.Surface2)
            .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(12.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = null,
                tint = MirrorColors.Success,
                modifier = Modifier.size(24.dp),
            )
            Text(
                text = "MyAnimeList import saved",
                style = MaterialTheme.typography.titleMedium,
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (summary.bookmarksAdded > 0 || summary.alreadyBookmarked > 0) {
                val extra = if (summary.alreadyBookmarked > 0) " (${summary.alreadyBookmarked} already saved)" else ""
                Text(
                    text = "• ${summary.bookmarksAdded} watchlist item${plural(summary.bookmarksAdded)} added$extra",
                    style = MaterialTheme.typography.bodySmall.merge(TabularNumberStyle).copy(
                        color = MirrorColors.TextPrimary,
                    ),
                )
            }
            if (summary.importedAdded > 0 || summary.importedUpdated > 0 || summary.importedUnchanged > 0) {
                val parts = buildList {
                    if (summary.importedAdded > 0) add("${summary.importedAdded} saved")
                    if (summary.importedUpdated > 0) add("${summary.importedUpdated} updated")
                    if (summary.importedUnchanged > 0) add("${summary.importedUnchanged} unchanged")
                }.joinToString(", ")
                Text(
                    text = "• MAL List: $parts",
                    style = MaterialTheme.typography.bodySmall.merge(TabularNumberStyle).copy(
                        color = MirrorColors.TextPrimary,
                    ),
                )
            }
            Text(
                text = "• Local Watch History was not modified.",
                style = MaterialTheme.typography.bodySmall.copy(color = MirrorColors.TextSecondary),
            )
        }
    }

    if (summary.skipped.isNotEmpty()) {
        SkippedReportCard(
            skipped = summary.skipped,
            retryableCount = summary.retryableSkippedCount,
            onRetryFailed = onRetryFailed,
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (summary.hasImportedListChanges) {
            Button(
                onClick = onViewImportedList,
                shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MirrorColors.ActionPrimaryBg,
                    contentColor = MirrorColors.ActionPrimaryFg,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                Text(
                    text = "View MAL List",
                    style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.ActionPrimaryFg),
                )
            }
            TextButton(
                onClick = onDone,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp),
            ) {
                Text("Done", style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.TextSecondary))
            }
        } else {
            Button(
                onClick = onDone,
                shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MirrorColors.ActionPrimaryBg,
                    contentColor = MirrorColors.ActionPrimaryFg,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                Text(
                    text = "Done",
                    style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.ActionPrimaryFg),
                )
            }
        }
    }
}

@Composable
private fun ImportCategoryToggleRow(
    title: String,
    countSummary: String,
    note: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val active = checked && enabled
    val borderColor = if (active) MirrorColors.Accent.copy(alpha = 0.65f) else MirrorColors.Hairline

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MirrorColors.Surface2)
            .border(0.75.dp, borderColor, RoundedCornerShape(12.dp))
            .toggleable(
                value = active,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = onCheckedChange,
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(if (active) MirrorColors.Accent else Color.Transparent)
                .border(
                    width = 1.5.dp,
                    color = when {
                        active -> MirrorColors.Accent
                        enabled -> MirrorColors.TextTertiary
                        else -> MirrorColors.Hairline
                    },
                    shape = RoundedCornerShape(6.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (active) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = MirrorColors.Canvas,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(
                    color = if (enabled) MirrorColors.TextPrimary else MirrorColors.TextTertiary,
                ),
            )
            Text(
                text = countSummary,
                style = MaterialTheme.typography.bodySmall.merge(TabularNumberStyle).copy(
                    color = if (enabled) MirrorColors.Accent else MirrorColors.TextTertiary,
                    fontWeight = FontWeight.Medium,
                ),
            )
            Text(
                text = note,
                style = MaterialTheme.typography.labelSmall.copy(color = MirrorColors.TextSecondary),
            )
        }
    }
}

@Composable
private fun SkippedReportCard(
    skipped: List<MalSkippedItem>,
    retryableCount: Int,
    onRetryFailed: (() -> Unit)?,
) {
    var expanded by remember(skipped.size) { mutableStateOf(false) }
    val notFoundCount = skipped.size - retryableCount

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MirrorColors.Surface2)
            .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 36.dp)
                .clickable { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Warning,
                    contentDescription = null,
                    tint = MirrorColors.Accent,
                    modifier = Modifier.size(18.dp),
                )
                Column {
                    Text(
                        text = "${skipped.size} skipped title${plural(skipped.size)}",
                        style = MaterialTheme.typography.labelLarge.merge(TabularNumberStyle),
                    )
                    val breakdown = buildList {
                        if (retryableCount > 0) add("$retryableCount lookup failed")
                        if (notFoundCount > 0) add("$notFoundCount not on AniList")
                    }.joinToString(" · ")
                    Text(
                        text = breakdown,
                        style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle),
                    )
                }
            }
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = if (expanded) "Collapse skipped titles" else "Show skipped titles",
                tint = MirrorColors.TextSecondary,
                modifier = Modifier.size(20.dp),
            )
        }

        if (expanded) {
            HorizontalDivider(thickness = 0.5.dp, color = MirrorColors.Hairline)
            val visible = skipped.take(MAX_VISIBLE_SKIPPED_ROWS)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                visible.forEach { item ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = item.entry.title,
                            style = MaterialTheme.typography.bodySmall.copy(color = MirrorColors.TextPrimary),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp),
                        )
                        Text(
                            text = item.reason.label,
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = if (item.reason.retryable) MirrorColors.Accent else MirrorColors.TextTertiary,
                            ),
                            maxLines = 1,
                        )
                    }
                }
                if (skipped.size > visible.size) {
                    Text(
                        text = "+${skipped.size - visible.size} more skipped",
                        style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle),
                    )
                }
            }
        }

        if (retryableCount > 0 && onRetryFailed != null) {
            OutlinedButton(
                onClick = onRetryFailed,
                shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                border = BorderStroke(0.75.dp, MirrorColors.Accent.copy(alpha = 0.6f)),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = MirrorColors.AccentMuted,
                    contentColor = MirrorColors.Accent,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "Retry $retryableCount Failed Lookup${plural(retryableCount)}",
                    style = MaterialTheme.typography.labelLarge.merge(TabularNumberStyle).copy(
                        color = MirrorColors.Accent,
                    ),
                )
            }
        }
    }
}

@Composable
private fun ErrorCard(message: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MirrorColors.DangerMuted)
            .border(0.75.dp, MirrorColors.Danger.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall.copy(color = MirrorColors.TextPrimary),
        )
    }
}

private fun plural(count: Int): String = if (count == 1) "" else "s"
