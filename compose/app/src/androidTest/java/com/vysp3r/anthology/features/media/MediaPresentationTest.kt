package com.vysp3r.anthology.features.media

import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.MainActivity
import com.vysp3r.anthology.ManagedMediaStore
import com.vysp3r.anthology.MusicPlaybackService
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.ui.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

@androidx.media3.common.util.UnstableApi
@OptIn(ExperimentalTestApi::class)
class MediaPresentationTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test fun tvWatchDetailsScrollWithoutMovingPlaybackControls() {
        var stops = 0
        compose.setContent { AnthologyTheme(layout = AppLayout.Tv) {
            Box(Modifier.requiredSize(960.dp, 480.dp)) {
                TvWatchLayout(player = {
                    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) { Text("Video surface") }
                    FocusAction("Fullscreen", {})
                    FocusAction("Stop playback", { stops++ })
                }, details = {
                    repeat(30) { FocusAction("Related video $it", {}) }
                })
            }
        } }
        val before = compose.onNodeWithText("Stop playback").assertIsDisplayed().getUnclippedBoundsInRoot()
        compose.onNodeWithText("Related video 29").performScrollTo().assertIsDisplayed()
        assertEquals(before, compose.onNodeWithText("Stop playback").assertIsDisplayed().getUnclippedBoundsInRoot())
        compose.onNodeWithText("Stop playback").performClick()
        compose.runOnIdle { assertEquals(1, stops) }
    }

    @Test fun artistCardsShowOneNameAndKeepAccessibleActions() {
        val artist = requireNotNull(MediaDocuments.entry(JSONObject().put("id", "UCartistfixture")
            .put("type", "artist").put("title", "Artist fixture").put("artist", "Artist fixture")))
        var opens = 0
        var menus = 0
        compose.setContent { AnthologyTheme(layout = AppLayout.Phone) {
            Surface {
                MusicCollectionCard(artist, true, Modifier.width(200.dp), { opens++ }, { menus++ }) {
                    Box(Modifier.fillMaxWidth().aspectRatio(1f))
                }
            }
        } }
        compose.onAllNodesWithText("Artist fixture", useUnmergedTree = true).assertCountEquals(1)
        compose.onNodeWithText("Artist fixture").assertHasClickAction().performClick()
        compose.onNodeWithText("Artist fixture").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnLongClick) { it() }
        compose.runOnIdle { assertEquals(1, opens); assertEquals(1, menus) }
        // 160dp portrait + one natural-height name and padding; actions share the card.
        val bounds = compose.onNodeWithText("Artist fixture").getUnclippedBoundsInRoot()
        assertTrue((bounds.bottom - bounds.top).value < 225f)
        capture("music-artist-single-name")
    }

    @Test fun iconOptionsExposeStateAndWrapWithoutClipping() {
        val repeat = mutableStateOf("off")
        val video = mutableStateOf(false)
        var shuffles = 0
        compose.setContent { AnthologyTheme {
            Box(Modifier.width(240.dp)) {
                MusicPlaybackOptions(repeat.value, video.value, true,
                    { video.value = !video.value }, { shuffles++ }, { repeat.value = "one" })
            }
        } }
        compose.onNodeWithContentDescription("Music video").performClick()
            .assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "On"))
        compose.onNodeWithContentDescription("Repeat").performClick()
            .assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "One song"))
        compose.onNodeWithContentDescription("Shuffle upcoming").performClick()
        compose.onNodeWithContentDescription("Volume").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, shuffles) }
        for (label in listOf("Music video", "Shuffle upcoming", "Repeat")) {
            val bounds = compose.onNodeWithContentDescription(label).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue(bounds.left.value >= 0 && bounds.right.value <= 240)
            assertTrue((bounds.right - bounds.left).value >= 48 && (bounds.bottom - bounds.top).value >= 48)
        }
    }

    @Test fun floatingPlayerStaysVisibleAndCommandsDoNotExpandIt() {
        val commands = mutableListOf<String>()
        var expansions = 0
        val value = mutableStateOf(snapshot(true))
        compose.setContent { AnthologyTheme(layout = AppLayout.Phone) {
            AppScreen("Music", scrollContent = false, actions = {
                FloatingMusicPlayer(value.value, { expansions++ }, { commands.add(it) }) { Text("♪") }
                MediaNavigation("library") {}
            }) {
                LazyColumn { items((1..60).toList()) { Text("Song $it", Modifier.height(60.dp)) } }
            }
        } }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Song 60"))
        compose.onNodeWithContentDescription("Pause").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("Next track").performClick()
        compose.runOnIdle { assertEquals(listOf("pause", "next"), commands); assertEquals(0, expansions); value.value = snapshot(false) }
        compose.onNodeWithContentDescription("Play").assertIsDisplayed()
        compose.onNodeWithText("Night drive").performClick()
        compose.runOnIdle { assertEquals(1, expansions); assertEquals(2, commands.size) }
        capture("music-floating-phone")
    }

    @Test fun compactFloatingPlayerKeepsPrimaryControlsVisible() {
        compose.setContent { AnthologyTheme(layout = AppLayout.Compact) {
            Box(Modifier.width(240.dp).height(264.dp)) {
                AppScreen("Music", scrollContent = false, actions = {
                    FloatingMusicPlayer(snapshot(false), {}, {}) {}
                    MediaNavigation("library") {}
                }) { Text("Saved songs") }
            }
        } }
        compose.onNodeWithContentDescription("Play").assertIsDisplayed()
        compose.onNodeWithContentDescription("Next track").assertDoesNotExist()
        compose.onNodeWithText("Night drive").assertIsDisplayed()
        capture("music-floating-compact")
    }

    @Test fun musicHasNoBottomNavigation() {
        compose.setContent { AnthologyTheme(layout = AppLayout.Tv) { MediaNavigation("library") {} } }
        for (label in listOf("Library", "Search", "Explore", "Discovery")) compose.onNodeWithText(label).assertDoesNotExist()
    }

    @Test fun youtubeNavigationStartsOnSubscriptionsWithoutHomeOrQueueTabs() {
        compose.setContent { AnthologyTheme(layout = AppLayout.Phone) {
            var selected by remember { mutableStateOf("subscriptions") }
            MediaNavigation(selected, music = false) { selected = it }
        } }
        compose.onNodeWithText("Subscriptions").assertIsSelected()
        compose.onNodeWithText("Search").performClick().assertIsSelected()
        compose.onNodeWithText("Library").performClick().assertIsSelected()
        compose.onNodeWithText("Explore").assertDoesNotExist()
        compose.onNodeWithText("Discovery").assertDoesNotExist()
        compose.onNodeWithText("Home").assertDoesNotExist()
        compose.onNodeWithText("Up next").assertDoesNotExist()
    }

    @Test fun watchDialogRestoresSystemBarContrastAfterFullscreen() {
        val fullscreen = mutableStateOf(false)
        val mode = mutableStateOf(AppearanceMode.Light)
        var window: android.view.Window? = null
        compose.setContent { AnthologyTheme(AppearancePreferences(mode = mode.value)) {
            PlayerDialog(onDismissRequest = {}, fullscreen = fullscreen.value) {
                val view = androidx.compose.ui.platform.LocalView.current
                SideEffect { window = (view.parent as androidx.compose.ui.window.DialogWindowProvider).window }
                if (!fullscreen.value) AppScreen("Now watching") { Text("Video fixture") }
            }
        } }
        fun checkBars(light: Boolean) = compose.runOnIdle {
            val dialog = requireNotNull(window)
            val bars = androidx.core.view.WindowCompat.getInsetsController(dialog, dialog.decorView)
            assertEquals(light, bars.isAppearanceLightStatusBars)
            assertEquals(light, bars.isAppearanceLightNavigationBars)
        }
        checkBars(true)
        compose.runOnIdle { fullscreen.value = true }
        checkBars(false)
        compose.runOnIdle { fullscreen.value = false }
        checkBars(true)
        compose.runOnIdle { mode.value = AppearanceMode.Dark }
        checkBars(false)
    }

    @Test fun fullscreenPlayerSystemBarsFollowAppTheme() {
        val mode = mutableStateOf(AppearanceMode.Light)
        var playerWindow: android.view.Window? = null
        compose.setContent { AnthologyTheme(AppearancePreferences(mode = mode.value)) {
            MusicPlayerSheet(snapshot(false), false, {}, {}, {}, queueContent = {}) {
                val view = androidx.compose.ui.platform.LocalView.current
                SideEffect { playerWindow = (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window }
                Text("Themed player")
            }
        } }
        compose.waitUntil(5000) { playerWindow != null }
        compose.runOnIdle {
            val window = requireNotNull(playerWindow)
            val bars = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
            assertTrue(bars.isAppearanceLightStatusBars)
            assertTrue(bars.isAppearanceLightNavigationBars)
            mode.value = AppearanceMode.Dark
        }
        compose.runOnIdle {
            val window = requireNotNull(playerWindow)
            val bars = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
            assertFalse(bars.isAppearanceLightStatusBars)
            assertFalse(bars.isAppearanceLightNavigationBars)
        }
    }

    @Test fun musicQueueIsInsidePlayerAndBackReturnsToControls() {
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
        val expanded = mutableStateOf(false)
        var dismissed = false
        val args = InstrumentationRegistry.getArguments()
        val layout = AppLayout.valueOf(args.getString("queue_layout") ?: "Phone")
        val queue = (0..29).map { index -> requireNotNull(MediaDocuments.entry(JSONObject()
            .put("id", "AUDQUEUE${index.toString().padStart(3, '0')}")
            .put("title", if (index == 0) "Queued song fixture" else "Later song $index with a longer title that wraps naturally")
            .put("author", "An artist with a long name · Album edition").put("type", "song"))) }
        val artworkApi = NativeApiClient(connectionFactory = { throw AssertionError("Queue fixture cannot access the network") })
        var selectedQueueIndex = -1
        var actionQueueIndex = -1
        compose.setContent { AnthologyTheme(AppearancePreferences(mode = AppearanceMode.valueOf(args.getString("appearance") ?: "Light"),
            textScale = args.getString("text_scale") ?: "normal"), layout = layout) {
            MusicPlayerSheet(snapshot(false), expanded.value, { expanded.value = it }, { dismissed = true }, {},
                queueContent = {
                    FocusAction("Autoplay", {}, checked = false, trailingContent = { Switch(false, null) })
                    PlaybackQueueList(queue, 0, Modifier.weight(1f), { selectedQueueIndex = it }, { actionQueueIndex = it }) { item ->
                        MediaArtwork(item, "queue-fixture", "music", artworkApi, true, Modifier.size(48.dp))
                    }
                }) { Text("Player controls fixture") }
        } }
        // Dialog attachment/window focus can follow Compose idleness on API36/TV.
        try { compose.waitUntil(5000) { compose.onNode(hasContentDescription("Up next", substring = true) and hasClickAction()).isDisplayed() } }
        catch (failure: Throwable) {
            capture("queue-unavailable")
            val directory = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "media-captures")
            File(directory, "queue-semantics.txt").writeText(compose.onAllNodes(isRoot()).onLast().printToString())
            if (android.os.Build.VERSION.SDK_INT >= 29) compose.runOnIdle {
                File(directory, "queue-windows.txt").writeText(android.view.inspector.WindowInspector.getGlobalWindowViews().joinToString("\n") { view ->
                    val xy = IntArray(2); view.getLocationOnScreen(xy)
                    val frame = android.graphics.Rect(); view.getWindowVisibleDisplayFrame(frame)
                    "${view.javaClass.name}: ${view.width}x${view.height} at ${xy.toList()}, visible=$frame, insets=${view.rootWindowInsets}, params=${view.layoutParams}"
                })
            }
            throw failure
        }
        compose.onNode(hasContentDescription("Up next", substring = true) and hasClickAction()).assertIsDisplayed().performClick()
        compose.onNodeWithText("Queued song fixture").assertIsDisplayed()
        compose.onNodeWithText("Player controls fixture").assertDoesNotExist()
        if (layout == AppLayout.Compact) compose.onNodeWithContentDescription("Play").assertDoesNotExist()
        else compose.onNodeWithContentDescription("Play").assertIsDisplayed()
        capture("music-queue-${args.getString("queue_layout") ?: "Phone"}")
        val queueList = compose.onNode(hasScrollToIndexAction())
        queueList.performScrollToIndex(queue.lastIndex)
        compose.onNodeWithText(queue.last().title).assertIsDisplayed().performClick()
        compose.onNodeWithText(queue.last().title).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnLongClick) { it() }
        compose.runOnIdle {
            assertEquals(queue.lastIndex, selectedQueueIndex)
            assertEquals(queue.lastIndex, actionQueueIndex)
        }
        if (layout != AppLayout.Compact) {
            val last = compose.onNode(hasText(queue.last().title) and hasClickAction()).getUnclippedBoundsInRoot()
            val footer = compose.onNodeWithContentDescription("Play").getUnclippedBoundsInRoot()
            assertTrue("Queue rows must stay above the fixed transport", last.bottom <= footer.top)
            compose.onNodeWithContentDescription("Next track").assertIsDisplayed()
        }
        val rootBounds = compose.onAllNodes(isRoot()).onLast().getUnclippedBoundsInRoot()
        val rootWidth = rootBounds.right - rootBounds.left
        compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().indices.forEach { index ->
            val node = compose.onAllNodes(hasClickAction())[index]
            if (node.isDisplayed()) {
                val bounds = node.getUnclippedBoundsInRoot()
                assertTrue("Queue control extends left", bounds.left.value >= -1)
                assertTrue("Queue control extends right", bounds.right.value <= rootWidth.value + 1)
            }
        }
        compose.onNode(hasText("Back") or hasContentDescription("Back")).performClick()
        compose.onNodeWithText("Player controls fixture").assertIsDisplayed()
        compose.runOnIdle { assertFalse(dismissed); assertFalse(expanded.value) }
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.runOnIdle { assertTrue(dismissed) }
    }

    @Test fun watchQueueExpandsBelowPlayerAndDispatchesOccurrenceIndex() {
        val songs = (0..2).map { index -> requireNotNull(MediaDocuments.entry(JSONObject()
            .put("id", "UIVIDEO000${index + 1}").put("title", "Queued video $index").put("type", "video"))) }
        var selected = -1
        var actions = -1
        compose.setContent { AnthologyTheme(layout = AppLayout.Phone) {
            Column { Text("Watch player fixture")
                WatchQueue(songs, 0, { selected = it }, { actions = it }) {}
            }
        } }
        compose.onNodeWithText("Queued video 1").assertDoesNotExist()
        compose.onNodeWithText("Queue · 1 / 3").performClick()
        compose.onNodeWithText("Watch player fixture").assertIsDisplayed()
        compose.onNodeWithText("Queued video 1").performClick()
        compose.onNodeWithContentDescription("Actions for Queued video 2").performClick()
        compose.runOnIdle { assertEquals(1, selected); assertEquals(2, actions) }
        capture("youtube-watch-queue")
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("Queued video 1").assertDoesNotExist()
    }

    // The test transport also handles on-device operations. Fail on provider requests.
    private fun localOnlyApi(): NativeApiClient {
        fun handler(body: JSONObject): JSONObject {
            assertTrue(body.optString("action") in setOf("library-pins", "playback-progress"))
            return JSONObject().put("items", JSONArray())
        }
        return NativeApiClient(connectionFactory = { url ->
            object : javax.net.ssl.HttpsURLConnection(url) {
                private val sent = java.io.ByteArrayOutputStream()
                private val response by lazy { handler(JSONObject(sent.toString("UTF-8"))).toString().toByteArray() }
                override fun getResponseCode() = 200
                override fun getOutputStream() = sent
                override fun getInputStream() = response.inputStream()
                override fun getContentLengthLong() = response.size.toLong()
                override fun connect() {}
                override fun disconnect() {}
                override fun usingProxy() = false
                override fun getCipherSuite() = "synthetic"
                override fun getLocalCertificates(): Array<java.security.cert.Certificate>? = null
                override fun getServerCertificates(): Array<java.security.cert.Certificate> = emptyArray()
            }
        })
    }

    @Test fun musicPlayerIsScopedToMusicAndReusesPausedServiceOnReturn() {
        val context = compose.activity
        val prefs = NativeSecurity.prefs(context)
        val previous = prefs.all.toMap()
        val profile = "presentation-${UUID.randomUUID()}"
        val device = "fixture-device-0001"
        val store = ManagedMediaStore(context)
        var key: String? = null
        val ready = mutableStateOf(false)
        val owner = mutableStateOf(profile)
        val api = localOnlyApi()
        compose.setContent { AnthologyTheme(layout = AppLayout.Phone) {
            if (ready.value) {
                    var music by remember { mutableStateOf(true) }
                    var expand by remember { mutableStateOf(false) }
                    if (music) MediaScreen("music", owner.value, api, onBack = { music = false }, offlineReadOnly = true,
                        initialMusicExpanded = expand, onMusicExpandedConsumed = { expand = false })
                    else AppScreen("Anthology Home") { FocusAction("Open Music", { music = true }) }
            } else Text("Preparing fixture")
        } }
        try {
            compose.runOnIdle {
                NativeSecurity.saveGrant(context, JSONObject().put("profileId", profile).put("musicOwner", profile).put("videoOwner", profile))
                prefs.edit().putString("youtube-music-device-id", device).apply()
            }
            key = OfflineDecoderTest().seed(store, profile, device, "AUDQUEUE001", "140", "audio.m4a", "audio")
            compose.runOnIdle { context.startService(Intent(context, MusicPlaybackService::class.java)) }
            compose.waitUntil(5000) { MusicPlaybackService.instance != null }
            compose.runOnIdle {
                MusicPlaybackService.instance!!.load(JSONObject().put("deviceId", device).put("index", 0).put("background", true)
                    .put("localOnly", true).put("paused", true).put("items", snapshot(false).getJSONArray("items")
                        .put(JSONObject().put("id", "AUDQUEUE002").put("title", "Second track").put("type", "song").put("kind", "audio"))
                        .put(JSONObject().put("id", "AUDQUEUE003").put("title", "Later track").put("type", "song").put("kind", "audio"))))
            }
            compose.waitUntil(10000) { MusicPlaybackService.instance?.snapshot()?.optString("state") == "paused" }
            val service = MusicPlaybackService.instance
            compose.runOnIdle { ready.value = true }
            compose.onNodeWithText("Night drive").assertIsDisplayed().performClick()
            compose.onNodeWithContentDescription("Playback position").assertIsDisplayed()
            compose.onAllNodesWithContentDescription("Play").onLast().assertIsDisplayed()
            capture("music-now-playing")
            compose.onNode(hasContentDescription("Up next", substring = true) and hasClickAction()).assertIsDisplayed().performClick()
            compose.onAllNodes(hasText("Up next") and SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Heading)).onFirst().assertIsDisplayed()
            compose.onNode(hasText("Night drive") and isSelected()).performClick()
            compose.runOnIdle { assertSame(service, MusicPlaybackService.instance); assertFalse(service!!.snapshot().getBoolean("playWhenReady")) }
            compose.onNodeWithContentDescription("Actions for Later track").performScrollTo().performClick()
            compose.onNodeWithText("Move earlier").performScrollTo().performClick()
            compose.runOnIdle {
                assertEquals("AUDQUEUE003", service!!.snapshot().getJSONArray("items").getJSONObject(1).getString("id"))
                assertFalse(service.snapshot().getBoolean("playWhenReady"))
            }
            compose.onNodeWithContentDescription("Actions for Later track").performScrollTo().performClick()
            compose.onNodeWithText("Remove from queue").performScrollTo().performClick()
            compose.runOnIdle {
                assertEquals(2, service!!.snapshot().getJSONArray("items").length())
                assertEquals("AUDQUEUE001", service.snapshot().getJSONObject("item").getString("id"))
                assertFalse(service.snapshot().getBoolean("playWhenReady"))
            }
            capture("music-live-queue")
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            compose.onNodeWithContentDescription("Playback position").assertIsDisplayed()
            compose.runOnIdle { assertSame(service, MusicPlaybackService.instance); assertFalse(service!!.snapshot().getBoolean("playWhenReady")) }
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            compose.onNodeWithContentDescription("Playback position").assertDoesNotExist()
            compose.onNodeWithText("Library").assertDoesNotExist()
            compose.onNodeWithText("Your library").assertDoesNotExist()
            compose.onNodeWithText("Night drive").assertIsDisplayed()
            capture("music-library")
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            compose.onNodeWithText("Anthology Home").assertIsDisplayed()
            compose.onNodeWithText("Night drive").assertDoesNotExist()
            compose.onNodeWithContentDescription("Play").assertDoesNotExist()
            compose.runOnIdle { assertSame(service, MusicPlaybackService.instance); assertFalse(service!!.snapshot().getBoolean("playWhenReady")) }
            compose.onNodeWithText("Open Music").performClick()
            compose.onNodeWithText("Night drive").assertIsDisplayed().performClick()
            compose.onNodeWithContentDescription("Playback position").assertIsDisplayed()
            compose.runOnIdle { assertSame(service, MusicPlaybackService.instance); assertFalse(service!!.snapshot().getBoolean("playWhenReady")) }
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            compose.waitUntilDoesNotExist(hasContentDescription("Playback position"), 5000)
            compose.onNodeWithContentDescription("Back").performClick()
            compose.waitUntilAtLeastOneExists(hasText("Anthology Home"), 5000)
            compose.onNodeWithText("Anthology Home").assertIsDisplayed()
            compose.runOnIdle { owner.value = "another-profile" }
            compose.onNodeWithText("Night drive").assertDoesNotExist()
        } finally {
            compose.runOnUiThread {
                context.setContent { }
                NativeMusicCoordinator.detach()
                MusicPlaybackService.instance?.stopPlayback()
            }
            key?.let { store.operation("remove", JSONObject().put("profileId", profile).put("deviceId", device).put("key", it).put("confirmation", "REMOVE DOWNLOAD")) }
            prefs.edit().clear().apply {
                previous.forEach { (name, value) -> when (value) {
                    is String -> putString(name, value); is Boolean -> putBoolean(name, value)
                    is Int -> putInt(name, value); is Long -> putLong(name, value); is Float -> putFloat(name, value)
                    is Set<*> -> putStringSet(name, value.filterIsInstance<String>().toSet())
                } }
            }.commit()
        }
    }

    @Test fun videoSelectionFromScrolledFeedKeepsWatchOwnerOnBackAndReopen() {
        val context = compose.activity
        val prefs = NativeSecurity.prefs(context)
        val previous = prefs.all.toMap()
        val profile = "watch-${UUID.randomUUID()}"
        val device = "fixture-device-0001"
        val store = ManagedMediaStore(context)
        val keys = mutableListOf<String>()
        try {
            NativeSecurity.saveGrant(context, JSONObject().put("profileId", profile).put("musicOwner", profile).put("videoOwner", profile))
            prefs.edit().putString("youtube-device-id", device).putBoolean("compose-video-autoplay-$profile", true)
                .putFloat("compose-video-volume-$profile", 0f).apply()
            (1..3).forEach { keys.add(OfflineDecoderTest().seed(store, profile, device, "UIVIDEO000$it", "18", "muxed.mp4", "video")) }
            val api = localOnlyApi()
            val showingVideo = mutableStateOf(true)
            compose.setContent { AnthologyTheme(layout = AppLayout.Phone) {
                if (showingVideo.value) MediaScreen("video", profile, api, {}, offlineReadOnly = true)
                else Text("Outside Videos")
            } }
            compose.waitUntilAtLeastOneExists(hasText("Synthetic decoder fixture"), 5000)
            compose.onNode(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(
                androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange)).performScrollToIndex(3)
            compose.onAllNodes(hasText("Synthetic decoder fixture") and hasClickAction()).onLast().performClick()
            // Dialog windows attach asynchronously on the TV system image.
            compose.waitUntil(5000) { compose.onNodeWithText("Now watching").isDisplayed() }
            compose.onNodeWithText("Now watching").assertIsDisplayed()
            compose.waitUntil(10000) {
                var ready = false
                InstrumentationRegistry.getInstrumentation().runOnMainSync {
                    assertNull(NativeVideoSession.error)
                    ready = NativeVideoSession.player?.playbackState == androidx.media3.common.Player.STATE_READY
                }
                ready
            }
            val engine = NativeVideoSession.player
            val selected = NativeVideoSession.activeItem?.id
            compose.runOnIdle {
                assertEquals(listOf(selected), NativeVideoSession.queueFor(profile).map { it.id })
                // Old device preferences must not silently mute playback or enable related autoplay.
                assertEquals(1f, engine!!.volume)
                NativeVideoSession.next(natural = true)
                assertEquals(selected, NativeVideoSession.activeItem?.id)
            }
            compose.onNodeWithText("Video actions").assertDoesNotExist()
            compose.onNodeWithContentDescription("Video actions").assertExists()
            compose.onNodeWithContentDescription("Volume").assertDoesNotExist()
            compose.onNodeWithContentDescription("Autoplay").assertDoesNotExist()
            compose.onNodeWithContentDescription("Shuffle upcoming").assertDoesNotExist()
            compose.runOnIdle { engine!!.pause() }
            capture("youtube-watch")
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            compose.onNodeWithText("Now watching").assertDoesNotExist()
            compose.runOnIdle { showingVideo.value = false }
            compose.onNodeWithText("Outside Videos").assertIsDisplayed()
            compose.runOnIdle { showingVideo.value = true }
            compose.waitUntilAtLeastOneExists(hasText("Synthetic decoder fixture"), 5000)
            compose.onNodeWithText("Now watching").assertDoesNotExist()
            compose.runOnIdle { assertSame(engine, NativeVideoSession.player); assertFalse(engine!!.playWhenReady) }
            compose.onNode(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(
                androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange)).performScrollToIndex(3)
            compose.onAllNodes(hasText("Synthetic decoder fixture") and hasClickAction()).onLast().performClick()
            // Dialog windows attach asynchronously on the TV system image.
            compose.waitUntil(5000) { compose.onNodeWithText("Now watching").isDisplayed() }
            compose.onNodeWithText("Now watching").assertIsDisplayed()
            compose.runOnIdle {
                assertSame(engine, NativeVideoSession.player)
                assertEquals(selected, NativeVideoSession.activeItem?.id)
                // Explicit selection resumes the retained player. Passive return above stays paused.
                assertTrue(engine!!.playWhenReady)
                engine.pause()
            }
            compose.runOnIdle {
                com.vysp3r.anthology.security.MediaPreferencesMigration.saveQueue(context, profile, "video",
                    JSONObject().put("items", JSONArray(NativeVideoSession.queueFor(profile).map { it.source }))
                        .put("index", NativeVideoSession.queueIndexFor(profile)).put("position", 0))
                assertNotNull(com.vysp3r.anthology.security.MediaPreferencesMigration.savedQueue(context, profile, "video"))
                showingVideo.value = false
            }
            compose.onNodeWithText("Outside Videos").assertIsDisplayed()
            compose.runOnIdle { NativeVideoSession.stop(); showingVideo.value = true }
            compose.waitUntilAtLeastOneExists(hasText("Synthetic decoder fixture"), 5000)
            try { compose.waitUntil(5000) {
                var restored = false
                InstrumentationRegistry.getInstrumentation().runOnMainSync { restored = NativeVideoSession.itemFor(profile)?.id == selected }
                restored
            } } catch (failure: Throwable) {
                capture("youtube-restoration-failure")
                throw AssertionError(compose.onRoot().printToString(), failure)
            }
            compose.onNodeWithText("Now watching").assertDoesNotExist()
            compose.runOnIdle {
                assertEquals(selected, NativeVideoSession.itemFor(profile)?.id)
                assertFalse(requireNotNull(NativeVideoSession.player).playWhenReady)
            }
        } finally {
            compose.runOnUiThread { compose.activity.setContent { }; NativeVideoSession.stop() }
            keys.forEach { key -> store.operation("remove", JSONObject().put("profileId", profile).put("deviceId", device).put("key", key).put("confirmation", "REMOVE DOWNLOAD")) }
            prefs.edit().clear().apply {
                previous.forEach { (name, value) -> when (value) {
                    is String -> putString(name, value); is Boolean -> putBoolean(name, value)
                    is Int -> putInt(name, value); is Long -> putLong(name, value); is Float -> putFloat(name, value)
                    is Set<*> -> putStringSet(name, value.filterIsInstance<String>().toSet())
                } }
            }.commit()
        }
    }

    @Test fun mediaTimeIsReadableAndRejectsNonFiniteValues() {
        assertEquals("3:07", mediaTime(187.0))
        assertEquals("1:02:03", mediaTime(3723.0))
        assertEquals("0:00", mediaTime(Double.NaN))
        assertEquals("0:00", mediaTime(-1.0))
    }

    @Test fun swipeHandleStaysCenteredAndHeaderGesturesStillDismiss() {
        val layout = mutableStateOf(AppLayout.Phone)
        var dismissed = false
        compose.setContent { AnthologyTheme(layout = layout.value) {
            MusicPlayerSheet(snapshot(false), false, {}, { dismissed = true }, {}, onActions = {},
                queueContent = {}, content = { Text("Centered player fixture") })
        } }
        for (kind in listOf(AppLayout.Phone, AppLayout.Tablet, AppLayout.Compact)) {
            compose.runOnIdle { layout.value = kind; dismissed = false }
            val header = compose.onNodeWithTag("music-player-header")
            val bounds = header.getUnclippedBoundsInRoot()
            val handle = compose.onNodeWithTag("music-swipe-handle", useUnmergedTree = true).getUnclippedBoundsInRoot()
            assertEquals((bounds.left.value + bounds.right.value) / 2f, (handle.left.value + handle.right.value) / 2f, .5f)
            header.performTouchInput { swipe(androidx.compose.ui.geometry.Offset(centerX, 10f), androidx.compose.ui.geometry.Offset(centerX + 80f, 10f), 250) }
            compose.runOnIdle { assertFalse(dismissed) }
            header.performTouchInput { swipe(androidx.compose.ui.geometry.Offset(centerX, 10f), androidx.compose.ui.geometry.Offset(centerX, 35f), 250) }
            compose.runOnIdle { assertFalse(dismissed) }
            header.performTouchInput { swipe(androidx.compose.ui.geometry.Offset(centerX, 10f), androidx.compose.ui.geometry.Offset(centerX, 220f), 300) }
            compose.runOnIdle { assertTrue(dismissed) }
        }
    }

    @Test fun tvRemoteSeeksInTenSecondStepsWithoutChangingFocus() {
        val commands=mutableListOf<Double>()
        compose.setContent { AnthologyTheme(layout=AppLayout.Tv) {
            MusicPlayerControls(snapshot(false).put("position",20).put("duration",100)) { action, fields ->
                if(action=="seek") commands.add(fields.getDouble("position"))
            }
        } }
        val seek=compose.onNodeWithContentDescription("Playback position")
        seek.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus) { it() }
        seek.performKeyInput { pressKey(androidx.compose.ui.input.key.Key.DirectionRight) }
        seek.performKeyInput { pressKey(androidx.compose.ui.input.key.Key.DirectionLeft) }
        seek.assertIsFocused()
        compose.runOnIdle { assertEquals(listOf(30.0,10.0),commands) }
    }
    @Test fun tvExpandedMusicKeepsControlsAtNormalAndLargeText() {
        val scale = mutableFloatStateOf(1f)
        val expanded = mutableStateOf(false)
        val commands = mutableListOf<String>()
        compose.setContent { AnthologyTheme(layout = AppLayout.Tv) {
            val density = androidx.compose.ui.platform.LocalDensity.current
            CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides
                androidx.compose.ui.unit.Density(density.density, scale.floatValue)) {
                MusicPlayerSheet(snapshot(false), expanded.value, { expanded.value = it }, {}, {},
                    artwork = { Text("Album artwork", Modifier.size(240.dp)) },
                    controls = { MusicPlayerControls(snapshot(false)) { action, _ -> commands.add(action) } },
                    queueContent = { Text("TV queue") }) {
                    repeat(30) { FocusAction("TV player detail $it", {}) }
                }
            }
        } }
        for (fontScale in listOf(1f, 1.5f)) {
            compose.runOnIdle { scale.floatValue = fontScale }
            val before = compose.onNodeWithContentDescription("Play").assertIsDisplayed().getUnclippedBoundsInRoot()
            compose.onNodeWithText("TV player detail 29").performScrollTo().assertIsDisplayed()
            assertEquals(before, compose.onNodeWithContentDescription("Play").assertIsDisplayed().getUnclippedBoundsInRoot())
            compose.onNodeWithContentDescription("Playback position").assertIsDisplayed()
            compose.onNodeWithContentDescription("Play").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus) { it() }
            compose.onNodeWithContentDescription("Play").performKeyInput { pressKey(androidx.compose.ui.input.key.Key.DirectionCenter) }
            compose.onNodeWithText("Up next", substring = true).assertIsDisplayed().performClick()
            compose.onNodeWithText("TV queue").assertIsDisplayed()
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            compose.onNodeWithContentDescription("Play").assertIsDisplayed()
            capture("music-tv-player-${(fontScale * 100).toInt()}")
        }
        compose.runOnIdle { assertEquals(listOf("play", "play"), commands) }
    }

    @Test fun expandedPlayerPinsControlsAndExplainsPlaybackState() {
        val value = mutableStateOf(snapshot(false).put("state", "loading"))
        val expanded = mutableStateOf(false)
        val commands = mutableListOf<String>()
        compose.setContent { AnthologyTheme(layout = AppLayout.Phone) {
            MusicPlayerSheet(value.value, expanded.value, { expanded.value = it }, {}, {},
                controls = { MusicPlayerControls(value.value) { action, _ -> commands.add(action) } },
                queueContent = { Text("Queue fixture") }) {
                repeat(30) { Text("Player detail $it", Modifier.height(48.dp)) }
            }
        } }
        val before = compose.onNodeWithContentDescription("Play").assertIsDisplayed().getUnclippedBoundsInRoot()
        compose.onNodeWithText("Buffering…").assertIsDisplayed()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Player detail 29"))
        assertEquals(before, compose.onNodeWithContentDescription("Play").assertIsDisplayed().getUnclippedBoundsInRoot())
        compose.onNodeWithContentDescription("Playback position").assertIsDisplayed()
        compose.runOnIdle { value.value = snapshot(false).put("state", "error").put("error", "Connection failed").put("canRetry", true) }
        compose.onNodeWithText("Retry").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf("play"), commands) }
        compose.onNodeWithText("Up next", substring = true).performClick()
        compose.onNodeWithText("Queue fixture").assertIsDisplayed()
        compose.onNodeWithText("Now playing").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("Play").assertIsDisplayed()
        capture("music-pinned-controls")
    }

    @Test fun queueShortcutReturnsToActiveSongAfterScrolling() {
        val queue = (0..49).map { index -> requireNotNull(MediaDocuments.entry(JSONObject()
            .put("id", "AUDQUEUE${index.toString().padStart(3, '0')}").put("title", "Song $index").put("type", "song"))) }
        compose.setContent { AnthologyTheme(layout = AppLayout.Phone) {
            Box(Modifier.height(350.dp)) {
                PlaybackQueueList(queue, 10, onSelect = {}, onActions = {}, musicQueue = true, artwork = {})
            }
        } }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(49)
        compose.onNodeWithText("Song 49").assertIsDisplayed()
        compose.onNodeWithText("Jump to current song").performClick()
        compose.onNodeWithText("Song 10").assertIsDisplayed()
    }

    private fun snapshot(playing: Boolean): JSONObject {
        val item = JSONObject().put("id", "AUDQUEUE001").put("title", "Night drive").put("author", "Anthology Sessions").put("kind", "audio")
        return JSONObject().put("item", item).put("items", JSONArray().put(item)).put("index", 0).put("state", if (playing) "playing" else "paused")
            .put("playWhenReady", playing).put("position", 48).put("duration", 215)
    }
    private fun capture(name: String) {
        compose.waitForIdle()
        // Semantics can settle before SurfaceFlinger presents the matching frame.
        // Capture the platform window after a bounded render interval.
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        Thread.sleep(250)
        val bitmap = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        val directory = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "media-captures").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
