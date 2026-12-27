package com.personal.mirror.cast

import org.junit.Assert.*
import org.junit.Test

class CastViewerTest {
    private val status = CastPlaybackStatus(
        state = CastPlaybackStatus.STATE_PLAYING, title = "Private", poster = "private.jpg",
        errorMessage = "Private info", sessionId = "cast", positionMs = 20, durationMs = 100,
    )

    @Test fun onlyTheSenderMaySeeMatchingPlayback() {
        assertSame(status, status.visibleTo("main", "main", "cast"))
        for (viewer in listOf(null, "guest", "main")) {
            for (session in listOf("", "foreign", "cast")) {
                if (viewer == "main" && session == "cast") continue
                val visible = status.copy(sessionId = session).visibleTo(viewer, "main", "cast")
                assertEquals("Playing on TV", visible.title)
                assertTrue(visible.poster.isEmpty() && visible.errorMessage.isEmpty())
                assertTrue(visible.isActive)
                assertEquals(20L, visible.positionMs)
            }
        }
    }
}
