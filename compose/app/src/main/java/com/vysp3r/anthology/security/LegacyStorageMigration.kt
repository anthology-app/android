package com.vysp3r.anthology.security

import com.vysp3r.anthology.LegacyMediaKeys

import android.annotation.SuppressLint
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import com.vysp3r.anthology.NativeSecurity
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.security.MessageDigest
import kotlin.coroutines.resume

/**
 * Reads existing origin storage through a bundled, network-disabled migration document.
 * This is not dashboard content: no fetch, authentication, native JS interface or page UI.
 * Originals are retained. A verified encrypted journal makes interruption repeatable.
 */
class LegacyStorageMigration(private val context: Context, private val migrationView: () -> WebView = { WebView(context) }) : java.io.Closeable {
    private val databaseHolder = lazy {
        SQLiteDatabase.openOrCreateDatabase(File(context.filesDir, "compose-legacy-storage.sqlite"), null).apply {
            execSQL("CREATE TABLE IF NOT EXISTS records (kind TEXT NOT NULL, id TEXT NOT NULL, value BLOB NOT NULL, digest TEXT NOT NULL, PRIMARY KEY(kind,id))")
            execSQL("CREATE TABLE IF NOT EXISTS checkpoints (kind TEXT PRIMARY KEY, last_id TEXT, complete INTEGER NOT NULL DEFAULT 0)")
            execSQL("CREATE TABLE IF NOT EXISTS cache_usage (id TEXT PRIMARY KEY, profile TEXT NOT NULL, app TEXT NOT NULL, size INTEGER NOT NULL, accessed INTEGER NOT NULL)")
        }
    }
    private val database get() = databaseHolder.value
    override fun close() { if (databaseHolder.isInitialized()) database.close() }
    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    fun recentCacheKeys(profileId: String, app: String): List<String> {
        require(app in setOf("rss", "contacts", "calendar"))
        check(NativeSecurity.localOwner(context)?.optString("profileId") == profileId)
        return database.rawQuery("SELECT id FROM cache_usage WHERE profile=? AND app=? ORDER BY accessed DESC LIMIT 20", arrayOf(profileId, app)).use { cursor ->
            buildList { while (cursor.moveToNext()) {
                val id = cursor.getString(0)
                if (id.startsWith("$profileId\u0000")) add(id.substringAfter('\u0000'))
            } }
        }
    }
    fun read(kind: String, id: String): JSONObject? {
        require(kind in setOf("preferences", "profiles", "entries"))
        return database.rawQuery("SELECT value,digest FROM records WHERE kind=? AND id=?", arrayOf(kind, id)).use { c ->
            if (!c.moveToFirst()) null else {
                val bytes = NativeSecurity.decrypt(c.getBlob(0), "compose-legacy:$kind:$id")
                try {
                    check(digest(bytes) == c.getString(1))
                    JSONObject(String(bytes, Charsets.UTF_8))
                } finally { bytes.fill(0) }
            }
        }
    }
    private fun save(kind: String, id: String, raw: String, checkpoint: Boolean = true) {
        require(id.length in 1..8192 && raw.length <= MAX_RECORD)
        val parsed = JSONObject(raw)
        if (kind == "entries") {
            require(parsed.getString("id") == id)
            require(parsed.getString("profileId").length in 1..128)
            val envelope = parsed.getJSONObject("envelope")
            require(envelope.getInt("version") == 1 && envelope.getString("iv").length == 16)
            require(envelope.getString("ciphertext").length <= MAX_RECORD)
        }
        val bytes = raw.toByteArray(Charsets.UTF_8)
        try {
            require(context.filesDir.usableSpace >= bytes.size * 3L + 64L * 1024 * 1024) { "Insufficient migration space; originals retained" }
            val hash = digest(bytes)
            val encrypted = NativeSecurity.encrypt(bytes, "compose-legacy:$kind:$id")
            val verified = NativeSecurity.decrypt(encrypted, "compose-legacy:$kind:$id")
            try { check(digest(verified) == hash) } finally { verified.fill(0) }
            database.beginTransaction()
            try {
                database.execSQL("INSERT OR REPLACE INTO records(kind,id,value,digest) VALUES(?,?,?,?)", arrayOf(kind,id,encrypted,hash))
                if (checkpoint) database.execSQL("INSERT OR REPLACE INTO checkpoints(kind,last_id,complete) VALUES(?,?,0)", arrayOf(kind,id))
                if (kind == "entries") database.execSQL("INSERT OR REPLACE INTO cache_usage(id,profile,app,size,accessed) VALUES(?,?,?,?,?)",
                    arrayOf<Any>(id,parsed.getString("profileId"), cacheApp(parsed.getString("key")),bytes.size,parsed.optLong("lastAccessed")))
                database.setTransactionSuccessful()
            } finally { database.endTransaction() }
        } finally { bytes.fill(0) }
    }

    /** Promote only stable media identifiers. Stored display data never grants authorization. */
    fun restoreMediaIdentifiers() {
        val preferences = NativeSecurity.prefs(context)
        for ((source, target) in listOf(LegacyMediaKeys.MUSIC_DEVICE_ID to LegacyMediaKeys.MUSIC_DEVICE_ID, "youtube-phase4-device-id" to LegacyMediaKeys.VIDEOS_DEVICE_ID)) {
            val legacy = read("preferences", source)?.optString("value")?.takeIf { it.matches(Regex("[A-Za-z0-9_.:-]{1,128}")) }
            val current = preferences.getString(target, null)
            if (legacy != null) {
                require(current == null || current == legacy) { "Media identity conflicts; originals retained" }
                check(preferences.edit().putString(target, legacy).commit())
            } else if (current == null) {
                // Absence was established by the completed origin scan, not guessed on a failed import.
                check(preferences.edit().putString(target, java.util.UUID.randomUUID().toString()).commit())
            }
        }
    }

    fun writeCacheRecord(record: JSONObject, fillOnly: Boolean = false) {
        val profile = record.getString("profileId")
        val app = cacheApp(record.getString("key"))
        val meta = read("profiles", profile)
        val perApp = when (app) {
            "rss", "mail" -> meta?.optJSONObject("appLimits")?.optLong(app,10*1024*1024L) ?: 10*1024*1024L
            "music-artwork" -> 8*1024*1024L
            else -> 1024*1024*1024L
        }
        if (perApp <= 0 || record.toString().toByteArray().size > perApp) {
            if (fillOnly) throw CacheCapacityException()
            return
        }
        val essentialIds = arrayOf("$profile\u0000${OfflineSnapshots.cacheKey("contacts")}",
            "$profile\u0000${OfflineSnapshots.cacheKey("calendar")}")
        // Keep the canonical Contacts/Calendar snapshots. Their refresh may reclaim
        // ordinary cache space; speculative Mail/RSS reads only use spare capacity.
        if (fillOnly && record.getString("id") !in essentialIds) {
            val id = record.getString("id")
            val size = record.toString().toByteArray().size.toLong()
            for ((where, args, limit) in listOf(
                Triple("profile=? AND app=? AND id!=?", arrayOf(profile, app, id), perApp),
                Triple("profile=? AND id!=?", arrayOf(profile, id), 1024*1024*1024L)
            )) {
                val used = database.rawQuery("SELECT COALESCE(SUM(size),0) FROM cache_usage WHERE $where", args)
                    .use { it.moveToFirst(); it.getLong(0) }
                if (used + size > limit) throw CacheCapacityException()
            }
        }
        save("entries", record.getString("id"), record.toString(), checkpoint = false)
        for ((onlyApp, limit) in listOf(true to perApp, false to 1024*1024*1024L)) {
            val where = if (onlyApp) "profile=? AND app=?" else "profile=?"
            val args = if (onlyApp) arrayOf(profile,app) else arrayOf(profile)
            var total = database.rawQuery("SELECT COALESCE(SUM(size),0) FROM cache_usage WHERE $where", args).use { it.moveToFirst(); it.getLong(0) }
            if (total <= limit) continue
            database.beginTransaction()
            try {
                database.rawQuery("SELECT id,size FROM cache_usage WHERE $where AND app!='profile' AND id NOT IN (?,?) ORDER BY accessed ASC", args + essentialIds).use { c ->
                    while (total > limit && c.moveToNext()) {
                        val id = c.getString(0)
                        database.execSQL("DELETE FROM records WHERE kind='entries' AND id=?", arrayOf(id))
                        database.execSQL("DELETE FROM cache_usage WHERE id=?", arrayOf(id))
                        total -= c.getLong(1)
                    }
                }
                database.setTransactionSuccessful()
            } finally { database.endTransaction() }
        }
        if (app == "music-artwork") {
            database.beginTransaction()
            try {
                val evicted = database.rawQuery("SELECT id FROM cache_usage WHERE profile=? AND app='music-artwork' ORDER BY accessed DESC LIMIT -1 OFFSET 128", arrayOf(profile)).use { rows ->
                    buildList { while (rows.moveToNext()) add(rows.getString(0)) }
                }
                for (id in evicted) {
                    database.execSQL("DELETE FROM records WHERE kind='entries' AND id=?", arrayOf(id))
                    database.execSQL("DELETE FROM cache_usage WHERE id=?", arrayOf(id))
                }
                database.setTransactionSuccessful()
            } finally { database.endTransaction() }
        }
    }
    private fun requireOwner(profileId: String) {
        require(NativeSecurity.localOwner(context)?.optString("profileId") == profileId) { "Local owner changed" }
    }
    fun touchCache(profileId: String, id: String) = synchronized(NativeSecurity) {
        requireOwner(profileId)
        require(id.startsWith("$profileId\u0000"))
        database.execSQL("UPDATE cache_usage SET accessed=? WHERE id=? AND profile=?",arrayOf<Any>(System.currentTimeMillis(),id,profileId))
    }
    fun cacheStatus(profileId: String): JSONObject = synchronized(NativeSecurity) {
        requireOwner(profileId)
        val usage = JSONObject()
        database.rawQuery("SELECT app,SUM(size),COUNT(*) FROM cache_usage WHERE profile=? GROUP BY app", arrayOf(profileId)).use { rows ->
            while (rows.moveToNext()) usage.put(rows.getString(0), JSONObject().put("bytes",rows.getLong(1)).put("count",rows.getInt(2)))
        }
        val meta = read("profiles",profileId)
        val limits = JSONObject()
        for (app in listOf("rss","mail")) limits.put(app,meta?.optJSONObject("appLimits")?.optLong(app,10*1024*1024L) ?: 10*1024*1024L)
        JSONObject().put("profileId",profileId).put("limitBytes",1024*1024*1024L).put("appLimits",limits).put("usage",usage)
    }
    fun setCacheLimits(profileId: String, rssBytes: Long, mailBytes: Long) = synchronized(NativeSecurity) {
        requireOwner(profileId)
        val allowed = listOf(0,10,25,50,100,250,500,1024).map { it*1024*1024L }
        require(rssBytes in allowed && mailBytes in allowed)
        val meta = read("profiles",profileId) ?: JSONObject().put("profileId",profileId)
        meta.put("appLimits",JSONObject().put("rss",rssBytes).put("mail",mailBytes)).put("limitBytes",1024*1024*1024L)
        save("profiles",profileId,meta.toString(),checkpoint=false)
        for ((app,limit) in listOf("rss" to rssBytes,"mail" to mailBytes)) {
            var total = database.rawQuery("SELECT COALESCE(SUM(size),0) FROM cache_usage WHERE profile=? AND app=?",arrayOf(profileId,app)).use {it.moveToFirst();it.getLong(0)}
            database.beginTransaction()
            try {
                database.rawQuery("SELECT id,size FROM cache_usage WHERE profile=? AND app=? ORDER BY accessed ASC",arrayOf(profileId,app)).use { rows ->
                    while(total > limit && rows.moveToNext()) {
                        val id=rows.getString(0)
                        database.execSQL("DELETE FROM records WHERE kind='entries' AND id=?",arrayOf(id))
                        database.execSQL("DELETE FROM cache_usage WHERE id=?",arrayOf(id));total-=rows.getLong(1)
                    }
                }
                database.setTransactionSuccessful()
            } finally {database.endTransaction()}
        }
    }
    /** User-requested native cache clear. Original legacy storage remains untouched. */
    fun clearCache(profileId: String, app: String? = null) = synchronized(NativeSecurity) {
        requireOwner(profileId)
        require(app == null || app in setOf("rss","mail","contacts","calendar","home","music-artwork"))
        if (app == null || app == "music-artwork") artworkCacheEpoch++
        val where = if(app==null) "profile=? AND app!='profile'" else "profile=? AND app=?"
        val args=if(app==null) arrayOf(profileId) else arrayOf(profileId,app)
        database.beginTransaction()
        try {
            database.execSQL("DELETE FROM records WHERE kind='entries' AND id IN (SELECT id FROM cache_usage WHERE $where)",args)
            database.execSQL("DELETE FROM cache_usage WHERE $where",args)
            database.setTransactionSuccessful()
        } finally {database.endTransaction()}
    }

    /** Atomically replace each verified native envelope; interrupted passes retain old sealed keys. */
    fun rekeyProfile(profileId: String, currentKey: ByteArray, previousKeys: List<ByteArray>, authorized: () -> Boolean) {
        require(currentKey.size == 32 && previousKeys.size <= 32 && previousKeys.all { it.size == 32 })
        val imported = database.rawQuery("SELECT complete FROM checkpoints WHERE kind='entries'", emptyArray()).use {
            it.moveToFirst() && it.getInt(0) == 1
        }
        check(imported) { "Complete the original cache import before retiring previous keys" }
        val ids = database.rawQuery("SELECT id FROM records WHERE kind='entries' ORDER BY id", emptyArray()).use { cursor ->
            buildList { while (cursor.moveToNext()) { check(size < 100_000); add(cursor.getString(0)) } }
        }
        for (id in ids) synchronized(NativeSecurity) {
            check(authorized()) { "Profile changed during cache migration" }
            val record = read("entries", id) ?: error("Missing cache migration record")
            if (record.getString("profileId") != profileId) return@synchronized
            require(record.getString("profileId") == profileId && record.getString("id") == id && id == "$profileId\u0000${record.getString("key")}")
            val encoded = record.getJSONObject("envelope")
            val envelope = PrivateEnvelope.Sealed(encoded.getInt("version"), android.util.Base64.decode(encoded.getString("iv"), android.util.Base64.DEFAULT),
                android.util.Base64.decode(encoded.getString("ciphertext"), android.util.Base64.DEFAULT))
            var plaintext: ByteArray? = null
            var current = false
            try {
                for ((index, key) in (listOf(currentKey) + previousKeys).withIndex()) {
                    try { plaintext = PrivateEnvelope.open(envelope, key); current = index == 0; break }
                    catch (_: javax.crypto.AEADBadTagException) { /* Try only this owner's sealed historical keys. */ }
                }
                val value = plaintext ?: error("A saved cache key is unavailable; previous keys were retained")
                if (current) return@synchronized
                val replacement = PrivateEnvelope.seal(value, currentKey)
                val verified = PrivateEnvelope.open(replacement, currentKey)
                try { check(verified.contentEquals(value)) } finally { verified.fill(0) }
                record.put("envelope", JSONObject().put("version", 1)
                    .put("iv", android.util.Base64.encodeToString(replacement.iv, android.util.Base64.NO_WRAP))
                    .put("ciphertext", android.util.Base64.encodeToString(replacement.ciphertext, android.util.Base64.NO_WRAP)))
                synchronized(NativeSecurity) {
                    check(authorized()) { "Profile changed during cache migration" }
                    save("entries", id, record.toString(), checkpoint = false)
                }
            } finally { plaintext?.fill(0) }
        }
        check(authorized()) { "Profile changed during cache migration" }
    }

    private fun cacheApp(key: String): String = when {
        key == "profile" -> "profile"
        key.startsWith("native:music-artwork:") -> "music-artwork"
        key.startsWith("api:/api/dashboard-contacts") -> "contacts"
        key.startsWith("api:/api/dashboard-profile-calendar") -> "calendar"
        key.startsWith("api:/api/dashboard-rss") -> "rss"
        key.startsWith("api:/api/dashboard-profile-mail") -> "mail"
        else -> "home"
    }

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun importExisting(): Unit = withContext(Dispatchers.Main) {
        val complete=withContext(Dispatchers.IO) {
            database.rawQuery("SELECT complete FROM checkpoints WHERE kind='origin-v1'",emptyArray()).use {it.moveToFirst() && it.getInt(0)==1}
        }
        if(complete)return@withContext
        val view = migrationView()
        try {
            loadLocalMigrationDocument(view)
            val preferences = evaluate(view, "JSON.stringify(Object.keys(localStorage).filter(k=>/^(youtube-|phase4-youtube-|glasshaven-|vysp3r-)/.test(k)).sort())")
            val keys = org.json.JSONArray(preferences)
            require(keys.length() <= 10_000)
            for (i in 0 until keys.length()) {
                val key = keys.getString(i)
                val raw = evaluate(view, "JSON.stringify({value:localStorage.getItem(${JSONObject.quote(key)})})")
                withContext(Dispatchers.IO) { save("preferences", key, raw) }
            }
            for (kind in listOf("profiles", "entries")) {
                val checkpoint = withContext(Dispatchers.IO) {
                    database.rawQuery("SELECT last_id,complete FROM checkpoints WHERE kind=?", arrayOf(kind)).use {
                        if (it.moveToFirst()) it.getString(0) to (it.getInt(1) == 1) else null to false
                    }
                }
                if (checkpoint.second) continue
                var after = checkpoint.first
                var count = 0
                while (true) {
                    require(count++ < 100_000) { "Legacy cache record limit exceeded" }
                    val script = """
                      (()=>{window.__glasshavenMigration={done:false};const r=indexedDB.open('vysp3r-home-offline');
                      let missing=false;r.onupgradeneeded=()=>{missing=true;r.transaction.abort()};
                      r.onerror=()=>{window.__glasshavenMigration=missing?{done:true,missing:true}:{done:true,error:true}};
                      r.onsuccess=()=>{const db=r.result;if(db.version>4||!db.objectStoreNames.contains('$kind')){db.close();window.__glasshavenMigration={done:true,error:true};return}
                      const tx=db.transaction('$kind','readonly');const c=tx.objectStore('$kind').openCursor(${after?.let { "IDBKeyRange.lowerBound(${JSONObject.quote(it)},true)" } ?: "null"});
                      c.onerror=()=>{db.close();window.__glasshavenMigration={done:true,error:true}};
                      c.onsuccess=()=>{const x=c.result;if(!x){window.__glasshavenMigration={done:true,end:true};db.close();return}
                      const raw=JSON.stringify(x.value);window.__glasshavenMigration=raw.length>$MAX_RECORD?{done:true,error:true}:{done:true,id:String(x.key),size:raw.length,raw};db.close()};};return true})()
                    """.trimIndent()
                    evaluate(view, script)
                    val header = withTimeout(15_000) {
                        var value: JSONObject
                        do {
                            delay(10)
                            value = JSONObject(evaluate(view, "JSON.stringify({...window.__glasshavenMigration,raw:undefined})"))
                        } while (!value.optBoolean("done"))
                        value
                    }
                    if (header.optBoolean("error")) error("Legacy cache could not be read; original retained")
                    if (header.optBoolean("end") || header.optBoolean("missing")) {
                        withContext(Dispatchers.IO) { database.execSQL("INSERT OR REPLACE INTO checkpoints(kind,last_id,complete) VALUES(?,?,1)", arrayOf(kind,after)) }
                        break
                    }
                    val id = header.getString("id")
                    val size = header.getInt("size")
                    require(size in 1..MAX_RECORD)
                    val raw = StringBuilder(size)
                    var offset = 0
                    while (offset < size) {
                        raw.append(evaluate(view, "window.__glasshavenMigration.raw.slice($offset,${minOf(size,offset+CHUNK)})"))
                        offset += CHUNK
                    }
                    check(raw.length == size)
                    withContext(Dispatchers.IO) { save(kind, id, raw.toString()) }
                    after = id
                    evaluate(view, "window.__glasshavenMigration=null")
                }
            }
            withContext(Dispatchers.IO) {
                restoreMediaIdentifiers()
                // This is deliberately last: every source row was verified and native
                // identifiers durably promoted before retiring future origin reads.
                database.execSQL("INSERT OR REPLACE INTO checkpoints(kind,last_id,complete) VALUES('origin-v1',NULL,1)")
            }
        } finally { view.stopLoading(); view.destroy() }
    }

    private suspend fun evaluate(view: WebView, script: String): String = withTimeout(10_000) {
        suspendCancellableCoroutine { continuation ->
            view.evaluateJavascript(script) { raw ->
                if (continuation.isActive) {
                    val value = try { JSONTokener(raw).nextValue() } catch (_: Exception) { null }
                    continuation.resume(value?.toString() ?: "null")
                }
            }
        }
    }
    companion object {
        private const val MAX_RECORD = 24 * 1024 * 1024
        private const val CHUNK = 128 * 1024
        @Volatile private var artworkCacheEpoch = 0L
        fun artworkEpoch(): Long = artworkCacheEpoch
    }
}
