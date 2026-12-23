package com.vysp3r.anthology.features.media
import androidx.compose.ui.graphics.asAndroidBitmap

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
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
class VideoBrowseTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    @Test fun captureVideoBrowse() {
        show()
        awaitContent("Subscription video")
        top()
        compose.waitForIdle()
        val bitmap = compose.onRoot().captureToImage()
        val file = java.io.File(compose.activity.cacheDir, "video-browse.png")
        file.outputStream().use {
            bitmap.asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
        }
        choose("Downloaded")
        awaitContent("No downloads saved for this profile. Download media while online to play it here.")
        top()
        compose.onNodeWithText("On this device").assertExists()
        val directory = java.io.File(compose.activity.cacheDir, "media-captures").apply { mkdirs() }
        java.io.File(directory, "video-device-pills.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }
    private val profile = "video-browse-fixture"
    private val continuationRequests = java.util.concurrent.atomic.AtomicInteger()
    private val metadataRequests = java.util.concurrent.atomic.AtomicInteger()

    @Test fun backgroundMetadataFailureDoesNotRemoveOrReplaceVisibleVideos() {
        show(unavailableMetadata = true)
        compose.waitUntil(10000) { metadataRequests.get() > 0 }
        Thread.sleep(2000)
        compose.waitForIdle()
        // Basic-info lookup is independent of playback extraction. Its failure must
        // not drain the feed, pulling the next thumbnail into the same screen slot.
        compose.onNodeWithText("Subscription video").assertExists()
        assertEquals("Idle metadata enrichment must settle", 1, metadataRequests.get())
    }

    @Test fun channelStopsWhenContinuationRepeatsWithoutNewVideos() {
        show(repeatedChannelPage = true)
        awaitContent("Subscription video")
        choose("Channels")
        awaitContent("Saved channel")
        compose.onNodeWithText("Saved channel").performClick()
        awaitContent("Channel clip")
        compose.onNode(hasScrollAction() and !hasAnyAncestor(hasScrollAction())).performScrollToIndex(2)
        compose.waitUntil(10000) { continuationRequests.get() >= 1 }
        Thread.sleep(2500)
        compose.waitForIdle()
        assertEquals("A repeated channel cursor must not reload indefinitely", 1, continuationRequests.get())
        compose.onNodeWithText("Channel clip").assertExists()
        compose.onNodeWithText("Load more").assertDoesNotExist()
    }
    @Test fun duplicateChannelPageWithNewCursorWaitsForManualLoad() {
        show(repeatedChannelPage = true, rotatingCursor = true)
        awaitContent("Subscription video")
        choose("Channels"); awaitContent("Saved channel")
        compose.onNodeWithText("Saved channel").performClick(); awaitContent("Channel clip")
        compose.onNode(hasScrollAction() and !hasAnyAncestor(hasScrollAction())).performScrollToIndex(2)
        compose.waitUntil(10000) { continuationRequests.get() >= 1 }
        Thread.sleep(1500); compose.waitForIdle()
        assertEquals(1, continuationRequests.get())
        compose.onNodeWithText("Load more").performScrollTo().assertIsEnabled().performClick()
        compose.waitUntil(10000) { continuationRequests.get() == 2 }
        Thread.sleep(1000); compose.waitForIdle()
        assertEquals(2, continuationRequests.get())
        compose.onNodeWithText("Channel clip").assertExists()
    }
    private fun top() = compose.onNode(hasScrollAction() and !hasAnyAncestor(hasScrollAction())).performScrollToIndex(0)
    private fun awaitContent(label: String) {
        compose.waitUntil(10000) {
            runCatching {
                compose.onNode(hasScrollAction() and !hasAnyAncestor(hasScrollAction())).performScrollToNode(hasText(label))
                compose.onNodeWithText(label).assertIsDisplayed()
            }.isSuccess
        }
    }
    private fun choose(label: String) {
        compose.onNode(hasScrollAction() and !hasAnyAncestor(hasScrollAction())).performScrollToIndex(0)
        compose.onAllNodes(hasScrollAction() and SemanticsMatcher.keyIsDefined(
            androidx.compose.ui.semantics.SemanticsProperties.HorizontalScrollAxisRange))[0]
            .performScrollToNode(hasText(label))
        compose.onNode(hasText(label) and hasClickAction()).performClick()
    }
    private fun show(offline: Boolean = false, emptyLikes: Boolean = false, repeatedChannelPage: Boolean = false, rotatingCursor: Boolean = false, unavailableMetadata: Boolean = false) {
        com.vysp3r.anthology.NativeSecurity.saveGrant(compose.activity, JSONObject().put("profileId", profile).put("musicOwner", profile).put("videoOwner", profile))
        com.vysp3r.anthology.NativeSecurity.prefs(compose.activity).edit().putString(com.vysp3r.anthology.LegacyMediaKeys.VIDEOS_DEVICE_ID, "video-pills-device-0001").commit()
        VideoBrowsePreferences(compose.activity, profile).saveFilter("subscriptions")
        val api = NativeApiClient(connectionFactory = { Response(it, emptyLikes, repeatedChannelPage, rotatingCursor, continuationRequests, unavailableMetadata, metadataRequests) })
        compose.setContent { AnthologyTheme(layout = currentAppLayout()) { MediaScreen("video", profile, api, {}, offlineReadOnly = offline) } }
    }
    private fun submitSearch(value: String) {
        val search = compose.onNodeWithText("Search videos")
        val directional = !search.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.IsEditable]
        if (directional) {
            search.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus) { it() }
            search.performKeyInput { pressKey(androidx.compose.ui.input.key.Key.Enter) }
        }
        search.performTextInput(value)
        if (directional) search.performKeyInput { pressKey(androidx.compose.ui.input.key.Key.Enter) }
        else search.performImeAction()
    }
    @Test fun suggestionsAppearInlineBeforeSubmitAndStopAfterSelection() {
        show()
        awaitContent("Subscription video")
        top()
        val search = compose.onNodeWithText("Search videos")
        if (!search.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.IsEditable]) {
            search.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus) { it() }
            search.performKeyInput { pressKey(androidx.compose.ui.input.key.Key.Enter) }
        }
        search.performTextInput("nature")
        compose.waitUntilAtLeastOneExists(hasText("nature documentary"), 10000)
        compose.onNodeWithText("Suggestions").assertDoesNotExist()
        compose.onNodeWithText("nature documentary").performScrollTo().performClick()
        awaitContent("Search video")
        compose.onNode(hasText("nature documentary") and hasClickAction() and !hasText("Search videos")).assertDoesNotExist()
        top()
        compose.onNodeWithText("Search videos").assertTextContains("nature documentary")
    }

    @Test fun backFromSearchRestoresAnEmptySelectedFilter() {
        show(emptyLikes = true)
        awaitContent("Subscription video")
        choose("Liked")
        val empty = "No liked videos yet. Save a video to your library from its actions."
        awaitContent(empty)
        top()
        submitSearch("nature")
        awaitContent("Search video")
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        awaitContent(empty)
        top()
        compose.onNode(hasText("Liked") and hasClickAction()).assertIsSelected()
    }
    @Test fun pillsBrowseSearchAndCollectionsWithoutBottomNavigation() {
        show()
        awaitContent("Subscription video")
        top()
        // One choice rather than a second bottom-navigation entry.
        compose.onAllNodes(hasText("Subscriptions") and hasClickAction()).assertCountEquals(1)
        compose.onNodeWithText("Search videos").assertExists()
        choose("Liked")
        awaitContent("Favorite video")
        top()
        compose.onNode(hasText("Liked") and hasClickAction()).assertIsSelected()
        submitSearch("nature")
        awaitContent("Search video")
        choose("Recent")
        awaitContent("Recent video")
        choose("Channels")
        awaitContent("Saved channel")
        choose("Playlists")
        awaitContent("Weekend playlist")
        compose.onNodeWithText("Create playlist").assertExists()
        compose.onAllNodes(hasText("Library") and hasClickAction()).assertCountEquals(0)
        choose("Downloaded")
        awaitContent("No downloads saved for this profile. Download media while online to play it here.")
        top()
        choose("Liked")
        awaitContent("Favorite video")
        top()
        val capture = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        java.io.File(compose.activity.cacheDir, "video-pills.png").outputStream().use { capture.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }
    @Test fun preferredFilterIsProfileLocalAndOfflineFallbackIsTemporary() {
        val a = VideoBrowsePreferences(compose.activity, "video-preferences-a")
        val b = VideoBrowsePreferences(compose.activity, "video-preferences-b")
        a.saveFilter("liked"); b.saveFilter("playlists")
        assertEquals("liked", a.filter(false)); assertEquals("playlists", b.filter(false))
        assertEquals("downloaded", a.filter(true))
        assertEquals("liked", VideoBrowsePreferences(compose.activity, "video-preferences-a").filter(false))
    }
    @Test fun retiredLibraryPreferenceOpensChannelsWithoutChangingOfflineChoice() {
        val profile = "video-legacy-library"
        val key = java.security.MessageDigest.getInstance("SHA-256").digest(profile.toByteArray()).joinToString("") { "%02x".format(it) }
        compose.activity.getSharedPreferences("video-browse-view", 0).edit().putString(key, "library").commit()
        val preferences = VideoBrowsePreferences(compose.activity, profile)
        assertEquals("channels", preferences.filter(false))
        assertEquals("downloaded", preferences.filter(true))
        assertEquals("channels", preferences.filter(false))
    }
    @Test fun offlineViewKeepsOnlineChoicesDisabled() {
        show(offline = true)
        awaitContent("No downloads saved for this profile. Download media while online to play it here.")
        top()
        compose.onNode(hasText("Downloaded") and hasClickAction()).assertIsSelected()
        compose.onNode(hasScrollAction() and SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.HorizontalScrollAxisRange)).performScrollToNode(hasText("Liked"))
        compose.onNode(hasText("Liked") and hasClickAction()).assertIsNotEnabled()
        compose.onNodeWithText("Search videos").assertDoesNotExist()
    }
    private class Response(url: URL, private val emptyLikes: Boolean,
        private val repeatedChannelPage: Boolean, private val rotatingCursor: Boolean, private val continuationRequests: java.util.concurrent.atomic.AtomicInteger,
        private val unavailableMetadata: Boolean, private val metadataRequests: java.util.concurrent.atomic.AtomicInteger) : HttpsURLConnection(url) {
        private val output = ByteArrayOutputStream()
        override fun getOutputStream() = output
        override fun getResponseCode() = 200
        override fun getContentType() = "application/json"
        override fun getContentLengthLong() = -1L
        override fun getInputStream(): java.io.InputStream {
            fun video(id: String, title: String) = JSONObject().put("id", id).put("title", title).put("type", "video")
            val action = runCatching { JSONObject(output.toString()).optString("action") }.getOrDefault("")
            val data = when {
                unavailableMetadata && action == "durations" -> {
                    metadataRequests.incrementAndGet()
                    JSONObject().put("durations", JSONArray().put(JSONObject().put("id", "VIDPILLS001")
                        .put("available", false).put("unavailableReason", "extraction-failed")))
                }
                repeatedChannelPage && action in setOf("browse", "continue") -> {
                    if (action == "continue") { continuationRequests.incrementAndGet(); Thread.sleep(350) }
                    JSONObject().put("items", JSONArray().put(video("VIDCHANNEL1", "Channel clip")))
                        .put("continuation", if (rotatingCursor) "channel-page-${continuationRequests.get()}" else "repeated-channel-page").put("continuationPurpose", "channel")
                }
                else -> when (action) {
                "subscriptions" -> JSONObject().put("items", JSONArray().put(video("VIDPILLS001", "Subscription video")))
                "search" -> JSONObject().put("items", JSONArray().put(video("VIDPILLS002", "Search video")))
                "suggestions" -> JSONObject().put("suggestions", JSONArray().put("nature documentary"))
                else -> JSONObject().put("library", JSONObject()
                    .put("likes", if (emptyLikes) JSONArray() else JSONArray().put(video("VIDPILLS003", "Favorite video")))
                    .put("history", JSONArray().put(video("VIDPILLS004", "Recent video")))
                    .put("follows", JSONArray().put(JSONObject().put("id", "UCfixture").put("title", "Saved channel")))
                    .put("playlists", JSONArray().put(JSONObject().put("playlistId", "playlist-fixture").put("name", "Weekend playlist"))))
                }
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
