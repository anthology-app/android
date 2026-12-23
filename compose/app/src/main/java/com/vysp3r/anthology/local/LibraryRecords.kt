package com.vysp3r.anthology.local

import io.requery.android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Relational library adapter. Android JSON documents are presentation values, never the sync model. */
internal class LibraryRecords(private val db: SQLiteDatabase) {
    private fun now() = System.currentTimeMillis() * 1000
    private fun uuid(key: String) = UUID.nameUUIDFromBytes(key.toByteArray(Charsets.UTF_8)).toString()
    private fun scalar(sql: String, vararg values: String): String? = db.rawQuery(sql, values).use { if (it.moveToFirst() && !it.isNull(0)) it.getString(0) else null }
    private fun objects(sql: String, vararg args: String, row: (android.database.Cursor) -> JSONObject): List<JSONObject> = db.rawQuery(sql, args).use { c -> buildList { while (c.moveToNext()) add(row(c)) } }
    private fun extra(route: String, kind: String, id: String): JSONObject = scalar("SELECT value FROM android_media_metadata WHERE surface=? AND kind=? AND id=?", route, kind, id)?.let(::JSONObject) ?: JSONObject()
    private fun putExtra(route: String, kind: String, id: String, value: JSONObject) = db.execSQL("INSERT INTO android_media_metadata(surface,kind,id,value) VALUES(?,?,?,?) ON CONFLICT(surface,kind,id) DO UPDATE SET value=excluded.value", arrayOf<Any?>(route, kind, id, value.toString()))
    private fun mediaId(id: String): String = scalar("SELECT id FROM media WHERE provider='youtube' AND service_id=?", id) ?: throw IllegalArgumentException("Media is unavailable in the local library")
    private fun listId(route: String, id: String): String = scalar("SELECT id FROM playlists WHERE mode=? AND id=?", route, id)
        ?: scalar("SELECT shared_id FROM android_aliases WHERE surface=? AND kind='playlist' AND legacy_id=?", route, id)
        ?: throw IllegalArgumentException("Playlist is unavailable in the local library")

    private val metadataQuery = """
        SELECT m.service_id,m.title,m.duration,m.is_live,m.artwork_uri,
            CASE ?1 WHEN 'music' THEN m.music_byline ELSE m.video_byline END,
            a.value,context.kind,p.seconds,p.completed,
            (SELECT json_group_array(json_object('id',service_id,'type',kind,'name',name,'artwork',artwork_uri))
             FROM (SELECT c.service_id,c.kind,c.name,c.artwork_uri
                   FROM creators c JOIN media_creators mc ON mc.creator_id=c.id
                   WHERE mc.media_id=m.id ORDER BY c.kind,c.id))
        FROM media m
        LEFT JOIN android_media_metadata a ON a.surface=?1 AND a.kind='media' AND a.id=m.service_id
        LEFT JOIN android_media_contexts context ON context.media_id=m.id AND context.mode=?1
        LEFT JOIN positions p ON p.media_id=m.id AND p.mode=?1
        WHERE m.provider='youtube'
    """.trimIndent()

    private fun metadataDocument(route: String, row: android.database.Cursor): JSONObject {
        val service = row.getString(0)
        val live = row.getInt(3) != 0
        val document = row.getString(6)?.let(::JSONObject) ?: JSONObject()
        document.remove("positionSeconds")
        document.remove("completed")
        document.put("id", service).put("mediaId", service)
            .put("type", row.getString(7) ?: if (live) "live" else if (route == "music") "song" else "video")
            .put("title", row.getString(1)).put("durationSeconds", row.getDouble(2)).put("isLive", live)
        row.getString(4)?.takeIf(LocalLibrary::publicArtwork)?.let { document.put("artwork", it) }
        row.getString(5)?.takeIf(String::isNotBlank)?.let { document.put(if (route == "music") "artist" else "channel", it) }
        val credits = JSONArray(row.getString(10))
        val artists = JSONArray()
        var channel: JSONObject? = null
        for (index in 0 until credits.length()) {
            val credit = credits.getJSONObject(index)
            credit.put("title", credit.getString("name"))
            if (credit.isNull("artwork")) credit.remove("artwork")
            if (credit.getString("type") == "artist") artists.put(credit)
            else if (channel == null) channel = credit
        }
        if (artists.length() > 0) document.put("artists", artists).put("artistId", artists.getJSONObject(0).getString("id"))
        channel?.let { document.put("channelId", it.getString("id")).put("channel", it.getString("name")) }
        if (!row.isNull(8)) document.put("positionSeconds", row.getDouble(8)).put("completed", row.getInt(9) != 0)
        return document
    }

    fun metadata(route: String, serviceId: String): JSONObject? =
        db.rawQuery("$metadataQuery AND m.service_id=?2", arrayOf(route, serviceId)).use {
            if (it.moveToFirst()) metadataDocument(route, it) else null
        }

    // Resolve membership once inside the read transaction. Repeating the history /
    // playlist unions for every page made a full refresh increasingly expensive.
    // Only the lightweight ID cursor spans the snapshot. Fetch metadata in batches.
    private fun snapshotMetadata(route: String, scope: String): Map<String, JSONObject> = buildMap {
        val ids = ArrayList<String>(128)
        fun fetchPage() {
            if (ids.isEmpty()) return
            val placeholders = ids.joinToString(",") { "?" }
            db.rawQuery("$metadataQuery AND m.service_id IN ($placeholders)", arrayOf(route, *ids.toTypedArray())).use { rows ->
                while (rows.moveToNext()) put(rows.getString(0), metadataDocument(route, rows))
            }
            ids.clear()
        }
        db.rawQuery("SELECT m.service_id FROM media m WHERE m.provider='youtube' AND ($scope) ORDER BY m.service_id",
            arrayOf(route)).use { cursor ->
            while (cursor.moveToNext()) {
                ids.add(cursor.getString(0))
                if (ids.size == 128) fetchPage()
            }
            fetchPage()
        }
    }

    fun remember(route: String, raw: JSONObject, onMetadataChanged: (() -> Unit)? = null): String {
        val clean = LocalLibrary.metadata(raw)
        val service = clean.optString("id"); require(service.isNotBlank() && service.length <= 256)
        val previous = metadata(route, service)
        if (previous != null && clean.optString("publishedText").endsWith(" ago") && clean.optString("publishedText")==previous.optString("publishedText") && previous.optLong("publishedAt")>0)
            clean.put("publishedAt",previous.getLong("publishedAt"))
        val old = previous ?: JSONObject().put("id", service)
        var changed = previous == null
        for (key in clean.keys()) {
            if (key == "durationSeconds" && clean.optDouble(key) == 0.0 && old.optDouble(key) > 0) continue
            val value = clean.get(key)
            if (!changed && old.opt(key)?.toString() != value.toString()) {
                // Hydrated credits include fields added by metadataDocument. Compare the stored
                // artist payload when playback sends back the same queue credits.
                changed = key != "artists" || onMetadataChanged == null ||
                    extra(route, "media", service).optJSONArray("artists")?.toString() != value.toString()
            }
            old.put(key, value)
        }
        if(!changed) return mediaId(service).also { rememberContext(route, it, clean) }
        val id = scalar("SELECT id FROM media WHERE provider='youtube' AND service_id=?", service) ?: uuid("youtube:$service")
        val t = now()
        val live = old.optBoolean("isLive", old.optBoolean("is_live"))
        val kind = if (live) "live" else if (route == "music" || old.optString("type") in setOf("song", "track", "audio")) "song" else "video"
        val byline = old.optString(if (route == "music") "artist" else "channel").ifBlank { old.optString("author") }
        db.execSQL("""INSERT INTO media(id,provider,service_id,kind,title,duration,is_live,created_at,modified_at,artwork_uri,music_byline,video_byline)
            VALUES(?,'youtube',?,?,?,?,?,?,?,?,?,?) ON CONFLICT(provider,service_id) DO UPDATE SET
            title=CASE WHEN excluded.title<>'' THEN excluded.title ELSE media.title END,
            duration=CASE WHEN excluded.duration>0 THEN excluded.duration ELSE media.duration END,
            is_live=excluded.is_live,artwork_uri=COALESCE(excluded.artwork_uri,media.artwork_uri),
            music_byline=COALESCE(excluded.music_byline,media.music_byline),video_byline=COALESCE(excluded.video_byline,media.video_byline),
            modified_at=MAX(media.modified_at+1,excluded.modified_at),revision=media.revision+1""".trimIndent(),
            arrayOf<Any?>(id, service, kind, old.optString("title", service), old.optDouble("durationSeconds", 0.0), if (live) 1 else 0, t, t,
                old.optString("artwork").takeIf(LocalLibrary::publicArtwork), if (route == "music") byline else null, if (route == "video") byline else null))
        putExtra(route, "media", service, LocalLibrary.metadata(old))
        rememberContext(route, id, old)
        val creators = mutableListOf<JSONObject>()
        old.optString("channelId").takeIf { it.isNotBlank() }?.let { creators += JSONObject().put("id", it).put("type", "channel").put("name", old.optString("channel", old.optString("author"))) }
        old.optString("artistId").takeIf { it.isNotBlank() }?.let { creators += JSONObject().put("id", it).put("type", "artist").put("name", old.optString("artist")) }
        old.optJSONArray("artists")?.let { artists -> for (i in 0 until artists.length()) artists.optJSONObject(i)?.let { creators += JSONObject(it.toString()).put("type", "artist") } }
        for (creator in creators) if (creator.optString("id").isNotBlank()) {
            val creatorId = rememberCreator(route, creator)
            db.execSQL("INSERT OR IGNORE INTO media_creators(id,media_id,creator_id,created_at,modified_at) VALUES(?,?,?,?,?)", arrayOf<Any?>(uuid("credit:$id:$creatorId"), id, creatorId, t, t))
        }
        onMetadataChanged?.invoke()
        return id
    }

    private fun rememberContext(route: String, id: String, raw: JSONObject) {
        val kind = if (raw.optBoolean("isLive", raw.optBoolean("is_live"))) "live"
            else if (route == "video") "video" else if (raw.optString("type") in setOf("video", "music-video")) "music-video" else "song"
        db.execSQL("INSERT INTO android_media_contexts(media_id,mode,kind) VALUES(?,?,?) ON CONFLICT(media_id,mode) DO UPDATE SET kind=excluded.kind", arrayOf<Any?>(id,route,kind))
    }

    private fun rememberCreator(route: String, raw: JSONObject): String {
        val service = raw.optString("id").ifBlank { raw.optString("subjectId") }; require(service.isNotBlank() && service.length <= 256)
        val kind = if (route == "music" && raw.optString("type") != "channel") "artist" else "channel"
        val id = scalar("SELECT id FROM creators WHERE provider='youtube' AND service_id=? AND kind=?", service, kind) ?: uuid("youtube:$kind:$service")
        val t = now(); val name = raw.optString("name", raw.optString("title", service))
        db.execSQL("INSERT INTO creators(id,provider,service_id,kind,name,artwork_uri,created_at,modified_at) VALUES(?,'youtube',?,?,?,?,?,?) ON CONFLICT(provider,service_id,kind) DO UPDATE SET name=excluded.name,artwork_uri=COALESCE(excluded.artwork_uri,creators.artwork_uri),modified_at=MAX(creators.modified_at+1,excluded.modified_at),revision=creators.revision+1",
            arrayOf<Any?>(id, service, kind, name, raw.optString("artwork").takeIf(LocalLibrary::publicArtwork), t, t))
        putExtra(route, "creator", service, LocalLibrary.metadata(raw))
        return id
    }

    fun records(route: String, collection: String): List<JSONObject> = records(route, collection) { metadata(route, it)!! }

    private fun records(route: String, collection: String, media: (String) -> JSONObject): List<JSONObject> = when (collection) {
        "catalog" -> objects("SELECT service_id,EXISTS(SELECT 1 FROM playlist_entries pe JOIN playlists p ON p.id=pe.playlist_id WHERE pe.media_id=media.id AND p.mode=?) FROM media WHERE EXISTS(SELECT 1 FROM android_media_contexts context WHERE context.media_id=media.id AND context.mode=?) OR id IN (SELECT media_id FROM likes WHERE mode=? UNION SELECT pe.media_id FROM playlist_entries pe JOIN playlists p ON p.id=pe.playlist_id WHERE p.mode=?) ORDER BY modified_at DESC,id",route,route,route,route) { media(it.getString(0)).put("savedInPlaylist",it.getInt(1)!=0) }
        "hiddenCreators" -> objects("SELECT c.service_id,c.kind,c.name FROM feedback f JOIN creators c ON c.id=f.creator_id WHERE f.mode=? AND f.action='hide_creator' ORDER BY f.modified_at DESC,f.id",route) { signal(it.getString(0),JSONObject().put("id",it.getString(0)).put("type",it.getString(1)).put("title",it.getString(2))) }
        "recentCollections" -> objects("SELECT identity,kind,is_local,title,byline,artwork_uri,played_at FROM recent_collections WHERE mode=? ORDER BY played_at DESC,id LIMIT 24",route) {
            JSONObject().put("id",it.getString(0)).put("type",it.getString(1)).put("localPlaylist",it.getInt(2)!=0).put("title",it.getString(3)).put("author",it.getString(4)).put("playedAt",it.getLong(6)/1000).apply { if(!it.isNull(5)) put("artwork",it.getString(5)); if(it.getInt(2)!=0) put("playlistId",it.getString(0)) }
        }
        "likes" -> objects("SELECT m.service_id,l.modified_at FROM likes l JOIN media m ON m.id=l.media_id WHERE l.mode=? ORDER BY l.modified_at DESC,l.id", route) { signal(it.getString(0), media(it.getString(0))).put("updatedAt",it.getLong(1)/1000) }
        "follows" -> objects("SELECT c.service_id,c.kind,c.name,c.artwork_uri,f.modified_at FROM follows f JOIN creators c ON c.id=f.creator_id WHERE c.kind=? ORDER BY f.modified_at DESC,f.id", if (route == "music") "artist" else "channel") {
            val service = it.getString(0)
            signal(service, extra(route, "creator", service).put("id", service).put("type", it.getString(1)).put("title", it.getString(2)).apply { if (!it.isNull(3)) put("artwork", it.getString(3)) }).put("updatedAt",it.getLong(4)/1000)
        }
        "dislikes" -> objects("SELECT m.service_id FROM feedback f JOIN media m ON m.id=f.media_id WHERE f.mode=? AND f.action='not_interested' ORDER BY f.modified_at DESC,f.id", route) { signal(it.getString(0), media(it.getString(0))) }
        "history", "positions" -> objects("""SELECT m.service_id,h.plays,h.played_at,COALESCE(p.seconds,0),COALESCE(p.completed,0) FROM ${if(collection == "history") "history h" else "positions p"}
            JOIN media m ON m.id=${if(collection == "history") "h" else "p"}.media_id
            ${if(collection == "history") "LEFT JOIN positions p ON p.media_id=h.media_id AND p.mode=h.mode" else "LEFT JOIN history h ON h.media_id=p.media_id AND h.mode=p.mode"}
            WHERE ${if(collection == "history") "h" else "p"}.mode=? ORDER BY COALESCE(h.played_at,p.modified_at) DESC,m.id""".trimIndent(), route) {
            val service = it.getString(0); val item = media(service)
            signal(service, item).put("mediaId", service).put("plays", it.getLong(1)).put("updatedAt", it.getLong(2) / 1000)
                .put("positionSeconds", it.getDouble(3)).put("completed", it.getInt(4) != 0).put("durationSeconds", item.optDouble("durationSeconds", 0.0))
        }
        "albums", "savedPlaylists" -> objects("SELECT id,service_id,title,modified_at FROM playlists WHERE mode=? AND source='mirror' ORDER BY modified_at DESC,id", route) {
            val service = it.getString(1); val payload = extra(route, "collection", service).put("id", service).put("title", it.getString(2))
            if (!payload.has("type")) payload.put("type", if(route=="music" && service.startsWith("MPRE")) "album" else "playlist")
            signal(service, payload).put("updatedAt",it.getLong(3)/1000)
        }.filter { (it.getJSONObject("payload").optString("type") == "album") == (collection == "albums") }
        else -> emptyList()
    }
    private fun signal(id: String, payload: JSONObject) = JSONObject().put("subjectId", id).put("payload", payload)
    fun find(route: String, collection: String, id: String): JSONObject? = if (collection == "catalog") metadata(route, id) else records(route, collection).firstOrNull { it.optString("subjectId") == id }
    fun bootstrap(route: String) = JSONObject().put("local", true).put("library", JSONObject().apply {
        val metadata = snapshotMetadata(route, """
            m.id IN (SELECT media_id FROM android_media_contexts WHERE mode=?1
                        UNION SELECT media_id FROM positions WHERE mode=?1
                        UNION SELECT media_id FROM likes WHERE mode=?1
                        UNION SELECT media_id FROM history WHERE mode=?1
                        UNION SELECT media_id FROM feedback WHERE mode=?1 AND action='not_interested'
                        UNION SELECT e.media_id FROM playlist_entries e JOIN playlists l ON l.id=e.playlist_id WHERE l.mode=?1)
        """.trimIndent())
        // Signal payloads are immutable within a snapshot. Only catalog adds
        // a column to the payload itself, so give it its own top-level object.
        fun rows(collection: String) = JSONArray(records(route, collection) { id ->
            val item = metadata.getValue(id)
            if (collection == "catalog") JSONObject(item, item.keys().asSequence().toList().toTypedArray()) else item
        })
        for (collection in COLLECTIONS) put(collection, rows(collection))
        put("playlists", JSONArray(playlists(route)))
        put("positions",rows("positions"))
        put("historyPaused",historyPaused())
        put("recommendationGeneration",recommendationGeneration(route))
        put("recommendationCandidates",runCatching { JSONArray(setting("recommendations:$route") ?: "[]") }.getOrDefault(JSONArray()))
        for(collection in listOf("catalog","hiddenCreators","recentCollections")) put(collection,rows(collection))
    })
    fun playbackActivity(route: String): JSONObject {
        val metadata = snapshotMetadata(route, """
            m.id IN (
                SELECT media_id FROM history WHERE mode=?1
                UNION SELECT media_id FROM positions WHERE mode=?1
            )
        """.trimIndent())
        return JSONObject().apply {
            for (collection in listOf("history", "positions")) {
                put(collection, JSONArray(records(route, collection, metadata::getValue)))
            }
        }
    }
    fun itemStatus(route: String, id: String, creators: JSONArray): JSONObject {
        val library = JSONObject()
        val status = objects("""
            SELECT 'likes',m.service_id,NULL,NULL FROM likes l JOIN media m ON m.id=l.media_id
            WHERE l.mode=?1 AND m.provider='youtube' AND m.service_id=?2
            UNION ALL
            SELECT 'history',m.service_id,NULL,NULL FROM history h JOIN media m ON m.id=h.media_id
            WHERE h.mode=?1 AND m.provider='youtube' AND m.service_id=?2
            UNION ALL
            SELECT 'positions',m.service_id,p.seconds,p.completed FROM positions p JOIN media m ON m.id=p.media_id
            WHERE p.mode=?1 AND m.provider='youtube' AND m.service_id=?2
            UNION ALL
            SELECT 'follows',c.service_id,NULL,NULL FROM follows f JOIN creators c ON c.id=f.creator_id
            WHERE c.provider='youtube' AND c.kind=CASE ?1 WHEN 'music' THEN 'artist' ELSE 'channel' END
                AND c.service_id IN (SELECT ?2 UNION SELECT value FROM json_each(?3))
            UNION ALL
            SELECT CASE COALESCE(json_extract(a.value,'$.type'),
                CASE WHEN ?1='music' AND substr(p.service_id,1,4)='MPRE' THEN 'album' ELSE 'playlist' END)
                WHEN 'album' THEN 'albums' ELSE 'savedPlaylists' END,p.service_id,NULL,NULL
            FROM playlists p LEFT JOIN android_media_metadata a
                ON a.surface=p.mode AND a.kind='collection' AND a.id=p.service_id
            WHERE p.mode=?1 AND p.source='mirror' AND p.service_id=?2
        """.trimIndent(), route, id, creators.toString()) {
            val row = JSONObject().put("collection", it.getString(0)).put("subjectId", it.getString(1))
            if (!it.isNull(2)) row.put("mediaId", it.getString(1)).put("positionSeconds", it.getDouble(2)).put("completed", it.getInt(3) != 0)
            row
        }
        for ((collection, rows) in status.groupBy { it.getString("collection") }) {
            library.put(collection, JSONArray(rows))
        }
        return JSONObject().put("library", library)
    }

    fun searchLibrary(route: String, terms: JSONArray): List<JSONObject> {
        val termJson = terms.toString()
        val media = objects("""
            WITH owned(id) AS (
                SELECT media_id FROM likes WHERE mode=?1
                UNION SELECT media_id FROM history WHERE mode=?1
                UNION SELECT e.media_id FROM playlist_entries e JOIN playlists p ON p.id=e.playlist_id WHERE p.mode=?1
            )
            $metadataQuery AND m.id IN (SELECT id FROM owned) AND NOT EXISTS (
                SELECT 1 FROM json_each(?2) term WHERE instr(
                    anthology_fold(m.title || ' ' || COALESCE(CASE ?1 WHEN 'music' THEN m.music_byline ELSE m.video_byline END,'')
                    || ' ' || COALESCE((SELECT group_concat(c.name,' ') FROM media_creators mc
                        JOIN creators c ON c.id=mc.creator_id WHERE mc.media_id=m.id),'')
                    || ' ' || COALESCE(json_extract(a.value,'$.album'),'')
                    ), term.value)=0
            )
            ORDER BY anthology_fold(m.title),m.service_id
        """.trimIndent(), route, termJson) { metadataDocument(route, it) }
        val lists = objects("""
            SELECT id,title,modified_at,service_id FROM playlists p WHERE mode=?1
            AND NOT EXISTS (SELECT 1 FROM json_each(?2) term WHERE instr(anthology_fold(p.title),term.value)=0)
            ORDER BY anthology_fold(title),id
        """.trimIndent(), route, termJson) {
            if (it.isNull(3)) playlistDocument(route, it.getString(0), it.getString(1), it.getLong(2))
            else mirroredCollection(route, it.getString(3), it.getString(1))
        }
        val creators = objects("""
            SELECT c.service_id,c.kind,c.name,c.artwork_uri FROM creators c JOIN follows f ON f.creator_id=c.id
            WHERE c.kind=CASE ?1 WHEN 'music' THEN 'artist' ELSE 'channel' END
            AND NOT EXISTS (SELECT 1 FROM json_each(?2) term WHERE instr(anthology_fold(c.name),term.value)=0)
            ORDER BY anthology_fold(c.name),c.service_id
        """.trimIndent(), route, termJson) { c ->
            JSONObject().put("id",c.getString(0)).put("type",c.getString(1)).put("title",c.getString(2))
                .apply { if (!c.isNull(3)) put("artwork",c.getString(3)) }
        }
        return lists + creators + media
    }

    fun pins(route: String): List<JSONObject> = objects("""
        SELECT p.id,p.title,p.modified_at,p.service_id,NULL AS kind,NULL AS artwork,pin.id AS ordinal
        FROM android_library_pins pin JOIN playlists p ON p.id=pin.playlist_id WHERE p.mode=?
        UNION ALL
        SELECT c.service_id,c.name,0,NULL,c.kind,c.artwork_uri,pin.id
        FROM android_library_pins pin JOIN follows f ON f.id=pin.follow_id JOIN creators c ON c.id=f.creator_id
        WHERE c.kind=? AND c.provider='youtube'
        ORDER BY ordinal
    """.trimIndent(), route, if (route == "music") "artist" else "channel") {
        when {
            !it.isNull(4) -> JSONObject().put("id", it.getString(0)).put("title", it.getString(1))
                .put("type", it.getString(4)).put("artwork", it.getString(5))
            !it.isNull(3) -> mirroredCollection(route, it.getString(3), it.getString(1))
            else -> playlistDocument(route, it.getString(0), it.getString(1), it.getLong(2))
        }
    }

    fun setPin(route: String, kind: String, id: String, pinned: Boolean) {
        val column: String
        val target: String?
        if (kind == "playlist") {
            column = "playlist_id"
            target = scalar("SELECT id FROM playlists WHERE mode=? AND (id=? OR service_id=?)", route, id, id)
                ?: scalar("SELECT shared_id FROM android_aliases WHERE surface=? AND kind='playlist' AND legacy_id=?", route, id)
        } else {
            require(kind == if (route == "music") "artist" else "channel")
            column = "follow_id"
            target = scalar("SELECT f.id FROM follows f JOIN creators c ON c.id=f.creator_id WHERE c.provider='youtube' AND c.kind=? AND c.service_id=?", kind, id)
        }
        if (pinned) {
            require(target != null) { "Save the playlist or follow the creator before pinning" }
            db.execSQL("INSERT OR IGNORE INTO android_library_pins($column) VALUES(?)", arrayOf<Any?>(target))
        } else if (target != null) {
            db.execSQL("DELETE FROM android_library_pins WHERE $column=?", arrayOf<Any?>(target))
        }
    }

    private fun mirroredCollection(route: String, service: String, title: String): JSONObject =
        extra(route, "collection", service).put("id", service).put("title", title).put("readOnly", true)
            .apply { if (!has("type")) put("type", if (route == "music" && service.startsWith("MPRE")) "album" else "playlist") }

    private fun playlistDocument(route: String, canonical: String, title: String, modified: Long): JSONObject {
        // Keep old local download-plan references usable; SQLite/sync always use the canonical UUID.
        val displayId = scalar("SELECT legacy_id FROM android_aliases WHERE surface=? AND kind='playlist' AND shared_id=? ORDER BY legacy_id LIMIT 1", route, canonical) ?: canonical
        return JSONObject().put("playlistId", displayId).put("id", displayId).put("sharedPlaylistId", canonical)
            .put("name", title).put("title", title).put("type", "playlist").put("localPlaylist", true).put("updatedAt", modified / 1000)
    }

    fun playlists(route: String): List<JSONObject> = objects("SELECT id,title,modified_at FROM playlists WHERE mode=? AND source='local' ORDER BY modified_at DESC,id", route) {
        playlistDocument(route, it.getString(0), it.getString(1), it.getLong(2))
    }
    fun playlist(route: String, id: String) = playlists(route).firstOrNull { it.getString("sharedPlaylistId") == listId(route, id) } ?: throw IllegalArgumentException("Playlist is unavailable in the local library")
    fun createPlaylist(route: String, title: String, id: String = UUID.randomUUID().toString()): String {
        val t = now(); db.execSQL("INSERT OR IGNORE INTO playlists(id,title,mode,source,created_at,modified_at) VALUES(?,?,?,'local',?,?)", arrayOf<Any?>(id, title, route, t, t)); return id
    }
    fun renamePlaylist(route: String, id: String, title: String) {
        db.execSQL("UPDATE playlists SET title=?,modified_at=MAX(modified_at+1,?),revision=revision+1 WHERE id=? AND source='local' AND mode=?", arrayOf<Any?>(title, now(), listId(route, id), route))
    }
    fun deletePlaylist(route: String, id: String) {
        playlist(route,id)
        val sharedId = listId(route, id)
        retainDownloads(sharedId)
        db.execSQL("DELETE FROM playlist_entries WHERE playlist_id=?", arrayOf<Any?>(sharedId))
        db.execSQL("DELETE FROM recent_collections WHERE is_local=1 AND identity=?", arrayOf<Any?>(sharedId))
        db.execSQL("DELETE FROM playlists WHERE id=? AND source='local' AND mode=?", arrayOf<Any?>(sharedId, route))
    }
    /** Called inside the library transaction. Page by occurrence, even when ordinals tie.
     * Load one page of metadata per query instead of one query per occurrence. */
    /** Download continuation needs identity and availability only. In particular
     * a Liked plan must not rebuild history, artists or queue metadata per batch. */
    fun downloadMembers(route: String, kind: String, id: String): JSONArray? {
        val source = when (kind) {
            "liked" -> null
            "local" -> listId(route,id).also {
                require(scalar("SELECT id FROM playlists WHERE mode=? AND id=? AND source='local'",route,it) != null)
            }
            "upstream" -> scalar("SELECT id FROM playlists WHERE mode=? AND service_id=? AND source='mirror' AND refresh_state='ok'",route,id)
                ?: return null
            else -> error("Invalid download source")
        }
        val sql = if (source == null) """
            SELECT m.service_id,COALESCE(json_extract(a.value,'$.available'),1)
            FROM likes l JOIN media m ON m.id=l.media_id
            LEFT JOIN android_media_metadata a ON a.surface=?1 AND a.kind='media' AND a.id=m.service_id
            WHERE l.mode=?1 ORDER BY l.modified_at DESC,l.id
        """ else """
            SELECT m.service_id,pe.unavailable=0 AND COALESCE(json_extract(a.value,'$.available'),1)
            FROM playlist_entries pe LEFT JOIN media m ON m.id=pe.media_id
            LEFT JOIN android_media_metadata a ON a.surface=?1 AND a.kind='media' AND a.id=m.service_id
            WHERE pe.playlist_id=?2 ORDER BY pe.ordinal,pe.id
        """
        val args = if (source == null) arrayOf(route) else arrayOf(route,source)
        return JSONArray(objects(sql,*args) { row ->
            JSONObject().put("id",row.getString(0)).put("available",!row.isNull(0) && row.getInt(1)!=0)
        })
    }

    fun playlistItems(route: String, id: String): List<JSONObject> = buildList {
        val list = listId(route,id)
        var ordinal = -1L
        var entry = ""
        while (true) {
            val page = objects("""SELECT pe.id,m.service_id,pe.title,pe.unavailable,pe.ordinal
                FROM playlist_entries pe LEFT JOIN media m ON m.id=pe.media_id
                WHERE pe.playlist_id=? AND (pe.ordinal,pe.id)>(CAST(? AS INTEGER),?)
                ORDER BY pe.ordinal,pe.id LIMIT 128""", list, ordinal.toString(), entry) { c ->
                ordinal = c.getLong(4)
                entry = c.getString(0)
                JSONObject().put("entryId",entry).put("id",c.getString(1)).put("title",c.getString(2))
                    .put("available",c.getInt(3)==0 && !c.isNull(1))
            }
            if (page.isEmpty()) break
            val keys = JSONArray(page.mapNotNull { it.optString("id").takeIf(String::isNotBlank) })
            val metadata = objects("$metadataQuery AND m.service_id IN (SELECT value FROM json_each(?2))",
                route, keys.toString()) { metadataDocument(route,it) }.associateBy { it.getString("id") }
            for (row in page) {
                val key = row.getString("entryId")
                val source = metadata[row.optString("id")]
                add(if (source == null) row.put("id",key).put("available",false)
                    else JSONObject(source.toString()).put("entryId",key).put("playlistEntryId",key).apply {
                        if (!row.getBoolean("available")) put("available",false)
                    })
            }
            if (page.size < 128) break
        }
    }
    fun addItem(route: String, id: String, raw: JSONObject, occurrence: String = UUID.randomUUID().toString()) {
        val playlistId = listId(route, id); val media = remember(route, raw); val t = now()
        val ordinal = scalar("SELECT COALESCE(MAX(ordinal),-1)+1 FROM playlist_entries WHERE playlist_id=?", playlistId)!!.toLong()
        db.execSQL("INSERT OR IGNORE INTO playlist_entries(id,playlist_id,media_id,title,unavailable,ordinal,created_at,modified_at) VALUES(?,?,?,?,?,?,?,?)", arrayOf<Any?>(occurrence, playlistId, media, raw.optString("title"), if(raw.optBoolean("available",true))0 else 1, ordinal, t, t))
    }
    // A synced deletion permanently retires the entry ID. While Undo is visible
    // only the presentation hides the row. Re-read and decide under one transaction.
    fun resolveRemoval(route: String, body: JSONObject, undo: Boolean): JSONObject {
        val playlist = body.getString("playlistId")
        val id = try { listId(route,playlist) } catch (_: IllegalArgumentException) { null }
        if (id == null || scalar("SELECT id FROM playlists WHERE id=? AND mode=? AND source='local'",id,route) == null)
            return JSONObject().put("missing",true).put("items",JSONArray())
        val entry = body.getString("entryId")
        val rows = playlistItems(route,id)
        val index = rows.indexOfFirst { it.getString("entryId")==entry }
        fun anchor(at: Int) = rows.getOrNull(at)?.getString("entryId").orEmpty()
        val unchanged = index >= 0 && rows[index].getString("id")==body.getString("subjectId") &&
            anchor(index-1)==body.getString("previous") && anchor(index+1)==body.getString("next")
        if (!undo && unchanged)
            db.execSQL("DELETE FROM playlist_entries WHERE id=? AND playlist_id=?", arrayOf<Any?>(entry,id))
        val result = if (undo || !unchanged) rows else rows.filterIndexed { i,_ -> i != index }
        return JSONObject().put("items",JSONArray(result)).put("changed",!unchanged)
    }
    fun removeItem(route: String, playlist: String, occurrenceOrMedia: String, exact: Boolean = true) {
        val id = listId(route, playlist)
        val entry = if (exact) occurrenceOrMedia else scalar("SELECT pe.id FROM playlist_entries pe LEFT JOIN media m ON m.id=pe.media_id WHERE pe.playlist_id=? AND (pe.id=? OR m.service_id=?) ORDER BY CASE WHEN pe.id=? THEN 0 ELSE 1 END,pe.ordinal LIMIT 1", id, occurrenceOrMedia, occurrenceOrMedia, occurrenceOrMedia) ?: return
        db.execSQL("DELETE FROM playlist_entries WHERE id=? AND playlist_id=?", arrayOf<Any?>(entry, id))
    }
    fun reorder(route: String, playlist: String, requested: List<String>) {
        val id = listId(route, playlist); val existing = playlistItems(route, id)
        val used = hashSetOf<String>()
        val entries = requested.map { key -> existing.firstOrNull { it.getString("entryId") !in used && (it.getString("entryId") == key || it.getString("id") == key) }?.getString("entryId")?.also { used += it } ?: throw IllegalArgumentException("Invalid playlist occurrence") }
        require(entries.size == existing.size && entries.toSet().size == existing.size)
        val offset = (scalar("SELECT COALESCE(MAX(ordinal),0)+1 FROM playlist_entries WHERE playlist_id=?", id)!!.toLong())
        db.execSQL("UPDATE playlist_entries SET ordinal=ordinal+? WHERE playlist_id=?", arrayOf<Any?>(offset, id))
        entries.forEachIndexed { ordinal, entry -> db.execSQL("UPDATE playlist_entries SET ordinal=?,modified_at=MAX(modified_at+1,?),revision=revision+1 WHERE id=? AND playlist_id=?", arrayOf<Any?>(ordinal, now(), entry, id)) }
    }
    fun setSignal(route: String, collection: String, service: String, raw: JSONObject, enabled: Boolean) {
        val t = now()
        when (collection) {
            "follows" -> {
                val creator = rememberCreator(route, JSONObject(raw.toString()).put("id", service))
                if (enabled) db.execSQL("INSERT OR IGNORE INTO follows(id,creator_id,created_at,modified_at) VALUES(?,?,?,?)", arrayOf<Any?>(uuid("follow:$creator"), creator, t, t))
                else db.execSQL("DELETE FROM follows WHERE creator_id=?", arrayOf<Any?>(creator))
            }
            "albums", "savedPlaylists" -> {
                if (enabled) {
                    val id = scalar("SELECT id FROM playlists WHERE mode=? AND service_id=?",route,service) ?: UUID.randomUUID().toString()
                    db.execSQL("INSERT INTO playlists(id,title,mode,source,service_id,created_at,modified_at) VALUES(?,?,?,'mirror',?,?,?) ON CONFLICT(mode,service_id) DO UPDATE SET title=excluded.title,modified_at=MAX(playlists.modified_at+1,excluded.modified_at),revision=playlists.revision+1", arrayOf<Any?>(id, raw.optString("title", raw.optString("name", service)), route, service, t, t))
                    putExtra(route, "collection", service, LocalLibrary.metadata(raw).put("id", service).put("type", if(collection == "albums") "album" else "playlist"))
                } else {
                    val id = scalar("SELECT id FROM playlists WHERE mode=? AND service_id=? AND source='mirror'", route, service)
                    if (id != null) { retainDownloads(id); db.execSQL("DELETE FROM playlist_entries WHERE playlist_id=?", arrayOf<Any?>(id)); db.execSQL("DELETE FROM playlists WHERE id=?", arrayOf<Any?>(id)) }
                }
            }
            "likes", "dislikes" -> {
                val media = remember(route, JSONObject(raw.toString()).put("id", service))
                val table = if (collection == "likes") "likes" else "feedback"
                if (enabled) db.execSQL("INSERT OR IGNORE INTO $table(id,media_id,mode,created_at,modified_at${if(table == "feedback") ",action" else ""}) VALUES(?,?,?,?,?${if(table == "feedback") ",'not_interested'" else ""})", arrayOf<Any?>(uuid("$table:$route:$media"), media, route, t, t))
                else db.execSQL("DELETE FROM $table WHERE media_id=? AND mode=?", arrayOf<Any?>(media, route))
            }
            else -> throw IllegalArgumentException("Unsupported library collection")
        }
    }
    // Removing a playlist detaches ownership; completed files stay individually owned.
    private fun retainDownloads(playlist: String) {
        val t=now()
        db.execSQL("INSERT OR IGNORE INTO download_owners(id,file_id,kind,created_at,modified_at) SELECT lower(hex(randomblob(16))),file_id,'individual',?,? FROM download_owners WHERE playlist_id=?",arrayOf<Any?>(t,t,playlist))
        db.execSQL("DELETE FROM download_owners WHERE playlist_id=?",arrayOf<Any?>(playlist))
        db.execSQL("DELETE FROM playlist_downloads WHERE playlist_id=?",arrayOf<Any?>(playlist))
        db.execSQL("DELETE FROM download_requests WHERE playlist_id=?",arrayOf<Any?>(playlist))
    }
    fun hideCreator(route:String, service:String, raw:JSONObject, hidden:Boolean) {
        val creator=rememberCreator(route,JSONObject(raw.toString()).put("id",service))
        if(hidden) { val t=now(); db.execSQL("INSERT OR IGNORE INTO feedback(id,creator_id,mode,action,created_at,modified_at) VALUES(?,?,?,'hide_creator',?,?)",arrayOf<Any?>(uuid("hide:$route:$creator"),creator,route,t,t)) }
        else db.execSQL("DELETE FROM feedback WHERE creator_id=? AND mode=? AND action='hide_creator'",arrayOf<Any?>(creator,route))
    }
    fun recommendationGeneration(route:String):Long = setting("recommendations-generation:$route")?.toLongOrNull()?.coerceAtLeast(0) ?: 0
    fun resetRecommendations() {
        for(route in listOf("music","video")) setting("recommendations-generation:$route",Math.addExact(recommendationGeneration(route),1L).toString())
        db.execSQL("DELETE FROM feedback")
        db.execSQL("DELETE FROM settings WHERE id IN ('recommendations:music','recommendations:video')")
    }
    fun cacheRecommendations(route:String,items:JSONArray,expectedGeneration:Long?=null,limit:Int=300):Boolean {
        if(expectedGeneration!=null && expectedGeneration!=recommendationGeneration(route)) return false
        require(items.length()<=300) { "Too many recommendation candidates" }
        val clean=JSONArray()
        for(i in 0 until items.length()) {
            val raw=items.getJSONObject(i); val item=LocalLibrary.metadata(raw)
            require(item.optString("id").matches(Regex("[A-Za-z0-9_-]{11}"))) { "Invalid recommendation identity" }
            require(item.optString("type") in setOf("song","music-video","video","audio","track","live")) { "Invalid recommendation kind" }
            if(i<limit) clean.put(item)
        }
        setting("recommendations:$route",clean.toString())
        return true
    }
    fun touchCollection(route:String, raw:JSONObject) {
        if(historyPaused()) return
        val type=raw.optString("type"); require(type in setOf("album","playlist"))
        val local=raw.optBoolean("localPlaylist"); val identity=if(local) listId(route,raw.optString("playlistId",raw.getString("id"))) else raw.getString("id")
        require(identity.isNotBlank() && identity.length<=256)
        val t=now()
        db.execSQL("INSERT INTO recent_collections(id,identity,kind,mode,is_local,title,byline,artwork_uri,played_at,created_at,modified_at) VALUES(?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(identity,kind,mode,is_local) DO UPDATE SET title=excluded.title,byline=excluded.byline,artwork_uri=COALESCE(excluded.artwork_uri,recent_collections.artwork_uri),played_at=excluded.played_at,modified_at=MAX(recent_collections.modified_at+1,excluded.modified_at),revision=recent_collections.revision+1",arrayOf<Any?>(uuid("recent:$route:$type:$local:$identity"),identity,type,route,if(local)1 else 0,raw.optString("title",raw.optString("name",identity)),raw.optString("author",raw.optString("artist")),raw.optString("artwork").takeIf(LocalLibrary::publicArtwork),t,t,t))
        db.execSQL("DELETE FROM recent_collections WHERE mode=? AND id NOT IN (SELECT id FROM recent_collections WHERE mode=? ORDER BY played_at DESC,id LIMIT 24)",arrayOf<Any?>(route,route))
    }
    fun setting(id: String): String? = scalar("SELECT value FROM settings WHERE id=?", id)
    fun historyPaused() = setting("history_paused") == "true"
    fun setting(id: String, value: String) { val t = now(); db.execSQL("INSERT INTO settings(id,value,created_at,modified_at) VALUES(?,?,?,?) ON CONFLICT(id) DO UPDATE SET value=excluded.value,modified_at=MAX(settings.modified_at+1,excluded.modified_at),revision=settings.revision+1", arrayOf<Any?>(id,value,t,t)) }
    fun receipt(id: String): Pair<String,JSONObject>? = db.rawQuery("SELECT request,value FROM android_receipts WHERE id=?", arrayOf(id)).use { if(it.moveToFirst()) it.getString(0) to JSONObject(it.getString(1)) else null }
    fun receipt(id: String, signature: String, value: JSONObject) = db.execSQL("INSERT INTO android_receipts(id,request,value) VALUES(?,?,?)", arrayOf<Any?>(id, signature, value.toString()))
    fun mirror(route: String, service: String): JSONObject? {
        val id = scalar("SELECT id FROM playlists WHERE mode=? AND service_id=? AND source='mirror' AND refresh_state='ok'", route, service) ?: return null
        return JSONObject().put("items", JSONArray(playlistItems(route, id))).put("complete", true).put("readOnly", true).put("cached", true)
    }
    fun replaceMirror(route: String, service: String, page: JSONObject) {
        val old = extra(route, "collection", service)
        setSignal(route, if (old.optString("type") == "album") "albums" else "savedPlaylists", service, old.put("id", service).put("title", page.optJSONObject("playlist")?.optString("title") ?: old.optString("title", service)), true)
        val id = scalar("SELECT id FROM playlists WHERE mode=? AND service_id=?", route, service)!!
        val existing = playlistItems(route, id).groupBy { it.optString("id") }.mapValues { it.value.toMutableList() }
        val desired=mutableListOf<String>()
        val items = page.getJSONArray("items")
        for (i in 0 until items.length()) {
            val raw = LocalLibrary.metadata(items.getJSONObject(i)); val prior = existing[raw.optString("id")]?.let { if (it.isNotEmpty()) it.removeAt(0) else null }
            val occurrence=prior?.optString("entryId") ?: UUID.randomUUID().toString()
            desired+=occurrence
            if(prior==null) addItem(route, id, raw, occurrence) else {
                remember(route,raw)
                val unavailable=if(raw.optBoolean("available",true))0 else 1
                db.execSQL("UPDATE playlist_entries SET unavailable=?,title=?,modified_at=MAX(modified_at+1,?),revision=revision+1 WHERE id=? AND (unavailable<>? OR title<>?)",arrayOf<Any?>(unavailable,raw.optString("title"),now(),occurrence,unavailable,raw.optString("title")))
            }
        }
        for(entry in existing.values.flatten()) db.execSQL("DELETE FROM playlist_entries WHERE id=?",arrayOf<Any?>(entry.getString("entryId")))
        reorder(route,id,desired)
        db.execSQL("UPDATE playlists SET refresh_state='ok',snapshot_at=?,modified_at=MAX(modified_at+1,?),revision=revision+1 WHERE id=?", arrayOf<Any?>(now(), now(), id))
    }

    // Activity is delegated to the shared semantic journal; a checkpoint never increments plays.
    enum class PlaybackChange { None, Position, Library }

    fun progress(route: String, body: JSONObject): PlaybackChange {
        if (historyPaused()) return PlaybackChange.None
        val service = body.getString("mediaId")
        var change = PlaybackChange.None
        val media = remember(route, (body.optJSONObject("item") ?: JSONObject()).put("id", service)) {
            change = PlaybackChange.Library
        }
        val seconds = body.optDouble("positionSeconds", 0.0); val duration = body.optDouble("durationSeconds", 0.0)
        require(seconds.isFinite() && seconds >= 0 && duration.isFinite() && duration >= 0)
        val t = now(); val play = body.optString("playId", body.optString("sessionId")).ifBlank {
            scalar("SELECT play_id FROM android_sessions WHERE mode=? AND media_id=?", route, media) ?: UUID.randomUUID().toString()
        }
        val existing = scalar("SELECT play_id FROM android_sessions WHERE mode=? AND media_id=?", route, media)
        val known=scalar("SELECT session FROM android_play_receipts WHERE mode=? AND play_id=?",route,play)
        val checkpoint=body.optLong("checkpoint",0)
        require(checkpoint>=0)
        if(known!=null && body.has("checkpoint")) {
            val last=scalar("SELECT last_checkpoint FROM android_play_receipts WHERE mode=? AND play_id=?",route,play)!!.toLong()
            if(checkpoint<=last) return change
        }
        if (known == null) {
            change = PlaybackChange.Library
            val session=UUID.randomUUID().toString().replace("-","")
            db.execSQL("INSERT INTO android_play_receipts(mode,play_id,media_id,session,last_checkpoint) VALUES(?,?,?,?,?)",arrayOf<Any?>(route,play,media,session,checkpoint))
            LibrarySyncStore(db).beginSession(media,service,route,session)
            db.execSQL("INSERT INTO android_sessions(mode,media_id,play_id,started_at) VALUES(?,?,?,?) ON CONFLICT(mode,media_id) DO UPDATE SET play_id=excluded.play_id,started_at=excluded.started_at", arrayOf<Any?>(route, media, play, t))
            db.execSQL("INSERT INTO history(id,media_id,mode,played_at,plays,created_at,modified_at) VALUES(?,?,?,?,1,?,?) ON CONFLICT(media_id,mode) DO UPDATE SET played_at=MAX(history.played_at+1,excluded.played_at),plays=history.plays+1,modified_at=MAX(history.modified_at+1,excluded.modified_at),revision=history.revision+1", arrayOf<Any?>(uuid("history:$route:$media"), media, route, t, t, t))
        }
        if(known!=null && existing!=play) return change
        if(body.has("checkpoint")) db.execSQL("UPDATE android_play_receipts SET last_checkpoint=? WHERE mode=? AND play_id=?",arrayOf<Any?>(checkpoint,route,play))
        // A clear/reset removes the active session: delayed reports from that session stay suppressed.
        if(scalar("SELECT session FROM sync_sessions WHERE media_id=? AND mode=?",media,route)==null) return change
        val invalid=scalar("""SELECT COUNT(*) FROM sync_state session JOIN sync_sessions local ON session.entity='sessions' AND session.record_key=local.session
            WHERE local.media_id=? AND local.mode=? AND EXISTS(SELECT 1 FROM sync_state reset WHERE reset.entity='resume_reset'
            AND (json_extract(reset.data,'$.mode') IS NULL OR json_extract(reset.data,'$.mode')=local.mode)
            AND (json_extract(reset.data,'$.media_id') IS NULL OR json_extract(reset.data,'$.media_id')=?)
            AND COALESCE(json_extract(session.context,'$."'||reset.actor||'"'),0)<reset.counter)""".trimIndent(),media,route,"youtube:$service")!!.toLong()
        if(invalid>0) return change
        db.execSQL("UPDATE sync_sessions SET sequence=sequence+1 WHERE media_id=? AND mode=?",arrayOf<Any?>(media,route))
        db.execSQL("INSERT INTO positions(id,media_id,mode,seconds,completed,created_at,modified_at) VALUES(?,?,?,?,?,?,?) ON CONFLICT(media_id,mode) DO UPDATE SET seconds=excluded.seconds,completed=excluded.completed,modified_at=MAX(positions.modified_at+1,excluded.modified_at),revision=positions.revision+1", arrayOf<Any?>(uuid("position:$route:$media"), media, route, seconds, if(body.optBoolean("completed")) 1 else 0, t, t))
        return if (change == PlaybackChange.Library) change else PlaybackChange.Position
    }
    fun clearHistory(route: String) = LibrarySyncStore(db).clearHistory(route)
    fun importLegacy() {
        // The source tables remain untouched for recovery and contain every original JSON field.
        db.rawQuery("SELECT surface,id,name,created FROM android_legacy_playlists ORDER BY surface,id", emptyArray()).use { c -> while(c.moveToNext()) {
            val route=c.getString(0); val old=c.getString(1)
            var id=runCatching { UUID.fromString(old.removePrefix("local-")).toString() }.getOrElse { uuid("legacy-playlist:$route:$old") }
            // Legacy identity includes the section. Two imported rows can carry
            // the same valid UUID, so allocate a deterministic distinct shared ID.
            var collision=0
            while(scalar("SELECT id FROM playlists WHERE id=?",id)!=null) {
                id=uuid("legacy-playlist:$route:$old:$collision"); collision++
            }
            createPlaylist(route,c.getString(2),id)
            db.execSQL("INSERT INTO android_aliases(surface,kind,legacy_id,shared_id) VALUES(?,'playlist',?,?)",arrayOf<Any?>(route,old,id))
        } }
        db.rawQuery("SELECT surface,collection,id,value,updated FROM android_legacy_records ORDER BY updated,surface,collection,id", emptyArray()).use { c -> while(c.moveToNext()) {
            val route=c.getString(0); val collection=c.getString(1); val service=c.getString(2); val value=JSONObject(c.getString(3)); val payload=value.optJSONObject("payload") ?: value
            when(collection) {
                "catalog" -> remember(route, JSONObject(payload.toString()).put("id",service))
                "likes","follows","dislikes","albums","savedPlaylists" -> setSignal(route,collection,service,payload,true)
                "history","positions" -> {
                    val media=remember(route,JSONObject(payload.toString()).put("id",service)); val t=c.getLong(4)*1000
                    if(collection=="history") db.execSQL("INSERT OR IGNORE INTO history(id,media_id,mode,played_at,plays,created_at,modified_at) VALUES(?,?,?,?,?,?,?)", arrayOf<Any?>(uuid("history:$route:$media"),media,route,t,maxOf(1,value.optLong("plays",1)),t,t))
                    if(value.has("positionSeconds")) {
                        if(scalar("SELECT session FROM sync_sessions WHERE media_id=? AND mode=?",media,route)==null) LibrarySyncStore(db).beginSession(media,service,route,UUID.randomUUID().toString().replace("-",""))
                        db.execSQL("INSERT INTO positions(id,media_id,mode,seconds,completed,created_at,modified_at) VALUES(?,?,?,?,?,?,?) ON CONFLICT(media_id,mode) DO UPDATE SET seconds=excluded.seconds,completed=excluded.completed,modified_at=excluded.modified_at,revision=positions.revision+1", arrayOf<Any?>(uuid("position:$route:$media"),media,route,value.optDouble("positionSeconds",0.0).coerceAtLeast(0.0),if(value.optBoolean("completed")) 1 else 0,t,t))
                    }
                }
                "mirrors" -> { if(value.optBoolean("complete")) replaceMirror(route,service,value) }
                else -> putExtra(route,"legacy:$collection",service,value)
            }
        } }
        db.rawQuery("SELECT surface,playlist,id,position,value FROM android_legacy_playlist_items ORDER BY surface,playlist,position,id",emptyArray()).use { c -> while(c.moveToNext()) {
            addItem(c.getString(0),c.getString(1),JSONObject(c.getString(4)),uuid("legacy-entry:${c.getString(0)}:${c.getString(1)}:${c.getString(2)}:${c.getLong(3)}"))
        } }
        db.rawQuery("SELECT id,value FROM android_legacy_settings",emptyArray()).use { c -> while(c.moveToNext()) setting(c.getString(0),c.getString(1)) }
        db.execSQL("INSERT INTO android_receipts(id,request,value) SELECT id,request,value FROM android_legacy_receipts")
    }
    companion object { val COLLECTIONS = listOf("likes","follows","albums","savedPlaylists","history","dislikes") }
}
