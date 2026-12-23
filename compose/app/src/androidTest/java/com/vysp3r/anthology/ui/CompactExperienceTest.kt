package com.vysp3r.anthology.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class CompactExperienceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun narrowActionsUseMoreAndReturnFocusWithoutScreenMemory() {
        var invoked = 0
        compose.setContent { AnthologyTheme(layout = AppLayout.Compact) {
            Box(Modifier.width(240.dp)) {
                AppActionBar(listOf(MenuAction("new", "New") { invoked++ },
                    MenuAction("download", "Download attachment") {}, MenuAction("archive", "Archive conversation") {}))
            }
        } }
        compose.onNodeWithText("Download attachment").assertDoesNotExist()
        compose.onNodeWithText("More").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus) { it() }
        compose.onNodeWithText("More").performKeyInput { pressKey(Key.DirectionCenter) }
        compose.onNodeWithText("Download attachment").assertIsFocused().assertIsDisplayed()
        compose.onNodeWithText("Download attachment").performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("Archive conversation").assertIsFocused()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.waitUntil(5000) { compose.onAllNodes(hasText("More") and isFocused()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("More").performKeyInput { pressKey(Key.DirectionLeft) }
        compose.onNodeWithText("New").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.runOnIdle { assertEquals(1, invoked) }
        val bounds = compose.onNodeWithText("New").getUnclippedBoundsInRoot()
        assertTrue(bounds.bottom - bounds.top >= 48.dp)
    }

    @Test fun filtersRemainReachableWithoutSqueezedLabels() {
        var choice by mutableStateOf("all")
        compose.setContent { AnthologyTheme(layout = AppLayout.Compact) {
            Column(Modifier.width(224.dp)) {
                val memory = rememberFocusMemory("unrelated-list")
                FocusAction("First row", {}, memory = memory, focusId = "first")
                RestoreDirectionalFocus(memory, "first", "fixture")
                AppFilterBar(listOf("all" to "All messages", "unread" to "Unread messages", "starred" to "Starred messages"), choice) { choice = it }
            }
        } }
        compose.onNodeWithText("Filter: All messages").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus) { it() }
        compose.onNodeWithText("Filter: All messages").performKeyInput { pressKey(Key.DirectionCenter) }
        compose.onNodeWithText("All messages").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("Unread messages").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.waitUntil(5000) { compose.onAllNodes(hasText("Filter: Unread messages") and isFocused()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Filter: Unread messages").assertIsDisplayed()
        compose.runOnIdle { assertEquals("unread", choice) }
    }

    @Test fun compactStatusBarHidesAndReturnsWhenLayoutChanges() {
        val layout = mutableStateOf(AppLayout.Compact)
        compose.setContent { AnthologyTheme(layout = layout.value) { AppScreen("Settings") { Text("Content") } } }
        fun visible() = ViewCompat.getRootWindowInsets(compose.activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.statusBars())
        compose.waitUntil(5000) { visible() == false }
        compose.runOnIdle { layout.value = AppLayout.Phone }
        compose.waitUntil(5000) { visible() == true }
    }

    @Test fun shortMusicPlayerFitsAndDpadReachesTransport() {
        var queue by mutableStateOf(false)
        var seek by mutableStateOf(0.5f)
        val commands = mutableListOf<String>()
        val snapshot = org.json.JSONObject().put("items", org.json.JSONArray().put(org.json.JSONObject().put("id", "fixture")))
        compose.setContent { AnthologyTheme(layout = AppLayout.Compact) {
            com.vysp3r.anthology.features.media.MusicPlayerSheet(snapshot, queue, { queue = it }, {}, { commands.add(it) },
                onActions = {}, queueContent = { FocusAction("Queued song", {}) }) {
                FocusAction("A readable song title", {}, supportingText = "Artist", showSupportingInCompact = true,
                    labelMaxLines = 1, supportingMaxLines = 1, contentPadding = PaddingValues(0.dp))
                Slider(seek, { seek = it })
                Text("1:20 / 3:40", style = MaterialTheme.typography.labelMedium)
                com.vysp3r.anthology.features.media.MusicTransport(false) { commands.add(it) }
            }
        } }
        compose.onNodeWithText("Up next · 1").assertIsDisplayed()
        compose.onNodeWithText("A readable song title").assertIsDisplayed()
        compose.onNodeWithContentDescription("Previous track").assertIsDisplayed()
        compose.onNodeWithContentDescription("Next track").assertIsDisplayed()
        compose.onNodeWithContentDescription("Previous track").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus) { it() }
        compose.onNodeWithContentDescription("Previous track").performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithContentDescription("Play").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.runOnIdle { assertEquals(listOf("play"), commands) }
        compose.onNodeWithText("Up next · 1").performClick()
        compose.onNodeWithText("Queued song").assertIsDisplayed()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.onNodeWithText("Up next · 1").assertIsFocused()
    }

    @Test fun largeTextActionsStayFullSizeAndReachable() {
        compose.setContent { AnthologyTheme(layout = AppLayout.Compact, preferences = AppearancePreferences(textScale = "extra-large")) {
            Box(Modifier.width(240.dp)) {
                AppActionBar(listOf(MenuAction("save", "Save on this device") {}, MenuAction("cancel", "Cancel") {}))
            }
        } }
        compose.onNodeWithText("Save on this device").assertDoesNotExist()
        compose.onNodeWithText("More").assertIsDisplayed().performClick()
        compose.onNodeWithText("Save on this device").assertIsDisplayed()
        compose.onAllNodesWithText("Cancel").onFirst().assertIsDisplayed()
    }
}
