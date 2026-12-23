package com.vysp3r.anthology.features.media

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.api.NativeApiPolicy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection

@UnstableApi
class VideoRenewalTest {
    @Test fun onlyTransientNetworkFailuresQualifyForAutomaticRecovery() {
        fun failure(cause: Exception) = androidx.media3.common.PlaybackException("fixture", cause,
            androidx.media3.common.PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        assertTrue(retryableVideoNetworkFailure(failure(java.net.SocketTimeoutException())))
        assertTrue(retryableVideoNetworkFailure(failure(java.io.IOException(java.net.UnknownHostException()))))
        assertFalse(retryableVideoNetworkFailure(failure(java.io.IOException("Playback authorization changed"))))
        assertFalse(retryableVideoNetworkFailure(failure(javax.net.ssl.SSLHandshakeException("certificate rejected"))))
        assertFalse(retryableVideoNetworkFailure(failure(java.io.IOException("Invalid media range"))))
    }
    private fun format(number: Int) = JSONObject().put("itag", 137).put("contentLength", 1000)
        .put("contentRevision", "revision-a")
        .put("relay", "/api/dashboard-videos/media/" + number.toString().padStart(32, 'a') + "/synthetic-device-0001")
    private fun uri(number: Int) = Uri.parse(VideoFormatSession.absolute(format(number).getString("relay")))
    private class Response(url: URL, private val body: String = "{}", private val status: Int = 200) : HttpsURLConnection(url) {
        override fun getResponseCode() = status
        override fun getContentType() = "application/json"
        override fun getInputStream() = body.byteInputStream()
        override fun getOutputStream() = ByteArrayOutputStream()
        override fun getHeaderField(name: String) = if (name == "X-Glasshaven-API-Version") "1" else null
        override fun getHeaderFields(): Map<String, List<String>> = emptyMap()
        override fun disconnect() {}
        override fun connect() {}
        override fun usingProxy() = false
        override fun getCipherSuite() = "fixture"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate> = emptyArray()
    }
    @Test fun repeatedExpiryAndOriginalDashSegmentsReuseExactRenewedRepresentation() {
        var requests = 0
        val api = NativeApiClient(connectionFactory = { url ->
            requests++
            Response(url, JSONObject().put("formats", JSONArray().put(format(requests))).toString())
        })
        val session = VideoFormatSession(api, "ABCDEFGHIJK", "synthetic-device-0001")
        session.remember(format(0))
        // Ten expiry cycles, each followed by many MPD segment requests of the old URL.
        for (cycle in 1..10) {
            assertEquals(uri(cycle), session.renew(uri(cycle - 1)))
            repeat(20) { assertEquals(uri(cycle), session.renew(uri(0))) }
            assertEquals(cycle, requests)
        }
        api.invalidateSession()
        assertNull(session.renew(uri(0)))
        assertEquals(10, requests)
    }
    @Test fun changedRepresentationCannotBeAppended() {
        val api = NativeApiClient(connectionFactory = { url -> Response(url,
            JSONObject().put("formats", JSONArray().put(format(1).put("contentRevision", "changed"))).toString()) })
        val session = VideoFormatSession(api, "ABCDEFGHIJK", "synthetic-device-0001")
        session.remember(format(0))
        assertNull(session.renew(uri(0)))
    }
    @Test fun persistentExpiryIsBoundedPerRangeNotForTheWholeVideo() {
        var renewals = 0
        val source = VideoRelaySource({ true }, { renewals++; uri(renewals) }, connectionFactory = { Response(it, status = 410) })
        repeat(2) {
            try { source.open(DataSpec(uri(0))); fail("Expired range accepted") }
            catch (_: IOException) { }
            finally { source.close() }
            assertEquals((it + 1) * 3, renewals)
        }
    }
}
