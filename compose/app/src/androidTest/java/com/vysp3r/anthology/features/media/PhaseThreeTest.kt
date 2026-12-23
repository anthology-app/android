package com.vysp3r.anthology.features.media

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.ui.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@OptIn(ExperimentalTestApi::class)
class PhaseThreeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val songs = (1..4).map { n ->
        requireNotNull(MediaDocuments.entry(JSONObject().put("id", "MIXTRACK00$n").put("title", "Track $n").put("type", "song")))
    }

    @Test fun thirdCardUsesShelfOrderAndShuffleKeepsMembership() {
        var order = emptyList<MediaEntry>()
        var selected = -1
        compose.setContent { AnthologyTheme {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                DiscoveryShelves(listOf(DiscoveryShelf("favorites", "Favorites mix", songs)), { fail() }, {},
                    onPlay = { items, index -> order = items; selected = index }) { _, _ -> }
            }
        } }
        compose.onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToIndex(2)
        compose.onNodeWithText("Track 3").performScrollTo().performClick()
        assertEquals(2, selected)
        assertEquals(songs, order)
        assertEquals(songs.last(), order[selected + 1])
        compose.onNodeWithText("Shuffle").performScrollTo().performClick()
        assertEquals(0, selected)
        assertEquals(songs.toSet(), order.toSet())
        compose.onNodeWithText("Play").performScrollTo().performClick()
        assertEquals(songs, order)
    }

    @Test fun cachedDiscoverySurvivesLossAndReconnectBypassesFailedRefreshDelay() = runBlocking {
        val attempts = AtomicInteger()
        val service = DiscoveryService(NativeApiClient(connectionFactory = {
            attempts.incrementAndGet()
            throw IOException("Synthetic unavailable provider")
        }), "music")
        val library = JSONObject().put("recommendationCandidates", JSONArray(songs.map { it.source }))
            .put("dislikes", JSONArray().put(JSONObject().put("subjectId", songs.last().id)))
        val cached = service.feed(library, offline = true)
        assertEquals(songs.take(3).map { it.id }.toSet(), cached.first().items.map { it.id }.toSet())
        assertEquals(0, attempts.get())
        service.feed(library)
        val first = attempts.get()
        assertTrue(first > 0)
        service.feed(library, offline = true, refresh = true)
        assertEquals(first, attempts.get())
        service.feed(library)
        assertEquals(2 * first, attempts.get())
        assertEquals(listOf(songs[2], songs[0], songs[1]), radioOrder(songs[2], songs + songs, library))
    }

    @Test fun disconnectedLibraryKeepsLocalActionsAndFilterOnReconnect() {
        OfflineDecoderTest().fixture(compose.activity) { context, store, profile, device ->
            store.use {
                NativeSecurity.prefs(context).edit().putString("youtube-music-device-id", device).commit()
                if (InstrumentationRegistry.getArguments().getString("airplane") == "true")
                    assertFalse(com.vysp3r.anthology.security.OfflineContent.connected(context))
                val api = NativeApiClient(context)
                val memory = ScreenMemory()
                val flip = compose.activity.resources.configuration.screenWidthDp <= 300
                var online by mutableStateOf(false)
                var visible by mutableStateOf(true)
                compose.setContent { if (visible) CompositionLocalProvider(LocalContext provides context, LocalScreenMemory provides memory) {
                    AnthologyTheme(layout = if (flip) AppLayout.Compact else AppLayout.Phone) {
                        CompositionLocalProvider(LocalFlip provides flip) {
                            MediaScreen("music", profile, api, {}, networkAvailable = online, onDownloads = {})
                        }
                    }
                } }
                compose.waitUntilAtLeastOneExists(hasText("Open downloads"), 12000)
                compose.onNodeWithText("Find songs").assertDoesNotExist()
                compose.onNodeWithText("Import library").assertExists()
                compose.onNodeWithText("Create playlist").performScrollTo().assertIsEnabled()
                compose.waitForIdle()
                val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                try {
                    File(instrumentation.targetContext.cacheDir, "phase3.png").outputStream().use {
                        screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                    }
                } finally { screenshot.recycle() }
                compose.onNodeWithText("Create playlist").performClick()
                if (flip) {
                    val name = hasText("Name") and hasAnyAncestor(isDialog())
                    compose.waitUntilAtLeastOneExists(name, 5000)
                    compose.onNode(name).performSemanticsAction(SemanticsActions.RequestFocus) { it() }
                        .performKeyInput { pressKey(Key.DirectionCenter) }
                }
                compose.waitUntilAtLeastOneExists(hasSetTextAction() and hasAnyAncestor(isDialog()), 5000)
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput("Offline sample")
                if (flip) compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performKeyInput { pressKey(Key.Enter) }
                compose.onNode(hasText("Create") and hasAnyAncestor(isDialog())).performScrollTo().performClick()
                compose.waitUntil(10000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
                val state = memory.value(MediaBrowseState.Key) { error("Missing retained screen") }
                val before = compose.runOnIdle { state.libraryFilter.also { online = true } }
                compose.runOnIdle { assertEquals(before, state.libraryFilter); visible = false }
                compose.waitForIdle()
                assertTrue(runBlocking { MediaRepository(api, "music").bootstrap() }.toString().contains("Offline sample"))
            }
        }
    }
}
