package com.vysp3r.anthology.features.media

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.ui.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.Before
import org.junit.After
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URL
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection

@OptIn(ExperimentalTestApi::class)
class VideoWatchDetailsTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Before fun authorizeSyntheticArtworkOwner() {
        com.vysp3r.anthology.NativeSecurity.saveGrant(compose.activity, JSONObject().put("profileId", "watch-fixture"))
        compose.runOnUiThread {
            android.webkit.CookieManager.getInstance().setCookie("https://home.vysp3r.com",
                "__Secure-dashboard-profile=watch-fixture; Path=/; Secure; HttpOnly")
        }
    }
    @After fun clearSyntheticOwner() {
        com.vysp3r.anthology.NativeSecurity.clear(compose.activity)
        compose.runOnUiThread { android.webkit.CookieManager.getInstance().removeAllCookies(null) }
    }

    @Test fun phoneDetailsShowChannelDescriptionAndSuggestedThumbnails() = watch(AppLayout.Phone, 393, 800)
    @Test fun compact264DetailsRemainScrollable() = watch(AppLayout.Compact, 240, 264)
    @Test fun compact320DetailsRemainScrollable() = watch(AppLayout.Compact, 240, 320)

    private fun watch(layout: AppLayout, width: Int, height: Int) {
        val requests = java.util.Collections.synchronizedList(mutableListOf<String>())
        val api = NativeApiClient(connectionFactory = { Response(it, requests) })
        val item = requireNotNull(MediaDocuments.entry(JSONObject().put("id", "WATCH000001").put("title", "A day outside")))
        var selected = ""
        var channel = ""
        compose.setContent {
            AnthologyTheme(layout = layout) {
                Box(Modifier.width(width.dp).height(height.dp)) {
                    AppScreen("Now watching") {
                        WatchDetails(item, "watch-fixture", api, false, { selected = it.id }, {}, { channel = it.id })
                    }
                }
            }
        }
        compose.waitUntilAtLeastOneExists(hasText("Field notes"), 5000)
        compose.onNode(hasText("Field notes") and !hasText("A second walk")).performScrollTo().performClick()
        compose.runOnIdle { assertEquals("UCfieldnotes0001", channel) }
        compose.onNodeWithText("1,234 views").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Show more").performScrollTo().performClick()
        compose.onNodeWithText("Show less").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("Suggested videos").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("A second walk").performScrollTo().assertIsDisplayed()
        compose.waitUntil(5000) { requests.contains("thumbnail:WATCH000002") }
        compose.onNodeWithText("A second walk").performClick()
        compose.runOnIdle { assertEquals("WATCH000002", selected); assertEquals(1, requests.count { it == "details" }) }
        val output = File(compose.activity.cacheDir, "media-captures").apply { mkdirs() }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        File(output, "watch-details-$width-$height.png").outputStream().use {
            requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun offlineDescriptionUsesSavedDataWithoutNetwork() {
        val api = NativeApiClient(connectionFactory = { throw AssertionError("Offline details must not access the network") })
        val item = requireNotNull(MediaDocuments.entry(JSONObject().put("id", "WATCH000001").put("title", "Saved video")
            .put("channel", "Saved channel").put("description", "Saved description")))
        compose.setContent { AnthologyTheme(layout = AppLayout.Phone) {
            AppScreen("Now watching") { WatchDetails(item, "offline-fixture", api, true, {}, {}, {}) }
        } }
        compose.onNodeWithText("Saved channel").assertIsDisplayed()
        compose.onNodeWithText("Saved description").assertIsDisplayed()
        compose.onNodeWithText("Suggested videos").assertDoesNotExist()
    }

    private class Response(url: URL, private val requests: MutableList<String>) : HttpsURLConnection(url) {
        private val output = ByteArrayOutputStream()
        override fun getOutputStream() = output
        override fun getResponseCode() = 200
        override fun getContentType() = "application/json"
        override fun getContentLengthLong() = -1L
        override fun getInputStream(): java.io.InputStream {
            val input = JSONObject(output.toString())
            val action = input.optString("action")
            requests.add(action)
            if (action == "thumbnails") requests.add("thumbnail:${input.getJSONArray("mediaIds").getString(0)}")
            val result = if (action == "details") JSONObject()
                .put("item", JSONObject().put("id", "WATCH000001").put("title", "A day outside")
                    .put("channel", "Field notes").put("channelId", "UCfieldnotes0001").put("viewCount", 1234))
                .put("description", (1..12).joinToString("\n") { "Field note $it from today's walk." })
                .put("related", JSONArray().put(JSONObject().put("id", "WATCH000002").put("title", "A second walk")
                    .put("channel", "Field notes").put("durationSeconds", 125))) else JSONObject()
            return result.toString().byteInputStream()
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
