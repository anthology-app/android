package com.vysp3r.anthology.local

import android.content.Context
import io.requery.android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Durable transport-independent wrapper around the SQL used by both clients. All calls are transactional. */
internal class LibrarySyncStore(private val db: SQLiteDatabase, private val app: Context? = null) {
    private fun meta(field: String): String = db.rawQuery("SELECT $field FROM sync_meta WHERE singleton=1", emptyArray()).use { check(it.moveToFirst()); it.getString(0) }
    fun deviceId(): String = meta("actor")
    // Catalog entries also describe browsing, queues and activity the owner has
    // not chosen to share. Authorize metadata through portable references only.
    private fun prepareSharedMetadata(history: Boolean, resume: Boolean) {
        db.execSQL("CREATE TEMP TABLE IF NOT EXISTS android_shared_metadata(entity TEXT NOT NULL,record_key TEXT NOT NULL,PRIMARY KEY(entity,record_key))")
        db.execSQL("DELETE FROM android_shared_metadata")
        val categories = "'likes','playlist_entries','feedback'" + (if (history) ",'plays'" else "") + (if (resume) ",'sessions','positions'" else "")
        db.execSQL("""INSERT OR IGNORE INTO android_shared_metadata
            SELECT 'media',json_extract(data,'$.media_id') FROM sync_state
            WHERE entity IN ($categories) AND json_type(data,'$.media_id')='text'""".trimIndent())
        db.execSQL("""INSERT OR IGNORE INTO android_shared_metadata
            SELECT 'creators',json_extract(data,'$.creator_id') FROM sync_state
            WHERE entity IN ('follows','feedback') AND json_type(data,'$.creator_id')='text'""".trimIndent())
        db.execSQL("""INSERT OR IGNORE INTO android_shared_metadata
            SELECT 'media_creators',s.record_key FROM sync_state s JOIN android_shared_metadata allowed
            ON allowed.entity='media' AND allowed.record_key=json_extract(s.data,'$.media_id')
            WHERE s.entity='media_creators'""".trimIndent())
        db.execSQL("""INSERT OR IGNORE INTO android_shared_metadata
            SELECT 'creators',json_extract(s.data,'$.creator_id') FROM sync_state s JOIN android_shared_metadata allowed
            ON allowed.entity='media_creators' AND allowed.record_key=s.record_key
            WHERE s.entity='media_creators' AND json_type(s.data,'$.creator_id')='text'""".trimIndent())
    }
    fun pending(): Int {
        prepareSharedMetadata(meta("share_history")=="1", meta("share_resume")=="1")
        return db.rawQuery("SELECT COUNT(*) FROM sync_ops WHERE acked=0 AND $ACTIVITY_FILTER AND $METADATA_FILTER", emptyArray()).use { it.moveToFirst(); it.getInt(0) }
    }
    fun setSharing(history: Boolean, resume: Boolean) {
        db.execSQL("UPDATE sync_meta SET share_history=?,share_resume=? WHERE singleton=1", arrayOf<Any?>(if(history)1 else 0,if(resume)1 else 0))
    }
    fun request(history: Boolean, resume: Boolean): JSONObject {
        setSharing(history, resume)
        prepareSharedMetadata(history,resume)
        val changes=JSONArray(); var bytes=0
        db.rawQuery("SELECT id,actor,counter,clock,entity,record_key,deleted,data,context FROM sync_ops WHERE acked=0 AND $ACTIVITY_FILTER AND $METADATA_FILTER ORDER BY (entity IN ('history_clear','resume_reset') OR (deleted=1 AND entity IN ('playlists','playlist_entries'))) DESC,seq LIMIT 128", emptyArray()).use { c ->
            while(c.moveToNext() && changes.length()<128) {
                val entity=c.getString(4)
                if(!shared(entity,history,resume)) continue
                val op=JSONObject().put("id",c.getString(0)).put("actor",c.getString(1)).put("counter",c.getLong(2)).put("clock",c.getLong(3))
                    .put("entity",entity).put("key",c.getString(5)).put("deleted",c.getInt(6)!=0).put("data",JSONObject(c.getString(7))).put("context",JSONObject(c.getString(8)))
                val count=op.toString().toByteArray().size
                require(count<=65536 && op.getJSONObject("data").toString().toByteArray().size<=32768) { "A library change is too large to sync; shorten its metadata and retry" }
                if(bytes+count>512*1024) break
                bytes+=count; changes.put(op)
            }
        }
        return JSONObject().put("version",1).put("group_id",meta("group_id")).put("epoch",meta("epoch"))
            .put("cursor",meta("host_cursor").toLong()).put("ack",meta("host_cursor").toLong()).put("actor",deviceId())
            .put("share_history",history).put("share_resume",resume).put("changes",changes)
    }
    fun attach(groupId: String,epoch: String) {
        require(groupId.matches(HEX) && epoch.matches(HEX)) { "Invalid sync group identity" }
        db.execSQL("UPDATE sync_meta SET enabled=1,group_id=?,epoch=?,host_cursor=0 WHERE singleton=1",arrayOf<Any?>(groupId,epoch))
        db.execSQL("UPDATE sync_ops SET acked=0")
    }
    fun forget() { db.execSQL("UPDATE sync_meta SET enabled=0,host_cursor=0,group_id=lower(hex(randomblob(16))),epoch=lower(hex(randomblob(16))) WHERE singleton=1") }
    fun resetCursor() { db.execSQL("UPDATE sync_meta SET host_cursor=0 WHERE singleton=1"); db.execSQL("UPDATE sync_ops SET acked=0") }
    fun apply(response: JSONObject) {
        require(response.optInt("version")==1) { "Sync protocol mismatch; update both apps" }
        require(response.getString("group_id")==meta("group_id")) { "Sync group changed; pair again" }
        if(response.optBoolean("reset")) {
            val epoch=response.getString("epoch"); require(epoch.matches(HEX))
            db.execSQL("UPDATE sync_meta SET epoch=?,host_cursor=0 WHERE singleton=1",arrayOf<Any?>(epoch))
            db.execSQL("UPDATE sync_ops SET acked=0")
        }
        require(response.getString("epoch")==meta("epoch")) { "Sync host was restored; reconnect and merge the library" }
        val cursor=response.getLong("cursor"); require(cursor>=0)
        val changes=response.getJSONArray("changes"); require(changes.length()<=512)
        val shareHistory=meta("share_history")=="1"; val shareResume=meta("share_resume")=="1"
        for(i in 0 until changes.length()) {
            val op=changes.getJSONObject(i); validate(op)
            if(!shared(op.getString("entity"),shareHistory,shareResume)) continue
            if(verifyReplay(op)) continue
            verifyRecordIdentity(op)
            val data=op.getJSONObject("data")
            if(op.getString("entity") in setOf("history_clear","resume_reset")) purgeLegacyActivity(
                data.optString("mode").takeIf { it in setOf("music","video") },
                data.optString("media_id").takeIf { it.startsWith("youtube:") }?.removePrefix("youtube:"),
                op.getString("entity")=="history_clear",op.getString("entity")=="resume_reset")
            db.execSQL("INSERT OR IGNORE INTO sync_ops(id,actor,counter,clock,entity,record_key,deleted,data,context,acked) VALUES(?,?,?,?,?,?,?,?,?,1)",
                arrayOf<Any?>(op.getString("id"),op.getString("actor"),op.getLong("counter"),op.getLong("clock"),op.getString("entity"),op.getString("key"),if(op.getBoolean("deleted"))1 else 0,op.getJSONObject("data").toString(),op.getJSONObject("context").toString()))
        }
        // Keep winners/barriers durable while catching up; project once the host tail is complete.
        if(!response.optBoolean("more",false)) materialize()
        val ack=response.getJSONArray("ack"); require(ack.length()<=512)
        for(i in 0 until ack.length()) {
            val id=ack.getString(i); require(id.matches(HEX))
            db.execSQL("UPDATE sync_ops SET acked=1 WHERE id=?",arrayOf<Any?>(id))
        }
        db.execSQL("UPDATE sync_meta SET host_cursor=? WHERE singleton=1",arrayOf<Any?>(cursor))
    }
    private fun text(data: JSONObject,field: String): String {
        val value=data.opt(field)
        val limit=when(field) { "id","session","upstream_id","service_id" -> 256; "media_id","creator_id","playlist_id","identity" -> 512; "mode","source","kind" -> 16; "action" -> 32; else -> 2048 }
        require(value is String && value.isNotEmpty() && value.length<=limit) { "Sync identity lacks $field" }
        return value
    }
    private fun mode(data: JSONObject): String = text(data,"mode").also { require(it in setOf("video","music")) }
    private fun token(data: JSONObject,field: String): String = text(data,field).also {
        require(it.matches(Regex("[A-Za-z0-9_.@-]{1,256}"))) { "Invalid canonical provider identity" }
    }
    private fun mediaReference(data: JSONObject): String = text(data,"media_id").also {
        require(it.matches(Regex("youtube:[A-Za-z0-9_.@-]{1,256}"))) { "Invalid canonical media reference" }
    }
    private fun creatorReference(data: JSONObject): String = text(data,"creator_id").also {
        require(it.matches(Regex("youtube:(?:channel|artist):[A-Za-z0-9_.@-]{1,256}"))) { "Invalid canonical creator reference" }
    }
    private fun canonicalKey(entity: String,key: String,data: JSONObject): String? = when(entity) {
        "media" -> { require(text(data,"provider")=="youtube"); "youtube:"+token(data,"service_id") }
        "creators" -> {
            require(text(data,"provider")=="youtube"); val kind=text(data,"kind"); require(kind in setOf("channel","artist"))
            "youtube:$kind:"+token(data,"service_id")
        }
        "media_creators" -> mediaReference(data)+"/"+creatorReference(data)
        "follows" -> creatorReference(data)
        "likes" -> mode(data)+":"+mediaReference(data)
        "feedback" -> {
            val target=when(text(data,"action")) {
                "not_interested" -> { require(data.isNull("creator_id")); mediaReference(data) }
                "hide_creator" -> { require(data.isNull("media_id")); creatorReference(data) }
                else -> throw IllegalArgumentException("Invalid recommendation feedback identity")
            }
            mode(data)+":"+target
        }
        "playlists" -> {
            mode(data)
            when(text(data,"source")) {
                "local" -> { require(data.isNull("service_id")); text(data,"id") }
                "mirror" -> mode(data)+":"+token(data,"service_id")
                else -> throw IllegalArgumentException("Invalid playlist source")
            }
        }
        "playlist_entries" -> {
            val parent=text(data,"playlist_id")
            if(parent.startsWith("video:") || parent.startsWith("music:")) {
                if(!data.isNull("upstream_id")) parent+"/upstream:"+text(data,"upstream_id")
                else if(!data.isNull("media_id")) {
                    val prefix=parent+"/media:"+mediaReference(data)+"/occurrence:"
                    require(key.startsWith(prefix)) { "Playlist entry belongs to a different media or parent" }
                    val rank=key.removePrefix(prefix)
                    require(rank.toLongOrNull()?.let { it>0 && it.toString()==rank }==true) { "Invalid playlist occurrence identity" }
                    key
                } else text(data,"id")
            } else text(data,"id")
        }
        "recent_collections" -> {
            val kind=text(data,"kind"); require(kind in setOf("album","playlist"))
            val local=data.opt("is_local"); require(local is Number && local.toLong() in 0..1 && local.toDouble()==local.toLong().toDouble())
            mode(data)+":"+kind+":"+local.toLong()+":"+text(data,"identity")
        }
        "sessions" -> { mode(data); mediaReference(data); text(data,"session") }
        "positions" -> mode(data)+":"+mediaReference(data)+":"+text(data,"session")
        "plays" -> { mode(data); mediaReference(data); null }
        "history_clear","resume_reset" -> null
        else -> throw IllegalArgumentException("Unsupported sync entity")
    }
    private fun identityScope(entity: String,key: String,data: JSONObject): String = when(entity) {
        "playlists" -> JSONArray(listOf(key,mode(data),text(data,"source"),data.optString("service_id"))).toString()
        "playlist_entries" -> JSONArray(listOf(key,text(data,"playlist_id"))).toString()
        "plays","positions" -> mode(data)+":"+mediaReference(data)
        "sessions" -> JSONArray(listOf(key,mode(data),mediaReference(data))).toString()
        else -> key
    }
    private fun validateCanonical(op: JSONObject) {
        val entity=op.getString("entity"); val key=op.getString("key"); val data=op.getJSONObject("data")
        canonicalKey(entity,key,data)?.let { require(key==it) { "Sync key does not match its record identity" } }
        if(entity !in setOf("sessions","history_clear","resume_reset")) text(data,"id")
        if(entity in LEDGER) require(!op.getBoolean("deleted")) { "Immutable sync events cannot be deleted" }
    }
    private fun verifyRecordIdentity(op: JSONObject) {
        val entity=op.getString("entity"); val key=op.getString("key"); val data=op.getJSONObject("data")
        val scope=identityScope(entity,key,data)
        db.rawQuery("SELECT data FROM sync_state WHERE entity=? AND record_key=?",arrayOf(entity,key)).use { c ->
            if(c.moveToFirst()) {
                val prior=JSONObject(c.getString(0))
                if(entity in LEDGER) require(jsonEqual(prior,data)) { "Immutable sync event was reused with different contents" }
                else require(identityScope(entity,key,prior)==scope) { "Sync record changed an immutable identity or parent" }
            }
        }
        if(data.isNull("id")) return
        val id=text(data,"id")
        // Earlier operations in this transaction are already in sync_state. This
        // also catches collisions in a catch-up batch before physical projection.
        db.rawQuery("SELECT record_key,data FROM sync_state WHERE entity=? AND json_extract(data,'$.id')=?",arrayOf(entity,id)).use { c ->
            while(c.moveToNext()) require(identityScope(entity,c.getString(0),JSONObject(c.getString(1)))==scope) {
                "Sync record ID belongs to another identity or parent"
            }
        }
        physicalIdentitySql(entity)?.let { sql ->
            db.rawQuery(sql,arrayOf(id)).use { c -> if(c.moveToFirst()) {
                val physicalKey=c.getString(0)
                val expected=if(entity in setOf("plays","positions")) mode(data)+":"+mediaReference(data) else key
                require(physicalKey==expected) { "Sync record ID belongs to another local identity" }
                if(entity=="playlists") require(c.getString(1)==mode(data) && c.getString(2)==text(data,"source") && c.getString(3)==(if(data.isNull("service_id")) null else text(data,"service_id"))) {
                    "Sync playlist changed its immutable section or source"
                }
                if(entity=="playlist_entries") require(c.getString(1)==text(data,"playlist_id")) { "Sync playlist entry changed its parent" }
            } }
        }
    }
    private fun physicalIdentitySql(entity: String): String? = when(entity) {
        "media" -> "SELECT 'youtube:'||service_id FROM media WHERE id=?"
        "creators" -> "SELECT 'youtube:'||kind||':'||service_id FROM creators WHERE id=?"
        "media_creators" -> "SELECT 'youtube:'||m.service_id||'/youtube:'||c.kind||':'||c.service_id FROM media_creators r JOIN media m ON m.id=r.media_id JOIN creators c ON c.id=r.creator_id WHERE r.id=?"
        "follows" -> "SELECT 'youtube:'||c.kind||':'||c.service_id FROM follows r JOIN creators c ON c.id=r.creator_id WHERE r.id=?"
        "likes" -> "SELECT r.mode||':youtube:'||m.service_id FROM likes r JOIN media m ON m.id=r.media_id WHERE r.id=?"
        "feedback" -> "SELECT r.mode||':'||COALESCE('youtube:'||m.service_id,'youtube:'||c.kind||':'||c.service_id) FROM feedback r LEFT JOIN media m ON m.id=r.media_id LEFT JOIN creators c ON c.id=r.creator_id WHERE r.id=?"
        "playlists" -> "SELECT CASE WHEN source='local' THEN id ELSE mode||':'||service_id END,mode,source,service_id FROM playlists WHERE id=?"
        "playlist_entries" -> """SELECT CASE WHEN p.source='local' THEN r.id WHEN r.upstream_id IS NOT NULL THEN p.mode||':'||p.service_id||'/upstream:'||r.upstream_id WHEN r.media_id IS NOT NULL THEN p.mode||':'||p.service_id||'/media:youtube:'||m.service_id||'/occurrence:'||(SELECT COUNT(*) FROM playlist_entries occurrence WHERE occurrence.playlist_id=r.playlist_id AND occurrence.media_id=r.media_id AND occurrence.ordinal<=r.ordinal) ELSE r.id END,
            CASE WHEN p.source='local' THEN p.id ELSE p.mode||':'||p.service_id END FROM playlist_entries r JOIN playlists p ON p.id=r.playlist_id LEFT JOIN media m ON m.id=r.media_id WHERE r.id=?""".trimIndent()
        "recent_collections" -> "SELECT mode||':'||kind||':'||is_local||':'||identity FROM recent_collections WHERE id=?"
        "plays" -> "SELECT r.mode||':youtube:'||m.service_id FROM history r JOIN media m ON m.id=r.media_id WHERE r.id=?"
        "positions" -> "SELECT r.mode||':youtube:'||m.service_id FROM positions r JOIN media m ON m.id=r.media_id WHERE r.id=?"
        else -> null
    }
    private fun verifyReplay(op: JSONObject): Boolean {
        var found=false
        db.rawQuery("SELECT id,actor,counter,clock,entity,record_key,deleted,data,context FROM sync_ops WHERE id=? OR (actor=? AND counter=?)",arrayOf(op.getString("id"),op.getString("actor"),op.getLong("counter").toString())).use { c ->
            while(c.moveToNext()) {
                val stored=JSONObject().put("id",c.getString(0)).put("actor",c.getString(1)).put("counter",c.getLong(2)).put("clock",c.getLong(3))
                    .put("entity",c.getString(4)).put("key",c.getString(5)).put("deleted",c.getInt(6)!=0).put("data",JSONObject(c.getString(7))).put("context",JSONObject(c.getString(8)))
                for(field in stored.keys()) require(jsonEqual(stored.get(field),op.get(field))) { "Operation identity was reused with different contents" }
                found=true
            }
        }
        return found
    }
    private fun jsonEqual(a: Any?,b: Any?): Boolean {
        if(a is JSONObject && b is JSONObject) {
            val keys=a.keys().asSequence().toSet()
            return keys==b.keys().asSequence().toSet() && keys.all { jsonEqual(a.get(it),b.get(it)) }
        }
        if(a is Number && b is Number) return a.toDouble()==b.toDouble()
        return a==b
    }
    private fun materialize() {
        val context=app ?: error("Shared library context unavailable")
        val statements=JSONArray(context.assets.open("shared/materialize-v1.statements.json").bufferedReader().use { it.readText() })
        for(i in 0 until statements.length()) db.execSQL(statements.getString(i))
    }
    fun clearHistory(mode: String,media: String?=null,resume: Boolean=true) {
        val data=JSONObject().put("mode",mode).put("resume",0)
        if(media!=null) data.put("media_id","youtube:$media")
        purgeLegacyActivity(mode,media,true,resume)
        emit("history_clear",data)
        if(resume) emit("resume_reset",JSONObject(data.toString()))
        db.execSQL("UPDATE sync_meta SET importing=1 WHERE singleton=1")
        val args=if(media==null) arrayOf(mode) else arrayOf(mode,media)
        val filter=if(media==null) "mode=?" else "mode=? AND media_id IN (SELECT id FROM media WHERE service_id=?)"
        db.execSQL("DELETE FROM history WHERE $filter",args)
        if(resume) { db.execSQL("DELETE FROM positions WHERE $filter",args); db.execSQL("DELETE FROM sync_sessions WHERE $filter",args) }
        if(media==null) db.execSQL("DELETE FROM recent_collections WHERE mode=?",arrayOf<Any?>(mode))
        db.execSQL("UPDATE sync_meta SET importing=0 WHERE singleton=1")
    }
    fun removeHistory(mode: String,media: String) = clearHistory(mode,media,false)
    fun resetPosition(mode: String,media: String,completed: Boolean=false) {
        purgeLegacyActivity(mode,media,false,true)
        emit("resume_reset",JSONObject().put("mode",mode).put("media_id","youtube:$media"))
        db.execSQL("UPDATE sync_meta SET importing=1 WHERE singleton=1")
        db.execSQL("DELETE FROM positions WHERE mode=? AND media_id IN (SELECT id FROM media WHERE service_id=?)",arrayOf<Any?>(mode,media))
        db.execSQL("DELETE FROM sync_sessions WHERE mode=? AND media_id IN (SELECT id FROM media WHERE service_id=?)",arrayOf<Any?>(mode,media))
        db.execSQL("UPDATE sync_meta SET importing=0 WHERE singleton=1")
        if(completed) {
            val local=db.rawQuery("SELECT id FROM media WHERE service_id=?",arrayOf(media)).use { check(it.moveToFirst()); it.getString(0) }
            val session=UUID.randomUUID().toString().replace("-",""); val t=System.currentTimeMillis()*1000
            beginSession(local,media,mode,session)
            val duration=db.rawQuery("SELECT COALESCE(duration,0) FROM media WHERE id=?",arrayOf(local)).use { it.moveToFirst(); it.getDouble(0) }
            db.execSQL("INSERT INTO positions(id,media_id,mode,seconds,completed,created_at,modified_at) VALUES(?,?,?,?,1,?,?)",arrayOf<Any?>(UUID.randomUUID().toString(),local,mode,duration,t,t))
        }
    }
    fun beginSession(localMedia: String,service: String,mode: String,session: String) {
        db.execSQL("INSERT INTO sync_sessions(media_id,mode,session,sequence) VALUES(?,?,?,0) ON CONFLICT(media_id,mode) DO UPDATE SET session=excluded.session,sequence=0",arrayOf<Any?>(localMedia,mode,session))
        db.execSQL("INSERT INTO sync_local(entity,record_key,data) VALUES('sessions',?,?)",arrayOf<Any?>(session,JSONObject().put("media_id","youtube:$service").put("mode",mode).put("session",session).toString()))
    }
    private fun purgeLegacyActivity(mode: String?,media: String?,history: Boolean,resume: Boolean) {
        val legacy=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='android_legacy_records'",emptyArray()).use { it.moveToFirst() }
        if(legacy) {
            val collections=mutableListOf<String>()
            if(history) collections+="history"
            if(resume) collections+="positions"
            if(collections.isNotEmpty()) {
                val filter=StringBuilder("collection IN (").append(collections.joinToString(",") { "?" }).append(")")
                val args=collections.toMutableList()
                if(mode!=null) { filter.append(" AND surface=?"); args+=mode }
                if(media!=null) { filter.append(" AND id=?"); args+=media }
                db.execSQL("DELETE FROM android_legacy_records WHERE $filter",args.toTypedArray())
            }
        }
        if(resume) {
            val filter=StringBuilder("kind='media'")
            val args=mutableListOf<String>()
            if(mode!=null) { filter.append(" AND surface=?"); args+=mode }
            if(media!=null) { filter.append(" AND id=?"); args+=media }
            db.execSQL("UPDATE android_media_metadata SET value=json_remove(value,'$.positionSeconds','$.completed','$.playedSeconds','$.updatedAt') WHERE $filter",args.toTypedArray())
        }
    }
    private fun emit(entity: String,data: JSONObject) = db.execSQL("INSERT INTO sync_local(entity,record_key,data) VALUES(?,?,?)",arrayOf<Any?>(entity,UUID.randomUUID().toString().replace("-",""),data.toString()))
    private fun validate(op: JSONObject) {
        require(op.toString().toByteArray().size<=65536) { "Sync operation exceeds limit" }
        for(field in listOf("id","actor")) require(op.getString(field).matches(HEX)) { "Invalid operation identity" }
        require(op.getLong("counter") in 1..MAX_COUNTER && op.getLong("clock") in 1..MAX_COUNTER) { "Invalid operation version" }
        require(op.getString("entity") in ENTITIES && op.getString("key").length in 1..2048)
        require(op.get("deleted") is Boolean)
        val context=op.getJSONObject("context"); require(context.length()<=128)
        for(actor in context.keys()) require(actor.matches(HEX) && context.getLong(actor) in 0..MAX_COUNTER)
        val data=op.getJSONObject("data"); require(data.length()<=32 && data.toString().toByteArray().size<=32768)
        for(field in data.keys()) {
            require(field in FIELDS) { "Sync record contains unsupported fields" }
            val value=data.get(field)
            require(value===JSONObject.NULL || value is String || value is Number || value is Boolean) { "Invalid sync record value" }
            if(value is String) require(value.length<=16384)
            if(value is Number) require(value.toDouble().isFinite())
        }
        if(data.has("mode") && !data.isNull("mode")) require(data.getString("mode") in setOf("music","video"))
        if(data.has("media_id") && !data.isNull("media_id")) require(data.getString("media_id").matches(Regex("youtube:[A-Za-z0-9_.@-]{1,256}"))) { "Invalid canonical media reference" }
        if(data.has("seconds")) require(data.getDouble("seconds")>=0)
        if(data.has("amount")) require(data.getLong("amount") in 1..1000000000)
        validateCanonical(op)
        for(field in listOf("artwork_uri")) if(!data.isNull(field) && data.has(field)) require(LocalLibrary.publicArtwork(data.getString(field))) { "Non-public artwork cannot be shared" }
    }
    companion object {
        private const val ACTIVITY_FILTER = "(entity NOT IN ('plays','recent_collections','positions','sessions','resume_reset','history_clear') OR (entity IN ('plays','recent_collections','history_clear') AND (SELECT share_history FROM sync_meta WHERE singleton=1)=1) OR (entity IN ('positions','sessions','resume_reset') AND (SELECT share_resume FROM sync_meta WHERE singleton=1)=1))"
        private const val METADATA_FILTER = "(entity NOT IN ('media','creators','media_creators') OR EXISTS(SELECT 1 FROM android_shared_metadata allowed WHERE allowed.entity=sync_ops.entity AND allowed.record_key=sync_ops.record_key))"
        private val LEDGER=setOf("plays","sessions","history_clear","resume_reset")
        private val HEX=Regex("[a-f0-9]{32}")
        private const val MAX_COUNTER=9007199254740991L
        private val ENTITIES=setOf("media","creators","media_creators","follows","playlists","playlist_entries","likes","feedback","recent_collections","plays","sessions","positions","history_clear","resume_reset")
        private val FIELDS=setOf("id","provider","service_id","kind","title","duration","is_live","created_at","modified_at","revision","artwork_uri","view_count_text","published_text","published_at","music_byline","video_byline","name","media_id","creator_id","mode","source","snapshot_at","refresh_state","playlist_id","upstream_id","unavailable","ordinal","action","identity","is_local","byline","played_at","amount","seconds","completed","session","sequence","resume")
        private fun shared(entity: String,history: Boolean,resume: Boolean)=when(entity) { "plays","recent_collections" -> history; "positions","sessions","resume_reset" -> resume; "history_clear" -> history; else -> true }
    }
}
