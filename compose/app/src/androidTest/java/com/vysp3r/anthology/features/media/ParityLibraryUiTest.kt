package com.vysp3r.anthology.features.media

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.LegacyMediaKeys
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.local.LocalLibrary
import com.vysp3r.anthology.ui.AnthologyTheme
import com.vysp3r.anthology.ui.AppLayout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.UUID

/** Exercises actual MediaScreen actions against a disposable on-device library. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class ParityLibraryUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun playlistRenameReorderAndLocalSearchRetainDuplicateOccurrences() {
        val context = compose.activity
        val profile = "parity-ui-${UUID.randomUUID()}"
        NativeSecurity.saveGrant(context, JSONObject().put("profileId", profile).put("musicOwner", "$profile-music").put("videoOwner", "$profile-video"))
        NativeSecurity.ensureLocal(context)
        NativeSecurity.prefs(context).edit().putString(LegacyMediaKeys.MUSIC_DEVICE_ID, "parity-fixture-device-01").commit()
        MusicLibraryPreferences(context, profile).saveFilter("playlists")
        val library = LocalLibrary(context)
        var playlist = ""
        try {
            playlist = library.action("music", JSONObject().put("action", "create-playlist").put("name", "Parity playlist"))!!.getJSONObject("playlist").getString("id")
            for ((id, title) in listOf("PARITYUI001" to "Repeated fixture", "PARITYUI001" to "Repeated fixture", "PARITYUI002" to "Last fixture"))
                library.action("music", JSONObject().put("action", "add-playlist-item").put("playlistId", playlist)
                    .put("item", JSONObject().put("id", id).put("title", title).put("type", "song")))
            val api = NativeApiClient(context)
            compose.setContent { AnthologyTheme(layout = AppLayout.Phone) { MediaScreen("music", profile, api, {}) } }
            compose.waitUntil(10000) { compose.onAllNodesWithText("Parity playlist").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Parity playlist").performScrollTo().performClick()
            // The collection header mounts before the asynchronous load enables edits.
            compose.waitUntil(10000) { compose.onAllNodesWithText("3 songs").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("Collection actions").performScrollTo().performClick()
            compose.onNodeWithText("Rename playlist").performScrollTo().assertIsEnabled()
                .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            val nameField = hasSetTextAction() and hasAnyAncestor(isDialog())
            compose.waitUntil(10000) { compose.onAllNodes(nameField).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(nameField).assertTextContains("Parity playlist").performTextReplacement("Renamed parity playlist")
            compose.onNodeWithText("Save", useUnmergedTree = true).performClick()
            compose.waitUntil(10000) { library.bootstrap("music").getJSONObject("library").getJSONArray("playlists").getJSONObject(0).getString("name") == "Renamed parity playlist" }
            compose.onNodeWithContentDescription("Actions for Last fixture").performScrollTo().performClick()
            compose.onNodeWithText("Move earlier in playlist").performScrollTo().assertIsEnabled()
                .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            compose.waitUntil(10000) {
                library.action("music", JSONObject().put("action", "playlist-items").put("playlistId", playlist))!!.getJSONArray("items").getJSONObject(1).getString("id") == "PARITYUI002"
            }
            val entries = library.action("music", JSONObject().put("action", "playlist-items").put("playlistId", playlist))!!.getJSONArray("items")
            assertEquals(3, entries.length())
            assertNotEquals(entries.getJSONObject(0).getString("entryId"), entries.getJSONObject(2).getString("entryId"))
            compose.onNode(hasSetTextAction() and hasText("Search this playlist or collection")).performScrollTo().performTextInput("Last")
            compose.onNodeWithText("Last fixture").assertExists()
            compose.onAllNodesWithText("Repeated fixture").assertCountEquals(0)
        } finally {
            if (playlist.isNotEmpty()) library.action("music", JSONObject().put("action", "delete-playlist").put("playlistId", playlist))
            library.close()
            compose.runOnUiThread { NativeMusicCoordinator.detach() }
        }
    }

    @Test fun undoKeepsSecondOccurrenceAndDoneRemovesOnlyThatOccurrence() {
        val context = compose.activity
        val profile = "undo-ui-${UUID.randomUUID()}"
        NativeSecurity.saveGrant(context,JSONObject().put("profileId",profile).put("musicOwner","$profile-music").put("videoOwner","$profile-video"))
        NativeSecurity.ensureLocal(context)
        NativeSecurity.prefs(context).edit().putString(LegacyMediaKeys.MUSIC_DEVICE_ID,"parity-fixture-device-01").commit()
        MusicLibraryPreferences(context,profile).saveFilter("playlists")
        LocalLibrary(context).use { library ->
            fun action(name: String) = JSONObject().put("action",name)
            val playlist = library.action("music",action("create-playlist").put("name","Undo fixture"))!!.getJSONObject("playlist").getString("id")
            for (id in listOf("PARITYUI001","PARITYUI001","PARITYUI002"))
                library.action("music",action("add-playlist-item").put("playlistId",playlist)
                    .put("item",JSONObject().put("type","song").put("id",id).put("title",if(id.endsWith("1")) "Same song" else "Last song")))
            fun ids() = MediaDocuments.page(library.action("music",action("playlist-items").put("playlistId",playlist))!!).map { it.occurrenceIdentity }
            val before = ids()
            val api = NativeApiClient(context)
            compose.setContent { AnthologyTheme { MediaScreen("music",profile,api,{}) } }
            compose.waitUntil(10000) { compose.onAllNodesWithText("Undo fixture").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Undo fixture").performScrollTo().performClick()
            fun removeSecond() {
                compose.waitUntil(10000) { compose.onAllNodesWithContentDescription("Actions for Same song").fetchSemanticsNodes().size == 2 }
                compose.onAllNodesWithContentDescription("Actions for Same song")[1].performScrollTo().performClick()
                compose.onNodeWithText("Remove from playlist").performScrollTo().performClick()
                compose.onNodeWithText("Undo").assertIsDisplayed()
            }
            removeSecond()
            val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            val target = java.io.File(context.cacheDir,"undo.png")
            compose.waitForIdle()
            target.outputStream().use { instrumentation.uiAutomation.takeScreenshot().compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }
            if (compose.onAllNodesWithContentDescription("More").fetchSemanticsNodes().isNotEmpty()) {
                compose.onNodeWithText("Undo").assertIsFocused().performKeyInput {
                    keyDown(androidx.compose.ui.input.key.Key.DirectionCenter)
                    keyUp(androidx.compose.ui.input.key.Key.DirectionCenter)
                }
            } else compose.onNodeWithText("Undo").performClick()
            compose.waitForIdle()
            assertEquals(before,ids())
            removeSecond()
            compose.onNodeWithText("Done").performScrollTo().performClick()
            compose.waitUntil(10000) { ids() == listOf(before.first(),before.last()) }
            compose.runOnUiThread { NativeMusicCoordinator.detach() }
        }
    }
}
