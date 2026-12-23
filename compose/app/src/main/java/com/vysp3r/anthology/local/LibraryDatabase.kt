package com.vysp3r.anthology.local

import android.content.Context
import android.icu.lang.UCharacter
import io.requery.android.database.sqlite.SQLiteDatabase
import io.requery.android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray

/** One maintained SQLite build on every supported API level; the desktop SQL is unmodified. */
internal class LibraryDatabase(private val app: Context, name: String) : SQLiteOpenHelper(app, name, null, 12) {
    init { setWriteAheadLoggingEnabled(true) }

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
        db.rawQuery("PRAGMA secure_delete=ON",emptyArray()).use { it.moveToFirst() }
        db.rawQuery("PRAGMA busy_timeout=5000",emptyArray()).use { it.moveToFirst() }
        db.addFunction("anthology_fold", 1, { args, result ->
            result.set(UCharacter.foldCase(args.getString(0) ?: "", true))
        }, SQLiteDatabase.Function.FLAG_DETERMINISTIC)
        // Refuse an accidentally substituted system/old engine before any migration writes.
        db.rawQuery("SELECT json_valid('{}'), sqlite_version(), anthology_fold('Straße')", emptyArray()).use {
            check(it.moveToFirst() && it.getInt(0) == 1 && it.getString(2) == "strasse") { "Library SQLite capabilities unavailable" }
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        createShared(db)
        createDeviceExtensions(db)
        createSearchQueries(db)
        createPins(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(oldVersion in setOf(1, 9, 10, 11) && newVersion == 12) { "Unsupported local library migration; original data retained" }
        if (oldVersion >= 9) {
            if (oldVersion == 9) createDeviceExtensions(db)
            if (oldVersion < 11) createSearchQueries(db)
            createPins(db)
            return
        }
        // SQLiteOpenHelper encloses this entire upgrade, including the import, in one transaction.
        for (table in listOf("records", "playlists", "playlist_items", "settings", "receipts"))
            db.execSQL("ALTER TABLE $table RENAME TO android_legacy_$table")
        createShared(db)
        createDeviceExtensions(db)
        createSearchQueries(db)
        createPins(db)
        LibraryRecords(db).importLegacy()
        db.execSQL("INSERT INTO android_migrations(id,completed_at) VALUES('json-v1-to-desktop-v9',?)", arrayOf<Any?>(System.currentTimeMillis()))
        db.rawQuery("PRAGMA foreign_key_check", emptyArray()).use { check(!it.moveToFirst()) { "Migration relationships failed; original data retained" } }
    }

    private fun createPins(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE android_library_pins(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                playlist_id TEXT UNIQUE REFERENCES playlists(id) ON DELETE CASCADE,
                follow_id TEXT UNIQUE REFERENCES follows(id) ON DELETE CASCADE,
                CHECK ((playlist_id IS NULL) <> (follow_id IS NULL))
            )
        """.trimIndent())
    }

    private fun createSearchQueries(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE android_search_queries(
                mode TEXT NOT NULL CHECK(mode IN ('music','video')),
                key TEXT NOT NULL,
                query TEXT NOT NULL,
                searched_at INTEGER NOT NULL,
                use_count INTEGER NOT NULL DEFAULT 1,
                PRIMARY KEY(mode,key)
            )
        """.trimIndent())
    }

    private fun createDeviceExtensions(db: SQLiteDatabase) {
        // These tables are device-local; schema 9/protocol 1 assets remain unchanged.
        db.execSQL("CREATE TABLE android_media_contexts(media_id TEXT NOT NULL REFERENCES media(id) ON DELETE CASCADE,mode TEXT NOT NULL CHECK(mode IN ('music','video')),kind TEXT NOT NULL CHECK(kind IN ('song','music-video','video','live')),PRIMARY KEY(media_id,mode))")
        db.execSQL("INSERT INTO android_media_contexts SELECT m.id,a.surface,CASE WHEN m.is_live=1 THEN 'live' WHEN a.surface='video' THEN 'video' WHEN json_extract(a.value,'$.type') IN ('video','music-video') THEN 'music-video' ELSE 'song' END FROM android_media_metadata a JOIN media m ON m.service_id=a.id WHERE a.kind='media'")
        db.execSQL("INSERT OR IGNORE INTO android_media_contexts SELECT id,CASE WHEN kind='song' THEN 'music' ELSE 'video' END,kind FROM media")
        db.execSQL("CREATE TRIGGER android_media_context_insert AFTER INSERT ON media BEGIN INSERT INTO android_media_contexts VALUES(NEW.id,CASE WHEN NEW.kind='song' THEN 'music' ELSE 'video' END,NEW.kind) ON CONFLICT(media_id,mode) DO NOTHING; END")
        db.execSQL("CREATE TRIGGER android_media_context_update AFTER UPDATE ON media BEGIN INSERT INTO android_media_contexts VALUES(NEW.id,CASE WHEN NEW.kind='song' THEN 'music' ELSE 'video' END,NEW.kind) ON CONFLICT(media_id,mode) DO NOTHING; END")
        db.execSQL("CREATE TABLE android_subscription_channels(creator_id TEXT PRIMARY KEY REFERENCES creators(id) ON DELETE CASCADE,follow_id TEXT NOT NULL,source_follow TEXT NOT NULL,cursor TEXT,exhausted INTEGER NOT NULL DEFAULT 0,checked_at INTEGER NOT NULL DEFAULT 0,next_attempt INTEGER NOT NULL DEFAULT 0,failures INTEGER NOT NULL DEFAULT 0,pages INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE android_subscription_items(creator_id TEXT NOT NULL REFERENCES creators(id) ON DELETE CASCADE,media_id TEXT NOT NULL REFERENCES media(id) ON DELETE CASCADE,published_at INTEGER NOT NULL DEFAULT 0,seen_at INTEGER NOT NULL,PRIMARY KEY(creator_id,media_id))")
        db.execSQL("CREATE INDEX android_subscription_recent ON android_subscription_items(published_at DESC,seen_at DESC)")
        db.execSQL("CREATE TRIGGER android_subscription_unfollow AFTER DELETE ON follows BEGIN DELETE FROM android_subscription_items WHERE creator_id=OLD.creator_id; DELETE FROM android_subscription_channels WHERE creator_id=OLD.creator_id; END")
    }

    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        error("Library schema is newer than this application; install the current version")
    }

    private fun createShared(db: SQLiteDatabase) {
        executeAsset(db, "schema-v8.statements.json")
        executeAsset(db, "sync-v1.statements.json")
        db.execSQL("CREATE TABLE android_media_metadata(surface TEXT NOT NULL,kind TEXT NOT NULL,id TEXT NOT NULL,value TEXT NOT NULL,PRIMARY KEY(surface,kind,id))")
        db.execSQL("CREATE TABLE android_receipts(id TEXT PRIMARY KEY,request TEXT NOT NULL,value TEXT NOT NULL)")
        db.execSQL("CREATE TABLE android_migrations(id TEXT PRIMARY KEY,completed_at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE android_aliases(surface TEXT NOT NULL,kind TEXT NOT NULL,legacy_id TEXT NOT NULL,shared_id TEXT NOT NULL,PRIMARY KEY(surface,kind,legacy_id))")
        db.execSQL("CREATE TABLE android_play_receipts(mode TEXT NOT NULL,play_id TEXT NOT NULL,media_id TEXT NOT NULL,session TEXT NOT NULL,last_checkpoint INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(mode,play_id))")
        db.execSQL("CREATE TABLE android_sessions(mode TEXT NOT NULL,media_id TEXT NOT NULL,play_id TEXT NOT NULL,started_at INTEGER NOT NULL,PRIMARY KEY(mode,media_id))")
    }

    private fun executeAsset(db: SQLiteDatabase, asset: String) {
        val statements = JSONArray(app.assets.open("shared/$asset").bufferedReader().use { it.readText() })
        for (i in 0 until statements.length()) db.execSQL(statements.getString(i))
    }
}
