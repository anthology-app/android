package com.vysp3r.anthology

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.json.JSONObject

@RunWith(AndroidJUnit4::class)
class OfflineUnlockTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun grant(profile: String = "offline-test", expires: Long = System.currentTimeMillis()+86400000) =
        JSONObject().put("profileId", profile).put("expiresAt", expires)
    private fun args(profile: String = "offline-test") = JSONObject().put("profileId", profile)
        .put("key", android.util.Base64.encodeToString(ByteArray(32){7}, android.util.Base64.NO_WRAP))
        .put("pinSalt", android.util.Base64.encodeToString(ByteArray(16){3}, android.util.Base64.NO_WRAP))
    @Test fun sealedKeySurvivesServerExpiryButNotSignOutOrProfileSwitch() {
        NativeSecurity.clear(context)
        try {
            NativeSecurity.saveGrant(context, grant())
            OfflineUnlock.remember(context, args())
            assertEquals(args().getString("key"), OfflineUnlock.restore(context)!!.getString("key"))
            assertFalse(NativeSecurity.prefs(context).getString("offline-unlock", "")!!.contains(args().getString("key")))
            NativeSecurity.saveGrant(context, grant(expires=System.currentTimeMillis()-1))
            assertNull(NativeSecurity.grant(context))
            assertEquals("offline-test",NativeSecurity.localOwner(context)!!.getString("profileId"))
            assertEquals(args().getString("key"), OfflineUnlock.restore(context)!!.getString("key"))
            assertTrue(OfflineUnlock.restore(context)!!.getBoolean("localAccess"))
            NativeSecurity.saveGrant(context, grant("other"))
            assertNull(OfflineUnlock.restore(context))
            NativeSecurity.saveGrant(context, grant(expires=System.currentTimeMillis()-1))
            assertNull(OfflineUnlock.restore(context))
            NativeSecurity.clear(context)
            assertNull(NativeSecurity.prefs(context).getString("offline-unlock", null))
        } finally { NativeSecurity.clear(context) }
    }
    @Test fun cannotRememberAnotherProfileOrAnInvalidKey() {
        NativeSecurity.clear(context)
        try {
            NativeSecurity.saveGrant(context, grant())
            for(value in listOf(args("other"), args().put("key", "bad"))) {
                try { OfflineUnlock.remember(context,value); fail("Invalid key accepted") } catch(_: IllegalArgumentException) {}
            }
            assertNull(OfflineUnlock.restore(context))
        } finally { NativeSecurity.clear(context) }
    }
}
