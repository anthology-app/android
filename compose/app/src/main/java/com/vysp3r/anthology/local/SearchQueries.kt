package com.vysp3r.anthology.local

import android.icu.lang.UCharacter
import com.vysp3r.anthology.PublicLinks
import io.requery.android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject

/** User-entered search history has its own device-local table and privacy settings. */
internal class SearchQueries(private val db: SQLiteDatabase) {
    private val settings = LibraryRecords(db)

    fun paused() = settings.setting("search_history_paused") == "true"
    fun liveEnabled() = settings.setting("live_search_suggestions") == "true"

    fun configure(paused: Boolean?, live: Boolean?) {
        paused?.let { settings.setting("search_history_paused", it.toString()) }
        live?.let { settings.setting("live_search_suggestions", it.toString()) }
    }

    fun remember(mode: String, query: String) {
        val trimmed = query.trim()
        if (paused() || !valid(trimmed)) return
        db.execSQL("""
            INSERT INTO android_search_queries(mode,key,query,searched_at) VALUES(?,?,?,?)
            ON CONFLICT(mode,key) DO UPDATE SET query=excluded.query,
                searched_at=MAX(android_search_queries.searched_at+1,excluded.searched_at),
                use_count=MIN(android_search_queries.use_count+1,10000)
        """.trimIndent(), arrayOf(mode, fold(trimmed), trimmed, System.currentTimeMillis()))
        db.execSQL("""
            DELETE FROM android_search_queries WHERE mode=? AND key IN (
                SELECT key FROM android_search_queries WHERE mode=? ORDER BY searched_at DESC,rowid DESC LIMIT -1 OFFSET 50
            )
        """.trimIndent(), arrayOf(mode, mode))
    }

    fun remove(mode: String, query: String) {
        db.execSQL("DELETE FROM android_search_queries WHERE mode=? AND key=?", arrayOf(mode, fold(query.trim())))
    }

    fun clear() = db.execSQL("DELETE FROM android_search_queries")

    fun suggestions(mode: String, query: String): JSONArray {
        val trimmed = query.trim()
        if (trimmed.isNotEmpty() && !valid(trimmed)) return JSONArray()
        val key = fold(trimmed)
        val history = db.rawQuery("""
            SELECT query,searched_at,use_count FROM android_search_queries
            WHERE mode=? AND (?='' OR instr(key,?)>0)
            ORDER BY searched_at DESC,rowid DESC LIMIT CASE WHEN ?='' THEN 8 ELSE 50 END
        """.trimIndent(), arrayOf(mode, key, key, key)).use { rows ->
            buildList {
                while (rows.moveToNext()) add(Match(rows.getString(0), "history", rows.getLong(1), rows.getInt(2)))
            }
        }
        if (trimmed.isEmpty()) return results(history)

        val titles = db.rawQuery("""
            WITH library_matches(title,key) AS (
                SELECT m.title,anthology_fold(m.title) FROM likes l JOIN media m ON m.id=l.media_id
                    WHERE l.mode=? AND instr(anthology_fold(m.title),?)>0
                UNION ALL SELECT title,anthology_fold(title) FROM playlists
                    WHERE mode=? AND instr(anthology_fold(title),?)>0
                UNION ALL SELECT m.title,anthology_fold(m.title) FROM playlists p JOIN playlist_entries e ON e.playlist_id=p.id
                    JOIN media m ON m.id=e.media_id WHERE p.mode=? AND e.unavailable=0 AND instr(anthology_fold(m.title),?)>0
            )
            SELECT MIN(title) FROM library_matches GROUP BY key
            ORDER BY CASE WHEN key=? THEN 0 WHEN instr(key,?)=1 THEN 1 ELSE 2 END,key LIMIT 16
        """.trimIndent(), arrayOf(mode, key, mode, key, mode, key, key, key)).use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    val title = rows.getString(0).trim()
                    if (valid(title)) add(Match(title, "library"))
                }
            }
        }
        val now = System.currentTimeMillis()
        val ranked = (history + titles).sortedWith(compareBy<Match> {
            when {
                it.key == key -> 0
                it.key.startsWith(key) -> 1
                else -> 2
            }
        }.thenByDescending { it.score(now) }.thenByDescending { it.searchedAt }.thenBy { it.key })
        return results(ranked.distinctBy(Match::key))
    }

    private fun results(matches: List<Match>) = JSONArray(
        matches.take(8).map { JSONObject().put("text", it.text).put("source", it.source) }
    )

    private data class Match(val text: String, val source: String, val searchedAt: Long = 0, val uses: Int = 0) {
        val key = fold(text)
        fun score(now: Long) = uses.coerceAtMost(20) * 2 + (30 - (now - searchedAt).coerceAtLeast(0) / 86_400_000.0).coerceAtLeast(0.0)
    }

    companion object {
        internal fun valid(query: String) = query.length in 1..200 && !query.isBlank() &&
            query.none(Char::isISOControl) && !PublicLinks.looksLikeLink(query)
        private fun fold(query: String) = UCharacter.foldCase(query, true)
    }
}
