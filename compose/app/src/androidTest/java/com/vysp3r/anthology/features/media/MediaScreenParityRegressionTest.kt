package com.vysp3r.anthology.features.media

import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.vysp3r.anthology.LegacyMediaKeys
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.ui.AnthologyTheme
import com.vysp3r.anthology.ui.AppLayout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.URL
import java.security.cert.Certificate
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection

/** Actual screen coordinator regressions using synthetic public-provider responses only. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MediaScreenParityRegressionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private fun profile(): String {
        val profile = "screen-parity-${UUID.randomUUID()}"
        NativeSecurity.saveGrant(compose.activity, JSONObject().put("profileId", profile).put("musicOwner", "$profile-music").put("videoOwner", "$profile-video"))
        NativeSecurity.ensureLocal(compose.activity)
        NativeSecurity.prefs(compose.activity).edit().putString(LegacyMediaKeys.MUSIC_DEVICE_ID, "screen-fixture-device-01")
            .putString(LegacyMediaKeys.VIDEOS_DEVICE_ID, "screen-fixture-device-01").commit()
        return profile
    }
    private fun library() = JSONObject().put("library", JSONObject().apply {
        for (name in listOf("likes", "follows", "dislikes", "albums", "savedPlaylists", "history", "positions", "playlists", "catalog", "hiddenCreators", "recentCollections", "recommendationCandidates")) put(name, JSONArray())
        put("historyPaused", false)
    })
    private fun api(handler: (String, JSONObject) -> JSONObject) = NativeApiClient(connectionFactory = { url ->
        object : HttpsURLConnection(url) {
            private val sent = ByteArrayOutputStream()
            private val response by lazy { handler(requestMethod, if (sent.size() == 0) JSONObject() else JSONObject(sent.toString("UTF-8"))).toString().toByteArray() }
            override fun getResponseCode() = 200
            override fun getInputStream() = response.inputStream()
            override fun getOutputStream() = sent
            override fun getContentLengthLong() = response.size.toLong()
            override fun disconnect() {}
            override fun connect() {}
            override fun usingProxy() = false
            override fun getCipherSuite() = "synthetic"
            override fun getLocalCertificates(): Array<Certificate>? = null
            override fun getServerCertificates(): Array<Certificate> = emptyArray()
        }
    })
    @Test fun libraryAndPublicSearchShareOneFieldAndKeepLocalQueriesPrivate() {
        val profile = profile()
        val available = mutableStateOf(true)
        val requests = CopyOnWriteArrayList<Pair<String, String>>()
        val api = api { method, body ->
            if (method == "GET") library()
            else {
                val action = body.optString("action")
                val query = body.optString("query")
                requests += action to query
                val items = JSONArray()
                if (action == "library-search" && query in setOf("local only", "offline only")) {
                    items.put(JSONObject().put("id", "MUSICLOCAL1").put("type", "song")
                        .put("title", "Local only saved song"))
                }
                JSONObject().put("items", items)
            }
        }
        try {
            compose.setContent { AnthologyTheme(layout = AppLayout.Phone) { MediaScreen("music", profile, api, {}, rootTab = true, networkAvailable = available.value) } }
            compose.onNode(hasSetTextAction() and hasText("Search music")).assertIsDisplayed()
            compose.onNode(hasSetTextAction() and hasText("Search your library")).assertDoesNotExist()
            compose.onNodeWithContentDescription("Search library").assertIsDisplayed().performClick()
            compose.onNode(hasSetTextAction() and hasText("Search your library")).performTextInput("local only")
            compose.onNode(hasSetTextAction() and hasText("Search music")).assertDoesNotExist()
            compose.waitUntil(10000) { compose.onAllNodesWithText("Local only saved song").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(listOf("library-search" to "local only"), requests.filter { it.second == "local only" })
            compose.onNodeWithContentDescription("Search online").performClick()
            compose.onNode(hasSetTextAction() and hasText("Search music")).assertIsDisplayed()
            compose.onNodeWithText("Local only saved song").assertDoesNotExist()
            compose.runOnIdle { available.value = false }
            compose.onNodeWithContentDescription("Search online").assertDoesNotExist()
            compose.onNodeWithContentDescription("Search library").assertDoesNotExist()
            val offlineField = compose.onNode(hasSetTextAction() and hasText("Search your library"))
            offlineField.assertIsDisplayed().performTextReplacement("offline only")
            offlineField.assertTextContains("offline only").performImeAction()
            compose.waitUntil(10000) { requests.any { it == ("library-search" to "offline only") } }
            compose.waitUntil(10000) { compose.onAllNodesWithText("Local only saved song").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(listOf("library-search" to "offline only"), requests.filter { it.second == "offline only" })
        } finally { compose.runOnUiThread { NativeMusicCoordinator.detach() } }
    }
    @Test fun consumedIncomingPlaylistLinkRetainsTheRequestedCollection() {
        val profile = profile(); val requests = CopyOnWriteArrayList<String>()
        val pending = mutableStateOf<String?>("https://www.youtube.com/playlist?list=PLincomingfixture&si=discard")
        val response = JSONObject().put("id", "PLincomingfixture").put("title", "Incoming playlist fixture").put("complete", true)
            .put("items", JSONArray().put(JSONObject().put("id", "INCOMING001").put("title", "Incoming fixture row").put("type", "video")))
        val api = api { method, body ->
            if (method == "GET") library() else {
                val action = body.optString("action"); requests += action
                when (action) { "browse" -> { Thread.sleep(200); JSONObject(response.toString()) }; else -> JSONObject().put("items", JSONArray()) }
            }
        }
        compose.setContent { AnthologyTheme(layout = AppLayout.Phone) {
            MediaScreen("video", profile, api, {}, initialSearch = pending.value, onSearchConsumed = { pending.value = null }, rootTab = true)
        } }
        compose.waitUntil(10000) { compose.onAllNodesWithText("Incoming fixture row").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Incoming fixture row").assertExists()
        compose.onNodeWithText("Incoming playlist fixture").assertExists()
        compose.onNode(hasSetTextAction() and hasText("Search this playlist or collection")).performTextInput("missing title")
        compose.onNodeWithText("No matches for this filter.").assertExists()
        compose.onNodeWithText("Clear filter").performClick()
        compose.onNodeWithText("Incoming fixture row").assertExists()
        compose.runOnIdle { assertNull(pending.value); assertEquals(1, requests.count { it == "browse" }); assertFalse(requests.contains("subscriptions")) }
    }
    @Test fun musicDiscoveryCollectionBackReturnsToDiscovery() {
        val profile = profile(); var escaped = 0
        val document = library().apply { getJSONObject("library").put("recentCollections", JSONArray().put(JSONObject()
            .put("id", "PLrecentfixture").put("type", "playlist").put("title", "Recent collection fixture"))) }
        val api = api { method, body ->
            if (method == "GET") JSONObject(document.toString()) else when (body.optString("action")) {
                "browse" -> JSONObject().put("id", "PLrecentfixture").put("title", "Opened recent fixture").put("complete", true)
                    .put("items", JSONArray().put(JSONObject().put("id", "RECENTROW01").put("title", "Collection song fixture").put("type", "song")))
                else -> JSONObject().put("items", JSONArray())
            }
        }
        try {
            compose.setContent { AnthologyTheme(layout = AppLayout.Phone) { MediaScreen("music", profile, api, { escaped++ }, rootTab = true) } }
            compose.waitUntil(10000) { compose.onAllNodes(hasText("Discover") and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasText("Discover") and hasClickAction()).performClick()
            compose.waitUntil(10000) { compose.onAllNodesWithText("Recent collection fixture").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Recent collection fixture").performScrollTo().performClick()
            compose.waitUntil(10000) { compose.onAllNodesWithText("Collection song fixture").fetchSemanticsNodes().isNotEmpty() }
            compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.waitUntil(10000) { compose.onAllNodesWithText("Recent collection fixture").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Recent collections").assertExists()
            compose.onNode(hasText("Discover") and hasClickAction()).assertIsSelected()
            compose.runOnIdle { assertEquals(0, escaped) }
        } finally { compose.runOnUiThread { NativeMusicCoordinator.detach() } }
    }
    @Test fun resettingProgressUpdatesAnAlreadyOpenCollectionRow() {
        val profile = profile(); val reset = AtomicBoolean(false)
        val item = JSONObject().put("id", "PROGRESS001").put("title", "Progress fixture row").put("type", "video").put("durationSeconds", 200)
        fun document(): JSONObject = library().apply {
            val row = JSONObject().put("mediaId", "PROGRESS001").put("subjectId", "PROGRESS001").put("payload", item)
                .put("positionSeconds", if (reset.get()) 0 else 60).put("completed", false)
            getJSONObject("library").put("history", JSONArray().put(row))
            if (!reset.get()) getJSONObject("library").put("positions", JSONArray().put(row))
        }
        val pending = mutableStateOf<String?>("https://www.youtube.com/playlist?list=PLprogressfixture")
        val api = api { method, body ->
            if (method == "GET") document() else when (body.optString("action")) {
                "browse" -> { Thread.sleep(200); JSONObject().put("id", "PLprogressfixture").put("title", "Progress playlist fixture").put("complete", true).put("items", JSONArray().put(item)) }
                "reset-progress" -> { reset.set(true); JSONObject().put("ok", true) }
                else -> JSONObject().put("items", JSONArray())
            }
        }
        compose.setContent { AnthologyTheme(layout = AppLayout.Phone) {
            MediaScreen("video", profile, api, {}, initialSearch = pending.value, onSearchConsumed = { pending.value = null }, rootTab = true)
        } }
        compose.waitUntil(10000) { compose.onAllNodesWithText("Resume at 1:00").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Actions for Progress fixture row").performScrollTo().performClick()
        compose.onNodeWithText("Reset playback progress").performScrollTo().performClick()
        compose.waitUntil(10000) { reset.get() && compose.onAllNodesWithText("Resume at 1:00").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Progress fixture row").assertExists()
        compose.onNodeWithText("Previously watched").assertExists()
    }
}
