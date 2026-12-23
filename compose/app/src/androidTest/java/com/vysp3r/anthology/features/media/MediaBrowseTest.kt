package com.vysp3r.anthology.features.media

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.MainActivity
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.ui.AnthologyTheme
import com.vysp3r.anthology.ui.LocalAppLayout
import com.vysp3r.anthology.ui.AppLayout
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URL
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection

@androidx.media3.common.util.UnstableApi
@OptIn(ExperimentalTestApi::class)
class MediaBrowseTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    @Test fun browseSearchAndLibraryUseSelectedDestinations() {
        val route = InstrumentationRegistry.getArguments().getString("media_surface") ?: "music"
        val name = InstrumentationRegistry.getArguments().getString("capture_name") ?: route
        var directional = false
        val requests = java.util.Collections.synchronizedList(mutableListOf<String>())
        val api = NativeApiClient(connectionFactory = { FixtureResponse(it, route, requests) })
        compose.setContent { AnthologyTheme {
            directional = LocalAppLayout.current in setOf(AppLayout.Compact, AppLayout.Tv)
            MediaScreen(route, "browse-fixture", api, {})
        } }
        val feed = compose.onNode(hasScrollAction() and !hasAnyAncestor(hasScrollAction()))
        compose.waitUntilAtLeastOneExists(hasText("Late night listening"), 8000)
        feed.performScrollToNode(hasText("Late night listening"))
        compose.onNodeWithText("Late night listening").assertIsDisplayed()
        compose.onNodeWithText("Library").assertDoesNotExist()
        capture("$name-start")
        feed.performScrollToIndex(0)
        val field = compose.onNodeWithText(if (route == "music") "Search music" else "Search videos")
        if (directional) {
            field.performSemanticsAction(SemanticsActions.RequestFocus) { it() }
            field.performKeyInput { pressKey(Key.Enter) }
        }
        field.performTextInput("night")
        if (directional) field.performKeyInput { pressKey(Key.Enter) } else field.performImeAction()
        compose.waitUntil(8000) { requests.contains("search") }
        feed.performScrollToNode(hasText("Search result"))
        compose.onNodeWithText("Search result").assertIsDisplayed()
        capture("$name-search")
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        feed.performScrollToNode(hasText("Late night listening"))
        compose.onNodeWithText("Late night listening").assertIsDisplayed()
        assertFalse(requests.contains("home"))
        assertFalse(requests.contains("discovery"))
        if (route == "video") {
            feed.performScrollToIndex(0)
            compose.onNode(hasScrollAction() and SemanticsMatcher.keyIsDefined(
                SemanticsProperties.HorizontalScrollAxisRange)).performScrollToNode(hasText("Playlists"))
            compose.onNode(hasText("Playlists") and hasClickAction()).performClick()
            compose.waitUntilAtLeastOneExists(hasText("Create playlist"), 8000)
            compose.onNodeWithText("Create playlist").performScrollTo().performClick()
            compose.onNodeWithText("Name").assertExists()
            compose.onNodeWithText("Create", substring = false).assertIsNotEnabled()
            capture("$name-create-playlist")
            compose.onNodeWithText("Cancel").performClick()
            compose.onNodeWithText("Name").assertDoesNotExist()
        }
    }
    private fun capture(name: String) {
        compose.waitForIdle()
        // Semantics can settle before SurfaceFlinger presents the matching frame.
        // Capture the platform window after a bounded render interval.
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        Thread.sleep(250)
        val directory = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "media-captures").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()).compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private class FixtureResponse(url: URL, private val route: String, private val requests: MutableList<String>) : HttpsURLConnection(url) {
        private val output = ByteArrayOutputStream()
        override fun getOutputStream() = output
        override fun getResponseCode() = 200
        override fun getContentType() = "application/json"
        override fun getContentLengthLong() = -1L
        override fun getInputStream(): java.io.InputStream {
            val action = runCatching { JSONObject(output.toString()).optString("action") }.getOrDefault("")
            requests.add(action)
            if (action == "durations") {
                val ids = JSONObject(output.toString()).optJSONArray("mediaIds")
                for (index in 0 until (ids?.length() ?: 0)) requests.add("duration:${ids?.optString(index)}")
            }
            fun item(id: String, title: String, type: String = if (route == "music") "song" else "video") = JSONObject()
                .put("id", id).put("title", title).put("type", type).put("artist", "Anthology Sessions").put("durationSeconds", 215)
            val data = when (action) {
                "home", "discovery" -> throw AssertionError("Android Music must not request Discovery")
                "subscriptions" -> JSONObject().put("items", JSONArray().put(item("AUDQUEUE001", "Late night listening")).put(item("AUDQUEUE002", "A quiet walk through the city")))
                "search" -> JSONObject().put("items", JSONArray().put(item("AUDQUEUE001", "Search result")))
                else -> if (route == "music") JSONObject().put("library", JSONObject().put("likes", JSONArray()
                    .put(JSONObject().put("subjectId", "AUDQUEUE001").put("payload", item("AUDQUEUE001", "Late night listening"))))) else JSONObject()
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
