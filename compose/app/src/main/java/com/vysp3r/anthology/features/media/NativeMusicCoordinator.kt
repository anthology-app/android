package com.vysp3r.anthology.features.media

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.vysp3r.anthology.MusicPlaybackService
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.PlaybackPreferences
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.local.LocalLibrary
import java.lang.ref.WeakReference
import org.json.JSONArray
import org.json.JSONObject

/** Native callback only: no hidden WebView, second player/queue or polling service. */
object NativeMusicCoordinator {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableSnapshot = MutableStateFlow<JSONObject?>(null)
    val snapshot = mutableSnapshot.asStateFlow()
    private var owner = ""
    private var refill: Job? = null
    private var requested: MusicPlaybackService.AutoplaySelection? = null
    private var playback: WeakReference<MusicPlaybackService>? = null
    private var filled: MusicPlaybackService.AutoplaySelection? = null
    private var applyingRefill = false
    private var runOrigin = ""
    private val recent = linkedMapOf<String, MediaEntry>()
    private val runSongs = linkedMapOf<String, MediaEntry>()
    private val relatedResults = linkedMapOf<String, Pair<Long, List<MediaEntry>>>()
    private var observer: ((JSONObject) -> Unit)? = null
    private var epoch = 0L
    private var autoplay = false
    private var lastSaved = 0L
    private var savedIdentity = ""
    private var savedPosition = -1.0
    private var savedQueue: JSONArray? = null
    private val queueWriter = Dispatchers.IO.limitedParallelism(1)
    private var queueWrite: Job? = null
    fun attach(context: Context, profileId: String, api: NativeApiClient) {
        if (owner == profileId && observer != null) return
        detach()
        owner = profileId
        autoplay = PlaybackPreferences.musicAutoplay(context, profileId)
        val generation = epoch
        val listener: (JSONObject) -> Unit = listener@ { value ->
            if (generation != epoch || value.optString("profileId") != owner) return@listener
            mutableSnapshot.value = value
            // The service replaces the published queue whenever its contents change.
            val queue = value.optJSONArray("items") ?: return@listener
            val index = value.optInt("index", -1)
            val identity = "${value.optString("state")}:$index:${value.optString("repeat")}"
            val now = android.os.SystemClock.elapsedRealtime()
            val capturedPaused = LocalLibrary.playbackHistoryPaused(context, profileId)
            val position = value.optDouble("position", 0.0)
            if (queue.length() > 0 && com.vysp3r.anthology.MusicBatteryPolicy.saveQueue(
                    queue !== savedQueue || identity != savedIdentity, position != savedPosition, value.optBoolean("playWhenReady"), now - lastSaved)) {
                lastSaved = now; savedIdentity = identity; savedPosition = position; savedQueue = queue
                queueWrite?.cancel()
                queueWrite = scope.launch(queueWriter) {
                    val normalized = JSONObject().put("index", index).put("position", position)
                        .put("items", queue)
                    runCatching { com.vysp3r.anthology.security.MediaPreferencesMigration.saveQueue(context, profileId, "music", normalized, positionCapturedWhilePaused = capturedPaused) }
                }
            }
            val service = MusicPlaybackService.instance ?: return@listener
            if (playback?.get() !== service) {
                resetRefill()
                playback = WeakReference(service)
            }
            val track = queue.optJSONObject(index)
            val playing = track?.takeIf { value.optString("state") == "playing" }?.let(MediaDocuments::entry)
            if (playing != null) rememberSong(recent, playing)
            refillAutoplay(context, profileId, api, service)
        }
        observer = listener
        MusicPlaybackService.nativeObserver = listener
        MusicPlaybackService.instance?.snapshot()?.let(listener)
    }

    private fun refillAutoplay(context: Context, profileId: String, api: NativeApiClient, service: MusicPlaybackService) {
        val selection = if (autoplay) service.autoplaySelection() else null
        if (selection == null) {
            cancelRefill()
            return
        }
        val track = selection.queue.getJSONObject(selection.index)
        val current = MediaDocuments.entry(track) ?: return
        val origin = MusicAutoplay.origin(track)
        if (runOrigin != origin) {
            runOrigin = origin
            runSongs.clear()
            relatedResults.clear()
        }
        rememberSong(runSongs, current)
        if (applyingRefill || requested == selection || filled == selection) return
        cancelRefill()
        // Most ticks have an explicit successor. Do not copy the entire queue
        // until we actually need candidates for a refill.
        var upcoming = 0
        for (i in selection.index + 1 until selection.queue.length()) {
            val next = selection.queue.getJSONObject(i)
            if (next.getString("id") in selection.unavailable) continue
            if (!MusicAutoplay.suggested(next) || ++upcoming > 2) return
        }
        val tracks = MediaDocuments.objects(selection.queue)
        if (!NativeSecurity.isLocalOwner(context, profileId)) return
        requested = selection
        val capturedApi = api.generation
        val anchor = tracks.firstOrNull { it.optString("queueOccurrence") == origin }?.let(MediaDocuments::entry)
        val known = tracks.takeLast(MusicAutoplay.recentLimit).mapNotNull(MediaDocuments::entry) + recent.values
        val queuedIds = tracks.map { it.getString("id") }
        val run = runSongs.values.toList()
        val recentIds = recent.keys.toSet()
        val repository = MediaRepository(api, "music")
        refill = scope.launch {
            // Wait for the service's publish() call to finish before replacing its queue.
            yield()
            try {
                fun active() = autoplay && owner == profileId && api.generation == capturedApi &&
                    MusicPlaybackService.instance === service && service.autoplaySelection() == selection
                fun prepareReplay(library: JSONObject, candidates: List<MediaEntry>) {
                    if (upcoming != 0 || !active()) return
                    val pool = if (tracks.size >= MusicAutoplay.queueLimit &&
                        tracks.take(selection.index).none(MusicAutoplay::suggested)) emptyList() else candidates
                    val replay = MusicAutoplay.replay(current, pool, recentIds, library, selection.unavailable)
                    service.prepareAutoplay(selection, replay?.let { MusicAutoplay.entry(it, origin) })
                }
                if (upcoming == 0) {
                    val initial = repository.bootstrap()
                    prepareReplay(initial, run + relatedResults[anchor?.id]?.second.orEmpty())
                }
                val currentRelated = related(repository, current)
                if (!active()) return@launch
                val anchorRelated = if (anchor == null || anchor.id == current.id) currentRelated else related(repository, anchor)
                if (!active()) return@launch
                val library = repository.bootstrap()
                if (!active()) return@launch
                val history = musicLibraryItems(library.optJSONObject("library"), "recent").take(100)
                val excluded = (known + history).mapTo(selection.unavailable.toMutableSet()) { it.id }.apply { addAll(queuedIds) }
                val fresh = withContext(Dispatchers.Default) {
                    MusicAutoplay.fresh(currentRelated, anchorRelated, known, library, excluded)
                }
                if (!active()) return@launch
                if (fresh.isNotEmpty()) {
                    applyingRefill = true
                    try {
                        if (service.appendAutoplay(selection, fresh.map { MusicAutoplay.entry(it, origin) })) {
                            filled = service.autoplaySelection()
                            return@launch
                        }
                    } finally {
                        applyingRefill = false
                    }
                }
                prepareReplay(library, currentRelated + anchorRelated + run)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* The selected fallback remains available if the provider fails. */ }
        }
    }

    private suspend fun related(repository: MediaRepository, song: MediaEntry): List<MediaEntry> {
        val now = android.os.SystemClock.elapsedRealtime()
        relatedResults[song.id]?.takeIf { now - it.first < 60_000 }?.let { return it.second }
        return try {
            val results = withTimeoutOrNull(4_000) { MediaDocuments.page(repository.radio(song)).take(50) } ?: return emptyList()
            relatedResults.remove(song.id)
            relatedResults[song.id] = now to results
            if (relatedResults.size > MusicAutoplay.recentLimit) relatedResults.remove(relatedResults.keys.first())
            results
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { emptyList() }
    }

    private fun rememberSong(songs: LinkedHashMap<String, MediaEntry>, song: MediaEntry) {
        if (songs.keys.lastOrNull() == song.id) return
        songs.remove(song.id)
        songs[song.id] = song
        if (songs.size > MusicAutoplay.recentLimit) songs.remove(songs.keys.first())
    }

    private fun cancelRefill() {
        refill?.cancel()
        refill = null
        requested = null
    }

    private fun resetRefill() {
        cancelRefill()
        playback = null
        filled = null
        runOrigin = ""
        runSongs.clear()
        relatedResults.clear()
    }

    fun autoplayEnabled() = autoplay
    fun setAutoplay(context: Context, profileId: String, enabled: Boolean) {
        require(profileId.isNotBlank() && NativeSecurity.localOwner(context)?.optString("profileId") == profileId)
        NativeSecurity.prefs(context).edit().putBoolean("compose-music-autoplay-$profileId", enabled).apply()
        if (owner != profileId) return
        autoplay = enabled
        if (!enabled) {
            resetRefill()
            MusicPlaybackService.instance?.clearAutoplayReplay()
        } else MusicPlaybackService.instance?.snapshot()?.let { observer?.invoke(it) }
    }
    fun detach() {
        epoch++; lastSaved = 0; savedPosition = -1.0; savedIdentity = ""; owner = ""; autoplay = false
        resetRefill()
        recent.clear()
        savedQueue = null
        if (MusicPlaybackService.nativeObserver === observer) MusicPlaybackService.nativeObserver = null
        observer = null; mutableSnapshot.value = null
    }
}
