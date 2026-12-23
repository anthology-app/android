package com.vysp3r.anthology.local

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.MainActivity
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.security.OfflineContent
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Actual launcher activity, synthetic library only; run in a disposable emulator. */
class LocalClientStartupTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun freshOfflineLaunchOpensTabsAndSettingsAndPersistsPlaylistEdits() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        fun shell(command: String): String = instrumentation.uiAutomation.executeShellCommand(command).use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText().trim()
        }
        val wasAirplaneMode = shell("settings get global airplane_mode_on") == "1"
        var scenario: ActivityScenario<MainActivity>? = null
        var playlistId: String? = null
        try {
            shell("cmd connectivity airplane-mode enable")
            compose.waitUntil(10000) { !OfflineContent.connected(context) }
            instrumentation.runOnMainSync { NativeSecurity.clear(context) }
            val activity = ActivityScenario.launch(MainActivity::class.java)
            scenario = activity
            val musicTab = hasText("Music") and hasClickAction()
            val videosTab = hasText("Videos") and hasClickAction()
            compose.waitUntil(30000) { compose.onAllNodes(musicTab).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(musicTab).assertIsDisplayed()
            compose.waitUntil(10000) { compose.onAllNodesWithText("No liked songs yet").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("Downloads").performClick()
            compose.onNodeWithText("Downloads").assertIsDisplayed()
            compose.onNodeWithText("Storage").performClick()
            compose.onNodeWithText("Offline").assertIsDisplayed()
            compose.onNodeWithContentDescription("Back").performClick()
            compose.onNodeWithText("Downloads").assertIsDisplayed()
            compose.onNodeWithContentDescription("Back").performClick()
            compose.onNode(videosTab).assertIsDisplayed().performClick()
            compose.onNode(musicTab).performClick()
            compose.onNodeWithContentDescription("Settings").performClick()
            compose.onNodeWithText("Settings").assertIsDisplayed()
            for (removed in listOf("Sign in", "Log out", "Passphrase", "Two-factor authentication", "Account")) {
                compose.onAllNodesWithText(removed).assertCountEquals(0)
            }
            compose.onNode(hasText("Search") and hasClickAction()).performScrollTo().performClick()
            compose.waitUntil(10000) { compose.onAllNodesWithText("Pause search history").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Pause search history").assertIsDisplayed()
            compose.onNodeWithContentDescription("Back").performClick()
            compose.onNodeWithText("Settings").assertIsDisplayed()
            val owner = requireNotNull(NativeSecurity.localOwner(context)).getString("profileId")
            playlistId = runBlocking {
                NativeApiClient(context).post("music", JSONObject().put("action", "create-playlist")
                    .put("name", "Offline startup fixture")).getJSONObject("playlist").getString("id")
            }
            assertFalse(OfflineContent.connected(context))
            activity.recreate()
            compose.waitUntil(30000) { compose.onAllNodes(musicTab).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(owner, NativeSecurity.localOwner(context)?.getString("profileId"))
            val saved = runBlocking { NativeApiClient(context).get("music").getJSONObject("library").getJSONArray("playlists") }
            assertTrue((0 until saved.length()).any { saved.getJSONObject(it).getString("id") == playlistId })
        } finally {
            try {
                if (playlistId != null) runBlocking {
                    NativeApiClient(context).post("music", JSONObject().put("action", "delete-playlist").put("playlistId", playlistId))
                }
            } finally {
                try {
                    scenario?.close()
                    instrumentation.runOnMainSync { NativeSecurity.clear(context) }
                } finally {
                    if (!wasAirplaneMode) shell("cmd connectivity airplane-mode disable")
                }
            }
        }
    }
}
