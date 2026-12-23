package com.vysp3r.anthology.features.media

import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.vysp3r.anthology.LegacyMediaKeys
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.ui.AnthologyTheme
import com.vysp3r.anthology.ui.AppLayout
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test

/** Real retained local playback in the complete wide watch dialog and theater layouts. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class WideWatchLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun tabletAndTvWatchDialogsRemainBoundedWhenTheaterModeChanges() = OfflineDecoderTest().fixture(compose.activity) { context, store, owner, device ->
        NativeSecurity.prefs(context).edit().putString(LegacyMediaKeys.VIDEOS_DEVICE_ID, device).commit()
        val key = OfflineDecoderTest().seed(store, owner, device, "WIDEWATCH01", "18", "muxed.mp4", "video")
        val item = MediaDocuments.entry(JSONObject().put("id", "WIDEWATCH01").put("title", "Wide watch fixture").put("type", "video").put("manifestKey", key).put("available", true))!!
        val api = NativeApiClient()
        val layout = mutableStateOf(AppLayout.Tablet)
        compose.runOnUiThread { NativeVideoSession.open(context, owner, item, listOf(item), device, api, MediaDownloads(context, owner, device, "video"), paused = true) }
        compose.setContent { CompositionLocalProvider(LocalContext provides context) {
            AnthologyTheme(layout = layout.value) { MediaScreen("video", owner, api, {}, offlineReadOnly = true, initialWatchExpanded = true) }
        } }
        compose.waitUntil(10000) { compose.onAllNodesWithText("Theater mode").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Theater mode").assertIsDisplayed().performClick()
        compose.onNodeWithText("Exit theater mode").assertExists().performClick()
        compose.runOnIdle { layout.value = AppLayout.Tv }
        compose.onNodeWithText("Theater mode").assertIsDisplayed().performClick()
        compose.onNodeWithText("Exit theater mode").assertExists().performClick()
        compose.onNodeWithText("Now watching").assertExists()
    }
}
