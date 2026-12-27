package com.personal.mirror.ui.screens

import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.SearchItem
import com.personal.mirror.data.api.UnifiedSearchResult

internal val SEARCH_PROVIDER_ORDER: List<Ott> = listOf(Ott.NF, Ott.PV, Ott.HS, Ott.ANIME, Ott.VEGA)
internal const val MIN_SEARCH_QUERY_LENGTH: Int = 2

internal enum class SearchRowStatus {
    LOADING,
    LOADED,
    FAILED,
}

internal data class SearchProviderRow(
    val ott: Ott,
    val status: SearchRowStatus,
    val items: List<SearchItem> = emptyList(),
    val isPortrait: Boolean = defaultPortraitForOtt(ott),
    val skeletonCount: Int = defaultSkeletonCount(isPortrait),
)

internal data class SearchUiState(
    val activeRequestId: Int = 0,
    val activeQuery: String = "",
    val searching: Boolean = false,
    val result: UnifiedSearchResult? = null,
    val error: String? = null,
)

internal fun defaultPortraitForOtt(ott: Ott): Boolean =
    ott == Ott.HS || ott == Ott.ANIME || ott == Ott.VEGA

internal fun defaultSkeletonCount(isPortrait: Boolean): Int =
    if (isPortrait) 4 else 3

internal fun orderSearchPlatforms(platforms: Iterable<Ott>): List<Ott> =
    platforms.distinct().sortedBy { ott ->
        val idx = SEARCH_PROVIDER_ORDER.indexOf(ott)
        if (idx >= 0) idx else SEARCH_PROVIDER_ORDER.size + ott.ordinal
    }

internal fun formatFailedProvidersMessage(failedOtts: Iterable<Ott>): String =
    "Couldn't check ${orderSearchPlatforms(failedOtts).joinToString { it.displayName }}. Please try again."

internal fun beginSearch(
    state: SearchUiState,
    rawQuery: String,
): SearchUiState {
    val trimmed = rawQuery.trim()
    val nextRequestId = state.activeRequestId + 1
    if (trimmed.length < MIN_SEARCH_QUERY_LENGTH) {
        return SearchUiState(
            activeRequestId = nextRequestId,
            activeQuery = "",
            searching = false,
            result = null,
            error = null,
        )
    }
    return SearchUiState(
        activeRequestId = nextRequestId,
        activeQuery = trimmed,
        searching = true,
        result = null,
        error = null,
    )
}

internal fun isCurrentSearchUpdate(
    state: SearchUiState,
    requestId: Int,
    query: String,
    snapshot: UnifiedSearchResult,
): Boolean {
    val trimmed = query.trim()
    return trimmed.length >= MIN_SEARCH_QUERY_LENGTH &&
        requestId == state.activeRequestId &&
        trimmed == state.activeQuery &&
        snapshot.query.trim() == trimmed
}

internal fun applySearchUpdate(
    state: SearchUiState,
    requestId: Int,
    query: String,
    snapshot: UnifiedSearchResult,
    isFinal: Boolean,
): SearchUiState {
    if (!isCurrentSearchUpdate(state, requestId, query, snapshot)) {
        return state
    }
    val nextError = if (isFinal && snapshot.items.isEmpty() && snapshot.failedOtts.isNotEmpty()) {
        formatFailedProvidersMessage(snapshot.failedOtts)
    } else {
        null
    }
    return state.copy(
        searching = !isFinal && snapshot.pendingOtts.isNotEmpty(),
        result = snapshot,
        error = nextError,
    )
}

internal fun shouldRecordSearch(
    state: SearchUiState,
    requestId: Int,
    query: String,
    snapshot: UnifiedSearchResult,
): Boolean = isCurrentSearchUpdate(state, requestId, query, snapshot) && snapshot.items.isNotEmpty()

internal fun resolveFilterAfterSearchUpdate(
    currentFilter: Ott?,
    snapshot: UnifiedSearchResult,
): Ott? {
    if (currentFilter == null) return null
    val stillPending = currentFilter in snapshot.pendingOtts
    val hasMatches = (snapshot.countsByOtt[currentFilter] ?: 0) > 0
    val failed = currentFilter in snapshot.failedOtts
    // Reset only when the filtered provider finished cleanly with zero results so users aren't stuck on an invisible filter.
    return if (!stillPending && !hasMatches && !failed) null else currentFilter
}

internal fun buildSearchProviderRows(
    platforms: Iterable<Ott>,
    result: UnifiedSearchResult?,
    searching: Boolean,
    filterOtt: Ott?,
): List<SearchProviderRow> {
    val ordered = orderSearchPlatforms(platforms)
    val visiblePlatforms = if (filterOtt == null) ordered else ordered.filter { it == filterOtt }
    val itemsByOtt = result?.items.orEmpty().groupBy { it.ott }

    return buildList {
        for (ott in visiblePlatforms) {
            val ottItems = itemsByOtt[ott].orEmpty().distinctBy { it.id }
            val isPending = when {
                result != null -> ott in result.pendingOtts
                searching -> true
                else -> false
            }
            val isFailed = result != null && ott in result.failedOtts

            when {
                ottItems.isNotEmpty() -> {
                    val isPortrait = ottItems.all { it.isPortrait }
                    add(
                        SearchProviderRow(
                            ott = ott,
                            status = SearchRowStatus.LOADED,
                            items = ottItems,
                            isPortrait = isPortrait,
                            skeletonCount = 0,
                        ),
                    )
                }
                isPending -> {
                    val isPortrait = defaultPortraitForOtt(ott)
                    add(
                        SearchProviderRow(
                            ott = ott,
                            status = SearchRowStatus.LOADING,
                            items = emptyList(),
                            isPortrait = isPortrait,
                            skeletonCount = defaultSkeletonCount(isPortrait),
                        ),
                    )
                }
                isFailed -> {
                    val isPortrait = defaultPortraitForOtt(ott)
                    add(
                        SearchProviderRow(
                            ott = ott,
                            status = SearchRowStatus.FAILED,
                            items = emptyList(),
                            isPortrait = isPortrait,
                            skeletonCount = 0,
                        ),
                    )
                }
            }
        }
    }
}
