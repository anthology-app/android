package com.vysp3r.anthology.features.media

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.vysp3r.anthology.ManagedMediaStore
import com.vysp3r.anthology.MediaDownloadJobs
import com.vysp3r.anthology.NativeMediaDownloader
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.PlaylistDownloads
import com.vysp3r.anthology.PlaylistDownloads.ClaimStatus
import org.json.JSONObject

/** Existing database/chunks/jobs retain their original owner and device identity. */
class MediaDownloads(inputContext: Context, private val profileId: String, private val deviceId: String, private val route: String, private val enqueueJob: ((JSONObject) -> Unit)? = null) {
    private val context = inputContext.applicationContext
    private suspend fun <T> withStore(block: (ManagedMediaStore) -> T): T = withContext(Dispatchers.IO) {
        ManagedMediaStore(context).use(block)
    }
    private fun schedule(args: JSONObject) { enqueueJob?.invoke(args) ?: MediaDownloadJobs(context).use { it.enqueue(args) } }
    private fun args(key: String? = null): JSONObject {
        val grant = NativeSecurity.localOwner(context) ?: error("Local access is locked")
        check(grant.optString("profileId") == profileId)
        require(deviceId.matches(Regex("[A-Za-z0-9_.:-]{16,128}"))) { "Existing download identity must be migrated first." }
        return JSONObject().put("profileId", grant.getString(if (route == "music") "musicOwner" else "videoOwner"))
            .put("deviceId", deviceId).apply { key?.let { put("key", it) } }
    }
    suspend fun list(cached: Boolean = false, deduplicate: Boolean = true): List<MediaEntry> = listEntries(cached, deduplicate)
    /** A single authorized manifest read supplies both sections, including duplicate representations. */
    suspend fun musicLibrary(): Pair<List<MediaEntry>, List<MediaEntry>> {
        require(route == "music")
        val (cached, downloaded) = listEntries(cached = null, deduplicate = false).partition { it.source.optBoolean("automaticCache") }
        return cached.distinctBy { it.id } to downloaded.distinctBy { it.id }
    }
    private suspend fun listEntries(cached: Boolean?, deduplicate: Boolean): List<MediaEntry> = withStore { store ->
        reconcilePairs(store)
        val allSingles = MediaDocuments.objects(store.operation("list", args()) as org.json.JSONArray)
            .filter { cached == null || it.optBoolean("automaticCache") == cached }
        val pairs = if (route == "video" && cached == false) MediaDocuments.objects(store.operation("listPairs", args()) as org.json.JSONArray) else emptyList()
        val completePairKeys = pairs.map { it.getString("key") }.toSet()
        val pending = if (route == "video" && cached == false) allPendingPairs().filterNot { it.getString("key") in completePairKeys }.map { pair ->
            val video = store.operation("get", args(pair.getString("videoKey"))) as? JSONObject
            val audio = store.operation("get", args(pair.getString("audioKey"))) as? JSONObject
            JSONObject(pair.toString()).put("state", "partial")
                .put("storedBytes", (video?.optLong("storedBytes") ?: 0) + (audio?.optLong("storedBytes") ?: 0))
                .put("expectedBytes", (video?.optLong("expectedBytes") ?: 0) + (audio?.optLong("expectedBytes") ?: 0))
        } else emptyList()
        val pairedKeys = (pairs + pending).flatMap { listOf(it.optString("videoKey"), it.optString("audioKey")) }.toSet()
        val singles = allSingles.filter { route != "video" || if (deduplicate) !it.optBoolean("dashCapable") else it.getString("key") !in pairedKeys }
        val claims = PlaylistDownloads.claimStatuses(context, profileId, deviceId, route)
        (singles + pairs + pending)

            .mapNotNull { manifest ->
                val metadata = manifest.optJSONObject("metadata") ?: JSONObject()
                val keys = if(manifest.has("videoKey")) listOf(manifest.getString("videoKey"),manifest.getString("audioKey")) else listOf(manifest.getString("key"))
                val planned = keys.filter { it in claims }
                MediaDocuments.entry(JSONObject().put("id", manifest.getString("mediaId")).put("type", if (route == "music") "song" else "video")
                    .put("title", metadata.optString("title", "Saved media")).put("artist", metadata.optString("channel", metadata.optString("artist")))
                    .apply {
                        if (route == "music") {
                            for (field in listOf("artistId", "albumId", "album", "artists")) if (metadata.has(field)) put(field, metadata.get(field))
                        }
                    }
                    .put("durationSeconds", metadata.optDouble("durationSeconds", 0.0).takeIf { it.isFinite() && it > 0 } ?: 0.0)
                    .put("manifestKey", manifest.getString("key")).put("paired", manifest.has("videoKey"))
                    .put("audioOnly", manifest.optBoolean("audioOnly")).put("downloadRoute", route)
                    .put("componentOnly", manifest.optBoolean("dashCapable") && !manifest.has("videoKey"))
                    .put("artwork", metadata.optString("artwork")).put("automaticCache", manifest.optBoolean("automaticCache")).put("complete", manifest.optString("state") == "complete")
                    .put("playlistDownload", planned.isNotEmpty())
                    .put("storedBytes", if (manifest.optString("state") == "complete") manifest.optLong("expectedBytes") else manifest.optLong("storedBytes"))
                    .put("expectedBytes", manifest.optLong("expectedBytes")).put("artworkBytes", manifest.optLong("artworkBytes"))
                    .put("available", manifest.optString("state") == "complete"))
            }.sortedByDescending { it.available }.let { entries -> if (deduplicate) entries.distinctBy { Triple(it.type, it.id, it.source.optBoolean("audioOnly")) } else entries }
    }
    suspend fun enqueue(item: MediaEntry, prepared: JSONObject, audioOnly: Boolean = false) = withStore { store ->
        val formats = MediaDocuments.objects(prepared.optJSONArray("formats")).filter {
            com.vysp3r.anthology.DownloadPreferences.eligible(it, com.vysp3r.anthology.DownloadPreferences.maxVideoHeight(context))
        }
        val candidates = if (route == "music" || audioOnly) formats.filter { it.optBoolean("hasAudio") && !it.optBoolean("hasVideo") }
            else formats.filter { it.optBoolean("hasAudio") && it.optBoolean("hasVideo") }
        if (route == "video" && !audioOnly && candidates.isEmpty()) {
            enqueuePair(store, item, formats)
            return@withStore
        }
        val format = candidates.filter { it.optLong("contentLength") > 0 && it.optString("mimeType").contains("mp4") }
            .maxByOrNull { it.optLong("bitrate") } ?: error("No complete supported representation is available for this download.")
        val base = args()
        val key = listOf(base.getString("profileId"), deviceId, item.id, format.getInt("itag").toString(), format.getString("contentRevision")).joinToString("|") + if (audioOnly) "|audio" else ""
        val existing = store.operation("get", args(key)) as? JSONObject
        val manifest = JSONObject().put("destinationRoute", route).put("audioOnly", audioOnly).put("mediaId", item.id).put("formatId", format.getInt("itag").toString())
            .put("revision", format.getString("contentRevision")).put("kind", if (format.optBoolean("hasVideo")) "video" else "audio")
            .put("mimeType", format.getString("mimeType")).put("codecs", format.optString("codecs"))
            .put("expectedBytes", format.getLong("contentLength")).put("chunkSize", existing?.optLong("chunkSize") ?: (1024 * 1024))
            .put("metadata", JSONObject().put("title", item.title).put("channel", item.artist).put("artwork", item.source.optString("artwork")).put("durationSeconds", item.source.optDouble("durationSeconds", 0.0))
                .apply {
                    if (route == "music") {
                        val navigation = MediaDocuments.musicQueueItem(item)
                        for (field in listOf("artistId", "albumId", "album", "artists")) if (navigation.has(field)) put(field, navigation.get(field))
                    }
                }
                .put("listeningEligible", route == "music" && prepared.optJSONObject("listening")?.optBoolean("eligible") == true))
        store.operation("begin", args(key).put("manifest", manifest))
        schedule(args(key))
    }
    /** Ordinary video selection prefers a readable video copy and skips disconnected or damaged storage. */
    suspend fun readableVideo(mediaId: String, excluded: Set<String> = emptySet()): MediaEntry? {
        require(route == "video")
        val candidates = try { list(deduplicate = false) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { return null }
        val copies = candidates.filter {
            it.id == mediaId && it.source.optString("manifestKey") !in excluded && it.available && !it.source.optBoolean("audioOnly") &&
                !it.source.optBoolean("componentOnly")
        }
        return withContext(Dispatchers.IO) {
            copies.firstOrNull { item ->
                try {
                    openVideo(item, android.net.Uri.parse("glasshaven-local://video/$mediaId")).close()
                    true
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { false }
            }
        }
    }

    fun openVideo(item: MediaEntry, uri: android.net.Uri): android.media.MediaDataSource {
        require(route == "video" && uri.host == "video" && uri.pathSegments.firstOrNull() == item.id)
        return ManagedMediaStore.ownedSource(context) { store ->
            fun verified(key: String): android.media.MediaDataSource {
                val (manifest, source) = store.offline(args(key))
                if (manifest.optString("mediaId") == item.id) return source
                source.close()
                throw java.io.IOException("Saved media does not match the selected item.")
            }
            val key = item.source.getString("manifestKey")
            if (!item.source.optBoolean("paired")) verified(key)
            else {
                val pair = store.operation("getPair", args(key)) as JSONObject
                require(pair.optString("mediaId") == item.id)
                when (uri.lastPathSegment) {
                    "video" -> verified(pair.getString("videoKey"))
                    "audio" -> verified(pair.getString("audioKey"))
                    else -> {
                        verified(pair.getString("videoKey")).close()
                        verified(pair.getString("audioKey")).close()
                        OfflineVideoManifest.source(OfflineVideoManifest.bytes(pair))
                    }
                }
            }
        }
    }
    /** One owned store/job reader supplies a whole storage page without opening a DB per row. */
    suspend fun downloadJobStates(items: List<MediaEntry>): Map<String, List<String>> = withStore { store ->
        args()
        val pending = if(route == "video") allPendingPairs() else emptyList()
        val claims = PlaylistDownloads.claimStatuses(context, profileId, deviceId, route)
        MediaDownloadJobs(context).use { jobs ->
            items.associate { item ->
                val key = item.source.getString("manifestKey")
                val pair = if(item.source.optBoolean("paired"))
                    (store.operation("getPair", args(key)) as? JSONObject) ?: pending.firstOrNull { it.optString("key") == key }
                    else null
                val keys = if(pair != null) listOf(pair.getString("videoKey"),pair.getString("audioKey"))
                    else if(item.source.optBoolean("paired")) emptyList() else listOf(key)
                key to keys.map { held ->
                    val manual = jobs.status(held).optString("state", "unavailable")
                    when {
                        NativeMediaDownloader.isTransferring(held) -> "downloading"
                        manual == "queued" || claims[held] == ClaimStatus.Queued -> "queued"
                        claims[held] == ClaimStatus.WaitingForUnmetered -> "waiting-unmetered"
                        claims[held] == ClaimStatus.Paused -> "paused"
                        claims[held] == ClaimStatus.Failed -> "failed"
                        else -> manual
                    }
                }
            }
        }
    }
    suspend fun isDownloading(item: MediaEntry): Boolean =
        downloadJobStates(listOf(item))[item.source.getString("manifestKey")].orEmpty().any {
            it == "queued" || it == "downloading" || it == "waiting-unmetered"
        }

    suspend fun resume(item: MediaEntry) = withStore { store ->
        val key = item.source.getString("manifestKey")
        val pair = downloadPair(store, item, key)
        val keys = pair?.let { setOf(it.getString("videoKey"), it.getString("audioKey")) } ?: setOf(key)
        if (item.source.optBoolean("playlistDownload") &&
            PlaylistDownloads.setPausedForKeys(context, profileId, deviceId, route, keys, paused = false)) return@withStore
        val requests = keys.map { component ->
            val request = args(component)
            val manifest = store.operation("get", request) as? JSONObject
                ?: error("A saved download stream is unavailable.")
            check(manifest.getString("mediaId") == item.id)
            request.apply { if (pair != null) put("pair", pair) } to (manifest.optString("state") == "complete")
        }
        requests.filterNot { it.second }.forEach { (request, _) -> schedule(request) }
        if (pair != null && requests.all { it.second }) {
            store.operation("completePair", args(key).put("pair", pair))
        }
    }

    private fun downloadPair(store: ManagedMediaStore, item: MediaEntry, key: String): JSONObject? {
        if (!item.source.optBoolean("paired")) return null
        return (store.operation("getPair", args(key)) as? JSONObject)
            ?: allPendingPairs().firstOrNull { it.optString("key") == key }
            ?: error("Download is no longer available")
    }

    suspend fun pause(item: MediaEntry) = withStore { store ->
        args() // Assert the active profile/device owner before touching an existing job.
        val key = item.source.getString("manifestKey")
        val pair = downloadPair(store, item, key)
        val keys = pair?.let { setOf(it.getString("videoKey"), it.getString("audioKey")) } ?: setOf(key)
        PlaylistDownloads.setPausedForKeys(context, profileId, deviceId, route, keys, paused = true)
        MediaDownloadJobs(context).use { jobs -> keys.forEach(jobs::cancel) }
    }
    suspend fun remove(item: MediaEntry) = withStore { store ->
        val key = item.source.getString("manifestKey")
        // A local-only owner cannot authorize new jobs; existing jobs are cancelled when an online grant is available.
        if (item.source.optBoolean("paired")) {
            val pair = (store.operation("getPair", args(key)) as? JSONObject)
                ?: allPendingPairs().firstOrNull { it.optString("key") == key }
                ?: error("Download is no longer available")
            if (NativeSecurity.grant(context)?.optString("profileId") == profileId) {
                MediaDownloadJobs(context).use { jobs -> jobs.cancel(pair.getString("videoKey")); jobs.cancel(pair.getString("audioKey")) }
            }
            PlaylistDownloads.copyRemoved(context,profileId,deviceId,setOf(pair.getString("videoKey"),pair.getString("audioKey")),item.id)
            store.operation("removePair", args(key).put("confirmation", "REMOVE DOWNLOAD"))
            store.operation("remove", args(pair.getString("videoKey")).put("confirmation", "REMOVE DOWNLOAD"))
            store.operation("remove", args(pair.getString("audioKey")).put("confirmation", "REMOVE DOWNLOAD"))
            savePairs(MediaDocuments.objects(pendingPairs()).filterNot { it.optString("key") == key })
        } else {
            if (NativeSecurity.grant(context)?.optString("profileId") == profileId) MediaDownloadJobs(context).use { it.cancel(key) }
            PlaylistDownloads.copyRemoved(context,profileId,deviceId,setOf(key),item.id)
            store.operation("remove", args(key).put("confirmation", "REMOVE DOWNLOAD"))
        }
    }
    private val pairJournalKey = "compose-video-pairs-$profileId-$deviceId"
    private fun pendingPairs(): org.json.JSONArray {
        val saved = NativeSecurity.prefs(context).getString(pairJournalKey, null) ?: return org.json.JSONArray()
        return org.json.JSONArray(String(NativeSecurity.decrypt(android.util.Base64.decode(saved, android.util.Base64.NO_WRAP), pairJournalKey), Charsets.UTF_8))
    }
    private fun allPendingPairs(): List<JSONObject> = (MediaDocuments.objects(pendingPairs()) +
        PlaylistDownloads.pendingPairs(context, profileId, deviceId)).distinctBy { it.getString("key") }
    private fun savePairs(records: List<JSONObject>) {
        require(records.size <= 20)
        val value = android.util.Base64.encodeToString(NativeSecurity.encrypt(org.json.JSONArray(records).toString().toByteArray(), pairJournalKey), android.util.Base64.NO_WRAP)
        check(NativeSecurity.prefs(context).edit().putString(pairJournalKey, value).commit())
    }
    private fun reconcilePairs(store: ManagedMediaStore) {
        if (route != "video") return
        val ownPending = MediaDocuments.objects(pendingPairs())
        val ownKeys = ownPending.map { it.getString("key") }.toSet()
        val pending = allPendingPairs()
        if (pending.isEmpty()) return
        val remaining = mutableListOf<JSONObject>()
        for (pair in pending) {
            val video = store.operation("get", args(pair.getString("videoKey"))) as? JSONObject
            val audio = store.operation("get", args(pair.getString("audioKey"))) as? JSONObject
            if (video?.optString("state") == "complete" && audio?.optString("state") == "complete") {
                store.operation("completePair", args(pair.getString("key")).put("pair", pair))
            } else if (pair.getString("key") in ownKeys) remaining.add(pair)
        }
        if (remaining.size != ownPending.size) savePairs(remaining)
    }
    private fun enqueuePair(store: ManagedMediaStore, item: MediaEntry, formats: List<JSONObject>) {
        reconcilePairs(store)
        val video = formats.filter { it.optBoolean("hasVideo") && !it.optBoolean("hasAudio") && it.optBoolean("dashCapable") && it.optLong("contentLength") > 0 }
            .maxByOrNull { it.optInt("height") } ?: error("No bounded downloadable video stream")
        val audio = formats.filter { it.optBoolean("hasAudio") && !it.optBoolean("hasVideo") && it.optBoolean("dashCapable") && it.optLong("contentLength") > 0 }
            .maxByOrNull { it.optLong("bitrate") } ?: error("No bounded downloadable audio stream")
        val owner = args().getString("profileId")
        fun begin(format: JSONObject, kind: String): String {
            val key = "$owner|$deviceId|${item.id}|${format.getInt("itag")}|${format.getString("contentRevision")}"
            val existing = store.operation("get", args(key)) as? JSONObject
            val manifest = JSONObject().put("destinationRoute", route).put("mediaId", item.id).put("formatId", format.getInt("itag").toString()).put("revision", format.getString("contentRevision"))
                .put("kind", kind).put("mimeType", format.getString("mimeType")).put("codecs", format.getString("codecs"))
                .put("initRange", format.getJSONObject("initRange")).put("indexRange", format.getJSONObject("indexRange")).put("dashCapable", true)
                .put("expectedBytes", format.getLong("contentLength")).put("chunkSize", existing?.optLong("chunkSize") ?: (1024 * 1024))
                .put("metadata", JSONObject().put("title", item.title).put("channel", item.artist).put("artwork", item.source.optString("artwork")).put("durationSeconds", item.source.optDouble("durationSeconds", 86400.0)))
            store.operation("begin", args(key).put("manifest", manifest))
            return key
        }
        val videoKey = begin(video, "video"); val audioKey = begin(audio, "audio")
        val revision = java.security.MessageDigest.getInstance("SHA-256").digest("${video.getString("contentRevision")}:${audio.getString("contentRevision")}".toByteArray()).joinToString("") { "%02x".format(it) }
        val pairKey = "$owner|$deviceId|pair|${item.id}|${video.getInt("itag")}:${audio.getInt("itag")}|$revision"
        val pair = JSONObject().put("key", pairKey).put("mediaId", item.id).put("videoKey", videoKey).put("audioKey", audioKey)
            .put("videoFormatId", video.getInt("itag").toString()).put("audioFormatId", audio.getInt("itag").toString()).put("revision", revision)
            .put("metadata", JSONObject().put("title", item.title).put("channel", item.artist).put("artwork", item.source.optString("artwork")).put("durationSeconds", item.source.optDouble("durationSeconds", 86400.0)))
        val pending = MediaDocuments.objects(pendingPairs()).filterNot { it.optString("key") == pairKey } + pair
        savePairs(pending) // Recorded before either background job is scheduled.
        schedule(args(videoKey).put("pair", pair)); schedule(args(audioKey).put("pair", pair))
    }
    suspend fun keep(item: MediaEntry) = withStore { store ->
        store.operation("keepCached", args(item.source.getString("manifestKey")))
    }
}
