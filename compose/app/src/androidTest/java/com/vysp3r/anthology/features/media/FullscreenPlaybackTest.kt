package com.vysp3r.anthology.features.media

import android.content.pm.ActivityInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import com.vysp3r.anthology.ui.FullscreenOrientation
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.MainActivity
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.ui.AppLayout
import com.vysp3r.anthology.ui.AnthologyTheme
import com.vysp3r.anthology.ui.AppScreen
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@UnstableApi
class FullscreenPlaybackTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private fun displayedControl(label: String): SemanticsNodeInteraction {
        val nodes = compose.onAllNodesWithContentDescription(label)
        val visible = nodes.fetchSemanticsNodes().indices.filter { nodes[it].isDisplayed() }
        assertEquals("Expected one visible $label control", 1, visible.size)
        return nodes[visible.single()]
    }
    @Test fun decodedVideoFullscreenBackRestoresOrientationWithoutReplacingEngine() = fullscreen(false)
    @Test fun leavingFullscreenKeepsTheAdvancedQueueItemAndPausedPosition() = fullscreen(true)
    @Test fun playerControlsRemainReachableOnNarrowScreen() {
        org.junit.Assume.assumeFalse("The compact phone viewport is covered on the phone emulator",
            compose.activity.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK))
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val size = android.os.ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("wm size"))
            .bufferedReader().use { it.readText() }
        val previousOverride = Regex("Override size: (\\d+x\\d+)").find(size)?.groupValues?.get(1)
        automation.executeShellCommand("wm size 240x320").close()
        try { fullscreen(false) } finally { automation.executeShellCommand("wm size ${previousOverride ?: "reset"}").close() }
    }

    private fun fullscreen(advance: Boolean) {
        val fixtures = OfflineDecoderTest()
        fixtures.fixture(compose.activity) { context, store, profile, device ->
            val id = "SCREENVIDEO"
            val key = fixtures.seed(store, profile, device, id, "18", "muxed.mp4", "video")
            val entry = requireNotNull(MediaDocuments.entry(JSONObject().put("id", id).put("type", "video")
                .put("title", "Fullscreen fixture").put("manifestKey", key)))
            val nextId = "SCREENNEXT1"
            val nextKey = fixtures.seed(store, profile, device, nextId, "18", "muxed.mp4", "video")
            val next = requireNotNull(MediaDocuments.entry(JSONObject().put("id", nextId).put("type", "video")
                .put("title", "Next fullscreen fixture").put("manifestKey", nextKey)))
            var previous = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            compose.runOnUiThread {
                previous = compose.activity.requestedOrientation
                val api = NativeApiClient(connectionFactory = { throw AssertionError("Local fullscreen test cannot access network") })
                NativeVideoSession.open(context, profile, entry, listOf(entry), device, api, MediaDownloads(context, profile, device, "video"))
                compose.activity.setContent {
                    CompositionLocalProvider(LocalContext provides context) {
                        AnthologyTheme(layout = AppLayout.Phone) {
                            var fullscreen by remember { mutableStateOf(false) }
                            FullscreenOrientation(fullscreen)
                            androidx.compose.ui.window.Dialog(onDismissRequest = { fullscreen = false },
                                properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
                                // Dialog supplies its own Context; keep the isolated owner/storage inside it too.
                                CompositionLocalProvider(LocalContext provides context) {
                                if (fullscreen && NativeVideoSession.player != null) FullscreenVideo(NativeVideoSession.player!!, onExit = { fullscreen = false },
                                    videoOptions = { visible -> VideoPlayerOptions(profile, true, { fullscreen = false }, visible = visible) })
                                else AppScreen("Video fixture") {
                                    NativeVideoPlayer(profile,
                                        onFullscreen = { fullscreen = true }, onError = { fail(it) })
                                }
                                }
                            }
                        }
                    }
                }
            }
            compose.waitUntil(15000) {
                var ready = false
                InstrumentationRegistry.getInstrumentation().runOnMainSync { ready = NativeVideoSession.player?.playbackState == Player.STATE_READY }
                ready
            }
            val engine = NativeVideoSession.player
            displayedControl("Playback settings").assertIsDisplayed()
            displayedControl("Playback settings").performClick()
            compose.onAllNodesWithText("Playback speed").assertCountEquals(1)
            compose.onNodeWithText("Playback speed").performClick()
            compose.onAllNodesWithText("1.0×").assertCountEquals(1)
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            displayedControl("Fullscreen").performClick()
            compose.runOnIdle {
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, compose.activity.requestedOrientation)
                assertSame(engine, NativeVideoSession.player)
            }
            displayedControl("Playback settings").assertIsDisplayed()
            if (advance) {
                compose.runOnUiThread {
                    NativeVideoSession.enqueue(next)
                    NativeVideoSession.next()
                    NativeVideoSession.player!!.pause()
                }
                compose.waitUntil(15000) {
                    var ready = false
                    InstrumentationRegistry.getInstrumentation().runOnMainSync {
                        ready = NativeVideoSession.itemFor(profile)?.id == nextId &&
                            NativeVideoSession.player?.playbackState == Player.STATE_READY
                    }
                    ready
                }
                compose.runOnUiThread { NativeVideoSession.player!!.seekTo(1500) }
            }
            if (advance) displayedControl("Exit fullscreen").performClick()
            else InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            // Android dispatches dialog Back and the resulting orientation change
            // asynchronously; Compose idleness alone does not drain that window work.
            compose.waitUntil(5000) {
                var restored = false
                InstrumentationRegistry.getInstrumentation().runOnMainSync {
                    restored = compose.activity.requestedOrientation == previous
                }
                restored
            }
            compose.runOnIdle {
                assertEquals(previous, compose.activity.requestedOrientation)
                assertSame(engine, NativeVideoSession.player)
                assertNull(NativeVideoSession.player?.playerError)
                if (advance) {
                    assertEquals(nextId, NativeVideoSession.itemFor(profile)?.id)
                    assertEquals(2, NativeVideoSession.queueFor(profile).size)
                    assertFalse(NativeVideoSession.player!!.playWhenReady)
                    assertTrue(NativeVideoSession.player!!.currentPosition >= 1400)
                }
            }
        }
    }
}
