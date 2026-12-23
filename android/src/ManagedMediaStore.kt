package com.vysp3r.anthology

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import org.json.JSONArray
import java.io.File

/** Media and manifests are stored without application encryption. Legacy GCM
 * records remain readable. A transaction publishes verified completion. */
class ManagedMediaStore(private val context: Context) : java.io.Closeable {
    override fun close() = synchronized(processLock) { database.close() }
    private val database = SQLiteDatabase.openOrCreateDatabase(File(context.filesDir,"managed-media.sqlite"),null).apply {
        execSQL("CREATE TABLE IF NOT EXISTS manifests (id TEXT PRIMARY KEY, owner TEXT NOT NULL, value BLOB NOT NULL)")
        execSQL("CREATE TABLE IF NOT EXISTS chunks (id TEXT NOT NULL, idx INTEGER NOT NULL, location TEXT NOT NULL, digest TEXT NOT NULL, size INTEGER NOT NULL, PRIMARY KEY(id,idx))")
        execSQL("CREATE TABLE IF NOT EXISTS pending_chunks (location TEXT PRIMARY KEY)")
        execSQL("CREATE TABLE IF NOT EXISTS pairs (id TEXT PRIMARY KEY, owner TEXT NOT NULL, value BLOB NOT NULL)")
    }
    init {
        synchronized(processLock) {
            // Existing rows use GCM. Explicit per-row encoding also supports a
            // partially downloaded legacy item completed with plaintext chunks.
            database.beginTransaction()
            try {
                for(table in listOf("manifests","pairs","chunks")) {
                    val hasEncoding=database.rawQuery("PRAGMA table_info($table)",null).use { c ->
                        var found=false
                        while(c.moveToNext()) if(c.getString(1)=="encoding") found=true
                        found
                    }
                    if(!hasEncoding) database.execSQL("ALTER TABLE $table ADD COLUMN encoding INTEGER NOT NULL DEFAULT 1")
                }
                val hasAudioLookup = database.rawQuery("PRAGMA table_info(manifests)", null).use { columns ->
                    generateSequence { if (columns.moveToNext()) columns.getString(1) else null }.any { it == "audio_lookup" }
                }
                if (!hasAudioLookup) {
                    database.execSQL("ALTER TABLE manifests ADD COLUMN audio_lookup TEXT")
                    database.execSQL("CREATE INDEX manifests_audio_lookup ON manifests(owner,audio_lookup)")
                }
                database.setTransactionSuccessful()
            } finally { database.endTransaction() }
            if(!recovered) {
                database.rawQuery("SELECT location FROM pending_chunks",null).use { c -> while(c.moveToNext()) {
                    val location=c.getString(0)
                    try {
                        if(location.startsWith("content:")) DocumentsContract.deleteDocument(context.contentResolver,Uri.parse(location))
                        else { val file=chunkFile(location); require(!file.exists() || file.delete()); val partial=File(file.parentFile,"${file.name}.partial"); require(!partial.exists() || partial.delete()) }
                        database.execSQL("DELETE FROM pending_chunks WHERE location=?",arrayOf(location))
                    } catch(_:Exception) { /* Removable storage can be reinserted; retain its cleanup journal. */ }
                } }
                File(context.filesDir,"managed-chunks").listFiles()?.filter { it.name.endsWith(".partial") }?.forEach { it.delete() }
                recovered=true
            }
        }
    }
    companion object {
        private val changes = java.util.concurrent.atomic.AtomicLong()
        private val changeListeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()
        fun revision(): Long = changes.get()
        /** Process-local invalidation only; consumers must recheck the active owner before reading. */
        fun observeChanges(listener: () -> Unit): java.io.Closeable {
            changeListeners.add(listener)
            return java.io.Closeable { changeListeners.remove(listener) }
        }
        private fun changed() {
            changes.incrementAndGet()
            // Observers enqueue work only and must never break an already committed write.
            changeListeners.forEach { listener -> runCatching { listener() } }
        }
        internal fun jobChanged() = changed()
        /** The decoder owns the store until its data source closes, including after navigation. */
        fun ownedSource(context: Context, open: (ManagedMediaStore) -> android.media.MediaDataSource): android.media.MediaDataSource {
            val store = ManagedMediaStore(context.applicationContext)
            val source = try { open(store) } catch (error: Throwable) { store.close(); throw error }
            return object : android.media.MediaDataSource() {
                private var closed = false
                @Synchronized override fun getSize(): Long { check(!closed); return source.size }
                @Synchronized override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                    check(!closed); return source.readAt(position, buffer, offset, size)
                }
                @Synchronized override fun close() {
                    if (closed) return
                    closed = true
                    try { source.close() } finally { store.close() }
                }
            }
        }
        val MUSIC_CACHE_LIMITS_MB = listOf(0L,10L,25L,50L,100L,250L,500L,1024L,2048L,5120L,10240L)
        private const val CACHE_FREE_RESERVE = 512L*1024*1024
        private val processLock=Any();private var recovered=false; private val cachePins=mutableMapOf<String,Int>()
    }
    // Resolve only Android-provided app directories, never a path supplied by the page.
    private fun externalDirectory(path: String): File {
        val root=context.getExternalFilesDirs(null).filterNotNull().firstOrNull { it.absolutePath==path
            && android.os.Environment.getExternalStorageState(it)==android.os.Environment.MEDIA_MOUNTED }
            ?: throw java.io.IOException("SD card unavailable")
        return File(root,"managed-chunks")
    }
    private fun chunkFile(location: String): File {
        if(!location.startsWith("external:")) {
            require(location.matches(Regex("[a-f0-9-]+\\.ghm")))
            return File(context.filesDir,"managed-chunks/$location")
        }
        val file=File(location.removePrefix("external:"))
        require(file.name.matches(Regex("[a-f0-9-]+\\.ghm")))
        val directory=externalDirectory(file.parentFile!!.parent!!)
        require(file.parentFile==directory)
        return File(directory,file.name)
    }
    /** Copy/verify/switch/delete one bounded chunk at a time. The cleanup journal
     * contains only unreferenced files, including after process death. */
    fun moveDownloads(profileId: String, active: () -> Boolean, route: String? = null, progress: (Int) -> Unit): Int {
        require(route == null || route in setOf("music", "video"))
        val prefs = NativeSecurity.prefs(context)
        val destinations = listOf("music", "video").associateWith { DownloadPreferences.destination(prefs, it) }
        fun checkOwner() {
            check(active()) { "Move cancelled" }
            check(NativeSecurity.localOwner(context)?.optString("profileId") == profileId) { "Profile changed" }
            check(destinations.all { (mode, value) -> DownloadPreferences.destination(prefs, mode) == value }) { "Destination changed" }
        }
        val owners = synchronized(processLock) {
            checkOwner()
            val grant = NativeSecurity.localOwner(context)!!
            listOf("musicOwner" to LegacyMediaKeys.MUSIC_DEVICE_ID, "videoOwner" to LegacyMediaKeys.VIDEOS_DEVICE_ID).mapNotNull { (field, pref) ->
                prefs.getString(pref, null)?.let { device ->
                    val args = JSONObject().put("profileId", grant.getString(field)).put("deviceId", device)
                    Triple(owner(args), if (field == "musicOwner") "music" else "video", device)
                }
            }
        }
        val candidates = synchronized(processLock) { owners.filter { route == null || it.second == route }.flatMap { (owner, mode, _) -> records(owner).filterNot { it.optBoolean("automaticCache") }.map { Triple(owner, it.getString("key"), mode) } } }
        var moved = 0
        for ((owner, key, mode) in candidates) {
            val (tree, external) = destinations.getValue(mode)
            val indices = synchronized(processLock) {
                checkOwner()
                check((cachePins[key] ?: 0) == 0) { "Stop playback before moving downloads" }
                database.rawQuery("SELECT idx FROM chunks WHERE id=?", arrayOf(id(key))).use { c -> buildList { while(c.moveToNext()) add(c.getInt(0)) } }
            }
            for (index in indices) synchronized(processLock) {
                checkOwner()
                check((cachePins[key] ?: 0) == 0) { "Stop playback before moving downloads" }
                val source = database.rawQuery("SELECT location FROM chunks WHERE id=? AND idx=?", arrayOf(id(key), index.toString())).use { c -> if(c.moveToFirst()) c.getString(0) else null } ?: return@synchronized
                val already = if (tree.isNotEmpty()) source.startsWith("content:") && runCatching { DocumentsContract.getTreeDocumentId(Uri.parse(source)) == DocumentsContract.getTreeDocumentId(Uri.parse(tree)) && Uri.parse(source).authority == Uri.parse(tree).authority }.getOrDefault(false)
                    else if (external.isNotEmpty()) source.startsWith("external:${externalDirectory(external).absolutePath}/") else !source.startsWith("content:") && !source.startsWith("external:")
                if (already) return@synchronized
                // Verify the original encoding, plaintext size and digest before copying raw bytes.
                chunkBytes(key, index) ?: error("Download is unavailable")
                val bytes = if(source.startsWith("content:")) context.contentResolver.openInputStream(Uri.parse(source))!!.use { readBounded(it,8388640) }
                    else chunkFile(source).inputStream().use { readBounded(it,8388640) }
                val name = java.util.UUID.randomUUID().toString()+".ghm"
                val destination: String
                if(tree.isNotEmpty()) {
                    val root = Uri.parse(tree)
                    val parent = DocumentsContract.buildDocumentUriUsingTree(root,DocumentsContract.getTreeDocumentId(root))
                    val uri = DocumentsContract.createDocument(context.contentResolver,parent,"application/octet-stream",name) ?: error("Cannot create destination file")
                    destination = uri.toString()
                    database.execSQL("INSERT INTO pending_chunks VALUES(?)",arrayOf(destination))
                    context.contentResolver.openFileDescriptor(uri,"w")!!.use {
                        val space = android.system.Os.fstatvfs(it.fileDescriptor)
                        check(space.f_bavail * space.f_frsize >= bytes.size + CACHE_FREE_RESERVE) { "Not enough destination space; original retained" }
                    }
                    context.contentResolver.openOutputStream(uri,"wt")!!.use { it.write(bytes); it.flush() }
                } else {
                    val directory = (if(external.isEmpty()) File(context.filesDir,"managed-chunks") else externalDirectory(external)).apply { check(isDirectory || mkdirs()) }
                    check(directory.usableSpace >= bytes.size + CACHE_FREE_RESERVE) { "Not enough destination space; existing files retained" }
                    destination = if(external.isEmpty()) name else "external:${File(directory,name).absolutePath}"
                    database.execSQL("INSERT INTO pending_chunks VALUES(?)",arrayOf(destination))
                    java.io.FileOutputStream(File(directory,name)).use { it.write(bytes); it.fd.sync() }
                }
                val copied = if(destination.startsWith("content:")) context.contentResolver.openInputStream(Uri.parse(destination))!!.use { readBounded(it,8388640) }
                    else chunkFile(destination).inputStream().use { readBounded(it,8388640) }
                check(bytes.contentEquals(copied)) { "Destination verification failed; original retained" }
                checkOwner()
                database.beginTransaction()
                try {
                    database.execSQL("UPDATE chunks SET location=? WHERE id=? AND idx=? AND location=?", arrayOf<Any>(destination,id(key),index,source))
                    database.execSQL("DELETE FROM pending_chunks WHERE location=?", arrayOf(destination))
                    database.execSQL("INSERT OR IGNORE INTO pending_chunks VALUES(?)",arrayOf(source))
                    database.setTransactionSuccessful()
                } finally { database.endTransaction() }
                try {
                    if(source.startsWith("content:")) check(DocumentsContract.deleteDocument(context.contentResolver,Uri.parse(source)))
                    else check(chunkFile(source).delete())
                    database.execSQL("DELETE FROM pending_chunks WHERE location=?",arrayOf(source))
                } catch (_: Exception) { /* Retry old-file cleanup at next process start. */ }
            }
            synchronized(processLock) {
                checkOwner()
                load(key)?.let { manifest ->
                    manifest.put("_tree",tree).put("_external",external)
                    commit(key,owner,manifest)
                }
            }
            moved++; progress(moved)
        }
        return moved
    }
    private val staging = mutableMapOf<String,java.io.ByteArrayOutputStream>()
    private fun hash(bytes: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private fun id(key: String) = hash(key.toByteArray())
    private fun owner(args: JSONObject): String {
        val grant = NativeSecurity.localOwner(context) ?: throw SecurityException()
        val profile = args.getString("profileId")
        require(profile == grant.optString("musicOwner") || profile == grant.optString("videoOwner"))
        val device = args.getString("deviceId"); require(device.matches(Regex("[A-Za-z0-9_.:-]{1,128}")))
        return "$profile|$device"
    }
    private fun key(args: JSONObject, owner: String): String {
        val key = args.getString("key"); require(key.startsWith("$owner|") && key.length <= 800 && key.matches(Regex("[A-Za-z0-9_.:|\\-]+")))
        return key
    }
    private fun records(owner: String, table: String = "manifests"): List<JSONObject> {
        // Keep profile/device-scoped lookup keys and authorization unchanged.
        val result = mutableListOf<JSONObject>()
        database.rawQuery("SELECT id,value,encoding FROM $table WHERE owner=? ORDER BY rowid", arrayOf(id(owner))).use { c ->
            while(c.moveToNext()) {
                val bytes = decode(c.getBlob(1),c.getInt(2),"$table:${c.getString(0)}")
                result.add(JSONObject(String(bytes)))
            }
        }
        return result
    }
    private fun decode(bytes: ByteArray, encoding: Int, purpose: String): ByteArray = when(encoding) {
        0 -> bytes
        1 -> NativeSecurity.decrypt(bytes,purpose)
        else -> throw java.io.IOException("Unsupported media encoding")
    }
    private fun load(key: String, table: String = "manifests"): JSONObject? {
        database.rawQuery("SELECT value,encoding FROM $table WHERE id=?",arrayOf(id(key))).use { c -> return if(c.moveToFirst()) JSONObject(String(decode(c.getBlob(0),c.getInt(1),"$table:${id(key)}"))) else null }
    }
    private fun commit(key: String, owner: String, value: JSONObject, table: String = "manifests") {
        val bytes = value.toString().toByteArray()
        if (table == "manifests") {
            database.execSQL("INSERT OR REPLACE INTO manifests (id,owner,value,encoding,audio_lookup) VALUES (?,?,?,0,?)",
                arrayOf(id(key), id(owner), bytes, audioLookup(owner, value)))
        } else {
            database.execSQL("INSERT OR REPLACE INTO $table (id,owner,value,encoding) VALUES (?,?,?,0)",arrayOf(id(key),id(owner),bytes))
        }
        changed()
    }
    private fun chunkBytes(key: String, index: Int): ByteArray? {
        database.rawQuery("SELECT location,digest,size,encoding FROM chunks WHERE id=? AND idx=?",arrayOf(id(key),index.toString())).use { c ->
            if(!c.moveToFirst()) return null
            val location = c.getString(0)
            val stored = if(location.startsWith("content:")) context.contentResolver.openInputStream(Uri.parse(location))?.use { readBounded(it,8388640) } else chunkFile(location).inputStream().use { readBounded(it,8388640) }
            val bytes = decode(stored ?: throw java.io.IOException(),c.getInt(3),"chunk:$key:$index")
            require(bytes.size == c.getInt(2) && hash(bytes) == c.getString(1))
            return bytes
        }
    }
    private fun readBounded(input: java.io.InputStream, limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(); val buffer = ByteArray(32768)
        while(true) { val n=input.read(buffer); if(n<0) break; require(out.size()+n <= limit); out.write(buffer,0,n) }
        return out.toByteArray()
    }
    private fun put(key: String, owner: String, index: Int, bytes: ByteArray): JSONObject {
        val manifest = load(key) ?: throw IllegalStateException()
        require(manifest.getString("state") == "partial" && index in 0 until manifest.getInt("chunkCount"))
        val expected = minOf(manifest.getLong("chunkSize"),manifest.getLong("expectedBytes")-index*manifest.getLong("chunkSize"))
        require(bytes.size.toLong() == expected)
        val digest = hash(bytes); val wanted = manifest.optJSONArray("chunkHashes")?.optString(index) ?: ""
        require(wanted.isEmpty() || wanted == digest)
        val existing = chunkBytes(key,index)
        if(existing != null) { require(hash(existing) == digest); return manifest }
        val name = java.util.UUID.randomUUID().toString()+".ghm"
        val tree = manifest.optString("_tree")
        val location: String
        if(tree.isEmpty()) {
            val external=manifest.optString("_external")
            val directory=(if(external.isEmpty()) File(context.filesDir,"managed-chunks") else externalDirectory(external)).apply { require(isDirectory || mkdirs()) }
            if(manifest.optBoolean("automaticCache")) require(directory.usableSpace >= bytes.size + CACHE_FREE_RESERVE) { "Song cache paused: storage is low" }
            location=if(external.isEmpty()) name else "external:${File(directory,name).absolutePath}"
            database.execSQL("INSERT INTO pending_chunks VALUES(?)",arrayOf(location))
            val temp=File(directory,"$name.partial")
            try { java.io.FileOutputStream(temp).use { it.write(bytes); it.fd.sync() }; require(temp.renameTo(File(directory,name))) } finally { temp.delete() }
        } else {
            val root=Uri.parse(tree)
            val parent=DocumentsContract.buildDocumentUriUsingTree(root,DocumentsContract.getTreeDocumentId(root))
            val uri=DocumentsContract.createDocument(context.contentResolver,parent,"application/octet-stream",name) ?: throw java.io.IOException()
            database.execSQL("INSERT INTO pending_chunks VALUES(?)",arrayOf(uri.toString()))
            try {
                if(manifest.optBoolean("automaticCache")) context.contentResolver.openFileDescriptor(uri,"w")!!.use {
                    val space=android.system.Os.fstatvfs(it.fileDescriptor)
                    require(space.f_bavail*space.f_frsize >= bytes.size + CACHE_FREE_RESERVE) { "Song cache paused: storage is low" }
                }
                context.contentResolver.openOutputStream(uri,"wt")!!.use { it.write(bytes); it.flush() }
            }
            catch(e:Exception) { try { DocumentsContract.deleteDocument(context.contentResolver,uri) } catch(_:Exception){}; throw e }
            location=uri.toString()
        }
        database.beginTransaction()
        try {
            database.execSQL("INSERT INTO chunks (id,idx,location,digest,size,encoding) VALUES (?,?,?,?,?,0)",arrayOf<Any>(id(key),index,location,digest,bytes.size))
            manifest.put("storedBytes",manifest.getLong("storedBytes")+bytes.size).put("updatedAt",System.currentTimeMillis())
            commit(key,owner,manifest); database.execSQL("DELETE FROM pending_chunks WHERE location=?",arrayOf(location)); database.setTransactionSuccessful()
        } finally { database.endTransaction() }
        return manifest
    }
    private fun visible(value: JSONObject?): Any = if(value == null) JSONObject.NULL else JSONObject(value.toString()).apply { remove("_tree"); remove("_external"); remove("artworkData") }
    fun operation(op: String, args: JSONObject): Any = synchronized(processLock) { operationLocked(op,args) }
    private fun operationLocked(op: String, args: JSONObject): Any {
        val owner=owner(args)
        if(op == "list" || op == "listPairs") return JSONArray(records(owner,if(op=="list") "manifests" else "pairs").map { visible(it) })
        if(op == "musicCache") return cacheSettings(args,owner)
        if(op == "quota") {
            val records=records(owner); val by=JSONObject().put("audio",0).put("video",0).put("partial",0).put("complete",0).put("unavailable",0)
            var total=0L
            for(m in records) { val size=m.getLong("storedBytes")+m.optLong("artworkBytes"); total+=size; for(k in listOf(m.getString("kind"),m.getString("state"))) by.put(k,by.optLong(k)+size) }
            val external=NativeSecurity.prefs(context).getString("media-external","") ?: ""
            val free=if(external.isEmpty()) context.filesDir.usableSpace else try { externalDirectory(external).parentFile!!.usableSpace } catch(_:Exception) { 0L }
            return JSONObject().put("localBytes",total).put("byKind",by).put("usage",total).put("quota",free+total).put("persisted",true).put("persistenceSupported",true)
        }
        if(op == "cleanup") { require(args.getString("confirmation")=="REMOVE ALL DEVICE MEDIA"); val values=records(owner); values.forEach { remove(it.getString("key")) }; return values.size }
        if(op == "recover") {
            var complete=0; var partial=0; var unavailable=0
            for(m in records(owner)) { try { if(m.getString("state")=="complete") { verify(m); complete++ } else partial++ } catch(_:Exception) { unavailable++ } }
            // A removed SD card is unavailable, never permanently marked corrupt.
            return JSONObject().put("complete",complete).put("partial",partial).put("corrupt",unavailable).put("paired",records(owner,"pairs").size)
        }
        val key=key(args,owner)
        when(op) {
            "begin" -> {
                val m=args.getJSONObject("manifest"); require(m.toString().length<=65536)
                val bytes=m.getLong("expectedBytes"); val chunk=m.getLong("chunkSize")
                require(bytes in 1..(128L*1024*1024*1024) && chunk in 1..8388608 && (bytes+chunk-1)/chunk<=16384)
                val old=load(key)
                if(old!=null) {
                    if (!m.optBoolean("playlistSync")) { old.remove("playlistSyncOwned"); commit(key,owner,old) }
                    require(old.getLong("expectedBytes")==bytes && old.getString("mimeType")==m.getString("mimeType"))
                    if(old.optBoolean("automaticCache")) { old.remove("automaticCache"); if(m.optBoolean("playlistSync")) old.put("playlistSyncOwned",true); commit(key,owner,old) }
                    else require(old.getLong("chunkSize")==chunk || old.optBoolean("playbackCacheChunks"))
                    return visible(old)
                }
                val value=JSONObject()
                for(field in listOf("mediaId","formatId","revision","kind","mimeType","codecs","initRange","indexRange","dashCapable","metadata","expectedBytes","expectedSha256","chunkHashes","chunkSize")) if(m.has(field)) value.put(field,m.get(field))
                val variant = if (m.optBoolean("audioOnly")) {
                    require(m.optString("destinationRoute") == "video" && m.optString("kind") == "audio" && !m.optBoolean("dashCapable"))
                    value.put("audioOnly", true)
                    "|audio"
                } else ""
                require(key == "$owner|${m.getString("mediaId")}|${m.getString("formatId")}|${m.getString("revision")}$variant")
                if(m.optBoolean("playlistSync")) value.put("playlistSyncOwned",true)
                val time=System.currentTimeMillis()
                val mode = m.optString("destinationRoute").takeIf { it in setOf("music", "video") }
                    ?: DownloadPreferences.route(context, args.getString("profileId"), m.optString("kind"))
                val destination = DownloadPreferences.destination(NativeSecurity.prefs(context), mode)
                value.put("key",key).put("ownerKey",owner).put("profileId",args.getString("profileId")).put("deviceId",args.getString("deviceId"))
                    .put("chunkCount",(bytes+chunk-1)/chunk).put("storedBytes",0).put("state","partial").put("createdAt",time).put("updatedAt",time)
                    .put("_external",destination.external)
                    .put("completedAt",JSONObject.NULL).put("contentIntegrity","").put("_tree",destination.tree)
                commit(key,owner,value); return visible(value)
            }
            "keepCached" -> {
                val m=load(key) ?: throw IllegalStateException()
                require(m.getString("state")=="complete")
                m.remove("automaticCache"); commit(key,owner,m); return visible(m)
            }
            "get" -> return visible(load(key))
            "getPair" -> return visible(load(key,"pairs"))
            "putPart" -> {
                val index=args.getInt("index"); val offset=args.getInt("offset"); val stage="$key|$index"
                val bytes=android.util.Base64.decode(args.getString("data"),android.util.Base64.NO_WRAP); require(bytes.size<=65536)
                val buffer=if(offset==0) java.io.ByteArrayOutputStream().also { require(staging.size<2 || staging.containsKey(stage)); staging[stage]=it } else staging[stage] ?: throw IllegalStateException()
                require(offset==buffer.size() && buffer.size()+bytes.size<=8388608)
                buffer.write(bytes)
                if(args.optBoolean("last")) { staging.remove(stage); return visible(put(key,owner,index,buffer.toByteArray())) }
                return JSONObject()
            }
            "readPart" -> {
                val m=load(key) ?: throw IllegalStateException(); require(m.getString("state")=="complete")
                val bytes=chunkBytes(key,args.getInt("index")) ?: throw java.io.IOException()
                val offset=args.getInt("offset"); require(offset in 0 until bytes.size)
                return android.util.Base64.encodeToString(bytes.copyOfRange(offset,minOf(offset+65536,bytes.size)),android.util.Base64.NO_WRAP)
            }
            "missingChunks" -> { val m=load(key) ?: throw IllegalStateException(); val missing=JSONArray(); for(i in 0 until m.getInt("chunkCount")) if(chunkBytes(key,i)==null) missing.put(i); return missing }
            "complete" -> {
                val m=load(key) ?: throw IllegalStateException(); val integrity=verify(m)
                m.put("state","complete").put("contentIntegrity",integrity).put("completedAt",System.currentTimeMillis()).put("updatedAt",System.currentTimeMillis())
                commit(key,owner,m); return visible(m)
            }
            "verify" -> { val m=load(key) ?: throw IllegalStateException(); require(m.getString("state")=="complete"); require(verify(m)==m.getString("contentIntegrity")); return true }
            "completePair" -> {
                val pair=args.getJSONObject("pair"); val video=load(key(JSONObject().put("key",pair.getString("videoKey")),owner)) ?: throw IllegalStateException()
                val audio=load(key(JSONObject().put("key",pair.getString("audioKey")),owner)) ?: throw IllegalStateException()
                require(video.getString("state")=="complete" && audio.getString("state")=="complete" && video.getString("mediaId")==pair.getString("mediaId") && audio.getString("mediaId")==pair.getString("mediaId") && video.getString("kind")=="video" && audio.getString("kind")=="audio" && video.getString("formatId")==pair.getString("videoFormatId") && audio.getString("formatId")==pair.getString("audioFormatId"))
                val value=JSONObject(); for(field in listOf("mediaId","revision","videoKey","audioKey","videoFormatId","audioFormatId","metadata")) value.put(field,pair.get(field))
                value.put("key",key).put("ownerKey",owner).put("profileId",args.getString("profileId")).put("deviceId",args.getString("deviceId")).put("state","complete")
                    .put("video",visible(video)).put("audio",visible(audio)).put("expectedBytes",video.getLong("expectedBytes")+audio.getLong("expectedBytes")).put("updatedAt",System.currentTimeMillis()).put("completedAt",System.currentTimeMillis())
                commit(key,owner,value,"pairs"); return value
            }
            "remove", "removePair" -> {
                require(args.getString("confirmation")=="REMOVE DOWNLOAD")
                if (args.optBoolean("playlistSyncOnly")) {
                    require(op == "remove")
                    val record = load(key) ?: return true
                    if (!record.optBoolean("playlistSyncOwned")) return true
                    if ((cachePins[key] ?: 0) > 0) return false
                }
                if(op=="removePair") { val pair=load(key,"pairs") ?: return false; remove(pair.getString("videoKey")); remove(pair.getString("audioKey")); database.execSQL("DELETE FROM pairs WHERE id=?",arrayOf(id(key))) }
                else remove(key)
                return true
            }
            else -> throw IllegalArgumentException()
        }
    }
    private fun verify(m:JSONObject): String {
        val key=m.getString("key"); val whole=java.security.MessageDigest.getInstance("SHA-256"); val chunks=mutableListOf<String>(); var total=0L
        for(i in 0 until m.getInt("chunkCount")) {
            val bytes=chunkBytes(key,i) ?: throw java.io.IOException()
            require(bytes.size.toLong()==minOf(m.getLong("chunkSize"),m.getLong("expectedBytes")-total))
            val digest=hash(bytes); val expected=m.optJSONArray("chunkHashes")?.optString(i) ?: ""; require(expected.isEmpty() || expected==digest)
            chunks.add("$i:${bytes.size}:$digest"); whole.update(bytes); total+=bytes.size
        }
        require(total==m.getLong("expectedBytes") && total==m.getLong("storedBytes"))
        val expected=m.optString("expectedSha256"); require(expected.isEmpty() || whole.digest().joinToString("") { "%02x".format(it) }==expected)
        return hash("$total:${chunks.joinToString("|")}".toByteArray())
    }
    fun putJobChunk(args:JSONObject,index:Int,bytes:ByteArray): Any = synchronized(processLock) {
        val owner=owner(args); return visible(put(key(args,owner),owner,index,bytes))
    }
    /** Replacement cleanup treats a video's representations together. Playback
     * pins are checked before deleting any stream; independent files survive. */
    fun releasePlaylistFiles(args: JSONObject, media: String, keys: Set<String>): Boolean = synchronized(processLock) {
        val owner=owner(args)
        require(media.matches(Regex("[A-Za-z0-9_-]{11}")) && keys.size<=10000)
        val records=keys.associateWith { mediaKey ->
            key(JSONObject().put("key",mediaKey),owner)
            load(mediaKey)?.also { require(it.getString("mediaId")==media) }
        }
        if(records.keys.any { (cachePins[it] ?: 0)>0 }) return@synchronized false
        for((mediaKey,record) in records) if(record?.optBoolean("playlistSyncOwned")==true) remove(mediaKey)
        true
    }
    fun offline(args:JSONObject): Pair<JSONObject,android.media.MediaDataSource> = synchronized(processLock) {
        val owner=owner(args); val key=key(args,owner); val manifest=load(key) ?: throw java.io.IOException()
        require(manifest.getString("state")=="complete" && verify(manifest)==manifest.getString("contentIntegrity"))
        cachePins[key]=(cachePins[key] ?: 0)+1
        val source=object:android.media.MediaDataSource(){
            var closed=false; var cachedIndex=-1; var cached=ByteArray(0)
            override fun getSize()=manifest.getLong("expectedBytes")
            @Synchronized override fun readAt(position:Long,buffer:ByteArray,offset:Int,size:Int):Int {
                if(closed || position>=getSize()) return -1
                require(owner(args) == owner)
                val index=(position/manifest.getLong("chunkSize")).toInt()
                if(index!=cachedIndex){ cached=synchronized(processLock) { chunkBytes(key,index) } ?: throw java.io.IOException(); cachedIndex=index }
                val start=(position%manifest.getLong("chunkSize")).toInt(); val count=minOf(size,cached.size-start)
                System.arraycopy(cached,start,buffer,offset,count); return count
            }
            override fun close(){ synchronized(processLock) { if(!closed) { closed=true; cached=ByteArray(0); unpinCache(key,owner) } } }
        }
        return Pair(manifest,source)
    }
    /** Explicit playback from Offline must keep the selected copy. */
    fun selectedMusic(profileId: String, deviceId: String, mediaId: String, key: String):
        Pair<JSONObject, android.media.MediaDataSource> = synchronized(processLock) {
        require(profileId == NativeSecurity.localOwner(context)?.optString("musicOwner"))
        val args = JSONObject().put("profileId", profileId).put("deviceId", deviceId).put("key", key)
        val manifest = load(key(args, owner(args))) ?: throw java.io.IOException("Download is missing")
        require(manifest.optString("mediaId") == mediaId && manifest.optString("kind") == "audio")
        offline(args)
    }

    /** Exact media identity only; completed downloads and caches precede extraction. */
    fun completedMusic(profileId:String,deviceId:String,mediaId:String,excluded:Set<String> = emptySet(),invalid:(String)->Unit = {}): Pair<JSONObject,android.media.MediaDataSource>? = synchronized(processLock) {
        val args=JSONObject().put("profileId",profileId).put("deviceId",deviceId)
        val owner=owner(args)
        require(profileId==NativeSecurity.localOwner(context)?.optString("musicOwner"))
        require(mediaId.matches(Regex("[A-Za-z0-9_-]{11}")))
        val candidates=records(owner).filter { it.optString("mediaId")==mediaId && it.optString("kind")=="audio" && it.optString("state")=="complete" && it.optString("key") !in excluded }
            .sortedWith(compareBy<JSONObject> { it.optBoolean("automaticCache") }.thenByDescending { it.optLong("completedAt") })
        for(candidate in candidates) {
            try { return@synchronized offline(JSONObject(args.toString()).put("key",candidate.getString("key"))) }
            catch(error:SecurityException) {
                if(profileId!=NativeSecurity.localOwner(context)?.optString("musicOwner")) throw error
                invalid(candidate.getString("key")) // A removed document-folder permission is an unavailable copy.
            }
            catch(_:Exception) { invalid(candidate.getString("key")) /* Try another local copy, then streaming without this representation cache. */ }
        }
        null
    }
    /** Native-only artwork access; relay handles are never persisted. */
    private fun artworkOwner(profile:String,device:String,surface:String="music"):String {
        val grant=NativeSecurity.localOwner(context) ?: throw SecurityException()
        check(grant.optString("profileId")==profile) { "Profile changed" }
        return owner(JSONObject().put("profileId",grant.getString(if(surface=="video") "videoOwner" else "musicOwner")).put("deviceId",device))
    }
    private fun artworkBytes(record: JSONObject): ByteArray? = runCatching {
        android.util.Base64.decode(record.getString("artworkData"), android.util.Base64.NO_WRAP)
            .takeIf { it.size in 1..65536 }
    }.getOrNull()

    private fun videoArtworkManifest(owner: String, manifestKey: String, media: String): Pair<String, JSONObject>? {
        fun owned(candidate: String) = key(JSONObject().put("key", candidate), owner)
        val exact = owned(manifestKey)
        val pair = load(exact, "pairs")
        if (pair != null && (pair.optString("state") != "complete" || pair.optString("mediaId") != media)) return null
        val physical = pair?.getString("videoKey")?.let(::owned) ?: exact
        val manifest = load(physical) ?: return null
        if (manifest.optString("state") != "complete" || manifest.optString("mediaId") != media) return null
        return physical to manifest
    }

    fun videoArtwork(profile: String, device: String, manifestKey: String, media: String): ByteArray? =
        synchronized(processLock) {
            videoArtworkManifest(artworkOwner(profile, device, "video"), manifestKey, media)?.second?.let(::artworkBytes)
        }

    fun videoArtworkTarget(profile: String, device: String, manifestKey: String, media: String): Long? =
        synchronized(processLock) {
            videoArtworkManifest(artworkOwner(profile, device, "video"), manifestKey, media)
                ?.second?.takeUnless { it.has("artworkData") }?.getLong("createdAt")
        }

    fun saveVideoArtwork(profile: String, device: String, manifestKey: String, media: String, created: Long,
        bitmap: android.graphics.Bitmap, active: () -> Boolean): Boolean {
        val encoded = android.util.Base64.encodeToString(MusicArtwork.encode(bitmap), android.util.Base64.NO_WRAP)
        return synchronized(processLock) {
            if (!active()) return@synchronized false
            val owner = artworkOwner(profile, device, "video")
            val (key, record) = videoArtworkManifest(owner, manifestKey, media) ?: return@synchronized false
            if (record.getLong("createdAt") != created || record.has("artworkData")) return@synchronized false
            record.put("artworkData", encoded).put("artworkBytes", encoded.length)
            commit(key, owner, record)
            true
        }
    }

    private fun audioLookup(owner: String, record: JSONObject): String =
        if (record.optString("kind") == "audio") id("$owner|${record.optString("mediaId")}") else ""

    private fun audioRecords(owner: String, media: String): List<JSONObject> {
        val ownerId = id(owner)
        // Backfill existing manifests on their first authorized lookup, including legacy GCM rows.
        val legacy = database.rawQuery(
            "SELECT id,value,encoding FROM manifests WHERE owner=? AND audio_lookup IS NULL", arrayOf(ownerId),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val key = cursor.getString(0)
                    val record = JSONObject(String(decode(cursor.getBlob(1), cursor.getInt(2), "manifests:$key")))
                    add(key to audioLookup(owner, record))
                }
            }
        }
        if (legacy.isNotEmpty()) {
            database.beginTransaction()
            try {
                for ((key, lookup) in legacy) {
                    database.execSQL("UPDATE manifests SET audio_lookup=? WHERE id=? AND audio_lookup IS NULL", arrayOf(lookup, key))
                }
                database.setTransactionSuccessful()
            } finally {
                database.endTransaction()
            }
        }
        return database.rawQuery(
            "SELECT id,value,encoding FROM manifests WHERE owner=? AND audio_lookup=? ORDER BY rowid",
            arrayOf(ownerId, id("$owner|$media")),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val key = cursor.getString(0)
                    add(JSONObject(String(decode(cursor.getBlob(1), cursor.getInt(2), "manifests:$key"))))
                }
            }
        }
    }

    internal fun completeMusic(profile: String, device: String, media: String): JSONObject? = synchronized(processLock) {
        audioRecords(artworkOwner(profile, device), media).lastOrNull {
            it.optString("state") == "complete" && !it.optBoolean("audioOnly")
        }?.let { visible(it) as JSONObject }
    }

    fun musicArtworkTargets(profile: String, device: String, media: String): Map<String, Long> = synchronized(processLock) {
        audioRecords(artworkOwner(profile, device), media).associate { it.getString("key") to it.getLong("createdAt") }
    }

    fun musicArtwork(profile: String, device: String, media: String): ByteArray? = synchronized(processLock) {
        audioRecords(artworkOwner(profile, device), media).firstNotNullOfOrNull(::artworkBytes)
    }
    fun saveMusicArtwork(profile:String,device:String,targets:Map<String,Long>,bitmap:android.graphics.Bitmap,active:()->Boolean = { true }):Boolean {
        val bytes=MusicArtwork.encode(bitmap)
        return synchronized(processLock) {
            if(!active()) return@synchronized false
            val owner=artworkOwner(profile,device)
            var saved=false
            for((key,created) in targets) {
                if(!key.startsWith("$owner|")) continue
                val record=load(key) ?: continue
                if(record.optLong("createdAt")!=created || record.optString("kind")!="audio") continue
                val encoded=android.util.Base64.encodeToString(bytes,android.util.Base64.NO_WRAP)
                val added=encoded.length-record.optLong("artworkBytes")
                if(record.optBoolean("automaticCache") && cacheRecords(owner).sumOf { it.getLong("expectedBytes")+it.optLong("artworkBytes") }+added>cacheLimit(owner)) continue
                if(!active()) return@synchronized saved
                record.put("artworkData",encoded).put("artworkBytes",encoded.length)
                commit(key,owner,record); saved=true
            }
            saved
        }
    }
    private fun cacheLimit(owner:String)=NativeSecurity.prefs(context).getLong("music-cache-${id(owner)}",0)
    private fun cacheRecords(owner:String)=records(owner).filter { it.optBoolean("automaticCache") }
    private fun pruneCache(owner:String,limit:Long,reserve:Long=0):Boolean {
        val entries=cacheRecords(owner).sortedBy { it.optLong("lastUsedAt",it.optLong("updatedAt")) }
        var used=entries.sumOf { it.getLong("expectedBytes")+it.optLong("artworkBytes") }
        for(m in entries) {
            if(used+reserve<=limit) break
            if((cachePins[m.getString("key")] ?: 0)>0) continue
            remove(m.getString("key")); used-=m.getLong("expectedBytes")+m.optLong("artworkBytes")
        }
        return used+reserve<=limit
    }
    private fun cacheSettings(args:JSONObject,owner:String):JSONObject {
        require(args.getString("profileId")==NativeSecurity.localOwner(context)?.optString("musicOwner"))
        if(args.has("limitMB")) {
            val mb=args.getLong("limitMB"); require(mb in MUSIC_CACHE_LIMITS_MB)
            NativeSecurity.prefs(context).edit().putLong("music-cache-${id(owner)}",mb*1024*1024).apply()
            pruneCache(owner,mb*1024*1024)
        }
        if(args.optBoolean("clear")) {
            require(args.getString("confirmation")=="CLEAR SONG CACHE")
            // Retain active playback/range writers and every deliberate download.
            cacheRecords(owner).filter { (cachePins[it.getString("key")] ?: 0)==0 }
                .forEach { remove(it.getString("key")) }
        }
        val entries=cacheRecords(owner)
        return JSONObject().put("limitMB",cacheLimit(owner)/(1024*1024)).put("storedBytes",entries.sumOf { it.getLong("storedBytes")+it.optLong("artworkBytes") })
            .put("complete",entries.count { it.getString("state")=="complete" })
            .put("clearableBytes",entries.filter { (cachePins[it.getString("key")] ?: 0)==0 }.sumOf { it.getLong("storedBytes")+it.optLong("artworkBytes") })
    }
    private fun unpinCache(key:String,owner:String) {
        val count=(cachePins[key] ?: 1)-1
        if(count<=0) cachePins.remove(key) else cachePins[key]=count
        try { pruneCache(owner,cacheLimit(owner)) } catch(_:Exception) { /* Retry when storage is available. */ }
    }
    /** The only writer is the verified native playback range source. No second download. */
    fun musicCache(profileId:String,deviceId:String,media:String,selected:JSONObject,item:JSONObject,excluded:Set<String> = emptySet()):MusicRangeCache? = synchronized(processLock) {
        val args=JSONObject().put("profileId",profileId).put("deviceId",deviceId)
        val owner=owner(args)
        require(profileId==NativeSecurity.localOwner(context)?.optString("musicOwner"))
        val limit=cacheLimit(owner); val bytes=selected.getLong("contentLength")
        if(limit==0L || bytes>limit) return@synchronized null
        val key="$owner|$media|${selected.getInt("itag")}|${selected.getString("contentRevision")}"
        args.put("key",key); key(args,owner)
        if(key in excluded) return@synchronized null
        var manifest=load(key)
        if(manifest!=null && (!manifest.optBoolean("automaticCache") || manifest.getLong("chunkSize")!=262144L)) return@synchronized null
        if(manifest==null) {
            if(!pruneCache(owner,limit,bytes)) return@synchronized null
            val m=JSONObject().put("mediaId",media).put("formatId",selected.getInt("itag").toString()).put("revision",selected.getString("contentRevision"))
                .put("kind","audio").put("mimeType",selected.getString("mimeType")).put("codecs",selected.optString("codecs"))
                .put("expectedBytes",bytes).put("chunkSize",262144).put("metadata",JSONObject().put("title",item.optString("title"))
                    .put("channel",item.optString("artist",item.optString("channel"))).put("durationSeconds",item.optDouble("durationSeconds",0.0)).put("listeningEligible",item.opt("listeningEligible")==true))
            operationLocked("begin",JSONObject(args.toString()).put("manifest",m))
            manifest=load(key)!!; manifest.put("automaticCache",true).put("playbackCacheChunks",true)
        }
        manifest.getJSONObject("metadata").put("listeningEligible",item.opt("listeningEligible")==true)
        manifest.put("lastUsedAt",System.currentTimeMillis()); commit(key,owner,manifest)
        cachePins[key]=(cachePins[key] ?: 0)+1
        object:MusicRangeCache {
            private var closed=false
            override fun read(position:Long):ByteArray? = synchronized(processLock) {
                owner(args)
                if(closed || cacheLimit(owner)==0L) null else chunkBytes(key,(position/262144).toInt())
            }
            override fun write(position:Long,bytes:ByteArray) { synchronized(processLock) {
                owner(args)
                val m=load(key) ?: return
                if(closed || cacheLimit(owner)==0L || !m.optBoolean("automaticCache") || m.getString("state")!="partial") return
                val updated=put(key,owner,(position/262144).toInt(),bytes)
                if(updated.getLong("storedBytes")==updated.getLong("expectedBytes")) {
                    // put() has already hashed and atomically published
                    // every chunk. Avoid reading the entire song again while the
                    // decoder is playing; offline() verifies its bytes before use.
                    val chunks=mutableListOf<String>(); var total=0L
                    database.rawQuery("SELECT idx,digest,size FROM chunks WHERE id=? ORDER BY idx",arrayOf(id(key))).use { c -> while(c.moveToNext()) {
                        val index=c.getInt(0); val size=c.getLong(2)
                        require(index==chunks.size && size==minOf(262144L,updated.getLong("expectedBytes")-total))
                        chunks.add("$index:$size:${c.getString(1)}"); total+=size
                    } }
                    require(chunks.size==updated.getInt("chunkCount") && total==updated.getLong("expectedBytes"))
                    updated.put("state","complete").put("contentIntegrity",hash("$total:${chunks.joinToString("|")}".toByteArray()))
                        .put("completedAt",System.currentTimeMillis()).put("updatedAt",System.currentTimeMillis())
                    commit(key,owner,updated)
                }
            } }
            override fun close() { synchronized(processLock) { if(!closed) { closed=true; unpinCache(key,owner) } } }
        }
    }
    private fun remove(key:String) {
        val manifest=load(key)
        if(manifest!=null) for(pair in records(manifest.getString("ownerKey"),"pairs")) {
            if(pair.getString("videoKey")==key || pair.getString("audioKey")==key) database.execSQL("DELETE FROM pairs WHERE id=?",arrayOf(id(pair.getString("key"))))
        }
        database.rawQuery("SELECT location FROM chunks WHERE id=?",arrayOf(id(key))).use { c -> while(c.moveToNext()) {
            val location=c.getString(0)
            if(location.startsWith("content:")) require(DocumentsContract.deleteDocument(context.contentResolver,Uri.parse(location))) else { val f=chunkFile(location); require(!f.exists() || f.delete()) }
        } }
        database.execSQL("DELETE FROM chunks WHERE id=?",arrayOf(id(key))); database.execSQL("DELETE FROM manifests WHERE id=?",arrayOf(id(key)))
        changed()
    }
}
