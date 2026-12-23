package com.vysp3r.anthology.state

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.OfflineUnlock
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Device library lifecycle. All owners and keys are synthetic; no provider access is needed. */
class SessionRevocationTest {
    @Test fun freshLaunchCreatesWritableLocalLibraryWithoutCredentials() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val store = ViewModelStore()
        lateinit var model: SessionModel
        val cookieReady = java.util.concurrent.CountDownLatch(1)
        instrumentation.runOnMainSync {
            NativeSecurity.clear(app)
            NativeSecurity.prefs(app).edit().remove("local-client-cookies-cleared-v1").commit()
            android.webkit.CookieManager.getInstance().apply {
                setAcceptCookie(true)
                setCookie("https://home.vysp3r.com", "__Secure-dashboard-profile=synthetic-retired-session; Secure; HttpOnly; Path=/") {
                    cookieReady.countDown()
                }
            }
        }
        assertTrue("Synthetic cookie was not prepared", cookieReady.await(10, java.util.concurrent.TimeUnit.SECONDS))
        instrumentation.runOnMainSync {
            model = SessionModel(app)
            store.put("fixture", model)
        }
        try {
            settled(model)
            val profile = model.state.value.profile
            assertNotNull(profile)
            assertEquals("Your library", profile!!.username)
            assertFalse(model.state.value.offlineReadOnly)
            assertFalse(model.state.value.sessionNeedsSignIn)
            assertFalse(model.state.value.signInRequested)
            assertNotNull(OfflineUnlock.restore(app))
            assertFalse(model.api.hasSessionCookie())
            assertTrue(NativeSecurity.prefs(app).getBoolean("local-client-cookies-cleared-v1", false))
            assertTrue(android.webkit.CookieManager.getInstance().getCookie("https://home.vysp3r.com").isNullOrBlank())
        } finally {
            instrumentation.runOnMainSync { store.clear(); NativeSecurity.clear(app) }
        }
    }

    @Test fun localUpgradePreservesOwnerKeysAndAppearance() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val id = "local-appearance-" + java.util.UUID.randomUUID()
        val key = android.util.Base64.encodeToString(ByteArray(32) { 7 }, android.util.Base64.NO_WRAP)
        lateinit var model: SessionModel
        val store = ViewModelStore()
        instrumentation.runOnMainSync {
            NativeSecurity.saveGrant(app, JSONObject().put("profileId", id).put("expiresAt", System.currentTimeMillis() + 60000))
            OfflineUnlock.remember(app, JSONObject().put("profileId", id).put("key", key)
                .put("pinSalt", android.util.Base64.encodeToString(ByteArray(16) { 4 }, android.util.Base64.NO_WRAP)))
            model = SessionModel(app)
            store.put("fixture", model)
        }
        try {
            settled(model)
            com.vysp3r.anthology.security.OfflineSnapshots(app).use { cache ->
                cache.write(id, "profile", JSONObject().put("id", id).put("username", "Synthetic").put("theme", "dark").put("reduceEffects", true))
            }
            instrumentation.runOnMainSync { model.openOffline() }
            settled(model)
            assertEquals(id, model.state.value.profile?.id)
            assertFalse(model.state.value.offlineReadOnly)
            assertEquals(key, OfflineUnlock.restore(app)?.getString("key"))
            assertEquals("Dark", NativeSecurity.prefs(app).getString("compose-appearance:$id", null))
            assertTrue(NativeSecurity.prefs(app).getBoolean("compose-appearance:$id:effects", false))
        } finally {
            instrumentation.runOnMainSync { store.clear(); NativeSecurity.clear(app); model.api.invalidateSession(true) }
        }
    }

    @Test fun explicitStorageResetInvalidatesForegroundPlaybackAccess() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        lateinit var model: SessionModel
        val store = ViewModelStore()
        instrumentation.runOnMainSync {
            NativeSecurity.clear(app)
            model = SessionModel(app)
            store.put("fixture", model)
        }
        try {
            settled(model)
            val epoch = model.api.generation
            instrumentation.runOnMainSync { NativeSecurity.clear(app) }
            instrumentation.waitForIdleSync()
            assertNull(model.state.value.profile)
            assertTrue(model.api.generation > epoch)
            assertTrue(model.state.value.error.orEmpty().contains("library"))
            assertFalse(model.api.hasSessionCookie())
            assertNull(NativeSecurity.localOwner(app))
        } finally {
            instrumentation.runOnMainSync { store.clear(); NativeSecurity.clear(app); model.api.invalidateSession(true) }
        }
    }

    private fun settled(model: SessionModel) {
        val deadline = System.currentTimeMillis() + 20000
        while (model.state.value.restoring && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertFalse("Device library did not settle", model.state.value.restoring)
        assertNotNull(model.state.value.error.orEmpty(), model.state.value.profile)
    }
}
