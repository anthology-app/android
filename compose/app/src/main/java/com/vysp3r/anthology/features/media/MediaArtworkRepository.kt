package com.vysp3r.anthology.features.media

import com.vysp3r.anthology.MediaMemoryBudget
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.vysp3r.anthology.LegacyMediaKeys
import com.vysp3r.anthology.ManagedMediaStore
import com.vysp3r.anthology.MusicArtwork
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.OfflineUnlock
import com.vysp3r.anthology.PublicArtwork
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.security.LegacyStorageMigration
import org.json.JSONArray
import org.json.JSONObject

/** One composition owner; no jobs, Activity or decoded artwork enter navigation memory. */
internal class MediaArtworkRepository(context: Context, private val profile: String,
    private val api: NativeApiClient, private val offline: Boolean,
    private val artworkEpoch: () -> Long = { LegacyStorageMigration.artworkEpoch() },
    private val storeFactory: (() -> ManagedMediaStore)? = null) : AutoCloseable {
    private val app = context.applicationContext
    private val generation = api.generation
    private val lock = Any()
    private val storeLock = Any()
    @Volatile private var closed = false
    private var store: ManagedMediaStore? = null
    private var epoch = artworkEpoch()
    private data class Cover(val bitmap: Bitmap, val savedAt: Long, val sealedCollection: Boolean = false)
    private val memory = ArtworkMemoryCache<Cover>(MediaMemoryBudget.forDevice(app).artworkBytes)
    // Equal keys serialize and recheck the cache; at most two requests run concurrently.
    private val lanes = arrayOf(Mutex(), Mutex())
    private fun active() = !closed && api.generation == generation &&
        NativeSecurity.isLocalOwner(app, profile)
    private fun current(expectedEpoch: Long) = active() && artworkEpoch() == expectedEpoch
    private fun synchronizeEpoch(): Long = synchronized(lock) {
        val next = artworkEpoch()
        if (epoch != next) { memory.clear(); epoch = next }
        epoch
    }
    private fun cached(key: String, expectedEpoch: Long): Cover? {
        if (!current(expectedEpoch)) return null
        val cover = synchronized(lock) { memory.get(key) } ?: return null
        // Sealed collection covers retain the same independent offline-unlock gate as disk reads.
        if (cover.sealedCollection && OfflineUnlock.restore(app)?.optString("profileId") != profile) return null
        return cover.takeIf { current(expectedEpoch) }
    }
    private fun remember(key: String, cover: Cover, expectedEpoch: Long) = synchronized(lock) {
        if (current(expectedEpoch)) memory.put(key, cover, cover.bitmap.allocationByteCount.toLong())
    }
    private fun <T> withStore(expectedEpoch: Long, action: (ManagedMediaStore) -> T): T? = synchronized(storeLock) {
        if (!current(expectedEpoch)) return null
        action(store ?: (storeFactory?.invoke() ?: ManagedMediaStore(app)).also { store = it })
    }
    private fun fresh(cover: Cover) = offline || System.currentTimeMillis() - cover.savedAt in 0 until 6 * 60 * 60 * 1000L

    suspend fun load(item: MediaEntry, surface: String, preview: (Bitmap) -> Unit): Bitmap? {
        require(surface in setOf("music", "video"))
        val expectedEpoch = synchronizeEpoch()
        if (!current(expectedEpoch)) return null
        val device = NativeSecurity.prefs(app).getString(
            if (surface == "music") LegacyMediaKeys.MUSIC_DEVICE_ID else LegacyMediaKeys.VIDEOS_DEVICE_ID, null)
        val videoDownload = item.source.optString("manifestKey").takeIf { surface == "video" && item.available && it.isNotBlank() }
        val key = listOf(surface, item.type, item.id, item.playable.toString(), item.source.optString("artwork"),
            item.source.optBoolean("localPlaylist").toString(), device.orEmpty(), videoDownload.orEmpty()).joinToString("\u0000")
        return lanes[(key.hashCode() and Int.MAX_VALUE) % lanes.size].withLock {
            currentCoroutineContext().ensureActive()
            if (!current(expectedEpoch)) return@withLock null
            val cached = withContext(Dispatchers.IO) { cached(key, expectedEpoch) }
            if (cached != null && current(expectedEpoch)) {
                preview(cached.bitmap)
                if (fresh(cached)) return@withLock cached.bitmap
            }
            val collection = if (surface == "music" && item.type in setOf("album", "playlist")) CollectionArtworkCache(app, profile) else null
            if (cached == null && collection != null) {
                val saved = withContext(Dispatchers.IO) { optional { collection.read(item) } }
                if (saved != null && current(expectedEpoch)) {
                    val cover = Cover(saved.bitmap, saved.savedAt, sealedCollection = true)
                    remember(key, cover, expectedEpoch); preview(cover.bitmap)
                    if (fresh(cover)) return@withLock cover.bitmap
                }
            }
            val song = surface == "music" && musicArtworkType(item.type, item.playable) == "song"
            if ((song || videoDownload != null) && device != null && cached == null) {
                val local = withContext(Dispatchers.IO) { optional {
                    withStore(expectedEpoch) { store ->
                        if (videoDownload != null) store.videoArtwork(profile, device, videoDownload, item.id)
                        else store.musicArtwork(profile, device, item.id)
                    }?.let { bytes ->
                        try { MusicArtwork.decode(bytes) } finally { bytes.fill(0) }
                    }
                } }
                if (local != null && current(expectedEpoch)) {
                    remember(key, Cover(local, System.currentTimeMillis()), expectedEpoch)
                    return@withLock local
                }
            }
            if (!current(expectedEpoch) || (offline && videoDownload == null)) return@withLock null
            val targets = if (song && device != null) withContext(Dispatchers.IO) {
                withStore(expectedEpoch) { it.musicArtworkTargets(profile, device, item.id) }.orEmpty()
            } else emptyMap()
            val videoTarget = if (videoDownload != null && device != null) withContext(Dispatchers.IO) {
                optional { withStore(expectedEpoch) { it.videoArtworkTarget(profile, device, videoDownload, item.id) } }
            } else null
            val originalAddress = item.source.optString("artwork")
            val videoFallback = videoDownload?.let { PublicArtwork.videoThumbnail(item.id) }
            val bytes = if (offline || item.source.has("manifestKey")) {
                // A download from an earlier build can adopt its existing cached thumbnail.
                withContext(Dispatchers.IO) { optional {
                    api.cachedMediaArtwork(originalAddress) ?: videoFallback?.let(api::cachedMediaArtwork)
                } }
            } else loadArtworkWithRecovery(originalAddress.ifBlank { videoFallback.orEmpty() }, fresh = {
                val artworkItem = if (surface == "music" && item.source.optBoolean("localPlaylist")) {
                    val page = api.post(surface, JSONObject().put("action", "playlist-items").put("playlistId", item.id))
                    MediaDocuments.page(page).firstOrNull { it.playable }
                } else item
                val artworkType = artworkItem?.let { musicArtworkType(it.type, it.playable) }
                val response = when {
                    surface == "video" && item.playable -> api.post(surface, JSONObject().put("action", "thumbnails").put("mediaIds", JSONArray().put(item.id)))
                    surface == "video" && item.type == "channel" -> api.post(surface, JSONObject().put("action", "channel-artwork").put("channelIds", JSONArray().put(item.id)))
                    surface == "music" && artworkType != null -> api.post(surface, JSONObject().put("action", "artwork")
                        .put("items", JSONArray().put(JSONObject().put("type", artworkType).put("id", artworkItem?.id))))
                    else -> null
                }
                MediaDocuments.objects(response?.optJSONArray("artwork")).firstOrNull { it.optString("id") == artworkItem?.id }?.optString("artwork").orEmpty()
            }, load = { api.mediaArtwork(it, surface) })
            bytes ?: return@withLock null
            val bitmap = try { withContext(Dispatchers.IO) {
                if (!current(expectedEpoch)) return@withContext null
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                require(bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096 && bounds.outWidth.toLong() * bounds.outHeight <= 16_777_216)
                val options = BitmapFactory.Options().apply {
                    inSampleSize = 1
                    while (bounds.outWidth / inSampleSize > 256 || bounds.outHeight / inSampleSize > 256) inSampleSize *= 2
                }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.also { decoded ->
                    currentCoroutineContext().ensureActive()
                    if (song && device != null) optional { withStore(expectedEpoch) {
                        it.saveMusicArtwork(profile, device, targets, decoded) { current(expectedEpoch) }
                    } }
                    if (videoDownload != null && device != null && videoTarget != null) optional { withStore(expectedEpoch) {
                        it.saveVideoArtwork(profile, device, videoDownload, item.id, videoTarget, decoded) { current(expectedEpoch) }
                    } }
                    if (collection != null) optional { collection.write(item, decoded, expectedEpoch) { current(expectedEpoch) } }
                }
            } } finally { bytes.fill(0) }
            currentCoroutineContext().ensureActive()
            if (bitmap != null && current(expectedEpoch)) {
                remember(key, Cover(bitmap, System.currentTimeMillis()), expectedEpoch)
                bitmap
            } else null
        }
    }
    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            memory.clear()
        }
        CoroutineScope(Dispatchers.IO).launch {
            synchronized(storeLock) {
                try { runCatching { store?.close() } } finally { store = null }
            }
        }
    }
    private inline fun <T> optional(action: () -> T): T? = try { action() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
}
