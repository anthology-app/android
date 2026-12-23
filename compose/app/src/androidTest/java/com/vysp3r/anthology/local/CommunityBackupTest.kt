package com.vysp3r.anthology.local

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/** Desktop's newer safe-setting vocabulary validates without importing external-service consent. */
class CommunityBackupTest {
    @Test fun currentDesktopCommunityAndCaptionPreferencesValidateWithoutEnablingRequests() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = "community-backup-${UUID.randomUUID()}.sqlite"
        val preferenceName = "community-backup-${UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(preferenceName, Context.MODE_PRIVATE)
        try { LocalLibrary(context, database).use { library ->
            val archive = JSONObject(library.exportBackup(false))
            val settings = archive.getJSONObject("settings").put("dearrow_titles", "true").put("dearrow_thumbnails", "true")
                .put("sponsorblock", "true").put("sponsorblock_highlights", "true").put("sponsorblock_intro", "true")
                .put("subtitle_enabled", "true").put("subtitle_language", "en-US")
            PortableLibraryBackup(library.databaseForTests()).validate(archive.toString())
            LibraryBackupPreferences(prefs, "fixture-owner").restore(settings)
            for (key in listOf("dearrow-titles", "dearrow-thumbnails", "sponsorblock", "sponsorblock-highlights", "sponsorblock-intro"))
                assertFalse("Imported external-service preference $key", prefs.contains("$key-fixture-owner"))
            val exported = JSONObject(settings.toString())
            LibraryBackupPreferences(prefs, "fixture-owner").exportInto(exported)
            for (key in listOf("dearrow_titles", "dearrow_thumbnails", "sponsorblock", "sponsorblock_highlights", "sponsorblock_intro")) assertFalse(exported.has(key))
            settings.put("subtitle_language", "en?private=1")
            try { PortableLibraryBackup(library.databaseForTests()).validate(archive.toString()); fail("Unsafe subtitle language accepted") }
            catch (_: IllegalArgumentException) { }
        } } finally { context.deleteDatabase(database); context.deleteSharedPreferences(preferenceName) }
    }
}
