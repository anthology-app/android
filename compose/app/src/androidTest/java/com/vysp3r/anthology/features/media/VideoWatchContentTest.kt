package com.vysp3r.anthology.features.media

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.ui.AnthologyTheme
import com.vysp3r.anthology.ui.AppLayout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.cert.Certificate
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection

/** Synthetic watch content. No provider traffic or real library data. */
class VideoWatchContentTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun commentsKeepEarlierRowsWhenNextPageFailsAndDeduplicateOnRetry() {
        val failOnce = AtomicBoolean(true)
        val api = fixture { body ->
            assertEquals("top-comments", body.getString("action"))
            val first = comment("first", "First comment")
            if (body.getString("continuation").isEmpty()) {
                JSONObject().put("comments", JSONArray().put(first)).put("continuation", "fixture-page")
            } else {
                if (failOnce.getAndSet(false)) throw IOException("Synthetic request failed")
                JSONObject().put("comments", JSONArray().put(first).put(comment("second", "Second comment")))
            }
        }
        compose.setContent { AnthologyTheme(layout = AppLayout.Phone) {
            Column { VideoCommentsSection("fixture", "WATCHTEST01", api) }
        } }
        compose.onNodeWithText("Top comments").performClick()
        waitFor("First comment")
        compose.onNodeWithText("Load more comments").performClick()
        waitFor("Could not load more comments.")
        compose.onNodeWithText("First comment").assertExists()
        compose.onNodeWithText("Retry comments").performClick()
        waitFor("Second comment")
        compose.onAllNodes(hasText("First comment")).assertCountEquals(1)
    }

    @Test fun collapsingCommentsCancelsTheProviderRead() {
        val started = AtomicBoolean(false)
        val interrupted = AtomicBoolean(false)
        val api = fixture {
            started.set(true)
            try { Thread.sleep(20_000) }
            catch (cancelled: InterruptedException) { interrupted.set(true); throw cancelled }
            JSONObject()
        }
        compose.setContent { AnthologyTheme(layout = AppLayout.Phone) {
            Column { VideoCommentsSection("fixture", "WATCHTEST01", api) }
        } }
        compose.onNodeWithText("Top comments").performClick()
        compose.waitUntil(10_000) { started.get() }
        compose.onNodeWithText("Hide top comments").performClick()
        compose.waitUntil(10_000) { interrupted.get() }
    }

    private fun waitFor(text: String) = compose.waitUntil(10_000) {
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }


    private fun comment(id: String, text: String) = JSONObject().put("id", id).put("text", text)
        .put("author", "Fixture viewer").put("likes", 1)

    private fun fixture(handler: (JSONObject) -> JSONObject) = NativeApiClient(connectionFactory = { url ->
        object : HttpsURLConnection(url) {
            private val sent = ByteArrayOutputStream()
            private val response by lazy { handler(JSONObject(sent.toString("UTF-8"))).toString().toByteArray() }
            override fun getResponseCode() = 200
            override fun getOutputStream() = sent
            override fun getInputStream() = response.inputStream()
            override fun getContentLengthLong() = response.size.toLong()
            override fun connect() {}
            override fun disconnect() {}
            override fun usingProxy() = false
            override fun getCipherSuite() = "synthetic"
            override fun getLocalCertificates(): Array<Certificate>? = null
            override fun getServerCertificates(): Array<Certificate> = emptyArray()
        }
    })
}
