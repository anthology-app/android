package com.vysp3r.anthology.features.media

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class MusicLibraryPreferencesTest {
    @Test fun preferencesSurviveReopeningAndStayProfileScoped() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val owner="music-view-${java.util.UUID.randomUUID()}"
        MusicLibraryPreferences(context,owner).apply { saveFilter("songs");saveSort("artist") }
        val reopened=MusicLibraryPreferences(context,owner)
        assertEquals("songs",reopened.filter(false));assertEquals("artist",reopened.sort())
        assertEquals("cached",reopened.filter(true))
        assertEquals("songs",MusicLibraryPreferences(context,"$owner-other").filter(false))
        assertEquals("library",MusicLibraryPreferences(context,"$owner-other").sort())
        assertThrows(IllegalArgumentException::class.java) { reopened.saveSort("untrusted") }
    }
    @Test fun songActionsHintDismissalSurvivesReopeningAndStaysProfileLocal() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val owner = "music-hint-${java.util.UUID.randomUUID()}"
        val view = MusicLibraryPreferences(context, owner)
        assertFalse(view.actionsHintDismissed())
        view.dismissActionsHint()
        assertTrue(MusicLibraryPreferences(context, owner).actionsHintDismissed())
        assertFalse(MusicLibraryPreferences(context, "$owner-other").actionsHintDismissed())
    }
    @Test fun legacyAllSelectionMigratesToLikedWithoutChangingOtherPreferences() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val owner = "legacy-music-${java.util.UUID.randomUUID()}"
        val key = java.security.MessageDigest.getInstance("SHA-256").digest(owner.toByteArray()).joinToString("") { "%02x".format(it) }
        val prefs = context.getSharedPreferences("music-library-view", 0)
        prefs.edit().putString("$key.filter", "all").putString("$key.sort", "artist").commit()
        val view = MusicLibraryPreferences(context, owner)
        assertEquals("cached", view.filter(true))
        assertEquals("songs", prefs.getString("$key.filter", null))
        assertEquals("songs", view.filter(false))
        assertEquals("artist", view.sort())
        view.saveFilter("downloaded")
        assertEquals("downloaded", view.filter(false))
        assertFalse(musicLibraryFilters.any { it.first == "all" })
        prefs.edit().remove("$key.filter").remove("$key.sort").commit()
    }
    @Test fun sortingDoesNotMutateLibraryOrderAndOfflineStatusIsExplicit() {
        fun song(id:String,title:String,artist:String)=requireNotNull(MediaDocuments.entry(JSONObject()
            .put("id",id).put("title",title).put("artist",artist).put("type","song")))
        val items=listOf(song("abcdefghijk","Zulu","Alpha"),song("lmnopqrstuv","Alpha","Zulu"))
        assertEquals("Alpha",sortedMusicLibrary(items,"title").first().title)
        assertEquals("Zulu",sortedMusicLibrary(items,"artist").first().title)
        assertSame(items,sortedMusicLibrary(items,"library"))
        assertEquals("Zulu",items.first().title)
        val ready=items.first().copy(available=true,source=JSONObject().put("automaticCache",false))
        assertEquals("Downloaded · ready offline",musicDeviceStatus(ready))
        assertEquals("Temporary cache · ready offline",musicDeviceStatus(ready.copy(source=JSONObject().put("automaticCache",true))))
        assertTrue(musicDeviceStatus(ready.copy(available=false,source=JSONObject().put("expectedBytes",100).put("storedBytes",25)))!!.contains("25%"))
    }
}
