package com.vysp3r.anthology.features.media

import com.vysp3r.anthology.MediaMemoryBudget
import android.content.Context
import android.net.ConnectivityManager
import android.view.GestureDetector
import android.view.MotionEvent
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.*
import com.vysp3r.anthology.ui.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.PlaybackException
import androidx.media3.common.VideoSize
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.MusicPlaybackService
import com.vysp3r.anthology.security.OfflineContent
import com.vysp3r.anthology.PlaybackPreferences
import com.vysp3r.anthology.PublicCommunity
import com.vysp3r.anthology.PublicPlaybackConnectionFailure
import com.vysp3r.anthology.local.LocalLibrary
import com.vysp3r.anthology.security.MediaPreferencesMigration
import org.json.JSONObject
import org.json.JSONArray
import kotlinx.coroutines.*

/** One retained ordinary-video player and queue, independent of presentation lifetime. */
@UnstableApi
object NativeVideoSession {
    var preparing by mutableStateOf(false)
        private set
    var watchVisible by mutableStateOf(false)
        internal set
    var miniVisible by mutableStateOf(false)
        internal set
    private data class Pipeline(val item: MediaEntry, val ticket: VideoFormatSession, val local: MediaDownloads?)
    @Volatile private var pipeline: Pipeline? = null
    // Only applicationContext is retained; Activities belong exclusively to composition.
    @android.annotation.SuppressLint("StaticFieldLeak")
    private var context: Context? = null
    private var api: NativeApiClient? = null
    private var store: MediaDownloads? = null
    @Volatile private var videoBuffer: VideoPlaybackBuffer? = null
    @Volatile private var owner = ""
    private var epoch = -1L
    private var device = ""
    private var revision = 0L
    private var playId = ""
    private var checkpoint = 0L
    private var sessionCompleted = false
    private var index by mutableIntStateOf(-1)
    private var queue by mutableStateOf(emptyList<MediaEntry>())
    private var loading: Job? = null
    private var failedCopies = emptySet<String>()
    private var confirmMetered by mutableStateOf(false)
    private var staged by mutableStateOf(false)
    private var initialStart = false
    private fun intendsPlay(engine: Player) = staged || engine.playWhenReady

    // While music owns focus, prepare with Media3 paused. Setting playWhenReady
    // before STATE_READY would request focus during buffering.
    fun cancelPending() {
        if (!initialStart && !staged) return
        val wasStaged = staged
        staged = false
        initialStart = false
        revision++
        loading?.cancel()
        reconnecting?.cancel()
        preparing = false
        recoveryMessage = null
        player?.let { engine ->
            engine.pause()
            if (wasStaged) {
                engine.stop()
                engine.setAudioAttributes(androidx.media3.common.AudioAttributes.DEFAULT, true)
            }
            if (wasStaged || engine.mediaItemCount == 0) error = "Playback cancelled."
        }
    }

    private fun claimVideo() {
        initialStart = player?.playbackState != Player.STATE_READY
        staged = false
        PlaybackHandoff.cancelMusic()
        MusicPlaybackService.instance?.yieldToVideo()
        MiniPlayerSelection.played(owner, "video")
    }

    private val queueWriter = Dispatchers.IO.limitedParallelism(1)
    private var queueWrite: Job? = null
    private var autoplayJob: Job? = null
    private var autoplayRevision = 0L
    private val autoplaySeeds = mutableSetOf<String>()
    var suggestion by mutableStateOf<MediaEntry?>(null)
        private set
    var autoplayCountdown by mutableIntStateOf(0)
        private set
    var loadingSuggestion by mutableStateOf(false)
        private set
    var live by mutableStateOf(false)
        private set
    var captionChoices by mutableStateOf(emptyList<JSONObject>())
        private set
    var selectedCaption by mutableStateOf<String?>(null)
        private set
    var captionError by mutableStateOf<String?>(null)
        private set
    private var captionJob: Job? = null
    private var captionConfiguration: MediaItem.SubtitleConfiguration? = null
    var dislikeEstimate by mutableStateOf<Long?>(null)
        private set
    private var communityJob: Job? = null
    internal var segments by mutableStateOf<VideoSegments?>(null)
        private set
    private var segmentTimer: Job? = null
    val highlightPosition get() = segments?.highlight
    private var reporting: Job? = null
    private var reconnecting: Job? = null
    private var stablePlayback: Job? = null
    private var videoDecoder: String? = null
    private var audioDecoder: String? = null
    private var recoveredFreeze = false
    private var lastReason by mutableStateOf<String?>(null)

    internal fun diagnostics(): List<String> {
        val engine = player ?: return emptyList()
        val counters = engine.videoDecoderCounters?.also { it.ensureUpdated() }
        return listOfNotNull(
            when {
                activeItem?.source?.has("manifestKey") == true -> "Selected download"
                pipeline?.local != null -> "Saved copy"
                live -> "Live stream"
                else -> "Online video"
            },
            when {
                error != null -> error
                preparing -> "Preparing"
                engine.playbackState == Player.STATE_BUFFERING -> "Buffering"
                engine.isPlaying -> "Playing"
                engine.playbackState == Player.STATE_ENDED -> "Finished"
                else -> "Paused"
            },
            loadedResolution.takeIf { it.isNotBlank() },
            "Buffered · ${engine.totalBufferedDuration / 1000} s",
            counters?.let { "Frames · ${it.renderedOutputBufferCount} rendered, ${it.droppedBufferCount} dropped" },
            videoDecoder?.let { "Video · $it" },
            audioDecoder?.let { "Audio · $it" },
            lastReason
        )
    }

    private fun monitorPlayback(engine: Player) {
        val ticket = revision
        stablePlayback = scope.launch {
            var previous = engine.currentPosition
            var stationary = 0
            var moving = 0
            while (engine.isPlaying && revision == ticket) {
                delay(10_000)
                if (!engine.isPlaying || player !== engine || revision != ticket || api?.generation != epoch) return@launch
                val position = engine.currentPosition
                if (position == previous) {
                    moving = 0
                    if (++stationary >= 2 && !live && !recoveredFreeze && !PlaybackHandoff.musicPending) {
                        recoveredFreeze = true
                        lastReason = "Playback position stopped advancing."
                        load(index, quality = selectedQuality.takeUnless { automaticQuality }, position = position,
                            preserveSession = true, refreshFormats = true)
                        recoveryMessage = "Playback stalled. Reloading…"
                        return@launch
                    }
                } else {
                    stationary = 0
                    if (++moving >= 3) reconnectAttempts = 0
                }
                previous = position
            }
        }
    }
    private var bufferingRecovery: Job? = null
    private var reconnectAttempts = 0
    private var automaticCap = Int.MAX_VALUE
    private var qualityReductions = 0
    private var recoveryPosition = 0L
    private var attemptedLiveFormats = emptySet<Int>()
    var automaticQuality by mutableStateOf(true)
        private set
    var loadedResolution by mutableStateOf("")
        private set
    var selectedQuality by mutableStateOf<Int?>(null)
        private set
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    var player by mutableStateOf<ExoPlayer?>(null)
        private set
    var activeItem by mutableStateOf<MediaEntry?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var recoveryMessage by mutableStateOf<String?>(null)
        private set
    var qualityChoices by mutableStateOf(emptyList<JSONObject>())
        private set
    var chapters by mutableStateOf(emptyList<Pair<String, Long>>())
        private set
    var repeat by mutableStateOf("off")
        private set
    private var finished by mutableStateOf(false)
    fun canShowMiniPlayer(profileId: String) =
        itemFor(profileId) != null && !watchVisible && !finished && player != null
    fun explicitOfflinePlayback(profileId: String) = itemFor(profileId)?.source?.has("manifestKey") == true

    fun itemFor(profileId: String) = activeItem.takeIf { owner == profileId }
    fun queueFor(profileId: String) = queue.takeIf { owner == profileId }.orEmpty()
    fun queueIndexFor(profileId: String) = if (owner == profileId) index else -1
    fun selectQueued(profileId: String, position: Int, expected: MediaEntry) {
        require(owner == profileId && context?.let { NativeSecurity.localOwner(it)?.optString("profileId") } == profileId)
        if (api?.generation != epoch || queue.getOrNull(position) !== expected) return
        if (position != index) load(position)
    }
    fun playNextQueued(profileId: String, position: Int, expected: MediaEntry, current: Int) {
        require(owner == profileId && context?.let { NativeSecurity.isLocalOwner(it, profileId) } == true)
        require(api?.generation == epoch && index == current && queue.getOrNull(position) === expected && position != current) {
            "Queue changed. Open the item actions again."
        }
        if (position < index) enqueue(expected, next = true)
        else {
            queue = queue.toMutableList().apply { add(index + 1, removeAt(position)) }
            persistQueue()
        }
    }

    fun editQueued(profileId: String, position: Int, expected: MediaEntry, delta: Int?) {
        require(owner == profileId && context?.let { NativeSecurity.localOwner(it)?.optString("profileId") } == profileId)
        require(api?.generation == epoch && queue.getOrNull(position) === expected && position > index)
        val copy = queue.toMutableList()
        if (delta == null) copy.removeAt(position) else {
            val destination = position + delta
            require(destination > index && destination in copy.indices)
            java.util.Collections.swap(copy, position, destination)
        }
        queue = copy; persistQueue()
    }
    fun open(context: Context, profileId: String, entry: MediaEntry, items: List<MediaEntry>, deviceId: String,
        api: NativeApiClient, downloads: MediaDownloads, paused: Boolean = false, position: Long = -1L) {
        if (!paused) PlaybackHandoff.cancelMusic()
        val appContext = context.applicationContext
        cancelAutoplay(); autoplaySeeds.clear(); suggestion = null
        if (owner == profileId && epoch == api.generation && activeItem?.id == entry.id &&
            activeItem?.source?.optString("manifestKey") == entry.source.optString("manifestKey") && player != null) {
            val oldOccurrence = activeItem?.videoQueueKey
            val order = videoOrder(items, entry)
            queue = order.tracks
            index = order.selected
            // Another occurrence is a fresh selection even when its public media ID matches.
            if (initialStart || oldOccurrence != queue[index].videoQueueKey || error != null || player?.playerError != null || player?.playbackState == Player.STATE_ENDED)
                load(index, position = position, play = !paused)
            else {
                activeItem = queue[index]
                if (position >= 0 && !live) player?.seekTo(position)
                player?.playWhenReady = !paused
                persistQueue()
            }
            return
        }
        if (owner != profileId || epoch != api.generation || player == null) {
            stop()
            this.context = appContext; this.api = api; owner = profileId; epoch = api.generation
            this.device = deviceId; store = downloads
            val generation = epoch
            val source = DataSource.Factory {
                val sourceState = pipeline ?: throw java.io.IOException("No video representation selected")
                if (sourceState.local != null) LocalVideoSource({ uri -> sourceState.local.openVideo(sourceState.item, uri) }) {
                    pipeline === sourceState && api.generation == generation && NativeSecurity.isLocalOwner(appContext, profileId)
                } else {
                    val authorized = { pipeline === sourceState && api.generation == generation && owner == profileId && NativeSecurity.isLocalOwner(appContext, profileId) }
                    val upstream = DataSource.Factory { VideoRelaySource(authorized, sourceState.ticket::renew, adaptive = sourceState.ticket.live) }
                    if (sourceState.ticket.live) upstream.createDataSource()
                    else videoBuffer?.source(upstream, sourceState.ticket::cacheKey, authorized) ?: upstream.createDataSource()
                }
            }
            player = ExoPlayer.Builder(appContext, DefaultRenderersFactory(appContext).setEnableDecoderFallback(true))
                .setMediaSourceFactory(DefaultMediaSourceFactory(source))
                .setLoadControl(DefaultLoadControl.Builder()
                    .setBufferDurationsMs(5000, com.vysp3r.anthology.MediaCachePreferences.videoBufferSeconds(appContext) * 1000, 1000, 2000)
                    .setTargetBufferBytes(MediaMemoryBudget.forDevice(appContext).videoBytes).setPrioritizeTimeOverSizeThresholds(false).build())
                .setAudioAttributes(androidx.media3.common.AudioAttributes.DEFAULT, true).setHandleAudioBecomingNoisy(true)
                .build().apply {
                    volume = 1f
                    setPlaybackSpeed(NativeSecurity.prefs(appContext).getFloat("video-speed-$profileId", 1f).coerceIn(.5f, 2f))
                    addAnalyticsListener(object : AnalyticsListener {
                        private fun current(event: AnalyticsListener.EventTime): Boolean {
                            if (player !== this@apply || event.windowIndex !in 0 until event.timeline.windowCount) return false
                            val window = event.timeline.getWindow(event.windowIndex, androidx.media3.common.Timeline.Window())
                            return window.mediaItem.mediaId == revision.toString()
                        }
                        override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime,
                            decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
                            if (current(eventTime)) videoDecoder = decoderName
                        }
                        override fun onAudioDecoderInitialized(eventTime: AnalyticsListener.EventTime,
                            decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
                            if (current(eventTime)) audioDecoder = decoderName
                        }
                    })
                    addListener(object: Player.Listener {
                        override fun onPlaybackStateChanged(playbackState: Int) {
                            updateBufferingRecovery()
                            if (playbackState == Player.STATE_READY) initialStart = false
                            if (playbackState == Player.STATE_READY && staged && player === this@apply &&
                                api.generation == generation && NativeSecurity.isLocalOwner(appContext, owner)) {
                                // Surrender the old focus request before allowing the new
                                // engine to ask. Media3 also processes focus on its playback thread.
                                MusicPlaybackService.instance?.yieldToVideo()
                                staged = false
                                setAudioAttributes(androidx.media3.common.AudioAttributes.DEFAULT, true)
                                play()
                            }
                            if (playbackState == Player.STATE_ENDED) {
                                finished = true
                                progress(completed = true)
                                next(natural = true)
                            }
                        }
                        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                            updateBufferingRecovery()
                            if (playWhenReady && !preparing) claimVideo()
                            if (!playWhenReady && !preparing) {
                                initialStart = false
                                staged = false
                                PlaybackHandoff.cancelMusic()
                            }
                            if (!playWhenReady) { cancelAutoplay(); progress(); persistQueue(); reconnecting?.cancel(); reconnecting = null; recoveryMessage = null }
                        }
                        override fun onVideoSizeChanged(videoSize: VideoSize) {
                            loadedResolution = if (videoSize.height > 0) "${videoSize.height}p" else ""
                        }
                        override fun onEvents(player: Player, events: Player.Events) {
                            if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_POSITION_DISCONTINUITY,
                                    Player.EVENT_TIMELINE_CHANGED)) watchSegments()
                        }
                        override fun onIsPlayingChanged(isPlaying: Boolean) {
                            stablePlayback?.cancel()
                            if (isPlaying) {
                                finished = false
                                error = null; recoveryMessage = null
                                if (sessionCompleted) { playId = java.util.UUID.randomUUID().toString(); checkpoint = 0; sessionCompleted = false }
                                progress()
                                monitorPlayback(this@apply)
                            }
                        }
                        override fun onPlayerError(failure: PlaybackException) {
                            if (selectedCaption != null && failure.errorCode in 3001..3004) {
                                selectedCaption = null; captionConfiguration = null
                                captionError = "Captions could not be decoded. Playback continues with captions off."
                                player?.let { replaceSubtitles(it, null) }
                                return
                            }
                            val failed = pipeline?.takeIf { it.local != null }?.item?.source?.optString("manifestKey")
                            if (!failed.isNullOrEmpty() && activeItem?.source?.has("manifestKey") == false) {
                                failedCopies = failedCopies + failed
                                lastReason = "Saved copy could not be decoded."
                                val engine = player ?: return
                                if (!intendsPlay(engine)) {
                                    error = "Saved copy failed. Retry to check other sources."
                                    return
                                }
                                val ticket = revision
                                val position = playbackPosition(engine)
                                recoveryMessage = "Saved copy failed. Checking other sources…"
                                // Leave the error callback before resetting Media3.
                                reconnecting = scope.launch {
                                    yield()
                                    if (ticket == revision && api.generation == generation)
                                        load(index, position = position, play = intendsPlay(engine), preserveSession = true)
                                }
                                return
                            }
                            val networkFailure = retryableVideoNetworkFailure(failure)
                            val representationFailure = failure.errorCode in 3000..3999 || failure.errorCode in 4000..4999
                            val reason = videoFailureReason(failure, pipeline?.local != null)
                            if (!scheduleRecovery(networkFailure, representationFailure, reason)) {
                                recoveryMessage = null
                                error = reason
                            }
                        }
                    })
                }
            startReporting()
        }
        val order = videoOrder(items, entry)
        queue = order.tracks
        index = order.selected
        load(index, position = position, play = !paused)
    }
    /** An ordinary feed selection never inherits the feed or a previously built queue. */
    fun openSingle(context: Context, profileId: String, entry: MediaEntry, deviceId: String,
        api: NativeApiClient, downloads: MediaDownloads) {
        open(context, profileId, entry, listOf(entry), deviceId, api, downloads,
            position = MediaDocuments.resumeSeconds(entry) * 1000)
        queue = listOf(entry); index = 0; repeat = "off"; persistQueue()
    }
    fun memorySnapshot(profileId: String): JSONObject? {
        if (owner != profileId || index !in queue.indices) return null
        return JSONObject().put("items", JSONArray(queue.map { it.source })).put("index", index)
            .put("position", (player?.currentPosition ?: 0L) / 1000.0)
    }
    private fun load(target: Int, quality: Int? = null, position: Long = 0L, play: Boolean = true,
        preserveSession: Boolean = false, reconnect: Boolean = false, refreshFormats: Boolean = false, allowMetered: Boolean = false) {
        if (target !in queue.indices) return
        val transport = api ?: return; val engine = player ?: return; val appContext = context ?: return
        if (!preserveSession) {
            failedCopies = emptySet()
            recoveredFreeze = false
            lastReason = null
            progress()
            playId = java.util.UUID.randomUUID().toString(); checkpoint = 0; sessionCompleted = false
        }
        val entry = queue[target]; val generation = epoch; val ticket = ++revision
        cancelAutoplay()
        if (!preserveSession) suggestion = null
        captionJob?.cancel(); captionJob = null
        if (activeItem?.id != entry.id || entry.source.has("manifestKey")) {
            chapters = emptyList(); selectedCaption = null; captionConfiguration = null; captionError = null
        }
        captionChoices = emptyList(); live = false; clearSegments(); dislikeEstimate = null
        communityJob?.cancel(); communityJob = null
        reconnecting?.cancel(); stablePlayback?.cancel(); bufferingRecovery?.cancel(); bufferingRecovery = null
        if (!reconnect) {
            reconnectAttempts = 0; qualityReductions = 0; attemptedLiveFormats = emptySet()
            recoveryMessage = null
            automaticCap = if (appContext.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered) 720 else Int.MAX_VALUE
        }
        val preferredHeight = NativeSecurity.prefs(appContext).getInt("video-quality-height-$owner", 0)
        automaticQuality = preferredHeight == 0
        recoveryPosition = position.coerceAtLeast(0)
        selectedQuality = quality; loadedResolution = ""
        videoDecoder = null; audioDecoder = null
        loading?.cancel()
        preparing = true
        if (play) PlaybackHandoff.cancelMusic()
        initialStart = play && (!preserveSession || initialStart)
        confirmMetered = false
        staged = play && MusicPlaybackService.instance?.snapshot()?.optBoolean("playWhenReady") == true
        engine.stop()
        engine.clearMediaItems()
        index = target; activeItem = entry; error = null; finished = false
        MiniPlayerSelection.restored(owner, "video")
        engine.playWhenReady = play && !staged
        engine.setAudioAttributes(androidx.media3.common.AudioAttributes.DEFAULT, !staged)
        qualityChoices = emptyList()
        val formats = VideoFormatSession(transport, entry.id, device)
        pipeline = null
        loading = scope.launch {
            try {
                require(NativeSecurity.localOwner(appContext)?.optString("profileId") == owner)
                val saved = if (entry.source.has("manifestKey")) entry else store?.readableVideo(entry.id, failedCopies)
                if (ticket != revision || generation != transport.generation) return@launch
                val local = store.takeIf { saved != null }
                pipeline = Pipeline(saved ?: entry, formats, local)
                val uri: String; val mime: String?
                if (saved != null && local != null) {
                    uri = "glasshaven-local://video/${entry.id}"
                    mime = when {
                        saved.source.optBoolean("paired") -> MimeTypes.APPLICATION_MPD
                        saved.source.optBoolean("audioOnly") -> MimeTypes.AUDIO_MP4
                        else -> MimeTypes.VIDEO_MP4
                    }
                    qualityChoices = emptyList()
                } else {
                    if (!OfflineContent.connected(appContext)) {
                        error = "No playable saved copy. Connect to the internet and retry."
                        return@launch
                    }
                    if (failedCopies.isNotEmpty() && !allowMetered &&
                        appContext.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered) {
                        confirmMetered = true
                        error = "Saved copy failed. Streaming will use metered data."
                        return@launch
                    }
                    require(device.matches(Regex("[A-Za-z0-9_.:-]{16,128}")))
                    val response = transport.post("video", JSONObject().put("action", "formats").put("mediaId", entry.id)
                        .put("deviceId", device).put("purpose", "playback").put("refresh", refreshFormats))
                    val available = withContext(Dispatchers.Default) {
                        MediaDocuments.objects(response.optJSONArray("formats")).filter(VideoPlaybackFormats::canDecode)
                    }
                    if (ticket != revision || generation != transport.generation) return@launch
                    live = response.optBoolean("isLive")
                    captionChoices = MediaDocuments.objects(response.optJSONArray("captions"))
                    val playable = VideoPlaybackFormats(available, live)
                    qualityChoices = playable.videos
                    val selected = if (live) {
                        qualityChoices.firstOrNull { it.optInt("itag") !in attemptedLiveFormats } ?: qualityChoices.firstOrNull()
                    } else playable.select(quality, preferredHeight, automaticCap)
                    if (selected == null) throw UnsupportedVideoFormat()
                    selectedQuality = selected.getInt("itag")
                    if (selected.optBoolean("hasAudio")) {
                        formats.remember(selected); uri = VideoFormatSession.absolute(selected.getString("relay")); mime = selected.optString("mimeType").substringBefore(';')
                    } else {
                        val audio = checkNotNull(playable.audio)
                        val manifest = transport.post("video", JSONObject().put("action", "dash").put("mediaId", entry.id).put("deviceId", device)
                            .put("videoItag", selected.getInt("itag")).put("audioItag", audio.getInt("itag")))
                        formats.rememberDash(manifest); uri = VideoFormatSession.absolute(manifest.getString("manifestUrl")); mime = MimeTypes.APPLICATION_MPD
                    }
                    require(MediaRelayPolicy.allowed(uri))
                }
                if (ticket != revision || generation != transport.generation) return@launch
                engine.trackSelectionParameters = engine.trackSelectionParameters.buildUpon().clearOverrides()
                    .setMaxVideoSize(Int.MAX_VALUE, if (live && preferredHeight > 0) preferredHeight else Int.MAX_VALUE).build()
                if (local == null && !live && videoBuffer == null && !appContext.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered) {
                    var created: VideoPlaybackBuffer? = null
                    try {
                        withContext(Dispatchers.IO) { created = runCatching { VideoPlaybackBuffer(appContext) }.getOrNull() }
                        if (ticket != revision || generation != transport.generation) return@launch
                        videoBuffer = created
                    } finally {
                        if (created != null && videoBuffer !== created) withContext(Dispatchers.IO + NonCancellable) { created?.close() }
                    }
                }
                engine.setMediaItem(MediaItem.Builder().setMediaId(ticket.toString()).setUri(uri).apply {
                    mime?.let { setMimeType(it) }
                    captionConfiguration?.let { setSubtitleConfigurations(listOf(it)) }
                    if (live) setLiveConfiguration(MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(6000).build())
                }.build())
                if (!live) engine.seekTo(position.coerceAtLeast(0))
                preparing = false
                engine.prepare()
                if (engine.playWhenReady) claimVideo()
                persistQueue()
                loadCommunity(entry, ticket)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                val transient = failure is PublicPlaybackConnectionFailure || failure is java.net.SocketException ||
                    failure is java.net.SocketTimeoutException || failure is java.net.UnknownHostException
                val reason = when {
                    entry.source.has("manifestKey") -> "Selected download could not be read. Check storage."
                    transient -> "Connection lost. Check the network."
                    failure is UnsupportedVideoFormat -> "No supported video format. Try a different quality."
                    else -> "Video source unavailable. Retry to request a fresh source."
                }
                if (ticket == revision && generation == transport.generation &&
                    !scheduleRecovery(network = transient, representation = selectedQuality != null, reason = reason)) {
                    recoveryMessage = null
                    error = reason
                }
            }
            finally { if (ticket == revision) preparing = false }
        }
    }

    private fun updateBufferingRecovery() {
        val engine = player ?: return
        if (engine.playbackState != Player.STATE_BUFFERING || !engine.playWhenReady || live || !automaticQuality || pipeline?.local != null) {
            bufferingRecovery?.cancel(); bufferingRecovery = null
        } else if (bufferingRecovery?.isActive != true) {
            val ticket = revision
            bufferingRecovery = scope.launch {
                delay(8000)
                if (revision == ticket && engine.playbackState == Player.STATE_BUFFERING && engine.playWhenReady)
                    scheduleRecovery(network = false, representation = true, reason = "Buffering took too long.")
            }
        }
    }

    private fun scheduleRecovery(network: Boolean, representation: Boolean, reason: String): Boolean {
        val engine = player ?: return false
        val requestedLocal = pipeline?.local != null || activeItem?.source?.has("manifestKey") == true
        if (!intendsPlay(engine) || requestedLocal) return false
        val currentHeight = qualityChoices.firstOrNull { it.optInt("itag") == selectedQuality }?.optInt("height") ?: 0
        val lower = if (!live && automaticQuality && qualityReductions < 3)
            VideoPlaybackFormats.lowerHeight(qualityChoices, currentHeight) else null
        val alternateLive = live && representation && qualityChoices.any {
            it.optInt("itag") != selectedQuality && it.optInt("itag") !in attemptedLiveFormats
        }
        val reduce = lower != null && (representation || network && reconnectAttempts > 0)
        if (!alternateLive && !reduce && (!network || reconnectAttempts >= 3)) return false
        val wait = if (alternateLive || reduce) 0L else longArrayOf(1000, 3000, 8000)[reconnectAttempts++]
        val ticket = revision
        lastReason = reason
        recoveryMessage = reason + when {
            reduce -> " Trying a lower resolution…"
            alternateLive -> " Trying another live format…"
            else -> " Reconnecting ($reconnectAttempts/3)…"
        }
        reconnecting?.cancel()
        reconnecting = scope.launch {
            delay(wait.coerceAtLeast(1))
            if (revision != ticket || player !== engine || !intendsPlay(engine) || api?.generation != epoch) return@launch
            if (reduce) { automaticCap = lower; qualityReductions++ }
            if (alternateLive) selectedQuality?.let { attemptedLiveFormats = attemptedLiveFormats + it }
            val itag = if (automaticQuality || live) null else selectedQuality
            load(index, quality = itag, position = playbackPosition(engine), preserveSession = true,
                reconnect = true, refreshFormats = network)
        }
        return true
    }

    private fun playbackPosition(engine: Player): Long = if (engine.mediaItemCount > 0) engine.currentPosition else recoveryPosition
    fun next(natural: Boolean = false) {
        if (index !in queue.indices) return
        if (natural && repeat == "one") { load(index); return }
        if (index + 1 < queue.size) { load(index + 1); return }
        if (repeat == "all" && queue.isNotEmpty()) { load(0); return }
        if (natural) recommendationAutoplay() else suggestion?.let { playSuggestion(owner, it.id) }
    }

    private fun recommendationAutoplay() {
        val app = context ?: return; val transport = api ?: return
        val entry = activeItem ?: return; val engine = player ?: return
        if (!OfflineContent.connected(app)) return
        if (!com.vysp3r.anthology.PublicPlaybackPolicy.autoplayEligible(PlaybackPreferences.videoAutoplay(app, owner),
                entry.source.has("manifestKey"), repeat, index, queue.size, engine.playWhenReady, entry.id in autoplaySeeds) || autoplayJob?.isActive == true) return
        autoplaySeeds.add(entry.id)
        val capturedOwner = owner; val capturedEpoch = epoch; val capturedRevision = revision; val capturedIndex = index
        val attempt = autoplayRevision
        autoplayJob = scope.launch {
            try {
                loadingSuggestion = true
                val candidates = suggestion?.let(::listOf) ?: MediaDocuments.page(transport.post("video", JSONObject().put("action", "related").put("mediaId", entry.id)))
                val library = withContext(Dispatchers.IO) { LocalLibrary(app).use { it.bootstrap("video") } }
                if (owner != capturedOwner || transport.generation != capturedEpoch || revision != capturedRevision ||
                    index != capturedIndex || index != queue.lastIndex || !engine.playWhenReady || repeat != "off" ||
                    !PlaybackPreferences.videoAutoplay(app, capturedOwner) || NativeSecurity.localOwner(app)?.optString("profileId") != capturedOwner) return@launch
                val known = queue.map { it.id }.toSet()
                val next = candidates.firstOrNull { it.playable && it.available && it.id !in known &&
                    com.vysp3r.anthology.RecommendationFeedback.allowed(it.source, library, "video") } ?: return@launch
                suggestion = next; loadingSuggestion = false
                for (remaining in 5 downTo 1) {
                    if (revision != capturedRevision || owner != capturedOwner || transport.generation != capturedEpoch ||
                        index != capturedIndex || index != queue.lastIndex || repeat != "off" || !engine.playWhenReady ||
                        !PlaybackPreferences.videoAutoplay(app, capturedOwner)) return@launch
                    autoplayCountdown = remaining
                    delay(1000)
                }
                val latestLibrary = withContext(Dispatchers.IO) { LocalLibrary(app).use { it.bootstrap("video") } }
                if (revision != capturedRevision || owner != capturedOwner || transport.generation != capturedEpoch ||
                    index != capturedIndex || index != queue.lastIndex || repeat != "off" || !engine.playWhenReady ||
                    !PlaybackPreferences.videoAutoplay(app, capturedOwner) ||
                    !com.vysp3r.anthology.RecommendationFeedback.allowed(next.source, latestLibrary, "video")) return@launch
                // Recommendations never become a backlog of explicit queue entries.
                queue = listOf(next); index = 0
                autoplayJob = null
                load(0)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* One attempt per seed; explicit Retry remains available. */ }
            finally { if (revision == capturedRevision && autoplayRevision == attempt) { loadingSuggestion = false; autoplayCountdown = 0; autoplayJob = null } }
        }
    }

    fun updateSuggestion(profileId: String, mediaId: String, candidates: List<MediaEntry>, library: JSONObject?) {
        if (owner != profileId || activeItem?.id != mediaId || repeat != "off" || index != queue.lastIndex || autoplayJob?.isActive == true) return
        val known = queue.map { it.id }.toSet()
        suggestion = candidates.firstOrNull { it.playable && it.available && it.id !in known &&
            (library == null || com.vysp3r.anthology.RecommendationFeedback.allowed(it.source, library, "video")) }
    }
    fun cancelAutoplay() { autoplayRevision++; autoplayJob?.cancel(); autoplayJob = null; autoplayCountdown = 0; loadingSuggestion = false }
    fun setAutoplay(profileId: String, enabled: Boolean) {
        val app = context ?: return
        if (owner != profileId) return
        NativeSecurity.prefs(app).edit().putBoolean("compose-video-autoplay-$profileId", enabled).apply()
        if (!enabled) cancelAutoplay()
    }
    fun playSuggestion(profileId: String, expectedId: String) {
        require(owner == profileId && api?.generation == epoch && context?.let { NativeSecurity.localOwner(it)?.optString("profileId") } == profileId)
        val next = suggestion?.takeIf { it.id == expectedId } ?: return
        cancelAutoplay(); queue = listOf(next); index = 0; repeat = "off"; load(0)
    }

    fun captions(trackId: String?) {
        val engine = player ?: return; val transport = api ?: return
        val entry = activeItem ?: return; val ticket = revision; val capturedOwner = owner
        captionJob?.cancel(); captionError = null
        if (trackId == null) {
            selectedCaption = null; captionConfiguration = null
            replaceSubtitles(engine, null); return
        }
        captionJob = scope.launch {
            try {
                val response = transport.post("video", JSONObject().put("action", "caption").put("mediaId", entry.id).put("trackId", trackId))
                if (revision != ticket || player !== engine || owner != capturedOwner || transport.generation != epoch) return@launch
                val configuration = MediaItem.SubtitleConfiguration.Builder(android.net.Uri.parse(response.getString("manifestUrl")))
                    .setMimeType(response.getString("mimeType")).setLanguage(response.optString("language"))
                    .setLabel(response.optString("label") + if (response.optBoolean("automatic")) " (automatic)" else "")
                    .setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()
                selectedCaption = trackId; captionConfiguration = configuration
                replaceSubtitles(engine, configuration)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (revision == ticket) captionError = "Captions are unavailable. Select the track again or choose another language." }
        }
    }
    private fun replaceSubtitles(engine: ExoPlayer, configuration: MediaItem.SubtitleConfiguration?) {
        val media = engine.currentMediaItem ?: return
        val position = engine.currentPosition; val playing = engine.playWhenReady
        engine.setMediaItem(media.buildUpon().setSubtitleConfigurations(configuration?.let(::listOf) ?: emptyList()).build(), position)
        engine.trackSelectionParameters = engine.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, configuration == null).build()
        engine.prepare(); engine.playWhenReady = playing
    }
    private fun loadCommunity(entry: MediaEntry, ticket: Long) {
        val app = context ?: return; val capturedOwner = owner
        if (live || pipeline?.local != null || entry.source.has("manifestKey") || !OfflineContent.connected(app)) return
        communityJob = scope.launch {
            if (PlaybackPreferences.sponsorBlock(app, capturedOwner)) {
                val categories = PlaybackPreferences.sponsorCategories(app, capturedOwner)
                val highlights = PlaybackPreferences.sponsorHighlights(app, capturedOwner)
                val segments = try { runInterruptible(Dispatchers.IO) { PublicCommunity.sponsors(entry.id, categories, highlights) } }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { emptyList() }
                if (revision == ticket && owner == capturedOwner && NativeSecurity.isLocalOwner(app, capturedOwner) && PlaybackPreferences.sponsorBlock(app, capturedOwner) &&
                    categories == PlaybackPreferences.sponsorCategories(app, capturedOwner) && highlights == PlaybackPreferences.sponsorHighlights(app, capturedOwner)) {
                    if (segments.isNotEmpty() && api?.generation == epoch) {
                        this@NativeVideoSession.segments = VideoSegments(segments, categories.associateWith {
                            PlaybackPreferences.sponsorMode(app, capturedOwner, it)
                        })
                        watchSegments()
                    }
                }
            }
            if (ticket == revision && api?.generation == epoch && NativeSecurity.isLocalOwner(app, capturedOwner) && OfflineContent.connected(app) && PlaybackPreferences.returnDislike(app, capturedOwner)) {
                val estimate = try { runInterruptible(Dispatchers.IO) { PublicCommunity.dislikes(entry.id) } }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                if (revision == ticket && owner == capturedOwner && PlaybackPreferences.returnDislike(app, capturedOwner)) dislikeEstimate = estimate
            }
        }
    }
    fun communityPreferencesChanged(profileId: String) {
        if (owner != profileId) return
        communityJob?.cancel(); communityJob = null
        val app = context ?: return
        clearSegments()
        if (!PlaybackPreferences.returnDislike(app, owner)) dislikeEstimate = null
        activeItem?.let { loadCommunity(it, revision) }
    }
    private fun clearSegments() {
        segmentTimer?.cancel()
        segmentTimer = null
        segments = null
    }

    private fun watchSegments() {
        val current = segments ?: return
        val engine = player ?: return
        segmentTimer?.cancel()
        segmentTimer = scope.launch {
            do {
                yield()
                if (current !== segments || engine !== player || api?.generation != epoch) return@launch
                val target = current.update(engine.currentPosition, engine.duration, android.os.SystemClock.elapsedRealtime(), engine.isPlaying)
                if (target != null) engine.seekTo(target)
                delay(300)
            } while (engine.isPlaying || current.undo != null)
        }
    }

    internal fun segmentActions(): List<MenuAction> {
        val current = segments ?: return emptyList()
        val engine = player ?: return emptyList()
        return buildList {
            current.prompt?.let { segment ->
                val label = com.vysp3r.anthology.PublicCommunityPolicy.extraCategories[segment.category] ?: "Sponsor"
                add(MenuAction("skip", "Skip · $label") {
                    if (segments === current) current.accept(segment, engine.currentPosition, android.os.SystemClock.elapsedRealtime())?.let(engine::seekTo)
                })
            }
            current.undo?.let { skip ->
                add(MenuAction("undo-skip", "Undo skip") {
                    if (segments === current) current.undoSkip(skip, android.os.SystemClock.elapsedRealtime())?.let(engine::seekTo)
                })
            }
        }
    }

    fun jumpToHighlight() {
        val engine = player ?: return
        highlightPosition?.takeIf { it > engine.currentPosition }?.let(engine::seekTo)
    }

    fun previous() { if ((player?.currentPosition ?: 0) > 3000) player?.seekTo(0) else if (index > 0) load(index - 1) }
    fun quality(itag: Int) { player?.let {
        qualityChoices.firstOrNull { choice -> choice.optInt("itag") == itag }?.optInt("height")?.takeIf { height -> height > 0 }?.let { height ->
            context?.let { app -> NativeSecurity.prefs(app).edit().putInt("video-quality-height-$owner", height).apply() }
        }
        load(index, itag, playbackPosition(it), it.playWhenReady, preserveSession = true)
    } }
    fun speed(value: Float) { player?.setPlaybackSpeed(value); context?.let { NativeSecurity.prefs(it).edit().putFloat("video-speed-$owner", value).apply() } }
    fun updateChapters(profileId: String, mediaId: String, details: JSONObject) {
        if (owner != profileId || activeItem?.id != mediaId || api?.generation != epoch || details.optJSONObject("item")?.optString("id") != mediaId) return
        chapters = MediaDocuments.objects(details.optJSONArray("chapters")).mapNotNull { chapter ->
            val seconds = chapter.optDouble("startSeconds", -1.0)
            val title = chapter.optString("title").take(200)
            if (title.isNotBlank() && seconds.isFinite() && seconds in 0.0..86400.0) title to (seconds * 1000).toLong() else null
        }.distinctBy { it.second }.sortedBy { it.second }.take(500)
    }
    fun automaticQuality() {
        context?.let { NativeSecurity.prefs(it).edit().remove("video-quality-height-$owner").apply() }
        player?.let { load(index, position = playbackPosition(it), play = it.playWhenReady, preserveSession = true) }
    }
    fun liveQuality(height: Int) {
        if (!live || height <= 0) return
        context?.let { NativeSecurity.prefs(it).edit().putInt("video-quality-height-$owner", height).apply() }
        automaticQuality = false
        player?.let { it.trackSelectionParameters = it.trackSelectionParameters.buildUpon().setMaxVideoSize(Int.MAX_VALUE, height).build() }
    }
    val retryLabel get() = if (confirmMetered) "Stream using metered data" else "Retry playback"
    val waitingForMusicHandoff get() = staged && error == null

    fun retry() {
        lastReason = error ?: "Manual reload"
        player?.let {
            load(index, quality = selectedQuality.takeUnless { automaticQuality || live }, position = playbackPosition(it),
                play = intendsPlay(it), preserveSession = true, refreshFormats = true, allowMetered = confirmMetered)
        }
    }
    fun enqueue(entry: MediaEntry, next: Boolean = false) {
        require(entry.playable && entry.available && index in queue.indices) { "Play a video before adding to its queue." }
        cancelAutoplay()
        queue = queue.toMutableList().apply { add(if (next) index + 1 else size, entry.manualInsertion()) }
        suggestion = null; persistQueue()
        if (player?.playbackState == Player.STATE_ENDED && player?.playWhenReady == true) load(index + 1)
    }

    fun cycleRepeat() { cancelAutoplay(); repeat = when (repeat) { "off" -> "all"; "all" -> "one"; else -> "off" } }
    fun shuffleUpcoming() { queue = queue.take(index + 1) + queue.drop(index + 1).shuffled(); persistQueue() }
    private fun persistQueue() {
        val appContext = context ?: return
        if (preparing || index !in queue.indices) return
        val capturedOwner = owner
        val items = queue
        val currentIndex = index
        val capturedPaused = LocalLibrary.playbackHistoryPaused(appContext, capturedOwner)
        val position = (player?.currentPosition ?: 0L) / 1000.0
        queueWrite?.cancel()
        queueWrite = scope.launch(queueWriter) {
            val value = JSONObject().put("index", currentIndex).put("position", position).put("items", JSONArray(items.map { it.source }))
            runCatching { MediaPreferencesMigration.saveQueue(appContext, capturedOwner, "video", value, positionCapturedWhilePaused = capturedPaused) }
        }
    }
    private fun progress(completed: Boolean = false) {
        val entry = activeItem ?: return; val engine = player ?: return; val transport = api ?: return
        val appContext = context ?: return
        if (preparing || playId.isEmpty() || engine.duration <= 0 || live || entry.source.optBoolean("isLive") || transport.generation != epoch) return
        val finished = completed || engine.playbackState == Player.STATE_ENDED
        if (finished) sessionCompleted = true
        if (LocalLibrary.playbackHistoryPaused(appContext, owner)) return
        val body = JSONObject().put("action", "playback-progress").put("mediaId", entry.id).put("item", entry.source)
            .put("playId", playId).put("sessionId", playId).put("checkpoint", ++checkpoint)
            .put("positionSeconds", if (finished) 0 else engine.currentPosition.coerceAtLeast(0) / 1000)
            .put("durationSeconds", engine.duration / 1000).put("completed", finished)
        val capturedEpoch = epoch; val capturedOwner = owner
        scope.launch(start = CoroutineStart.UNDISPATCHED) { try { if (transport.generation != capturedEpoch || !NativeSecurity.isLocalOwner(appContext, capturedOwner)) return@launch; transport.post("video", body) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { } }
    }
    private fun startReporting() {
        reporting?.cancel()
        reporting = scope.launch {
            var last = ""
            var lastCheckpointAt = 0L
            while (player != null) {
                delay(if (player?.isPlaying == true) 10_000 else 30_000)
                val key = activeItem?.id + ":" + ((player?.currentPosition ?: 0L) / 1000)
                val now = android.os.SystemClock.elapsedRealtime()
                if (key != last && now - lastCheckpointAt >= 10_000L) {
                    last = key; lastCheckpointAt = now; progress(); persistQueue()
                }
            }
        }
    }
    fun discardCurrentHistory(profileId: String) { if (owner == profileId) playId = "" }
    fun stop() {
        staged = false; initialStart = false; failedCopies = emptySet(); confirmMetered = false
        progress()
        persistQueue()
        playId = ""
        reconnecting?.cancel(); reconnecting = null; stablePlayback?.cancel(); stablePlayback = null; reconnectAttempts = 0; selectedQuality = null
        bufferingRecovery?.cancel(); bufferingRecovery = null; loadedResolution = ""; recoveryMessage = null
        revision++; loading?.cancel(); loading = null; reporting?.cancel(); reporting = null
        cancelAutoplay(); autoplaySeeds.clear(); suggestion = null; captionJob?.cancel(); captionJob = null
        communityJob?.cancel(); communityJob = null; clearSegments(); dislikeEstimate = null
        live = false; captionChoices = emptyList(); selectedCaption = null; captionConfiguration = null; captionError = null
        player?.release(); player = null; activeItem = null; pipeline = null; qualityChoices = emptyList(); chapters = emptyList(); error = null; preparing = false
        videoBuffer?.let { buffer -> videoBuffer = null; scope.launch(Dispatchers.IO) { runCatching { buffer.close() } } }
        owner = ""; epoch = -1; index = -1; queue = emptyList(); context = null; api = null; store = null; repeat = "off"
    }
}

@UnstableApi
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NativeVideoPlayer(profileId: String, onActions: (() -> Unit)? = null, onFullscreen: () -> Unit = {}, onError: ((String) -> Unit)? = null) {
    // Selection owns open/retry. Remounting after fullscreen or queue advance
    // only attaches the current player, never reopens the original selection.
    if (NativeVideoSession.itemFor(profileId) == null) return
    if (onError != null) {
        var reportedError by remember { mutableStateOf(false) }
        LaunchedEffect(NativeVideoSession.error) {
            val message = NativeVideoSession.error
            if (message != null) { onError(message); reportedError = true }
            else if (reportedError) { onError(""); reportedError = false }
        }
    }
    val player = NativeVideoSession.player ?: return
    val flip = LocalFlip.current || LocalAppLayout.current == AppLayout.Compact
    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(MaterialTheme.shapes.large)) {
        VideoSurface(player, Modifier.fillMaxSize(), options = { visible ->
            if (!flip) VideoPlayerOptions(profileId, false, onFullscreen, onActions, visible)
        })
    }
    // Media3 puts its seek bar across the bottom of very small surfaces.
    if (flip) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        VideoPlayerOptions(profileId, false, onFullscreen, onActions)
    }
    NativeVideoSession.activeItem?.let {
        Text(communityTitle(it), style = if (flip) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleLarge)
    }
    val details = listOfNotNull("Live".takeIf { NativeVideoSession.live },
        NativeVideoSession.dislikeEstimate?.let { "$it estimated dislikes" }).joinToString(" · ")
    if (details.isNotEmpty()) Text(details, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (NativeVideoSession.highlightPosition != null) TextButton(onClick = NativeVideoSession::jumpToHighlight) { Text("Jump to highlight") }
    NativeVideoSession.captionError?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    NativeVideoSession.recoveryMessage?.let { RequestStatus(it) }
    NativeVideoSession.error?.let { message ->
        RequestStatus(message, isError = true)
        TextButton(onClick = { NativeVideoSession.retry() }) { Text(NativeVideoSession.retryLabel) }
    }
}

@UnstableApi
@Composable
internal fun VideoPlayerOptions(profileId: String, fullscreen: Boolean, onFullscreen: () -> Unit, onActions: (() -> Unit)? = null, visible: Boolean = true) {
    var diagnostics by remember { mutableStateOf(false) }
    var qualityMenu by remember { mutableStateOf(false) }
    var speedMenu by remember { mutableStateOf(false) }
    var speedChoices by remember { mutableStateOf(false) }
    var audioChoices by remember { mutableStateOf(false) }
    var captionMenu by remember { mutableStateOf(false) }
    var chapterMenu by remember { mutableStateOf(false) }
    var queueMenu by remember { mutableStateOf(false) }
    var queueSelection by remember { mutableStateOf<Pair<Int, MediaEntry>?>(null) }
    val player = NativeVideoSession.player ?: return
    var requested by remember(player) { mutableStateOf(player.playWhenReady) }
    var tracks by remember(player) { mutableStateOf(player.currentTracks) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { requested = playWhenReady }
            override fun onTracksChanged(updated: Tracks) { tracks = updated }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    val audioTracks = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.flatMap { group ->
        (0 until group.length).filter { group.isTrackSupported(it) }.map { index -> group to index }
    }
    if (visible) Surface(color = Color.Black.copy(alpha = .65f), contentColor = Color.White, shape = MaterialTheme.shapes.small) {
            Row {
                if (!fullscreen && (LocalFlip.current || LocalAppLayout.current == AppLayout.Compact) &&
                    !NativeVideoSession.waitingForMusicHandoff && NativeVideoSession.error == null) {
                    MediaIconButton(if (requested) "Pause video" else "Play video",
                        if (requested) Icons.Default.Pause else Icons.Default.PlayArrow) {
                        if (player.playWhenReady) player.pause() else player.play()
                    }
                }
                MediaIconButton(if (fullscreen) "Exit fullscreen" else "Fullscreen", if (fullscreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen, onFullscreen)
                MediaIconButton("Playback settings", Icons.Default.Settings) { speedMenu = true }
                onActions?.let { MediaIconButton("Video actions", Icons.Default.MoreVert, it) }
            }
    }
    val liveHeights = if (NativeVideoSession.live) tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }.flatMap { group ->
        (0 until group.length).filter { group.isTrackSupported(it) }.map { group.getTrackFormat(it).height }
    }.filter { it > 0 }.distinct().sortedDescending() else emptyList()
    if (qualityMenu) AdaptiveActionMenu("Quality", listOf(MenuAction("auto", "Automatic", selected = NativeVideoSession.automaticQuality) { NativeVideoSession.automaticQuality() }) + liveHeights.map { height ->
        MenuAction("live-$height", "Up to ${height}p") { NativeVideoSession.liveQuality(height) }
    } + NativeVideoSession.qualityChoices.filterNot { it.optBoolean("isLive") }.map { format ->
        MenuAction(format.getInt("itag").toString(), format.optString("qualityLabel", "${format.optInt("height")}p"),
            selected = !NativeVideoSession.automaticQuality && NativeVideoSession.selectedQuality == format.getInt("itag")) { NativeVideoSession.quality(format.getInt("itag")) }
    }, { qualityMenu = false })
    if (speedMenu) AdaptiveActionMenu("Playback settings", buildList {
        addAll(NativeVideoSession.segmentActions())
        if (player.isCurrentMediaItemSeekable && !NativeVideoSession.live) {
            add(MenuAction("back", "Back 10 seconds") { player.seekTo((player.currentPosition - 10_000).coerceAtLeast(0)) })
            add(MenuAction("forward", "Forward 10 seconds") { player.seekTo((player.currentPosition + 10_000).coerceAtMost(player.duration.coerceAtLeast(0))) })
        }
        if (NativeVideoSession.qualityChoices.isNotEmpty()) {
            val resolution = NativeVideoSession.loadedResolution
            add(MenuAction("quality", if (resolution.isBlank()) "Quality" else "Quality · $resolution") { qualityMenu = true })
        }
        if (audioTracks.isNotEmpty()) add(MenuAction("audio", "Audio") { audioChoices = true })
        if (NativeVideoSession.captionChoices.isNotEmpty()) add(MenuAction("captions", "Captions") { captionMenu = true })
        if (NativeVideoSession.live) add(MenuAction("live", "Go to live edge") { player.seekToDefaultPosition() })
        if (NativeVideoSession.highlightPosition != null) add(MenuAction("highlight", "Jump to highlight", invoke = NativeVideoSession::jumpToHighlight))
        add(MenuAction("speed", "Playback speed") { speedChoices = true })
        if (NativeVideoSession.chapters.isNotEmpty()) add(MenuAction("chapters", "Chapters") { chapterMenu = true })
        if (NativeVideoSession.queueFor(profileId).size > 1) {
            add(MenuAction("queue", "Up next") { queueMenu = true })
            add(MenuAction("shuffle", "Shuffle upcoming") { NativeVideoSession.shuffleUpcoming() })
            add(MenuAction("repeat", "Repeat: ${NativeVideoSession.repeat}") { NativeVideoSession.cycleRepeat() })
        }
        if (NativeVideoSession.error != null || player.playerError != null) add(MenuAction("retry", NativeVideoSession.retryLabel) { NativeVideoSession.retry() })
        add(MenuAction("diagnostics", "Playback diagnostics") { diagnostics = true })
    }, { speedMenu = false })
    if (diagnostics) PlaybackDiagnostics(NativeVideoSession.diagnostics(), { diagnostics = false },
        MenuAction("reload", if (NativeVideoSession.error == null) "Reload picture and sound" else NativeVideoSession.retryLabel,
            enabled = !NativeVideoSession.preparing && !NativeVideoSession.waitingForMusicHandoff) { NativeVideoSession.retry() })
    if (speedChoices) AdaptiveActionMenu("Playback speed", listOf(.5f, .75f, 1f, 1.25f, 1.5f, 2f).map { speed ->
        MenuAction(speed.toString(), "$speed×", selected = player.playbackParameters.speed == speed) { NativeVideoSession.speed(speed) }
    }, { speedChoices = false })
    if (audioChoices) AdaptiveActionMenu("Audio", audioTracks.mapIndexed { number, (group, index) ->
        val format = group.getTrackFormat(index)
        val label = format.label?.takeIf { it.isNotBlank() } ?: format.language?.takeIf { it.isNotBlank() } ?: "Audio ${number + 1}"
        MenuAction(number.toString(), label, selected = group.isTrackSelected(index)) {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, listOf(index))).build()
        }
    }, { audioChoices = false })
    if (captionMenu) AdaptiveActionMenu("Captions", listOf(MenuAction("off", "Captions off", selected = NativeVideoSession.selectedCaption == null) { NativeVideoSession.captions(null) }) + NativeVideoSession.captionChoices.map { track ->
        val id = track.getString("id")
        MenuAction(id, track.optString("label", track.optString("language")) + if (track.optBoolean("automatic")) " (automatic)" else "", selected = NativeVideoSession.selectedCaption == id) { NativeVideoSession.captions(id) }
    }, { captionMenu = false })
    if (chapterMenu) AdaptiveActionMenu("Chapters", NativeVideoSession.chapters.mapIndexed { index, (title, time) ->
        MenuAction(index.toString(), "${mediaTime(time / 1000.0)} · $title") { player.seekTo(time) }
    }, { chapterMenu = false })
    if (queueMenu) {
        val queue = NativeVideoSession.queueFor(profileId)
        VideoQueuePage(queue, NativeVideoSession.queueIndexFor(profileId), { queueMenu = false },
            onSelect = { index ->
                queueMenu = false
                NativeVideoSession.selectQueued(profileId, index, queue[index])
            }, onActions = { index -> queueSelection = index to queue[index] })
    }
    queueSelection?.let { (index, expected) ->
        val queue = NativeVideoSession.queueFor(profileId)
        val current = NativeVideoSession.queueIndexFor(profileId)
        val item = queue.getOrNull(index)?.takeIf { it === expected }
        if (item != null) AdaptiveActionMenu(item.title, buildList {
            if (index == current) add(MenuAction("current", "Now playing", false) {})
            if (index != current) add(MenuAction("play", "Play now") { NativeVideoSession.selectQueued(profileId, index, item) })
            if (index < current || index > current + 1) add(MenuAction("next", "Play next") {
                NativeVideoSession.playNextQueued(profileId, index, item, current)
            })
            if (index > current) {
                if (index > current + 1) add(MenuAction("up", "Move up") { NativeVideoSession.editQueued(profileId, index, item, -1) })
                if (index < queue.lastIndex) add(MenuAction("down", "Move down") { NativeVideoSession.editQueued(profileId, index, item, 1) })
                add(MenuAction("remove", "Remove from queue") { NativeVideoSession.editQueued(profileId, index, item, null) })
            }
        }, { queueSelection = null })
    }
}
/** The attached, visible surface owns screen wakefulness, never the retained session. */
@UnstableApi
@Composable
internal fun VideoSurface(player: Player, modifier: Modifier = Modifier, controls: Boolean = true, pictureInPicture: Boolean = false,
    onControllerVisibilityChanged: ((Boolean) -> Unit)? = null, options: (@Composable (Boolean) -> Unit)? = null) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var playing by remember(player) { mutableStateOf(player.isPlaying) }
    var playbackState by remember(player) { mutableIntStateOf(player.playbackState) }
    val visibleState = if (pictureInPicture) Lifecycle.State.STARTED else Lifecycle.State.RESUMED
    var foreground by remember(lifecycle, visibleState) { mutableStateOf(lifecycle.currentState.isAtLeast(visibleState)) }
    var visible by remember { mutableStateOf(false) }
    DisposableEffect(player, lifecycle, visibleState) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onPlaybackStateChanged(state: Int) { playbackState = state }
        }
        val observer = LifecycleEventObserver { _, _ -> foreground = lifecycle.currentState.isAtLeast(visibleState) }
        player.addListener(listener)
        lifecycle.addObserver(observer)
        onDispose { player.removeListener(listener); lifecycle.removeObserver(observer) }
    }
    val waiting = player === NativeVideoSession.player && NativeVideoSession.waitingForMusicHandoff
    val surfacePlayer = player
    var controllerVisible by remember(player) { mutableStateOf(true) }
    Box(modifier) {
    AndroidView(factory = { context -> object : PlayerView(context) {
        private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(event: MotionEvent): Boolean {
                if (!surfacePlayer.isCurrentMediaItemSeekable) return false
                if (!controls || event.y < height * .2f || event.y > height * .7f) return false
                val delta = when {
                    event.x < width * .35f -> -10_000L
                    event.x > width * .65f -> 10_000L
                    else -> return false
                }
                val duration = surfacePlayer.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
                surfacePlayer.seekTo((surfacePlayer.currentPosition + delta).coerceIn(0L, duration))
                announceForAccessibility(if (delta < 0) "Back 10 seconds" else "Forward 10 seconds")
                return true
            }
        })
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (gestures.onTouchEvent(event)) return true
            return super.dispatchTouchEvent(event)
        }
    }.apply {
        this.player = player; useController = controls
        setShowPreviousButton(false); setShowNextButton(false)
        if (options != null) {
            setShowSubtitleButton(false)
            findViewById<android.view.View>(androidx.media3.ui.R.id.exo_settings)?.let { settings ->
                (settings.parent as? android.view.ViewGroup)?.removeView(settings)
            }
        }
        setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility ->
            controllerVisible = visibility == android.view.View.VISIBLE
            onControllerVisibilityChanged?.invoke(visibility == android.view.View.VISIBLE)
        })
    } }, update = {
        it.player = player
        it.useController = controls && !waiting
        val markers = if (controls && player === NativeVideoSession.player) (NativeVideoSession.chapters.map { chapter -> chapter.second } +
            NativeVideoSession.segments?.markers.orEmpty()).distinct().sorted().toLongArray() else longArrayOf()
        it.setExtraAdGroupMarkers(markers, BooleanArray(markers.size))
        it.keepScreenOn = playing && foreground && visible
    }, onRelease = {
        it.keepScreenOn = false
        it.player = null
    }, modifier = Modifier.fillMaxSize().onGloballyPositioned {
        val bounds = it.boundsInWindow()
        visible = bounds.width > 0 && bounds.height > 0
    })
    if (controls && !waiting && player === NativeVideoSession.player) {
        Column(Modifier.align(Alignment.TopEnd)) {
            NativeVideoSession.segmentActions().forEach { action ->
                FilledTonalButton(onClick = action.invoke, modifier = Modifier.directionalFocusTarget()) { Text(action.label) }
            }
        }
    }
    if (waiting && controls) FilledTonalButton(onClick = NativeVideoSession::cancelPending, modifier = Modifier.align(Alignment.Center)) {
        Text("Cancel playback")
    }
    if (options != null && !waiting) Box(Modifier.align(Alignment.BottomEnd).padding(bottom = 6.dp)) { options(controllerVisible) }
    val playbackMessage = when {
        pictureInPicture || NativeVideoSession.error != null -> null
        NativeVideoSession.preparing -> "Preparing video…"
        playbackState == Player.STATE_BUFFERING -> "Buffering video…"
        else -> null
    }
    if (playbackMessage != null) Surface(Modifier.align(Alignment.TopCenter).padding(8.dp),
        color = androidx.compose.ui.graphics.Color.Black.copy(alpha = .8f), contentColor = androidx.compose.ui.graphics.Color.White,
        shape = MaterialTheme.shapes.small) {
        Text(playbackMessage, Modifier.padding(horizontal = 12.dp, vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium)
    }
    }
}

private class UnsupportedVideoFormat : java.io.IOException()

internal fun videoFailureReason(failure: PlaybackException, local: Boolean): String {
    val status = generateSequence(failure.cause) { it.cause }.take(8).filterIsInstance<VideoHttpFailure>().firstOrNull()?.status
    return when {
        local && failure.errorCode in 3000..4999 -> "Saved copy is damaged or its format is unsupported."
        local -> "Saved copy could not be read. Check storage."
        status in setOf(401, 403, 410) -> "Source expired or access was refused."
        status == 429 -> "Provider rate limit reached."
        status != null -> "Video source unavailable (HTTP $status)."
        retryableVideoNetworkFailure(failure) -> "Connection interrupted."
        failure.errorCode in 3000..4999 -> "Unsupported or damaged video format."
        else -> "Playback stopped. Retry to reload the video."
    }
}

/** Custom relay sources retain the underlying socket failure under Media3's generic IO code. */
internal fun retryableVideoNetworkFailure(failure: PlaybackException): Boolean {
    if (failure.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
        failure.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT) return true
    return generateSequence(failure.cause) { it.cause }.take(8).any {
        it is java.net.SocketTimeoutException || it is java.net.SocketException || it is java.net.UnknownHostException
            || it is VideoHttpFailure && it.status in setOf(401, 403, 404, 408, 409, 410, 429, 500, 502, 503, 504)
    }
}
