package com.personal.mirror

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CollectionsBookmark
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.personal.mirror.ui.components.rememberTalkBackEnabled
import com.personal.mirror.ui.theme.LocalNavigationStyle
import com.personal.mirror.ui.theme.MirrorColors
import com.personal.mirror.ui.theme.NavigationStyle
import kotlin.math.roundToInt

internal enum class MainTab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Rounded.Home),
    EXPLORE("Movies", Icons.Rounded.Explore),
    DOWNLOADS("Downloads", Icons.Rounded.Download),
    LIBRARY("Library", Icons.Rounded.CollectionsBookmark),
    SETTINGS("Settings", Icons.Rounded.Settings),
}

// Observe actual list travel. Horizontal rails and programmatic jumps never hide labels.
internal class NavigationScroll(private val threshold: Float) : NestedScrollConnection {
    var compact by mutableStateOf(false)
        private set
    private var travel = 0f

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput) return Offset.Zero
        if (available.y > 0f) {
            compact = false
            travel = 0f
        } else if (consumed.y != 0f) {
            if (travel * consumed.y < 0f) travel = 0f
            travel += consumed.y
            if (travel <= -threshold) compact = true
            if (travel >= threshold) compact = false
        }
        return Offset.Zero
    }
}

@Composable
internal fun MirrorBottomBar(
    current: MainTab,
    activeDownloadCount: Int,
    scroll: NavigationScroll,
    animationsEnabled: Boolean,
    onSelect: (MainTab) -> Unit,
    preview: Boolean = false,
) {
    val style = LocalNavigationStyle.current
    val classic = style == NavigationStyle.CLASSIC
    val touchExploration = rememberTalkBackEnabled()
    val compact = style == NavigationStyle.COMPACT ||
        (style == NavigationStyle.ADAPTIVE && !touchExploration && scroll.compact)
    val position by animateFloatAsState(
        targetValue = current.ordinal.toFloat(),
        animationSpec = if (animationsEnabled) spring(dampingRatio = 1f, stiffness = 560f) else tween(0),
        label = "tabPosition",
    )
    val rim = remember {
        Brush.verticalGradient(listOf(MirrorColors.Accent.copy(alpha = 0.34f), MirrorColors.Hairline, MirrorColors.Surface3))
    }
    val scrim = remember {
        Brush.verticalGradient(listOf(Color.Transparent, MirrorColors.Canvas.copy(alpha = 0.94f)))
    }
    BoxWithConstraints(
        modifier = Modifier.fillMaxWidth()
            .then(if (classic) Modifier.background(MirrorColors.Surface1) else Modifier.background(scrim))
            .then(if (preview) Modifier else Modifier.navigationBarsPadding())
            .padding(horizontal = when { classic -> 0.dp; preview -> 6.dp; else -> 14.dp }, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        val width = if (classic) maxWidth else minOf(maxWidth, 480.dp)
        val slot = (width - 8.dp) / MainTab.entries.size
        val showLabels = slot >= 62.dp * LocalDensity.current.fontScale
        val collapsed = compact || !showLabels
        val contraction by animateFloatAsState(
            if (collapsed && !classic) 1f else 0f, tween(if (animationsEnabled) 220 else 0), label = "navWidth",
        )
        val labelAlpha by animateFloatAsState(
            if (collapsed) 0f else 1f,
            tween(if (animationsEnabled) 110 else 0, delayMillis = if (!collapsed && animationsEnabled) 90 else 0),
            label = "navLabels",
        )
        Row(
            modifier = Modifier.width(width)
                // Keep Scaffold's measured height stable and read motion only during layout/draw.
                .layout { measurable, constraints ->
                    val full = constraints.maxWidth
                    val narrow = minOf(full, 288.dp.roundToPx())
                    val w = full - ((full - narrow) * contraction).roundToInt()
                    val child = measurable.measure(constraints.copy(minWidth = w, maxWidth = w))
                    layout(full, child.height) { child.place((full - w) / 2, 0) }
                }
                .then(
                    if (classic) Modifier else Modifier.clip(CircleShape)
                        .background(MirrorColors.Surface2.copy(alpha = 0.97f))
                        .border(1.dp, rim, CircleShape),
                )
                .padding(4.dp)
                .selectableGroup()
                .drawBehind {
                    val cell = size.width / MainTab.entries.size
                    val index = if (layoutDirection == LayoutDirection.Rtl) MainTab.entries.lastIndex - position else position
                    val pill = minOf(cell, 110.dp.toPx())
                    drawRoundRect(
                        color = MirrorColors.Accent.copy(alpha = 0.16f),
                        topLeft = Offset(cell * index + (cell - pill) / 2, 0f),
                        size = Size(pill, size.height),
                        cornerRadius = CornerRadius(size.height / 2),
                    )
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MainTab.entries.forEach { tab ->
                val selected = tab == current
                val count = if (tab == MainTab.DOWNLOADS) activeDownloadCount else 0
                val tint by animateColorAsState(
                    if (selected) MirrorColors.Accent else MirrorColors.TextSecondary,
                    tween(if (animationsEnabled) 150 else 0), label = "tabTint",
                )
                Column(
                    modifier = Modifier.weight(1f).heightIn(min = 52.dp).clip(CircleShape)
                        .semantics {
                            contentDescription = if (count > 0) "Downloads, $count active" else tab.label
                        }
                        .selectable(selected, role = Role.Tab, onClick = { onSelect(tab) })
                        .padding(vertical = 5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                ) {
                    Box(
                        modifier = Modifier.graphicsLayer {
                            if (showLabels) translationY = (1f - labelAlpha) * (7.sp.toPx() + 1.dp.toPx())
                        },
                        contentAlignment = Alignment.TopEnd,
                    ) {
                        Icon(tab.icon, null, Modifier.size(23.dp), tint = tint)
                        if (count > 0) {
                            Box(
                                Modifier.offset(8.dp, (-4).dp).size(16.dp).background(MirrorColors.Accent, CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    if (count > 9) "9+" else count.toString(),
                                    modifier = Modifier.clearAndSetSemantics {},
                                    color = MirrorColors.Canvas, fontSize = 9.sp, lineHeight = 11.sp,
                                    fontWeight = FontWeight.Bold, maxLines = 1,
                                )
                            }
                        }
                    }
                    if (showLabels) {
                        Text(
                            tab.label,
                            modifier = Modifier.graphicsLayer { alpha = labelAlpha }.clearAndSetSemantics {},
                            style = MaterialTheme.typography.labelSmall,
                            color = if (selected) MirrorColors.TextPrimary else MirrorColors.TextSecondary,
                            letterSpacing = 0.sp, maxLines = 1, softWrap = false,
                        )
                    }
                }
            }
        }
    }
}
