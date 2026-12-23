package com.vysp3r.anthology.features.media

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.api.NativeApiClient
import org.json.JSONObject
import org.junit.Assert.*
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.io.IOException

/** Real Android TLS/cookie/API/relay/decoder integration against a disposable server only. */
@UnstableApi
object NativeApiRealMedia {
    suspend fun exercise(api: NativeApiClient, proxy: Proxy, mediaId: String) {
        data class Prepared(val uri: String, val mime: String, val probe: String, val formats: VideoFormatSession)
        suspend fun freshRelay(): Prepared {
            val prepared = api.post("video", JSONObject().put("action", "formats").put("mediaId", mediaId)
                .put("deviceId", "synthetic-device-0001").put("purpose", "playback"))
            val formats = MediaDocuments.objects(prepared.optJSONArray("formats"))
            val session = VideoFormatSession(api, mediaId, "synthetic-device-0001")
            val muxed = formats.firstOrNull {
                it.optBoolean("hasAudio") && it.optBoolean("hasVideo") && it.optString("mimeType").contains("mp4")
            }
            val result = if (muxed != null) {
                session.remember(muxed)
                val relay = VideoFormatSession.absolute(muxed.getString("relay"))
                Prepared(relay, muxed.optString("mimeType").substringBefore(';'), relay, session)
            } else {
                // The live extractor need not expose a progressive representation.
                // Use the same exact-itag DASH API and renewal contract as the app,
                // choosing a small H264/AAC pair to bound this disposable canary.
                val video = formats.filter { it.optBoolean("hasVideo") && !it.optBoolean("hasAudio") &&
                    it.optString("codecs").contains("avc", ignoreCase = true) }
                    .minByOrNull { it.optInt("height", Int.MAX_VALUE) }
                    ?: error("Canary has no bounded H264 video representation")
                val audio = formats.filter { it.optBoolean("hasAudio") && !it.optBoolean("hasVideo") &&
                    it.optString("codecs").contains("mp4a", ignoreCase = true) }
                    .sortedWith(compareBy<JSONObject> { !it.optString("codecs").contains("mp4a.40.2") }
                        .thenBy { it.optLong("bitrate", Long.MAX_VALUE) }).firstOrNull()
                    ?: error("Canary has no AAC audio representation")
                val manifest = api.post("video", JSONObject().put("action", "dash").put("mediaId", mediaId)
                    .put("deviceId", "synthetic-device-0001").put("videoItag", video.getInt("itag"))
                    .put("audioItag", audio.getInt("itag")))
                session.rememberDash(manifest)
                Prepared(VideoFormatSession.absolute(manifest.getString("manifestUrl")),
                    androidx.media3.common.MimeTypes.APPLICATION_MPD,
                    VideoFormatSession.absolute(manifest.getJSONObject("selected").getString("relay")), session)
            }
            assertTrue(MediaRelayPolicy.allowed(result.uri, "video"))
            assertTrue(MediaRelayPolicy.allowed(result.probe, "video"))
            return result
        }
        var media = freshRelay()
        // The same opaque media capability must not work without the platform cookie,
        // or when transplanted to a different device identity.
        fun rejection(address: String, cookie: String?) {
            val connection = java.net.URL(address).openConnection(proxy) as javax.net.ssl.HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 5000; connection.readTimeout = 5000
                connection.setRequestProperty("Range", "bytes=0-31")
                if (cookie != null) connection.setRequestProperty("Cookie", cookie)
                assertTrue("Unowned relay accepted", connection.responseCode in setOf(401, 403, 404, 409, 410))
            } finally { connection.disconnect() }
        }
        rejection(media.probe, null)
        val cookie = com.vysp3r.anthology.api.NativeApiPolicy.sessionCookie(android.webkit.CookieManager.getInstance()
            .getCookie(com.vysp3r.anthology.api.NativeApiPolicy.ORIGIN))
        assertNotNull(cookie)
        rejection(media.probe.substringBeforeLast('/') + "/different-device-0001", cookie)
        // A device mismatch deliberately revokes that capability in the real adapter.
        // Explicitly prepare again; playback must never reuse the revoked handle.
        media = freshRelay()
        val original = ProxySelector.getDefault()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val generation = api.generation
        var player: ExoPlayer? = null
        // Routing alone changes: the platform still validates the exact server's TLS
        // certificate using the emulator's installed test CA, never a permissive verifier.
        ProxySelector.setDefault(object : ProxySelector() {
            override fun select(uri: URI): MutableList<Proxy> {
                require(uri.scheme == "https" && uri.host == "home.vysp3r.com")
                return mutableListOf(proxy)
            }
            override fun connectFailed(uri: URI, address: SocketAddress, failure: IOException) = Unit
        })
        fun await(label: String, ready: () -> Boolean) {
            val deadline = android.os.SystemClock.elapsedRealtime() + 45_000
            while (android.os.SystemClock.elapsedRealtime() < deadline) {
                var done = false
                instrumentation.runOnMainSync {
                    player?.playerError?.let { throw AssertionError("$label: native decoder failed", it) }
                    done = ready()
                }
                if (done) return
                Thread.sleep(50)
            }
            fail(label)
        }
        try {
            instrumentation.runOnMainSync {
                val source = DataSource.Factory { VideoRelaySource({ api.generation == generation && api.hasSessionCookie() }, media.formats::renew) }
                player = ExoPlayer.Builder(instrumentation.targetContext)
                    .setMediaSourceFactory(DefaultMediaSourceFactory(source))
                    .setLoadControl(androidx.media3.exoplayer.DefaultLoadControl.Builder().setBufferDurationsMs(5000, 20000, 1000, 2000).build())
                    .build().apply {
                        volume = 0f
                        setMediaItem(MediaItem.Builder().setUri(media.uri).setMimeType(media.mime).build())
                        prepare()
                        play()
                    }
            }
            await("Authenticated HTTPS relay did not decode and advance") {
                player!!.playbackState == Player.STATE_READY && player!!.currentPosition >= 250 &&
                    (player!!.audioDecoderCounters?.decoderInitCount ?: 0) > 0 &&
                    (player!!.videoDecoderCounters?.decoderInitCount ?: 0) > 0
            }
            instrumentation.runOnMainSync { player!!.seekTo(1500) }
            await("Authenticated relay seek did not complete") { player!!.currentPosition >= 1450 }
        } finally {
            instrumentation.runOnMainSync { player?.release(); player = null }
            ProxySelector.setDefault(original)
        }
    }
}
