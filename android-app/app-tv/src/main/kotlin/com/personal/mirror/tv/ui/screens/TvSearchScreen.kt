package com.personal.mirror.tv.ui.screens

import android.content.Context
import android.view.KeyEvent
import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SpaceBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.personal.mirror.data.api.NetMirrorClient
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.UnifiedSearchResult
import com.personal.mirror.tv.partialSearchFailureMessage
import com.personal.mirror.tv.ui.components.TvActionButton
import com.personal.mirror.tv.ui.components.TvFilterChip
import com.personal.mirror.tv.ui.components.TvFocusableSurface
import com.personal.mirror.tv.ui.components.TvPosterCard
import com.personal.mirror.tv.ui.components.TvStateMessage
import com.personal.mirror.tv.ui.theme.TvColors
import com.personal.mirror.tv.ui.theme.TvDimens
import kotlinx.coroutines.delay

private val QWERTY_ROW_1 = listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p")
private val QWERTY_ROW_2 = listOf("a", "s", "d", "f", "g", "h", "j", "k", "l")
private val QWERTY_ROW_3 = listOf("z", "x", "c", "v", "b", "n", "m")

private val NUM_ROW_1 = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
private val NUM_ROW_2 = listOf("-", "'", ":", "&", "!", "?", ".", ",", "/")
private val NUM_ROW_3 = listOf("(", ")", "+", "#", "@", "$", "%")

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TvSearchScreen(
    api: NetMirrorClient,
    recentSearches: List<String>,
    entryFocusRequester: FocusRequester,
    railFocusRequester: FocusRequester? = null,
    gridState: LazyGridState = rememberLazyGridState(),
    initialQuery: String = "",
    initialQueryNonce: Int = 0,
    onRecordSearch: (String) -> Unit,
    onClearSearches: () -> Unit,
    onOpenTitle: (Ott, String) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf(initialQuery) }
    var textValue by remember { mutableStateOf(TextFieldValue(query, TextRange(query.length))) }
    var filterOtt by rememberSaveable { mutableStateOf<Ott?>(null) }
    var numberMode by rememberSaveable { mutableStateOf(false) }
    var result by remember { mutableStateOf<UnifiedSearchResult?>(null) }
    var retryNonce by remember { mutableStateOf(0) }
    var searching by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var isEditingText by remember { mutableStateOf(false) }
    var searchBarFocused by remember { mutableStateOf(false) }
    var pendingFocusResults by remember { mutableStateOf(false) }

    val context = LocalContext.current
    val view = LocalView.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val firstKeyFocus = remember { FocusRequester() }
    val firstResultFocus = remember { FocusRequester() }

    fun setQueryText(next: String) {
        query = next
        textValue = TextFieldValue(next, TextRange(next.length))
    }

    LaunchedEffect(initialQueryNonce) {
        if (initialQueryNonce > 0 && initialQuery.isNotBlank()) {
            setQueryText(initialQuery)
        }
    }

    fun openSystemKeyboard() {
        isEditingText = true
        runCatching { entryFocusRequester.requestFocus() }
    }

    fun closeSystemKeyboard() {
        isEditingText = false
        keyboardController?.hide()
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    BackHandler(enabled = isEditingText) {
        closeSystemKeyboard()
    }

    LaunchedEffect(isEditingText) {
        if (isEditingText) {
            runCatching { entryFocusRequester.requestFocus() }
            withFrameNanos { }
            keyboardController?.show()
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    LaunchedEffect(query, retryNonce) {
        if (textValue.text != query) {
            textValue = TextFieldValue(query, TextRange(query.length))
        }
        val clean = query.trim()
        if (clean.length < 2) {
            result = null
            error = null
            searching = false
            filterOtt = null
            return@LaunchedEffect
        }
        searching = true
        error = null
        result = null
        delay(320L)
        val res = api.unifiedSearch(clean) { partial ->
            if (filterOtt != null && filterOtt !in partial.pendingOtts && (partial.countsByOtt[filterOtt] ?: 0) == 0) {
                filterOtt = null
            }
            result = partial
        }
        result = res
        if (res.items.isEmpty() && res.failedOtts.isNotEmpty()) {
            error = "${partialSearchFailureMessage(res.failedOtts) ?: "Couldn't search catalogs."} Please try again."
        }
        if (res.items.isNotEmpty()) onRecordSearch(clean)
        searching = false
    }

    val pendingProviders = if (searching) {
        (result?.pendingOtts ?: Ott.entries).filter { filterOtt == null || it == filterOtt }
    } else emptyList()
    val filteredItems = remember(result, filterOtt) {
        val items = result?.items.orEmpty()
        if (filterOtt == null) items else items.filter { it.ott == filterOtt }
    }

    // Use portrait grid only when every visible result is genuinely portrait (e.g., Hotstar filter);
    // otherwise use 16:9 landscape cards matching Netflix/Prime search artwork so posters never clip!
    val usePortraitGrid = remember(filteredItems, pendingProviders) {
        filteredItems.isNotEmpty() && filteredItems.all { it.isPortrait } &&
                pendingProviders.none { it == Ott.NF || it == Ott.PV }
    }

    // Transfer focus cleanly to results after clicking a Recent Search chip or submitting IME Search
    LaunchedEffect(result, searching, pendingFocusResults) {
        if (pendingFocusResults && (filteredItems.isNotEmpty() || (!searching && result != null))) {
            pendingFocusResults = false
            withFrameNanos { }
            val focusedResult = filteredItems.isNotEmpty() && runCatching { firstResultFocus.requestFocus() }.isSuccess
            if (!focusedResult) {
                runCatching { entryFocusRequester.requestFocus() }
            }
        }
    }

    val leftToRail = remember(railFocusRequester) {
        if (railFocusRequester != null) Modifier.focusProperties { left = railFocusRequester } else Modifier
    }

    val row1 = if (numberMode) NUM_ROW_1 else QWERTY_ROW_1
    val row2 = if (numberMode) NUM_ROW_2 else QWERTY_ROW_2
    val row3 = if (numberMode) NUM_ROW_3 else QWERTY_ROW_3

    // Single unified LazyVerticalGrid so the QWERTY keyboard scrolls cleanly off-screen
    // while browsing search results, giving 100% of the TV viewport to posters.
    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Adaptive(minSize = if (usePortraitGrid) 144.dp else 228.dp),
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Canvas),
        contentPadding = PaddingValues(
            start = TvDimens.OverscanHorizontal,
            end = TvDimens.OverscanHorizontal,
            top = TvDimens.OverscanVertical,
            bottom = 44.dp,
        ),
        horizontalArrangement = Arrangement.spacedBy(TvDimens.CardGap),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 1. Header + Search Bar
        item(key = "header_bar", span = { GridItemSpan(maxLineSpan) }) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    text = "Search",
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.semantics { heading() },
                )

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            when {
                                isEditingText -> TvColors.Surface3
                                searchBarFocused -> TvColors.Surface2
                                else -> TvColors.Surface1
                            },
                        )
                        .border(
                            width = if (searchBarFocused || isEditingText) TvDimens.FocusBorderWidth else 1.dp,
                            color = if (searchBarFocused || isEditingText) {
                                TvColors.FocusRing
                            } else {
                                TvColors.InputBorder
                            },
                            shape = RoundedCornerShape(12.dp),
                        )
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = if (searchBarFocused || isEditingText) {
                            TvColors.TextPrimary
                        } else {
                            TvColors.TextSecondary
                        },
                        modifier = Modifier.size(20.dp),
                    )
                    Box(modifier = Modifier.weight(1f)) {
                        if (query.isEmpty()) {
                            Text(
                                text = when {
                                    isEditingText -> "Type a movie or show… (Back to close)"
                                    searchBarFocused -> "Press Down for the keyboard"
                                    else -> "Search movies, shows, and anime"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = TvColors.TextTertiary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = textValue,
                            onValueChange = {
                                textValue = it
                                query = it.text
                            },
                            readOnly = !isEditingText,
                            singleLine = true,
                            textStyle = MaterialTheme.typography.titleMedium.copy(color = TvColors.TextPrimary),
                            cursorBrush = SolidColor(if (isEditingText) TvColors.Accent else TvColors.Surface2),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = {
                                closeSystemKeyboard()
                                if (query.trim().length >= 2) {
                                    onRecordSearch(query.trim())
                                    pendingFocusResults = true
                                }
                            }),
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics {
                                    contentDescription = if (query.isBlank()) {
                                        "Search movies and shows"
                                    } else {
                                        "Search movies and shows, $query"
                                    }
                                }
                                .focusRequester(entryFocusRequester)
                                .then(
                                    if (!isEditingText) {
                                        leftToRail.focusProperties { down = firstKeyFocus }
                                    } else {
                                        Modifier
                                    },
                                )
                                .onFocusChanged { state ->
                                    searchBarFocused = state.isFocused
                                    if (!state.isFocused && isEditingText) {
                                        closeSystemKeyboard()
                                    }
                                }
                                .onPreviewKeyEvent { keyEvent ->
                                    val code = keyEvent.nativeKeyEvent.keyCode
                                    if (keyEvent.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                    when (code) {
                                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                                            if (!isEditingText) {
                                                openSystemKeyboard()
                                                true
                                            } else {
                                                false
                                            }
                                        }
                                        KeyEvent.KEYCODE_DPAD_DOWN -> {
                                            if (isEditingText) closeSystemKeyboard()
                                            if (runCatching { firstKeyFocus.requestFocus() }.isFailure) {
                                                focusManager.moveFocus(FocusDirection.Down)
                                            }
                                            true
                                        }
                                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                                            if (!isEditingText || query.isEmpty() || textValue.selection.start == 0) {
                                                if (isEditingText) closeSystemKeyboard()
                                                focusManager.moveFocus(FocusDirection.Left)
                                            } else {
                                                false
                                            }
                                        }
                                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                            if (!isEditingText || textValue.selection.end >= query.length) {
                                                if (isEditingText) closeSystemKeyboard()
                                                focusManager.moveFocus(FocusDirection.Right)
                                            } else {
                                                false
                                            }
                                        }
                                        KeyEvent.KEYCODE_DEL -> {
                                            if (!isEditingText && query.isNotEmpty()) {
                                                setQueryText(query.dropLast(1))
                                                true
                                            } else {
                                                false
                                            }
                                        }
                                        else -> {
                                            if (!isEditingText) {
                                                val unicode = keyEvent.nativeKeyEvent.unicodeChar
                                                if (unicode > 0 && !Character.isISOControl(unicode)) {
                                                    setQueryText(query + unicode.toChar())
                                                    openSystemKeyboard()
                                                    return@onPreviewKeyEvent true
                                                }
                                            }
                                            false
                                        }
                                    }
                                },
                        )
                    }
                    if (searching) {
                        CircularProgressIndicator(
                            color = TvColors.Accent,
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                        )
                    }
                }

                if (query.isNotEmpty()) {
                    TvFocusableSurface(
                        onClick = {
                            closeSystemKeyboard()
                            setQueryText("")
                            runCatching { entryFocusRequester.requestFocus() }
                        },
                        modifier = Modifier.size(46.dp),
                        shape = RoundedCornerShape(12.dp),
                        backgroundColor = TvColors.Surface1,
                        focusedBackgroundColor = TvColors.Surface3,
                        scaleOnFocus = 1.03f,
                        role = Role.Button,
                        contentDescription = "Clear search",
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = null,
                            tint = TvColors.TextPrimary,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                }
            }
        }

        // 2. Standard Horizontal QWERTY Keyboard (scrolls away automatically when browsing results below)
        item(key = "qwerty_keyboard", span = { GridItemSpan(maxLineSpan) }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(TvColors.Surface1)
                    .border(1.dp, TvColors.HairlineSubtle, RoundedCornerShape(14.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp)
                    .focusGroup(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // Row 1: Q W E R T Y U I O P + Backspace
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    row1.forEachIndexed { idx, ch ->
                        TvQwertyKey(
                            label = ch.uppercase(),
                            contentDescription = if (numberMode) "Key $ch" else "Letter ${ch.uppercase()}",
                            onClick = { setQueryText(query + ch) },
                            modifier = Modifier
                                .weight(1f)
                                .then(if (idx == 0) Modifier.focusRequester(firstKeyFocus) else Modifier)
                                .then(if (idx == 0) leftToRail else Modifier),
                        )
                    }
                    TvFocusableSurface(
                        onClick = { if (query.isNotEmpty()) setQueryText(query.dropLast(1)) },
                        modifier = Modifier
                            .weight(1.35f)
                            .height(38.dp),
                        shape = RoundedCornerShape(8.dp),
                        backgroundColor = TvColors.Surface2,
                        focusedBackgroundColor = TvColors.Surface3,
                        borderColor = TvColors.HairlineSubtle,
                        focusedBorderColor = TvColors.FocusRing,
                        scaleOnFocus = 1.04f,
                        role = Role.Button,
                        contentDescription = "Backspace",
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Backspace,
                            contentDescription = null,
                            tint = TvColors.TextPrimary,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .size(18.dp),
                        )
                    }
                }

                // Row 2: A S D F G H J K L + Clear
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    row2.forEachIndexed { idx, ch ->
                        TvQwertyKey(
                            label = ch.uppercase(),
                            contentDescription = if (numberMode) "Key $ch" else "Letter ${ch.uppercase()}",
                            onClick = { setQueryText(query + ch) },
                            modifier = Modifier
                                .weight(1f)
                                .then(if (idx == 0) leftToRail else Modifier),
                        )
                    }
                    TvFocusableSurface(
                        onClick = { setQueryText("") },
                        modifier = Modifier
                            .weight(1.5f)
                            .height(38.dp),
                        shape = RoundedCornerShape(8.dp),
                        backgroundColor = TvColors.Surface2,
                        focusedBackgroundColor = TvColors.Surface3,
                        borderColor = TvColors.HairlineSubtle,
                        focusedBorderColor = TvColors.FocusRing,
                        scaleOnFocus = 1.04f,
                        role = Role.Button,
                        contentDescription = "Clear text",
                    ) { focused ->
                        Text(
                            text = "Clear",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (focused) TvColors.TextPrimary else TvColors.TextSecondary,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                }

                // Row 3: 123/ABC + Z X C V B N M + Space
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    TvFocusableSurface(
                        onClick = { numberMode = !numberMode },
                        modifier = Modifier
                            .weight(1.45f)
                            .height(38.dp)
                            .then(leftToRail),
                        shape = RoundedCornerShape(8.dp),
                        backgroundColor = TvColors.Surface2,
                        focusedBackgroundColor = TvColors.Surface3,
                        borderColor = TvColors.HairlineSubtle,
                        focusedBorderColor = TvColors.FocusRing,
                        scaleOnFocus = 1.04f,
                        role = Role.Button,
                        contentDescription = if (numberMode) "Switch to letters" else "Switch to numbers and symbols",
                    ) {
                        Text(
                            text = if (numberMode) "ABC" else "123",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = TvColors.TextPrimary,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                    row3.forEach { ch ->
                        TvQwertyKey(
                            label = ch.uppercase(),
                            contentDescription = if (numberMode) "Key $ch" else "Letter ${ch.uppercase()}",
                            onClick = { setQueryText(query + ch) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    TvFocusableSurface(
                        onClick = { if (query.isNotEmpty() && !query.endsWith(" ")) setQueryText("$query ") },
                        modifier = Modifier
                            .weight(2.6f)
                            .height(38.dp),
                        shape = RoundedCornerShape(8.dp),
                        backgroundColor = TvColors.Surface2,
                        focusedBackgroundColor = TvColors.Surface3,
                        borderColor = TvColors.HairlineSubtle,
                        focusedBorderColor = TvColors.FocusRing,
                        scaleOnFocus = 1.03f,
                        role = Role.Button,
                        contentDescription = "Space",
                    ) { focused ->
                        Row(
                            modifier = Modifier.align(Alignment.Center),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SpaceBar,
                                contentDescription = null,
                                tint = TvColors.TextPrimary,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "Space",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (focused) TvColors.TextPrimary else TvColors.TextSecondary,
                            )
                        }
                    }
                }
            }
        }

        // 3. OTT Filter Chips or Recent Searches
        val currentResult = result
        if (currentResult != null && currentResult.items.isNotEmpty()) {
            item(key = "ott_filters", span = { GridItemSpan(maxLineSpan) }) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TvFilterChip(
                        label = "All (${currentResult.items.size})",
                        selected = filterOtt == null,
                        onClick = { filterOtt = null },
                        modifier = leftToRail,
                    )
                    Ott.entries.forEach { ott ->
                        val count = currentResult.countsByOtt[ott] ?: 0
                        if (count > 0) {
                            TvFilterChip(
                                label = "${ott.displayName} ($count)",
                                selected = filterOtt == ott,
                                onClick = { filterOtt = if (filterOtt == ott) null else ott },
                            )
                        }
                    }
                }
            }
        } else if (!searching && result == null && recentSearches.isNotEmpty()) {
            item(key = "recent_searches", span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Recent Searches",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.semantics { heading() },
                        )
                        TvFilterChip(
                            label = "Clear History",
                            selected = false,
                            onClick = {
                                onClearSearches()
                                runCatching { entryFocusRequester.requestFocus() }
                            },
                        )
                    }
                    LazyRow(
                        contentPadding = PaddingValues(vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .focusRestorer()
                            .focusGroup(),
                    ) {
                        items(recentSearches.size, key = { recentSearches[it] }) { idx ->
                            val recent = recentSearches[idx]
                            TvFocusableSurface(
                                onClick = {
                                    pendingFocusResults = true
                                    setQueryText(recent)
                                },
                                modifier = Modifier
                                    .height(38.dp)
                                    .then(if (idx == 0) leftToRail else Modifier),
                                shape = RoundedCornerShape(9.dp),
                                backgroundColor = TvColors.Surface1,
                                focusedBackgroundColor = TvColors.Surface3,
                                scaleOnFocus = 1.02f,
                                role = Role.Button,
                            ) { focused ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxHeight()
                                        .padding(horizontal = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.History,
                                        contentDescription = null,
                                        tint = if (focused) TvColors.TextPrimary else TvColors.TextSecondary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = recent,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = TvColors.TextPrimary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // T3: Surface partial platform failures above results with a direct Retry action.
        if (currentResult != null && currentResult.items.isNotEmpty() && currentResult.failedOtts.isNotEmpty()) {
            val failureText = partialSearchFailureMessage(currentResult.failedOtts)
            if (failureText != null) {
                item(key = "partial_failure_banner", span = { GridItemSpan(maxLineSpan) }) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .clip(RoundedCornerShape(10.dp))
                            .background(TvColors.Surface1)
                            .border(1.dp, TvColors.Hairline, RoundedCornerShape(10.dp))
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = failureText,
                            style = MaterialTheme.typography.bodySmall,
                            color = TvColors.TextSecondary,
                            modifier = Modifier.weight(1f),
                        )
                        TvActionButton(
                            label = "Retry",
                            onClick = { retryNonce++ },
                            modifier = leftToRail,
                        )
                    }
                }
            }
        }

        // 4. Search Results Grid (16:9 landscape for Netflix/Prime, portrait when Hotstar-only; never clipped!)
        when {
            error != null -> item(key = "state_error", span = { GridItemSpan(maxLineSpan) }) {
                TvStateMessage(
                    title = "Couldn't complete search",
                    subtitle = error.orEmpty(),
                    actionLabel = "Retry",
                    onAction = { retryNonce++ },
                    liveAnnounce = true,
                )
            }
            !searching && result != null && filteredItems.isEmpty() -> item(key = "state_empty", span = { GridItemSpan(maxLineSpan) }) {
                TvStateMessage(
                    title = "No results",
                    subtitle = "Try a different keyword or switch platform filter.",
                    liveAnnounce = true,
                )
            }
            filteredItems.isNotEmpty() -> {
                itemsIndexed(
                    items = filteredItems,
                    key = { _, it -> "${it.ott.code}_${it.id}" },
                ) { idx, item ->
                    val cardWidth = if (usePortraitGrid) TvDimens.PortraitWidth else TvDimens.LandscapeWidth
                    val cardHeight = if (usePortraitGrid) TvDimens.PortraitHeight else TvDimens.LandscapeHeight
                    // Fit portrait artwork (e.g. Hotstar) cleanly inside landscape cards without cropping faces/titles
                    val scaleMode = if (!usePortraitGrid && item.isPortrait) ContentScale.Fit else ContentScale.Crop
                    TvPosterCard(
                        imageUrl = item.poster,
                        title = item.title,
                        width = cardWidth,
                        height = cardHeight,
                        ott = item.ott,
                        contentScale = scaleMode,
                        modifier = if (idx == 0) Modifier.focusRequester(firstResultFocus) else Modifier,
                        onClick = { onOpenTitle(item.ott, item.id) },
                    )
                }
            }
            searching -> Unit
            else -> item(key = "state_prompt", span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    Spacer(Modifier.height(6.dp))
                    TvStateMessage(
                        title = "Search across Netflix, Prime, Hotstar, Anime & VegaPlay",
                        subtitle = "Use the QWERTY keyboard above, or search on your phone in Mirror Mobile and tap \"Play on TV\".",
                    )
                }
            }
        }
        itemsIndexed(pendingProviders, key = { _, ott -> "pending-${ott.code}" }) { _, ott ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(
                    Modifier.fillMaxWidth()
                        .height(if (usePortraitGrid) TvDimens.PortraitHeight else TvDimens.LandscapeHeight)
                        .background(TvColors.Surface2, RoundedCornerShape(8.dp)),
                )
                Text(
                    "Searching ${ott.displayName}…",
                    style = MaterialTheme.typography.labelMedium,
                    color = TvColors.TextSecondary,
                )
            }
        }
    }
}

@Composable
private fun TvQwertyKey(
    label: String,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TvFocusableSurface(
        onClick = onClick,
        modifier = modifier.height(38.dp),
        shape = RoundedCornerShape(8.dp),
        backgroundColor = TvColors.Surface2,
        focusedBackgroundColor = TvColors.Surface3,
        borderColor = TvColors.HairlineSubtle,
        focusedBorderColor = TvColors.FocusRing,
        scaleOnFocus = 1.06f,
        role = Role.Button,
        contentDescription = contentDescription,
    ) {
        Text(
            text = label,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = TvColors.TextPrimary,
            modifier = Modifier.align(Alignment.Center),
        )
    }
}
