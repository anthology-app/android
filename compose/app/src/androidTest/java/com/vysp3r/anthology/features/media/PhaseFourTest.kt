package com.vysp3r.anthology.features.media

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.*
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.features.settings.PlaybackPreferenceSettings
import com.vysp3r.anthology.security.MediaPreferencesMigration
import com.vysp3r.anthology.ui.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@OptIn(ExperimentalTestApi::class)
class PhaseFourTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val id = "VIDEOFOUR01"
    private fun video(title: String) = requireNotNull(MediaDocuments.entry(
        JSONObject().put("id", id).put("title", title).put("type", "video")))

    private fun capture(name: String) {
        compose.waitForIdle()
        val screen = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            File(instrumentation.targetContext.cacheDir, "phase4-$name.png").outputStream().use {
                check(screen.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { screen.recycle() }
    }

    @Test fun manualQueueReplayKeepsHistoryAndManifestAndPromotesUpcomingWithoutDuplication() {
        val input = JSONArray((0..4).map {
            JSONObject().put("id", "MUSICFOUR01").put("title", "Song $it").put("type", "song")
                .put("manifestKey", "copy-$it").put("entryId", "entry-$it")
        })
        val items = MediaDocuments.objects(MusicAutoplay.withOccurrences(input)).toMutableList()
        items[0].put("autoplayOrigin", items[1].getString("queueOccurrence"))
        items[4].put("queueSource", "autoplay")
        val keys = items.map { it.getString("queueOccurrence") }
        items.musicPlayNext(2, 0)
        assertTrue(MusicAutoplay.suggested(items[0]))
        assertFalse(MusicAutoplay.suggested(items[3]))
        assertEquals("copy-0", items[3].getString("manifestKey"))
        assertEquals("entry-0", items[3].getString("entryId"))
        assertEquals(keys, items.filterIndexed { i, _ -> i != 3 }.map { it.getString("queueOccurrence") })
        assertEquals(6, items.map { it.getString("queueOccurrence") }.distinct().size)
        items.musicPlayNext(2, 5)
        assertFalse(MusicAutoplay.suggested(items[3]))
        assertEquals(keys.last(), items[3].getString("queueOccurrence"))
        assertEquals(listOf(0,1,2,4,0,3), items.map { it.getString("title").last().digitToInt() })
    }

    @Test fun promptAndAutoPreserveMarkersRespectDurationAndUndoOverlapsOnce() {
        val prompt = SponsorSegment(1000, 2000, category = "intro")
        val model = VideoSegments(listOf(prompt, SponsorSegment(2000, 4000), SponsorSegment(3500, 5000),
            SponsorSegment(5500, 5800, category = "hook"), SponsorSegment(6200, 7100, 20000),
            SponsorSegment(7500, 7500, highlight = true)), mapOf("intro" to SponsorMode.Prompt, "sponsor" to SponsorMode.Auto))
        assertNull(model.update(1000, 8000, 0, true))
        assertEquals(listOf(1000L, 2000L, 3500L, 7500L), model.markers)
        assertEquals(7500L, model.highlight!!)
        assertEquals(prompt, model.prompt)
        assertNull(model.accept(prompt, 2100, 100))
        assertEquals(2000L, model.accept(prompt, 1200, 100)!!)
        assertNull(model.update(2000, 8000, 200, false))
        assertEquals(5000L, model.update(2100, 8000, 300, true)!!)
        val skip = model.undo!!
        assertEquals(2100L, model.undoSkip(skip, 400)!!)
        assertNull(model.undoSkip(skip, 401))
        assertNull(model.update(2100, 8000, 500, true))
        assertNull(model.update(4600, 8000, 3000, true))
        assertNull(model.update(5550, 8000, 4000, true))
        assertNull(model.update(6300, 8000, 5000, true))
        assertEquals(5000L, model.update(2500, 8000, 6000, true)!!)
        assertNull(model.undoSkip(model.undo!!, 19000))
    }

    @Test fun sourceErrorsUseLocalLabelsOnly() {
        fun failure(code: Int, status: Int) = PlaybackException("https://private.example/secret", VideoHttpFailure(status), code)
        assertTrue(videoFailureReason(failure(2004, 403), false).startsWith("Source expired"))
        assertTrue(videoFailureReason(failure(2004, 403), true).startsWith("Saved copy"))
        assertTrue(videoFailureReason(PlaybackException("secret", null, 4003), false).startsWith("Unsupported"))
        assertEquals("Connection interrupted.", videoFailureReason(PlaybackException("secret", null, 2001), false))
    }

    @Test fun temporaryOriginalIsPerItemAndCannotOverrideAnExplicitCopy() = OfflineDecoderTest().fixture(compose.activity) { context, _, owner, _ ->
        val item = video("Canonical")
        val copy = video("Local").also { it.source.put("manifestKey", "saved") }
        NativeSecurity.prefs(context).edit().putBoolean("dearrow-titles-$owner", true).commit()
        val calls = AtomicInteger()
        compose.setContent {
            CompositionLocalProvider(LocalContext provides context, LocalBrandingLookup provides {
                calls.incrementAndGet()
                VideoBranding("Community")
            }) {
                AnthologyTheme {
                    CommunityPresentation(owner, false) {
                        Column {
                            Text(communityTitle(item))
                            Text(communityTitle(copy))
                            originalVideoAction(item)?.let { FocusAction(it.label, it.invoke) }
                            check(originalVideoAction(copy) == null)
                        }
                    }
                }
            }
        }
        compose.waitUntilAtLeastOneExists(hasText("Community"), 5000)
        compose.onNodeWithText("Show original").performClick()
        compose.onNodeWithText("Canonical").assertExists()
        compose.onNodeWithText("Local").assertExists()
        assertEquals(1, calls.get())
        compose.onNodeWithText("Use DeArrow").performClick()
        compose.waitUntilAtLeastOneExists(hasText("Community"), 5000)
        assertEquals("Canonical", item.source.getString("title"))
    }

    @Test fun categoryChoicesPreserveLegacyOptInAndSupportAllOff() = OfflineDecoderTest().fixture(compose.activity) { context, _, owner, _ ->
        assertFalse(PlaybackPreferences.sponsorBlock(context, owner))
        NativeSecurity.prefs(context).edit().putBoolean("sponsorblock-$owner", true).commit()
        compose.setContent {
            CompositionLocalProvider(LocalContext provides context) {
                AnthologyTheme { Column(Modifier.verticalScroll(rememberScrollState())) { PlaybackPreferenceSettings {} } }
            }
        }
        fun click(label: String) {
            compose.waitUntilAtLeastOneExists(hasText(label), 5000)
            compose.onNodeWithText(label).performScrollTo().performClick()
        }
        click("SponsorBlock categories")
        click("Sponsors · Auto")
        click("Off")
        assertTrue(PlaybackPreferences.sponsorCategories(context, owner).isEmpty())
        click("Intros · Off")
        click("Prompt")
        assertEquals(SponsorMode.Prompt, PlaybackPreferences.sponsorMode(context, owner, "intro"))
        assertEquals(setOf("intro"), PlaybackPreferences.sponsorCategories(context, owner))
        click("Intros · Prompt")
        click("Auto")
        assertEquals(SponsorMode.Auto, PlaybackPreferences.sponsorMode(context, owner, "intro"))
    }

    @Test fun suggestionOffersActionsWithoutReplacingThePlayingCopy() = OfflineDecoderTest().fixture(compose.activity) { context, store, owner, device ->
        OfflineDecoderTest().seed(store, owner, device, id, "18", "muxed.mp4", "video")
        val current = video("Current")
        val next = requireNotNull(MediaDocuments.entry(JSONObject().put("id", "VIDEOFOUR02")
            .put("title", "Suggestion").put("type", "video")))
        var selected: MediaEntry? = null
        compose.runOnUiThread {
            NativeVideoSession.open(context, owner, current, listOf(current), device,
                NativeApiClient(connectionFactory = { error("Unexpected request") }),
                MediaDownloads(context, owner, device, "video"), paused = true)
            NativeVideoSession.updateSuggestion(owner, id, listOf(next), null)
        }
        compose.setContent {
            CompositionLocalProvider(LocalContext provides context) {
                AnthologyTheme { Column(Modifier.verticalScroll(rememberScrollState())) {
                    VideoUpNext(owner) { selected = it }
                } }
            }
        }
        compose.onNodeWithContentDescription("Actions for Suggestion").performScrollTo().performClick()
        compose.runOnIdle {
            assertSame(next, selected)
            assertSame(current, NativeVideoSession.itemFor(owner))
            assertEquals(1, NativeVideoSession.queueFor(owner).size)
            assertFalse(NativeVideoSession.player!!.playWhenReady)
        }
    }

    @Test fun compactAndWideWatchReplayAndReload() = OfflineDecoderTest().fixture(compose.activity) { context, store, owner, device ->
        val flip = InstrumentationRegistry.getArguments().getString("flip") == "true"
        val manifest = OfflineDecoderTest().seed(store, owner, device, id, "18", "muxed.mp4", "video")
        fun copy(title: String) = video(title).also { it.source.put("manifestKey", manifest) }
        val past = copy("Past")
        val current = copy("Current")
        val later = copy("Later")
        val api = NativeApiClient(connectionFactory = { error("Unexpected network request") })
        compose.runOnUiThread {
            NativeVideoSession.open(context, owner, current, listOf(past, current, later), device, api,
                MediaDownloads(context, owner, device, "video"), paused = true, position = 1200)
        }
        compose.setContent {
            CompositionLocalProvider(LocalContext provides context) {
                AnthologyTheme(layout = if (flip) AppLayout.Compact else AppLayout.Tablet) {
                    CompositionLocalProvider(LocalFlip provides flip) {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            NativeVideoPlayer(owner, onActions = {})
                        }
                    }
                }
            }
        }
        fun ready() = compose.waitUntil(12000) {
            var prepared = false
            instrumentation.runOnMainSync { prepared = NativeVideoSession.player?.playbackState == Player.STATE_READY }
            prepared
        }
        ready()
        fun settings() {
            val button = compose.onNodeWithContentDescription("Playback settings")
            button.assertIsDisplayed()
            if (flip) button.performSemanticsAction(SemanticsActions.RequestFocus) { it() }
                .performKeyInput { pressKey(Key.DirectionCenter) }
            else button.performClick()
        }
        if (flip) compose.onNodeWithContentDescription("Play video").assertIsDisplayed()
        capture("watch")
        settings()
        compose.onNodeWithText("Playback diagnostics").performScrollTo().performClick()
        compose.onNodeWithText("Selected download").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Frames · ", substring = true).assertExists()
        capture("diagnostics")
        compose.onNodeWithText("Reload picture and sound").performScrollTo().performClick()
        ready()
        compose.runOnIdle {
            assertFalse(NativeVideoSession.player!!.playWhenReady)
            assertTrue(NativeVideoSession.player!!.currentPosition >= 1100)
        }
        settings()
        compose.onNodeWithText("Up next").performScrollTo().performClick()
        compose.onAllNodes(hasScrollToIndexAction()).onLast().performScrollToIndex(0)
        compose.onNodeWithContentDescription("Actions for Past").performScrollTo().performClick()
        compose.onNodeWithText("Play next").performScrollTo().performClick()
        compose.runOnIdle {
            val session = NativeVideoSession
            val order = session.queueFor(owner)
            assertEquals(listOf("Past", "Current", "Past", "Later"), order.map { it.title })
            assertEquals(1, session.queueIndexFor(owner))
            assertEquals(4, order.map { it.videoQueueKey }.distinct().size)
            assertEquals(manifest, order[2].source.getString("manifestKey"))
            session.playNextQueued(owner, 3, order[3], 1)
            assertTrue(runCatching { session.playNextQueued(owner, 3, order[3], 1) }.isFailure)
            val saved = MediaPreferencesMigration.normalizeQueue(session.memorySnapshot(owner)!!, false)!!
            val restored = restoreOrder(saved, false, true, listOf(past))!!
            assertEquals(session.queueFor(owner).map { it.videoQueueKey }, restored.tracks.map { it.videoQueueKey })
            assertEquals(1, restored.selected)
        }
        capture("queue")
    }
}
