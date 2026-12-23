package com.vysp3r.anthology.features.media

import android.net.Uri
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.ui.AnthologyTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

@androidx.media3.common.util.UnstableApi
class VideoScreenAwakeTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test fun audioOnlyMusicSleepsUnlessExplicitlyEnabledAndReleasesOnPause() {
        val shown = mutableStateOf(true)
        val queue = mutableStateOf(false)
        val stayAwake = mutableStateOf(false)
        val snapshot = org.json.JSONObject().put("state", "paused").put("playWhenReady", false)
        compose.setContent { AnthologyTheme {
            if (shown.value) MusicPlayerSheet(snapshot, queue.value, { queue.value = it }, { shown.value = false }, {},
                stayAwake = stayAwake.value, queueContent = { androidx.compose.material3.Text("Queue fixture") }) {
                androidx.compose.material3.Text("Paused audio-only fixture")
            }
        } }
        fun awake(view: View): Boolean = view.keepScreenOn || (view is ViewGroup && (0 until view.childCount).any { awake(view.getChildAt(it)) })
        fun awaitAwake(expected: Boolean) = compose.waitUntil(5000) {
            var matches = false
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                matches = android.view.inspector.WindowInspector.getGlobalWindowViews().any(::awake) == expected
            }
            matches
        }
        awaitAwake(false)
        compose.runOnIdle { stayAwake.value = true }
        awaitAwake(true)
        compose.onNodeWithContentDescription("Up next · 0").performClick()
        compose.onNodeWithText("Queue fixture").assertIsDisplayed()
        awaitAwake(true)
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        awaitAwake(false)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        awaitAwake(true)
        compose.runOnIdle { stayAwake.value = false }
        awaitAwake(false)
        compose.runOnIdle { stayAwake.value = true }
        awaitAwake(true)
        compose.runOnIdle { shown.value = false }
        awaitAwake(false)
    }

    @Test fun onlyVisibleForegroundPlaybackKeepsScreenAwake() {
        val context = compose.activity
        fun <T> onMain(stage: String, block: () -> T): T {
            if (!stage.startsWith("read ") && !stage.startsWith("await "))
                android.util.Log.i("VideoScreenAwakeTest", stage)
            val action = java.util.concurrent.FutureTask(java.util.concurrent.Callable(block))
            android.os.Handler(android.os.Looper.getMainLooper()).post(action)
            return try { action.get(5, java.util.concurrent.TimeUnit.SECONDS) }
            catch (timeout: java.util.concurrent.TimeoutException) {
                action.cancel(false)
                throw AssertionError("Main thread did not complete: $stage", timeout)
            }
        }
        val fixture = File(context.cacheDir, "screen-awake-fixture.mp4")
        InstrumentationRegistry.getInstrumentation().context.assets.open("media/muxed.mp4").use { input ->
            fixture.outputStream().use(input::copyTo)
        }
        lateinit var player: ExoPlayer
        val shown = mutableStateOf(true)
        val scroll = ScrollState(0)
        onMain("prepare local player") {
            player = ExoPlayer.Builder(context).build().apply {
                repeatMode = Player.REPEAT_MODE_ONE
                setMediaItem(MediaItem.fromUri(Uri.fromFile(fixture)))
                prepare()
            }
        }
        try {
            android.util.Log.i("VideoScreenAwakeTest", "attach paused video surface")
            compose.setContent { AnthologyTheme {
                if (shown.value) Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
                    VideoSurface(player, Modifier.fillMaxWidth().height(160.dp))
                    Spacer(Modifier.height(1500.dp))
                }
            } }
            onMain("start local video after surface attachment") { player.play() }
            fun surface(view: View): PlayerView? = if (view is PlayerView) view else if (view is ViewGroup)
                (0 until view.childCount).firstNotNullOfOrNull { surface(view.getChildAt(it)) } else null
            fun awake() = surface(context.window.decorView)?.keepScreenOn == true
            fun awaitAwake(expected: Boolean) {
                android.util.Log.i("VideoScreenAwakeTest", "await keepScreenOn=$expected")
                compose.waitUntil(10000) { onMain("read keepScreenOn=$expected") { awake() == expected } }
            }
            awaitAwake(true)
            onMain("pause") { player.pause() }
            awaitAwake(false)
            onMain("play") { player.play() }
            awaitAwake(true)
            // This tests viewport ownership, independently of gesture/fling idleness while
            // SurfaceView continuously renders a repeating video in the Android hierarchy.
            onMain("scroll video out of viewport") { scroll.dispatchRawDelta(scroll.maxValue.toFloat()) }
            awaitAwake(false)
            onMain("scroll video into viewport") { scroll.dispatchRawDelta(-scroll.value.toFloat()) }
            awaitAwake(true)
            android.util.Log.i("VideoScreenAwakeTest", "background activity")
            compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            awaitAwake(false)
            android.util.Log.i("VideoScreenAwakeTest", "foreground activity")
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            awaitAwake(true)
            lateinit var detached: PlayerView
            onMain("remove video surface") { detached = requireNotNull(surface(context.window.decorView)); shown.value = false }
            compose.waitUntil(10000) { onMain("await detached surface") { detached.player == null } }
            onMain("verify detached surface") { assertFalse(detached.keepScreenOn); assertNull(detached.player); assertTrue(player.playWhenReady) }
        } finally {
            onMain("release player") { player.release() }
            fixture.delete()
        }
    }
}
