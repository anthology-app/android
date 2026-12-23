package com.vysp3r.anthology.local

import android.content.Context
import android.os.Looper
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.sync.SyncScheduler
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Offline library with desktop relational identities; optional sync only exchanges allowlisted rows. */
class LocalLibrary(context: Context, databaseName: String? = null) : java.io.Closeable {
    private val app = context.applicationContext
    private val owner = if (databaseName == null) localProfileId(app) else null
    private val name = databaseName ?: databaseFileName(requireNotNull(owner))
    private val helper = LibraryDatabase(app, name)
    // Separate helpers can otherwise both see version zero on the first launch.
    private val db get() = synchronized(databaseOpenLock) { helper.writableDatabase }
    private val records get() = LibraryRecords(db)
    private val sync get() = LibrarySyncStore(db, app)
    private fun surface(value: String) { require(value in setOf("music", "video")) }

    @Synchronized fun bootstrap(route: String): JSONObject {
        surface(route)
        if (owner != null && historyPause?.first != owner) historyPaused()
        return transaction { records.bootstrap(route) }
    }
    @Synchronized internal fun playbackActivity(route: String): JSONObject {
        surface(route)
        return transaction { records.playbackActivity(route) }
    }
    @Synchronized internal fun itemStatus(route: String, id: String, creators: JSONArray): JSONObject {
        surface(route)
        require(id.isNotBlank() && id.length <= 800 && creators.length() <= 20)
        return records.itemStatus(route, id, creators)
    }
    @Synchronized fun remember(route: String, items: JSONArray) {
        surface(route); require(items.length() <= 10000)
        transaction { for(i in 0 until items.length()) items.optJSONObject(i)?.let { if(it.optString("id",it.optString("mediaId")).isNotBlank()) records.remember(route,it) } }
    }
    @Synchronized fun seedSnapshot(route: String, document: JSONObject) {
        surface(route); val source = document.optJSONObject("library") ?: return
        transaction {
            for(collection in LibraryRecords.COLLECTIONS) source.optJSONArray(collection)?.let { values ->
                for(i in 0 until values.length()) values.optJSONObject(i)?.let { value ->
                    val payload = metadata(value.optJSONObject("payload") ?: value)
                    val id = value.optString("subjectId",value.optString("mediaId",payload.optString("id")))
                    if(id.isNotBlank() && records.find(route,collection,id)==null) {
                        if(collection=="history") records.progress(route,JSONObject(value.toString()).put("mediaId",id).put("item",payload).put("playId","import:$route:$id"))
                        else records.setSignal(route,collection,id,payload,true)
                    }
                }
            }
            source.optJSONArray("playlists")?.let { lists -> for(i in 0 until lists.length()) lists.optJSONObject(i)?.let { value ->
                val legacy=value.optString("playlistId",value.optString("id")); if(legacy.isNotBlank()) {
                    val id=runCatching { UUID.fromString(legacy.removePrefix("local-")).toString() }.getOrElse { UUID.nameUUIDFromBytes("import:$route:$legacy".toByteArray()).toString() }
                    records.createPlaylist(route,value.optString("name",value.optString("title","Saved playlist")).take(120),id)
                    value.optJSONArray("items")?.let { items -> for(j in 0 until items.length()) items.optJSONObject(j)?.let { item ->
                        records.addItem(route,id,item,UUID.nameUUIDFromBytes("import-entry:$route:$legacy:$j".toByteArray()).toString())
                    } }
                }
            } }
        }
    }

    /** Provider work runs outside this transaction and receives null for its own operations. */
    @Synchronized fun action(route: String, body: JSONObject, operationId: String? = null): JSONObject? {
        surface(route); val action=body.optString("action"); if(action !in ACTIONS) return null
        if (action == "suggestions") {
            val search = SearchQueries(db)
            return JSONObject().put("suggestions", search.suggestions(route, body.optString("query")))
                .put("liveEnabled", search.liveEnabled())
        }
        if (action == "library-search") {
            val query = body.getString("query")
            require(SearchQueries.valid(query))
            return transaction { JSONObject().put("items", JSONArray(records.searchLibrary(route, JSONArray(LocalLibrarySearch.terms(query))))) }
        }
        if (action == "library-pins") return JSONObject().put("items", JSONArray(records.pins(route)))
        val signature=java.security.MessageDigest.getInstance("SHA-256").digest((route+":"+body.toString()).toByteArray()).joinToString("") { "%02x".format(it) }
        var playbackChange = LibraryRecords.PlaybackChange.None
        fun perform() = transaction {
            if(operationId!=null) records.receipt(operationId)?.let { (original,value) ->
                require(original==signature) { "Operation identifier was already used for a different edit" }; return@transaction value
            }
            val value=when(action) {
                "signal","remove-signal" -> {
                    val id=body.getString("subjectId"); val item=body.optJSONObject("item") ?: records.metadata(route,id) ?: JSONObject().put("id",id)
                    val collection=when(body.getString("kind")) {
                        "follow","subscribe" -> "follows"; "dislike" -> "dislikes"
                        "like" -> when(item.optString("type")) { "album" -> "albums"; "playlist" -> "savedPlaylists"; else -> "likes" }
                        else -> throw IllegalArgumentException("Unsupported library action")
                    }
                    records.setSignal(route,collection,id,item,action=="signal"); records.bootstrap(route)
                }
                "set-library-pin" -> {
                    records.setPin(route, body.getString("kind"), body.getString("id"), body.getBoolean("pinned"))
                    JSONObject().put("items", JSONArray(records.pins(route)))
                }
                "like-status","set-like" -> {
                    val id=body.getString("mediaId")
                    if(action=="set-like") records.setSignal(route,"likes",id,body.optJSONObject("item") ?: JSONObject().put("id",id).put("type",if(route=="music") "song" else "video"),body.getBoolean("liked"))
                    JSONObject().put("liked",records.find(route,"likes",id)!=null)
                }
                "create-playlist" -> {
                    val title=body.getString("name").trim(); require(title.isNotEmpty() && title.length<=120)
                    val id=records.createPlaylist(route,title); JSONObject().put("playlist",records.playlist(route,id))
                }
                "rename-playlist" -> {
                    val title=body.getString("name").trim(); require(title.isNotEmpty() && title.length<=120)
                    val id=body.getString("playlistId"); records.playlist(route,id); records.renamePlaylist(route,id,title)
                    JSONObject().put("playlist",records.playlist(route,id))
                }
                "delete-playlist" -> { records.deletePlaylist(route,body.getString("playlistId")); JSONObject().put("ok",true) }
                "mirror-items" -> records.mirror(route,body.optString("browseId",body.optString("playlistId"))) ?: throw IllegalArgumentException("No complete saved playlist snapshot is available. Refresh this mirror while online.")
                "playlist-items" -> { val id=body.getString("playlistId"); JSONObject().put("items",JSONArray(records.playlistItems(route,id))).put("playlist",records.playlist(route,id)).put("complete",true) }
                "add-playlist-item" -> {
                    val id=body.getString("playlistId"); records.playlist(route,id); records.addItem(route,id,body.getJSONObject("item")); JSONObject().put("ok",true)
                }
                "undo-playlist-item" -> records.resolveRemoval(route,body,undo = true)
                "remove-playlist-item" -> if (body.has("previous") || body.has("next")) {
                    records.resolveRemoval(route,body,undo = false)
                } else {
                    val id = body.getString("playlistId")
                    records.playlist(route,id)
                    val entry = body.optString("entryId")
                    records.removeItem(route,id,entry.ifBlank { body.getString("subjectId") },entry.isNotBlank())
                    JSONObject().put("ok",true)
                }
                "reorder-playlist" -> {
                    records.playlist(route,body.getString("playlistId")); val ids=body.getJSONArray("items"); val requested=(0 until ids.length()).map { i -> ids.optJSONObject(i)?.let { it.optString("entryId",it.getString("id")) } ?: ids.getString(i) }
                    records.reorder(route,body.getString("playlistId"),requested); JSONObject().put("ok",true)
                }
                "playback-progress","listening" -> {
                    playbackChange = records.progress(route, body)
                    JSONObject().put("ok", true)
                }
                "hide-creator" -> { records.hideCreator(route,body.getString("creatorId"),body.optJSONObject("item") ?: JSONObject(),body.optBoolean("hidden",true)); records.bootstrap(route) }
                "reset-recommendations" -> { records.resetRecommendations(); records.bootstrap(route) }
                "cache-recommendations" -> {
                    val generation=if(body.has("expectedGeneration")) body.get("expectedGeneration").let { require(it is Int || it is Long); (it as Number).toLong().also { value -> require(value>=0) } } else null
                    val accepted=records.cacheRecommendations(route,body.getJSONArray("items"),generation,com.vysp3r.anthology.MediaCachePreferences.metadataLimit(app))
                    JSONObject().put("ok",accepted).put("stale",!accepted)
                }
                "touch-collection" -> { records.touchCollection(route,body.getJSONObject("item")); JSONObject().put("ok",true) }
                "clear-history" -> { records.clearHistory(route); JSONObject().put("ok",true) }
                "remove-history" -> { sync.removeHistory(route,body.getString("mediaId")); JSONObject().put("ok",true) }
                "reset-progress" -> { sync.resetPosition(route,body.getString("mediaId")); JSONObject().put("ok",true) }
                "set-watched" -> { val media=body.getString("mediaId"); val watched=body.optBoolean("watched",true); sync.resetPosition(route,media,watched); if(!watched) sync.removeHistory(route,media); JSONObject().put("ok",true) }
                "pause-history" -> { records.setting("history_paused",body.getBoolean("paused").toString()); JSONObject().put("ok",true) }
                "remove-search-query" -> {
                    SearchQueries(db).remove(route, body.getString("query"))
                    JSONObject().put("ok", true)
                }
                "save-queue" -> {
                    val raw=body.getJSONObject("queue"); val items=raw.optJSONArray("items") ?: JSONArray()
                    val clean=JSONArray(); for(i in 0 until items.length()) clean.put(metadata(items.getJSONObject(i)).apply {
                        items.getJSONObject(i).optString("entryId").takeIf { it.matches(Regex("[A-Za-z0-9_.:@-]{1,256}")) }?.let { put("entryId", it) }
                    })
                    val seconds=raw.optDouble("position",0.0); require(seconds.isFinite() && seconds>=0)
                    val queue = JSONObject().put("items", clean).put("index", raw.optInt("index",0).coerceIn(0,maxOf(0,items.length()-1)))
                        .put("position", seconds).put("repeat", raw.optString("repeat").takeIf { it in setOf("off","one","all") } ?: "off")
                    if (records.historyPaused()) retainQueuePosition(queue, records.setting("queue:$route")?.let(::JSONObject))
                    records.setting("queue:$route", queue.toString())
                    JSONObject().put("ok",true)
                }
                "queue" -> records.setting("queue:$route")?.let(::JSONObject) ?: JSONObject().put("items",JSONArray())
                else -> error("Unsupported local operation")
            }
            if(operationId!=null) records.receipt(operationId,signature,value)
            value
        }
        val result = if (action == "pause-history") synchronized(historyPauseLock) {
            perform().also { cacheHistoryPaused(records.historyPaused()) }
        } else perform()
        if (action in MUTATIONS) {
            when (action) {
                "playback-progress", "listening" -> when (playbackChange) {
                    LibraryRecords.PlaybackChange.Library -> changed(route)
                    LibraryRecords.PlaybackChange.Position -> changed(route, positionOnly = true)
                    LibraryRecords.PlaybackChange.None -> Unit
                }
                else -> changed(route)
            }
            if (action == "reset-recommendations") changed(if (route == "music") "video" else "music")
            SyncScheduler.changed(app)
        }
        return result
    }
    @Synchronized fun receipt(id: String): JSONObject? = records.receipt(id)?.second
    @Synchronized internal fun downloadMembers(route: String, kind: String, id: String): JSONArray? =
        transaction { records.downloadMembers(route,kind,id) }
    @Synchronized fun savedPlaylist(route: String,id: String): Boolean = records.find(route,"savedPlaylists",id)!=null || records.find(route,"albums",id)!=null
    @Synchronized fun mirror(route: String,id: String): JSONObject? = transaction { records.mirror(route,id) }
    @Synchronized fun replaceMirror(route: String,id: String,page: JSONObject) {
        surface(route); require(page.optBoolean("complete") && !page.optBoolean("incomplete") && page.optBoolean("snapshotSafe",page.optBoolean("snapshot_safe",true)))
        require(page.optString("continuation").let { it.isBlank() || it=="null" })
        transaction { records.replaceMirror(route,id,page) }; changed(route); SyncScheduler.changed(app)
    }
    /** Desktop portable archive; writes commit together and retain device-owned downloads and pairing. */
    @Synchronized fun exportBackup(includeHistory: Boolean = false): String = transaction { JSONObject(PortableLibraryBackup(db).export(includeHistory)).apply {
        val preferences = LibraryBackupPreferences(app)
        preferences.exportInto(getJSONObject("settings"))
        preferences.exportNormalization(this)
    }.toString(2).also { require(it.toByteArray().size<=PortableLibraryBackup.MAX_BYTES) } }
    @Synchronized fun importBackup(data: String): Int {
        val backup=PortableLibraryBackup(db); val validated=backup.validate(data)
        val count=synchronized(historyPauseLock) {
            transaction { backup.restore(validated) }.also { cacheHistoryPaused(records.historyPaused()) }
        }
        // The database is already durable. A preference persistence failure must never report rollback.
        runCatching { LibraryBackupPreferences(app).restore(validated.getJSONObject("settings"), validated.opt("music_normalization") as? Boolean) }
        changed("music"); changed("video"); SyncScheduler.changed(app)
        return count
    }
    @Synchronized fun historyPaused(): Boolean = synchronized(historyPauseLock) {
        records.historyPaused().also(::cacheHistoryPaused)
    }
    private fun cacheHistoryPaused(paused: Boolean) {
        owner?.let { historyPause = it to paused }
    }
    @Synchronized internal fun searchPreferences() = SearchQueries(db).let { it.paused() to it.liveEnabled() }
    @Synchronized internal fun configureSearch(paused: Boolean? = null, live: Boolean? = null) =
        transaction { SearchQueries(db).configure(paused, live) }
    @Synchronized internal fun clearSearchHistory() = transaction { SearchQueries(db).clear() }
    @Synchronized internal fun rememberSearch(route: String, value: String) {
        surface(route)
        transaction { SearchQueries(db).remember(route, value) }
    }
    @Synchronized internal fun liveSearchSuggestionsEnabled() = SearchQueries(db).liveEnabled()
    @Synchronized fun syncDeviceId(): String = transaction { sync.deviceId() }
    @Synchronized fun syncPending(): Int = transaction { sync.pending() }
    @Synchronized fun syncRequest(history: Boolean,resume: Boolean): JSONObject = transaction { sync.request(history,resume) }
    @Synchronized fun syncApply(response: JSONObject, history: Boolean? = null, resume: Boolean? = null) {
        transaction {
            if (history != null && resume != null) sync.setSharing(history, resume)
            sync.apply(response)
        }
        if (!response.optBoolean("more", false)) { changed("music"); changed("video") }
    }
    @Synchronized fun syncAttach(groupId: String,epoch: String) { transaction { sync.attach(groupId,epoch) } }
    @Synchronized fun syncForget() { transaction { sync.forget() } }
    @Synchronized fun syncResetCursor() { transaction { sync.resetCursor() } }
    @Synchronized internal fun <T> subscriptions(block: (SubscriptionFeedStore) -> T): T = transaction { block(SubscriptionFeedStore(db,com.vysp3r.anthology.MediaCachePreferences.metadataLimit(app))) }
    /** Remove disposable browsing data without deleting portable library identities or feedback. */
    @Synchronized fun clearMetadataCache() = transaction {
        for(route in listOf("music","video")) records.setting("recommendations-generation:$route",Math.addExact(records.recommendationGeneration(route),1L).toString())
        db.execSQL("DELETE FROM settings WHERE id IN ('recommendations:music','recommendations:video')")
        db.execSQL("DELETE FROM android_subscription_items")
        db.execSQL("DELETE FROM android_subscription_channels")
        db.execSQL("DELETE FROM android_media_metadata WHERE kind IN ('media','creator')")
    }
    @Synchronized fun trimMetadataCache(limit: Int) = transaction {
        require(limit in 128..8192)
        db.execSQL("DELETE FROM android_media_metadata WHERE kind IN ('media','creator') AND rowid NOT IN (SELECT rowid FROM android_media_metadata WHERE kind IN ('media','creator') ORDER BY rowid DESC LIMIT $limit)")
        db.execSQL("DELETE FROM android_subscription_items WHERE rowid NOT IN (SELECT rowid FROM android_subscription_items ORDER BY published_at DESC,seen_at DESC,media_id LIMIT $limit)")
        // Restart public paging after a budget change so an evicted prefix cannot hide uploads.
        db.execSQL("UPDATE android_subscription_channels SET follow_id=lower(hex(randomblob(16))),cursor=NULL,exhausted=0,pages=0,checked_at=0,next_attempt=0")
        for(route in listOf("music","video")) {
            val candidates=runCatching { JSONArray(records.setting("recommendations:$route") ?: "[]") }.getOrDefault(JSONArray())
            if(candidates.length()>limit) records.setting("recommendations:$route",JSONArray((0 until limit).map { candidates.getJSONObject(it) }).toString())
        }
    }
    internal fun databaseForTests() = db
    private fun <T> transaction(block: () -> T): T {
        db.beginTransaction()
        try { val result=block(); db.setTransactionSuccessful(); return result } finally { db.endTransaction() }
    }
    private fun changed(route: String, positionOnly: Boolean = false) {
        for (observer in observers) {
            if (observer.database == name && observer.route == route && observer.positionOnly == positionOnly)
                runCatching { observer.callback() }
        }
    }
    override fun close() = helper.close()
    companion object {
        private data class Observer(val database: String, val route: String, val positionOnly: Boolean, val callback: () -> Unit)
        private val observers=java.util.concurrent.CopyOnWriteArrayList<Observer>()
        private val databaseOpenLock = Any()
        internal fun observeChanges(context: Context, route: String, positionOnly: Boolean = false, callback: () -> Unit): java.io.Closeable {
            require(route in setOf("music","video"))
            val observer = Observer(databaseFileName(localProfileId(context)), route, positionOnly, callback)
            observers.add(observer)
            return java.io.Closeable { observers.remove(observer) }
        }
        private fun localProfileId(context: Context): String =
            NativeSecurity.localOwner(context)?.optString("profileId")?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("Local library has not been initialized")
        private fun databaseFileName(owner: String): String {
            val digest=java.security.MessageDigest.getInstance("SHA-256").digest(owner.toByteArray()).joinToString("") { "%02x".format(it) }
            return "anthology-library-$digest.sqlite"
        }
        private val MUTATIONS=setOf("hide-creator","reset-recommendations","touch-collection","signal","remove-signal","set-like","create-playlist","rename-playlist","delete-playlist","add-playlist-item","remove-playlist-item","reorder-playlist","playback-progress","listening","clear-history","remove-history","reset-progress","set-watched","pause-history")
        private val ACTIONS=MUTATIONS+setOf("undo-playlist-item","cache-recommendations","mirror-items","like-status","playlist-items","suggestions","remove-search-query","save-queue","queue","library-search","library-pins","set-library-pin")
        private val historyPauseLock = Any()
        @Volatile private var historyPause: Pair<String, Boolean>? = null
        /** Queue and listening callbacks can run on main before async library initialization. */
        internal fun playbackHistoryPaused(context: Context, owner: String): Boolean =
            historyPause?.takeIf { it.first == owner }?.second
                ?: if (Looper.myLooper() == Looper.getMainLooper()) true
                else runCatching {
                    if (localProfileId(context) != owner) true else LocalLibrary(context).use { it.historyPaused() }
                }.getOrDefault(true)

        /** Keep the saved timestamp for the same item when only its queue is edited. */
        internal fun retainQueuePosition(queue: JSONObject, previous: JSONObject?) {
            fun identity(value: JSONObject) = value.optJSONArray("items")?.optJSONObject(value.optInt("index", -1))?.let {
                it.optString("id") + ":" + it.optString("entryId",it.optString("queueOccurrence"))
            }
                ?: value.optString("mediaId").ifBlank { value.optString("key") }
            val id = identity(queue)
            val saved = if (id.isNotBlank() && previous != null && identity(previous) == id) previous.optDouble("position", 0.0) else 0.0
            queue.put("position", saved.takeIf { it.isFinite() && it >= 0 } ?: 0.0)
        }
        fun metadata(raw: JSONObject): JSONObject = JSONObject().apply {
            for(key in listOf("id","mediaId","title","author","artist","channel","type","kind","artistId","albumId","album","channelId","publishedText","viewCountText"))
                raw.optString(key).takeIf { it.isNotBlank() && it!="null" }?.let { put(key,it.take(2048)) }
            if(!has("id") && has("mediaId")) put("id",getString("mediaId"))
            for(key in listOf("durationSeconds","duration_seconds")) raw.optDouble(key,Double.NaN).takeIf { it.isFinite() && it>=0 }?.let { put("durationSeconds",it) }
            for(key in listOf("available","isLive","is_live")) if(raw.has(key)) put(key,raw.optBoolean(key))
            (raw.opt("isExplicit") as? Boolean)?.let { put("isExplicit", it) }
            raw.optLong("publishedAt").takeIf { it > 0 }?.let { put("publishedAt", it) }
            raw.optJSONArray("artists")?.let { values -> put("artists",JSONArray((0 until minOf(values.length(),20)).mapNotNull { i -> values.optJSONObject(i)?.let { metadata(it).apply { if(it.has("name")) put("name",it.optString("name").take(160)) } } })) }
            raw.optString("artwork").takeIf(::publicArtwork)?.let { put("artwork",it) }
        }
        fun publicArtwork(value: String): Boolean = com.vysp3r.anthology.PublicArtwork.allowed(value)
    }
}
