package com.vysp3r.anthology.features.media

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.LocalMediaStreams
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.PublicCommunity
import com.vysp3r.anthology.api.NativeApiClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** Synthetic playback/HTTP resources only. These checks do not establish live-provider access. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackParityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)
    private fun await(message: String, condition: () -> Boolean) {
        val deadline = android.os.SystemClock.elapsedRealtime() + 15000
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            var ready = false; main { ready = condition() }
            if (ready) return
            Thread.sleep(40)
        }
        fail(message)
    }
    private fun connection(address: URL, status: Int, content: ByteArray, headers: Map<String, String> = emptyMap()) = object : HttpsURLConnection(address) {
        override fun getResponseCode() = status
        override fun getHeaderField(name: String): String? = headers[name]
        override fun getInputStream() = content.inputStream()
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun connect() = Unit
        override fun getCipherSuite() = "synthetic"
        override fun getLocalCertificates(): Array<java.security.cert.Certificate>? = null
        override fun getServerCertificates(): Array<java.security.cert.Certificate> = emptyArray()
    }

    @Test fun adaptivePlaybackAcceptsUnknownLengthPlaylistsAndChecksRedirectsAndRanges() {
        val master = "https://manifest.googlevideo.com/api/manifest/hls_playlist/fixture"
        val redirected = "https://rr1.googlevideo.com/live/fixture.m3u8"
        val content = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\nsegment.ts\n".toByteArray()
        val requests = mutableListOf<URL>()
        val source = VideoRelaySource({ true }, adaptive = true, connectionFactory = { address ->
            requests += address
            if (address.toString() == master) connection(address, 302, byteArrayOf(), mapOf("Location" to redirected))
            else connection(address, 200, content)
        })
        try {
            assertEquals(content.size.toLong(), source.open(DataSpec(Uri.parse(master))))
            assertEquals(redirected, source.getUri().toString())
            assertEquals(2, requests.size)
            val bytes = ByteArray(content.size); assertEquals(content.size, source.read(bytes, 0, bytes.size)); assertArrayEquals(content, bytes)
            assertEquals(C.RESULT_END_OF_INPUT, source.read(bytes, 0, bytes.size))
        } finally { source.close() }
        val evil = VideoRelaySource({ true }, adaptive = true, connectionFactory = { address ->
            connection(address, 302, byteArrayOf(), mapOf("Location" to "https://private.invalid/stream"))
        })
        try { evil.open(DataSpec(Uri.parse(master))); fail("Accepted unapproved redirect") } catch (_: IllegalArgumentException) { } finally { evil.close() }
        val truncated = VideoRelaySource({ true }, adaptive = true, connectionFactory = { address ->
            connection(address, 206, byteArrayOf(1, 2), mapOf("Content-Range" to "bytes 0-3/4"))
        })
        try { truncated.open(DataSpec(Uri.parse(redirected))); fail("Accepted truncated adaptive range") } catch (_: IOException) { } finally { truncated.close() }
    }
    @Test fun expiredLiveRootRenewsOnceAndSessionRevocationStopsItsBytes() {
        val original = "https://manifest.googlevideo.com/api/manifest/hls_playlist/old"
        val renewed = "https://manifest.googlevideo.com/api/manifest/hls_playlist/new"
        var renewals = 0; var authorized = true
        val source = VideoRelaySource({ authorized }, renew = { renewals++; Uri.parse(renewed) }, adaptive = true,
            connectionFactory = { address -> connection(address, if (address.toString() == original) 403 else 200, "#EXTM3U".toByteArray()) })
        try {
            assertEquals(7L, source.open(DataSpec(Uri.parse(original))))
            assertEquals(1, renewals)
            authorized = false
            try { source.read(ByteArray(7), 0, 7); fail("Read after profile revocation") } catch (_: IOException) { }
        } finally { source.close() }
    }
    @Test fun manualWebVttRendersAndCaptionsOffDisablesTheTextTrack() {
        val context = instrumentation.targetContext
        val video = LocalMediaStreams.manifest(instrumentation.context.assets.open("media/muxed.mp4").use { it.readBytes() })
        val caption = LocalMediaStreams.manifest("WEBVTT\n\n00:00:00.000 --> 00:00:03.500\nSynthetic caption\n".toByteArray())
        var rendered = false; var player: ExoPlayer? = null
        try {
            main {
                player = ExoPlayer.Builder(context).setMediaSourceFactory(DefaultMediaSourceFactory(DataSource.Factory {
                    VideoRelaySource({ true }, connectionFactory = { error("Fixture captions must never use a network") })
                })).build().apply {
                    volume = 0f
                    addListener(object : Player.Listener {
                        override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) {
                            if (cueGroup.cues.any { it.text?.toString() == "Synthetic caption" }) rendered = true
                        }
                    })
                    setMediaItem(MediaItem.Builder().setUri(video).setMimeType(MimeTypes.VIDEO_MP4).setSubtitleConfigurations(listOf(
                        MediaItem.SubtitleConfiguration.Builder(Uri.parse(caption)).setMimeType(MimeTypes.TEXT_VTT).setLanguage("en")
                            .setLabel("English").setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build())).build())
                    prepare(); play()
                }
            }
            await("Manual caption was not rendered") { rendered }
            main { player!!.trackSelectionParameters = player!!.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build() }
            await("Captions off did not disable text selection") { player!!.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }.none { it.isSelected } }
        } finally { main { player?.release() } }
    }
    @Test fun selectingAnotherOccurrenceAndTimestampRetainsTheEngineAndReplacesExplicitQueue() = OfflineDecoderTest().fixture { context, store, profile, device ->
        val key = OfflineDecoderTest().seed(store, profile, device, "QUEUEFIX001", "18", "muxed.mp4", "video")
        fun item(occurrence: String) = MediaDocuments.entry(JSONObject().put("id", "QUEUEFIX001").put("type", "video")
            .put("title", "Synthetic occurrence").put("entryId", occurrence).put("manifestKey", key))!!
        val first = item("first"); val second = item("second")
        val api = NativeApiClient(connectionFactory = { error("Local queue must never use a network") })
        val downloads = MediaDownloads(context, profile, device, "video")
        main { NativeVideoSession.open(context, profile, first, listOf(first, second), device, api, downloads, paused = true) }
        await("Local video did not prepare") { NativeVideoSession.player?.playbackState == Player.STATE_READY }
        main {
            val retained = NativeVideoSession.player
            NativeVideoSession.open(context, profile, second, listOf(second, first), device, api, downloads, paused = true, position = 1500)
            assertSame(retained, NativeVideoSession.player)
            assertEquals(listOf("second", "first"), NativeVideoSession.queueFor(profile).map { it.occurrenceIdentity })
            assertEquals(0, NativeVideoSession.queueIndexFor(profile))
        }
        await("Duplicate occurrence timestamp was ignored") { NativeVideoSession.player?.playbackState == Player.STATE_READY && NativeVideoSession.player!!.currentPosition >= 1400 }
        main { NativeVideoSession.open(context, profile, second, listOf(second), device, api, downloads, paused = true, position = 0) }
        await("Explicit zero timestamp was ignored") { NativeVideoSession.player!!.currentPosition < 100 }
        main { assertEquals(1, NativeVideoSession.queueFor(profile).size) }
    }
    @Test fun communityResponsesValidateVideoIdentitySkipCategoryAndOverlappingSegments() {
        val id = "COMMTEST001"
        val rows = JSONArray().put(JSONObject().put("videoID", "OTHERTEST01").put("segments", JSONArray().put(JSONObject().put("category", "sponsor").put("actionType", "skip").put("segment", JSONArray(listOf(0, 100))))))
            .put(JSONObject().put("videoID", id).put("segments", JSONArray()
                .put(JSONObject().put("category", "sponsor").put("actionType", "skip").put("segment", JSONArray(listOf(1, 3))))
                .put(JSONObject().put("category", "sponsor").put("actionType", "skip").put("segment", JSONArray(listOf(2, 5))))
                .put(JSONObject().put("category", "intro").put("actionType", "skip").put("segment", JSONArray(listOf(5, 10))))))
        assertEquals(listOf(1000L to 5000L), PublicCommunity.parseSegments(rows, id))
        assertEquals(42L, PublicCommunity.parseDislikes(JSONObject().put("id", id).put("dislikes", 42), id))
        try { PublicCommunity.parseDislikes(JSONObject().put("id", "OTHERTEST01").put("dislikes", 42), id); fail("Accepted another video's estimate") } catch (_: IllegalArgumentException) { }
        try { PublicCommunity.parseDislikes(JSONObject().put("id", id).put("dislikes", -1), id); fail("Accepted negative estimate") } catch (_: IllegalArgumentException) { }
    }
    @Test fun memorySwitchesImmediatelyScrubBothSavedSessionsAndCannotResurrectTheQueue() = OfflineDecoderTest().fixture { context, _, profile, _ ->
        val queue = JSONObject().put("items", JSONArray()
            .put(JSONObject().put("id", "MEMORY00001").put("title", "First").put("type", "song"))
            .put(JSONObject().put("id", "MEMORY00002").put("title", "Second").put("type", "song")))
            .put("index", 1).put("position", 42)
        val migration = com.vysp3r.anthology.security.MediaPreferencesMigration
        for (surface in listOf("music", "video")) migration.saveQueue(context, profile, surface, queue)
        com.vysp3r.anthology.features.settings.configurePlaybackMemory(context, profile, true, false)
        for (surface in listOf("music", "video")) assertEquals(1, migration.savedQueue(context, profile, surface)!!.getJSONArray("items").length())
        com.vysp3r.anthology.features.settings.configurePlaybackMemory(context, profile, false, false)
        for (surface in listOf("music", "video")) assertFalse(NativeSecurity.prefs(context).contains("compose-$surface-session:$profile"))
        com.vysp3r.anthology.features.settings.configurePlaybackMemory(context, profile, true, true)
        for (surface in listOf("music", "video")) assertNull(migration.savedQueue(context, profile, surface))
    }
}
