package com.vysp3r.anthology.local

import android.content.Context
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.vysp3r.anthology.LegacyMediaKeys
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.OfflineUnlock
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Synthetic upgrade fixtures exercise the real Keystore and existing device preferences. */
class LocalIdentityMigrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    @Before fun prepare() { NativeSecurity.clear(context) }
    @After fun cleanup() { NativeSecurity.clear(context) }

    @Test fun freshIdentityIsStableAndHasSeparateMediaOwnersWithoutServerTokens() {
        val first = NativeSecurity.ensureLocal(context)
        val key = OfflineUnlock.restore(context)!!.getString("key")
        val second = NativeSecurity.ensureLocal(context)
        assertEquals(first.toString(), second.toString())
        assertNotEquals(first.getString("musicOwner"), first.getString("videoOwner"))
        assertFalse(first.has("token"))
        assertFalse(NativeSecurity.prefs(context).contains("grant"))
        assertEquals(key, OfflineUnlock.restore(context)!!.getString("key"))
        assertEquals(first.toString(), NativeSecurity.grant(context)!!.toString())
    }

    @Test fun expiredLegacyRegistrationPreservesMediaOwnersDeviceIdsAndKeys() {
        val id = "upgrade-" + java.util.UUID.randomUUID()
        val key = Base64.encodeToString(ByteArray(32) { 37 }, Base64.NO_WRAP)
        val salt = Base64.encodeToString(ByteArray(16) { 4 }, Base64.NO_WRAP)
        NativeSecurity.saveGrant(context, JSONObject().put("profileId", id).put("musicOwner", "music-$id")
            .put("videoOwner", "video-$id").put("token", "synthetic-retired-token"))
        OfflineUnlock.remember(context, JSONObject().put("profileId", id).put("key", key).put("pinSalt", salt))
        NativeSecurity.saveGrant(context, JSONObject().put("profileId", id).put("musicOwner", "music-$id")
            .put("videoOwner", "video-$id").put("expiresAt", 1L).put("token", "expired-token"))
        NativeSecurity.prefs(context).edit().putString(LegacyMediaKeys.MUSIC_DEVICE_ID, "original-music-device")
            .putString(LegacyMediaKeys.VIDEOS_DEVICE_ID, "original-video-device").commit()
        val migrated = NativeSecurity.ensureLocal(context)
        assertEquals(id, migrated.getString("profileId"))
        assertEquals("music-$id", migrated.getString("musicOwner"))
        assertEquals("video-$id", migrated.getString("videoOwner"))
        assertEquals(key, OfflineUnlock.restore(context)!!.getString("key"))
        assertEquals("original-music-device", NativeSecurity.prefs(context).getString(LegacyMediaKeys.MUSIC_DEVICE_ID, null))
        assertEquals("original-video-device", NativeSecurity.prefs(context).getString(LegacyMediaKeys.VIDEOS_DEVICE_ID, null))
        assertFalse(NativeSecurity.prefs(context).contains("grant"))
    }

    @Test fun corruptLegacyKeyIsRetainedAndMigrationCanRetryAfterRepair() {
        val owner = NativeSecurity.ensureLocal(context)
        val preferences = NativeSecurity.prefs(context)
        val original = preferences.getString("offline-unlock", null)!!
        preferences.edit().putString("offline-unlock", "corrupt-synthetic-record").commit()
        try {
            NativeSecurity.ensureLocal(context)
            fail("Unreadable keys must not be silently replaced")
        } catch (_: Exception) { }
        assertEquals("corrupt-synthetic-record", preferences.getString("offline-unlock", null))
        preferences.edit().putString("offline-unlock", original).commit()
        assertEquals(owner.toString(), NativeSecurity.ensureLocal(context).toString())
        assertNotNull(OfflineUnlock.restore(context))
    }
}
