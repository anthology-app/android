package com.vysp3r.anthology.local

import io.requery.android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Desktop's anthology-library v1 semantic archive. Never reads device files or sync credentials. */
internal class PortableLibraryBackup(private val db: SQLiteDatabase) {
    private var exportBytes=1024L
    private fun rows(sql: String, vararg args: String, read: (android.database.Cursor) -> JSONObject): JSONArray =
        db.rawQuery(sql, args).use { c -> JSONArray().apply { while (c.moveToNext()) { require(length() < MAX_RECORDS); val value=read(c); exportBytes+=value.toString().toByteArray().size+128; require(exportBytes<=MAX_BYTES) { "Library exceeds backup size limit" }; put(value) } } }
    private fun nullable(c: android.database.Cursor, column: Int): Any = if (c.isNull(column)) JSONObject.NULL else c.getString(column)
    private fun scalar(sql: String, vararg args: String): String? = db.rawQuery(sql, args).use { if (it.moveToFirst()) it.getString(0) else null }
    fun export(includeHistory: Boolean): String {
        exportBytes=1024L
        var selected = "SELECT media_id FROM likes UNION SELECT media_id FROM playlist_entries WHERE media_id IS NOT NULL UNION SELECT media_id FROM feedback WHERE media_id IS NOT NULL"
        if (includeHistory) selected += " UNION SELECT media_id FROM history UNION SELECT media_id FROM positions"
        val media = rows("SELECT id,service_id,kind,title,is_live,duration,artwork_uri,music_byline,video_byline,             (SELECT kind FROM android_media_contexts WHERE media_id=media.id AND mode='music'),             (SELECT kind FROM android_media_contexts WHERE media_id=media.id AND mode='video') FROM media WHERE id IN ($selected) ORDER BY service_id") { c ->
            JSONObject().put("id", c.getString(1)).put("kind", c.getString(2)).put("title", c.getString(3)).put("live", c.getInt(4) != 0)
                .put("duration", if(c.isNull(5)) JSONObject.NULL else c.getDouble(5)).put("artwork", nullable(c,6)).put("music_byline",nullable(c,7)).put("video_byline",nullable(c,8))
                .put("music_kind",if(c.getString(9)=="music-video") "video" else nullable(c,9)).put("video_kind",nullable(c,10))
                .put("creators", JSONArray().apply { db.rawQuery("SELECT c.kind||':'||c.service_id FROM creators c JOIN media_creators mc ON mc.creator_id=c.id WHERE mc.media_id=? ORDER BY c.kind,c.service_id",arrayOf(c.getString(0))).use { links -> while(links.moveToNext()) put(links.getString(0)) } })
        }
        val creators = rows("SELECT service_id,kind,name,artwork_uri,EXISTS(SELECT 1 FROM follows f WHERE f.creator_id=c.id) FROM creators c WHERE id IN (SELECT creator_id FROM follows UNION SELECT creator_id FROM feedback UNION SELECT creator_id FROM media_creators WHERE media_id IN ($selected)) ORDER BY kind,service_id") { c ->
            JSONObject().put("id",c.getString(0)).put("kind",c.getString(1)).put("name",c.getString(2)).put("artwork",nullable(c,3)).put("followed",c.getInt(4)!=0)
        }
        val likes=rows("SELECT m.service_id,l.mode FROM likes l JOIN media m ON m.id=l.media_id ORDER BY l.mode,l.id") { c -> JSONObject().put("media",c.getString(0)).put("mode",c.getString(1)) }
        var entriesCount=0
        val playlists=rows("SELECT id,title,mode,service_id,snapshot_at,refresh_state FROM playlists ORDER BY id") { c ->
            JSONObject().put("id",c.getString(0)).put("title",c.getString(1)).put("mode",c.getString(2)).put("service_id",nullable(c,3)).put("snapshot_at",c.getLong(4)).put("refresh_state",c.getString(5))
                .put("entries",rows("SELECT m.service_id,pe.upstream_id,pe.title,pe.unavailable FROM playlist_entries pe LEFT JOIN media m ON m.id=pe.media_id WHERE pe.playlist_id=? ORDER BY pe.ordinal,pe.id",c.getString(0)) { e ->
                    require(++entriesCount<=MAX_RECORDS)
                    JSONObject().put("media",nullable(e,0)).put("upstream_id",nullable(e,1)).put("title",e.getString(2)).put("unavailable",e.getInt(3)!=0)
                })
        }
        val settings=JSONObject()
        db.rawQuery("SELECT id,value FROM settings",emptyArray()).use { c -> while(c.moveToNext()) if(c.getString(0) in SETTINGS) settings.put(c.getString(0),c.getString(1)) }
        val history=if(includeHistory) rows("SELECT m.service_id,h.mode,h.played_at,h.plays FROM history h JOIN media m ON m.id=h.media_id ORDER BY h.mode,h.id") { c -> JSONObject().put("media",c.getString(0)).put("mode",c.getString(1)).put("played_at",c.getLong(2)).put("plays",c.getLong(3)) } else JSONArray()
        val positions=if(includeHistory) rows("SELECT m.service_id,p.mode,p.seconds,p.completed FROM positions p JOIN media m ON m.id=p.media_id ORDER BY p.mode,p.id") { c -> JSONObject().put("media",c.getString(0)).put("mode",c.getString(1)).put("seconds",c.getDouble(2)).put("completed",c.getInt(3)!=0) } else JSONArray()
        val feedback = rows("""SELECT f.mode,f.action,COALESCE(m.service_id,c.kind||':'||c.service_id)
            FROM feedback f LEFT JOIN media m ON m.id=f.media_id LEFT JOIN creators c ON c.id=f.creator_id
            ORDER BY f.mode,f.action,3""") { c ->
            JSONObject().put("mode", c.getString(0)).put("action", c.getString(1)).put("target", c.getString(2))
        }
        return JSONObject().put("feedback", feedback).apply {
            settings.optString("history_paused").takeIf { it.isNotBlank() }?.let { settings.put("playback_history_paused", it) }
            // Desktop falls back to history_paused for both switches. Android does not.
            if (settings.has("history_paused") && !settings.has("search_history_paused")) settings.put("search_history_paused","false")
            scalar("SELECT value FROM settings WHERE id='music_normalization'")?.let { put("music_normalization", it=="true") }
            if (includeHistory) put("recent_collections", rows("""SELECT identity,kind,mode,is_local,title,byline,artwork_uri,played_at
                FROM recent_collections ORDER BY mode,played_at DESC,id""") { c ->
                JSONObject().put("identity",c.getString(0)).put("kind",c.getString(1)).put("mode",c.getString(2))
                    .put("is_local",c.getInt(3)!=0).put("title",c.getString(4)).put("byline",c.getString(5))
                    .put("artwork",nullable(c,6)).put("played_at",c.getLong(7))
            })
        }.put("format","anthology-library").put("version",1).put("includes_history",includeHistory).put("media",media).put("creators",creators).put("likes",likes).put("playlists",playlists).put("settings",settings).put("history",history).put("positions",positions).toString(2).also { require(it.toByteArray().size<=MAX_BYTES) { "Library exceeds backup size limit" } }
    }

    /** Parse and validate every reference before the caller starts its write transaction. */
    fun validate(data: String): JSONObject {
        require(data.isNotEmpty() && data.toByteArray(Charsets.UTF_8).size<=MAX_BYTES) { "Invalid library backup size" }
        val root=JSONObject(data)
        require(text(root,"format")=="anthology-library" && integer(root,"version")==1L) { "Unsupported library backup format" }
        val include=boolean(root,"includes_history")
        val creators=hashSetOf<String>(); val media=hashSetOf<String>(); val playlists=hashSetOf<String>()
        objects(root,"creators").forEach { o ->
            val id=token(o,"id"); val kind=text(o,"kind"); require(kind in setOf("artist","channel") && creators.add("$kind:$id")) { "Invalid or duplicate creator" }
            text(o,"name"); artwork(o); boolean(o,"followed")
        }
        objects(root,"media").forEach { o ->
            val id=token(o,"id"); require(id.matches(Regex("[A-Za-z0-9_-]{11}")) && media.add(id)) { "Invalid or duplicate media" }
            val kind=text(o,"kind"); require(kind in setOf("song","video","live")); val live=boolean(o,"live"); require(kind!="live" || live)
            text(o,"title"); if(!o.isNull("duration")) number(o,"duration"); artwork(o); optional(o,"music_byline"); optional(o,"video_byline")
            for (key in listOf("music_kind","video_kind")) if (o.has(key)) optional(o,key)?.let { require(it in setOf("song","video","live")) }
            val linked=hashSetOf<String>(); val refs=array(o,"creators"); for(i in 0 until refs.length()) { val ref=refs.get(i); require(ref is String && ref in creators && linked.add(ref)) { "Unknown or duplicate creator reference" } }
        }
        fun reference(o:JSONObject,key:String="media"):String = text(o,key).also { require(it in media) { "Unknown backup media reference" } }
        objects(root,"likes").forEach { o -> reference(o); mode(o) }
        var count=0
        objects(root,"playlists").forEach { o ->
            val id=text(o,"id"); require(runCatching { UUID.fromString(id).toString()==id.lowercase() }.getOrDefault(false) && playlists.add(id)) { "Invalid or duplicate playlist" }
            mode(o); text(o,"title"); optional(o,"service_id")?.let { require(it.matches(TOKEN)) }; integer(o,"snapshot_at")
            require(text(o,"refresh_state") in setOf("never","ok","failed","incomplete","unavailable"))
            val upstream=hashSetOf<String>()
            objects(o,"entries").forEach { e -> require(++count<=MAX_RECORDS); val playable=optional(e,"media"); if(playable!=null) require(playable in media); val unavailable=boolean(e,"unavailable"); require(playable!=null || unavailable)
                optional(e,"upstream_id")?.let { require(it.matches(TOKEN) && upstream.add(it)) }; text(e,"title") }
        }
        if (root.has("music_normalization")) boolean(root,"music_normalization")
        val targets = hashSetOf<Pair<String,String>>()
        for (o in optionalRows(root,"feedback")) {
            val target = text(o,"target")
            require(targets.add(mode(o) to target))
            require(when(text(o,"action")) {
                "not_interested" -> target in media
                "hide_creator" -> target in creators
                else -> false
            })
        }
        val recent = hashSetOf<String>()
        for (o in optionalRows(root,"recent_collections")) {
            val id = token(o,"identity")
            val kind = text(o,"kind")
            val local = boolean(o,"is_local")
            require(include && kind in setOf("album","playlist") && recent.add("${mode(o)}:$kind:$local:$id"))
            if (local) require(kind=="playlist" && UUID.fromString(id).toString()==id.lowercase())
            text(o,"title"); text(o,"byline"); artwork(o); integer(o,"played_at")
        }
        val settings=root.getJSONObject("settings")
        for(key in settings.keys()) { require(key in SETTINGS) { "Unsupported backup setting" }; validateSetting(key,text(settings,key)) }
        val history=objects(root,"history"); val positions=objects(root,"positions"); require(include || (history.isEmpty() && positions.isEmpty()))
        history.forEach { o -> reference(o); mode(o); integer(o,"played_at"); require(integer(o,"plays")>0) }
        positions.forEach { o -> reference(o); mode(o); number(o,"seconds"); boolean(o,"completed") }
        return root
    }

    /** Additive merge. Existing local metadata, playlists, resume positions and settings win. */
    fun restore(root:JSONObject):Int {
        val records=LibraryRecords(db); val t=System.currentTimeMillis()*1000; var restored=0
        val creators=hashMapOf<String,String>(); val media=hashMapOf<String,String>()
        fun uuid()=UUID.randomUUID().toString()
        objects(root,"creators").forEach { o ->
            val service=o.getString("id"); val kind=o.getString("kind"); val id=scalar("SELECT id FROM creators WHERE provider='youtube' AND kind=? AND service_id=?",kind,service) ?: uuid().also { new ->
                db.execSQL("INSERT INTO creators(id,provider,service_id,kind,name,artwork_uri,created_at,modified_at) VALUES(?,'youtube',?,?,?,?,?,?)",arrayOf<Any?>(new,service,kind,o.getString("name"),optional(o,"artwork"),t,t))
            }; creators["$kind:$service"]=id
            if(o.getBoolean("followed")) db.execSQL("INSERT OR IGNORE INTO follows(id,creator_id,created_at,modified_at) VALUES(?,?,?,?)",arrayOf<Any?>(uuid(),id,t,t))
        }
        objects(root,"media").forEach { o ->
            val service=o.getString("id"); val existing=scalar("SELECT id FROM media WHERE provider='youtube' AND service_id=?",service)
            val id=existing ?: uuid().also { new ->
                db.execSQL("INSERT INTO media(id,provider,service_id,kind,title,duration,is_live,artwork_uri,music_byline,video_byline,created_at,modified_at) VALUES(?,'youtube',?,?,?,?,?,?,?,?,?,?)",arrayOf<Any?>(new,service,o.getString("kind"),o.getString("title"),if(o.isNull("duration")) null else o.getDouble("duration"),if(o.getBoolean("live"))1 else 0,optional(o,"artwork"),optional(o,"music_byline"),optional(o,"video_byline"),t,t)); restored++
            }; media[service]=id
            for (mode in listOf("music","video")) if (!o.isNull("${mode}_kind")) {
                val kind = o.getString("${mode}_kind")
                val conflict = if (existing == null) "DO UPDATE SET kind=excluded.kind" else "DO NOTHING"
                db.execSQL("INSERT INTO android_media_contexts(media_id,mode,kind) VALUES(?,?,?) ON CONFLICT(media_id,mode) $conflict",
                    arrayOf<Any?>(id,mode,if(mode=="music" && kind=="video") "music-video" else kind))
            }
            val refs=o.getJSONArray("creators"); for(i in 0 until refs.length()) db.execSQL("INSERT OR IGNORE INTO media_creators(id,media_id,creator_id,created_at,modified_at) VALUES(?,?,?,?,?)",arrayOf<Any?>(uuid(),id,creators.getValue(refs.getString(i)),t,t))
        }
        objects(root,"likes").forEach { o -> db.execSQL("INSERT OR IGNORE INTO likes(id,media_id,mode,created_at,modified_at) VALUES(?,?,?,?,?)",arrayOf<Any?>(uuid(),media.getValue(o.getString("media")),o.getString("mode"),t,t)) }
        val playlistTargets = mutableMapOf<String,String>()
        objects(root,"playlists").forEach { o ->
            val id=o.getString("id"); val mode=o.getString("mode"); val service=optional(o,"service_id")
            val existing=scalar("SELECT id FROM playlists WHERE mode=? AND (id=? OR service_id=?) ORDER BY id=? DESC LIMIT 1",mode,id,service ?: "",id)
            playlistTargets["$mode:$id"]=existing ?: id
            if(existing==null) {
                db.execSQL("INSERT INTO playlists(id,title,mode,source,service_id,snapshot_at,refresh_state,created_at,modified_at) VALUES(?,?,?,?,?,?,?,?,?)",arrayOf<Any?>(id,o.getString("title"),mode,if(service==null)"local" else "mirror",service,o.getLong("snapshot_at"),o.getString("refresh_state"),t,t))
                objects(o,"entries").forEachIndexed { ordinal,e -> db.execSQL("INSERT INTO playlist_entries(id,playlist_id,media_id,upstream_id,title,unavailable,ordinal,created_at,modified_at) VALUES(?,?,?,?,?,?,?,?,?)",arrayOf<Any?>(uuid(),id,optional(e,"media")?.let { media.getValue(it) },optional(e,"upstream_id"),e.getString("title"),if(e.getBoolean("unavailable"))1 else 0,ordinal,t,t)) }; restored++
            }
        }
        val settings=root.getJSONObject("settings")
        // External-request toggles require consent on this device; import never enables them.
        for ((source,destination) in listOf("playback_history_paused" to "history_paused", "search_history_paused" to "search_history_paused")) {
            val key = if (settings.has(source)) source else "history_paused"
            if (settings.has(key) && records.setting(destination)==null) records.setting(destination,settings.getString(key))
        }
        if (root.has("music_normalization") && records.setting("music_normalization")==null)
            records.setting("music_normalization",root.getBoolean("music_normalization").toString())
        for (o in optionalRows(root,"feedback")) {
            val target = o.getString("target")
            db.execSQL("INSERT OR IGNORE INTO feedback(id,media_id,creator_id,mode,action,created_at,modified_at) VALUES(?,?,?,?,?,?,?)",
                arrayOf<Any?>(uuid(),media[target],creators[target],mode(o),o.getString("action"),t,t))
        }
        for (o in optionalRows(root,"recent_collections")) {
            val local = o.getBoolean("is_local")
            val key = o.getString("identity")
            val id = if (local) playlistTargets["${mode(o)}:$key"] ?: continue else key
            db.execSQL("""INSERT INTO recent_collections(id,identity,kind,mode,is_local,title,byline,artwork_uri,played_at,created_at,modified_at)
                VALUES(?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(identity,kind,mode,is_local) DO UPDATE SET title=excluded.title,
                byline=excluded.byline,artwork_uri=COALESCE(excluded.artwork_uri,recent_collections.artwork_uri),
                played_at=excluded.played_at,modified_at=MAX(recent_collections.modified_at+1,excluded.modified_at),
                revision=recent_collections.revision+1 WHERE excluded.played_at>recent_collections.played_at""",
                arrayOf<Any?>(uuid(),id,o.getString("kind"),mode(o),if(local)1 else 0,o.getString("title"),o.getString("byline"),optional(o,"artwork"),o.getLong("played_at"),t,t))
        }
        for (mode in listOf("music","video")) db.execSQL("DELETE FROM recent_collections WHERE mode=? AND id NOT IN (SELECT id FROM recent_collections WHERE mode=? ORDER BY played_at DESC,id LIMIT 24)",arrayOf<Any?>(mode,mode))
        objects(root,"history").forEach { o -> db.execSQL("INSERT INTO history(id,media_id,mode,played_at,plays,created_at,modified_at) VALUES(?,?,?,?,?,?,?) ON CONFLICT(media_id,mode) DO UPDATE SET played_at=MAX(history.played_at,excluded.played_at),plays=MAX(history.plays,excluded.plays),modified_at=MAX(history.modified_at+1,excluded.modified_at),revision=history.revision+1",arrayOf<Any?>(uuid(),media.getValue(o.getString("media")),o.getString("mode"),o.getLong("played_at"),o.getLong("plays"),t,t)) }
        objects(root,"positions").forEach { o ->
            val id=media.getValue(o.getString("media")); val mode=o.getString("mode")
            if(scalar("SELECT id FROM positions WHERE media_id=? AND mode=?",id,mode)==null) {
                LibrarySyncStore(db).beginSession(id,o.getString("media"),mode,uuid().replace("-",""))
                db.execSQL("INSERT INTO positions(id,media_id,mode,seconds,completed,created_at,modified_at) VALUES(?,?,?,?,?,?,?)",arrayOf<Any?>(uuid(),id,mode,o.getDouble("seconds"),if(o.getBoolean("completed"))1 else 0,t,t))
            }
        }
        return restored
    }
    companion object {
        const val MAX_BYTES=16*1024*1024
        const val MAX_RECORDS=100000
        private val TOKEN=Regex("[A-Za-z0-9_.@-]{1,256}")
        private val SETTINGS=setOf(
            "history_paused", "playback_history_paused", "search_history_paused", "autoplay_video", "autoplay_music", "close_to_tray",
            "sponsorblock", "return_youtube_dislike", "theater_mode", "navigation_rail",
            "dearrow_titles", "dearrow_thumbnails", "sponsorblock_highlights", "sponsorblock_selfpromo", "sponsorblock_interaction",
            "sponsorblock_intro", "sponsorblock_outro", "sponsorblock_preview", "sponsorblock_hook", "sponsorblock_filler", "sponsorblock_music_offtopic",
            "sponsorblock_sponsor", "sponsorblock_manual_sponsor", "sponsorblock_manual_selfpromo", "sponsorblock_manual_interaction",
            "sponsorblock_manual_intro", "sponsorblock_manual_outro", "sponsorblock_manual_preview", "sponsorblock_manual_hook",
            "sponsorblock_manual_filler", "sponsorblock_manual_music_offtopic",
            "video_previews", "music_cache_enabled", "remember_playback", "remember_queue",
            "hardware_decoding", "music_cache_songs", "music_preload", "artwork_cache_images",
            "metadata_cache_entries", "playback_height", "download_height", "download_audio",
            "subtitle_enabled", "subtitle_language"
        )
        private fun text(o:JSONObject,k:String):String { val v=o.get(k); require(v is String && validUnicode(v)) { "Invalid backup text" }; return v }
        private fun validUnicode(v:String):Boolean { var i=0; while(i<v.length) { val c=v[i++]; if(Character.isHighSurrogate(c)) { if(i>=v.length || !Character.isLowSurrogate(v[i++])) return false } else if(Character.isLowSurrogate(c)) return false }; return v.length<=4096 }
        private fun optional(o:JSONObject,k:String):String? { require(o.has(k)); return if(o.isNull(k)) null else text(o,k) }
        private fun token(o:JSONObject,k:String)=text(o,k).also { require(it.matches(TOKEN)) }
        private fun boolean(o:JSONObject,k:String):Boolean { val v=o.get(k); require(v is Boolean); return v }
        private fun integer(o:JSONObject,k:String):Long { val v=o.get(k); require(v is Int || v is Long); return (v as Number).toLong().also { require(it>=0) } }
        private fun number(o:JSONObject,k:String):Double { val v=o.get(k); require(v is Number); return v.toDouble().also { require(it.isFinite() && it>=0) } }
        private fun mode(o:JSONObject)=text(o,"mode").also { require(it in setOf("music","video")) }
        private fun artwork(o:JSONObject) { optional(o,"artwork")?.let { require(LocalLibrary.publicArtwork(it)) { "Invalid public artwork" } } }
        private fun array(o:JSONObject,k:String)=o.getJSONArray(k).also { require(it.length()<=MAX_RECORDS) }
        private fun optionalRows(o:JSONObject,k:String) = if(o.has(k)) objects(o,k) else emptyList()
        private fun objects(o:JSONObject,k:String):List<JSONObject> = array(o,k).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        private fun validateSetting(k:String,v:String) { require(when(k) {
            "music_preload" -> v in setOf("0","1","2","3","4","5")
            "music_cache_songs","artwork_cache_images" -> v.toIntOrNull()?.let { it in 0..10000 && it.toString()==v }==true
            "metadata_cache_entries" -> v.toIntOrNull()?.let { it in 128..8192 && it.toString()==v }==true
            "playback_height" -> v in setOf("0","144","240","360","480","720","1080","1440","2160","4320")
            "download_height" -> v in setOf("144","240","360","480","720","1080","1440","2160","4320")
            "download_audio" -> v=="best"
            "subtitle_language" -> v.length<=64 && v.matches(Regex("[A-Za-z0-9_-]*"))
            else -> v in setOf("true","false")
        }) { "Invalid backup setting" } }
    }
}
