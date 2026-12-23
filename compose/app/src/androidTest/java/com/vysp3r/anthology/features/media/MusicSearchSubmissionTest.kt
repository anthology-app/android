package com.vysp3r.anthology.features.media

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.ui.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.URL
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection

@androidx.media3.common.util.UnstableApi
@OptIn(ExperimentalTestApi::class)
class MusicSearchSubmissionTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val calls = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val memories = mutableMapOf<String, ScreenMemory>()
    private val visible = androidx.compose.runtime.mutableStateOf(true)
    private val owner = androidx.compose.runtime.mutableStateOf("music-search-fixture")
    private var searchLabel = "Search music"
    private var navigationSearchButtons = 0
    private fun show(layout: AppLayout = AppLayout.Phone) {
        com.vysp3r.anthology.NativeSecurity.ensureLocal(compose.activity)
        val api = NativeApiClient(connectionFactory = { Response(it, calls) })
        compose.setContent { AnthologyTheme(layout = layout) {
            val memory = memories.getOrPut(owner.value) { ScreenMemory() }
            if (visible.value) androidx.compose.runtime.CompositionLocalProvider(LocalScreenMemory provides memory) {
                MediaScreen("music", owner.value, api, {})
            }
        } }
        compose.waitUntil(10000) { compose.onAllNodesWithText("Search music").fetchSemanticsNodes().isNotEmpty() || compose.onAllNodesWithText("Explore").fetchSemanticsNodes().isNotEmpty() }
        if (compose.onAllNodesWithText("Search music").fetchSemanticsNodes().isEmpty()) {
            if (layout == AppLayout.Compact) compose.onNodeWithContentDescription("Next").performClick()
            else compose.onNode(hasText("Search") and hasClickAction()).performClick()
            searchLabel = "Songs, artists, albums"
        }
        compose.onNodeWithText(searchLabel).assertExists()
        navigationSearchButtons = compose.onAllNodes(hasText("Search") and hasClickAction()).fetchSemanticsNodes().size
    }
    private fun assertNoExtraSearchButton() {
        compose.onAllNodes(hasText("Search") and hasClickAction()).assertCountEquals(navigationSearchButtons)
    }
    @Test fun librarySearchQueriesOnlineAndReturnsToSavedContent() {
        show()
        compose.onNodeWithText(searchLabel).performTextInput("night")
        assertNoExtraSearchButton()
        compose.onNode(hasSetTextAction()).performImeAction()
        compose.waitUntilAtLeastOneExists(hasText("Search result"), 10000)
        assertTrue(calls.contains("search"))
        compose.onNodeWithText("Back to saved music").assertDoesNotExist()
        compose.onNodeWithText("Back to library").assertDoesNotExist()
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("Search result").assertDoesNotExist()
        compose.onNodeWithText(searchLabel).assertExists()
    }
    @Test fun changingCategoryUsesCommittedRequestAndBackRestoresIt() {
        show()
        compose.onNodeWithText(searchLabel).performTextInput("night")
        compose.onNode(hasSetTextAction()).performImeAction()
        compose.waitUntilAtLeastOneExists(hasText("Search result"),10000)
        compose.onNode(hasSetTextAction()).performTextReplacement("unfinished")
        compose.onNodeWithText("Result type: All").performClick()
        compose.onNode(hasText("Songs") and hasClickAction()).performClick()
        compose.waitUntil(10000) { calls.count { it=="search" } == 2 }
        compose.waitUntilAtLeastOneExists(hasText("Search result"),10000)
        compose.runOnIdle { assertEquals(listOf("term:night","term:night"),calls.filter { it.startsWith("term:") }) }
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.onNode(hasSetTextAction()).assertTextContains("night")
        compose.onNodeWithText("Result type: All").assertExists()
    }
    @Test fun switchingAppsKeepsSearchResultsAndChangingProfileClearsThem() {
        show()
        compose.onNodeWithText(searchLabel).performTextInput("night")
        compose.onNode(hasSetTextAction()).performImeAction()
        compose.waitUntilAtLeastOneExists(hasText("Search result"), 10000)
        val before = calls.count { it == "search" }
        compose.runOnIdle { visible.value = false }
        compose.waitForIdle()
        compose.runOnIdle { visible.value = true }
        compose.waitUntilAtLeastOneExists(hasText("Search result"), 10000)
        compose.runOnIdle { assertEquals(before, calls.count { it == "search" }) }
        compose.runOnIdle { owner.value = "other-profile" }
        compose.waitUntilAtLeastOneExists(hasText("Search music"), 10000)
        compose.onNodeWithText("Search result").assertDoesNotExist()
    }
    private fun directionalSearch(layout: AppLayout) {
        show(layout)
        val search = compose.onNodeWithText(searchLabel)
        search.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus) { it() }
        search.performKeyInput { pressKey(androidx.compose.ui.input.key.Key.Enter) }
        compose.runOnIdle { assertFalse(calls.contains("search")) }
        search.performTextInput("night")
        assertNoExtraSearchButton()
        search.performKeyInput { pressKey(androidx.compose.ui.input.key.Key.Enter) }
        compose.waitUntilAtLeastOneExists(hasText("Search result"), 10000)
        compose.runOnIdle { assertEquals(1, calls.count { it == "search" }) }
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("Search result").assertDoesNotExist()
        compose.onNodeWithText(searchLabel).assertExists()
    }
    @Test fun compactSearchSubmitsWithHardwareEnter() = directionalSearch(AppLayout.Compact)
    @Test fun tvSearchSubmitsWithHardwareEnter() = directionalSearch(AppLayout.Tv)
    companion object {
        private fun item(id: String, title: String, type: String = "song") = JSONObject().put("id", id).put("title", title)
            .put("artist", "Anthology Sessions").put("type", type).put("durationSeconds", 215)
        private fun library() = JSONObject()
            .put("history", JSONArray().put(JSONObject().put("subjectId", "AUDQUEUE001").put("payload", item("AUDQUEUE001", "Recent song"))))
            .put("likes", JSONArray().put(JSONObject().put("subjectId", "AUDQUEUE002").put("payload", item("AUDQUEUE002", "Favorite song"))))
            .put("albums", JSONArray().put(JSONObject().put("subjectId", "MPREalbum01").put("payload", item("MPREalbum01", "Night collection", "album"))))
            .put("follows", JSONArray().put(JSONObject().put("subjectId", "UCartist001").put("payload", item("UCartist001", "Anthology Sessions", "artist"))))
            .put("playlists", JSONArray().put(JSONObject().put("playlistId", "fixture-playlist").put("name", "My mix")))
    }
    @Test fun disconnectedDiscoverUsesLocalShelvesAndRefreshesOnReconnect() {
        val memory = ScreenMemory()
        val browse = memory.value(MediaBrowseState.Key) {
            MediaBrowseState("music", false, "songs", "library", false).apply {
                heading = "Discover"
                destination = "discovery"
                browseLoaded = true
            }
        }
        val connected = androidx.compose.runtime.mutableStateOf(false)
        val api = NativeApiClient(connectionFactory = { Response(it, calls) })
        com.vysp3r.anthology.NativeSecurity.ensureLocal(compose.activity)
        compose.setContent { AnthologyTheme(layout = AppLayout.Phone) {
            androidx.compose.runtime.CompositionLocalProvider(LocalScreenMemory provides memory) {
                MediaScreen("music", owner.value, api, {}, networkAvailable = connected.value)
            }
        } }
        compose.waitUntilAtLeastOneExists(hasText("Quick picks"), 10000)
        compose.runOnIdle {
            assertTrue(calls.toList().toString(), calls.toList().all { it in setOf("", "library-pins") })
            connected.value = true
        }
        compose.waitUntil(10000) { calls.contains("radio") }
        compose.runOnIdle {
            assertEquals("discovery", browse.destination)
            assertEquals("songs", browse.libraryFilter)
        }
    }
    private class Response(url: URL, private val calls: MutableList<String>) : HttpsURLConnection(url) {
        private val output = ByteArrayOutputStream()
        override fun getOutputStream() = output
        override fun getResponseCode() = 200
        override fun getContentType() = "application/json"
        override fun getContentLengthLong() = -1L
        override fun getInputStream(): java.io.InputStream {
            val action = runCatching { JSONObject(output.toString()).optString("action") }.getOrDefault("")
            if (action=="search") calls.add("term:" + JSONObject(output.toString()).getString("query"))
            calls.add(action)
            val data = when (action) {
                "home", "discovery" -> JSONObject().put("items", JSONArray())
                "search" -> JSONObject().put("items", JSONArray().put(item("AUDQUEUE004", "Search result")))
                "browse" -> JSONObject().put("items", JSONArray().put(item("AUDQUEUE005", "Collection song")))
                else -> JSONObject().put("library", library())
            }
            return data.toString().byteInputStream()
        }
        override fun getHeaderField(name: String) = if (name.equals("X-Glasshaven-API-Version", true)) "1" else null
        override fun getHeaderFields(): Map<String, List<String>> = emptyMap()
        override fun disconnect() {}
        override fun usingProxy() = false
        override fun connect() {}
        override fun getCipherSuite() = "synthetic"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate> = emptyArray()
    }
}
