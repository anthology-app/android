package com.vysp3r.anthology.features.media

import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.ui.AnthologyTheme
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

@androidx.media3.common.util.UnstableApi
class VideoPictureInPictureTest {
    @get:Rule val compose = createAndroidComposeRule<VideoPipTestActivity>()

    @Test fun homeShowsOnlyRetainedVideoAndExpansionRestoresWatchWithoutRestart() {
        val activity = compose.activity
        assumeTrue(activity.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val fixture = File(activity.cacheDir, "pip-fixture.mp4")
        instrumentation.context.assets.open("media/muxed.mp4").use { input -> fixture.outputStream().use(input::copyTo) }
        lateinit var player: ExoPlayer
        var expanded = false
        var left = false
        activity.addOnUserLeaveHintListener { left = true }
        val authorized = mutableStateOf(true)
        compose.runOnUiThread {
            player = ExoPlayer.Builder(activity).build().apply {
                repeatMode = Player.REPEAT_MODE_ONE
                setMediaItem(MediaItem.fromUri(Uri.fromFile(fixture)))
                prepare(); play()
            }
        }
        try {
            compose.setContent { AnthologyTheme {
                VideoPictureInPicture(activity, player, authorized.value, true, { expanded = true }) {
                    Text("Watch screen fixture")
                    VideoSurface(player, Modifier.fillMaxSize())
                }
            } }
            fun waitFor(condition: () -> Boolean) {
                val until = android.os.SystemClock.elapsedRealtime() + 10000
                while (android.os.SystemClock.elapsedRealtime() < until) {
                    compose.mainClock.advanceTimeByFrame()
                    var ready = false
                    instrumentation.runOnMainSync { ready = condition() }
                    if (ready) return
                    Thread.sleep(100)
                }
                var diagnostic = ""
                instrumentation.runOnMainSync {
                    diagnostic = "left=$left pip=${activity.isInPictureInPictureMode} state=${activity.lifecycle.currentState} playing=${player.isPlaying} keyguard=${activity.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked} expanded=$expanded"
                }
                fail("PiP condition did not settle: $diagnostic")
            }
            fun surface(view: View): PlayerView? = if (view is PlayerView) view else if (view is ViewGroup)
                (0 until view.childCount).firstNotNullOfOrNull { surface(view.getChildAt(it)) } else null
            waitFor { player.isPlaying }
            var launches: MediaItem? = null
            instrumentation.runOnMainSync { launches = player.currentMediaItem }
            android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("input keyevent KEYCODE_HOME")).use { it.readBytes() }
            waitFor { activity.isInPictureInPictureMode && surface(activity.window.decorView)?.useController == false }
            instrumentation.runOnMainSync {
                assertSame(player, surface(activity.window.decorView)?.player)
                assertTrue(player.isPlaying)
                assertTrue(requireNotNull(surface(activity.window.decorView)).keepScreenOn)
            }
            // System PiP animation runs outside Compose's test clock.
            Thread.sleep(1000)
            val captures = File(activity.cacheDir, "media-captures").apply { mkdirs() }
            File(captures, "system-picture-in-picture.png").outputStream().use {
                requireNotNull(instrumentation.uiAutomation.takeScreenshot()).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            // Bring the same task back, like expanding the system PiP window.
            activity.startActivity(Intent(activity, VideoPipTestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            waitFor { !activity.isInPictureInPictureMode && expanded && surface(activity.window.decorView)?.useController == true }
            instrumentation.runOnMainSync {
                assertSame(launches, player.currentMediaItem)
                assertTrue(player.isPlaying)
                player.pause()
            }
            Thread.sleep(300)
            android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("input keyevent KEYCODE_HOME")).use { it.readBytes() }
            Thread.sleep(800)
            instrumentation.runOnMainSync { assertFalse(activity.isInPictureInPictureMode) }
        } finally {
            instrumentation.runOnMainSync { player.release() }
            fixture.delete()
        }
    }
}
