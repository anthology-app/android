package com.vysp3r.anthology.features.media

import androidx.compose.runtime.*
import androidx.compose.foundation.layout.navigationBarsPadding
import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.ui.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URL
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection

@androidx.media3.common.util.UnstableApi
@OptIn(ExperimentalTestApi::class)
class MusicExperienceTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val calls = java.util.Collections.synchronizedList(mutableListOf<String>())
    @Before fun resetFixturePreferences() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        com.vysp3r.anthology.NativeSecurity.ensureLocal(context)
        for (profile in listOf("music-experience-fixture", "music-retention-fixture")) {
            MusicLibraryPreferences(context, profile).apply { saveFilter("songs"); saveSort("library") }
        }
    }
    private fun flipVisible() = compose.onAllNodesWithContentDescription("More").fetchSemanticsNodes().isNotEmpty()
    private fun chooseFilter(label: String) {
        if (flipVisible()) {
            compose.onNodeWithContentDescription("More").performClick()
            compose.onNode(hasText(label) and hasClickAction()).performScrollTo().performClick()
            return
        }
        feed().performScrollToIndex(0)
        compose.onNode(hasScrollAction() and SemanticsMatcher.keyIsDefined(
            androidx.compose.ui.semantics.SemanticsProperties.HorizontalScrollAxisRange))
            .performScrollToNode(hasText(label))
        compose.onNode(hasText(label) and hasClickAction()).performClick()
    }
    private fun show(layout: AppLayout? = AppLayout.Phone, forceFlip: Boolean = false) {
        val api = NativeApiClient(connectionFactory = { Response(it, calls) })
        compose.setContent {
            AnthologyTheme(layout = layout ?: currentAppLayout()) {
                CompositionLocalProvider(LocalFlip provides (forceFlip || LocalFlip.current)) {
                    MediaScreen("music", "music-experience-fixture", api, {})
                }
            }
        }
        if (flipVisible()) {
            compose.waitUntilAtLeastOneExists(hasText("Favorite song"),10000)
            compose.onNodeWithText("Favorite song").assertIsDisplayed().assertIsFocused()
            return
        }
        // Other layouts can place the first song below the header.
        compose.waitUntil(10000) {
            runCatching { feed().performScrollToNode(hasText("Favorite song")); true }.getOrDefault(false)
        }
        feed().performScrollToIndex(0)
    }
    private fun feed() = compose.onNode(hasScrollAction() and !hasAnyAncestor(hasScrollAction()))
    private fun capture(name: String) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        Thread.sleep(250)
        val directory = File(instrumentation.targetContext.cacheDir, "media-captures").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { requireNotNull(instrumentation.uiAutomation.takeScreenshot()).compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    @Test fun browseSurvivesNavigationButResetsWithItsSessionOwner() {
        var visible by mutableStateOf(true)
        var memory by mutableStateOf(ScreenMemory())
        val api = NativeApiClient(connectionFactory = { Response(it, calls) })
        compose.setContent { AnthologyTheme(layout = AppLayout.Phone) {
            CompositionLocalProvider(LocalScreenMemory provides memory) {
                if (visible) MediaScreen("music", "music-retention-fixture", api, {})
            }
        } }
        compose.waitUntilAtLeastOneExists(hasText("Favorite song"), 10000)
        compose.onNodeWithText("Search music").performTextInput("night")
        compose.onNode(hasSetTextAction()).performImeAction()
        compose.waitUntilAtLeastOneExists(hasText("Search result"), 10000)
        compose.runOnIdle { visible = false }
        compose.waitForIdle()
        compose.runOnIdle { visible = true }
        compose.waitUntilAtLeastOneExists(hasText("Search result"), 10000)
        compose.onNode(hasSetTextAction()).assertTextContains("night")
        compose.runOnIdle { assertEquals(1, calls.count { it == "search" }) }
        compose.runOnIdle { memory = ScreenMemory() }
        compose.waitUntilAtLeastOneExists(hasText("Favorite song"), 10000)
        compose.onNodeWithText("Search result").assertDoesNotExist()
        compose.onNode(hasSetTextAction()).assert(SemanticsMatcher("New owner clears query") {
            it.config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text.isEmpty()
        })
    }

    /** Local fixture timings include test synchronization; not physical-device or network latency. */
    @Test fun repeatedLibrarySearchRecordsLocalJourneyTimings() {
        show()
        val samples = mutableListOf<Long>()
        repeat(5) {
            val field = compose.onNode(hasSetTextAction())
            field.performTextClearance()
            field.performTextInput("night")
            val start = android.os.SystemClock.elapsedRealtime()
            field.performImeAction()
            compose.waitUntilAtLeastOneExists(hasText("Search result"), 10000)
            samples.add(android.os.SystemClock.elapsedRealtime() - start)
            compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.waitUntilAtLeastOneExists(hasText("Favorite song"), 10000)
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val memory = android.os.Debug.MemoryInfo().also { android.os.Debug.getMemoryInfo(it) }
        File(context.cacheDir, "music-journey-metrics.json").writeText(JSONObject()
            .put("scope", "synthetic debug instrumentation; includes synchronization; no network or battery claim")
            .put("searchReadyMs", JSONArray(samples)).put("pssKb", memory.totalPss).toString())
        assertEquals(5, calls.count { it == "search" })
    }

    @Test fun librarySearchQueriesOnlineAndReturnsToSavedContent() {
        show()
        compose.onNodeWithText("Your library").assertDoesNotExist()
        compose.onNodeWithText("Library", substring = false).assertDoesNotExist()
        compose.onNodeWithText("Explore", substring = false).assertDoesNotExist()
        compose.onNodeWithText("Search music").performTextInput("night")
        compose.onNode(hasText("Search") and hasClickAction()).assertDoesNotExist()
        compose.onNode(hasSetTextAction()).performImeAction()
        compose.waitUntilAtLeastOneExists(hasText("Search result"), 10000)
        assertTrue(calls.contains("search"))
        assertFalse(calls.contains("home"))
        compose.onNodeWithText("Back to saved music").assertDoesNotExist()
        compose.onNodeWithText("Back to library").assertDoesNotExist()
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        chooseFilter("Albums")
        feed().performScrollToNode(hasText("Night collection"))
        compose.onNodeWithText("Night collection").assertIsDisplayed().performClick()
        compose.waitUntilAtLeastOneExists(hasText("Collection song"), 10000)
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        feed().performScrollToNode(hasText("Night collection"))
        compose.onNodeWithText("Night collection").assertIsDisplayed()
    }
    private fun directionalSearch(layout: AppLayout) {
        show(layout)
        val flip = flipVisible()
        if (flip) {
            compose.onNodeWithText("Favorite song").assertIsDisplayed().assertIsFocused()
            compose.onNodeWithContentDescription("Search music").assertIsDisplayed().performClick()
            compose.onNodeWithContentDescription("Submit search").assertIsNotEnabled()
            capture("search")
        }
        val search = compose.onNodeWithText("Search music")
        search.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus) { it() }
        search.performKeyInput { pressKey(androidx.compose.ui.input.key.Key.Enter) }
        compose.runOnIdle { assertFalse(calls.contains("search")) }
        search.performTextInput("night")
        if (flip) compose.onNodeWithContentDescription("Submit search").assertIsEnabled()
        compose.onNode(hasText("Search") and hasClickAction()).assertDoesNotExist()
        search.performKeyInput { pressKey(androidx.compose.ui.input.key.Key.Enter) }
        compose.waitUntilAtLeastOneExists(hasText("Search result"), 10000)
        if (flip) {
            compose.onNodeWithText("Music").assertIsSelected().assertTextContains("night")
            compose.onNodeWithText("Search result").assertIsDisplayed().assertIsFocused()
            capture("result")
        }
        compose.runOnIdle { assertEquals(1, calls.count { it == "search" }) }
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("Favorite song").assertExists()
        if (flip) {
            compose.onNodeWithText("Favorite song").assertIsDisplayed().assertIsFocused()
            capture("back")
        }
    }
    @Test fun compactSearchSubmitsWithHardwareEnter() = directionalSearch(AppLayout.Compact)
    @Test fun flipLeftOpensLibrarySearchAndEmptyResultsCanBeEdited() {
        show(AppLayout.Compact, forceFlip = true)
        compose.onNodeWithText("Favorite song").performKeyInput {
            pressKey(androidx.compose.ui.input.key.Key.DirectionLeft)
        }
        compose.onNodeWithText("Search library").performScrollTo().performClick()
        // Directional fields are read-only until Select starts editing.
        val field = compose.onNodeWithText("Search library")
        field.assertIsFocused().performKeyInput { pressKey(androidx.compose.ui.input.key.Key.DirectionCenter) }
        compose.onNode(hasSetTextAction()).performTextInput("missing")
        field.performKeyInput { pressKey(androidx.compose.ui.input.key.Key.DirectionCenter) }
        val find = compose.onNodeWithContentDescription("Submit search")
        find.assertIsEnabled().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus) { it() }
        find.assertIsFocused().performKeyInput { pressKey(androidx.compose.ui.input.key.Key.DirectionCenter) }
        compose.waitUntilAtLeastOneExists(hasText("Edit search"), 10000)
        capture("empty-search")
        compose.onNodeWithText("No matches in your library.").assertIsDisplayed()
        compose.onNodeWithText("Edit search").performClick()
        field.assertIsFocused().assertTextContains("missing")
        compose.onNodeWithText("Back").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        // Let the editor and its Back handler leave composition before navigating out of results.
        compose.onNodeWithText("Edit search").assertIsDisplayed()
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("Favorite song").assertIsFocused()
        compose.runOnIdle { assertFalse(calls.contains("search")) }
    }
    @Test fun tvSearchSubmitsWithHardwareEnter() = directionalSearch(AppLayout.Tv)
    @Test fun playlistCreationAppearsOnlyInSavedPlaylists() {
        show()
        compose.onNodeWithText("New playlist").assertDoesNotExist()
        compose.onNodeWithText("Open liked songs").assertDoesNotExist()
        compose.onNodeWithText("Make this library yours").assertDoesNotExist()
        chooseFilter("Playlists")
        compose.onNodeWithText("New playlist").assertIsDisplayed()
        chooseFilter("Artists")
        compose.onNodeWithText("New playlist").assertDoesNotExist()
        chooseFilter("Liked")
        compose.onNode(hasText("Liked") and hasClickAction()).assertExists()
    }
    @Test fun libraryStartsWithSavedContentAndFiltersLocally() {
        show()
        feed().performScrollToNode(hasText("Favorite song"))
        compose.onNodeWithText("Favorite song").assertIsDisplayed()
        capture("music-library")
        chooseFilter("Albums")
        feed().performScrollToNode(hasText("Night collection"))
        compose.onNodeWithText("Night collection").assertIsDisplayed()
        compose.onNodeWithText("My mix").assertDoesNotExist()
        assertFalse(calls.contains("browse"))
    }
    @Test fun compactLibraryRemainsScrollable() {
        show(AppLayout.Compact)
        feed().performScrollToNode(hasText("Favorite song"))
        compose.onNodeWithText("Favorite song").assertIsDisplayed()
        capture("music-personal-compact")
    }
    @Test fun flipPlaybackViewportAndDirectionalNavigation() {
        val songs = (0..9).map { requireNotNull(MediaDocuments.entry(item("AUDQUEUE00$it", "Track ${it+1}"))) }
        var opened by mutableStateOf("")
        var actions by mutableStateOf("")
        var moreOpened = false
        compose.setContent {
            AnthologyTheme(layout = AppLayout.Compact) {
                androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.navigationBarsPadding()) {
                    FlipNavigation("music", "Liked", "Search music", {}) { moreOpened = true }
                    androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.weight(1f)) {
                        FlipRows(songs, androidx.compose.foundation.lazy.rememberLazyListState(), rememberFocusMemory("fixture"),
                            "songs", true, { opened = it.id }, { actions = it.id }, more = { moreOpened = true }) {}
                    }
                    FlipPlayback("Now playing", true, {}, {}, progress = .35f)
                }
            }
        }
        val first = compose.onNodeWithText("Track 1")
        first.assertIsDisplayed().assertIsFocused()
        val last = if (compose.activity.resources.configuration.fontScale > 1.15f) 3 else 4
        val bounds = compose.onNodeWithText("Track $last").fetchSemanticsNode().boundsInRoot
        assertTrue(bounds.height >= 46 * compose.activity.resources.displayMetrics.density)
        assertTrue(bounds.bottom <= compose.onNodeWithText("Now playing").fetchSemanticsNode().boundsInRoot.top)
        capture("playback")
        first.performKeyInput { pressKey(androidx.compose.ui.input.key.Key.DirectionDown) }
        val second = compose.onNodeWithText("Track 2")
        compose.runOnIdle {
            assertFalse(requireNotNull(compose.activity.window.decorView.rootWindowInsets).isVisible(android.view.WindowInsets.Type.ime()))
        }
        second.assertIsFocused().performKeyInput { pressKey(androidx.compose.ui.input.key.Key.Enter) }
        compose.runOnIdle { assertEquals(songs[1].id, opened) }
        second.performKeyInput { pressKey(androidx.compose.ui.input.key.Key.DirectionRight) }
        compose.runOnIdle { assertEquals(songs[1].id, actions); actions = "" }
        second.performKeyInput {
            keyDown(androidx.compose.ui.input.key.Key.DirectionCenter)
            advanceEventTime(850)
            keyUp(androidx.compose.ui.input.key.Key.DirectionCenter)
        }
        compose.runOnIdle { assertEquals(songs[1].id, actions); assertFalse(moreOpened) }
        second.performKeyInput { pressKey(androidx.compose.ui.input.key.Key.DirectionLeft) }
        compose.runOnIdle { assertTrue(moreOpened) }
    }
    @Test fun adaptiveGalleryUsesWindowLayout() {
        show(null)
        feed().performScrollToNode(hasText("Favorite song"))
        compose.onNodeWithText("Favorite song").assertIsDisplayed()
        val name = InstrumentationRegistry.getArguments().getString("capture_name") ?: "adaptive"
        capture("music-$name-initial-library")
        chooseFilter("Playlists")
        feed().performScrollToNode(hasText("My mix"))
        compose.onNodeWithText("My mix").assertIsDisplayed()
        capture("music-$name-library")
    }
    @Test fun personalLibraryNormalizesWithoutTruncatingContent() {
        val library = library()
        assertEquals(listOf("MPREalbum01"), musicLibraryItems(library, "albums").map { it.id })
        assertTrue(musicLibraryItems(library, "playlists").single().source.optBoolean("localPlaylist"))
        assertEquals("artist", musicLibraryItems(library, "artists").single().type)
        assertTrue(musicLibraryItems(null, "all").isEmpty())
        library.put("likes", JSONArray((0..600).map { item("song$it", "Song $it") }))
        assertEquals(601, musicLibraryItems(library, "songs").size)
    }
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
    private class Response(url: URL, private val calls: MutableList<String>) : HttpsURLConnection(url) {
        private val output = ByteArrayOutputStream()
        override fun getOutputStream() = output
        override fun getResponseCode() = 200
        override fun getContentType() = "application/json"
        override fun getContentLengthLong() = -1L
        override fun getInputStream(): java.io.InputStream {
            val action = runCatching { JSONObject(output.toString()).optString("action") }.getOrDefault("")
            calls.add(action)
            val data = when (action) {
                "home", "discovery" -> throw AssertionError("Android Music must not request Discovery")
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
