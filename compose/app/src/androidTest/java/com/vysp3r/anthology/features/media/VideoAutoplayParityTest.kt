package com.vysp3r.anthology.features.media

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.Player
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.LocalMediaStreams
import com.vysp3r.anthology.ManagedMediaStore
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.local.LocalLibrary
import com.vysp3r.anthology.ui.AnthologyTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.URL
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

/** Real natural queue completion against synthetic API/media responses. No provider requests. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class VideoAutoplayParityTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val first = "AUTOFIX0001"
    private val second = "AUTOFIX0002"
    private val recommended = "AUTOFIX0003"
    private val disliked = "AUTOFIX0004"
    private val hidden = "AUTOFIX0005"
    private val selected = "AUTOFIX0006"
    private fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)
    private fun item(id: String) = MediaDocuments.entry(JSONObject().put("id", id).put("type", "video")
        .put("title", "Synthetic autoplay $id").put("durationSeconds", 4))!!
    private fun await(message: String, condition: () -> Boolean) {
        val deadline = android.os.SystemClock.elapsedRealtime() + 20000
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            var ready = false; main { ready = condition() }
            if (ready) return
            Thread.sleep(40)
        }
        fail("$message; player error=${NativeVideoSession.error}")
    }

    private class SyntheticApi(bytes: ByteArray, private val related: (String) -> List<JSONObject> = { emptyList() }) {
        val formatRequests = ConcurrentLinkedQueue<String>()
        val relatedRequests = ConcurrentLinkedQueue<String>()
        private val mediaAddress = LocalMediaStreams.manifest(bytes)
        private val mediaBytes = bytes.size
        val api = NativeApiClient(connectionFactory = { address -> object : HttpsURLConnection(address) {
            private val request = ByteArrayOutputStream()
            override fun getOutputStream() = request
            override fun getResponseCode() = 200
            override fun getInputStream() = response(JSONObject(request.toString("UTF-8"))).toString().byteInputStream()
            override fun disconnect() = Unit
            override fun usingProxy() = false
            override fun connect() = Unit
            override fun getCipherSuite() = "synthetic"
            override fun getLocalCertificates(): Array<java.security.cert.Certificate>? = null
            override fun getServerCertificates(): Array<java.security.cert.Certificate> = emptyArray()
        } })
        private fun response(body: JSONObject): JSONObject {
            val id = body.optString("mediaId")
            return when (body.getString("action")) {
                "formats" -> {
                    formatRequests += id
                    JSONObject().put("isLive", false).put("item", JSONObject().put("id", id).put("type", "video")
                        .put("title", "Synthetic autoplay $id").put("durationSeconds", 4))
                        .put("formats", JSONArray().put(JSONObject().put("itag", 18).put("formatId", "18")
                            .put("relay", mediaAddress).put("contentLength", mediaBytes).put("contentRevision", "autoplay-fixture-v1")
                            .put("hasAudio", true).put("hasVideo", true).put("mimeType", "video/mp4")
                            .put("codecs", "avc1.42C00A").put("height", 90).put("width", 160)))
                }
                "related" -> { relatedRequests += id; JSONObject().put("items", JSONArray(related(id))).put("complete", true) }
                "playback-progress" -> JSONObject().put("ok", true)
                else -> throw AssertionError("Unexpected synthetic operation: ${body.optString("action")}")
            }
        }
    }

    private fun fixture(test: (android.content.Context, ManagedMediaStore, String, String, ByteArray) -> Unit) {
        val bytes = instrumentation.context.assets.open("media/muxed.mp4").use { it.readBytes() }
        OfflineDecoderTest().fixture(compose.activity) { context, store, owner, device ->
            main { NativeVideoSession.stop() }
            compose.setContent { AnthologyTheme {
                NativeVideoSession.player?.let { VideoSurface(it, Modifier.fillMaxSize()) }
            } }
            test(context, store, owner, device, bytes)
        }
    }
    private fun open(context: android.content.Context, owner: String, device: String, api: SyntheticApi,
        entry: MediaEntry, queue: List<MediaEntry>, position: Long = 0L, paused: Boolean = false) {
        main {
            NativeVideoSession.open(context, owner, entry, queue, device, api.api, MediaDownloads(context, owner, device, "video"), paused, position)
            NativeVideoSession.player!!.volume = 0f
        }
        compose.waitForIdle()
    }

    @Test fun undecodableCopyFallsBackOnlyForAnImplicitSelection() = fixture { context, store, owner, device, bytes ->
        val api = SyntheticApi(bytes)
        // Authenticated bytes can pass open() and still fail extractor sniffing.
        val key = OfflineDecoderTest().seed(store, owner, device, first, "18", "ranges.json", "video")
        val explicit = item(first).copy(source = JSONObject(item(first).source.toString()).put("manifestKey", key))
        open(context, owner, device, api, explicit, listOf(explicit))
        await("Explicit corrupt copy should fail") { NativeVideoSession.error != null }
        main {
            assertTrue(NativeVideoSession.error!!.startsWith("Saved copy"))
            assertTrue(NativeVideoSession.diagnostics().none { key in it || first in it || "://" in it })
            NativeVideoSession.retry()
        }
        await("Explicit retry should stay local") { NativeVideoSession.error != null }
        assertTrue(api.formatRequests.isEmpty())
        val ordinary = item(first)
        open(context, owner, device, api, ordinary, listOf(ordinary))
        await("Expected stream or metered choice") {
            NativeVideoSession.player?.isPlaying == true || NativeVideoSession.retryLabel.startsWith("Stream")
        }
        main { if (NativeVideoSession.retryLabel.startsWith("Stream")) NativeVideoSession.retry() }
        await("Implicit copy did not switch to the synthetic stream") { NativeVideoSession.player?.isPlaying == true }
        assertEquals(listOf(first), api.formatRequests.toList())
    }

    @Test fun disabledAutoplayLetsTheExplicitQueueCompleteInOrderWithoutRelatedRequests() = fixture { context, _, owner, device, bytes ->
        NativeSecurity.prefs(context).edit().putBoolean("compose-video-autoplay-$owner", false).commit()
        val upstream = SyntheticApi(bytes)
        val queue = listOf(item(first), item(second))
        open(context, owner, device, upstream, queue[0], queue)
        await("First explicit video did not play") { NativeVideoSession.itemFor(owner)?.id == first && NativeVideoSession.player?.isPlaying == true }
        await("Second explicit video did not follow naturally") { NativeVideoSession.itemFor(owner)?.id == second && NativeVideoSession.player?.isPlaying == true }
        await("Disabled autoplay did not leave the completed queue at its end") { NativeVideoSession.player?.playbackState == Player.STATE_ENDED }
        main {
            assertEquals(listOf(first, second), NativeVideoSession.queueFor(owner).map { it.id })
            assertEquals(1, NativeVideoSession.queueIndexFor(owner))
        }
        assertEquals(listOf(first, second), upstream.formatRequests.toList())
        assertTrue(upstream.relatedRequests.isEmpty())
    }

    @Test fun repeatAndOfflineDownloadsNeverFetchRecommendationAutoplay() = fixture { context, store, owner, device, bytes ->
        NativeSecurity.prefs(context).edit().putBoolean("compose-video-autoplay-$owner", true).commit()
        val upstream = SyntheticApi(bytes)
        val queue = listOf(item(first), item(second))
        open(context, owner, device, upstream, queue[1], queue, position = 3500, paused = true)
        main { NativeVideoSession.cycleRepeat(); NativeVideoSession.player!!.play() } // Repeat all.
        await("Repeat all did not wrap to the first explicit video") { NativeVideoSession.itemFor(owner)?.id == first && NativeVideoSession.player?.isPlaying == true }
        assertTrue(upstream.relatedRequests.isEmpty())
        main { NativeVideoSession.cycleRepeat(); NativeVideoSession.player!!.seekTo(3500) } // Repeat one.
        await("Repeat one did not prepare the same explicit video again") { upstream.formatRequests.count { it == first } >= 2 && NativeVideoSession.player?.isPlaying == true }
        assertTrue(upstream.relatedRequests.isEmpty())
        main { NativeVideoSession.stop() }
        val key = OfflineDecoderTest().seed(store, owner, device, first, "18", "muxed.mp4", "video")
        val downloaded = item(first).copy(source = JSONObject(item(first).source.toString()).put("manifestKey", key))
        open(context, owner, device, upstream, downloaded, listOf(downloaded), position = 3500)
        await("Downloaded video did not naturally complete") { !NativeVideoSession.preparing && NativeVideoSession.player?.playbackState == Player.STATE_ENDED }
        assertTrue("Local playback must never request related videos", upstream.relatedRequests.isEmpty())
    }

    @Test fun naturalQueueDrainSelectsOneRecommendationWithoutCreatingABacklogAfterApplyingFeedback() = fixture { context, _, owner, device, bytes ->
        NativeSecurity.prefs(context).edit().putBoolean("compose-video-autoplay-$owner", true).commit()
        val hiddenCreator = "UCautoplayhidden000001"
        LocalLibrary(context).use { library ->
            library.action("video", JSONObject().put("action", "signal").put("kind", "dislike").put("subjectId", disliked).put("item", item(disliked).source))
            library.action("video", JSONObject().put("action", "hide-creator").put("creatorId", hiddenCreator)
                .put("item", JSONObject().put("id", hiddenCreator).put("type", "channel").put("title", "Synthetic hidden channel")))
        }
        val upstream = SyntheticApi(bytes) { seed -> if (seed != second) emptyList() else listOf(
            item(first).source, item(second).source, item(disliked).source,
            JSONObject(item(hidden).source.toString()).put("channelId", hiddenCreator),
            item(recommended).source, JSONObject(item(recommended).source.toString()),
            JSONObject(item(selected).source.toString()).put("available", false)) }
        val queue = listOf(item(first), item(second))
        open(context, owner, device, upstream, queue[0], queue, position = 3500)
        await("Natural queue drain did not start its recommendation") { NativeVideoSession.itemFor(owner)?.id == recommended && NativeVideoSession.player?.isPlaying == true }
        main {
            NativeVideoSession.player!!.pause()
            assertEquals(listOf(recommended), NativeVideoSession.queueFor(owner).map { it.id })
            assertEquals(0, NativeVideoSession.queueIndexFor(owner))
        }
        assertEquals(listOf(first, second, recommended), upstream.formatRequests.toList())
        assertEquals(listOf(second), upstream.relatedRequests.toList())
        main { NativeVideoSession.player!!.seekTo(3500); NativeVideoSession.player!!.play() }
        await("Recommendation did not finish its one bounded empty lookup") {
            NativeVideoSession.player?.playbackState == Player.STATE_ENDED && upstream.relatedRequests.count { it == recommended } == 1
        }
        main { NativeVideoSession.next(natural = true); NativeVideoSession.next(natural = true) }
        assertEquals("Repeated end notifications must not retry the same seed", 1, upstream.relatedRequests.count { it == recommended })
    }

    @Test fun turningAutoplayOffDuringCountdownKeepsTheCompletedExplicitQueue() = fixture { context, _, owner, device, bytes ->
        NativeSecurity.prefs(context).edit().putBoolean("compose-video-autoplay-$owner", true).commit()
        val upstream = SyntheticApi(bytes) { listOf(item(recommended).source) }
        open(context, owner, device, upstream, item(first), listOf(item(first)), position = 3500)
        await("Natural completion did not present a cancellable countdown") { NativeVideoSession.autoplayCountdown > 0 }
        main {
            assertEquals(listOf(first), NativeVideoSession.queueFor(owner).map { it.id })
            assertEquals(recommended, NativeVideoSession.suggestion?.id)
            NativeVideoSession.setAutoplay(owner, false)
            assertEquals(0, NativeVideoSession.autoplayCountdown)
        }
        val deadline = android.os.SystemClock.elapsedRealtime() + 5500
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            main {
                assertEquals(first, NativeVideoSession.itemFor(owner)?.id)
                assertEquals(listOf(first), NativeVideoSession.queueFor(owner).map { it.id })
                assertEquals(0, NativeVideoSession.autoplayCountdown)
            }
            Thread.sleep(50)
        }
        assertEquals(listOf(first), upstream.formatRequests.toList())
        assertEquals(listOf(first), upstream.relatedRequests.toList())
    }

    @Test fun playNextTakesPriorityOverExistingQueueAndSuggestionsAtNaturalCompletion() = fixture { context, _, owner, device, bytes ->
        NativeSecurity.prefs(context).edit().putBoolean("compose-video-autoplay-$owner", true).commit()
        val upstream = SyntheticApi(bytes) { listOf(item(recommended).source) }
        open(context, owner, device, upstream, item(first), listOf(item(first), item(selected)), paused = true)
        await("Explicit queue did not prepare") { NativeVideoSession.player?.playbackState == Player.STATE_READY }
        main {
            NativeVideoSession.enqueue(item(second), next = true)
            assertEquals(listOf(first, second, selected), NativeVideoSession.queueFor(owner).map { it.id })
            NativeVideoSession.player!!.seekTo(3500)
            NativeVideoSession.player!!.play()
        }
        await("Play next did not win the natural transition") { NativeVideoSession.itemFor(owner)?.id == second && NativeVideoSession.player?.isPlaying == true }
        main { NativeVideoSession.player!!.pause() }
        assertEquals(listOf(first, second), upstream.formatRequests.toList())
        assertTrue("Explicit items must play before any recommendation lookup", upstream.relatedRequests.isEmpty())
    }

    @Test fun addingExplicitVideoDuringCountdownStartsItAndCancelsTheRecommendation() = fixture { context, _, owner, device, bytes ->
        NativeSecurity.prefs(context).edit().putBoolean("compose-video-autoplay-$owner", true).commit()
        val upstream = SyntheticApi(bytes) { listOf(item(recommended).source) }
        open(context, owner, device, upstream, item(first), listOf(item(first)), position = 3500)
        await("Natural end did not start its recommendation countdown") { NativeVideoSession.autoplayCountdown > 0 }
        main { NativeVideoSession.enqueue(item(second), next = true) }
        await("An explicit enqueue left the player at its already-ended item") { NativeVideoSession.itemFor(owner)?.id == second && NativeVideoSession.player?.isPlaying == true }
        main {
            NativeVideoSession.player!!.pause()
            assertEquals(0, NativeVideoSession.autoplayCountdown)
            assertEquals(listOf(first, second), NativeVideoSession.queueFor(owner).map { it.id })
            assertEquals(1, NativeVideoSession.queueIndexFor(owner))
        }
        assertEquals(listOf(first, second), upstream.formatRequests.toList())
        assertEquals(listOf(first), upstream.relatedRequests.toList())
    }

    @Test fun manualSuggestionRemainsPlayableWhileAutoplayIsOffWithoutBecomingAQueueBacklog() = fixture { context, _, owner, device, bytes ->
        NativeSecurity.prefs(context).edit().putBoolean("compose-video-autoplay-$owner", false).commit()
        val upstream = SyntheticApi(bytes)
        open(context, owner, device, upstream, item(first), listOf(item(first)), paused = true)
        await("Explicit selection did not prepare") { NativeVideoSession.player?.playbackState == Player.STATE_READY }
        val library = LocalLibrary(context).use { it.bootstrap("video") }
        main {
            NativeVideoSession.updateSuggestion(owner, first, listOf(item(second), item(recommended)), library)
            assertEquals(second, NativeVideoSession.suggestion?.id)
            assertEquals(listOf(first), NativeVideoSession.queueFor(owner).map { it.id })
            assertEquals(0, NativeVideoSession.autoplayCountdown)
            NativeVideoSession.playSuggestion(owner, second)
        }
        await("Manual suggestion did not play while autoplay was off") { NativeVideoSession.itemFor(owner)?.id == second && NativeVideoSession.player?.isPlaying == true }
        main {
            NativeVideoSession.player!!.pause()
            assertEquals(listOf(second), NativeVideoSession.queueFor(owner).map { it.id })
            assertEquals(0, NativeVideoSession.queueIndexFor(owner))
        }
        assertTrue(upstream.relatedRequests.isEmpty())
        assertEquals(listOf(first, second), upstream.formatRequests.toList())
    }

    @Test fun relatedResponseReleasedAfterAnExplicitSelectionCannotReplaceOrExtendTheNewQueue() = fixture { context, _, owner, device, bytes ->
        NativeSecurity.prefs(context).edit().putBoolean("compose-video-autoplay-$owner", true).commit()
        val started = CountDownLatch(1); val release = CountDownLatch(1); val returned = CountDownLatch(1)
        val upstream = SyntheticApi(bytes) {
            started.countDown()
            try {
                check(release.await(10, TimeUnit.SECONDS)) { "Synthetic related response was not released" }
                listOf(item(recommended).source)
            } finally { returned.countDown() }
        }
        try {
            open(context, owner, device, upstream, item(first), listOf(item(first)), position = 3500)
            assertTrue("Natural completion did not start the delayed recommendation", started.await(10, TimeUnit.SECONDS))
            open(context, owner, device, upstream, item(selected), listOf(item(selected)), paused = true)
            await("Explicit replacement video did not prepare") { NativeVideoSession.itemFor(owner)?.id == selected && NativeVideoSession.player?.playbackState == Player.STATE_READY }
            release.countDown()
            assertTrue("Synthetic response did not finish", returned.await(5, TimeUnit.SECONDS))
            val deadline = android.os.SystemClock.elapsedRealtime() + 750
            while (android.os.SystemClock.elapsedRealtime() < deadline) {
                main {
                    assertEquals(listOf(selected), NativeVideoSession.queueFor(owner).map { it.id })
                    assertEquals(selected, NativeVideoSession.itemFor(owner)?.id)
                    assertFalse(NativeVideoSession.player!!.playWhenReady)
                }
                Thread.sleep(25)
            }
            assertEquals(listOf(first), upstream.relatedRequests.toList())
        } finally { release.countDown(); returned.await(5, TimeUnit.SECONDS) }
    }
}
