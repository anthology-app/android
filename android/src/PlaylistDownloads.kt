package com.vysp3r.anthology

import android.app.job.*
import android.content.*
import android.net.*
import android.os.SystemClock
import org.json.*
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.net.ssl.HttpsURLConnection

/** Observe the real default route, including VPN, and cut off a metered transfer. */
class UnmeteredDownloads(context: Context) : AutoCloseable {
    private val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    @Volatile private var connection: HttpsURLConnection? = null
    @Volatile private var closed = false
    fun available() = !closed && unmetered(manager)
    fun track(value: HttpsURLConnection?) { connection = value; if (!available()) value?.disconnect() }
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { if (!available()) connection?.disconnect() }
        override fun onLost(network: Network) { if (!available()) connection?.disconnect() }
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { if (!available()) connection?.disconnect() }
    }
    init { manager.registerDefaultNetworkCallback(callback) }
    @Synchronized override fun close() { if(closed) return; closed = true; connection?.disconnect(); connection = null; manager.unregisterNetworkCallback(callback) }
    companion object {
        private fun unmetered(manager: ConnectivityManager): Boolean {
            val network = manager.activeNetwork ?: return false
            val caps = manager.getNetworkCapabilities(network) ?: return false
            return PlaylistDownloadPolicy.unmetered(true,caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),manager.isActiveNetworkMetered)
        }
        fun status(context: Context): JSONObject {
            val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            return JSONObject().put("connected", manager.activeNetwork != null).put("unmetered", unmetered(manager)).put("metered", !unmetered(manager))
        }
    }
}

object PlaylistDownloads {
    private const val PREFIX = "playlist-downloads-"
    private val lock = Any()
    private fun digest(value: String) = java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
    private fun grant(context: Context) = NativeSecurity.localOwner(context) ?: throw SecurityException()
    private fun key(profile: String, device: String) = PREFIX + digest("$profile|$device")
    private fun read(context: Context, profile: String, device: String): JSONObject {
        val name = key(profile,device)
        val encoded = NativeSecurity.prefs(context).getString(name,null) ?: return JSONObject().put("profileId",profile).put("deviceId",device).put("selections",JSONArray())
        return decode(encoded, name)
    }
    // Preserve the uncompressed document limit and the original encrypted JSON reader.
    // Compress inside the authenticated envelope, including large repeated claim keys.
    private const val MAX_DOCUMENT = 2 * 1024 * 1024
    private fun decode(encoded: String, name: String): JSONObject {
        val stored = NativeSecurity.decrypt(android.util.Base64.decode(encoded, android.util.Base64.NO_WRAP), name)
        require(stored.size <= MAX_DOCUMENT)
        if (stored.firstOrNull() != 0x1f.toByte()) return JSONObject(String(stored, Charsets.UTF_8))
        val output = ByteArrayOutputStream()
        GZIPInputStream(stored.inputStream()).use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(output.size() + count <= MAX_DOCUMENT)
                output.write(buffer, 0, count)
            }
        }
        return JSONObject(output.toString("UTF-8"))
    }

    private fun save(context: Context, value: JSONObject) {
        val name = key(value.getString("profileId"),value.getString("deviceId"))
        val preferences=NativeSecurity.prefs(context)
        require(preferences.contains(name) || preferences.all.keys.count { it.startsWith(PREFIX) } < 100)
        val bytes = value.toString().toByteArray()
        require(bytes.size <= MAX_DOCUMENT)
        val stored = if (bytes.size < 8192) bytes else {
            val output = ByteArrayOutputStream()
            GZIPOutputStream(output).use { it.write(bytes) }
            if (output.size() < bytes.size) output.toByteArray() else bytes
        }
        require(NativeSecurity.prefs(context).edit().putString(name,android.util.Base64.encodeToString(NativeSecurity.encrypt(stored,name),android.util.Base64.NO_WRAP)).commit())
    }
    private fun selections(value: JSONObject) = value.getJSONArray("selections").let { list ->
        (0 until list.length()).map { list.getJSONObject(it) }.onEach { plan ->
            // Older workers could lose failures at every boundary. Never use a
            // legacy Ready flag as verification evidence.
            if (!plan.has("outcomes") && plan.optString("status") == "ready") plan.put("status","queued")
        }
    }
    internal fun surface(item: JSONObject): String = item.optString("surface", "music").also { require(it in setOf("music", "video")) }
    private fun identity(item: JSONObject): String {
        val kind = item.getString("kind"); val id = item.getString("id")
        return PlaylistDownloadPolicy.selectionIdentity(surface(item), kind, id)
    }
    private fun owner(context: Context, item: JSONObject) = grant(context).getString(if (surface(item) == "music") "musicOwner" else "videoOwner")
    fun operation(context: Context, args: JSONObject, expectedProfile: String? = null): JSONObject = synchronized(lock) {
        if (args.getString("action") == "network") return@synchronized UnmeteredDownloads.status(context)
        val current = grant(context); val profile = current.getString("profileId")
        require(expectedProfile==null || expectedProfile==profile)
        val device = args.getString("deviceId"); require(device.matches(Regex("[A-Za-z0-9_.:-]{16,128}")))
        require(NativeSecurity.prefs(context).getBoolean("media-enabled",true))
        val value = read(context,profile,device); val entries = selections(value).toMutableList()
        when(args.getString("action")) {
            "list" -> {}
            "run" -> { entries.filter { it.optString("status")!="removing" && !it.optBoolean("paused") }.forEach { PlaylistPass.reset(it) };save(context,value);cancel(context);if(entries.isNotEmpty()) schedule(context,true) }
            "pause", "resume", "retry" -> {
                val id = identity(args.getJSONObject("descriptor"))
                val selected = entries.firstOrNull { identity(it) == id && it.optString("status") != "removing" }
                    ?: error("Automatic download selection is no longer available")
                val paused = args.getString("action") == "pause"
                pause(selected, paused, args.getString("action") == "retry")
                save(context, value); cancel(context); schedule(context, true)
            }
            "enable" -> {
                val item = args.getJSONObject("descriptor")
                val id = identity(item)
                val surface = surface(item)
                val audioOnly = item.optBoolean("audioOnly")
                require(!audioOnly || surface == "video")
                val existing = entries.firstOrNull { identity(it) == id }
                if (existing == null) {
                    require(entries.size < 20)
                    entries.add(JSONObject().put("kind",item.getString("kind")).put("id",item.getString("id")).put("title",item.optString("title").take(160))
                        .put("surface",surface).put("height",DownloadPreferences.maxVideoHeight(context)).put("audioOnly",audioOnly)
                        .put("generation",java.util.UUID.randomUUID().toString()).put("keys",JSONArray()).put("pairs",JSONArray()).put("status","queued"))
                    value.put("selections",JSONArray(entries)); save(context,value)
                    schedule(context,true)
                } else if (item.has("audioOnly") && existing.optBoolean("audioOnly") != audioOnly && existing.optString("status") != "removing") {
                    // Reconciliation retires the old representation only after the replacement is verified.
                    PlaylistPass.reset(existing)
                    existing.put("audioOnly",audioOnly)
                    save(context,value)
                    cancel(context)
                    schedule(context,true)
                    ManagedMediaStore.jobChanged()
                }
            }
            "remove" -> {
                val id = identity(args.getJSONObject("descriptor")); val removed = entries.firstOrNull { identity(it)==id }
                if (removed != null) {
                    if (args.has("removingGeneration")) require(removed.optString("status")=="removing" && removed.getString("generation")==args.getString("removingGeneration"))
                    removed.put("status","removing"); save(context,value)
                    cancel(context)
                    val retained = entries.filter { it !== removed }.flatMap { entry -> entry.getJSONArray("keys").let { a -> (0 until a.length()).map(a::getString) } }.toSet()
                    val store = ManagedMediaStore(context)
                    val keys = removed.getJSONArray("keys")
                    try { for(i in 0 until keys.length()) {
                        val mediaKey = keys.getString(i); if (mediaKey in retained) continue
                        val request = JSONObject().put("profileId",owner(context, removed)).put("deviceId",device).put("key",mediaKey)
                        val manifest = store.operation("get",request)
                        if(manifest is JSONObject && PlaylistDownloadPolicy.removable(mediaKey,manifest.optBoolean("playlistSyncOwned"),retained)) {
                            check(store.operation("remove",request.put("confirmation","REMOVE DOWNLOAD").put("playlistSyncOnly",true)) == true) {
                                "Download is in use; removal will retry after playback"
                            }
                        }
                    } } finally { store.close(); schedule(context,true) }
                    entries.remove(removed); value.put("selections",JSONArray(entries));save(context,value)
                    if(states(context).isEmpty()) cancel(context)
                }
            }
            else -> throw IllegalArgumentException()
        }
        val unmetered = UnmeteredDownloads.status(context).getBoolean("unmetered")
        JSONObject().put("selections",JSONArray(selections(value).map { item ->
            PlaylistPass.counts(item, JSONObject()).put("kind",item.getString("kind")).put("id",item.getString("id")).put("title",item.optString("title"))
                .put("surface",surface(item)).put("paused",item.optBoolean("paused")).put("height",item.optInt("height",1080))
                .put("audioOnly",item.optBoolean("audioOnly"))
                .put("status",if(item.optBoolean("paused")) "paused" else if(item.optString("status")=="removing") "removing" else if(!unmetered && PlaylistPass.pending(item)) "waiting-unmetered" else item.optString("status","queued"))
        }))
    }
    fun states(context: Context): List<JSONObject> = synchronized(lock) {
        val profile = grant(context).getString("profileId")
        NativeSecurity.prefs(context).all.keys.filter { it.startsWith(PREFIX) }.take(100).mapNotNull { name ->
            try {
                val encoded = NativeSecurity.prefs(context).getString(name,null) ?: return@mapNotNull null
                val value = decode(encoded, name)
                value.takeIf { it.getString("profileId")==profile && selections(it).isNotEmpty() }
            } catch(_:Exception) { null }
        }
    }
    fun active(context: Context, state: JSONObject, item: JSONObject): Boolean = synchronized(lock) {
        if(NativeSecurity.localOwner(context)?.optString("profileId") != state.getString("profileId") || !NativeSecurity.prefs(context).getBoolean("media-enabled",true)) return@synchronized false
        selections(read(context,state.getString("profileId"),state.getString("deviceId"))).any { it.optString("generation")==item.getString("generation") && it.optString("status")!="removing" && !it.optBoolean("paused") }
    }
    fun claim(context: Context, state: JSONObject, item: JSONObject, manifest: JSONObject, store: ManagedMediaStore): JSONObject = synchronized(lock) {
        if(!active(context,state,item)) throw java.io.InterruptedIOException()
        val owner=owner(context, item); val device=state.getString("deviceId")
        val audioOnly = item.optBoolean("audioOnly")
        require(manifest.optBoolean("audioOnly") == audioOnly)
        val suffix = if (audioOnly) "|audio" else ""
        val mediaKey="$owner|$device|${manifest.getString("mediaId")}|${manifest.getString("formatId")}|${manifest.getString("revision")}$suffix"
        val request=JSONObject().put("profileId",owner).put("deviceId",device).put("key",mediaKey).put("surface",surface(item))
        val value=read(context,state.getString("profileId"),device)
        val selected=selections(value).first { it.getString("generation")==item.getString("generation") }
        val keys=selected.getJSONArray("keys"); require(keys.length()<=10000)
        // Record the claim before writing any partial media, so removal can find it.
        if((0 until keys.length()).none { keys.getString(it)==mediaKey }) { require(keys.length()<10000); keys.put(mediaKey); save(context,value) }
        val existing = store.operation("get", request) as? JSONObject
        if (existing != null) manifest.put("chunkSize", existing.getLong("chunkSize"))
        store.operation("begin",request.put("manifest",manifest.put("playlistSync",true).put("destinationRoute",surface(item))))
        request
    }
    /** Incomplete pairs are journaled before transfer so Downloads can resume them after a restart. */
    fun pair(context: Context, state: JSONObject, item: JSONObject, descriptor: JSONObject, requests: List<JSONObject>): JSONObject = synchronized(lock) {
        require(surface(item) == "video" && !item.optBoolean("audioOnly") && requests.size == 2)
        if(!active(context,state,item)) throw java.io.InterruptedIOException()
        val device=state.getString("deviceId"); val owner=owner(context,item)
        val result=JSONObject(descriptor.toString()).put("videoKey",requests[0].getString("key")).put("audioKey",requests[1].getString("key"))
        result.put("key","$owner|$device|pair|${result.getString("mediaId")}|${result.getString("videoFormatId")}:${result.getString("audioFormatId")}|${result.getString("revision")}")
        val value=read(context,state.getString("profileId"),device)
        val selected=selections(value).first { it.getString("generation")==item.getString("generation") }
        val old=selected.optJSONArray("pairs") ?: JSONArray()
        val pending=(0 until old.length()).map(old::getJSONObject).filterNot { it.getString("key")==result.getString("key") }
        require(pending.size < 100)
        selected.put("pairs",JSONArray(pending+result));save(context,value)
        result
    }
    fun pairComplete(context: Context, state: JSONObject, item: JSONObject, key: String) = synchronized(lock) {
        if(!active(context,state,item)) return@synchronized
        val value=read(context,state.getString("profileId"),state.getString("deviceId"))
        val selected=selections(value).first { it.getString("generation")==item.getString("generation") }
        val pending=selected.optJSONArray("pairs") ?: return@synchronized
        selected.put("pairs",JSONArray((0 until pending.length()).map(pending::getJSONObject).filterNot { it.getString("key")==key }));save(context,value)
    }
    fun pendingPairs(context: Context, profile: String, device: String): List<JSONObject> = synchronized(lock) {
        require(grant(context).getString("profileId")==profile)
        selections(read(context,profile,device)).filter { surface(it)=="video" }.flatMap { item ->
            val pairs=item.optJSONArray("pairs") ?: JSONArray(); (0 until pairs.length()).map { JSONObject(pairs.getJSONObject(it).toString()) }
        }.distinctBy { it.getString("key") }
    }
    /** Apply the requested state to every plan holding this download. */
    fun setPausedForKeys(context: Context, profile: String, device: String, surface: String, keys: Set<String>, paused: Boolean): Boolean = synchronized(lock) {
        require(grant(context).getString("profileId")==profile && surface in setOf("music","video"))
        val value=read(context,profile,device)
        val matching=selections(value).filter { entry ->
            this.surface(entry)==surface && entry.optString("status")!="removing" && entry.getJSONArray("keys").let { held ->
                (0 until held.length()).any { held.getString(it) in keys }
            }
        }
        if(matching.isEmpty()) return@synchronized false
        matching.forEach { pause(it, paused, retry = !paused && !it.optBoolean("paused")) }
        save(context,value);cancel(context);schedule(context,true);ManagedMediaStore.jobChanged()
        true
    }
    internal enum class ClaimStatus { Incomplete, Failed, Paused, WaitingForUnmetered, Queued }

    internal fun claimStatuses(context: Context, profile: String, device: String, surface: String): Map<String, ClaimStatus> = synchronized(lock) {
        require(grant(context).getString("profileId")==profile && surface in setOf("music","video"))
        val result = mutableMapOf<String, ClaimStatus>()
        val unmetered = UnmeteredDownloads.status(context).getBoolean("unmetered")
        for(entry in selections(read(context,profile,device))) {
            if(this.surface(entry)!=surface || entry.optString("status")=="removing") continue
            val status = when {
                entry.optBoolean("paused") -> ClaimStatus.Paused
                entry.optString("status") in setOf("paused","partial","unavailable","limit-reached") -> ClaimStatus.Failed
                entry.optString("status", "queued") !in setOf("queued", "syncing", "retrying") -> ClaimStatus.Incomplete
                !unmetered -> ClaimStatus.WaitingForUnmetered
                else -> ClaimStatus.Queued
            }
            val keys=entry.getJSONArray("keys")
            for(index in 0 until keys.length()) {
                val key=keys.getString(index)
                result[key] = maxOf(result[key] ?: ClaimStatus.Incomplete, status)
            }
        }
        result
    }
    /** A complete replacement authorizes releasing only this plan's older
     * representations of the same media. Membership refresh alone cannot do so. */
    fun reconcileMedia(context: Context, state: JSONObject, item: JSONObject, media: String, keepKeys: Set<String>, store: ManagedMediaStore,
        stillActive: () -> Boolean) = synchronized(lock) {
        require(keepKeys.size in 1..2 && media.matches(Regex("[A-Za-z0-9_-]{11}")))
        if(!stillActive() || !active(context,state,item)) throw java.io.InterruptedIOException()
        val request=JSONObject().put("profileId",owner(context,item)).put("deviceId",state.getString("deviceId"))
        for(key in keepKeys) {
            val replacement=store.operation("get",JSONObject(request.toString()).put("key",key)) as? JSONObject
                ?: throw IllegalArgumentException("Replacement download is unavailable")
            require(replacement.optString("state")=="complete" && replacement.optString("mediaId")==media && replacement.optString("contentIntegrity").isNotEmpty())
        }
        val value=read(context,state.getString("profileId"),state.getString("deviceId"))
        val selected=selections(value).first { it.getString("generation")==item.getString("generation") }
        val held=selected.getJSONArray("keys");val retained=(0 until held.length()).map(held::getString).toMutableSet()
        require(retained.containsAll(keepKeys))
        val others=selections(value).filter { it !== selected }.flatMap { entry ->
            val keys=entry.getJSONArray("keys");(0 until keys.length()).map(keys::getString)
        }.toSet()
        val prefix = "${request.getString("profileId")}|${state.getString("deviceId")}|$media|"
        val obsolete=retained.filter { key -> key !in keepKeys && key.startsWith(prefix) &&
            (store.operation("get",JSONObject(request.toString()).put("key",key)) as? JSONObject)?.optString("mediaId")==media }.toSet()
        if(obsolete.isEmpty()) return@synchronized
        if(!stillActive()) throw java.io.InterruptedIOException()
        if(!store.releasePlaylistFiles(request,media,obsolete-others)) return@synchronized
        retained.removeAll(obsolete)
        selected.put("keys",JSONArray(retained.toList()))
        val pending=selected.optJSONArray("pairs") ?: JSONArray()
        selected.put("pairs",JSONArray((0 until pending.length()).map(pending::getJSONObject).filter {
            it.getString("videoKey") in retained && it.getString("audioKey") in retained
        }))
        save(context,value)
    }
    /** Only a complete bounded membership snapshot can release obsolete claims. */
    fun reconcileLiked(context: Context, state: JSONObject, item: JSONObject, mediaIds: Set<String>, store: ManagedMediaStore,
        stillActive: () -> Boolean) = reconcile(context,state,item,mediaIds,store,stillActive)
    fun reconcile(context: Context, state: JSONObject, item: JSONObject, mediaIds: Set<String>, store: ManagedMediaStore,
        stillActive: () -> Boolean) = synchronized(lock) {
        require(mediaIds.size <= 5000 && mediaIds.all { it.matches(Regex("[A-Za-z0-9_-]{11}")) })
        if (!stillActive() || !active(context, state, item)) throw java.io.InterruptedIOException()
        val value = read(context, state.getString("profileId"), state.getString("deviceId"))
        val selected = selections(value).first { it.getString("generation") == item.getString("generation") }
        val others = selections(value).filter { it !== selected }.flatMap { entry ->
            val keys = entry.getJSONArray("keys"); (0 until keys.length()).map(keys::getString)
        }.toSet()
        val currentKeys = selected.getJSONArray("keys")
        val retained = (0 until currentKeys.length()).map(currentKeys::getString).toMutableList()
        try {
            for (mediaKey in retained.toList()) {
                if (!stillActive()) throw java.io.InterruptedIOException()
                val args = JSONObject().put("profileId", owner(context,item))
                    .put("deviceId", state.getString("deviceId")).put("key", mediaKey)
                val manifest = store.operation("get", args) as? JSONObject
                if (manifest?.optString("mediaId") in mediaIds) continue
                if (mediaKey in others || manifest == null || !manifest.optBoolean("playlistSyncOwned") ||
                    store.operation("remove", args.put("confirmation", "REMOVE DOWNLOAD").put("playlistSyncOnly", true)) == true) {
                    retained.remove(mediaKey)
                }
            }
        } finally {
            selected.put("keys", JSONArray(retained))
            val pending=selected.optJSONArray("pairs") ?: JSONArray()
            selected.put("pairs",JSONArray((0 until pending.length()).map(pending::getJSONObject).filter { it.optString("mediaId") in mediaIds }))
            save(context, value)
        }
    }
    // Explicit deletion of an owned copy invalidates its verification even
    // between batches. Keep ownership and unrelated successful members intact.
    internal fun copyRemoved(context: Context, profile: String, device: String, keys: Set<String>, media: String) = synchronized(lock) {
        if (!NativeSecurity.isLocalOwner(context,profile)) return@synchronized
        val value = read(context,profile,device)
        var changed = false
        for (plan in selections(value)) {
            val held = plan.getJSONArray("keys")
            if (plan.optString("status") == "removing" || (0 until held.length()).none { held.getString(it) in keys }) continue
            val index = plan.optString("members").chunked(11).indexOf(media)
            if (index < 0) continue
            val results = plan.getString("outcomes").toCharArray()
            results[index] = '3'
            plan.put("outcomes",String(results)).put("generation",java.util.UUID.randomUUID().toString())
            if (plan.optBoolean("paused")) plan.put("beforePause","partial")
            else plan.put("status","partial")
            changed = true
        }
        if (changed) {
            save(context,value)
            ManagedMediaStore.jobChanged()
        }
    }

    private fun pause(item: JSONObject, paused: Boolean, retry: Boolean) {
        item.put("paused",paused)
        if (paused) {
            if (item.optString("status") != "paused") item.put("beforePause",item.optString("status"))
            item.put("generation",java.util.UUID.randomUUID().toString()).put("status","paused")
        } else {
            val previous = item.remove("beforePause") ?: item.optString("status")
            PlaylistPass.resume(item,retry || previous in listOf("ready","partial","unavailable","limit-reached"))
        }
    }

    /** Replace only the progress fields. Claims and pair journals can have changed
     * during transfer. A pause, removal or format change invalidates this writer. */
    internal fun checkpoint(context: Context, state: JSONObject, item: JSONObject, edit: (JSONObject) -> Unit): Boolean = synchronized(lock) {
        val profile = state.getString("profileId")
        if (!NativeSecurity.isLocalOwner(context,profile) || !NativeSecurity.prefs(context).getBoolean("media-enabled",true))
            return@synchronized false
        val value = read(context,profile,state.getString("deviceId"))
        val selected = selections(value).firstOrNull { it.getString("generation")==item.getString("generation") &&
            !it.optBoolean("paused") && it.optString("status")!="removing" } ?: return@synchronized false
        val oldStatus = selected.optString("status")
        edit(selected)
        save(context,value)
        for (field in item.keys().asSequence().toList()) if (!selected.has(field)) item.remove(field)
        for (field in selected.keys()) item.put(field,selected.get(field))
        if (oldStatus != selected.optString("status")) ManagedMediaStore.jobChanged()
        true
    }

    internal fun refresh(context: Context, periodic: Boolean) = synchronized(lock) {
        for (value in states(context)) {
            val eligible = selections(value).filter { !it.optBoolean("paused") && it.optString("status")!="removing" &&
                (if (periodic) !PlaylistPass.pending(it) else it.getString("kind") == "liked") }
            if (eligible.isNotEmpty()) {
                eligible.forEach(PlaylistPass::reset)
                save(context,value)
            }
        }
        if (!periodic) schedule(context,true)
    }

    fun schedule(context: Context, immediate: Boolean = false, continuation: Boolean = false) {
        val manager=context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
        if(NativeSecurity.localOwner(context)==null || !NativeSecurity.prefs(context).getBoolean("media-enabled",true)) return
        val plans = states(context).flatMap(::selections)
        if (plans.isEmpty()) return
        if(manager.getPendingJob(7314)==null) manager.schedule(JobInfo.Builder(7314,ComponentName(context,PlaylistDownloadWorker::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).apply { if(android.os.Build.VERSION.SDK_INT>=26) setRequiresBatteryNotLow(true) }.setPeriodic(6*60*60*1000L).setPersisted(true).build())
        if ((immediate || plans.any(PlaylistPass::pending)) && (continuation || manager.getPendingJob(7315)==null)) manager.schedule(JobInfo.Builder(7315,ComponentName(context,PlaylistDownloadWorker::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).apply { if(android.os.Build.VERSION.SDK_INT>=26) setRequiresBatteryNotLow(true) }.setMinimumLatency(if(continuation) 30000 else 0).setPersisted(true).build())
    }
    fun cancel(context: Context) { (context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler).apply { cancel(7314);cancel(7315) } }
}
