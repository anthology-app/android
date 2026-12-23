package com.vysp3r.anthology

import android.content.Context
import org.json.JSONObject
import javax.net.ssl.HttpsURLConnection

class NativeHttpException(val status:Int):java.io.IOException("Native media request failed.")

/** Native playback/download adapter over the on-device provider and library. */
object NativeMusicApi {
    private fun owner(context: Context, profile: String): JSONObject {
        val owner = NativeSecurity.localOwner(context) ?: throw SecurityException("Local library is unavailable")
        if (owner.optString("profileId") != profile) throw SecurityException("Local library changed")
        return owner
    }

    fun connection(context: Context, path: String, profile: String): HttpsURLConnection {
        if (!NativeSecurity.isLocalOwner(context, profile)) throw SecurityException("Local library changed")
        if (LocalMediaStreams.allowed(path)) return LocalMediaStreams.connection(path)
        val music = Regex("music-media/([A-Za-z0-9_-]{32})/[A-Za-z0-9_.:-]{16,128}").matchEntire(path)
        val download = Regex("download-media/(?:music|video)/([A-Za-z0-9_-]{32})/[A-Za-z0-9_.:-]{16,128}").matchEntire(path)
        val handle = music?.groupValues?.get(1) ?: download?.groupValues?.get(1)
            ?: throw IllegalArgumentException("Only direct media ranges are supported")
        return LocalMediaStreams.connection(handle)
    }

    fun action(context: Context, profile: String, body: JSONObject, path: String = "music",
        active: () -> Boolean = { true }, onConnection: (HttpsURLConnection?) -> Unit = {}): JSONObject {
        val identity = owner(context, profile)
        if (!active()) throw java.io.InterruptedIOException()
        require(path in setOf("music", "download", "playlist-downloads"))
        try {
            val response = when (path) {
                "download" -> {
                    val surface = body.getString("surface"); require(surface in setOf("music", "video"))
                    val result = formats(context, surface, body)
                    JSONObject(result.toString()).put("selected", selectExactFormat(result, body))
                }
                "playlist-downloads" -> PublicProviderDownloader.withRequest(active, onConnection) {
                    if (body.optString("action") == "list") playlist(context, body, active)
                    else downloadManifest(context, body)
                }
                else -> com.vysp3r.anthology.local.LocalLibrary(context).use { library ->
                    library.action("music", body) ?: PublicProviderDownloader.withRequest(active, onConnection) {
                        LocalMediaProvider(context).request("music", body)
                    }.also { document ->
                        if (!active()) throw java.io.InterruptedIOException()
                        owner(context, profile)
                        document.optJSONObject("item")?.let { library.remember("music", org.json.JSONArray().put(it)) }
                        document.optJSONArray("items")?.let { library.remember("music", it) }
                    }.apply {
                        if (body.optString("action") in setOf("prepare", "renew")) {
                            if (!has("selected")) put("selected", if (body.optString("action") == "renew") selectExactFormat(this, body)
                                else audioFormat(this, body.optString("quality", "normal")))
                            put("deviceOwner", identity.getString("musicOwner"))
                            put("generation", "local-provider-v1")
                            put("listening", JSONObject().put("eligible", optJSONObject("item")?.optBoolean("isLive") != true))
                        }
                    }
                }
            }
            if (!active()) throw java.io.InterruptedIOException()
            owner(context, profile)
            return response
        } finally { onConnection(null) }
    }

    private fun formats(context: Context, surface: String, body: JSONObject): JSONObject =
        LocalMediaProvider(context).request(surface, JSONObject(body.toString()).put("action", "formats").put("purpose", "download"))

    private fun entries(document: JSONObject): List<JSONObject> {
        val values = document.optJSONArray("formats") ?: org.json.JSONArray()
        return (0 until values.length()).mapNotNull(values::optJSONObject)
    }
    internal fun selectExactFormat(document: JSONObject, body: JSONObject): JSONObject {
        val id = body.optString("formatId", body.optString("itag"))
        val revision = body.optString("revision")
        val bytes = body.optLong("expectedBytes", -1)
        return entries(document).firstOrNull { format -> format.optString("itag") == id &&
            (revision.isBlank() || format.optString("contentRevision") == revision) &&
            (bytes <= 0 || format.optLong("contentLength") == bytes) }
            ?: throw NativeHttpException(409)
    }
    private fun audioFormat(document: JSONObject, quality: String = "high"): JSONObject {
        val formats = entries(document).filter { it.optBoolean("hasAudio") && !it.optBoolean("hasVideo") &&
            it.optLong("contentLength") > 0 && it.optString("mimeType").contains("mp4") }.sortedBy { it.optLong("bitrate") }
        if (formats.isEmpty()) throw java.io.IOException("No complete supported audio representation is available")
        return when (quality) { "low" -> formats.first(); "normal", "auto" -> formats[formats.size / 2]; else -> formats.last() }
    }

    internal fun playbackAudioFormat(document: JSONObject, quality: String): JSONObject {
        val playable = entries(document).filter { it.optBoolean("hasAudio") && !it.optBoolean("hasVideo") &&
            it.optLong("contentLength") > 0 && !it.optBoolean("isLive") }
        val preferred = playable.filter { it.optString("mimeType") == "audio/mp4" }.ifEmpty {
            playable.filter { it.optString("mimeType") == "audio/webm" && it.optString("codecs") in setOf("opus", "vorbis") }
        }
        return (if (quality == "low") preferred.minByOrNull { it.optLong("bitrate") } else preferred.maxByOrNull { it.optLong("bitrate") })
            ?: throw java.io.IOException("No supported public audio format is available.")
    }

    private fun downloadManifest(context: Context, body: JSONObject): JSONObject {
        require(body.optString("action") == "prepare")
        val surface = body.optString("surface", "music"); require(surface in setOf("music", "video"))
        val document = formats(context, surface, body)
        val item = document.optJSONObject("item") ?: JSONObject().put("id", body.getString("mediaId")).put("type", "song")
        com.vysp3r.anthology.local.LocalLibrary(context).use { it.remember(surface, org.json.JSONArray().put(item)) }
        val maximum = body.optInt("height", DownloadPreferences.maxVideoHeight(context)); require(maximum in DownloadPreferences.resolutions)
        return PlaylistDownloadFormats.prepare(document, surface, body.getString("mediaId"), maximum, body.optBoolean("audioOnly"))
    }

    private fun playlist(context: Context, body: JSONObject, active: () -> Boolean): JSONObject {
        val kind = body.getString("kind"); require(kind in setOf("liked", "local", "upstream"))
        val id = body.getString("id")
        val surface = body.optString("surface", "music")
        PlaylistDownloadPolicy.selectionIdentity(surface, kind, id)
        return com.vysp3r.anthology.local.LocalLibrary(context).use { library ->
            val raw = if (body.optBoolean("membersOnly") && (kind != "upstream" || body.optString("cursor").isNotBlank())) {
                library.downloadMembers(surface,kind,id) ?: throw NativeHttpException(409)
            } else when (kind) {
                "liked" -> {
                    val values = library.bootstrap(surface).getJSONObject("library").getJSONArray("likes")
                    org.json.JSONArray((0 until values.length()).mapNotNull { index ->
                        val row = values.getJSONObject(index)
                        (row.optJSONObject("payload") ?: JSONObject()).apply { put("id", row.getString("subjectId")) }
                    })
                }
                "local" -> library.action(surface, JSONObject().put("action", "playlist-items").put("playlistId", id))!!.getJSONArray("items")
                else -> upstreamPlaylist(context, library, surface, id, body, active).getJSONArray("items")
            }
            val validId = Regex("[A-Za-z0-9_-]{11}")
            val items = (0 until raw.length()).mapNotNull(raw::optJSONObject).filter { it.optString("id").matches(validId) && it.optBoolean("available", true) }
            if (items.size > 5000) throw PlaylistLimitException()
            val fingerprint = java.security.MessageDigest.getInstance("SHA-256").digest((surface + ":" + kind + ":" + id + ":" + items.joinToString("|") { it.getString("id") }).toByteArray())
                .joinToString("") { "%02x".format(it) }
            val cursor = body.optString("cursor")
            val offset = if (cursor.isBlank()) 0 else {
                val parts = cursor.split(':')
                if (parts.size != 3 || parts[0] != "local-list" || parts[1] != fingerprint) throw NativeHttpException(409)
                parts[2].toIntOrNull()?.takeIf { it in 0..items.size } ?: throw NativeHttpException(409)
            }
            val end = minOf(offset + 500, items.size)
            JSONObject().put("items", org.json.JSONArray(items.subList(offset, end)))
                .put("pageCursor", "local-list:$fingerprint:$offset")
                .put("continuation", if (end < items.size) "local-list:$fingerprint:$end" else JSONObject.NULL)
                .put("complete", end == items.size).put("snapshotSafe", true)
                .put("membershipComplete", true)
                .put("eligibleIds", org.json.JSONArray(items.map { it.getString("id") }.distinct()))
                .put("unavailable", raw.length() - items.size)
                .put("memberIds", org.json.JSONArray((0 until raw.length()).mapNotNull(raw::optJSONObject)
                    .map { it.optString("id") }.filter { it.matches(validId) }.distinct()))
        }
    }

    /** Persist complete upstream membership before any worker consumes it. Cursors then survive
     * process death without retaining extractor state or deleting files on a partial response. */
    private fun upstreamPlaylist(context: Context, library: com.vysp3r.anthology.local.LocalLibrary,
        surface: String, id: String, body: JSONObject, active: () -> Boolean): JSONObject {
        if (body.optString("cursor").isNotBlank()) return library.mirror(surface, id) ?: throw NativeHttpException(409)
        return run {
            val provider = LocalMediaProvider(context)
            var page = provider.request(surface, JSONObject().put("action", "browse").put("kind", "playlist").put("browseId", id))
            val expected = page.optLong("totalItems", -1)
            val rows = org.json.JSONArray()
            val visited = mutableSetOf<String>()
            var consumed = 0L
            var safe = true
            var complete = false
            for (index in 0 until 100) {
                if (!active()) throw java.io.InterruptedIOException()
                val items = page.optJSONArray("items") ?: org.json.JSONArray()
                for (i in 0 until items.length()) rows.put(items.getJSONObject(i))
                consumed += page.optLong("sourceCount", items.length().toLong())
                safe = safe && page.optBoolean("snapshotSafe", false)
                val cursor = page.optString("continuation").takeUnless { it.isBlank() || it == "null" }
                if (cursor == null) { complete = page.optBoolean("complete"); break }
                if (rows.length() > 5000) throw PlaylistLimitException()
                if (!visited.add(cursor)) break
                page = provider.request(surface, JSONObject().put("action", "continue").put("continuation", cursor))
            }
            if (!active()) throw java.io.InterruptedIOException()
            if (!complete || !safe || (expected >= 0 && expected != consumed))
                throw java.io.IOException("The complete public playlist is unavailable")
            val snapshot = JSONObject().put("items", rows).put("complete", true).put("snapshotSafe", true)
            library.replaceMirror(surface, id, snapshot)
            snapshot
        }
    }

}

interface MusicRangeCache {
    fun read(position:Long):ByteArray?
    fun write(position:Long,bytes:ByteArray)
    fun close()
}

/** Small, atomic ranges: a short read never becomes a successful truncated stream. */
class MusicRangeSource(
    private val context:Context, private val profile:String, private val device:String,
    private val media:String, private var selected:JSONObject,
    private val connect:(String)->HttpsURLConnection = { NativeMusicApi.connection(context,it,profile) },
    private val renew:((JSONObject)->JSONObject)? = null,
    private val backoff:(Long)->Unit = { Thread.sleep(it) },
    private val diskCache:MusicRangeCache? = null,
    // Controlled decoder tests found no benefit from 32/64 KiB prefixes.
    // Keep production at 256 KiB; the smaller variants remain testable.
    private val startupRangeBytes:Int = 256*1024
): android.media.MediaDataSource() {
    init { require(startupRangeBytes in listOf(32*1024,64*1024,256*1024)) }
    @Volatile private var closed=false
    @Volatile private var active:HttpsURLConnection?=null
    @Volatile var authorizationFailed=false
        private set
    private val length=selected.getLong("contentLength")
    private val format=selected.getInt("itag")
    private val revision=selected.getString("contentRevision")
    private val networkLock=java.util.concurrent.locks.ReentrantLock(true)
    private val prefetchGeneration=java.util.concurrent.atomic.AtomicLong()
    @Volatile private var prefetchConnection:HttpsURLConnection?=null
    @Volatile private var demandPosition=0L
    @Volatile var onDemandRead:(()->Unit)?=null
    private val cacheLock=Any()
    private var cache=ByteArray(0); private var cacheStart=0L
    // An incomplete first chunk is memory-only. Existing cache formats still
    // receive exactly one complete 256 KiB chunk, never a prefix.
    private var prefix=ByteArray(0)
    private var ahead=MusicTrackBuffer.create(context.cacheDir,length)
    @Volatile private var aheadAvailable=ahead!=null
    fun fullyBuffered()=synchronized(cacheLock) { ahead?.complete()==true }
    fun hasPreloadReserve(durationMs:Long)=synchronized(cacheLock) {
        ahead?.complete()==true || (ahead?.contiguousBytes(demandPosition) ?: 0)>=
            minOf(length-demandPosition,MusicTrackBuffer.preloadReserve(length,durationMs))
    }
    fun openingBuffered(chunks:Int=2)=synchronized(cacheLock) {
        (ahead?.contiguousBytes(0) ?: 0)>=minOf(length,chunks.toLong()*262144)
    }
    fun cancelPrefetch() { prefetchGeneration.incrementAndGet();prefetchConnection?.disconnect() }
    private fun cached(position:Long):ByteArray? = synchronized(cacheLock) {
        if(closed) return@synchronized null
        if(cacheStart==position && cache.size.toLong()==minOf(262144L,length-position)) return@synchronized cache
        val temporary=try { ahead?.read(position) } catch(_:Exception) { ahead?.close();ahead=null;aheadAvailable=false;null }
        val stored=temporary ?: try { diskCache?.read(position) } catch(_:Exception) { null }
        if(stored!=null && stored.size.toLong()==minOf(262144L,length-position)) {
            if(temporary==null) try { ahead?.write(position,stored) } catch(_:Exception) { ahead?.close();ahead=null;aheadAvailable=false }
            cache=stored;cacheStart=position;stored
        } else null
    }
    /** One request at a time; cached decoder reads never wait for the network lock. */
    fun bufferRemaining(maxChunks:Int=Int.MAX_VALUE,openingOnly:Boolean=false,keepGoing:()->Boolean) {
        require(maxChunks>0)
        val generation=prefetchGeneration.get()
        fun active()=!closed && generation==prefetchGeneration.get() && keepGoing()
        var fetched=0
        var position=0L
        val limit=if(openingOnly) minOf(length,maxChunks.toLong()*262144) else length
        while(position<limit && fetched<maxChunks && aheadAvailable && active()) {
            if(cached(position)==null) {
                networkLock.lockInterruptibly()
                try { if(!active()) return; fetch(position,keepGoing=::active);fetched++ } finally { networkLock.unlock() }
            }
            position+=262144
        }
    }
    override fun getSize()=length
    override fun readAt(position:Long, buffer:ByteArray, offset:Int, size:Int):Int {
        require(position>=0 && offset>=0 && size>=0 && offset<=buffer.size-size)
        if(size==0) return 0
        if(closed || position>=length) return -1
        demandPosition=position
        val rangeStart=position/262144*262144
        val bytes=cached(rangeStart) ?: synchronized(cacheLock) { prefix.takeIf { rangeStart==0L && position<it.size } } ?: run {
            onDemandRead?.invoke()
            cancelPrefetch()
            networkLock.lockInterruptibly()
            try { fetch(rangeStart,initial=rangeStart==0L && position<startupRangeBytes) } finally { networkLock.unlock() }
        }
        val start=(position-rangeStart).toInt(); val count=minOf(size,bytes.size-start)
        System.arraycopy(bytes,start,buffer,offset,count); return count
    }
    private fun fetch(rangeStart:Long,initial:Boolean=false,keepGoing:(()->Boolean)?=null):ByteArray {
        fun cancelled()=closed || Thread.currentThread().isInterrupted || keepGoing?.invoke()==false
        if(cancelled()) throw java.io.InterruptedIOException("Media source cancelled")
        cached(rangeStart)?.let { return it }
        val savedPrefix=synchronized(cacheLock) { if(rangeStart==0L) prefix else ByteArray(0) }
        if(initial && savedPrefix.isNotEmpty()) return savedPrefix
        val end=minOf(length-1,rangeStart+(if(initial) startupRangeBytes else 262144)-1)
        val requestStart=rangeStart+savedPrefix.size
        var attempts=0
        var renewed=false
        var redirect: String? = null
        var redirects = 0
        fun refreshRepresentation() {
            val body=JSONObject().put("action","renew").put("mediaId",media).put("deviceId",device)
                .put("itag",format).put("revision",revision).put("expectedBytes",length).put("background",keepGoing!=null)
                .put("purpose", "playback")
            selected.optString("playbackSourceId").takeIf { it.isNotBlank() }?.let { body.put("playbackSourceId", it) }
            val replacement=(renew?.invoke(body) ?: NativeMusicApi.action(context,profile,body,active={!cancelled()},onConnection={
                active=it;if(keepGoing!=null) prefetchConnection=it;if(cancelled()) it?.disconnect()
            })).getJSONObject("selected")
            require(replacement.getInt("itag")==format && replacement.getString("contentRevision")==revision && replacement.getLong("contentLength")==length)
            require(replacement.optString("playbackSourceId") == selected.optString("playbackSourceId"))
            selected=replacement
            redirect = null
            redirects = 0
        }
        while(true) {
            if(cancelled()) throw java.io.InterruptedIOException("Media source cancelled")
            var connection:HttpsURLConnection?=null
            try {
                val c=connect(redirect ?: "music-media/${selected.getString("handle")}/$device")
                connection=c; active=c
                if(keepGoing!=null) prefetchConnection=c
                if(cancelled()) throw java.io.InterruptedIOException("Media source cancelled")
                c.setRequestProperty("Range","bytes=$requestStart-$end")
                val status=c.responseCode
                if (status in setOf(301, 302, 303, 307, 308)) {
                    check(redirects++ < 5) { "Too many media redirects" }
                    redirect = LocalMediaStreams.redirect(c)
                    continue
                }
                if(status!=206) {
                    // Transient overload is retried on the same handle; only
                    // stale/upstream failures consume an exact-format renewal.
                    if(status in listOf(401,403,409,410,502,503,504) && !renewed) {
                        c.disconnect(); active=null; renewed=true
                        refreshRepresentation()
                    } else if(status !in listOf(401,403,408,409,410,429,500,502,503,504)) throw IllegalStateException("Media range rejected")
                    throw java.io.IOException("Media range temporarily unavailable")
                }
                val range=Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)").matchEntire(c.getHeaderField("Content-Range") ?: "") ?: throw IllegalStateException("Invalid media range")
                val start=range.groupValues[1].toLong(); val finish=range.groupValues[2].toLong(); val total=range.groupValues[3].toLong()
                require(start==requestStart && finish==end && total==length)
                val bytes=ByteArray((finish-start+1).toInt())
                c.inputStream.use { input -> var done=0; while(done<bytes.size){ if(cancelled()) throw java.io.InterruptedIOException(); val n=input.read(bytes,done,bytes.size-done); if(n<0) throw java.io.IOException(); done+=n }; require(input.read()==-1) }
                val complete=if(savedPrefix.isEmpty()) bytes else savedPrefix+bytes
                synchronized(cacheLock) {
                    if(cancelled()) throw java.io.InterruptedIOException("Media source cancelled")
                    if(complete.size.toLong()==minOf(262144L,length-rangeStart)) {
                        cache=complete; cacheStart=rangeStart
                        if(rangeStart==0L) prefix=ByteArray(0)
                        try { ahead?.write(rangeStart,complete) } catch(_:Exception) { ahead?.close();ahead=null;aheadAvailable=false }
                        try { diskCache?.write(rangeStart,complete) } catch(_:Exception) { /* Optional persistent cache. */ }
                    } else prefix=complete
                }
                return complete
            } catch(e:SecurityException) { authorizationFailed=true; throw e }
            catch(e:java.io.IOException) {
                if(connection==null && !renewed && !cancelled()) { renewed=true; refreshRepresentation() }
                if(++attempts>=3 || cancelled()) throw e
            }
            finally { connection?.disconnect(); active=null;prefetchConnection=null }
            backoff(attempts*500L)
        }
    }

    override fun close(){
        closed=true; active?.disconnect()
        synchronized(cacheLock) { ahead?.close();ahead=null;aheadAvailable=false;cache=ByteArray(0);prefix=ByteArray(0);diskCache?.close() }
    }
}
