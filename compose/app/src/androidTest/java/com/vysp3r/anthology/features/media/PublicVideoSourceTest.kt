package com.vysp3r.anthology.features.media

import android.net.Uri
import androidx.media3.datasource.DataSpec
import com.vysp3r.anthology.LocalMediaStreams
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.URL
import javax.net.ssl.HttpsURLConnection

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PublicVideoSourceTest {
    @Test fun generatedDashManifestIsReadEntirelyOnDevice() {
        val content = "<MPD type=\"static\"/>".toByteArray()
        val address = LocalMediaStreams.manifest(content)
        val source = VideoRelaySource({ true }, connectionFactory = { error("Generated manifests must never use the network") })
        try {
            assertEquals(content.size.toLong(), source.open(DataSpec(Uri.parse(address))))
            val actual = ByteArray(content.size)
            assertEquals(content.size, source.read(actual, 0, actual.size))
            assertArrayEquals(content, actual)
            assertEquals(-1, source.read(actual, 0, actual.size))
        } finally { source.close() }
    }

    @Test fun publicRangeRequestHasNoAccountHeadersAndExpiredStreamCanRenew() {
        val original = "https://rr1.googlevideo.com/videoplayback?fixture=expired"
        val renewed = "https://rr1.googlevideo.com/videoplayback?fixture=renewed"
        val content = byteArrayOf(1, 2, 3, 4)
        val requests = mutableListOf<Map<String, String>>()
        var renewals = 0
        val source = VideoRelaySource({ true }, renew = {
            assertEquals(original, it.toString()); renewals++; Uri.parse(renewed)
        }, connectionFactory = { address -> object : HttpsURLConnection(address) {
            private val headers = mutableMapOf<String, String>()
            override fun setRequestProperty(key: String, value: String) { headers[key] = value }
            override fun getResponseCode(): Int {
                requests.add(headers.toMap())
                return if (address.toString() == original) 403 else 206
            }
            override fun getHeaderField(name: String): String? = if (name == "Content-Range") "bytes 0-3/4" else null
            override fun getInputStream() = content.inputStream()
            override fun disconnect() = Unit
            override fun usingProxy() = false
            override fun connect() = Unit
            override fun getCipherSuite() = "synthetic"
            override fun getLocalCertificates(): Array<java.security.cert.Certificate>? = null
            override fun getServerCertificates(): Array<java.security.cert.Certificate> = emptyArray()
        } })
        try {
            assertEquals(4L, source.open(DataSpec(Uri.parse(original))))
            val actual = ByteArray(4)
            assertEquals(4, source.read(actual, 0, actual.size))
            assertArrayEquals(content, actual)
            assertEquals(1, renewals)
            assertTrue(requests.all { it.keys.none { name -> name.equals("Cookie", true) || name.equals("Authorization", true) } })
        } finally { source.close() }
    }

    @Test fun expiredRedirectRenewsTheOriginalRepresentation() {
        val original = "https://rr1.googlevideo.com/videoplayback?fixture=original"
        val redirected = "https://rr2.googlevideo.com/videoplayback?fixture=redirect"
        val renewed = "https://rr3.googlevideo.com/videoplayback?fixture=renewed"
        val requests = mutableListOf<String>()
        val source = VideoRelaySource({ true }, renew = { uri ->
            assertEquals(original, uri.toString())
            Uri.parse(renewed)
        }, connectionFactory = { address -> object : HttpsURLConnection(address) {
            override fun getResponseCode(): Int {
                requests.add(address.toString())
                assertEquals("bytes=0-262143", getRequestProperty("Range"))
                return when (address.toString()) {
                    original -> 302
                    redirected -> 403
                    else -> 206
                }
            }
            override fun getHeaderField(name: String): String? = when (name) {
                "Location" -> redirected
                "Content-Range" -> "bytes 0-3/4"
                else -> null
            }
            override fun getInputStream() = byteArrayOf(1, 2, 3, 4).inputStream()
            override fun disconnect() = Unit
            override fun usingProxy() = false
            override fun connect() = Unit
            override fun getCipherSuite() = "synthetic"
            override fun getLocalCertificates(): Array<java.security.cert.Certificate>? = null
            override fun getServerCertificates(): Array<java.security.cert.Certificate> = emptyArray()
        } })
        try {
            assertEquals(4L, source.open(DataSpec(Uri.parse(original))))
            assertEquals(listOf(original, redirected, renewed), requests)
        } finally { source.close() }
    }

    @Test fun automaticQualityCanStepDownWhileManualQualityKeepsItsSelection() {
        fun format(itag: Int, height: Int, audio: Boolean, video: Boolean, dash: Boolean) = JSONObject()
            .put("itag", itag).put("height", height).put("hasAudio", audio).put("hasVideo", video).put("dashCapable", dash)
        val options = VideoPlaybackFormats(listOf(
            format(22, 720, true, true, false), format(18, 360, true, true, false),
            format(137, 1080, false, true, true), format(136, 720, false, true, true),
            format(299, 2160, false, true, false), format(140, 0, true, false, true)), live = false)
        assertEquals(137, options.select(null, 0, Int.MAX_VALUE)?.getInt("itag"))
        assertEquals(22, options.select(null, 0, 720)?.getInt("itag"))
        assertEquals(136, options.select(136, 720, 360)?.getInt("itag"))
        assertEquals(360, VideoPlaybackFormats.lowerHeight(options.videos, 720))
        assertNull(VideoPlaybackFormats.lowerHeight(options.videos, 360))
    }
}
