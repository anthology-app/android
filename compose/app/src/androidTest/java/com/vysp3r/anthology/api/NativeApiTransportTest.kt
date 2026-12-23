package com.vysp3r.anthology.api

import android.webkit.CookieManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URL
import java.security.cert.Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

/** Real Android CookieManager; synthetic HTTPS connection IO. No production credentials or requests. */
@RunWith(AndroidJUnit4::class)
class NativeApiTransportTest {
    private class Response(val status: Int = 200, val body: String = "{}", val responseHeaders: Map<String, List<String>> = emptyMap(),
        val source: InputStream? = null, val onClose: () -> Unit = {}, val onStatus: () -> Unit = {}, val mime: String = "application/json") : HttpsURLConnection(URL(NativeApiPolicy.ROOT + "session")) {
        var disconnected = false
        val sent = ByteArrayOutputStream()
        override fun getResponseCode(): Int { onStatus(); return status }
        override fun getContentType() = if (status == 204) null else mime
        override fun getContentLengthLong() = -1L
        override fun getInputStream(): InputStream = source ?: ByteArrayInputStream(body.toByteArray())
        override fun getErrorStream(): InputStream = inputStream
        override fun getOutputStream() = sent
        override fun getHeaderField(name: String): String? = if (name.equals("X-Glasshaven-API-Version", true)) "1" else responseHeaders[name]?.firstOrNull()
        override fun getHeaderFields(): Map<String, List<String>> = responseHeaders
        override fun disconnect() { disconnected = true; onClose() }
        override fun usingProxy() = false
        override fun connect() { }
        override fun getCipherSuite() = "synthetic"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate> = emptyArray()
    }
    @Test fun opaqueMediaArtworkRejectsOtherHostsSurfacesAndNonRasterBodies() = runBlocking<Unit> {
        val path = "/api/dashboard-videos/artwork/" + "a".repeat(32)
        var address = ""
        val api = NativeApiClient(CookieManager.getInstance()) { url -> address = url.toString(); Response(body="GIF89a", mime="image/gif") }
        assertEquals("GIF89a", String(api.mediaArtwork(path,"video")))
        assertEquals(NativeApiPolicy.ORIGIN + path,address)
        for ((prefix, surface) in listOf("dashboard-music" to "music", "dashboard-youtube" to "video", "dashboard-youtube-music" to "music")) {
            assertEquals("GIF89a", String(api.mediaArtwork("/api/$prefix/artwork/" + "a".repeat(32), surface)))
        }
        for (url in listOf("https://evil.test$path", "$path?token=x", "$path#x", path.replace("artwork/","artwork/%2f"))) {
            try { api.mediaArtwork(url,"video"); fail("Unapproved artwork URL accepted") } catch (_: IllegalArgumentException) { }
        }
        try { api.mediaArtwork(path,"music"); fail("Cross-surface artwork accepted") } catch (_: IllegalArgumentException) { }
        val html = NativeApiClient(CookieManager.getInstance()) { Response(body="<html>", mime="image/png") }
        try { html.mediaArtwork(path,"video"); fail("Non-raster bytes accepted") } catch (_: IllegalArgumentException) { }
    }
    @Test fun logoutForgetsPersistentCookieBeforeNetworkAndCannotRestoreItOnFailure() = runBlocking<Unit> {
        val cookies = CookieManager.getInstance()
        cookies.setCookie(NativeApiPolicy.ORIGIN,"__Secure-dashboard-profile=synthetic; Domain=vysp3r.com; Path=/; Secure; HttpOnly")
        val response = Response(status=503, body="{}", responseHeaders=mapOf("Set-Cookie" to listOf("__Secure-dashboard-profile=resurrected; Domain=vysp3r.com; Path=/; Secure; HttpOnly")))
        val api = NativeApiClient(cookies) {
            assertNull(NativeApiPolicy.sessionCookie(cookies.getCookie(NativeApiPolicy.ORIGIN)))
            response
        }
        try { api.delete("session"); fail("Unavailable server accepted") } catch (failure: NativeApiException) { assertEquals(503,failure.status) }
        assertEquals("__Secure-dashboard-profile=synthetic",response.getRequestProperty("Cookie"))
        assertFalse(api.hasSessionCookie())
    }
    @Test fun trustedMailImagesOnlyUseSignedFixedApiAndRasterResponses() = runBlocking<Unit> {
        val query=mapOf("remote" to "1","sender" to "fixture@example.test","url" to "https://images.example.test/picture.gif",
            "expires" to "1999999999999","signature" to "a".repeat(43))
        var address=""
        val client=NativeApiClient(CookieManager.getInstance()) { url -> address=url.toString();Response(body="GIF89a",mime="image/gif") }
        assertEquals("GIF89a",String(client.mailRemoteImage(query)))
        assertTrue(address.startsWith(NativeApiPolicy.ROOT+"mail?"))
        assertFalse(address.startsWith("https://images.example.test"))
        try { client.mailRemoteImage(query+mapOf("signature" to "invalid"));fail("Unsigned image accepted") } catch(_:IllegalArgumentException){}
        val html=NativeApiClient(CookieManager.getInstance()){Response(body="<html>",mime="text/html")}
        try { html.mailRemoteImage(query);fail("HTML treated as image") } catch(_:java.io.IOException){}
    }
    @Test fun logout204ClearsCookieWithoutRequiringJsonBody() = runBlocking<Unit> {
        val cookies = CookieManager.getInstance()
        val response = Response(status = 204, responseHeaders = mapOf("Set-Cookie" to listOf("__Secure-dashboard-profile=; Domain=vysp3r.com; Path=/; Max-Age=0; Secure; HttpOnly")))
        val client = NativeApiClient(cookies) { response }
        client.invalidateSession(true)
        cookies.setCookie(NativeApiPolicy.ORIGIN, "__Secure-dashboard-profile=synthetic; Domain=vysp3r.com; Path=/; Secure; HttpOnly")
        assertEquals(0, client.delete("session").length())
        assertNull(NativeApiPolicy.sessionCookie(cookies.getCookie(NativeApiPolicy.ORIGIN)))
        assertEquals(NativeApiPolicy.ORIGIN, response.getRequestProperty("Origin"))
        assertTrue(response.disconnected)
    }
    @Test fun cookieReplacementStaysPlatformOwnedAndOnlyMatchingCookieIsSent() = runBlocking<Unit> {
        val cookies = CookieManager.getInstance()
        val response = Response(responseHeaders = mapOf("Set-Cookie" to listOf("__Secure-dashboard-profile=replaced; Domain=vysp3r.com; Path=/; Secure; HttpOnly")))
        val client = NativeApiClient(cookies) { response }
        client.invalidateSession(true)
        cookies.setCookie(NativeApiPolicy.ORIGIN, "__Secure-dashboard-profile=initial; Domain=vysp3r.com; Path=/; Secure; HttpOnly")
        cookies.setCookie(NativeApiPolicy.ORIGIN, "unrelated=browser; Secure; Path=/")
        client.get("session")
        assertEquals("__Secure-dashboard-profile=initial", response.getRequestProperty("Cookie"))
        assertEquals("__Secure-dashboard-profile=replaced", NativeApiPolicy.sessionCookie(cookies.getCookie(NativeApiPolicy.ORIGIN)))
        client.invalidateSession(true)
    }
    @Test fun redirectsAreRejectedWithoutFollowingOrCommittingCookies() = runBlocking<Unit> {
        val response = Response(status = 302, responseHeaders = mapOf("Location" to listOf("https://evil.test/")))
        val client = NativeApiClient(CookieManager.getInstance()) { response }
        try { client.get("session"); fail("Redirect accepted") } catch (failure: NativeApiException) { assertEquals("redirect_rejected", failure.code) }
        assertFalse(response.instanceFollowRedirects)
    }
    @Test fun profileSwitchDisconnectsInflightReadAndRejectsItsResponse() = runBlocking<Unit> {
        val started = CountDownLatch(1); val stopped = CountDownLatch(1)
        val input = object : InputStream() {
            override fun read(): Int { started.countDown(); stopped.await(3, TimeUnit.SECONDS); return -1 }
        }
        val response = Response(source = input, onClose = { stopped.countDown() })
        val client = NativeApiClient(CookieManager.getInstance()) { response }
        val job = async { client.get("session") }
        withContext(Dispatchers.IO) { assertTrue(started.await(3, TimeUnit.SECONDS)) }
        client.invalidateSession()
        try { job.await(); fail("Stale response accepted") } catch (_: CancellationException) { }
        assertTrue(response.disconnected)
    }
    @Test fun protected401InvalidatesGenerationButBadLoginDoesNot() = runBlocking<Unit> {
        val response = Response(status = 401, body = "{\"error\":\"Sign in\",\"code\":\"authentication_required\",\"retryable\":false}")
        val client = NativeApiClient(CookieManager.getInstance()) { response }
        val before = client.generation
        try { client.post("session", JSONObject().put("id", "fixture").put("pin", "synthetic wrong password")); fail() }
        catch (_: NativeApiException) { }
        assertEquals(before, client.generation)
        val callback = CountDownLatch(1)
        client.onAuthExpired = { assertEquals(android.os.Looper.getMainLooper(), android.os.Looper.myLooper()); callback.countDown() }
        try { client.get("contacts"); fail() } catch (_: NativeApiException) { }
        assertEquals(before + 1, client.generation)
        withContext(Dispatchers.IO) { assertTrue(callback.await(3, TimeUnit.SECONDS)) }
    }
    @Test fun action401ChecksSessionWithoutSigningOutOrReplayingAction() = runBlocking<Unit> {
        val calls = mutableListOf<String>()
        val client = NativeApiClient(CookieManager.getInstance()) { url ->
            calls += url.path
            if (url.path.endsWith("/session")) Response(body = "{\"profile\":{\"id\":\"fixture\"}}")
            else Response(status = 401, body = "{\"error\":\"Current passphrase is incorrect.\"}")
        }
        client.invalidateSession(true)
        val before = client.generation
        try { client.post("two-factor", JSONObject().put("action", "disable")); fail() }
        catch (failure: NativeApiException) { assertEquals("request_authorization_rejected", failure.code) }
        assertEquals(before, client.generation)
        assertEquals(listOf("/api/dashboard-profiles/v1/two-factor", "/api/dashboard-profiles/v1/session"), calls)
    }
    @Test fun artwork401CannotRevokeAValidSession() = runBlocking<Unit> {
        val client = NativeApiClient(CookieManager.getInstance()) { url ->
            if (url.path.endsWith("/session")) Response(body = "{\"profile\":{\"id\":\"fixture\"}}")
            else Response(status = 401, mime = "text/html")
        }
        client.invalidateSession(true)
        val before = client.generation
        try { client.mediaArtwork("/api/dashboard-music/artwork/" + "a".repeat(32), "music"); fail() }
        catch (failure: NativeApiException) { assertEquals("request_authorization_rejected", failure.code) }
        assertEquals(before, client.generation)
    }
    @Test fun unavailableSessionCheckCannotClearTheCookie() = runBlocking<Unit> {
        val cookies = CookieManager.getInstance()
        val client = NativeApiClient(cookies) { url ->
            if (url.path.endsWith("/session")) throw java.io.IOException("Offline")
            Response(status = 401)
        }
        client.invalidateSession(true)
        cookies.setCookie(NativeApiPolicy.ORIGIN, "__Secure-dashboard-profile=valid; Domain=vysp3r.com; Path=/; Secure; HttpOnly")
        val before = client.generation
        try { client.get("contacts"); fail() }
        catch (failure: NativeApiException) { assertEquals("authorization_unconfirmed", failure.code) }
        assertEquals(before, client.generation)
        assertTrue(client.hasSessionCookie())
        client.invalidateSession(true)
    }
    @Test fun late401AndSuccessCannotClearOrOverwriteAReplacementCookie() = runBlocking<Unit> {
        val cookies = CookieManager.getInstance()
        for (status in listOf(200, 401)) {
            val client = NativeApiClient(cookies) {
                Response(status = status, responseHeaders = mapOf("Set-Cookie" to listOf(
                    "__Secure-dashboard-profile=stale; Domain=vysp3r.com; Path=/; Secure; HttpOnly")),
                    onStatus = { cookies.setCookie(NativeApiPolicy.ORIGIN,
                        "__Secure-dashboard-profile=new; Domain=vysp3r.com; Path=/; Secure; HttpOnly") })
            }
            client.invalidateSession(true)
            cookies.setCookie(NativeApiPolicy.ORIGIN, "__Secure-dashboard-profile=old; Domain=vysp3r.com; Path=/; Secure; HttpOnly")
            val before = client.generation
            try { client.get("session"); fail("Old cookie response accepted") } catch (_: StaleSessionException) { }
            assertEquals(before, client.generation)
            assertEquals("__Secure-dashboard-profile=new", NativeApiPolicy.sessionCookie(cookies.getCookie(NativeApiPolicy.ORIGIN)))
            client.invalidateSession(true)
        }
    }
    @Test fun lateArtwork401CannotClearAReplacementCookie() = runBlocking<Unit> {
        val cookies = CookieManager.getInstance()
        val client = NativeApiClient(cookies) { Response(status = 401, onStatus = {
            cookies.setCookie(NativeApiPolicy.ORIGIN, "__Secure-dashboard-profile=new; Domain=vysp3r.com; Path=/; Secure; HttpOnly")
        }) }
        client.invalidateSession(true)
        cookies.setCookie(NativeApiPolicy.ORIGIN, "__Secure-dashboard-profile=old; Domain=vysp3r.com; Path=/; Secure; HttpOnly")
        val before = client.generation
        try { client.mediaArtwork("/api/dashboard-music/artwork/" + "a".repeat(32), "music"); fail() }
        catch (_: StaleSessionException) { }
        assertEquals(before, client.generation)
        assertTrue(client.hasSessionCookie())
        client.invalidateSession(true)
    }
    @Test fun lostWriteResponseRetainsOperationIdAndIsNotReplayed() = runBlocking<Unit> {
        var requests = 0
        val response = Response(source = object : InputStream() { override fun read(): Int = throw java.io.IOException("Synthetic lost reply") })
        val client = NativeApiClient(CookieManager.getInstance()) { requests++; response }
        val operation = NativeApiClient.newOperationId()
        try { client.post("mail", JSONObject().put("action", "send"), operation); fail("Expected uncertain write") }
        catch (failure: NativeWriteUncertainException) { assertEquals(operation, failure.operationId) }
        assertEquals(1, requests)
        assertEquals(operation, response.getRequestProperty("Idempotency-Key"))
    }
}
