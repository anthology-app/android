package com.vysp3r.anthology.api

import org.junit.Assert.*
import org.junit.Test

class NativeApiPolicyTest {
    @Test fun pathsCannotEscapeFixedOrigin() {
        for (route in listOf("https://evil.test", "../session", "/session", "session?x=1", "session#x", "session%2f..", "operations/../settings", "export", "restore", "privacy", "media-identity")) {
            try { NativeApiPolicy.url(route); fail(route) } catch (_: IllegalArgumentException) { }
        }
        assertEquals("https://home.vysp3r.com/api/dashboard-profiles/v1/mail?folder=A%26B%2F%3F", NativeApiPolicy.url("mail", mapOf("folder" to "A&B/?")))
    }
    @Test fun videoSurfaceUsesCanonicalVideosEndpoint() {
        assertEquals(NativeApiPolicy.ROOT + "videos?action=home", NativeApiPolicy.url("video", mapOf("action" to "home")))
    }
    @Test fun cookiesNeverIncludeBrowserOrServiceValues() {
        assertEquals("__Secure-dashboard-profile=one", NativeApiPolicy.sessionCookie("other=secret; __Secure-dashboard-profile=one; unrelated=two"))
        assertNull(NativeApiPolicy.sessionCookie("__Secure-dashboard-profile=one; __Secure-dashboard-profile=two"))
        assertNull(NativeApiPolicy.sessionCookie("__Secure-dashboard-profile=one\r\nInjected: yes"))
        assertNull(NativeApiPolicy.sessionCookie("session=wrong"))
    }
    @Test fun responseCookiesRequireProtectedMatchingScope() {
        assertTrue(NativeApiPolicy.allowedSetCookie("__Secure-dashboard-profile=one; Path=/; Domain=vysp3r.com; HttpOnly; Secure; SameSite=Lax"))
        assertTrue(NativeApiPolicy.allowedSetCookie("__Secure-dashboard-profile=; Path=/; Max-Age=0; HttpOnly; Secure"))
        assertFalse(NativeApiPolicy.allowedSetCookie("__Secure-dashboard-profile=one; Path=/; Secure"))
        assertFalse(NativeApiPolicy.allowedSetCookie("__Secure-dashboard-profile=one; Path=/; Domain=evil.test; HttpOnly; Secure"))
    }
    @Test fun effectfulCreatesRequireReceipts() {
        for ((route, action) in listOf("mail" to "send", "calendar" to "create", "contacts" to "import", "music" to "create-playlist", "video" to "create-playlist"))
            assertTrue(NativeApiPolicy.requiresOperationId(route, action))
        assertFalse(NativeApiPolicy.requiresOperationId("contacts", "update"))
        assertFalse(NativeApiPolicy.requiresOperationId("music", "progress"))
    }
    @Test fun receiptsCannotAcceptNonCanonicalIds() {
        val id = "e370d2e4-ed3a-47ac-af95-7c3d7faf82a1"
        assertTrue(NativeApiPolicy.validOperationId(id))
        assertEquals(NativeApiPolicy.ROOT + "operations/" + id, NativeApiPolicy.url("operations/$id"))
        assertFalse(NativeApiPolicy.validOperationId("1-1-1-1-1"))
        assertFalse(NativeApiPolicy.validOperationId(id.uppercase()))
    }
    @Test fun requestBudgetsBoundLargeVaultsAndImportsSeparately() {
        assertEquals(4096, NativeApiPolicy.requestLimit("passwords"))
        assertEquals(3 * 1024 * 1024, NativeApiPolicy.requestLimit("contacts"))
        assertEquals(512 * 1024, NativeApiPolicy.requestLimit("session"))
        try { NativeApiPolicy.url("mail", mapOf("search" to "x".repeat(4097))); fail() } catch (_: IllegalArgumentException) { }
    }
}
