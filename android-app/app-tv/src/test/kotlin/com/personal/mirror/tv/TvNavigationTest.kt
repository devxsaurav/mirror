package com.personal.mirror.tv

import androidx.compose.ui.test.onAllNodesWithContentDescription
import org.junit.Before
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-xhdpi")
class TvNavigationTest {

    @get:Rule
    val rule = createAndroidComposeRule<TvMainActivity>()

    /** The shell is only drawn once profiles have loaded off the main thread. */
    @Before
    fun awaitShell() {
        rule.waitUntil(10_000L) {
            rule.onAllNodesWithContentDescription("Settings").fetchSemanticsNodes().isNotEmpty()
        }
        rule.waitForIdle()
    }

    private fun focusedSummary(): List<String> =
        rule.onAllNodes(isFocused()).fetchSemanticsNodes().map { node ->
            val texts = node.config.getOrElseNullable(SemanticsProperties.Text) { null }
                ?.joinToString("/") { it.text }.orEmpty()
            val cds = node.config.getOrElseNullable(SemanticsProperties.ContentDescription) { null }
                ?.joinToString("/").orEmpty()
            listOf(texts, cds).filter { it.isNotBlank() }.joinToString("|")
        }

    private fun press(key: Key) {
        rule.onAllNodes(isRoot()).onLast().performKeyInput { pressKey(key) }
        rule.waitForIdle()
    }

    @Test
    fun railLeftEntersActiveDestinationAndDownTraversesAllItems() {
        rule.waitForIdle()
        // Wait for Home feed or top bar to settle with a focused node
        assertTrue("Initial screen must have a focused node, got ${focusedSummary()}", focusedSummary().isNotEmpty())

        // Pressing Left from Home Watch/content must land on Home in the sidebar rail (not Settings!)
        press(Key.DirectionLeft)
        rule.onNodeWithContentDescription("Home").assertIsFocused()

        // Pressing Up at top of rail stays clamped on Home
        press(Key.DirectionUp)
        rule.onNodeWithContentDescription("Home").assertIsFocused()

        // Traverse down the entire rail cleanly (Movies sits right after Home)
        press(Key.DirectionDown)
        rule.onNodeWithContentDescription("Movies").assertIsFocused()

        press(Key.DirectionDown)
        rule.onNodeWithContentDescription("Search").assertIsFocused()

        press(Key.DirectionDown)
        rule.onNodeWithContentDescription("Library").assertIsFocused()

        press(Key.DirectionDown)
        rule.onNodeWithContentDescription("Phone remote").assertIsFocused()

        press(Key.DirectionDown)
        rule.onNodeWithContentDescription("Settings").assertIsFocused()

        // Switch profile sits below the destinations and is the bottom of the rail
        press(Key.DirectionDown)
        rule.onNodeWithContentDescription("Switch profile", substring = true).assertIsFocused()
        press(Key.DirectionDown)
        rule.onNodeWithContentDescription("Switch profile", substring = true).assertIsFocused()
    }

    @Test
    fun settingsIsFullyAccessibleViaSelectAndDpadRight() {
        rule.waitForIdle()

        // Move to rail -> Settings
        rule.onNodeWithContentDescription("Settings").requestFocus()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Settings").assertIsFocused()

        // Select Settings -> focus hands off directly into Settings content (Verify playback / Verify again)
        press(Key.DirectionCenter)
        val afterSelect = focusedSummary()
        assertTrue(
            "Selecting Settings should focus Settings content, got $afterSelect",
            afterSelect.any { it.contains("Verify playback") || it.contains("Verify again") },
        )

        // Move Left back to Settings rail item
        press(Key.DirectionLeft)
        rule.onNodeWithContentDescription("Settings").assertIsFocused()

        // Move Right from Settings rail item -> MUST enter Settings content (never dead/empty!)
        press(Key.DirectionRight)
        val afterRight = focusedSummary()
        assertTrue(
            "DPAD_RIGHT from Settings rail must focus Settings content, got $afterRight",
            afterRight.isNotEmpty() && afterRight.none { it.contains("Settings") },
        )

        // Move Down to Max Video Quality row, move Right to 720p, and select it
        press(Key.DirectionDown)
        val onQualityRow = focusedSummary()
        assertTrue("Expected quality row focus, got $onQualityRow", onQualityRow.isNotEmpty())

        // Left from leftmost chip on Max Video Quality must return directly to Settings rail (not jump diagonally!)
        rule.onAllNodesWithText("Auto").onFirst().requestFocus()
        rule.waitForIdle()
        press(Key.DirectionLeft)
        rule.onNodeWithContentDescription("Settings").assertIsFocused()

        // Right from Settings rail must re-enter Settings content cleanly
        press(Key.DirectionRight)
        val reentered = focusedSummary()
        assertTrue("Re-entering Settings via Right must focus Settings content, got $reentered", reentered.isNotEmpty())
        assertFalse("Re-entering Settings via Right must leave rail, got $reentered", reentered.any { it.contains("Settings") })

        // Select 720p via D-pad and confirm preference actually persists
        rule.onNodeWithText("720p").requestFocus()
        rule.waitForIdle()
        press(Key.DirectionCenter)
        assertEquals(720, TvMirrorApp.instance.prefs.currentTrackPrefs().maxHeight)

        // Reset back to Auto (0)
        rule.onAllNodesWithText("Auto").onFirst().requestFocus()
        rule.waitForIdle()
        press(Key.DirectionCenter)
        assertEquals(0, TvMirrorApp.instance.prefs.currentTrackPrefs().maxHeight)

        // Navigate down across rows and verify focus stays alive throughout the LazyColumn
        repeat(6) {
            press(Key.DirectionDown)
            assertTrue("Focus must remain alive while scrolling Settings rows", focusedSummary().isNotEmpty())
        }
    }

    @Test
    fun backPressMovesFromContentToRailThenHome() {
        rule.waitForIdle()

        // Enter Settings from rail
        rule.onNodeWithContentDescription("Settings").requestFocus()
        rule.waitForIdle()
        press(Key.DirectionCenter)
        assertFalse(focusedSummary().any { it.contains("Settings") })

        // First Back from Settings content -> focuses Settings in sidebar rail
        rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Settings").assertIsFocused()

        // Second Back from non-Home rail item -> returns to Home rail item
        rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Home").assertIsFocused()

        // Right from Home rail item -> enters Home content cleanly
        press(Key.DirectionRight)
        val homeContent = focusedSummary()
        assertTrue("Right from Home rail must focus Home content, got $homeContent", homeContent.isNotEmpty())
        assertFalse("Right from Home rail must leave rail, got $homeContent", homeContent.any { it == "Home|Home" })
    }

    @Test
    fun switchingNetflixToPrimeKeepsFocusAliveAndNavigable() {
        rule.waitForIdle()

        // Focus Prime Video chip in HomeTopOverlayBar and activate it
        rule.onNodeWithText("Prime Video").requestFocus()
        rule.waitForIdle()
        rule.onNodeWithText("Prime Video").assertIsFocused()

        press(Key.DirectionCenter)
        // Immediately after clicking Prime Video, focus MUST stay on Prime Video (never yanked to rail or dropped!)
        val immediatelyAfter = focusedSummary()
        assertTrue(
            "Switching Netflix -> Prime must keep focus on Prime Video chip, got $immediatelyAfter",
            immediatelyAfter.any { it.contains("Prime Video") },
        )

        // Allow Prime feed load to settle
        Thread.sleep(600)
        rule.waitForIdle()

        // Focus must STILL be inside Home content (not dropped)
        val afterLoad = focusedSummary()
        assertTrue("Focus must remain alive after Prime loads, got $afterLoad", afterLoad.isNotEmpty())
        assertFalse("Focus must not jump back to rail after Prime loads, got $afterLoad", afterLoad.any { it == "Home|Home" })

        // Pressing Right moves to Hotstar, pressing Left moves back to Prime Video
        press(Key.DirectionRight)
        rule.onNodeWithText("Hotstar").assertIsFocused()

        press(Key.DirectionLeft)
        rule.onNodeWithText("Prime Video").assertIsFocused()

        // Pressing Down enters Prime content (Watch / rows) cleanly
        press(Key.DirectionDown)
        val afterDown = focusedSummary()
        assertTrue("DPAD_DOWN from Prime Video bar must enter Prime content, got $afterDown", afterDown.isNotEmpty())

        // Pressing Left into rail and then Right back to Home must NOT dead-focus LazyColumn
        rule.onNodeWithContentDescription("Home").requestFocus()
        rule.waitForIdle()
        press(Key.DirectionRight)
        val afterRailRight = focusedSummary()
        assertTrue("DPAD_RIGHT from Home rail must focus Home content, got $afterRailRight", afterRailRight.isNotEmpty())
        assertFalse("DPAD_RIGHT must leave Home rail, got $afterRailRight", afterRailRight.any { it.contains("Home") })
    }

    @Test
    fun librarySearchAndRemoteDestinationsAreAllAccessibleWithDpad() {
        rule.waitForIdle()

        // Library: select from rail -> Watchlist tab focused -> Right to History -> Left to Watchlist -> Left to Library rail -> Right back to Watchlist
        rule.onNodeWithContentDescription("Library").requestFocus()
        rule.waitForIdle()
        press(Key.DirectionCenter)
        assertTrue("Library select should focus Watchlist, got ${focusedSummary()}", focusedSummary().any { it.contains("Watchlist") })

        press(Key.DirectionRight)
        assertTrue("Right from Watchlist should focus History, got ${focusedSummary()}", focusedSummary().any { it.contains("History") })

        press(Key.DirectionLeft)
        assertTrue("Left from History should focus Watchlist, got ${focusedSummary()}", focusedSummary().any { it.contains("Watchlist") })

        press(Key.DirectionLeft)
        rule.onNodeWithContentDescription("Library").assertIsFocused()

        press(Key.DirectionRight)
        assertTrue("Right from Library rail should return to Watchlist, got ${focusedSummary()}", focusedSummary().any { it.contains("Watchlist") })

        // Search: select from rail -> search box focused -> Left returns to Search rail -> Right returns to search box
        rule.onNodeWithContentDescription("Search").requestFocus()
        rule.waitForIdle()
        press(Key.DirectionCenter)
        assertTrue("Search select should focus search input, got ${focusedSummary()}", focusedSummary().isNotEmpty())

        press(Key.DirectionLeft)
        rule.onNodeWithContentDescription("Search").assertIsFocused()

        press(Key.DirectionRight)
        assertTrue("Right from Search rail should enter Search content, got ${focusedSummary()}", focusedSummary().isNotEmpty())

        // Phone remote: select from rail -> button focused -> Left returns to Phone remote rail -> Right returns to content
        rule.onNodeWithContentDescription("Phone remote").requestFocus()
        rule.waitForIdle()
        press(Key.DirectionCenter)
        assertTrue("Remote select should focus primary action, got ${focusedSummary()}", focusedSummary().isNotEmpty())

        press(Key.DirectionLeft)
        rule.onNodeWithContentDescription("Phone remote").assertIsFocused()

        press(Key.DirectionRight)
        val remoteRight = focusedSummary()
        assertTrue("Right from Remote rail should enter Remote content, got $remoteRight", remoteRight.isNotEmpty())
        assertEquals(false, remoteRight.any { it.contains("Phone remote") })
    }

    @Test
    fun railDpadRightSwitchesToHighlightedDestinationDirectly() {
        rule.waitForIdle()

        // Focus Settings in the rail (while currentDest is still Home)
        rule.onNodeWithContentDescription("Settings").requestFocus()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Settings").assertIsFocused()

        // Pressing Right directly should switch to Settings and enter Settings content
        press(Key.DirectionRight)
        val afterRight = focusedSummary()
        assertTrue(
            "DPAD_RIGHT on highlighted Settings rail item must switch into Settings content, got $afterRight",
            afterRight.any { it.contains("Verify playback") || it.contains("Verify again") },
        )
    }

    @Test
    fun railAndFilterChipsExposeAccessibleRolesAndSelectionWithoutDuplication() {
        rule.waitForIdle()

        // Rail items expose Role.Tab, selected state, and no duplicated label text
        rule.onNodeWithContentDescription("Home")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
            .assertIsSelected()

        val homeNode = rule.onNodeWithContentDescription("Home").fetchSemanticsNode()
        val rawTexts = homeNode.config.getOrElseNullable(SemanticsProperties.Text) { null }.orEmpty()
        assertTrue("Rail tab should not duplicate label text alongside contentDescription, got $rawTexts", rawTexts.isEmpty())

        // OTT switcher exposes Role.Tab and selected state
        rule.onNodeWithText("Netflix")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
            .assertIsSelected()
    }

    @Test
    fun remoteNamePickerClosesOnBackAndRestoresFocus() {
        rule.waitForIdle()

        // Open Phone remote
        rule.onNodeWithContentDescription("Phone remote").requestFocus()
        rule.waitForIdle()
        press(Key.DirectionCenter)

        // Open Rename TV picker -> first preset chip should be focused automatically
        rule.onNodeWithText("Rename TV").requestFocus()
        rule.waitForIdle()
        press(Key.DirectionCenter)
        assertTrue(
            "Opening Rename TV should focus first preset chip, got ${focusedSummary()}",
            focusedSummary().any { it.contains("Living Room TV") },
        )

        // Pressing Back should close the name picker and return focus to Rename TV (not jump to rail!)
        rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        rule.onNodeWithText("Rename TV").assertIsFocused()
    }

    @Test
    fun otpDialogKeypadLeftReachesNewCodeAndSignOutRestoresFocus() {
        rule.waitForIdle()

        // Set a dummy token so Settings shows Refresh Session + Sign Out
        TvMirrorApp.instance.prefs.saveToken("test-token-123")
        rule.waitForIdle()

        // Open Settings
        rule.onNodeWithContentDescription("Settings").requestFocus()
        rule.waitForIdle()
        press(Key.DirectionCenter)

        // Open OTP dialog via Verify again
        rule.onNodeWithText("Verify again").requestFocus()
        rule.waitForIdle()
        press(Key.DirectionCenter)

        // Keypad digit 1 is focused -> pressing Left must land directly on New Code
        press(Key.DirectionLeft)
        val afterLeft = focusedSummary()
        assertTrue(
            "DPAD_LEFT from OTP keypad digit 1 must focus New Code button, got $afterLeft",
            afterLeft.any { it.contains("New Code") || it.contains("Loading Code") },
        )

        // Close OTP dialog via Cancel
        rule.onNodeWithText("Cancel").requestFocus()
        rule.waitForIdle()
        press(Key.DirectionCenter)

        // Confirm Clear verification -> button unmounts, focus must land cleanly on Verify playback!
        rule.onNodeWithText("Clear verification").requestFocus()
        rule.waitForIdle()
        press(Key.DirectionCenter)

        // Confirm dialog defaults to Cancel -> move Right to Clear and press Center
        rule.onNodeWithText("Cancel").assertIsFocused()
        press(Key.DirectionRight)
        press(Key.DirectionCenter)

        val afterSignOut = focusedSummary()
        assertTrue(
            "After confirming Clear verification, focus must move to Verify playback instead of dropping, got $afterSignOut",
            afterSignOut.any { it.contains("Verify playback") },
        )
    }

    @Test
    fun libraryTabPreservesSelectionAcrossRailSwitches() {
        rule.waitForIdle()

        // Open Library and switch to History tab
        rule.onNodeWithContentDescription("Library").requestFocus()
        rule.waitForIdle()
        press(Key.DirectionCenter)
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        assertTrue("History tab should be focused, got ${focusedSummary()}", focusedSummary().any { it.contains("History") })

        // Switch away to Settings and return to Library -> History tab should still be selected & focused
        rule.onNodeWithContentDescription("Settings").requestFocus()
        rule.waitForIdle()
        press(Key.DirectionCenter)

        rule.onNodeWithContentDescription("Library").requestFocus()
        rule.waitForIdle()
        press(Key.DirectionCenter)
        assertTrue(
            "Returning to Library must preserve and focus active History tab, got ${focusedSummary()}",
            focusedSummary().any { it.contains("History") },
        )
    }

    @Test
    fun hardwareSearchKeyJumpsDirectlyToSearchScreen() {
        rule.waitForIdle()

        press(Key.Search)
        assertTrue(
            "Pressing hardware Search key must navigate into Search input, got ${focusedSummary()}",
            focusedSummary().any { it.contains("Search") },
        )
    }

    @Test
    fun searchOkOpensEditableInputAndKeypadTypesWithDpad() {
        rule.waitForIdle()

        // Open Search via rail
        rule.onNodeWithContentDescription("Search").requestFocus()
        rule.waitForIdle()
        press(Key.DirectionCenter)

        // Pressing OK on search bar must keep BasicTextField focused & editable (never self-dismiss on mount!)
        press(Key.DirectionCenter)
        rule.onNodeWithContentDescription("Search movies and shows").assertIsFocused()
        rule.onNodeWithContentDescription("Search movies and shows").performTextInput("du")
        rule.waitForIdle()

        // Pressing Back exits keyboard edit mode cleanly back to the search bar
        rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        assertTrue(
            "Back from keyboard edit mode must return focus to search bar, got ${focusedSummary()}",
            focusedSummary().any { it.contains("du") },
        )

        // Pressing Down enters the horizontal QWERTY keyboard at letter Q and clicking appends 'q'
        press(Key.DirectionDown)
        rule.onNodeWithContentDescription("Letter Q").assertIsFocused()
        press(Key.DirectionCenter)
        rule.onNodeWithText("duq").assertExists()

        // Pressing Left from column 0 of QWERTY keyboard returns cleanly to Search rail
        press(Key.DirectionLeft)
        rule.onNodeWithContentDescription("Search").assertIsFocused()
    }

    @Test
    fun settingsScrollsPastClearCacheToUpstreamEndpoint() {
        rule.waitForIdle()

        rule.onNodeWithContentDescription("Settings").requestFocus()
        rule.waitForIdle()
        press(Key.DirectionCenter)

        // Traverse down through every row past Clear cache to Advanced ("Show") and expand to Custom server ("Default")
        var sawClearCache = false
        var reachedAdvancedAfterCache = false
        repeat(24) {
            val current = focusedSummary()
            if (current.any { it.contains("Clear cache") }) {
                sawClearCache = true
            } else if (sawClearCache && current.any { it.contains("Show") }) {
                reachedAdvancedAfterCache = true
                return@repeat
            }
            press(Key.DirectionDown)
        }
        assertTrue("Settings D-pad traversal must reach Clear cache", sawClearCache)
        assertTrue(
            "Settings must scroll past Clear cache to Advanced toggle, got ${focusedSummary()}",
            reachedAdvancedAfterCache,
        )

        // Expanding Advanced reveals Custom server ("Default")
        press(Key.DirectionCenter)
        press(Key.DirectionDown)
        val afterExpand = focusedSummary()
        assertTrue(
            "Expanding Advanced must focus Custom server control, got $afterExpand",
            afterExpand.any { it.contains("Default") || it.contains("Reset default") },
        )

        // Left from bottom endpoint row returns cleanly to Settings rail
        press(Key.DirectionLeft)
        rule.onNodeWithContentDescription("Settings").assertIsFocused()
    }

    @Test
    fun repeatedBackNavigationAndScrollingAcrossDestinationsDoesNotCrash() {
        rule.waitForIdle()

        // Repeat: enter Settings -> press Back to rail (focusRestorer pins focused LazyColumn item)
        // -> press Back to Home (disposes Settings LazyColumn while hoisted LazyListState survives).
        // On Compose 1.8.1 with reused LazyListState, this leaks duplicate PinnedItems and crashes
        // with "IllegalStateException: Place was called on a node which was placed already" once
        // the pinned item scrolls off-screen.
        repeat(2) {
            rule.onNodeWithContentDescription("Settings").requestFocus()
            rule.waitForIdle()
            press(Key.DirectionCenter)
            assertTrue(
                "Settings content should be focused, got ${focusedSummary()}",
                focusedSummary().any { it.contains("Verify playback") || it.contains("Verify again") },
            )

            // Back from Settings content -> Settings rail (triggers focusRestorer pin)
            rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            rule.waitForIdle()
            rule.onNodeWithContentDescription("Settings").assertIsFocused()

            // Back from Settings rail -> Home rail (unmounts Settings LazyColumn)
            rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            rule.waitForIdle()
            rule.onNodeWithContentDescription("Home").assertIsFocused()
        }

        // Re-enter Settings and scroll far down so the previously pinned session row scrolls off-screen
        rule.onNodeWithContentDescription("Settings").requestFocus()
        rule.waitForIdle()
        press(Key.DirectionCenter)
        repeat(14) {
            press(Key.DirectionDown)
            assertTrue("Focus must stay alive while scrolling Settings", focusedSummary().isNotEmpty())
        }

        // Back from scrolled Settings -> Settings rail -> Home rail must remain crash-free
        rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Settings").assertIsFocused()

        rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Home").assertIsFocused()
    }

    @Test
    fun reenteringScrolledContentFromRailDoesNotCrashWhenEntryItemIsOffScreen() {
        rule.waitForIdle()

        // Enter Settings and scroll far down so item 0 ("Sign In" / "Refresh Session",
        // which holds entryFocusRequester) is disposed off-screen.
        rule.onNodeWithContentDescription("Settings").requestFocus()
        rule.waitForIdle()
        press(Key.DirectionCenter)
        repeat(16) {
            press(Key.DirectionDown)
        }
        assertTrue(
            "Settings should still have focus near the bottom of the list, got ${focusedSummary()}",
            focusedSummary().isNotEmpty(),
        )

        // Back moves focus into the Settings rail item while entryFocusRequester is uninitialized.
        rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Settings").assertIsFocused()

        // Pressing Right enters contentGroupFocusRequester while item 0 is off-screen.
        // With `.focusRestorer(fallback = activeEntryRequester)`, FocusRestorerNode.onEnter
        // throws `IllegalStateException: FocusRequester is not initialized`.
        press(Key.DirectionRight)
        val afterRight = focusedSummary()
        assertTrue(
            "DPAD_RIGHT from rail into scrolled content must focus a visible item without crashing, got $afterRight",
            afterRight.isNotEmpty() && afterRight.none { it == "Settings|Settings" },
        )
    }

    @Test
    fun homeOmitsMovieDiscoveryAndExploreSupportsFilterResetAndRailReturn() {
        rule.waitForIdle()

        // Home no longer embeds global movie discovery
        rule.onNodeWithText("Discover Movies").assertDoesNotExist()

        // Enter Movies from rail via Center
        rule.onNodeWithContentDescription("Movies").requestFocus()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Movies").assertIsFocused()
        press(Key.DirectionCenter)

        // All genres is selected by default and both Trending and Highly rated shelves appear together
        rule.onNodeWithText("All")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
            .assertIsFocused()
        rule.onNodeWithText("Trending").assertExists()
        rule.onNodeWithText("Highly rated").assertExists()

        // Selecting a genre narrows both rankings and surfaces an easy reset action
        press(Key.DirectionRight)
        rule.onNode(hasText("Action") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)).assertIsFocused()
        press(Key.DirectionCenter)
        rule.onNode(hasText("Action") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)).assertIsSelected()
        rule.onNodeWithText("Trending in Action").assertExists()
        rule.onNodeWithText("Highly rated in Action").assertExists()
        rule.onNodeWithText("All genres").assertDoesNotExist()
        rule.onNodeWithContentDescription("Clear Action filter").assertExists()

        // Selecting All resets both rankings cleanly
        press(Key.DirectionLeft)
        rule.onNodeWithText("All").assertIsFocused()
        press(Key.DirectionCenter)
        rule.onNodeWithText("All").assertIsSelected()
        rule.onNodeWithText("Trending").assertExists()
        rule.onNodeWithText("Highly rated").assertExists()

        // Left from leftmost genre chip returns cleanly to Movies in the TV rail
        press(Key.DirectionLeft)
        rule.onNodeWithContentDescription("Movies").assertIsFocused()

        // Back from Explore rail returns to Home rail
        rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Home").assertIsFocused()
    }
}
