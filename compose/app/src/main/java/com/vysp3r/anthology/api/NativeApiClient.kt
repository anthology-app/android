package com.vysp3r.anthology.api

import android.content.Context
import android.webkit.CookieManager
import com.vysp3r.anthology.LocalMediaProvider
import com.vysp3r.anthology.PublicArtwork
import com.vysp3r.anthology.security.OfflineContent
import com.vysp3r.anthology.local.LocalLibrary
import com.vysp3r.anthology.local.SubscriptionFeedStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

class NativeApiException(val status: Int, val code: String, val retryable: Boolean,
    val operationId: String? = null, message: String = "The request could not be completed.") : IOException(message)
class NativeWriteUncertainException(val operationId: String?, cause: Exception) :
    IOException("The edit could not be confirmed. Check your local library before trying again.", cause)
class StaleSessionException : CancellationException("Library changed")
enum class OperationState { Pending, Complete, Uncertain }
data class OperationReceipt(val id: String, val state: OperationState, val response: JSONObject?)

/** Local application facade. Only public discovery and media extraction use the network.
 * The injected connection constructor is retained for recorded UI/transport fixtures; production
 * always supplies Context and never opens a dashboard connection or reads a session cookie.
 */
class NativeApiClient(
    @Suppress("UNUSED_PARAMETER") cookies: CookieManager? = null,
    @Suppress("UNUSED_PARAMETER") operationJournal: NativeOperationJournal? = null,
    private val connectionFactory: ((URL) -> HttpsURLConnection)? = null,
) {
    private var app: Context? = null
    constructor(context: Context) : this() { app = context.applicationContext }
    private val lock = Any()
    private var epoch = 0L
    private var subscriptionSession: SubscriptionFeedSession? = null
    private var profile: String? = null
    @Volatile var onAuthExpired: (() -> Unit)? = null
    val generation: Long get() = synchronized(lock) { epoch }
    /** Compatibility for historical callers. The local client never holds session credentials. */
    fun hasSessionCookie(): Boolean = false
    fun setOperationProfile(profileId: String?) { synchronized(lock) { profile = profileId } }
    fun invalidateSession(@Suppress("UNUSED_PARAMETER") clearCookie: Boolean = false): Long = synchronized(lock) { ++epoch }
    suspend fun pendingOperations(): List<PendingNativeOperation> = emptyList()
    suspend fun acknowledgeOperation(id: String, confirmed: Boolean) { require(confirmed && NativeApiPolicy.validOperationId(id)) }

    suspend fun get(route: String, query: Map<String, String> = emptyMap()): JSONObject = request("GET", route, JSONObject(), null, query)
    suspend fun post(route: String, body: JSONObject, operationId: String? = null): JSONObject = request("POST", route, body, operationId)
    suspend fun delete(route: String): JSONObject = throw IOException("Accounts and remote application services have been removed")
    suspend fun registerDevice(deviceId: String): JSONObject = throw IOException("Device registration is no longer needed")
    suspend fun rssImage(feedId: String, itemId: String, imageIndex: Int? = null): ByteArray = throw IOException("This feature has been retired")
    suspend fun mailAttachment(query: Map<String, String>): ByteArray = throw IOException("This feature has been retired")
    suspend fun mailRemoteImage(query: Map<String, String>): ByteArray = throw IOException("This feature has been retired")

    suspend fun operation(id: String): OperationReceipt = withContext(Dispatchers.IO) {
        require(NativeApiPolicy.validOperationId(id))
        val context = app ?: throw IOException("Local library is unavailable")
        LocalLibrary(context).use { library -> library.receipt(id)?.let { OperationReceipt(id, OperationState.Complete, it) }
            ?: OperationReceipt(id, OperationState.Uncertain, null) }
    }

    private suspend fun request(method: String, route: String, body: JSONObject, operationId: String?, query: Map<String, String> = emptyMap()): JSONObject {
        val ticket = generation
        require(operationId == null || NativeApiPolicy.validOperationId(operationId))
        if (method == "POST" && route == "video" && body.optString("action") == "top-comments") {
            return runInterruptible(Dispatchers.IO) {
                if (ticket != generation) throw StaleSessionException()
                val context = app
                val response = if (context == null && connectionFactory != null) fixture(method, route, body, query)
                else LocalMediaProvider(context ?: throw IOException("Local library is unavailable")).request(route, body)
                if (ticket != generation) throw StaleSessionException()
                response
            }
        }
        return withContext(Dispatchers.IO) {
            if (ticket != generation) throw StaleSessionException()
            val context = app
            val result = if (context == null && connectionFactory != null) fixture(method, route, body, query)
            else {
                require(route in setOf("music", "video")) { "Only the local Music and Videos library is available" }
                val localContext = context ?: throw IOException("Local library is unavailable")
                LocalLibrary(localContext).use { library ->
                    if (method == "GET") {
                        val item = query["itemStatus"]
                        when {
                            item != null -> library.itemStatus(route, item, JSONArray(query["creators"] ?: "[]"))
                            query["playbackActivity"] == "true" -> library.playbackActivity(route)
                            else -> library.bootstrap(route)
                        }
                    }
                    else library.action(route, body, operationId) ?: when (body.optString("action")) {
                        "subscriptions" -> subscriptions(localContext, library, route, body)
                        "live-search-suggestions" -> runInterruptible { LocalMediaProvider(localContext).request(route, body) }
                        else -> provider(localContext, library, route, body).also { response ->
                            library.remember(route, response.optJSONArray("items") ?: JSONArray())
                            response.optJSONObject("item")?.let { library.remember(route, JSONArray().put(it)) }
                            val shelves = response.optJSONArray("shelves")
                            if (shelves != null) for (i in 0 until shelves.length()) shelves.optJSONObject(i)?.optJSONArray("items")?.let { library.remember(route, it) }
                        }
                    }
                }
            }
            if (ticket != generation) throw StaleSessionException()
            result
        }
    }

    private fun subscriptions(context: Context, library: LocalLibrary, surface: String, body: JSONObject): JSONObject {
        require(surface == "video")
        val cursor = body.optString("continuation").takeIf { it.isNotBlank() && it!="null" }
        val sessionGeneration=generation
        val session=synchronized(lock) {
            if(cursor==null) SubscriptionFeedSession(sessionGeneration).also { subscriptionSession=it }
            else {
                require(cursor.matches(Regex("local-subscriptions:[a-f0-9-]{36}:[0-9]{1,10}"))) { "Following cursor is invalid" }
                val parts=cursor.split(':')
                subscriptionSession?.takeIf { it.id==parts[1] && it.generation==sessionGeneration && it.sequence==parts[2].toLong() }
                    ?: throw IOException("Subscription results expired. Refresh the feed.")
            }
        }
        library.subscriptions { it.reconcile() }
        val attempted=mutableSetOf<String>()
        val fresh=JSONArray()
        var successes = 0
        var incomplete = false
        var lastFailure: IOException? = null
        repeat(if (OfflineContent.connected(context) && !body.optBoolean("cachedOnly")) 2 else 0) {
            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
            val now=System.currentTimeMillis()
            val checkpoints=synchronized(lock) { session.checkpoints() }
            val creator=library.subscriptions { it.next(now,cursor!=null,attempted,checkpoints) } ?: return@repeat
            attempted+=creator.id
            try {
                val page=LocalMediaProvider(context).request("video",JSONObject().put("action","subscription-page")
                    .put("browseId",creator.service).put("title",creator.name).apply { creator.cursor?.let { put("providerCursor",it) } })
                if(!page.optBoolean("snapshotSafe",true)) incomplete=true
                if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                val accepted=library.subscriptions {
                    if(it.save(creator,page,System.currentTimeMillis())) it.sessionRows(creator,page.getJSONArray("items")) else null
                }
                if(accepted!=null) {
                    successes++
                    synchronized(lock) { session.advanced(creator,page) }
                    for(index in 0 until accepted.length()) fresh.put(accepted.getJSONObject(index))
                }
            } catch(cancelled:java.io.InterruptedIOException) { throw cancelled }
            catch(failure:IOException) {
                lastFailure=failure
                synchronized(lock) { session.failed(creator) }
                library.subscriptions { it.failure(creator,System.currentTimeMillis()) }
            }
        }
        val checkpoints=synchronized(lock) { session.checkpoints() }
        val snapshot=library.subscriptions { it.reconcile(); it.response(lastFailure!=null || incomplete,checkpoints) to it.memberships() }
        val result=synchronized(lock) {
            if(epoch!=sessionGeneration || subscriptionSession!==session) throw StaleSessionException()
            session.merge(snapshot.first.getJSONArray("items"),snapshot.second)
            session.merge(fresh,snapshot.second)
            session.response(snapshot.first)
        }
        if(lastFailure!=null && successes==0 && result.getJSONArray("items").length()==0) throw lastFailure!!
        return result
    }

    private fun artworkCacheFile(address: String): java.io.File? {
        val directory = app?.cacheDir?.resolve("public-artwork") ?: return null
        val key = java.security.MessageDigest.getInstance("SHA-256").digest(address.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return directory.resolve(key)
    }

    private fun readCachedArtwork(file: java.io.File?): ByteArray? = synchronized(artworkLock) {
        val context = app ?: return@synchronized null
        if (com.vysp3r.anthology.MediaCachePreferences.artworkLimit(context) == 0) return@synchronized null
        file?.takeIf { it.isFile && it.length() in 1L..2_097_152L }?.let { cached ->
            cached.readBytes().also { cached.setLastModified(System.currentTimeMillis()) }
        }
    }

    /** Read already-cached public artwork without opening a network connection. */
    internal fun cachedMediaArtwork(address: String): ByteArray? =
        if (LocalLibrary.publicArtwork(address)) readCachedArtwork(artworkCacheFile(address)) else null

    /** Artwork uses public HTTPS image hosts, without application cookies or authentication. */
    suspend fun mediaArtwork(address: String, surface: String): ByteArray = withContext(Dispatchers.IO) {
        require(surface in setOf("music", "video"))
        require(LocalLibrary.publicArtwork(address)) { "Unsupported public artwork address" }
        val context = app
        val cached = artworkCacheFile(address)
        val directory = cached?.parentFile
        val cachedBytes = readCachedArtwork(cached)
        if (cachedBytes != null) return@withContext cachedBytes
        if (context != null && !OfflineContent.connected(context)) throw IOException("Artwork unavailable offline")
        val bytes = PublicArtwork.bytes(address, 2 * 1024 * 1024)
        if (directory != null) synchronized(artworkLock) {
            val currentLimit = com.vysp3r.anthology.MediaCachePreferences.artworkLimit(context!!)
            if (currentLimit == 0) return@synchronized
            directory.mkdirs()
            val entries = directory.listFiles().orEmpty().filter { it.isFile }.sortedBy { it.lastModified() }
            var size = entries.sumOf { it.length() }
            var count = entries.size
            for (entry in entries) {
                if (count < currentLimit && size + bytes.size <= 128L * 1024 * 1024) break
                val length = entry.length()
                if (entry.delete()) { count--; size -= length }
            }
            val temporary = java.io.File.createTempFile("image-", ".tmp", directory)
            try { temporary.writeBytes(bytes); if (cached != null && !temporary.renameTo(cached)) throw IOException("Artwork cache could not be saved") }
            finally { temporary.delete() }
        }
        bytes
    }

    private fun provider(context: Context, library: LocalLibrary, route: String, body: JSONObject): JSONObject {
        val provider = LocalMediaProvider(context)
        if (body.optString("action") == "search" && body.optBoolean("rememberQuery")) {
            library.rememberSearch(route, body.getString("query"))
        }
        val id = body.optString("browseId")
        if (body.optString("action") != "browse" || body.optString("kind") !in setOf("playlist", "album") || !library.savedPlaylist(route, id))
            return provider.request(route, body)
        return try {
            val first: JSONObject = provider.request(route, body)
            val items = JSONArray()
            val cursors = mutableSetOf<String>()
            var page: JSONObject = first
            var safe = true
            var complete = false
            val expectedTotal = first.optLong("totalItems", -1)
            var consumed = 0L
            for (index in 0 until 100) {
                val rows = page.optJSONArray("items") ?: JSONArray()
                consumed += page.optLong("sourceCount", rows.length().toLong())
                for (i in 0 until rows.length()) items.put(rows.getJSONObject(i))
                safe = safe && page.optBoolean("snapshotSafe", page.optBoolean("snapshot_safe", true))
                val token: String? = page.optString("continuation").takeUnless { it.isBlank() || it == "null" }
                if (token == null) { complete = page.optBoolean("complete"); break }
                if (items.length() > 10000 || !cursors.add(token)) break
                page = provider.request(route, JSONObject().put("action", "continue").put("continuation", token)
                    .put("continuationPurpose", page.optString("continuationPurpose", "browse")))
            }
            if (complete && safe && (expectedTotal < 0 || consumed == expectedTotal)) {
                val snapshot = JSONObject().put("items", items).put("complete", true).put("readOnly", true)
                library.replaceMirror(route, id, snapshot)
                snapshot
            } else library.mirror(route, id)?.put("refreshFailed", true)?.put("hasSnapshot", true)
                ?: first.put("refreshFailed", true).put("hasSnapshot", false)
        } catch (failure: IOException) {
            library.mirror(route, id)?.put("refreshFailed", true)?.put("hasSnapshot", true) ?: throw failure
        }
    }

    private fun bounded(connection: HttpsURLConnection, limit: Int): ByteArray {
        require(connection.contentLengthLong <= limit)
        return connection.inputStream.use { input ->
            val output = ByteArrayOutputStream(); val buffer = ByteArray(8192)
            while (true) { val count = input.read(buffer); if (count < 0) break; require(output.size() + count <= limit); output.write(buffer, 0, count) }
            output.toByteArray()
        }
    }

    private fun fixture(method: String, route: String, body: JSONObject, query: Map<String, String>): JSONObject {
        val connection = connectionFactory!!.invoke(URL(NativeApiPolicy.url(route, query)))
        try {
            connection.requestMethod = method
            if (method == "POST") { connection.doOutput = true; connection.setRequestProperty("Content-Type", "application/json"); connection.outputStream.use { it.write(body.toString().toByteArray()) } }
            val status = connection.responseCode
            if (status !in 200..299) throw NativeApiException(status, "fixture_failed", false)
            if (status == 204) return JSONObject()
            return JSONObject(String(bounded(connection, 4 * 1024 * 1024), Charsets.UTF_8))
        } finally { connection.disconnect() }
    }

    companion object {
        private val artworkLock = Any()
        fun trimArtworkCache(context: Context, limit: Int) = synchronized(artworkLock) {
            require(limit in 0..10000)
            val files = context.cacheDir.resolve("public-artwork").listFiles().orEmpty().filter { it.isFile }.sortedBy { it.lastModified() }
            var count = files.size; var size = files.sumOf { it.length() }
            for (file in files) {
                if (count <= limit && size <= 128L * 1024 * 1024) break
                val bytes = file.length()
                if (file.delete()) { count--; size -= bytes }
            }
        }
        fun clearArtworkCache(context: Context): Long = synchronized(artworkLock) {
            var bytes = 0L
            for (file in context.cacheDir.resolve("public-artwork").listFiles().orEmpty()) {
                if (!file.isFile) continue
                val size = file.length()
                if (file.delete()) bytes += size
            }
            bytes
        }
        fun newOperationId(): String = UUID.randomUUID().toString()
    }
}
