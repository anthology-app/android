package com.vysp3r.anthology.features.media

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.ui.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class MediaUsabilityTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private fun video(position: Double = 754.0, completed: Boolean = false) = MediaEntry("UXVIDEO0001",
        "A long video title that remains readable with larger system text", "Anthology Sessions", "video", true,
        JSONObject().put("positionSeconds", position).put("durationSeconds", 1800).put("watched", true).put("completed", completed))

    @Test fun watchedHistoryDistinguishesResumeCompletionAndUnknownProgress() {
        assertEquals("Resume at 12:34", videoWatchStatus(video()))
        assertEquals("Finished watching", videoWatchStatus(video(0.0, true)))
        assertEquals(0L, MediaDocuments.resumeSeconds(video(754.0, true)))
        assertEquals("Finished watching", videoWatchStatus(video(1799.0)))
        val shortClip = video(1.0).also { it.source.put("durationSeconds", 6) }
        assertEquals("Previously watched", videoWatchStatus(shortClip))
        assertEquals(0L, MediaDocuments.resumeSeconds(shortClip))
        val partlyWatched = video(11.0).also { it.source.put("durationSeconds", 20) }
        assertEquals("Previously watched", videoWatchStatus(partlyWatched))
        assertEquals(0L, MediaDocuments.resumeSeconds(partlyWatched))
        partlyWatched.source.put("positionSeconds", 19.0)
        assertEquals("Finished watching", videoWatchStatus(partlyWatched))
        shortClip.source.put("completed", true)
        assertEquals("Finished watching", videoWatchStatus(shortClip))
        assertEquals("Previously watched", videoWatchStatus(video().copy(source = JSONObject().put("watched", true))))
        val completed = MediaDocuments.watched(video(), JSONObject().put("completed", true).put("positionSeconds", 0))
        assertEquals("Finished watching", videoWatchStatus(completed))
        assertEquals(0L, MediaDocuments.resumeSeconds(completed))
    }

    @Test fun actionCategoriesSeparateRetentionFromProfileLibrary() {
        assertEquals("Playback", mediaActionGroup("play-next"))
        assertEquals("Playback", mediaActionGroup("remove-queue"))
        assertEquals("Library", mediaActionGroup("save"))
        assertEquals("Library", mediaActionGroup("follow-UCartist"))
        assertEquals("On this device", mediaActionGroup("download"))
        assertEquals("On this device", mediaActionGroup("keep"))
        assertEquals("Explore", mediaActionGroup("artist-UCartist"))
    }

    @Test fun emptyLibraryOffersRelevantActions() {
        var filter by mutableStateOf("cached")
        var storage = 0; var search = 0; var create = 0
        compose.setContent { AnthologyTheme { Column(Modifier.verticalScroll(rememberScrollState())) {
            MusicLibraryEmptyState(filter, false, false, {}, onStorage = { storage++ }, onSearch = { search++ }, onCreatePlaylist = { create++ })
        } } }
        compose.onNodeWithText("Open storage settings").performScrollTo().performClick()
        compose.runOnIdle { filter = "downloaded" }
        compose.onNodeWithText("Find music to download").performScrollTo().performClick()
        compose.runOnIdle { filter = "playlists" }
        compose.onNodeWithText("Create playlist").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, storage); assertEquals(1, search); assertEquals(1, create) }
    }

    @Test fun songHintCanBeDismissedWithoutActivatingMedia() {
        var dismissed by mutableStateOf(false)
        compose.setContent { AnthologyTheme { if (!dismissed) MusicActionsHint { dismissed = true } } }
        compose.onNodeWithContentDescription("Dismiss song actions hint").assertHasClickAction().performClick()
        compose.onNodeWithContentDescription("Dismiss song actions hint").assertDoesNotExist()
    }

    private fun remoteVideoActions(layout: AppLayout) {
        var plays = 0; var menus = 0
        val item = video()
        compose.setContent { AnthologyTheme(layout = layout) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                VideoBrowseItem(item, true, rememberFocusMemory("remote-video"), { plays++ }, { menus++ }) { Box(it) }
            }
        } }
        val target = compose.onNode(hasText(item.title) and hasClickAction())
        target.performScrollTo().performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        target.performKeyInput { pressKey(androidx.compose.ui.input.key.Key.DirectionCenter) }
        target.performKeyInput {
            keyDown(androidx.compose.ui.input.key.Key.DirectionCenter)
            advanceEventTime(800)
            keyUp(androidx.compose.ui.input.key.Key.DirectionCenter)
        }
        compose.runOnIdle { assertEquals(1, plays); assertEquals(1, menus) }
    }
    @Test fun compactVideoShortSelectPlaysAndHeldSelectOpensActions() = remoteVideoActions(AppLayout.Compact)
    @Test fun tvVideoShortSelectPlaysAndHeldSelectOpensActions() = remoteVideoActions(AppLayout.Tv)

    @Test fun resolvedLayoutHasOneVideoPlayTargetAndAccessibleActions() {
        var plays = 0; var menus = 0
        val item = video()
        compose.setContent { AnthologyTheme(layout = currentAppLayout()) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                VideoBrowseItem(item, true, rememberFocusMemory("video-usability"), { plays++ }, { menus++ }) { modifier ->
                    Box(modifier) { Text("Artwork fixture") }
                }
            }
        } }
        val target = compose.onNode(hasText(item.title) and hasClickAction())
        compose.onAllNodes(hasText(item.title) and hasClickAction()).assertCountEquals(1)
        target.performScrollTo().performClick()
        target.performSemanticsAction(SemanticsActions.OnLongClick) { it() }
        compose.onNodeWithText("Resume at 12:34", useUnmergedTree = true).assertExists()
        compose.runOnIdle { assertEquals(1, plays); assertEquals(1, menus) }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val name = InstrumentationRegistry.getArguments().getString("capture_name") ?: "adaptive"
        java.io.File(compose.activity.cacheDir, "media-usability-$name.png").outputStream().use {
            requireNotNull(instrumentation.uiAutomation.takeScreenshot()).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
