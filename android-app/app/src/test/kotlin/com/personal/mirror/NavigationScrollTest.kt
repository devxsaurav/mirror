package com.personal.mirror

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationScrollTest {
    private val nav = NavigationScroll(32f)

    private fun drag(y: Float, remaining: Float = 0f) {
        val consumed = nav.onPostScroll(Offset(0f, y), Offset(0f, remaining), NestedScrollSource.UserInput)
        assertEquals(Offset.Zero, consumed)
    }

    @Test fun compactRequiresSustainedDragAndReversesOnScrollBack() {
        drag(-24f)
        drag(4f)
        drag(-12f)
        assertFalse(nav.compact)
        drag(-20f)
        assertTrue(nav.compact)
        drag(10f)
        assertTrue(nav.compact)
        drag(22f)
        assertFalse(nav.compact)
    }

    @Test fun ignoresHorizontalRailsAndProgrammaticScroll() {
        nav.onPostScroll(Offset(-100f, 0f), Offset.Zero, NestedScrollSource.UserInput)
        nav.onPostScroll(Offset(0f, -100f), Offset.Zero, NestedScrollSource.SideEffect)
        assertFalse(nav.compact)
    }

    @Test fun reachingTopRestoresLabelsEvenOnShortDrag() {
        drag(-40f)
        drag(6f, remaining = 8f)
        assertFalse(nav.compact)
    }
}
