package com.vysp3r.anthology.security

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.OfflineUnlock
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class OfflineKeyMigrationTest {
    private fun fixture(block: (Context) -> Unit) {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val name = "synthetic-offline-${UUID.randomUUID()}"
        val directory = File(base.cacheDir, name).apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getFilesDir() = directory
            override fun getSharedPreferences(ignored: String, mode: Int) = base.getSharedPreferences(name, mode)
        }
        try { block(context) } finally { context.getSharedPreferences(name,0).edit().clear().commit(); directory.deleteRecursively() }
    }
    private fun grant(context: Context, profile: String = "fixture") = NativeSecurity.saveGrant(context,
        JSONObject().put("profileId",profile).put("expiresAt",System.currentTimeMillis()+60_000))
    private fun remember(context: Context, byte: Byte) = OfflineUnlock.remember(context,
        JSONObject().put("profileId","fixture").put("key",Base64.encodeToString(ByteArray(32){byte},Base64.NO_WRAP))
            .put("pinSalt",Base64.encodeToString(ByteArray(16){byte},Base64.NO_WRAP)))
    private fun imported(context: Context) {
        SQLiteDatabase.openDatabase(File(context.filesDir,"compose-legacy-storage.sqlite").path,null,SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("INSERT OR REPLACE INTO checkpoints(kind,last_id,complete) VALUES('entries',NULL,1)")
        }
    }
    @Test fun changedKeyReencryptsCachesBeforeLogoutAndNextLogin() = fixture { context ->
        grant(context); remember(context,1)
        OfflineSnapshots(context).use { cache ->
            cache.write("fixture","api:/api/dashboard-rss",JSONObject().put("sentinel","old saved article"))
            imported(context)
            remember(context,2)
            assertEquals(1,OfflineUnlock.history(context,"fixture").size)
            assertTrue(OfflineUnlock.history(context,"other").isEmpty())
            assertEquals("old saved article",cache.read("fixture","api:/api/dashboard-rss")!!.getString("sentinel"))
            cache.rekeyProfile("fixture")
            assertTrue(OfflineUnlock.history(context,"fixture").isEmpty())
            NativeSecurity.clear(context)
            assertNull(cache.read("fixture","api:/api/dashboard-rss"))
            grant(context); remember(context,2)
            assertEquals("old saved article",cache.read("fixture","api:/api/dashboard-rss")!!.getString("sentinel"))
        }
    }
    @Test fun incompleteImportRetainsKeysAndRetryCompletes() = fixture { context ->
        grant(context); remember(context,3)
        OfflineSnapshots(context).use { cache ->
            cache.write("fixture","profile",JSONObject().put("name","fixture"))
            remember(context,4)
            try { cache.rekeyProfile("fixture"); fail("Unfinished legacy import retired key") } catch (_: IllegalStateException) { }
            assertEquals(1,OfflineUnlock.history(context,"fixture").size)
            assertEquals("fixture",cache.read("fixture","profile")!!.getString("name"))
            imported(context); cache.rekeyProfile("fixture")
            assertTrue(OfflineUnlock.history(context,"fixture").isEmpty())
            remember(context,5)
            NativeSecurity.clear(context)
            assertNull(OfflineUnlock.restore(context)); assertTrue(OfflineUnlock.history(context,"fixture").isEmpty())
            assertFalse(NativeSecurity.prefs(context).contains("offline-unlock-history"))
        }
    }
    @Test fun interruptedRekeyResumesAcrossMixedEnvelopes() = fixture { context ->
        grant(context); remember(context,8)
        OfflineSnapshots(context).use { cache ->
            cache.write("fixture","a",JSONObject().put("value",1))
            cache.write("fixture","b",JSONObject().put("value",2))
            imported(context); remember(context,9)
            var checks = 0
            LegacyStorageMigration(context).use { storage ->
                try {
                    storage.rekeyProfile("fixture",ByteArray(32){9},listOf(ByteArray(32){8})) { ++checks < 3 }
                    fail("Interrupted migration finished")
                } catch (_: IllegalStateException) { }
            }
            assertEquals(1,OfflineUnlock.history(context,"fixture").size)
            assertEquals(1,cache.read("fixture","a")!!.getInt("value"))
            assertEquals(2,cache.read("fixture","b")!!.getInt("value"))
            cache.rekeyProfile("fixture")
            NativeSecurity.clear(context); grant(context); remember(context,9)
            assertEquals(1,cache.read("fixture","a")!!.getInt("value"))
            assertEquals(2,cache.read("fixture","b")!!.getInt("value"))
        }
    }
    @Test fun cacheLimitsAndClearRemainOwnerScoped() = fixture { context ->
        grant(context); remember(context,10)
        OfflineSnapshots(context).use { cache ->
            cache.write("fixture","profile",JSONObject().put("id","fixture"))
            cache.write("fixture","api:/api/dashboard-rss",JSONObject().put("items","fixture"))
            cache.write("fixture","api:/api/dashboard-contacts",JSONObject().put("contacts","fixture"))
            LegacyStorageMigration(context).use { storage ->
                assertEquals(1,storage.cacheStatus("fixture").getJSONObject("usage").getJSONObject("rss").getInt("count"))
                try { storage.clearCache("other"); fail("Wrong owner could clear cache") } catch (_: IllegalArgumentException) { }
                storage.setCacheLimits("fixture",0,10*1024*1024L)
                assertNull(cache.read("fixture","api:/api/dashboard-rss"))
                assertNotNull(cache.read("fixture","api:/api/dashboard-contacts"))
                storage.clearCache("fixture")
                assertNull(cache.read("fixture","api:/api/dashboard-contacts"))
                assertNotNull(cache.read("fixture","profile"))
            }
        }
    }
    @Test fun corruptCacheCannotKeepLocalAuthorizationAndEscrowRecoversAfterFreshLogin() = fixture { context ->
        grant(context); remember(context,11)
        OfflineSnapshots(context).use { cache ->
            cache.write("fixture","good",JSONObject().put("sentinel","retained"))
            cache.write("fixture","corrupt",JSONObject().put("sentinel","synthetic corruption"))
            imported(context)
            LegacyStorageMigration(context).use { storage ->
                val row = storage.read("entries","fixture\u0000corrupt")!!
                row.getJSONObject("envelope").put("ciphertext",Base64.encodeToString(ByteArray(16),Base64.NO_WRAP))
                storage.writeCacheRecord(row)
            }
            remember(context,12) // Atomic active-key + history + passphrase-locked escrow transition.
            try { cache.rekeyProfile("fixture"); fail("Corrupt cache accepted") } catch (_: Exception) { }
            assertTrue(OfflineUnlock.releaseOwner(context,"fixture",NativeSecurity.prefs(context).getString("grant",null)))
            assertNull(NativeSecurity.localOwner(context)); assertNull(OfflineUnlock.restore(context))
            assertFalse(NativeSecurity.prefs(context).contains("offline-unlock-history"))
            assertNull(cache.read("fixture","good"))
            val stored = NativeSecurity.prefs(context).all.filterKeys { it.startsWith("offline-unlock-escrow:") }.values.joinToString()
            assertTrue(stored.isNotEmpty())
            assertFalse(stored.contains(Base64.encodeToString(ByteArray(32){11},Base64.NO_WRAP)))
            grant(context); remember(context,12)
            assertEquals(1,OfflineUnlock.history(context,"fixture").size)
            assertEquals("retained",cache.read("fixture","good")!!.getString("sentinel"))
            LegacyStorageMigration(context).use { assertNotNull(it.read("entries","fixture\u0000corrupt")) }
        }
    }
    @Test fun interruptedImportCanLogoutAndResumeWithoutRememberedUnlockFactors() = fixture { context ->
        grant(context); remember(context,13)
        OfflineSnapshots(context).use { cache ->
            cache.write("fixture","profile",JSONObject().put("id","fixture"))
            remember(context,14)
            try { cache.rekeyProfile("fixture"); fail("Incomplete import accepted") } catch (_: IllegalStateException) { }
            // Simulated process death/logout after the atomic remember transaction: no extra escrow call needed.
            NativeSecurity.clear(context)
            grant(context); remember(context,15)
            assertTrue(OfflineUnlock.history(context,"fixture").isEmpty()) // Another derived key cannot open escrow.
            NativeSecurity.clear(context); grant(context); remember(context,14)
            assertEquals(1,OfflineUnlock.history(context,"fixture").size)
            imported(context); cache.rekeyProfile("fixture")
            NativeSecurity.clear(context); grant(context); remember(context,14)
            assertEquals("fixture",cache.read("fixture","profile")!!.getString("id"))
        }
    }
    @Test fun ownerReleaseRejectsNewerBindingWithoutClearingItsKeys() = fixture { context ->
        grant(context); remember(context,20)
        val old = NativeSecurity.prefs(context).getString("grant",null)
        grant(context); remember(context,21)
        try { OfflineUnlock.releaseOwner(context,"fixture",old); fail("Newer binding cleared") } catch (_: IllegalStateException) { }
        assertNotNull(NativeSecurity.localOwner(context)); assertNotNull(OfflineUnlock.restore(context))
        assertEquals(1,OfflineUnlock.history(context,"fixture").size)
    }
    @Test fun changedOwnerCannotAccessPreviousKeys() = fixture { context ->
        grant(context); remember(context,6); remember(context,7)
        grant(context,"other")
        assertNull(OfflineUnlock.restore(context)); assertTrue(OfflineUnlock.history(context,"fixture").isEmpty())
        assertFalse(NativeSecurity.prefs(context).contains("offline-unlock-history"))
    }
}
