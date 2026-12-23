package com.vysp3r.anthology.local

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.vysp3r.anthology.features.media.*
import com.vysp3r.anthology.security.MediaPreferencesMigration
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class PhaseOneLibraryTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private fun fixture(block: (LocalLibrary) -> Unit) {
        val file = "phase-one-${UUID.randomUUID()}.sqlite"
        try { LocalLibrary(context,file).use(block) } finally { context.deleteDatabase(file) }
    }

    private fun command(action: String) = JSONObject().put("action",action)
    private fun item(i: Int) = JSONObject().put("id","%011d".format(java.util.Locale.ROOT,i))
        .put("type","song").put("title",if(i==0) "Alpha" else "Track $i").put("entryId","entry-$i")

    @Test fun desktopV1PreservesPrivateChoicesFeedbackAndOptionalActivity() = fixture { library ->
        val doc = JSONObject(library.exportBackup(true))
        val settings = doc.getJSONObject("settings")
        settings.put("playback_history_paused","true").put("search_history_paused","true")
            .put("sponsorblock","true").put("sponsorblock_sponsor","true")
        for (category in listOf("sponsor","selfpromo","interaction","intro","outro","preview","hook","filler","music_offtopic"))
            settings.put("sponsorblock_manual_$category","true")
        doc.put("music_normalization",true)
        doc.getJSONArray("creators").put(JSONObject("""{"id":"UCartist","kind":"artist","name":"Composer","artwork":null,"followed":true}"""))
        doc.getJSONArray("media").put(JSONObject("""{"id":"abcdefghijk","kind":"song","title":"Track","live":false,"duration":null,
            "music_kind":"video","video_kind":"video","artwork":null,"music_byline":null,"video_byline":null,"creators":[]}"""))
        doc.put("feedback", JSONArray("""[{"mode":"music","action":"not_interested","target":"abcdefghijk"},
            {"mode":"music","action":"hide_creator","target":"artist:UCartist"}]"""))
        doc.put("recent_collections",JSONArray("""[{"mode":"music","identity":"MPREfixture","kind":"album","is_local":false,
            "title":"Collection","byline":"Artist","artwork":null,"played_at":123}]"""))
        library.configureSearch(paused = false)
        library.importBackup(doc.toString())
        assertTrue(library.historyPaused())
        assertFalse(library.searchPreferences().first)
        val clean = JSONObject(library.exportBackup(false))
        assertFalse(clean.has("recent_collections"))
        assertFalse(clean.getJSONObject("settings").has("sponsorblock"))
        assertEquals(2,clean.getJSONArray("feedback").length())
        assertEquals("video",clean.getJSONArray("media").getJSONObject(0).getString("music_kind"))
        val full = JSONObject(library.exportBackup(true))
        assertTrue(full.getBoolean("music_normalization"))
        assertEquals(123L,full.getJSONArray("recent_collections").getJSONObject(0).getLong("played_at"))
        fixture { other ->
            other.importBackup(full.toString())
            assertEquals(2,JSONObject(other.exportBackup(true)).getJSONArray("feedback").length())
        }
        val before = library.exportBackup(true)
        fun reject() {
            assertTrue(runCatching { library.importBackup(doc.toString()) }.isFailure)
            assertEquals(before,library.exportBackup(true))
        }
        doc.put("includes_history",false); reject()
        doc.put("includes_history",true)
        settings.put("sponsorblock_manual_sponsor",true); reject()
        settings.put("sponsorblock_manual_sponsor","true").put("unknown","true"); reject()
        settings.remove("unknown")
        doc.getJSONArray("feedback").getJSONObject(0).put("target","missing"); reject()
    }

    @Test fun lateWriteFailureRollsBackEarlierBackupRows() = fixture { library ->
        val doc = JSONObject(library.exportBackup(false))
        doc.getJSONArray("creators").put(JSONObject("""{"id":"UCrollback","kind":"artist","name":"Creator","artwork":null,"followed":true}"""))
        doc.getJSONArray("media").put(JSONObject("""{"id":"abcdefghijk","kind":"song","title":"Track","live":false,"duration":null,
            "artwork":null,"music_byline":null,"video_byline":null,"creators":[]}"""))
        library.databaseForTests().execSQL("CREATE TEMP TRIGGER abort_restore BEFORE INSERT ON media BEGIN SELECT RAISE(ABORT,'fixture'); END")
        assertTrue(runCatching { library.importBackup(doc.toString()) }.isFailure)
        assertEquals(0,library.bootstrap("music").getJSONObject("library").getJSONArray("follows").length())
    }

    @Test fun followedCreatorsWithoutMediaAreSearchableByMode() = fixture { library ->
        for ((mode,kind) in listOf("music" to "artist","video" to "channel")) {
            val creator = JSONObject().put("id","UCfixture").put("title","Only Creator").put("type",kind)
            library.action(mode,command("signal").put("kind","follow").put("item",creator).put("subjectId","UCfixture"))
            val hit = library.action(mode,command("library-search").put("query","CREATOR only"))!!.getJSONArray("items")
            assertEquals(1,hit.length())
            assertEquals(kind,hit.getJSONObject(0).getString("type"))
        }
    }

    @Test fun allExplicitOccurrencesSurviveBoundariesSortShuffleAndRestart() {
        for (count in listOf(499,500,501,5000)) {
            val items = (count-1 downTo 0).map(::item)
            val rows = sortedMusicLibrary(musicLibraryItems(JSONObject().put("likes",JSONArray(items)),"songs"),"title")
            assertEquals(count,rows.size)
            val window = QueueWindow(JSONArray(items))
            for (index in listOf(count - 1,0,498,499,500,0,count - 1).filter { it in window.indices }) {
                assertEquals(items[index].getString("entryId"),window[index].occurrenceIdentity)
            }
            assertEquals("Alpha",rows.first().title)
            val order = rows.shuffled(kotlin.random.Random(123)).map { it.source }
            for (music in listOf(true,false)) {
                val queue = JSONObject().put("items",JSONArray(order)).put("index",count-1)
                val saved = MediaPreferencesMigration.normalizeQueue(queue,music)!!
                assertEquals(count-1,saved.getInt("index"))
                assertEquals(order.map { it.getString("entryId") },MediaDocuments.objects(saved.getJSONArray("items")).map { it.getString("entryId") })
            }
        }
        val sequence = JSONArray().put(item(1)).put(item(2)).put(item(1).put("entryId","second-A"))
        for (music in listOf(true,false)) {
            val saved = MediaPreferencesMigration.normalizeQueue(JSONObject().put("items",sequence).put("index",2),music)!!
            assertEquals(2,saved.getInt("index"))
            assertEquals("second-A",MediaDocuments.page(saved)[2].occurrenceIdentity)
        }
    }

    @Test fun restoreUsesFilteredOrdinalEvenForLegacyUnkeyedVideoAndMissingCopies() {
        val a = item(1).apply { remove("entryId") }
        val saved = JSONObject().put("items",JSONArray().put(a).put(item(2)).put(a)).put("index",2)
        val copy = MediaDocuments.entry(JSONObject(a.toString()).put("manifestKey","local-file"))!!
        for (music in listOf(true,false)) {
            assertEquals(2,restoreOrder(saved,music,false,emptyList())!!.selected)
            val local = restoreOrder(saved,music,true,listOf(copy))!!
            assertEquals(1,local.selected)
            if (!music) assertNotEquals(local.tracks.first().occurrenceIdentity,local.tracks.last().occurrenceIdentity)
            assertNull(restoreOrder(saved,music,true,emptyList()))
        }
        a.put("manifestKey","other-file")
        assertNull(restoreOrder(saved,true,false,listOf(copy)))
        assertNull(restoreOrder(saved,false,false,listOf(copy)))
    }

    @Test fun playlistPagesRetainUnavailableRowsAndFrozenOrderAcrossEdits() = fixture { library ->
        val store = LibraryRecords(library.databaseForTests())
        val id = store.createPlaylist("music","history")
        val db = library.databaseForTests()
        db.beginTransaction()
        try {
            store.addItem("music",id,item(1))
            db.execSQL("""WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<4999)
                INSERT INTO playlist_entries(id,playlist_id,media_id,title,unavailable,ordinal,created_at,modified_at)
                SELECT printf('fixture-%05d',n),?,(SELECT id FROM media LIMIT 1),'Repeated',n=499,n,1,1 FROM seq""",arrayOf<Any?>(id))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        fun snapshot() = MediaDocuments.page(library.action("music",command("playlist-items").put("playlistId",id))!!)
        val before = snapshot()
        assertEquals(5000,before.size)
        assertEquals(4999,before.count { it.playable })
        assertFalse(before[499].available)
        store.removeItem("music",id,before[500].occurrenceIdentity)
        assertEquals(before[501].occurrenceIdentity,snapshot()[500].occurrenceIdentity)
        assertEquals("fixture-00500",before[500].occurrenceIdentity)
    }
}
