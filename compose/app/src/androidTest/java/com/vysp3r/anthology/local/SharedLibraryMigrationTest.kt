package com.vysp3r.anthology.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.vysp3r.anthology.NativeSecurity
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/** Real v1 SQLite fixtures exercise the actual transactional OpenHelper migration. */
class SharedLibraryMigrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val names = mutableListOf<String>()
    private fun name() = "shared-migration-${UUID.randomUUID()}.sqlite".also { names += it }
    @After fun clean() { names.forEach(context::deleteDatabase) }
    private fun media(id: String="abcdefghijk") = JSONObject().put("id",id).put("type","song").put("title","Synthetic song").put("artist","Fixture artist").put("artistId","UC_fixture").put("durationSeconds",180)
    private fun legacy(name: String,corrupt: Boolean=false) {
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name),null).use { db ->
            db.execSQL("CREATE TABLE records(surface TEXT NOT NULL,collection TEXT NOT NULL,id TEXT NOT NULL,value TEXT NOT NULL,updated INTEGER NOT NULL,PRIMARY KEY(surface,collection,id))")
            db.execSQL("CREATE TABLE playlists(surface TEXT NOT NULL,id TEXT NOT NULL,name TEXT NOT NULL,created INTEGER NOT NULL,PRIMARY KEY(surface,id))")
            db.execSQL("CREATE TABLE playlist_items(surface TEXT NOT NULL,playlist TEXT NOT NULL,id TEXT NOT NULL,position INTEGER NOT NULL,value TEXT NOT NULL,PRIMARY KEY(surface,playlist,id),FOREIGN KEY(surface,playlist) REFERENCES playlists(surface,id) ON DELETE CASCADE)")
            db.execSQL("CREATE TABLE receipts(id TEXT PRIMARY KEY,request TEXT NOT NULL,value TEXT NOT NULL)")
            db.execSQL("CREATE TABLE settings(id TEXT PRIMARY KEY,value TEXT NOT NULL)")
            db.execSQL("INSERT INTO playlists VALUES('music','local-fixture','Original playlist',100)")
            for((index,key) in listOf("occurrence-a","occurrence-b").withIndex()) db.execSQL("INSERT INTO playlist_items VALUES('music','local-fixture',?,?,?)",arrayOf<Any?>(key,index,media().toString()))
            for(collection in listOf("likes","history","positions","follows")) {
                val value=if(collection=="follows") JSONObject().put("subjectId","UC_fixture").put("payload",JSONObject().put("id","UC_fixture").put("type","artist").put("title","Fixture artist"))
                    else JSONObject().put("subjectId","abcdefghijk").put("payload",media()).put("positionSeconds",42.25).put("completed",false).put("plays",7)
                db.execSQL("INSERT INTO records VALUES('music',?,?,?,1234)",arrayOf(collection,if(collection=="follows") "UC_fixture" else "abcdefghijk",if(corrupt && collection=="likes") "invalid-json" else value.toString()))
            }
            db.execSQL("INSERT INTO settings VALUES('queue:music',?)",arrayOf(JSONObject().put("items",JSONArray().put(media())).put("index",0).put("position",17.5).toString()))
            db.execSQL("INSERT INTO settings VALUES('fixture-local-setting','retained')")
            db.execSQL("INSERT INTO receipts VALUES('old-operation','signature','{\"ok\":true}')")
            db.version=1
        }
    }
    @Test fun migratesDataCountsOccurrencesQueuesAndOwnershipWithoutTouchingDownloads() {
        NativeSecurity.ensureLocal(context)
        val owner=NativeSecurity.localOwner(context)!!.toString()
        val file=java.io.File(context.filesDir,"migration-download-${UUID.randomUUID()}").apply { writeText("synthetic downloaded content") }
        val name=name(); legacy(name)
        try {
            LocalLibrary(context,name).use { library ->
                val value=library.bootstrap("music").getJSONObject("library")
                assertEquals(1,value.getJSONArray("likes").length()); assertEquals(1,value.getJSONArray("follows").length())
                val history=value.getJSONArray("history").getJSONObject(0)
                assertEquals(7L,history.getLong("plays")); assertEquals(42.25,history.getDouble("positionSeconds"),0.001)
                val playlist=value.getJSONArray("playlists").getJSONObject(0).getString("id")
                val entries=library.action("music",JSONObject().put("action","playlist-items").put("playlistId",playlist))!!.getJSONArray("items")
                assertEquals(2,entries.length()); assertEquals(entries.getJSONObject(0).getString("id"),entries.getJSONObject(1).getString("id"))
                assertNotEquals(entries.getJSONObject(0).getString("entryId"),entries.getJSONObject(1).getString("entryId"))
                val queue=library.action("music",JSONObject().put("action","queue"))!!
                assertEquals(17.5,queue.getDouble("position"),0.001); assertEquals(1,queue.getJSONArray("items").length())
                assertTrue(library.receipt("old-operation")!!.getBoolean("ok"))
                library.databaseForTests().rawQuery("SELECT value FROM settings WHERE id='fixture-local-setting'",emptyArray()).use { assertTrue(it.moveToFirst()); assertEquals("retained",it.getString(0)) }
                library.databaseForTests().rawQuery("SELECT COUNT(*) FROM android_legacy_records",emptyArray()).use { it.moveToFirst(); assertEquals(4,it.getInt(0)) }
                assertEquals(0,library.bootstrap("video").getJSONObject("library").getJSONArray("likes").length())
                assertEquals(12,library.databaseForTests().version)
            }
            assertEquals(owner,NativeSecurity.localOwner(context)!!.toString()); assertEquals("synthetic downloaded content",file.readText())
            LocalLibrary(context,name).use { assertEquals(7L,it.bootstrap("music").getJSONObject("library").getJSONArray("history").getJSONObject(0).getLong("plays")) }
        } finally { file.delete() }
    }
    @Test fun explicitClearAlsoRemovesRetainedLegacyActivityButKeepsOtherRecoveryRows() {
        val name=name(); legacy(name)
        LocalLibrary(context,name).use { library ->
            library.action("music",JSONObject().put("action","clear-history"))
            library.databaseForTests().rawQuery("SELECT COUNT(*) FROM android_legacy_records WHERE collection IN ('history','positions')",emptyArray()).use { it.moveToFirst(); assertEquals(0,it.getInt(0)) }
            library.databaseForTests().rawQuery("SELECT COUNT(*) FROM android_legacy_records WHERE collection IN ('likes','follows')",emptyArray()).use { it.moveToFirst(); assertEquals(2,it.getInt(0)) }
        }
    }
    @Test fun addingLocalPinsToVersion11RetainsSearchHistoryAndPlaylists() {
        val name = name()
        val playlist = LocalLibrary(context, name).use { library ->
            val created = library.action("music", JSONObject().put("action", "create-playlist").put("name", "Existing playlist"))
                ?.getJSONObject("playlist")?.getString("id") ?: error("Could not create playlist fixture")
            library.rememberSearch("music", "Previously submitted search")
            // The pin table is the only schema change from the v11 fixture.
            val db = library.databaseForTests()
            db.execSQL("DROP TABLE android_library_pins")
            db.version = 11
            created
        }
        LocalLibrary(context, name).use { library ->
            assertEquals(12, library.databaseForTests().version)
            val suggestions = library.action("music", JSONObject().put("action", "suggestions").put("query", ""))
                ?.getJSONArray("suggestions")
            assertEquals("Previously submitted search", suggestions?.getJSONObject(0)?.getString("text"))
            val pins = library.action("music", JSONObject().put("action", "set-library-pin")
                .put("kind", "playlist").put("id", playlist).put("pinned", true))?.getJSONArray("items")
            assertEquals("Existing playlist", pins?.getJSONObject(0)?.getString("title"))
        }
    }
    @Test fun theSameLegacyPlaylistUuidInMusicAndVideoKeepsBothLibrariesAndTheirEntries() {
        val name=name(); legacy(name)
        val old="local-11111111-1111-4111-8111-111111111111"
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path,null,SQLiteDatabase.OPEN_READWRITE).use { db ->
            for(route in listOf("music","video")) {
                db.execSQL("INSERT INTO playlists VALUES(?,?,?,100)",arrayOf(route,old,"$route original title"))
                val item=media(if(route=="music") "bbbbbbbbbbb" else "ccccccccccc")
                db.execSQL("INSERT INTO playlist_items VALUES(?,?,?,0,?)",arrayOf(route,old,item.getString("id"),item.toString()))
            }
        }
        LocalLibrary(context,name).use { library ->
            val music=library.action("music",JSONObject().put("action","playlist-items").put("playlistId",old))!!
            val video=library.action("video",JSONObject().put("action","playlist-items").put("playlistId",old))!!
            assertEquals("music original title",music.getJSONObject("playlist").getString("title"))
            assertEquals("video original title",video.getJSONObject("playlist").getString("title"))
            assertNotEquals(music.getJSONObject("playlist").getString("sharedPlaylistId"),video.getJSONObject("playlist").getString("sharedPlaylistId"))
            assertEquals("bbbbbbbbbbb",music.getJSONArray("items").getJSONObject(0).getString("id"))
            assertEquals("ccccccccccc",video.getJSONArray("items").getJSONObject(0).getString("id"))
            assertEquals(2,library.bootstrap("music").getJSONObject("library").getJSONArray("playlists").length())
            assertEquals(1,library.bootstrap("video").getJSONObject("library").getJSONArray("playlists").length())
        }
    }
    @Test fun failedMigrationRollsBackAndCanRetryAfterRepair() {
        val name=name(); legacy(name,true)
        try { LocalLibrary(context,name).use { it.bootstrap("music") }; fail("Corrupt input was silently discarded") } catch(_:Exception) { }
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path,null,SQLiteDatabase.OPEN_READWRITE).use { db ->
            assertEquals(1,db.version)
            db.rawQuery("SELECT value FROM records WHERE collection='likes'",emptyArray()).use { assertTrue(it.moveToFirst()); assertEquals("invalid-json",it.getString(0)) }
            db.execSQL("UPDATE records SET value=? WHERE collection='likes'",arrayOf(JSONObject().put("subjectId","abcdefghijk").put("payload",media()).toString()))
        }
        LocalLibrary(context,name).use { assertEquals(1,it.bootstrap("music").getJSONObject("library").getJSONArray("likes").length()) }
    }
    @Test fun maintainedSQLiteSupportsDesktopFunctionsAndConstraintsOnEverySupportedApi() {
        LocalLibrary(context,name()).use { library ->
            val db=library.databaseForTests()
            db.rawQuery("SELECT sqlite_version(),anthology_fold('Straße'),json_extract('{\"n\":3}','$.n')",emptyArray()).use { assertTrue(it.moveToFirst()); assertEquals("strasse",it.getString(1)); assertEquals(3,it.getInt(2)) }
            db.execSQL("CREATE TEMP TABLE fixture_upsert(id INTEGER PRIMARY KEY,value INTEGER CHECK(value>=0))")
            db.execSQL("INSERT INTO fixture_upsert VALUES(1,1) ON CONFLICT(id) DO UPDATE SET value=excluded.value")
            db.execSQL("INSERT INTO fixture_upsert VALUES(1,2) ON CONFLICT(id) DO UPDATE SET value=excluded.value")
            db.rawQuery("UPDATE fixture_upsert SET value=3 WHERE id=1 RETURNING value",emptyArray()).use { assertTrue(it.moveToFirst()); assertEquals(3,it.getInt(0)) }
        }
    }
}
