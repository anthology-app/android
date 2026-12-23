package com.vysp3r.anthology.local

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/** Portable cache counts map to local budgets; external-service consent stays local. */
class BackupCachePreferencesTest {
    private val context=ApplicationProvider.getApplicationContext<Context>()
    private val name="backup-cache-preferences-"+UUID.randomUUID()
    private val prefs=context.getSharedPreferences(name,Context.MODE_PRIVATE)
    private val adapter=LibraryBackupPreferences(prefs,"synthetic")
    @After fun cleanup() { prefs.edit().clear().commit() }

    @Test fun exportsEffectiveCountsAndDefaultsInsteadOfStaleSqlCopies() {
        val defaults=JSONObject().put("artwork_cache_images","999").put("metadata_cache_entries","4096")
        adapter.exportInto(defaults)
        assertEquals("256",defaults.getString("artwork_cache_images"))
        assertEquals("512",defaults.getString("metadata_cache_entries"))
        prefs.edit().putInt("artwork-count-synthetic",0).putInt("metadata-count-synthetic",8192).commit()
        val effective=JSONObject(); adapter.exportInto(effective)
        assertEquals("0",effective.getString("artwork_cache_images"))
        assertEquals("8192",effective.getString("metadata_cache_entries"))
    }

    @Test fun restoreAcceptsSupportedCountsAndKeepsExistingDeviceChoices() {
        adapter.restore(JSONObject().put("artwork_cache_images","10000").put("metadata_cache_entries","128"))
        assertEquals(10000,prefs.getInt("artwork-count-synthetic",-1))
        assertEquals(128,prefs.getInt("metadata-count-synthetic",-1))
        adapter.restore(JSONObject().put("artwork_cache_images","256").put("metadata_cache_entries","512"))
        assertEquals(10000,prefs.getInt("artwork-count-synthetic",-1))
        assertEquals(128,prefs.getInt("metadata-count-synthetic",-1))
    }

    @Test fun restoreRejectsUnsupportedCountsAndDoesNotGrantServiceConsent() {
        adapter.restore(JSONObject().put("artwork_cache_images","10001").put("metadata_cache_entries","127")
            .put("sponsorblock","true").put("dearrow_titles","true").put("dearrow_thumbnails","true"))
        assertFalse(prefs.contains("artwork-count-synthetic"))
        assertFalse(prefs.contains("metadata-count-synthetic"))
        assertFalse(prefs.contains("sponsorblock-synthetic"))
        assertFalse(prefs.contains("dearrow-titles-synthetic"))
        assertFalse(prefs.contains("dearrow-thumbnails-synthetic"))
    }
}
