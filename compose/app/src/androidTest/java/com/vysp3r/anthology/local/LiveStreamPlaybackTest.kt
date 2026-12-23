package com.vysp3r.anthology.local

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.Player
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.LocalMediaProvider
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.features.media.*
import com.vysp3r.anthology.ui.AnthologyTheme
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Opt-in public ongoing stream extraction/decoding. Separate from every synthetic live fixture. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class LiveStreamPlaybackTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun ongoingLiveStreamUsesDynamicPlaybackAndRejectsDownloads() {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("liveProvider") == "true")
        val id = arguments.getString("liveMediaId") ?: "M3HKLzjvKPc"
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        awaitPublicProviderNetwork(compose.activity)
        OfflineDecoderTest().fixture(compose.activity) { context, _, owner, device ->
            val provider = LocalMediaProvider(context)
            val response = provider.request("video", JSONObject().put("action", "formats").put("mediaId", id).put("purpose", "playback"))
            assertTrue("The selected public item is no longer ongoing. Choose another liveMediaId.", response.getBoolean("isLive"))
            val formats = MediaDocuments.objects(response.getJSONArray("formats"))
            assertTrue("No dynamic public live source was returned", formats.any { it.optString("protocol") in setOf("hls", "dash") })
            assertTrue(formats.all { it.getBoolean("isLive") && it.getLong("contentLength") < 0 })
            try {
                provider.request("video", JSONObject().put("action", "formats").put("mediaId", id).put("purpose", "download"))
                fail("Ongoing live fragments must never be downloaded as a complete recording")
            } catch (_: java.io.IOException) { }
            var rendered = false
            compose.setContent { AnthologyTheme { NativeVideoSession.player?.let { VideoSurface(it, Modifier.fillMaxSize()) } } }
            val item = MediaDocuments.entry(response.getJSONObject("item"))!!
            instrumentation.runOnMainSync {
                NativeVideoSession.open(context, owner, item, listOf(item), device, NativeApiClient(context), MediaDownloads(context, owner, device, "video"))
                NativeVideoSession.player!!.apply {
                    volume = 0f
                    addListener(object : Player.Listener { override fun onRenderedFirstFrame() { rendered = true } })
                }
            }
            compose.waitForIdle() // Drive the composition that attaches the newly created session surface.
            fun await(label: String, predicate: () -> Boolean) {
                val deadline = android.os.SystemClock.elapsedRealtime() + 60000
                while (android.os.SystemClock.elapsedRealtime() < deadline) {
                    var ready = false; instrumentation.runOnMainSync { ready = predicate() }
                    if (ready) return
                    Thread.sleep(100)
                }
                fail("Timed out waiting for $label: ${NativeVideoSession.error}")
            }
            try {
                await("a decoded ongoing public live video frame") { rendered && NativeVideoSession.player?.isPlaying == true }
                instrumentation.runOnMainSync {
                    assertTrue(NativeVideoSession.live)
                    assertTrue(NativeVideoSession.player!!.isCurrentMediaItemLive)
                    NativeVideoSession.liveQuality(360)
                    assertEquals(360, NativeVideoSession.player!!.trackSelectionParameters.maxVideoHeight)
                    NativeVideoSession.player!!.seekToDefaultPosition()
                }
                await("live playback after quality/live-edge changes") { NativeVideoSession.player?.isPlaying == true }
                instrumentation.runOnMainSync { NativeVideoSession.retry() }
                await("live playback after explicit source re-resolution") { NativeVideoSession.live && !NativeVideoSession.preparing && NativeVideoSession.player?.isPlaying == true }
                assertFalse(NativeApiClient(context).hasSessionCookie())
            } finally { instrumentation.runOnMainSync { NativeVideoSession.stop() } }
        }
    }
}
