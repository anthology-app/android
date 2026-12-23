package com.vysp3r.anthology.features.media

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.ManagedMediaStore
import com.vysp3r.anthology.MusicPlaybackService
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.ui.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Real local AAC/H264 playback through the two-tab shell, with no network. */
@androidx.media3.common.util.UnstableApi
class MediaTabPlaybackTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun musicContinuesAcrossTabsAndPausesOnlyWhenVideoStarts() {
        val context = compose.activity
        val profile = "tabs-${java.util.UUID.randomUUID()}"
        val videoOwner = "video-$profile"
        val device = "media-tabs-fixture-device"
        val api = NativeApiClient(connectionFactory = { throw java.io.IOException("Offline fixture") })
        NativeSecurity.saveGrant(context, JSONObject().put("profileId", profile).put("musicOwner", profile).put("videoOwner", videoOwner))
        NativeSecurity.prefs(context).edit().putString("youtube-music-device-id", device).putString("youtube-device-id", device).commit()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.uiAutomation.executeShellCommand("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS").close()
        ManagedMediaStore(context).use { store ->
            val fixture = OfflineDecoderTest()
            fixture.seed(store, profile, device, "AUDTAB00001", "140", "startup-aac.m4a", "audio")
            fixture.seed(store, videoOwner, device, "VIDTAB00001", "18", "muxed.mp4", "video")
            var page by mutableStateOf("music")
            val memories = mutableMapOf<String, ScreenMemory>()
            try {
                compose.setContent {
                    AnthologyTheme(layout = AppLayout.Phone) {
                        MediaNavigationScaffold(page, page, { page = it }, profile, api, { page = "music" }) {
                            CompositionLocalProvider(LocalScreenMemory provides memories.getOrPut(page) { ScreenMemory() }) {
                                MediaScreen(page, profile, api, {}, offlineReadOnly = true, rootTab = true,
                                    onStorage = {}, onSettings = {})
                            }
                        }
                    }
                }
                compose.runOnIdle { context.startService(Intent(context, MusicPlaybackService::class.java)) }
                compose.waitUntil(10000) { MusicPlaybackService.instance != null }
                val service = requireNotNull(MusicPlaybackService.instance)
                compose.runOnIdle {
                    service.load(JSONObject().put("deviceId", device).put("index", 0).put("background", true).put("localOnly", true)
                        .put("items", JSONArray().put(JSONObject().put("id", "AUDTAB00001").put("kind", "audio")
                            .put("title", "Continuous music fixture").put("durationSeconds", 120))))
                    service.command(JSONObject().put("action", "volume").put("value", 0))
                }
                compose.waitUntil(15000) { compose.runOnIdle { service.snapshot().optString("state") == "playing" } }
                compose.onAllNodesWithText("Play all").assertCountEquals(1)
                compose.onNodeWithText("Play all").assertIsNotEnabled()
                capture("music-tab")
                compose.onNodeWithText("Videos").performClick()
                compose.onNodeWithText("Continuous music fixture").assertIsDisplayed()
                compose.runOnIdle {
                    assertSame(service, MusicPlaybackService.instance)
                    assertTrue(service.snapshot().getBoolean("playWhenReady"))
                    assertEquals("AUDTAB00001", service.snapshot().getJSONObject("item").getString("id"))
                }
                capture("videos-with-music")
                compose.waitUntil(10000) { compose.onAllNodes(hasText("Synthetic decoder fixture") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Synthetic decoder fixture").assertIsDisplayed().assertIsEnabled().performClick()
                compose.waitUntil(15000) { compose.runOnIdle { NativeVideoSession.player?.isPlaying == true } }
                compose.runOnIdle {
                    assertFalse(service.snapshot().getBoolean("playWhenReady"))
                    assertEquals("AUDTAB00001", service.snapshot().getJSONObject("item").getString("id"))
                }
                capture("video-playing")
            } finally {
                compose.runOnIdle { NativeVideoSession.stop(); MusicPlaybackService.instance?.stopPlayback() }
                for (owner in listOf(profile, videoOwner)) store.operation("cleanup", JSONObject().put("profileId", owner)
                    .put("deviceId", device).put("confirmation", "REMOVE ALL DEVICE MEDIA"))
            }
        }
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val directory = java.io.File(instrumentation.targetContext.cacheDir, "media-captures").apply { mkdirs() }
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        java.io.File(directory, "$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
}
