package com.vysp3r.anthology.features.settings

import com.vysp3r.anthology.LegacyMediaKeys

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.vysp3r.anthology.ManagedMediaStore
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.features.media.MediaDownloads
import com.vysp3r.anthology.features.media.MediaEntry
import com.vysp3r.anthology.features.media.clearCommunityPresentationCaches
import com.vysp3r.anthology.security.LegacyStorageMigration
import org.json.JSONArray
import org.json.JSONObject

internal data class DownloadUsage(val bytes: Long, val complete: Int, val partial: Int)
internal data class OfflineStorageSnapshot(
    val apps: JSONObject?, val music: JSONObject?, val downloads: Map<String, DownloadUsage?>,
    val browsingArtworkBytes: Long?
) {
    val appBytes: Long? get() = apps?.getJSONObject("usage")?.let { usage ->
        usage.keys().asSequence().filter { it in setOf("music", "music-artwork", "video", "videos") }.sumOf { usage.getJSONObject(it).getLong("bytes") }
    }
    val offlineArtworkBytes: Long? get() = apps?.getJSONObject("usage")?.optJSONObject("music-artwork")?.optLong("bytes")
        ?: if (apps != null) 0L else null
    val totalBytes: Long? get() = if (appBytes == null || music == null || browsingArtworkBytes == null || downloads.values.any { it == null }) null
        else appBytes!! + browsingArtworkBytes + music.getLong("storedBytes") + downloads.values.sumOf { it!!.bytes }
}

/** Reads only the current local profile and existing device identities, never creates new identities. */
internal class OfflineStorage(private val context: Context, private val profileId: String) {
    private fun <T> withMedia(block: (ManagedMediaStore) -> T): T = ManagedMediaStore(context).use(block)
    private fun device(route: String) = NativeSecurity.prefs(context)
        .getString(if (route == "music") LegacyMediaKeys.MUSIC_DEVICE_ID else LegacyMediaKeys.VIDEOS_DEVICE_ID, null)
        ?: error("Reopen your local library to prepare downloads.")
    private fun args(route: String): JSONObject {
        val owner = NativeSecurity.localOwner(context) ?: error("Local access is locked")
        check(owner.getString("profileId") == profileId)
        return JSONObject().put("profileId", owner.getString(if (route == "music") "musicOwner" else "videoOwner"))
            .put("deviceId", device(route))
    }
    private fun downloads(route: String): MediaDownloads {
        args(route)
        return MediaDownloads(context, profileId, device(route), route)
    }
    private fun <T> available(read: () -> T): T? = try { read() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }

    suspend fun load(): OfflineStorageSnapshot = withContext(Dispatchers.IO) {
        val apps = available { LegacyStorageMigration(context).use { it.cacheStatus(profileId) } }
        val artwork = available {
            check(NativeSecurity.localOwner(context)?.optString("profileId") == profileId)
            context.cacheDir.resolve("public-artwork").listFiles().orEmpty().filter { it.isFile }.sumOf { it.length() }
        }
        val music = available { withMedia { it.operation("musicCache", args("music")) as JSONObject } }
        val usage = listOf("music", "video").associateWith { route -> available {
            val records = withMedia { it.operation("list", args(route)) as JSONArray }
            val saved = (0 until records.length()).map { records.getJSONObject(it) }.filterNot { it.optBoolean("automaticCache") }
            // Count media once, but count bytes for every representation (including both DASH tracks).
            val items = saved.groupBy { it.getString("mediaId") }.values
            DownloadUsage(saved.sumOf { it.getLong("storedBytes") },
                items.count { group -> group.all { it.getString("state") == "complete" } },
                items.count { group -> group.any { it.getString("state") != "complete" } })
        } }
        OfflineStorageSnapshot(apps, music, usage, artwork)
    }
    suspend fun list(route: String, cached: Boolean = false): List<MediaEntry> {
        val downloads = downloads(route)
        val items = downloads.list(cached = cached, deduplicate = false)
            .filterNot { it.source.optBoolean("componentOnly") }
        val states = try { downloads.downloadJobStates(items.filterNot { it.available }) }
            catch(cancelled: CancellationException) { throw cancelled }
            catch(_:Exception) { emptyMap() }
        return items.map { item -> item.copy(source = JSONObject(item.source.toString()).put("downloadState",
            downloadState(item.available,states[item.source.getString("manifestKey")].orEmpty()))) }
    }
    suspend fun remove(route: String, item: MediaEntry) = downloads(route).remove(item)
    suspend fun pause(route: String, item: MediaEntry) = downloads(route).pause(item)
    suspend fun resume(route: String, item: MediaEntry) = downloads(route).resume(item)
    suspend fun clearApp(app: String) = withContext(Dispatchers.IO) {
        LegacyStorageMigration(context).use { it.clearCache(profileId, app) }
    }
    suspend fun clearBrowsingArtwork() {
        withContext(Dispatchers.IO) {
            check(NativeSecurity.localOwner(context)?.optString("profileId") == profileId)
            NativeApiClient.clearArtworkCache(context)
        }
        clearCommunityPresentationCaches()
    }
    suspend fun clearMusic(): JSONObject = withContext(Dispatchers.IO) {
        withMedia { it.operation("musicCache", args("music").put("clear", true).put("confirmation", "CLEAR SONG CACHE")) as JSONObject }
    }
    suspend fun limit(app: String, mb: Long) = withContext(Dispatchers.IO) {
        if (app == "music") withMedia { it.operation("musicCache", args("music").put("limitMB", mb)) }

    }
}

/** A partial manifest alone never establishes that a background transfer is running. */
internal fun downloadState(complete: Boolean, jobs: List<String>): String = when {
    complete -> "Ready offline"
    "downloading" in jobs -> "Downloading"
    "queued" in jobs -> "Queued"
    "waiting-unmetered" in jobs -> "Waiting for unmetered network"
    jobs.any { it in setOf("cancelled", "paused") } -> "Paused"
    "suspended" in jobs -> "Retry when connected"
    "failed" in jobs -> "Failed"
    else -> "Incomplete"
}
