package com.personal.mirror.ui.profiles

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.personal.mirror.ui.components.rememberAnimationsEnabled
import com.personal.mirror.ui.theme.MirrorColors as C
import kotlinx.coroutines.launch
import kotlin.math.abs

@Composable
internal fun ProfileAction(label: String, enabled: Boolean = true, busy: Boolean = false, onClick: () -> Unit) {
    Button(
        onClick = onClick, enabled = enabled && !busy,
        modifier = Modifier.widthIn(max = 440.dp).fillMaxWidth().heightIn(min = 54.dp),
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = C.ActionPrimaryBg, contentColor = C.ActionPrimaryFg,
            disabledContainerColor = C.Surface3, disabledContentColor = C.TextSecondary,
        ),
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(20.dp), color = C.TextPrimary, strokeWidth = 2.dp)
        else Text(label, color = LocalContentColor.current, fontSize = 16.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
internal fun ProfileIntro(onCreate: () -> Unit) {
    val pager = rememberPagerState(pageCount = { 3 })
    val scope = rememberCoroutineScope()
    val motion = rememberAnimationsEnabled()
    fun go(index: Int) {
        scope.launch {
            if (motion) pager.animateScrollToPage(index, animationSpec = tween(390, easing = FastOutSlowInEasing))
            else pager.scrollToPage(index)
        }
    }
    BackHandler { if (pager.currentPage > 0) go(pager.currentPage - 1) else onCreate() }
    Column(Modifier.fillMaxSize().background(C.Canvas).safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("MIRROR", color = C.TextPrimary, letterSpacing = 3.sp, fontWeight = FontWeight.Black, fontSize = 16.sp)
            Spacer(Modifier.weight(1f))
            if (pager.currentPage < 2) TextButton(onClick = onCreate) { Text("Skip", color = C.TextSecondary) }
        }
        HorizontalPager(state = pager, modifier = Modifier.weight(1f).fillMaxWidth()) { page ->
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
            ) {
                val enter = remember { Animatable(if (motion) 0f else 1f) }
                LaunchedEffect(Unit) { if (motion) enter.animateTo(1f, spring(.77f, 210f)) }
                BoxWithConstraints(
                    Modifier.widthIn(max = 390.dp).fillMaxWidth().aspectRatio(if (page == 1) 2.25f else 1.28f)
                        .background(Brush.radialGradient(listOf(C.Accent.copy(alpha = .15f), Color.Transparent))),
                    contentAlignment = Alignment.Center,
                ) {
                    val side = maxWidth * .36f
                    val ids = when (page) {
                        0 -> listOf("planet", "popcorn", "fox")
                        1 -> listOf("cat", "rocket", "bear")
                        else -> listOf("fox")
                    }
                    ids.forEachIndexed { index, id ->
                        val dir = if (page == 2) 0 else listOf(-1, 1, 0)[index]
                        val size = if (page == 2) side * 1.26f else if (page == 1) side * .64f else if (dir == 0) side else side * .82f
                        Box(Modifier.graphicsLayer {
                            val distance = if (motion) abs(pager.currentPage - page + pager.currentPageOffsetFraction) else 0f
                            val spread = enter.value * (1f - distance * .55f).coerceIn(0f, 1f)
                            translationX = dir * side.toPx() * .88f * spread
                            translationY = if (dir == 0) 0f else side.toPx() * .16f * spread
                            rotationZ = dir * 14f * spread
                            scaleX = .78f + .22f * spread
                            scaleY = scaleX
                        }.background(C.Canvas, RoundedCornerShape(size * .25f)).padding(3.dp)) {
                            ProfileAvatar(id, "", size)
                        }
                    }
                    if (page == 2) Icon(Icons.Rounded.Edit, null,
                        Modifier.offset(side * .54f, side * .54f).background(C.Accent, CircleShape).padding(10.dp).size(22.dp),
                        tint = C.Canvas)
                }
                Text(
                    when (page) {
                        0 -> "Introducing profiles\nin Mirror"
                        1 -> "How profiles work"
                        else -> "Want to create yours?"
                    }, color = C.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 30.sp,
                    lineHeight = 35.sp, letterSpacing = (-.8).sp, textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.height(14.dp))
                if (page == 1) {
                    listOf(
                        Icons.Rounded.Person to "Your watchlist, history and resume points stay separate.",
                        Icons.Rounded.Download to "Everyone shares downloads. Deleting one removes it for everyone.",
                        Icons.Rounded.Lock to "Add a four-digit PIN to lock your profile.",
                    ).forEach { (icon, copy) ->
                        Row(Modifier.widthIn(max = 360.dp).fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(icon, null, Modifier.size(24.dp), tint = C.Accent)
                            Spacer(Modifier.width(16.dp))
                            Text(copy, color = C.TextSecondary, fontSize = 15.sp, lineHeight = 21.sp)
                        }
                    }
                } else Text(
                    if (page == 0) "Share Mirror with family and friends. Everyone can pick up right where they left off."
                    else "Your library is already in Main. Give it a name and a picture to make it yours.",
                    Modifier.widthIn(max = 336.dp), textAlign = TextAlign.Center, color = C.TextSecondary,
                    fontSize = 16.sp, lineHeight = 24.sp,
                )
            }
        }
        Row(Modifier.padding(vertical = 18.dp).semantics { contentDescription = "Page ${pager.currentPage + 1} of 3" },
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(3) {
                val selected = pager.currentPage == it
                val width by animateDpAsState(if (selected) 24.dp else 7.dp, tween(if (motion) 220 else 0), label = "page")
                Box(Modifier.size(width, 7.dp).background(if (selected) C.Accent else C.Surface3, CircleShape))
            }
        }
        Box(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 22.dp)) {
            ProfileAction(if (pager.currentPage == 2) "Create profile" else "Next") {
                if (pager.currentPage == 2) onCreate() else go(pager.currentPage + 1)
            }
        }
    }
}
