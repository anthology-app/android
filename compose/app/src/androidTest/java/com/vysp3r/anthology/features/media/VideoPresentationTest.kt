package com.vysp3r.anthology.features.media

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.util.UnstableApi
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.ui.AppLayout
import com.vysp3r.anthology.ui.AppScreen
import com.vysp3r.anthology.ui.AnthologyTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

@UnstableApi
class VideoPresentationTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test fun remountingFailedPlaybackDoesNotRetryWithoutTheExplicitAction() {
        OfflineDecoderTest().fixture(compose.activity) { context, _, profile, device ->
            val requests = AtomicInteger()
            val api = NativeApiClient(connectionFactory = {
                requests.incrementAndGet()
                throw IOException("Synthetic unavailable connection")
            })
            val entry = requireNotNull(MediaDocuments.entry(JSONObject().put("id", "PRESENT0001").put("title", "Presentation fixture")))
            var shown by mutableStateOf(true)
            compose.runOnUiThread {
                NativeVideoSession.openSingle(context, profile, entry, device, api, MediaDownloads(context, profile, device, "video"))
            }
            compose.setContent { AnthologyTheme(layout = AppLayout.Phone) {
                AppScreen("Watch fixture") {
                    if (shown) NativeVideoPlayer(profile, onError = {})
                }
            } }
            compose.waitUntil(5000) { compose.onAllNodesWithText("Retry playback").fetchSemanticsNodes().isNotEmpty() }
            repeat(3) {
                compose.runOnIdle { shown = false }
                compose.waitForIdle()
                compose.runOnIdle { shown = true }
                compose.waitForIdle()
            }
            assertEquals("Presentation must not repeat a failed preparation", 1, requests.get())
            compose.onNodeWithText("Retry playback").performClick()
            compose.waitUntil(5000) { requests.get() == 2 }
        }
    }
}
