package com.vysp3r.anthology.features.media

import com.vysp3r.anthology.LegacyMediaKeys
import com.vysp3r.anthology.PublicLinks
import com.vysp3r.anthology.PublicLinkTarget
import com.vysp3r.anthology.local.LocalLibrarySearch

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import com.vysp3r.anthology.MusicPlaybackService
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.ui.*
import org.json.JSONObject

val LocalPublicLinkNavigation = staticCompositionLocalOf<((PublicLinkTarget) -> Unit)?> { null }

private class MediaLibraryRead {
    private val mutex = Mutex()
    private var cached: JSONObject? = null
    private var libraryRevision = -1
    private var activityRevision = -1

    suspend fun read(revision: Int, playbackRevision: Int, repository: MediaRepository, force: Boolean = false): JSONObject = mutex.withLock {
        val previous = cached
        val document = when {
            force || previous == null || libraryRevision != revision -> repository.bootstrap()
            activityRevision != playbackRevision -> {
                val activity = repository.playbackActivity()
                val library = previous.getJSONObject("library")
                val updated = JSONObject(library, library.keys().asSequence().toList().toTypedArray())
                for (key in listOf("history", "positions")) updated.put(key, activity.getJSONArray(key))
                JSONObject(previous, previous.keys().asSequence().toList().toTypedArray()).put("library", updated)
            }
            else -> previous
        }
        cached = document
        libraryRevision = revision
        activityRevision = playbackRevision
        document
    }
}

private fun videoActivity(library: JSONObject?): Map<String, JSONObject> = buildMap {
    for (key in listOf("history", "positions")) {
        val rows = library?.optJSONArray(key) ?: continue
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            put(row.optString("mediaId", row.optString("subjectId")), row)
        }
    }
}

private val musicLibrarySectionOrder = listOf("Songs", "Albums", "Playlists", "Artists", "Music videos")
private val musicBrowseSectionOrder = listOf("Songs", "Artists", "Albums", "Playlists", "Music videos")
private val musicResultTypes = listOf("" to "All", "song" to "Songs", "artist" to "Artists", "album" to "Albums", "playlist" to "Playlists", "video" to "Videos")
private val videoResultTypes = listOf("" to "All", "video" to "Videos", "channel" to "Channels", "playlist" to "Playlists")
private val videoSortOptions = listOf("library" to "Library order", "title" to "Title", "creator" to "Channel", "duration" to "Duration", "newest" to "Newest", "oldest" to "Oldest")

private fun filterMediaRows(rows: List<MediaEntry>, query: String): List<MediaEntry> =
    if (query.isBlank()) rows else LocalLibrarySearch.filter(rows.map { it.source }, query).mapNotNull(MediaDocuments::entry)

@androidx.media3.common.util.UnstableApi
@Composable
fun MediaScreen(route: String, profileId: String, api: NativeApiClient, onBack: () -> Unit, offlineReadOnly: Boolean = false, initialVideoId: String? = null, onVideoConsumed: () -> Unit = {}, initialMusicExpanded: Boolean = false, onMusicExpandedConsumed: () -> Unit = {}, initialWatchExpanded: Boolean = false, onWatchExpandedConsumed: () -> Unit = {}, initialSearch: String? = null, onSearchConsumed: () -> Unit = {}, initialMediaItem: JSONObject? = null, onMediaItemConsumed: () -> Unit = {}, onStorage: (() -> Unit)? = null, onSettings: (() -> Unit)? = null, rootTab: Boolean = false, onDownloads: (() -> Unit)? = onStorage, networkAvailable: Boolean = true) {
    key(profileId, route, api.generation, offlineReadOnly, LocalScreenMemory.current) {
        val context = LocalContext.current.applicationContext
        val artwork = remember(context, profileId, api, api.generation, offlineReadOnly, networkAvailable) {
            MediaArtworkRepository(context, profileId, api, offlineReadOnly || !networkAvailable)
        }
        DisposableEffect(artwork) { onDispose { artwork.close() } }
        CompositionLocalProvider(LocalMediaArtworkRepository provides artwork) {
            CommunityPresentation(profileId, offlineReadOnly || !networkAvailable) {
            MediaScreenContent(route, profileId, api, onBack, offlineReadOnly, initialVideoId, onVideoConsumed, initialMusicExpanded, onMusicExpandedConsumed, initialWatchExpanded, onWatchExpandedConsumed, initialMediaItem, onMediaItemConsumed, initialSearch, onSearchConsumed, onStorage, onSettings, rootTab, onDownloads, networkAvailable)
            }
        }
    }
}

@androidx.media3.common.util.UnstableApi
@Composable
private fun MediaScreenContent(route: String, profileId: String, api: NativeApiClient, onBack: () -> Unit, offlineReadOnly: Boolean, initialVideoId: String?, onVideoConsumed: () -> Unit, initialMusicExpanded: Boolean, onMusicExpandedConsumed: () -> Unit, initialWatchExpanded: Boolean, onWatchExpandedConsumed: () -> Unit, initialMediaItem: JSONObject?, onMediaItemConsumed: () -> Unit, initialSearch: String?, onSearchConsumed: () -> Unit, onStorage: (() -> Unit)?, onSettings: (() -> Unit)?, rootTab: Boolean, onDownloads: (() -> Unit)?, networkAvailable: Boolean) {
    val context = LocalContext.current
    val libraryPreferences = remember(profileId) { MusicLibraryPreferences(context, profileId) }
    val videoPreferences = remember(profileId) { VideoBrowsePreferences(context, profileId) }
    val browse = rememberScreenValue(MediaBrowseState.Key) {
        MediaBrowseState(route, offlineReadOnly, if (route == "video") videoPreferences.filter(offlineReadOnly) else libraryPreferences.filter(offlineReadOnly), if (route == "video") videoPreferences.sort() else libraryPreferences.sort(), initialMusicExpanded)
    }
    browse.MediaScreenBody(route, profileId, api, onBack, offlineReadOnly, initialVideoId, onVideoConsumed,
        initialMusicExpanded, onMusicExpandedConsumed, initialWatchExpanded, onWatchExpandedConsumed,
        initialMediaItem, onMediaItemConsumed, initialSearch, onSearchConsumed, libraryPreferences, videoPreferences, onStorage, onSettings, rootTab, onDownloads, networkAvailable)
}

@androidx.media3.common.util.UnstableApi
@Composable
private fun MediaBrowseState.MediaScreenBody(route: String, profileId: String, api: NativeApiClient, onBack: () -> Unit, offlineReadOnly: Boolean, initialVideoId: String?, onVideoConsumed: () -> Unit, initialMusicExpanded: Boolean, onMusicExpandedConsumed: () -> Unit, initialWatchExpanded: Boolean, onWatchExpandedConsumed: () -> Unit, initialMediaItem: JSONObject?, onMediaItemConsumed: () -> Unit, initialSearch: String?, onSearchConsumed: () -> Unit, libraryPreferences: MusicLibraryPreferences, videoPreferences: VideoBrowsePreferences, onStorage: (() -> Unit)?, onSettings: (() -> Unit)?, rootTab: Boolean, onDownloads: (() -> Unit)?, networkAvailable: Boolean) {
    require(route == "music" || route == "video")
    val context = LocalContext.current
    val layout = LocalAppLayout.current
    val flip = LocalFlip.current
    var flipEditor by remember { mutableStateOf<String?>(null) }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val publicLinkNavigation = LocalPublicLinkNavigation.current
    val repository = remember(api, route) { MediaRepository(api, route) }
    val controller = remember(profileId) { MusicServiceController(context.applicationContext, profileId) }
    val scope = rememberCoroutineScope()
    val discovery = remember(api, route) { DiscoveryService(api, route) }
    var discoveryShelves by remember { mutableStateOf(emptyList<DiscoveryShelf>()) }
    var discoveryRevision by remember { mutableIntStateOf(0) }
    var consumedDiscoveryRevision by remember { mutableIntStateOf(0) }
    var discoveryRefreshing by remember { mutableStateOf(false) }
    var videoTheater by remember(profileId) { mutableStateOf(NativeSecurity.prefs(context).getBoolean("video-theater-$profileId", false)) }


    var activeVideo by remember(profileId) { mutableStateOf<MediaEntry?>(null) }
    LaunchedEffect(initialWatchExpanded, profileId) {
        if (initialWatchExpanded && route == "video") {
            activeVideo = NativeVideoSession.itemFor(profileId)
            onWatchExpandedConsumed()
        }
    }
    LaunchedEffect(destination, route) {
        if (route == "music" && destination !in setOf("library", "search", "discovery")) {
            destination = "library"; heading = "Your library"
        }
    }
    var librarySearchOpen by remember(profileId, route) { mutableStateOf(false) }
    var libraryQuery by remember(profileId, route) { mutableStateOf("") }
    val canSearchOnline = networkAvailable && !offlineReadOnly
    var savedLibraryMatches by remember(profileId, route) { mutableStateOf<List<MediaEntry>?>(null) }
    var librarySearchFailed by remember(profileId, route) { mutableStateOf(false) }
    var pins by remember(profileId, route) { mutableStateOf(emptyList<MediaEntry>()) }
    val librarySearchList = rememberLazyListState()
    var recommendationActions by remember { mutableStateOf(false) }
    var queueUndo by remember { mutableStateOf<MusicQueueUndo?>(null) }
    var queueNotice by remember { mutableStateOf("") }
    LaunchedEffect(queueUndo) { queueUndo?.let { pending ->
        kotlinx.coroutines.delay((pending.expiresAt - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0))
        if(queueUndo === pending) queueUndo = null
    } }
    LaunchedEffect(offlineReadOnly) {
        if (offlineReadOnly && route == "music" && libraryFilter !in setOf("cached", "downloaded")) libraryFilter = "cached"
        if (offlineReadOnly && route == "video") libraryFilter = "downloaded"
    }
    var musicLibraryRevision by remember(profileId, route, api, api.generation) { mutableIntStateOf(-1) }
    var playbackLibraryRevision by remember(profileId, route, api, api.generation) { mutableIntStateOf(0) }
    val libraryRead = remember(profileId, route, api, api.generation) { MediaLibraryRead() }
    var libraryRefreshFailed by remember { mutableStateOf(false) }
    var deviceRevision by remember { mutableIntStateOf(0) }
    var deviceReadFailed by remember { mutableStateOf(false) }
    var videoDownloads by remember(profileId, route) { mutableStateOf(emptyList<MediaEntry>()) }
    var videoJobStates by remember(profileId) { mutableStateOf<Map<String, List<String>>>(emptyMap()) }
    val searchFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    var actionsHintDismissed by remember(profileId) { mutableStateOf(libraryPreferences.actionsHintDismissed()) }
    var suggestionEditing by remember { mutableStateOf(false) }
    LaunchedEffect(canSearchOnline) {
        if (!canSearchOnline && activeCollection == null && !librarySearchOpen && query.isNotBlank() &&
            (destination == "search" || suggestionEditing)) {
            libraryQuery = query
            librarySearchOpen = true
            suggestionEditing = false
        }
    }
    var suggestionError by remember { mutableStateOf<String?>(null) }
    var suggestionRevision by remember { mutableIntStateOf(0) }
    var suggestions by remember { mutableStateOf(emptyList<MediaSearchSuggestion>()) }
    var clearingHistory by remember { mutableStateOf(false) }
    val metadataAttempts = remember { mutableSetOf<String>() }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var loadingLabel by remember { mutableStateOf("Music") }
    var menu by remember { mutableStateOf<MediaEntry?>(null) }
    var menuQueueIndex by remember { mutableStateOf<Int?>(null) }
    var menuShelf by remember { mutableStateOf<List<MediaEntry>?>(null) }
    fun showItemMenu(item: MediaEntry, queueIndex: Int? = null, shelf: List<MediaEntry>? = null) {
        menuShelf = shelf
        if (route == "music" && !actionsHintDismissed) {
            libraryPreferences.dismissActionsHint(); actionsHintDismissed = true
        }
        menuQueueIndex = queueIndex
        val known = if (shelf != null) null else entries.firstOrNull { it.occurrenceIdentity == item.occurrenceIdentity }
        menu = if (route == "music" && queueIndex == null && known != null && !item.source.has("manifestKey") && !librarySearchOpen && MediaDocuments.musicArtists(item).isEmpty()) known else item
    }
    var reorderMusicQueue by rememberSaveable { mutableStateOf(false) }
    var snapshot by remember { mutableStateOf(controller.snapshot()) }
    LaunchedEffect(initialMusicExpanded) { if (initialMusicExpanded) { expandedMusic = true; onMusicExpandedConsumed() } }
    var stayAwake by remember(profileId) { mutableStateOf(NativeSecurity.prefs(context).getBoolean("compose-music-stay-awake-$profileId", false)) }
    var fullscreenVideo by remember(profileId) { mutableStateOf(NativeSecurity.prefs(context).getBoolean("compose-music-fullscreen-video-$profileId", false)) }
    val listState = if (librarySearchOpen) librarySearchList else if (route == "music" && destination == "library" && heading == "Your library" && activeCollection == null)
        libraryListStates.getValue(libraryFilter) else browseListState
    var retryRead by remember { mutableStateOf<(() -> Unit)?>(null) }
    var details by remember { mutableStateOf<JSONObject?>(null) }
    var playlistTarget by remember { mutableStateOf<MediaEntry?>(null) }
    var playlistChoices by remember { mutableStateOf(emptyList<MediaEntry>()) }
    var removingPlaylistDownloads by remember { mutableStateOf<MediaEntry?>(null) }
    var deletingPlaylist by remember { mutableStateOf<MediaEntry?>(null) }
    var playlistName by remember { mutableStateOf<String?>(null) }
    var renamingPlaylist by remember { mutableStateOf<MediaEntry?>(null) }
    var removingDownload by remember { mutableStateOf<MediaEntry?>(null) }
    val journal = remember(profileId, route) { MediaOperationJournal(context, profileId, route) }
    var pendingOperation by remember(profileId, route) { mutableStateOf(journal.pending()) }
    var request by remember { mutableLongStateOf(0) }
    val anchor = if (flip) listOf(destination,libraryFilter,activeCollection?.id.orEmpty(),
        committedQuery,searchType,if (librarySearchOpen) libraryQuery else "",localQuery) else null
    val memory = remember(anchor) {
        if (anchor == null) FocusMemory({ lastFocus }, { lastFocus = it })
        else FocusMemory({ rowAnchors[anchor].orEmpty() }, { rowAnchors[anchor] = it })
    }
    val deviceId = NativeSecurity.prefs(context).getString(if (route == "music") LegacyMediaKeys.MUSIC_DEVICE_ID else LegacyMediaKeys.VIDEOS_DEVICE_ID, "").orEmpty()

    val lifecycleOwner = LocalLifecycleOwner.current
    val downloads = remember(profileId, deviceId, route) { MediaDownloads(context.applicationContext, profileId, deviceId, route) }

    LaunchedEffect(profileId, route, api.generation, musicLibraryRevision) {
        try { pins = MediaDocuments.page(repository.action("library-pins")) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Keep the last readable shortcuts. */ }
    }
    LaunchedEffect(librarySearchOpen, libraryQuery, musicLibraryRevision) {
        savedLibraryMatches = null
        librarySearchFailed = false
        val query = libraryQuery.trim()
        if (!librarySearchOpen || query.isEmpty()) return@LaunchedEffect
        kotlinx.coroutines.delay(180)
        librarySearchList.scrollToItem(0)
        try {
            savedLibraryMatches = MediaDocuments.page(repository.action("library-search", JSONObject().put("query", query)))
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { librarySearchFailed = true }
    }

    LaunchedEffect(profileId, route, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            launch {
                observeLocalMedia(
                    { callback -> com.vysp3r.anthology.local.LocalLibrary.observeChanges(context, route, positionOnly = true, callback = callback) },
                    refreshInitially = false,
                ) { playbackLibraryRevision++ }
            }
            observeLocalMedia({ callback -> com.vysp3r.anthology.local.LocalLibrary.observeChanges(context, route, callback = callback) }) {
                musicLibraryRevision++
            }
        }
    }


    fun load(title: String, append: Boolean = false, previousDestination: String = destination, recordHistory: Boolean = true, continuationCursor: String? = null, operation: suspend () -> JSONObject) {
        if (recordHistory && !append && (previousDestination == "discovery" || entries.isNotEmpty() || heading == "Your library" || heading == "Search music" || (route == "video" && browseLoaded))) {
            if (history.size >= 30) history.removeAt(0)
            history.add(MediaViewState(heading, entries, token, continuationPurpose, activeCollection, artistSections, listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset, memory.lastId, previousDestination, consumedCursors, autoContinue, browseMetadata, committedQuery, searchType, localQuery))
        }
        if (!append) {
            browseLoaded = false
            localQuery = ""; browseMetadata = JSONObject()
            consumedCursors = emptySet(); autoContinue = true
            activeCollection = null
            artistSections = emptyList()
            entries = emptyList(); token = ""; heading = title
        }
        val generation = ++request
        retryRead = {
            val collection = activeCollection
            load(title, append, previousDestination, recordHistory = false, continuationCursor = continuationCursor, operation = operation)
            activeCollection = collection
        }
        busy = true; loadingMore = append; error = null; loadingLabel = "Loading $title…"
        // scrollToItem can synchronously remeasure; explicitly retain UI-thread ownership
        // across asynchronous API completion rather than inheriting a caller dispatcher.
        scope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
            try {
                val page = operation()
                if (generation != request) return@launch
                val activity = watched
                val values = withContext(Dispatchers.Default) {
                    MediaDocuments.page(page).map { if (route == "video") MediaDocuments.watched(it, activity[it.id]) else it }
                }
                if (generation != request) return@launch
                if (route == "music") {
                    val incoming = musicArtistSections(page)
                    if (!append) artistSections = incoming
                    else {
                        val known = entries.map { "${it.type}:${it.id}" }.toSet()
                        val additions = incoming.map { (label, items) -> label to items.filterNot { "${it.type}:${it.id}" in known } }
                            .filter { it.second.isNotEmpty() }
                        artistSections = (artistSections + additions).groupBy { it.first }.map { (label, groups) ->
                            label to groups.flatMap { it.second }.distinctBy { "${it.type}:${it.id}" }
                        }
                    }
                }
                val knownIds = entries.map { it.occurrenceIdentity }.toSet()
                if (append && continuationCursor != null) consumedCursors = consumedCursors + continuationCursor
                autoContinue = !append || page.optBoolean("subscriptionRefreshPending") || values.any { it.occurrenceIdentity !in knownIds }
                entries = if (route == "video" && page.optString("continuationPurpose") == "subscriptions") {
                    values.distinctBy { it.occurrenceIdentity }
                        .sortedWith(compareByDescending<MediaEntry> { it.source.optLong("publishedAt") }.thenBy { it.id }).take(2000)
                } else if (append) (entries + values).distinctBy { it.occurrenceIdentity } else values
                heading = title
                if (!append) {
                    browseMetadata = page
                    activeCollection?.let { collection ->
                        val canonical = page.optString("id").takeIf { it.isNotBlank() } ?: collection.id
                        activeCollection = collection.copy(id = canonical, title = page.optString("title").takeIf { it.isNotBlank() } ?: collection.title, source = JSONObject(collection.source.toString()).put("id", canonical).apply { if (page.optBoolean("readOnly")) put("readOnly", true) })
                    }
                }
                browseLoaded = true
                if (!append) browseListState.scrollToItem(0)
                token = page.optString("continuation").takeUnless { it == "null" || it in consumedCursors }.orEmpty()
                continuationPurpose = page.optString("continuationPurpose", "browse")
            } catch (failure: CancellationException) { throw failure }
            catch (failure: Exception) { if (generation == request) error = requestFailureMessage(failure) }
            finally { if (generation == request) { busy = false; loadingMore = false } }
        }
    }
    fun effect(operation: suspend () -> Unit) {
        if (busy) return
        retryRead = null
        busy = true; error = null; loadingLabel = "Updating…"
        scope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
            try { operation() }
            catch (failure: CancellationException) { throw failure }
            catch (failure: Exception) { error = requestFailureMessage(failure, mayHaveChangedState = true) }
            finally { busy = false }
        }
    }
    fun isMusicSaved(collection: String, id: String) = MediaDocuments.objects(musicLibrary?.optJSONArray(collection))
        .any { it.optString("subjectId", it.optString("id")) == id }
    fun toggleMusicSignal(item: MediaEntry, kind: String, remove: Boolean) = effect {
        // Never replay an uncertain write. Refresh confirmed state before offering another toggle.
        musicLibrary = null
        try {
            repository.signal(item, kind, remove)
            if (kind == "like") withContext(Dispatchers.IO) {
                if (NativeSecurity.grant(context)?.optString("profileId") == profileId)
                    runCatching { com.vysp3r.anthology.PlaylistDownloads.refresh(context, periodic = false) }
            }
        }
        finally { musicLibraryRevision++; MusicPlaybackService.instance?.takeIf { it.snapshot().optString("profileId") == profileId }?.refreshLikedState() }
    }
    LaunchedEffect(profileId, route, offlineReadOnly, musicLibraryRevision, playbackLibraryRevision) {
        if (offlineReadOnly || musicLibraryRevision < 0) return@LaunchedEffect
        libraryRefreshFailed = false
        try {
            val data = libraryRead.read(musicLibraryRevision, playbackLibraryRevision, repository)
            if (route == "music") data.optJSONObject("settings")?.let {
                com.vysp3r.anthology.security.MediaPreferencesMigration.adoptVisualSetting(context, profileId, it)
            }
            musicLibrary = data.getJSONObject("library")
            if (route == "video") watched = videoActivity(musicLibrary)
            if (route == "video" && !(destination == "library" && activeCollection == null && libraryFilter != "downloaded")) entries = entries.map { entry ->
                val source = JSONObject(entry.source, entry.source.keys().asSequence().toList().toTypedArray()).apply { for (field in listOf("watched", "positionSeconds", "completed")) remove(field) }
                MediaDocuments.watched(entry.copy(source = source), watched[entry.id])
            }
            if (route == "video" && musicLibraryRevision >= 0 && destination == "library" && activeCollection == null) {
                val key = when (libraryFilter) { "recent" -> "history"; "channels" -> "follows"; "playlists" -> "playlists"; else -> "likes" }
                if (libraryFilter != "downloaded") entries = (MediaDocuments.library(data, key) + if (libraryFilter == "playlists") MediaDocuments.library(data, "savedPlaylists") else emptyList()).map { if (libraryFilter == "channels") it.copy(type = "channel", source = JSONObject(it.source.toString()).put("type", "channel")) else it }
            }
            if (route == "music" && musicLibraryRevision >= 0 && destination == "library" && activeCollection == null &&
                heading in setOf("likes", "follows", "albums", "savedPlaylists", "playlists", "history")) {
                entries = MediaDocuments.library(data, heading)
            }
        }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { libraryRefreshFailed = true }
    }
    // Keep rows through refresh. Store notifications are conflated while transfers write;
    // idle screens do no repeated scans, and resume resubscribes with a fresh authorized read.
    LaunchedEffect(downloads, offlineReadOnly, deviceRevision, destination, heading, libraryFilter, lifecycleOwner) {
        val localVideo = route == "video" && heading in setOf("Downloaded", "Cached")
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            observeLocalMedia(com.vysp3r.anthology.ManagedMediaStore::observeChanges) {
                try {
                    if (route == "music") {
                        val (refreshedCache, refreshedDownloads) = downloads.musicLibrary()
                        cachedItems = stableLocalMediaItems(cachedItems, cachedMusicSongs(refreshedCache))
                        downloadedItems = stableLocalMediaItems(downloadedItems, refreshedDownloads)
                        // Prefer a deliberate download when a song also has cache ranges.
                        deviceItems = (cachedItems.orEmpty() + downloadedItems.orEmpty()).associateBy { it.id }
                        if (heading == "Cached") entries = stableLocalMediaItems(entries, cachedItems.orEmpty())
                        if (heading == "Downloaded") entries = stableLocalMediaItems(entries, downloadedItems.orEmpty())
                        deviceReadFailed = false
                    } else {
                        val videos = downloads.list()
                        videoDownloads = stableLocalMediaItems(videoDownloads, videos)
                        deviceItems = videos.associateBy { it.id }
                        videoJobStates = if (offlineReadOnly) emptyMap() else downloads.downloadJobStates(videos)
                        if (localVideo) entries = stableLocalMediaItems(entries, if (heading == "Cached") downloads.list(cached = true) else videos)
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) {
                    if (route == "music") deviceReadFailed = true
                    if (route == "video" || heading == "Downloaded" || (heading == "Your library" && libraryFilter == "downloaded"))
                        error = "Download status could not be refreshed. Existing files are retained."
                }
            }
        }
    }
    LaunchedEffect(query, destination, suggestionEditing, canSearchOnline, activeVideo?.id, expandedMusic, suggestionRevision, activeCollection?.id) {
        suggestions = emptyList(); suggestionError = null
        if (!suggestionEditing || !canSearchOnline || activeVideo != null || expandedMusic || activeCollection != null || PublicLinks.looksLikeLink(query)) return@LaunchedEffect
        val requested = query.trim()
        try {
            if (requested.isNotEmpty()) kotlinx.coroutines.delay(100)
            val result = repository.action("suggestions", JSONObject().put("query", requested))
            val local = MediaSearchSuggestion.read(result.optJSONArray("suggestions"), "library")
            suggestions = local
            if (requested.length >= 2 && result.optBoolean("liveEnabled")) {
                kotlinx.coroutines.delay(250)
                val response = repository.action("live-search-suggestions", JSONObject().put("query", requested))
                val live = MediaSearchSuggestion.read(response.optJSONArray("suggestions"), "live")
                suggestions = MediaSearchSuggestion.merge(local, live)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            if (suggestions.isEmpty()) suggestionError = "Suggestions unavailable. You can still search."
        }
    }
    // Position updates replace history and positions but retain the catalog arrays.
    // Keep the ordered songs index and its pages when its input did not change.
    val libraryInput = when (libraryFilter) {
        "songs" -> musicLibrary?.optJSONArray("likes")
        "artists" -> musicLibrary?.optJSONArray("follows")
        "albums" -> musicLibrary?.optJSONArray("albums")
        "recent" -> musicLibrary?.optJSONArray("history")
        "cached" -> cachedItems
        "downloaded" -> downloadedItems
        else -> musicLibrary
    }
    val musicLibraryRows = remember(route, libraryInput, libraryFilter, librarySort) {
        if (route != "music") emptyList()
        else sortedMusicLibrary(when (libraryFilter) {
            "cached" -> cachedItems.orEmpty()
            "downloaded" -> downloadedItems.orEmpty()
            else -> musicLibraryItems(musicLibrary, libraryFilter)
        }, librarySort)
    }
    val filteredMusicLibrary = remember(musicLibraryRows, localQuery) { filterMediaRows(musicLibraryRows, localQuery) }
    fun currentLibraryItems(): List<MediaEntry> = filteredMusicLibrary
    fun openPublicLink(value: String): Boolean {
        if (!PublicLinks.looksLikeLink(value)) return false
        val target = try { PublicLinks.parse(value) } catch (failure: Exception) { error = failure.message; return true }
        if (target.mode != route && publicLinkNavigation != null) { publicLinkNavigation(target); return true }
        if (target.kind == "album" && route != "music") { error = "Open this album link in the Music tab."; return true }
        suggestionEditing = false; suggestions = emptyList(); keyboard?.hide()
        if (target.kind in setOf("song", "video")) effect {
            val document = repository.action("details", JSONObject().put("mediaId", target.id))
            val item = requireNotNull(document.optJSONObject("item")?.let(MediaDocuments::entry))
            if (route == "music") {
                controller.play(listOf(item.copy(type = "song")), 0, deviceId, position = (target.startSeconds ?: 0).toDouble())
                snapshot = controller.snapshot()
            } else {
                NativeVideoSession.open(context, profileId, item, listOf(item), deviceId, api, downloads, position = (target.startSeconds ?: 0) * 1000)
                activeVideo = item
            }
        } else {
            val item = requireNotNull(MediaDocuments.entry(JSONObject().put("id", target.id).put("type", if (target.kind == "artist" && route == "video") "channel" else if (target.kind == "channel" && route == "music") "artist" else target.kind).put("title", "Public ${target.kind}")))
            val previousDestination = destination; destination = "library"
            load(item.title, previousDestination = previousDestination) { repository.browse(item) }; activeCollection = item
        }
        return true
    }
    fun submitMediaSearch(submitted: String, type: String, title: String, previous: String, rememberQuery: Boolean) {
        var recordQuery = rememberQuery
        load(title, previousDestination = previous) {
            val record = recordQuery
            recordQuery = false
            repository.search(submitted, type, rememberQuery = record)
        }
        committedQuery = submitted
        searchType = type
    }
    fun searchMusic(value: String = query, type: String = searchType, rememberQuery: Boolean = true) {
        if (!canSearchOnline || busy) return
        if (openPublicLink(value)) return
        val submitted = value.trim().take(200)
        if (submitted.isBlank()) return
        query = submitted; suggestionEditing = false; suggestions = emptyList()
        val previousDestination = destination
        destination = "search"; keyboard?.hide()
        submitMediaSearch(submitted, type, "Search results", previousDestination, rememberQuery)
    }
    suspend fun videoPage(filter: String): JSONObject {
        if (filter == "discovery") return JSONObject()
        if (filter == "downloaded") return JSONObject().put("items", org.json.JSONArray(downloads.list().map { it.source }))
        val bootstrap = libraryRead.read(musicLibraryRevision.coerceAtLeast(0), playbackLibraryRevision, repository)
        musicLibrary = bootstrap.optJSONObject("library")
        watched = videoActivity(musicLibrary)
        return if (filter == "subscriptions") repository.action("subscriptions", JSONObject().put("cachedOnly", !canSearchOnline))
            else {
                val collection = when (filter) { "recent" -> "history"; "channels" -> "follows"; "playlists" -> "playlists"; else -> "likes" }
                JSONObject().put("items", org.json.JSONArray((MediaDocuments.library(bootstrap, collection) + if (filter == "playlists") MediaDocuments.library(bootstrap, "savedPlaylists") else emptyList()).map {
                    if (filter == "channels") JSONObject(it.source.toString()).put("type", "channel") else it.source
                }))
            }
    }
    var removal by remember(profileId,route,activeCollection?.id,api.generation) { mutableStateOf<PlaylistRemoval?>(null) }
    var removalNotice by remember(profileId,route) { mutableStateOf<String?>(null) }
    // Incoming commits refresh detached library views without changing active playback or queues.
    LaunchedEffect(profileId, route, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            com.vysp3r.anthology.sync.SyncEvents.libraryRevision.collectLatest { revision ->
                if (revision == 0L) return@collectLatest
                try {
                    val data = libraryRead.read(musicLibraryRevision.coerceAtLeast(0), playbackLibraryRevision, repository, force = true)
                    musicLibrary = data.optJSONObject("library")
                    if (route == "video") watched = videoActivity(musicLibrary)
                    val collection = activeCollection
                    if (collection?.source?.optBoolean("localPlaylist") == true) {
                        val existing = MediaDocuments.library(data, "playlists").firstOrNull { it.id == collection.id }
                        if (existing == null) {
                            if (removal != null) removalNotice = "This playlist was deleted. No changes were made."
                            activeCollection = null; entries = emptyList(); heading = "Playlists"
                        }
                        else { activeCollection = existing; heading = existing.title; entries = MediaDocuments.page(repository.browse(existing)) }
                    } else if (destination == "library" && activeCollection == null && route == "video" && libraryFilter != "subscriptions" && libraryFilter != "downloaded") {
                        val key = when (libraryFilter) { "recent" -> "history"; "channels" -> "follows"; "playlists" -> "playlists"; else -> "likes" }
                        entries = (MediaDocuments.library(data, key) + if (libraryFilter == "playlists") MediaDocuments.library(data, "savedPlaylists") else emptyList()).map { if (libraryFilter == "channels") it.copy(type = "channel", source = JSONObject(it.source.toString()).put("type", "channel")) else it }
                    } else if (collection?.source?.optBoolean("readOnly") == true) {
                        val saved = (MediaDocuments.library(data, "savedPlaylists") + MediaDocuments.library(data, "albums")).firstOrNull { it.id == collection.id }
                        if (saved == null) { activeCollection = null; entries = emptyList(); heading = "Saved collection removed" }
                        else { activeCollection = saved; entries = MediaDocuments.page(repository.browse(saved)) }
                    } else if (destination == "library" && heading in setOf("likes", "follows", "albums", "savedPlaylists", "playlists", "history")) {
                        entries = MediaDocuments.library(data, heading)
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { libraryRefreshFailed = true }
            }
        }
    }
    fun selectMusicFilter(selected: String) {
        suggestionEditing = false
        activeCollection = null
        localQuery = ""
        if (selected == "discovery") {
            destination = "discovery"
            heading = "Discover"
        } else {
            destination = "library"
            heading = "Your library"
            libraryFilter = selected
            libraryPreferences.saveFilter(selected)
            entries = emptyList()
            token = ""
        }
    }
    fun selectVideoFilter(filter: String) {
        if (offlineReadOnly && filter != "downloaded") return
        keyboard?.hide(); history.clear(); suggestions = emptyList(); suggestionEditing = false
        libraryFilter = filter; if (!offlineReadOnly) videoPreferences.saveFilter(filter)
        destination = when (filter) { "subscriptions" -> "subscriptions"; "discovery" -> "discovery"; else -> "library" }
        load(videoFilterHeading(filter), recordHistory = false) { videoPage(filter) }
    }
    fun searchVideos(value: String = query, type: String = searchType, rememberQuery: Boolean = true) {
        if (!canSearchOnline || busy) return
        if (openPublicLink(value)) return
        val submitted = value.trim().take(200)
        if (submitted.isBlank()) return
        query = submitted; suggestionEditing = false; suggestions = emptyList(); keyboard?.hide()
        val previous = destination; destination = "search"
        submitMediaSearch(submitted, type, "Search results", previous, rememberQuery)
    }
    fun focusMediaSearch() {
        if (flip) { flipEditor = if(canSearchOnline) "online" else "local"; return }
        librarySearchOpen = !canSearchOnline
        localQuery = ""
        scope.launch {
            listState.scrollToItem(0)
            androidx.compose.runtime.withFrameNanos { }
            runCatching { searchFocus.requestFocus() }
        }
    }
    suspend fun recordCollection(collection: MediaEntry?) {
        if (!offlineReadOnly && collection?.type in setOf("album", "playlist")) runCatching {
            repository.action("touch-collection", JSONObject().put("item", collection!!.source))
        }.onFailure { if (it is CancellationException) throw it }
    }
    fun browsable(item: MediaEntry) = canSearchOnline || item.source.optBoolean("localPlaylist") ||
        item.source.optBoolean("readOnly") || item.source.optBoolean("offlineCollection")
    fun open(item: MediaEntry) {
        if (!item.playable && item.available && !browsable(item)) {
            error = "Connect to the internet to open this collection."
            return
        }
        if (!item.available) { error = if (item.source.has("manifestKey")) "Download is incomplete. Resume it from Actions." else "This item is unavailable."; return }
        val fromLibrarySearch = librarySearchOpen
        if (fromLibrarySearch && !item.playable) librarySearchOpen = false
        if (item.playable && route == "music") effect {
            val visible = when {
                fromLibrarySearch || item.source.has("manifestKey") -> listOf(item)
                destination == "library" && activeCollection == null && heading == "Your library" -> currentLibraryItems()
                else -> filterMediaRows(entries, localQuery)
            }
            controller.playVisible(visible, item, deviceId, localOnly = !canSearchOnline || item.source.has("manifestKey"))
            snapshot = controller.snapshot(); recordCollection(activeCollection)
        } else if (item.playable) {
            NativeVideoSession.openSingle(context, profileId, item, deviceId, api, downloads)
            activeVideo = item
            scope.launch { recordCollection(activeCollection) }
        } else {
            expandedMusic = false; musicQueueExpanded = false; activeVideo = null
            val previousDestination = destination
            destination = "library"
            load(item.title, previousDestination = previousDestination) {
                if (item.source.optBoolean("offlineCollection")) JSONObject().put("items", item.source.getJSONArray("items"))
                else repository.browse(item)
            }
            activeCollection = item
        }
    }
    fun playShelf(tracks: List<MediaEntry>, selected: Int) = effect {
        val item = tracks[selected]
        val position = MediaDocuments.resumeSeconds(item)
        if (route == "music") {
            controller.play(tracks, selected, deviceId, position = position.toDouble(), localOnly = !canSearchOnline)
            snapshot = controller.snapshot()
        } else {
            NativeVideoSession.open(context, profileId, item, tracks, deviceId, api, downloads, position = position * 1000L)
            activeVideo = item
        }
    }
    val shelvesContent: @Composable () -> Unit = {
        if (flip && !canSearchOnline) Text("Offline · only saved media can play")
        DiscoveryShelves(discoveryShelves, ::open, { showItemMenu(it) }, !busy, ::playShelf,
            { item, tracks -> showItemMenu(item, shelf = tracks) }, playCardInOrder = route == "music",
            available = { item -> canSearchOnline || deviceItems?.get(item.id)?.available == true }) { item, modifier ->
            MediaArtwork(item, profileId, route, api, !canSearchOnline, modifier)
        }
    }
    fun playCollection(collection: MediaEntry?, shuffle: Boolean) = effect {
        val tracks = (if (collection != null && collection.id == activeCollection?.id && localQuery.isNotBlank()) filterMediaRows(entries, localQuery).filter { it.playable }
            else if (collection?.source?.optBoolean("offlineCollection") == true) MediaDocuments.page(collection.source).filter { it.playable }
            else if (collection != null && !offlineReadOnly) repository.collection(collection)
            else (if (heading == "Your library") currentLibraryItems() else filterMediaRows(entries, localQuery)).filter { it.playable && it.available })
            .let { if (shuffle) it.shuffled() else it }
        require(tracks.isNotEmpty()) { "No available tracks in this collection." }
        if (route == "music") { controller.play(tracks, 0, deviceId, localOnly = !canSearchOnline || (collection == null && libraryFilter in setOf("downloaded", "cached")) || collection?.source?.optBoolean("offlineCollection") == true); snapshot = controller.snapshot() }
        else { NativeVideoSession.open(context, profileId, tracks.first(), tracks, deviceId, api, downloads); activeVideo = tracks.first() }
        recordCollection(collection)
    }
    fun browseRelated(item: MediaEntry) {
        expandedMusic = false; musicQueueExpanded = false
        val previousDestination = destination; destination = "library"
        load("Related music", previousDestination = previousDestination) { repository.action("related", JSONObject().put("mediaId", item.id)) }
    }
    fun startMusicRadio(item: MediaEntry) {
        expandedMusic = false; musicQueueExpanded = false
        val previousDestination = destination; destination = "library"
        load("${item.title} radio", previousDestination = previousDestination) {
            val ticket = request
            val seed = if (item.playable) item else repository.collection(item).firstOrNull { it.playable }
                ?: error("No available song was found for this radio.")
            val document = libraryRead.read(musicLibraryRevision.coerceAtLeast(0), playbackLibraryRevision, repository)
            val candidates = if (canSearchOnline) MediaDocuments.page(repository.radio(seed))
                else discovery.local(document).flatMap { it.items }.filter { deviceItems?.get(it.id)?.available == true }
            check(ticket == request) { "Music view changed." }
            val order = radioOrder(seed, candidates, document)
            val upcoming = order.drop(1)
            val current = controller.snapshot()
            if (current != null && current.optString("state") == "playing" && current.optJSONObject("item")?.optString("id") == seed.id && current.optBoolean("localOnly") == !canSearchOnline) {
                val index = current.getInt("index")
                val prefix = MediaDocuments.objects(current.optJSONArray("items")).take(index + 1)
                controller.command("queue", JSONObject().put("items", org.json.JSONArray(prefix + upcoming.map(MediaDocuments::musicQueueItem))).put("index", index))
            } else controller.play(order, 0, deviceId, localOnly = !canSearchOnline)
            snapshot = controller.snapshot()
            JSONObject().put("items", org.json.JSONArray(order.map { it.source }))
        }
    }
    fun enqueueMusic(item: MediaEntry, next: Boolean) = effect {
        val current = controller.snapshot()
        if (current == null || current.optString("state") == "stopped") controller.play(listOf(item), 0, deviceId, localOnly = !canSearchOnline)
        else {
            val queue = MediaDocuments.objects(current.optJSONArray("items")).toMutableList()
            val index = current.getInt("index")
            require(index in queue.indices) { "Queue is full or unavailable." }
            val lastExplicit = queue.indexOfLast { !MusicAutoplay.suggested(it) }
            queue.add(if (next) index + 1 else maxOf(index, lastExplicit) + 1, MediaDocuments.musicQueueItem(item))
            controller.command("queue", JSONObject().put("items", org.json.JSONArray(queue)).put("index", index))
        }
        snapshot = controller.snapshot()
    }
    LaunchedEffect(profileId, route, initialSearch) {
        val value = initialSearch ?: return@LaunchedEffect
        if (!canSearchOnline) {
            libraryQuery = value.trim().take(200)
            librarySearchOpen = true
            onSearchConsumed()
            return@LaunchedEffect
        }
        if (value.isNotBlank() && !openPublicLink(value)) {
            val previous = destination
            query = value.trim().take(200); destination = "search"
            submitMediaSearch(query, searchType, "Search", previous, rememberQuery = true)
        }
        onSearchConsumed()
    }
    LaunchedEffect(profileId, route) {
        if (initialVideoId != null || initialMediaItem != null || initialSearch != null) return@LaunchedEffect
        if (browseLoaded) return@LaunchedEffect
        if (route == "video") {
            destination = when (libraryFilter) { "subscriptions" -> "subscriptions"; "discovery" -> "discovery"; else -> "library" }
            load(videoFilterHeading(libraryFilter), recordHistory = false) { videoPage(libraryFilter) }
        } else if (offlineReadOnly) effect { entries = downloads.list(); browseLoaded = true; heading = "Your library"; token = "" }
        else {
            heading = "Your library"
            browseLoaded = true
        }
        val restorationRequest = request
        if (route == "video" && NativeVideoSession.itemFor(profileId) == null) {
            val saved = withContext(Dispatchers.IO) { com.vysp3r.anthology.security.MediaPreferencesMigration.savedQueue(context, profileId, "video") }
            if (saved != null) runCatching {
                val copies = downloads.list(deduplicate = false)
                val (restored, selectedIndex) = withContext(Dispatchers.Default) {
                    restoreOrder(saved,false,offlineReadOnly,copies)
                } ?: return@runCatching
                val selected = restored[selectedIndex]
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
                    if (request != restorationRequest || NativeVideoSession.itemFor(profileId) != null) return@withContext
                    NativeVideoSession.open(context, profileId, selected, restored, deviceId, api, downloads,
                        paused = true, position = (saved.optDouble("position", 0.0) * 1000).toLong())
                }
            }.onFailure {
                if (it is CancellationException) throw it
                error = "Saved video queue could not be restored."
            }
        }
        if (route == "music" && controller.snapshot() == null) {
            val saved = withContext(Dispatchers.IO) { com.vysp3r.anthology.security.MediaPreferencesMigration.savedQueue(context, profileId, "music") }
            if (saved != null) runCatching {
                val needsCopies = offlineReadOnly || MediaDocuments.objects(saved.getJSONArray("items")).any { it.has("manifestKey") }
                val copies = if (needsCopies) downloads.list(deduplicate = false) +
                    downloads.list(cached = true, deduplicate = false) else emptyList()
                val (restored, selectedIndex) = withContext(Dispatchers.Default) {
                    restoreOrder(saved,true,offlineReadOnly,copies)
                } ?: return@runCatching
                if (request != restorationRequest || controller.snapshot() != null) return@runCatching
                controller.play(restored, selectedIndex, deviceId, paused = true, position = saved.optDouble("position", 0.0), localOnly = !canSearchOnline)
                snapshot = controller.snapshot()
            }.onFailure { error = "Saved queue is available, but playback could not be restored." }
        }
    }
    LaunchedEffect(initialMediaItem, profileId, route) {
        val requested = initialMediaItem ?: return@LaunchedEffect
        val ticket = ++request
        busy = true
        try {
            val requestedKey = requested.optString("manifestKey")
            val cached = route == "music" && requested.optBoolean("automaticCache")
            val selected = downloads.list(cached = cached, deduplicate = false).firstOrNull {
                it.id == requested.optString("id") && it.available &&
                    (requestedKey.isBlank() || requestedKey == it.source.optString("manifestKey"))
            } ?: error("This download is no longer available")
            if (ticket != request) return@LaunchedEffect
            destination = "library"
            val section = if (cached) "cached" else "downloaded"
            libraryFilter = section
            activeCollection = null
            heading = if (route == "music") "Your library" else "Downloaded"
            entries = if (route == "video") downloads.list() else emptyList()
            token = ""
            browseLoaded = true
            if (route == "music") {
                val media = downloads.musicLibrary()
                cachedItems = media.first
                downloadedItems = media.second
                controller.play(listOf(selected), 0, deviceId, localOnly = true)
                snapshot = controller.snapshot()
            } else {
                NativeVideoSession.openSingle(context, profileId, selected, deviceId, api, downloads)
                activeVideo = selected
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure.message ?: "Download unavailable" }
        finally { if (ticket == request) busy = false; onMediaItemConsumed() }
    }
    LaunchedEffect(initialVideoId, profileId, route) {
        val selectedId = initialVideoId ?: return@LaunchedEffect
        val ticket = ++request
        busy = true
        try {
            require(canSearchOnline && selectedId.matches(Regex("[A-Za-z0-9_-]{11}"))) { "Video cannot be opened in this mode." }
            val document = if (route == "music") repository.action("formats", JSONObject().put("mediaId", selectedId).put("deviceId", deviceId).put("purpose", "playback"))
                else repository.action("details", JSONObject().put("mediaId", selectedId))
            val selected = requireNotNull(document.optJSONObject("item")?.let(MediaDocuments::entry))
            require(selected.id == selectedId && selected.playable)
            if (ticket != request) return@LaunchedEffect
            entries = listOf(selected); heading = selected.title; token = ""
            if (route == "music") {
                controller.play(listOf(selected), 0, deviceId, localOnly = false)
                snapshot = controller.snapshot()
            } else { NativeVideoSession.openSingle(context, profileId, selected, deviceId, api, downloads); activeVideo = selected }
            onVideoConsumed()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { if (ticket == request) { error = requestFailureMessage(failure); onVideoConsumed() } }
        finally { if (ticket == request) busy = false }
    }
    LaunchedEffect(snapshot?.optLong("likeRevision", 0)) {
        if (route == "music" && snapshot?.optLong("likeRevision", 0) != 0L) musicLibraryRevision++
    }
    DisposableEffect(profileId, route, lifecycleOwner) {
        val listener: (JSONObject) -> Unit = { value -> if (value.optString("profileId") == profileId) snapshot = value }
        if (route == "music") { NativeMusicCoordinator.attach(context.applicationContext, profileId, api); MusicPlaybackService.observer = listener; controller.visible(true) }
        val lifecycle = LifecycleEventObserver { _, event ->
            if (route == "music") {
                if (event == Lifecycle.Event.ON_START) controller.visible(true)
                if (event == Lifecycle.Event.ON_STOP) controller.visible(false)
            }
        }
        lifecycleOwner.lifecycle.addObserver(lifecycle)
        onDispose {
            request++
            lifecycleOwner.lifecycle.removeObserver(lifecycle)
            if (route == "music") {
                controller.visible(false)
                if (MusicPlaybackService.observer === listener) MusicPlaybackService.observer = null
            }
        }
    }
    LaunchedEffect(destination, canSearchOnline, libraryRead, musicLibraryRevision, playbackLibraryRevision, discoveryRevision) {
        if (destination != "discovery") return@LaunchedEffect
        discoveryRefreshing = true
        try {
            val document = libraryRead.read(musicLibraryRevision.coerceAtLeast(0), playbackLibraryRevision, repository)
            discoveryShelves = discovery.local(document)
            val manualRefresh = discoveryRevision != consumedDiscoveryRevision
            consumedDiscoveryRevision = discoveryRevision
            discoveryShelves = discovery.feed(document, refresh = manualRefresh, offline = !canSearchOnline)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Keep useful previously loaded shelves. */ }
        finally { discoveryRefreshing = false }
    }
    fun closeVideo() {
        NativeVideoSession.cancelPending()
        activeVideo = null
    }
    val back: () -> Unit = {
        val cancelledMusic = route == "music" && PlaybackHandoff.musicPending
        if (cancelledMusic) PlaybackHandoff.cancelMusic()
        suggestionEditing = false; suggestions = emptyList()
        when {
            activeVideo != null -> closeVideo()
            expandedMusic && musicQueueExpanded -> musicQueueExpanded = false
            expandedMusic -> expandedMusic = false
            cancelledMusic -> Unit
            librarySearchOpen -> { librarySearchOpen = false; if (!canSearchOnline) libraryQuery = "" }
            history.isNotEmpty() -> {
                request++
                val previous = history.removeAt(history.lastIndex)
                localQuery = previous.filterQuery; browseMetadata = previous.metadata
                committedQuery = previous.submitted; query = previous.submitted; searchType = previous.resultType
                consumedCursors = previous.consumedCursors; autoContinue = previous.autoContinue; loadingMore = false
                destination = previous.destination
                heading = previous.title; entries = previous.items; token = previous.continuation
                continuationPurpose = previous.purpose; activeCollection = previous.collection; artistSections = previous.sections; browseLoaded = true; busy = false; error = null; retryRead = null
                scope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
                    if (route != "music" || previous.title != "Your library")
                        browseListState.scrollToItem(previous.scrollIndex, previous.scrollOffset)
                    withFrameNanos { }
                    if (!flip) {
                        memory.record(previous.focusedId)
                        memory.restore(previous.focusedId.ifBlank { previous.items.firstOrNull()?.occurrenceIdentity.orEmpty() })
                    }
                }
            }
            else -> onBack()
        }
    }
    androidx.activity.compose.BackHandler((route == "music" && PlaybackHandoff.musicPending) || activeVideo != null || expandedMusic || librarySearchOpen || history.isNotEmpty()) { back() }
    val playing = snapshot?.takeIf { route == "music" && it.optString("state") != "stopped" && it.optJSONObject("item") != null }
    fun openQueued(index: Int, expected: MediaEntry) {
        val current = if (route == "music") controller.snapshot() else null
        val queue = if (route == "music") MediaDocuments.objects(current?.optJSONArray("items")).mapNotNull(MediaDocuments::entry)
            else NativeVideoSession.queueFor(profileId)
        val item = queue.getOrNull(index) ?: return
        val occurrence = expected.source.optString("queueOccurrence")
        if ((route == "video" && item !== expected) || item.id != expected.id || (occurrence.isNotBlank() && item.source.optString("queueOccurrence") != occurrence)) {
            error = "Queue changed. Open the item actions again."; return
        }
        if (route == "music") {
            if (current?.optInt("index", -1) != index) effect {
                controller.play(queue, index, deviceId, localOnly = !canSearchOnline)
                snapshot = controller.snapshot()
            }
        } else effect {
            NativeVideoSession.selectQueued(profileId, index, item)
            activeVideo = item
        }
    }
    val searchDownloads = if (route == "music") downloadedItems.orEmpty() else videoDownloads
    val libraryMatches = remember(savedLibraryMatches, searchDownloads, libraryQuery) {
        savedLibraryMatches?.let { saved ->
            val local = filterMediaRows(searchDownloads.filter { it.available }, libraryQuery.trim())
            (local + saved).distinctBy { it.type to it.id }
        }
    }
    val libraryRoot = !librarySearchOpen && route == "music" && destination == "library" && activeCollection == null && heading == "Your library"
    val canClearRecent = !librarySearchOpen && destination == "library" && libraryFilter == "recent" && activeCollection == null && !offlineReadOnly
    val libraryRows = if (libraryRoot) currentLibraryItems() else emptyList()
    val rawRows = if (librarySearchOpen) libraryMatches.orEmpty() else if (destination == "discovery") emptyList() else if (libraryRoot) libraryRows else entries
    val searchable = activeCollection != null || destination == "library"
    val showingResults = destination == "search"
    val showLocalSearch = librarySearchOpen || !canSearchOnline
    val sortVideos = route == "video" && destination == "library" && activeCollection == null
    val rows = remember(removal, rawRows, searchable, libraryRoot, localQuery, sortVideos, librarySort, librarySearchOpen) {
        val filtered = if (searchable && !libraryRoot && !librarySearchOpen) filterMediaRows(rawRows, localQuery) else rawRows
        if (removal != null) filtered.filterNot { it.occurrenceIdentity == removal?.entry }
        else if (sortVideos) LocalLibrarySearch.sort(filtered.map { it.source }, librarySort).mapNotNull(MediaDocuments::entry) else filtered
    }
    val density = LocalDensity.current
    var viewportWidthPx by remember { mutableIntStateOf(0) }
    val availableWidth = minOf(with(density) { viewportWidthPx.toDp() }, 1440.dp) - 32.dp
    val tvVideoColumns = (availableWidth / (280.dp * density.fontScale.coerceAtLeast(1f))).toInt().coerceIn(1, 3)
    val tvMusicColumns = (availableWidth / (360.dp * density.fontScale.coerceAtLeast(1f))).toInt().coerceIn(1, 2)
    val rowColumns = when { route != "video" -> 1; layout == AppLayout.Tv -> tvVideoColumns; layout == AppLayout.Tablet -> 2; else -> 1 }
    val videoRows = remember(rows, rowColumns, route) { if (route == "video") rows.chunked(rowColumns) else emptyList() }
    val musicSections = remember(rows, artistSections, activeCollection?.type, libraryRoot, libraryFilter, destination, heading, localQuery, route, librarySearchOpen) {
        when {
            route != "music" -> emptyList()
            librarySearchOpen -> listOf("" to rows)
            activeCollection?.type == "artist" -> artistSections.ifEmpty { rows.groupBy(::musicSection).toList() }
                .map { (label, values) -> label to filterMediaRows(values, localQuery) }
            libraryRoot && libraryFilter == "all" -> rows.groupBy(::musicSection).toList()
                .sortedBy { (name, _) -> musicLibrarySectionOrder.indexOf(name) }
            activeCollection != null || destination == "library" || heading.endsWith(" radio") -> listOf("" to rows)
            else -> rows.groupBy(::musicSection).toList().sortedBy { (name, _) -> musicBrowseSectionOrder.indexOf(name) }
        }
    }
    var showPins by remember { mutableStateOf(false) }
    if (showPins) AdaptiveActionMenu("Pinned", pins.map { pin ->
        MenuAction("${pin.type}:${pin.id}", pin.title) { open(pin) }
    }, { showPins = false })
    val showMusicMiniPlayer = MiniPlayerSelection.shows(profileId, "music") && playing?.optString("state") != "ended"
    val failedHandoff = route == "music" && playing?.optString("state") == "error" &&
        MiniPlayerSelection.shows(profileId, "video")
    val screenActions: @Composable ColumnScope.() -> Unit = {
        if (playing != null) Box(Modifier.padding(bottom = 8.dp)) {
            FloatingMusicPlayer(playing, onExpand = { expandedMusic = true },
                onCommand = { command -> try { controller.command(command) } catch (failure: Exception) { error = requestFailureMessage(failure) } },
                artwork = { MusicMiniPlayerArtwork(playing, profileId, api, offlineReadOnly) })
        }
    }
    if (failedHandoff) {
        val failure = requireNotNull(playing)
        val dismiss = { controller.command("pause") }
        AlertDialog(onDismissRequest = dismiss,
            title = { Text("Song unavailable") },
            text = { Text(failure.optString("error")) },
            confirmButton = { TextButton(onClick = { controller.command("play") }) { Text("Retry") } },
            dismissButton = { TextButton(onClick = dismiss) { Text("Close") } })
    }
    Box(Modifier.fillMaxSize().onSizeChanged { viewportWidthPx = it.width }) {
    val header: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {

        if (requestStatusVisible(error.orEmpty(), isError = true)) {
            RequestStatus(error.orEmpty(), isError = true)
            if (retryRead != null) TextButton(enabled = !busy, onClick = { retryRead?.invoke() }) { Text("Try again") }
        }
        if (!flip && activeCollection == null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                AppSearchField(
                    if (showLocalSearch) libraryQuery else query,
                    { value ->
                        if (showLocalSearch) {
                            libraryQuery = value.take(200)
                            librarySearchOpen = true
                        } else {
                            query = value.take(200)
                            suggestionEditing = true
                        }
                    },
                    label = if (showLocalSearch) "Search your library" else if (route == "music") "Search music" else "Search videos",
                    modifier = Modifier.weight(1f).focusRequester(searchFocus).onFocusChanged {
                        if (it.isFocused && !showLocalSearch) suggestionEditing = true
                    },
                    onSearch = { if (showLocalSearch) keyboard?.hide() else if (route == "music") searchMusic() else searchVideos() })
                if (canSearchOnline) {
                    MediaIconButton(
                        if (showLocalSearch) "Search online" else "Search library",
                        if (showLocalSearch) Icons.Default.Language else Icons.Default.Bookmarks,
                    ) {
                        librarySearchOpen = !librarySearchOpen
                        suggestionEditing = false
                        scope.launch { withFrameNanos { }; searchFocus.requestFocus() }
                    }
                }
            }
            if (!canSearchOnline && librarySearchOpen) {
                TextButton(onClick = { librarySearchOpen = false; libraryQuery = ""; keyboard?.hide() }) { Text("Back to browsing") }
            }
        }
        if (suggestionEditing && !showLocalSearch) {
            MediaSearchSuggestions(suggestions, enabled = !busy,
                onSelect = { value -> if (route == "music") searchMusic(value) else searchVideos(value) },
                onRemove = { value -> scope.launch {
                    try {
                        repository.action("remove-search-query", JSONObject().put("query", value))
                        suggestionRevision++
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { suggestionError = "Recent search could not be removed." }
                } })
            suggestionError?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
        if (librarySearchOpen) {
            if (libraryQuery.isBlank()) {
                Text(if (route == "music") "Find saved songs, albums, artists, playlists, or downloads."
                    else "Find saved videos, channels, playlists, or downloads.", style = MaterialTheme.typography.bodySmall)
            } else when {
                librarySearchFailed -> RequestStatus("Could not search this library.", isError = true)
                libraryMatches == null -> RequestStatus("Searching your library…")
                libraryMatches.orEmpty().isEmpty() -> RequestStatus("No matches in your library.")
            }
        } else {
        if (showingResults && canSearchOnline) {
            val resultTypes = if (route == "music") musicResultTypes else videoResultTypes
            ChoiceAction("Result type", resultTypes.firstOrNull { it.first == searchType }?.second ?: "All", resultTypes.map { (type, label) ->
                MenuAction(type.ifBlank { "all" }, label, selected = type == searchType) {
                    if (route == "music") searchMusic(committedQuery, type, rememberQuery = false)
                    else searchVideos(committedQuery, type, rememberQuery = false)
                }
            }, enabled = !busy)
        } else if (activeCollection == null) {
            if (route == "music") {
                val choices = if (offlineReadOnly) musicLibraryFilters.filter { it.first in setOf("cached", "downloaded") }
                    else listOf("discovery" to "Discover") + musicLibraryFilters
                MusicChoices(choices, if (destination == "discovery") "discovery" else libraryFilter,
                    groupedLibrary = true, startAtSelected = false) { selected ->
                    selectMusicFilter(selected)
                }
            }
            if (route == "video") MusicChoices(videoBrowseFilters, libraryFilter, enabled = !busy, groupedLibrary = true,
                choiceEnabled = { !offlineReadOnly || it == "downloaded" }, onSelect = ::selectVideoFilter)
        }
        if (destination == "discovery") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("Recommendations", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                IconButton(enabled = canSearchOnline && !discoveryRefreshing, onClick = {
                    musicLibraryRevision++
                    discoveryRevision++
                }, modifier = Modifier.directionalFocusTarget()) {
                    Icon(Icons.Default.Refresh, if (discoveryRefreshing) "Refreshing recommendations" else "Refresh recommendations")
                }
                MediaIconButton("Recommendation actions", Icons.Default.MoreVert) { recommendationActions = true }
            }
            if (!canSearchOnline) Text("Offline · only saved media can play")
            else if (discovery.offline) Text("Provider refresh unavailable. Showing saved and cached recommendations.", style = MaterialTheme.typography.bodySmall)
        }
        if (sortVideos) ChoiceAction("Sort", videoSortOptions.firstOrNull { it.first == librarySort }?.second ?: "Library order", videoSortOptions.map { (id, label) ->
            MenuAction(id, label, selected = id == librarySort) { librarySort = id; videoPreferences.saveSort(id) }
        })
        if (route == "video") activeCollection?.let { collection ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text(collection.title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = { showItemMenu(collection) }, enabled = !busy, modifier = Modifier.directionalFocusTarget()) {
                    Icon(Icons.Default.MoreVert, "Collection actions")
                }
            }
        }
        activeCollection?.takeIf { canSearchOnline && route == "video" && it.type == "channel" }?.let { channel ->
            fun choices(key: String) = browseMetadata.optJSONArray(key)?.let { values -> (0 until values.length()).map { values.optString(it) }.filter { it.isNotBlank() } }.orEmpty()
            val tabs = choices("tabs")
            if (tabs.isNotEmpty()) MusicChoices(tabs.map { it to when(it) { "videos" -> "Videos"; "livestreams", "streams" -> "Live"; "playlists" -> "Playlists"; else -> it } }, browseMetadata.optString("selectedTab"), enabled = !busy) { tab ->
                load(channel.title, recordHistory = false) { repository.browse(channel, tab) }; activeCollection = channel
            }
            val sorts = choices("sorts")
            if (sorts.size > 1) MusicChoices(sorts.map { it to it.replaceFirstChar(Char::uppercase) }, browseMetadata.optString("selectedSort", "newest"), enabled = !busy) { sort ->
                val tab = browseMetadata.optString("selectedTab", "videos")
                load(channel.title, recordHistory = false) { repository.browse(channel, tab, sort) }; activeCollection = channel
            }
        }
        if (activeCollection == null && destination != "discovery" && heading !in setOf("Your library", "Videos", "Music")) Text(if (route == "music") when (heading) {
            "likes" -> "Liked songs"; "follows" -> "Artists"; "savedPlaylists" -> "Saved playlists"
            "playlists" -> "Your playlists"; "albums" -> "Albums"; "history" -> "Recently played"
            else -> heading
        } else heading, style = if (layout in setOf(AppLayout.Compact, AppLayout.Tv)) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineSmall)
        if (libraryRoot) {
            MusicLibrarySummary(libraryRows.size, libraryFilter, librarySort, musicLibrary != null || libraryFilter in setOf("cached", "downloaded")) { id ->
                librarySort = id; libraryPreferences.saveSort(id)
                scope.launch { listState.scrollToItem(0) }
            }
            if(libraryFilter == "cached") Text("Temporary cache plays offline but may be removed to make space. Download songs you want to keep.", style=MaterialTheme.typography.bodySmall)
            if(libraryFilter == "downloaded") Text("Downloads stay on this device until you remove them.", style=MaterialTheme.typography.bodySmall)
            if(libraryFilter == "recent") Text("Library order shows your recently played music first.", style=MaterialTheme.typography.bodySmall)
            if ((networkAvailable || libraryRows.isNotEmpty() || offlineReadOnly) && libraryFilter in setOf("cached", "downloaded", "songs", "recent")) {
                MusicLibraryPlaybackControls(libraryRows, busy, onPlay = { shuffle ->
                    effect {
                        val tracks = currentLibraryItems().filter { it.playable && it.available }
                            .let { if (shuffle) it.shuffled() else it }
                        require(tracks.isNotEmpty()) { "No available songs in this collection." }
                        controller.play(tracks, 0, deviceId,
                            localOnly = !canSearchOnline || libraryFilter in setOf("cached", "downloaded"))
                        snapshot = controller.snapshot()
                    }
                }, downloadAction = {
                    if (libraryFilter == "songs" && canSearchOnline) LikedMusicDownloads(profileId, deviceId, busy, libraryRows.takeIf { musicLibrary != null }) {
                        deviceRevision++
                    }
                })
            }
            if (libraryFilter == "playlists" && !offlineReadOnly) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(enabled = !busy && pendingOperation == null, onClick = { playlistName = "" }) {
                        Icon(Icons.Default.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("New playlist")
                    }
                }
            }
        }
        if (destination == "library" && heading == "Playlists" && activeCollection == null && !offlineReadOnly) {
            FocusAction("Create playlist", enabled = !busy && pendingOperation == null,
                onClick = { playlistName = "" }, leadingIcon = { Icon(Icons.Default.Add, null) })
        }
        if (route == "music" && activeCollection != null) {
            val collection = activeCollection!!
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                if (layout != AppLayout.Compact) MediaArtwork(collection, profileId, route, api, offlineReadOnly,
                    Modifier.size(if (layout == AppLayout.Phone) 112.dp else 160.dp)
                        .clip(if (collection.type == "artist") androidx.compose.foundation.shape.CircleShape else MaterialTheme.shapes.large))
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(musicSection(collection).removeSuffix("s").uppercase(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    Text(collection.title, style = MaterialTheme.typography.titleMedium)
                    if (!busy && entries.any { it.playable }) Text("${entries.count { it.playable }}${if (token.isNotBlank()) "+" else ""} songs",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!offlineReadOnly && !collection.source.optBoolean("offlineCollection") && collection.type == "album") MediaDocuments.musicArtists(collection).firstOrNull()?.let { artist ->
                        TextButton(enabled = !busy, onClick = { open(artist) }) { Text("Go to artist") }
                    }
                }
                if (collection.type != "artist") MediaIconButton("Collection actions", Icons.Default.MoreVert) { showItemMenu(collection) }
            }
        }
        if (activeCollection != null) {
            if (activeCollection?.source?.optBoolean("readOnly") == true) Text("Saved playlist · read-only", style = MaterialTheme.typography.bodySmall)
            AppSearchField(localQuery, { localQuery = it.take(200) }, label = "Search this playlist or collection", onSearch = { keyboard?.hide() })
        }
        if (route == "music" && libraryRefreshFailed) {
            Text("Library status unavailable.", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { musicLibraryRevision++ }, enabled = !busy) { Text("Refresh library status") }
        }
        if (!flip && route == "music" && rows.any { it.playable } && !actionsHintDismissed) MusicActionsHint {
            libraryPreferences.dismissActionsHint(); actionsHintDismissed = true
        }
        if (canClearRecent) FocusAction("Clear history", onClick = { clearingHistory = true })
        if (busy) {

            if (entries.isEmpty()) { if (route == "music") MusicLoadingPlaceholder() else InitialContentPlaceholder() }
        }
        if (route == "music" && !libraryRoot && (entries.any { it.playable } || activeCollection?.type == "artist") && (activeCollection != null || destination == "library" || heading.endsWith(" radio"))) AdaptiveActions {
            FilledTonalButton(enabled = !busy && entries.any { it.playable }, onClick = { playCollection(activeCollection, false) }) {
                Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Play all")
            }
            TextButton(enabled = !busy && entries.any { it.playable }, onClick = { playCollection(activeCollection, true) }) { Text("Shuffle play") }
            activeCollection?.takeIf { it.type == "artist" && !offlineReadOnly && !it.source.optBoolean("offlineCollection") }?.let { artist ->
                val followed = isMusicSaved("follows", artist.id)
                TextButton(enabled = musicLibrary != null && !busy, onClick = { toggleMusicSignal(artist, "follow", followed) }) {
                    Icon(if (followed) Icons.Default.PersonRemove else Icons.Default.PersonAdd, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp)); Text(if (followed) "Unfollow" else "Follow")
                }
                TextButton(enabled = canSearchOnline && !busy, onClick = { startMusicRadio(artist) }) {
                    Icon(Icons.Default.Radio, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp)); Text("Radio")
                }
            }
        }
        }
        }
            }
    val footer: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (libraryRoot && rows.isEmpty() && (localQuery.isBlank() || musicLibraryRows.isEmpty()) &&
            (canSearchOnline || offlineReadOnly || musicLibrary == null || libraryFilter in setOf("cached", "downloaded"))) {
            val localLibrary = libraryFilter in setOf("cached", "downloaded")
            val unavailable = when (libraryFilter) { "cached" -> cachedItems == null; "downloaded" -> downloadedItems == null; else -> musicLibrary == null }
            MusicLibraryEmptyState(libraryFilter, unavailable, if (localLibrary) deviceReadFailed else libraryRefreshFailed,
                retry = { if (localLibrary) deviceRevision++ else musicLibraryRevision++ }, offline = !canSearchOnline,
                onSearch = ::focusMediaSearch, onStorage = onStorage,
                onCreatePlaylist = { if (!busy && pendingOperation == null) playlistName = "" })
        }
        if (!networkAvailable && !offlineReadOnly && !busy && rows.isEmpty() && activeCollection == null &&
            destination in setOf("library", "subscriptions") && musicLibrary != null && localQuery.isBlank()) {
            if (libraryRoot && libraryFilter == "songs") Text("No liked songs yet", style = MaterialTheme.typography.titleMedium)
            Text(if (flip) "Offline" else "Offline · you can still organize your library.")
            if (heading != "Playlists" || flip) FocusAction("Create playlist", enabled = pendingOperation == null,
                onClick = { playlistName = "" })
            onDownloads?.let { FocusAction("Open downloads", onClick = it) }
            com.vysp3r.anthology.features.settings.PortableLibrarySettings(importOnly = true) { musicLibraryRevision++ }
        }
        val emptyFilter = !busy && localQuery.isNotBlank() && rows.isEmpty() && searchable
        if (emptyFilter && (activeCollection != null || entries.isNotEmpty() || (libraryRoot && musicLibraryRows.isNotEmpty()))) {
            RequestStatus(if (token.isEmpty()) "No matches for this filter." else "No matches in the items loaded so far.")
            FocusAction("Clear filter", onClick = { localQuery = "" })
        } else if (!busy && error.isNullOrBlank() && entries.isEmpty() && heading != "Your library") RequestStatus(when (heading) {
            "Search music" -> "Search for a song, artist, album or playlist."
            "Search", "Search results" -> "No matching results. Try another search or result type."
            "Downloaded" -> "No downloads saved for this profile. Download media while online to play it here."
            "Cached" -> "No cached songs for this profile yet."
            "Liked videos" -> "No liked videos yet. Save a video to your library from its actions."
            "Recently watched" -> "Videos you watch will appear here."
            "Subscriptions" -> "No videos from your subscriptions yet. Subscribe to channels from search or video actions."
            "Channels" -> "No subscribed channels yet. Subscribe from search or video actions."
            "Playlists" -> "No playlists yet. Create a playlist to organize your videos."
            else -> "No items in this view yet. Try Search or choose another Library section."
        })
        if (token.isNotEmpty() && (canSearchOnline || continuationPurpose == "local-playlist")) {
            val nextPage: () -> Unit = {
                if (!busy && token.isNotEmpty()) {
                    val consumed = token
                    val purpose = continuationPurpose
                    val collection = activeCollection?.id
                    // Retain the footer during I/O; remounting it loses its one-shot guard.
                    load(heading, append = true, continuationCursor = consumed) { repository.continuation(consumed, purpose, collection) }
                }
            }
            AutoLoadMore(listOf(destination, heading, token), autoContinue && !busy && error.isNullOrBlank() && !offlineReadOnly && !expandedMusic && activeVideo == null, nextPage)
            FocusAction("Load more", enabled = !busy, onClick = nextPage)
        }
        if (pendingOperation != null) {
            Text("We couldn’t confirm whether your playlist was created. Check whether it saved before creating another.")
            FocusAction("Check whether it saved", enabled = !busy && !offlineReadOnly && pendingOperation != "unreadable", onClick = {
                val id = pendingOperation ?: return@FocusAction
                effect {
                    val result = api.operation(id)
                    if (result.state == com.vysp3r.anthology.api.OperationState.Complete) { journal.completed(id); pendingOperation = null }
                    else error = "The result is uncertain. Inspect your library; the operation has not been repeated."
                }
            })
        }
    }
    }
    if (flip) {
        var more by remember { mutableStateOf(false) }
        var options by remember { mutableStateOf(false) }
        val search = flipEditor
        val section = when {
            librarySearchOpen -> libraryQuery
            localQuery.isNotBlank() -> localQuery
            showingResults -> committedQuery
            activeCollection != null -> activeCollection?.title ?: heading
            libraryRoot -> musicLibraryFilters.firstOrNull { it.first == libraryFilter }?.second ?: heading
            else -> heading
        }
        val onlineLabel = if (route == "music") "Search music" else "Search videos"
        androidx.activity.compose.BackHandler(options) { options = false }
        Column(Modifier.fillMaxSize().navigationBarsPadding()) {
            when {
                search != null -> FlipSearch(when(search) {
                    "local" -> "Search library"
                    "filter" -> "Filter"
                    else -> onlineLabel
                }, when(search) { "local" -> libraryQuery; "filter" -> localQuery; else -> query },
                    filter = search == "filter", cancel = { flipEditor = null }) { value ->
                    if (value.isNotBlank() || search == "filter") {
                        flipEditor = null
                        when (search) {
                            "filter" -> localQuery = value
                            "local" -> { libraryQuery = value; librarySearchOpen = true }
                            else -> {
                                librarySearchOpen = false
                                if (route == "music") searchMusic(value) else searchVideos(value)
                            }
                        }
                    }
                }
                options -> {
                    FocusAction("Back to list", { options = false })
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { header() }
                }
                else -> {
                    val tabSection = if (offlineReadOnly && !librarySearchOpen && activeCollection == null &&
                        libraryFilter == "downloaded") "Offline" else section
                    FlipNavigation(route, tabSection, if (showLocalSearch) "Search library" else onlineLabel,
                        search = if (busy && !showLocalSearch) null else ({ flipEditor = if (showLocalSearch) "local" else "online" }),
                        more = { more = true })
                    Box(Modifier.weight(1f)) {
                        if (destination == "discovery" && !librarySearchOpen) {
                            Column(Modifier.verticalScroll(rememberScrollState())) {
                                shelvesContent()
                                if (discoveryShelves.isEmpty()) Text(if (discoveryRefreshing) "Loading…" else "No recommendations yet.")
                            }
                        } else FlipRows(rows, listState, memory, listOf(anchor, expandedMusic, activeVideo != null, menu != null, more),
                            !busy || loadingMore, ::open, { showItemMenu(it) }, more = { more = true }) {
                            Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                                if (requestStatusVisible(error.orEmpty(), isError = true)) {
                                    RequestStatus(error.orEmpty(), isError = true)
                                    retryRead?.let { retry ->
                                        FocusAction("Try again", retry, enabled = !busy, tone = ActionTone.Primary)
                                    }
                                }
                                if (librarySearchOpen && rows.isEmpty()) {
                                    RequestStatus(when {
                                        librarySearchFailed -> "Library search failed."
                                        libraryMatches == null -> "Searching…"
                                        else -> "No matches in your library."
                                    }, isError = librarySearchFailed)
                                    if (libraryMatches != null || librarySearchFailed)
                                        FocusAction("Edit search", { flipEditor = "local" }, tone = ActionTone.Primary)
                                }
                                if (!librarySearchOpen) footer()
                            }
                        }
                    }
                    if (showMusicMiniPlayer && playing != null) {
                        FlipMusicPlayback(playing, { expandedMusic = true }) { controller.command(it) }
                    }
                }
            }
        }
        val menuTitle = when {
            destination == "discovery" && !librarySearchOpen -> section
            offlineReadOnly -> "Offline · $section · ${rows.size}"
            else -> "$section · ${rows.size}"
        }
        if (more) AdaptiveActionMenu(menuTitle, buildList {
            if (history.isNotEmpty() || librarySearchOpen) add(MenuAction("back", "Back", invoke = back))
            if (canSearchOnline) add(MenuAction("online", onlineLabel, !busy) { flipEditor = "online" })
            add(MenuAction("local", "Search library") { flipEditor = "local" })
            if (activeCollection != null) {
                add(MenuAction("filter", "Filter collection") { flipEditor = "filter" })
                add(MenuAction("actions","Collection actions") { activeCollection?.let { showItemMenu(it) } })
            }
            onDownloads?.let { add(MenuAction("downloads", "Downloads", invoke = it)) }
            onSettings?.let { add(MenuAction("settings", "Settings", invoke = it)) }
            if (pins.isNotEmpty()) add(MenuAction("pinned","Pinned") { showPins = true })
            if (!librarySearchOpen && activeCollection == null && !showingResults) {
                val filters = if (route == "music") listOf("discovery" to "Discover") + musicLibraryFilters else videoBrowseFilters
                for ((id,label) in filters) if (!offlineReadOnly || id in setOf("cached","downloaded")) {
                    add(MenuAction("section-$id", label, !busy, selected = if(destination=="discovery") id=="discovery" else libraryFilter==id) {
                        if (route=="video") selectVideoFilter(id) else selectMusicFilter(id)
                    })
                }
            }
            if (canClearRecent) add(MenuAction("clear", "Clear history") { clearingHistory = true })
            if (rows.any { it.playable } && !librarySearchOpen) {
                add(MenuAction("play", "Play all", !busy) { playCollection(activeCollection,false) })
                add(MenuAction("shuffle", "Shuffle play", !busy) { playCollection(activeCollection,true) })
            }
            add(MenuAction("options","View options and tools") { options = true })
        }, { more = false })
    } else {
    AppScreen(if (route == "music") "Music" else "Videos", back.takeIf { !rootTab || history.isNotEmpty() },
        headerActions = {
            if (pins.isNotEmpty()) MediaIconButton("Pinned", Icons.Default.PushPin) { showPins = true }
            if (onDownloads != null) IconButton(onClick = onDownloads) { Icon(Icons.Default.Download, "Downloads") }
            if (onSettings != null) IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, "Settings") }
        }, scrollContent = false, loading=busy && entries.isEmpty() && destination != "library",
        statusDetails=if(offlineReadOnly) "Offline · saved media only" else null,
        actions = screenActions.takeIf { showMusicMiniPlayer && playing != null }) {
        LazyColumn(Modifier.fillMaxSize(), state = listState, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item(key = "media-header") { header() }
            if (!librarySearchOpen && destination == "discovery") item(key = "discovery-shelves") {
                shelvesContent()
                if (!discoveryRefreshing && discoveryShelves.isEmpty()) Text("Like songs or videos, follow creators, or play something to build your recommendations.")
            }
            if (route == "music") {
                musicSections.forEachIndexed { sectionIndex, (title, sectionItems) ->
                    if (title.isNotBlank() && sectionItems.isNotEmpty()) item(key = "music-section-$sectionIndex-$title") { SectionHeading(title) }
                    val cards = !(libraryRoot && libraryFilter == "recent") && sectionItems.isNotEmpty() && sectionItems.all { !it.playable && it.type in setOf("album", "playlist", "artist") } &&
                        (layout in setOf(AppLayout.Phone, AppLayout.Tablet) ||
                            (layout == AppLayout.Tv && sectionItems.all { it.type == "artist" }))
                    val columns = if (layout == AppLayout.Tv) tvMusicColumns else if (!cards) 1 else if (layout == AppLayout.Tablet) 3 else 2
                    items((sectionItems.size + columns - 1) / columns, key = { "music-row-$sectionIndex-${sectionItems[it * columns].occurrenceIdentity}" }) { row ->
                        val group = sectionItems.subList(row * columns, minOf(sectionItems.size,(row + 1) * columns))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            group.forEach { item ->
                                val rowFocusId = if (activeCollection?.type == "artist") "section-$sectionIndex:${item.type}:${item.id}" else item.occurrenceIdentity
                                if (cards) MusicCollectionCard(item, !busy, Modifier.weight(1f), { open(item) }, { showItemMenu(item) }, memory = memory, focusId = rowFocusId) {
                                    MediaArtwork(item, profileId, route, api, offlineReadOnly, Modifier.fillMaxWidth().aspectRatio(1f))
                                } else Box(Modifier.weight(1f)) {
                                    MusicSongRow(item, playing?.optJSONObject("item")?.optString("id") == item.id,
                                        musicDeviceStatus(if (item.source.has("manifestKey")) item else deviceItems?.get(item.id)) ?: if (!item.available) "Unavailable" else if (offlineReadOnly) "Not saved on this device" else null, !busy, memory, { open(item) }, { showItemMenu(item) }, focusId = rowFocusId) {
                                        MediaArtwork(item, profileId, route, api, offlineReadOnly, Modifier.size(48.dp))
                                    }
                                }
                            }
                            repeat(columns - group.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
            if (route != "music") {
            items(videoRows, key = { group -> group.first().occurrenceIdentity }) { group ->
              Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
               group.forEach { item ->
                Box(Modifier.weight(1f)) {
                    val local = if (item.source.has("manifestKey")) item else deviceItems?.get(item.id)
                    val status = local?.let { saved ->
                        val states = videoJobStates[saved.source.optString("manifestKey")].orEmpty()
                        val prefix = when { saved.available && saved.source.optBoolean("audioOnly") -> "Downloaded audio"; saved.available -> "Downloaded"; "downloading" in states -> "Downloading"; "queued" in states -> "Download queued"; "waiting-unmetered" in states -> "Waiting for unmetered network"; "paused" in states -> "Download paused · retry from actions"; else -> "Download incomplete · resume from actions" }
                        val stored = saved.source.optLong("storedBytes").coerceAtLeast(0)
                        val total = saved.source.optLong("expectedBytes").coerceAtLeast(0)
                        val size = if (total > 0) "${(stored.toDouble() / total * 100).toInt().coerceIn(0, 100)}% · ${android.text.format.Formatter.formatShortFileSize(context, stored)} / ${android.text.format.Formatter.formatShortFileSize(context, total)}" else null
                        listOfNotNull(prefix, size).joinToString(" · ")
                    }
                    VideoBrowseItem(item, !busy || loadingMore, memory, { open(item) }, { showItemMenu(item) }, deviceStatus = status,
                        preview = if (canSearchOnline && !item.source.has("manifestKey") && com.vysp3r.anthology.PlaybackPreferences.previews(context, profileId)) { { modifier -> VideoStoryboard(item, profileId, api, modifier) } } else null) { modifier ->
                        MediaArtwork(item, profileId, route, api, offlineReadOnly, modifier)
                    }
                }
               }
               repeat(rowColumns - group.size) { Spacer(Modifier.weight(1f)) }
              }
            }

            }

        if (!librarySearchOpen) item(key = "media-footer") { footer() }
        }
    }
    }
    removal?.let { pending ->
        PlaylistRemovalDialog(pending) { undo ->
            removal = null
            effect {
                val result = repository.action(if (undo) "undo-playlist-item" else "remove-playlist-item",pending.fields())
                if (activeCollection?.id == pending.playlist) {
                    entries = MediaDocuments.page(result)
                    when {
                        result.optBoolean("missing") -> {
                            activeCollection = null
                            removalNotice = "This playlist was deleted. No changes were made."
                        }
                        result.optBoolean("changed") -> removalNotice = "The playlist changed. Its latest order was kept."
                    }
                }
            }
        }
    }
    removalNotice?.let { message ->
        AlertDialog(onDismissRequest = { removalNotice = null }, text = { Text(message) },
            confirmButton = { TextButton(onClick = { removalNotice = null }) { Text("OK") } })
    }
    if (playing != null) {
        var compactOptions by remember { mutableStateOf(false) }
        val shuffleUpcoming = { effect {
            val latest = controller.snapshot() ?: error("Playback stopped")
            val queue = MediaDocuments.objects(latest.optJSONArray("items")); val index = latest.getInt("index")
            controller.command("queue", JSONObject().put("items", org.json.JSONArray(queue.take(index + 1) + queue.drop(index + 1).shuffled())).put("index", index))
        }; Unit }
        val cycleRepeat = { effect {
            val mode = when (playing.optString("repeat")) { "off" -> "all"; "all" -> "one"; else -> "off" }
            controller.command("repeat", JSONObject().put("mode", mode))
        }; Unit }
        var diagnostics by remember { mutableStateOf(false) }
        if (diagnostics) PlaybackDiagnostics(buildList {
            val saved = playing.optJSONObject("owner")?.optString("purpose") == "offline"
            add(if (saved) "Saved audio" else "Online audio")
            add(playing.optString("state").replaceFirstChar { it.uppercase() })
            playing.optString("retryReason").takeIf { it.isNotBlank() }?.let { reason ->
                add(reason)
                add("Retries · ${playing.optInt("recoveryAttempts")}")
            }
        }, { diagnostics = false }, if (playing.optBoolean("canRetry"))
            MenuAction("retry", "Retry") { controller.command("play") } else null)
        if (compactOptions) AdaptiveActionMenu("Player actions", listOfNotNull(
            MenuAction("diagnostics", "Playback diagnostics") { diagnostics = true },
            error?.takeIf { flip }?.let { MenuAction("error",it,false) {} },
            MenuAction("song", "Song actions") { MediaDocuments.entry(playing.getJSONObject("item"))?.let { showItemMenu(it.copy(type = "song"), playing.optInt("index")) } },
            MenuAction("shuffle", "Shuffle upcoming", invoke = shuffleUpcoming),
            MenuAction("stay-awake", if (stayAwake) "Allow screen to sleep" else "Keep screen awake") {
                if (NativeSecurity.localOwner(context)?.optString("profileId") == profileId) {
                    stayAwake = !stayAwake
                    NativeSecurity.prefs(context).edit().putBoolean("compose-music-stay-awake-$profileId", stayAwake).apply()
                }
            },
            MenuAction("repeat", "Repeat: ${playing.optString("repeat", "off")}", invoke = cycleRepeat),
            MenuAction("like", if(isMusicSaved("likes", playing.getJSONObject("item").optString("id"))) "Remove from Liked songs" else "Like song",
                enabled=!offlineReadOnly && !busy && musicLibrary!=null) {
                MediaDocuments.entry(playing.getJSONObject("item"))?.let { song -> toggleMusicSignal(song.copy(type="song"), "like", isMusicSaved("likes",song.id)) }
            }
        ) + if(layout != AppLayout.Compact) listOf(MenuAction("visuals", if(fullscreenVideo) "Turn off visuals" else "Turn on visuals") {
            fullscreenVideo = !fullscreenVideo
            NativeSecurity.prefs(context).edit().putBoolean("compose-music-fullscreen-video-$profileId", fullscreenVideo)
                .putBoolean("compose-music-visuals-migrated:$profileId", true).putBoolean("compose-music-visual-explicit:$profileId", true).apply()
        }) else emptyList(), { compactOptions = false })
        MusicVisual(profileId, deviceId, playing, expandedMusic && !musicQueueExpanded, fullscreenVideo, !canSearchOnline || playing.optBoolean("localOnly"), api) { visual, videoFullscreen, exitVideoFullscreen ->
        if (expandedMusic) MusicPlayerSheet(playing, musicQueueExpanded,
            fullscreenContent = videoFullscreen, onExitFullscreen = exitVideoFullscreen, stayAwake = stayAwake,
            onQueueExpanded = { musicQueueExpanded = it }, onDismiss = { expandedMusic = false },
            onActions = { compactOptions = true },
            onCommand = { command -> try { controller.command(command) } catch (failure: Exception) { error = requestFailureMessage(failure) } },
            artwork = {
                val song = requireNotNull(MediaDocuments.entry(playing.getJSONObject("item"))).copy(type = "song")
                if (layout != AppLayout.Compact) Box(Modifier.fillMaxWidth(), contentAlignment = androidx.compose.ui.Alignment.Center) {
                    Box(Modifier.widthIn(max = LocalMusicArtworkSize.current).fillMaxWidth().aspectRatio(1f)
                        .clip(MaterialTheme.shapes.extraLarge), contentAlignment = androidx.compose.ui.Alignment.Center) {
                        if (fullscreenVideo) visual()
                        else MediaArtwork(song, profileId, "music", api, offlineReadOnly, Modifier.fillMaxSize())
                    }
                }
            },
            controls = {
                MusicPlayerControls(playing, onCommand = { command, fields ->
                    try { controller.command(command, fields) }
                    catch (failure: Exception) { error = requestFailureMessage(failure) }
                })
            },
            queueContent = {
                var tools by remember { mutableStateOf(false) }
                if (flip) FocusAction(if (tools) "Show queue" else "Queue tools", { tools = !tools },
                    labelMaxLines = 1)
                val queueTools: @Composable () -> Unit = {
                error?.let { RequestStatus(it, isError = true) }
                if(queueNotice.isNotBlank()) Row(Modifier.fillMaxWidth(), verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                    Text(queueNotice, Modifier.weight(1f), style=MaterialTheme.typography.bodyMedium)
                    if(queueUndo != null) TextButton(enabled=!busy,onClick={ effect {
                        val pending=queueUndo; queueUndo=null
                        val latest=controller.snapshot()
                        val restored=latest?.let { pending?.restore(MediaDocuments.objects(it.optJSONArray("items")).map { value -> value.toString() },
                            it.optInt("index",-1), android.os.SystemClock.elapsedRealtime()) }
                        if(restored==null) queueNotice="Queue changed; removal cannot be undone."
                        else {
                            controller.command("queue",JSONObject().put("items",org.json.JSONArray(restored.map { JSONObject(it) })).put("index",latest!!.getInt("index")))
                            queueNotice="Restored to queue";snapshot=controller.snapshot()
                        }
                    } }) { Text("Undo") }
                }
                var autoplay by remember { mutableStateOf(NativeMusicCoordinator.autoplayEnabled()) }
                FocusAction("Autoplay", checked = autoplay, enabled = !offlineReadOnly,
                    trailingContent = { Switch(checked = autoplay, onCheckedChange = null, modifier = Modifier.clearAndSetSemantics {}) }, onClick = {
                    autoplay = !autoplay; NativeMusicCoordinator.setAutoplay(context, profileId, autoplay)
                })
                }
                if (flip && tools) {
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) { queueTools() }
                }
                if (!flip) queueTools()
                val queuedItems = playing.optJSONArray("items")
                val queue = remember(queuedItems) { QueueWindow(queuedItems ?: org.json.JSONArray()) }
                if (!flip) Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text("${queue.size} songs", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = { reorderMusicQueue = !reorderMusicQueue }, enabled = !busy && (reorderMusicQueue || queue.size > playing.optInt("index") + 2)) {
                        Text(if (reorderMusicQueue) "Done" else "Reorder")
                    }
                }
                val queueIdentity = remember(queuedItems, reorderMusicQueue) {
                    if (reorderMusicQueue) MediaDocuments.objects(queuedItems).map { it.toString() } else emptyList()
                }
                if (!flip || !tools) PlaybackQueueList(queue, playing.optInt("index", -1), Modifier.weight(1f),
                    musicQueue = true,
                    onMove = if (flip || !reorderMusicQueue) null else { { from, to -> effect {
                        val latest = controller.snapshot() ?: error("Playback stopped")
                        val current = latest.getInt("index")
                        val items = MediaDocuments.objects(latest.optJSONArray("items")).toMutableList()
                        require(items.map { it.toString() } == queueIdentity && current == playing.optInt("index")) { "Queue changed. Try again from the updated queue." }
                        require(from > current && to > current && from in items.indices && to in items.indices)
                        items.add(to, items.removeAt(from))
                        controller.command("queue", JSONObject().put("items", org.json.JSONArray(items)).put("index", current))
                        snapshot = controller.snapshot()
                    } } },
                    onSelect = { index -> openQueued(index, queue[index]) }, onActions = { index -> showItemMenu(queue[index], index) },
                    artwork = { item -> MediaArtwork(item.copy(type = "song"), profileId, route, api, offlineReadOnly, Modifier.size(48.dp)) })
            }) {
            error?.let { RequestStatus(it, isError = true) }
            if (libraryRefreshFailed && !offlineReadOnly) TextButton(onClick = { musicLibraryRevision++ }, enabled = !busy) { Text("Refresh Like and follow status") }
            val song = requireNotNull(MediaDocuments.entry(playing.getJSONObject("item"))).copy(type = "song")
            if (layout == AppLayout.Compact) FocusAction(song.title, { showItemMenu(song) },
                supportingText = song.artist, showSupportingInCompact = true, centerLabel = true,
                labelMaxLines = if (LocalCompactPlayerShort.current) 1 else 2, supportingMaxLines = 1,
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp))
            else Column(Modifier.fillMaxWidth(), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                Text(song.title, Modifier.fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                val artists = MediaDocuments.musicArtists(song)
                TextButton(enabled = !offlineReadOnly && !busy && song.artist.isNotBlank(), onClick = {
                    if (artists.size == 1) open(artists.first())
                    else { expandedMusic = false; searchMusic(song.artist, "artist", rememberQuery = false) }
                }, contentPadding = PaddingValues(0.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(song.artist.ifBlank { "Artist unavailable" }, style = MaterialTheme.typography.bodyMedium,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
            }

        }
        }
    }
    }
    // Keep the watch presentation outside the lazy feed: scrolling must not remount
    // the player with an older queue item, or delay a selected video's preparation.
    DisposableEffect(activeVideo != null) {
        NativeVideoSession.watchVisible = activeVideo != null
        onDispose { NativeVideoSession.watchVisible = false }
    }
    var videoFullscreen by remember(profileId) { mutableStateOf(false) }
    LaunchedEffect(activeVideo == null) { if (activeVideo == null) videoFullscreen = false }
    FullscreenOrientation(videoFullscreen && activeVideo != null)
    activeVideo?.let { video ->
        val closeWatch = { if (videoFullscreen) videoFullscreen = false else closeVideo() }
        androidx.compose.ui.window.Dialog(onDismissRequest = closeWatch,
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
            if (videoFullscreen && NativeVideoSession.player != null) {
                FullscreenVideo(NativeVideoSession.player!!, onExit = { videoFullscreen = false }, videoOptions = { visible ->
                    VideoPlayerOptions(profileId, true, { videoFullscreen = false },
                        { showItemMenu(NativeVideoSession.itemFor(profileId) ?: video) }, visible)
                })
            } else AppScreen("Now watching", ::closeVideo, scrollKey = NativeVideoSession.itemFor(profileId)?.id ?: video.id,
                scrollContent = layout !in setOf(AppLayout.Tv, AppLayout.Tablet) || videoTheater,
                headerActions = if (layout in setOf(AppLayout.Tablet, AppLayout.Tv)) { {
                    TextButton(onClick = {
                        videoTheater = !videoTheater
                        NativeSecurity.prefs(context).edit().putBoolean("video-theater-$profileId", videoTheater).apply()
                    }, modifier = Modifier.directionalFocusTarget()) { Text(if (videoTheater) "Exit theater mode" else "Theater mode") }
                } } else null) {
                val playerContent: @Composable ColumnScope.() -> Unit = {
                NativeVideoPlayer(profileId,
                    onActions = { showItemMenu(NativeVideoSession.itemFor(profileId) ?: video) },
                    onFullscreen = { videoFullscreen = true })
                }
                val detailsContent: @Composable ColumnScope.() -> Unit = {
                val queue = NativeVideoSession.queueFor(profileId)
                if (queue.size > 1) WatchQueue(queue, NativeVideoSession.queueIndexFor(profileId), onSelect = { index -> openQueued(index, queue[index]) },
                    onActions = { index -> showItemMenu(queue[index], index) },
                    artwork = { item -> MediaArtwork(item, profileId, route, api, offlineReadOnly, Modifier.width(96.dp).aspectRatio(16f / 9f)) })
                WatchDetails(NativeVideoSession.itemFor(profileId) ?: video, profileId, api,
                    !canSearchOnline || NativeVideoSession.explicitOfflinePlayback(profileId),
                    onSelect = { item ->
                        NativeVideoSession.openSingle(context, profileId, item, deviceId, api, downloads)
                        activeVideo = item
                    }, onActions = { showItemMenu(it) }, onChannel = { open(it) }, library = musicLibrary?.let { JSONObject().put("library", it) })
                }
                if (layout in setOf(AppLayout.Tv, AppLayout.Tablet) && !videoTheater) TvWatchLayout(playerContent, detailsContent)
                else { playerContent(); detailsContent() }
            }
        }
    }
    val visibleVideoRows = remember(videoRows) { videoRows.associateBy { it.first().occurrenceIdentity } }
    val latestVideoRows by rememberUpdatedState(visibleVideoRows)
    LaunchedEffect(listState, route, canSearchOnline, destination, heading, activeVideo == null) {
        if (route != "video" || !canSearchOnline || activeVideo != null) return@LaunchedEffect
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.map { it.key.toString() } }.collectLatest { visible ->
            kotlinx.coroutines.delay(150)
            val candidates = visible.flatMap { latestVideoRows[it].orEmpty() }.filter {
                it.playable && it.source.optLong("durationSeconds") <= 0 && !it.source.has("manifestKey") && it.id !in metadataAttempts
            }.take(12)
            if (candidates.isEmpty()) return@collectLatest
            if (metadataAttempts.size > 1000) metadataAttempts.clear()
            metadataAttempts.addAll(candidates.map { it.id })
            try {
                val duration = repository.action("durations", JSONObject().put("mediaIds", org.json.JSONArray(candidates.map { it.id })))
                val durations = MediaDocuments.objects(duration.optJSONArray("durations")).associateBy { it.optString("id") }
                if (durations.isNotEmpty()) entries = entries.map { item ->
                    val seconds = durations[item.id]?.optDouble("durationSeconds", 0.0)
                    if (seconds == null || !seconds.isFinite() || seconds <= 0) item
                    else item.copy(source = JSONObject(item.source.toString()).put("durationSeconds", seconds))
                }
            } catch (cancelled: CancellationException) { metadataAttempts.removeAll(candidates.map { it.id }.toSet()); throw cancelled }
            catch (_: Exception) { /* Metadata failure never prevents explicit playback. */ }
        }
    }
    if (!flip && entries.isNotEmpty() && !expandedMusic && activeVideo == null) {
        val firstArtistItem = artistSections.firstOrNull()?.second?.firstOrNull().takeIf { activeCollection?.type == "artist" }
        val fallback = if (firstArtistItem != null) "section-0:${firstArtistItem.type}:${firstArtistItem.id}" else "${entries.first().type}:${entries.first().id}"
        RestoreDirectionalFocus(memory, fallback, heading)
    }
    menu?.takeIf { it.source.optBoolean("offlineCollection") }?.let { item ->
        AdaptiveActionMenu(item.title, listOf(
            MenuAction("open", "Open saved collection", !busy) { menu = null; open(item) },
            MenuAction("play-offline", "Play available offline", !busy) { menu = null; playCollection(item, false) }
        ), { menu = null })
    }
    menu?.takeIf { !it.source.optBoolean("offlineCollection") }?.let { item ->
        var menuLibrary by remember(item, profileId, route) { mutableStateOf<JSONObject?>(null) }
        var automaticDownloads by remember(item, profileId) { mutableStateOf<Boolean?>(null) }
        var automaticDownloadsPaused by remember(item, profileId, route) { mutableStateOf(false) }
        var playlistAudioOnly by remember(item, profileId, route) { mutableStateOf(false) }
        var automaticProgress by remember(item, profileId, route) { mutableStateOf("") }
        var automaticDownloadsStatus by remember(item, profileId, route) { mutableStateOf("") }
        var localDownload by remember(item, profileId) { mutableStateOf<MediaEntry?>(null) }
        var downloadsLoaded by remember(item, profileId) { mutableStateOf(false) }
        var downloading by remember(item, profileId) { mutableStateOf(false) }
        LaunchedEffect(item, profileId, route, offlineReadOnly) {
            if (item.id.matches(Regex("[A-Za-z0-9_-]{11}"))) {
                try {
                    localDownload = if (item.source.has("manifestKey")) item else (downloads.list() + downloads.list(cached = true)).firstOrNull { it.id == item.id && !it.source.optBoolean("audioOnly") }
                    downloading = !offlineReadOnly && localDownload?.let { downloads.isDownloading(it) } == true
                    downloadsLoaded = true
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { error = "Download actions could not be loaded. Reopen the menu to try again." }
            }
        }
        LaunchedEffect(item, profileId, route, offlineReadOnly, api.generation) {
            if (!offlineReadOnly) {
                try {
                    val creators = if (route == "music") MediaDocuments.musicArtists(item).map { it.id } else emptyList()
                    menuLibrary = api.get(route, mapOf("itemStatus" to item.id, "creators" to org.json.JSONArray(creators).toString()))
                        .optJSONObject("library")
                }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { error = "Library actions could not be loaded. Close and reopen the menu to try again." }
                if (item.type == "playlist") {
                    try {
                        val selections = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            com.vysp3r.anthology.PlaylistDownloads.operation(context,
                                JSONObject().put("action", "list").put("deviceId", deviceId), profileId)
                        }
                        val kind = if (item.source.optBoolean("localPlaylist")) "local" else "upstream"
                        val selected = MediaDocuments.objects(selections.optJSONArray("selections"))
                            .firstOrNull { it.optString("id") == item.id && it.optString("kind") == kind && it.optString("surface", "music") == route }
                        automaticDownloads = selected != null
                        automaticDownloadsPaused = selected?.optBoolean("paused") == true
                        playlistAudioOnly = selected?.optBoolean("audioOnly") == true
                        automaticDownloadsStatus = selected?.optString("status").orEmpty()
                        automaticProgress = selected?.let(::playlistProgress).orEmpty()
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { error = "Automatic download settings could not be loaded. Reopen the menu to try again." }
                }
            }
        }
        fun savedIn(collection: String): Boolean = MediaDocuments.objects(menuLibrary?.optJSONArray(collection))
            .any { it.optString("subjectId", it.optString("id")) == item.id }
        val selectedQueueIsCurrent = menuQueueIndex != null && menuQueueIndex ==
            (if (route == "music") snapshot?.optInt("index", -1) else NativeVideoSession.queueIndexFor(profileId))
        val originalAction = if (route == "video") originalVideoAction(item) else null
        AdaptiveActionMenu(item.title, buildList {
            originalAction?.let { add(it) }
            val pinned = pins.any { it.type == item.type && it.id == item.id }
            val canPin = when (item.type) {
                "playlist" -> item.source.optBoolean("localPlaylist") || savedIn("savedPlaylists")
                "artist", "channel" -> savedIn("follows")
                else -> false
            }
            if (pinned || canPin) add(MenuAction("library-pin", if (pinned) "Unpin from library" else "Pin to library") {
                effect {
                    pins = MediaDocuments.page(repository.action("set-library-pin",
                        JSONObject().put("kind", item.type).put("id", item.id).put("pinned", !pinned)))
                }
            })
            if (!selectedQueueIsCurrent && item.available && (item.playable || browsable(item)) && (menuShelf == null || !item.playable || item in menuShelf.orEmpty())) add(MenuAction("open", if (item.playable && route == "music" && menuQueueIndex == null && snapshot != null) "Play now · replace queue" else if(item.playable && route == "video") videoWatchStatus(item)?.takeIf { it.startsWith("Resume at ") } ?: "Play now" else if(item.playable) "Play now" else "Open") {
                val index = menuQueueIndex
                val tracks = menuShelf
                when {
                    index != null -> openQueued(index, item)
                    route == "music" && item.playable && tracks != null -> playShelf(tracks, tracks.indexOf(item))
                    else -> open(item)
                }
            })
            if (!offlineReadOnly && browsable(item) && item.type in setOf("playlist", "album")) {
                add(MenuAction("play-collection", if (item.type == "album") "Play album" else "Play playlist") { playCollection(item, false) })
                add(MenuAction("shuffle-collection", "Shuffle play") { playCollection(item, true) })
            }
            if (canSearchOnline && route == "video" && item.playable && !item.source.has("manifestKey")) add(MenuAction("details", "Description and chapters") {
                effect { details = repository.action("details", JSONObject().put("mediaId", item.id)) }
            })
            if (!offlineReadOnly && route == "video" && item.type != "channel" && item.source.optString("channelId").startsWith("UC")) add(MenuAction("open-channel", "Open channel") {
                val channel = requireNotNull(MediaDocuments.entry(JSONObject().put("id", item.source.getString("channelId")).put("type", "channel").put("title", item.artist.ifBlank { "Channel" })))
                open(channel)
            })
            if (!offlineReadOnly && route == "music") {
                val artists = MediaDocuments.musicArtists(item)
                artists.filter { it.id != item.id }.forEach { artist ->
                    add(MenuAction("artist-${artist.id}", "Go to artist: ${artist.title}") { open(artist) })
                    if (menuLibrary != null) {
                        val followed = MediaDocuments.objects(menuLibrary?.optJSONArray("follows")).any { it.optString("subjectId") == artist.id }
                        add(MenuAction("follow-${artist.id}", "${if (followed) "Unfollow" else "Follow"} ${artist.title}") {
                            toggleMusicSignal(artist, "follow", followed)
                        })
                    }
                }
                if (canSearchOnline && artists.isEmpty() && item.artist.isNotBlank()) add(MenuAction("find-artist", "Find artist: ${item.artist}") {
                    expandedMusic = false; musicQueueExpanded = false; searchMusic(item.artist, "artist", rememberQuery = false)
                })
                MediaDocuments.musicAlbum(item)?.let { album ->
                    add(MenuAction("album", "Go to album: ${album.title}") { open(album) })
                }
                if (canSearchOnline && item.playable) add(MenuAction("related", "Show related music") { browseRelated(item) })
            }
            if (canSearchOnline && route == "video" && item.type == "channel") add(MenuAction("channel-playlists", "Channel playlists") {
                load(item.title + " playlists") { repository.action("browse", JSONObject().put("kind", "channel").put("browseId", item.id).put("tab", "playlists")) }
            })
            if (!offlineReadOnly && (canSearchOnline || item.playable && deviceItems?.get(item.id)?.available == true) && route == "music" && (item.playable || item.type in setOf("album", "playlist", "artist")))
                add(MenuAction("radio", "Start radio") { startMusicRadio(item) })
            if (canSearchOnline && route == "video" && item.playable && !item.source.has("manifestKey")) {
                add(MenuAction("download-audio", "Download audio only") {
                    effect {
                        val formats = repository.action("formats", JSONObject().put("mediaId", item.id)
                            .put("deviceId", deviceId).put("purpose", "download"))
                        downloads.enqueue(item, formats, audioOnly = true)
                        deviceRevision++
                    }
                })
            }
            if (canSearchOnline && downloadsLoaded && !downloading && localDownload?.source?.optBoolean("complete") != true && localDownload?.source?.optBoolean("automaticCache") != true) add(MenuAction("download", if (localDownload != null) "Resume download" else "Download") {
                effect {
                    val formats = repository.action("formats", JSONObject().put("mediaId", item.id).put("deviceId", deviceId).put("purpose", "download"))
                    downloads.enqueue(item, formats, audioOnly = item.source.optBoolean("audioOnly")); deviceRevision++
                }
            })
            localDownload?.let { download ->
                if (downloading) add(MenuAction("pause-download", if(download.source.optBoolean("playlistDownload")) "Pause playlist downloads" else "Pause download") { effect { downloads.pause(download); deviceRevision++ } })
                if (download.source.optBoolean("automaticCache") && download.available) add(MenuAction("keep", "Keep as download") { effect { downloads.keep(download); deviceRevision++ } })
                add(MenuAction("remove-download", if (download.source.optBoolean("automaticCache")) "Remove from cache" else "Remove download", tone = ActionTone.Danger) { removingDownload = download })
            }
            if (!offlineReadOnly && item.playable && menuQueueIndex == null && menuLibrary != null) {
                val progress = MediaDocuments.objects(menuLibrary?.optJSONArray("positions")).firstOrNull { it.optString("mediaId", it.optString("subjectId")) == item.id }
                if (progress != null) add(MenuAction("reset-progress", "Reset playback progress") {
                    effect { repository.action("reset-progress", JSONObject().put("mediaId", item.id)); musicLibraryRevision++ }
                })
                if (route == "video") add(MenuAction("set-watched", if (progress?.optBoolean("completed") == true) "Mark unwatched" else "Mark watched") {
                    effect { repository.action("set-watched", JSONObject().put("mediaId", item.id).put("watched", progress?.optBoolean("completed") != true)); musicLibraryRevision++ }
                })
                if (MediaDocuments.objects(menuLibrary?.optJSONArray("history")).any { it.optString("mediaId", it.optString("subjectId")) == item.id }) {
                    add(MenuAction("remove-history", "Remove from history", tone = ActionTone.Danger) {
                        effect { repository.action("remove-history", JSONObject().put("mediaId", item.id)); musicLibraryRevision++ }
                    })
                }
            }
            if (!offlineReadOnly && item.playable) add(MenuAction("add-playlist", "Add to playlist") {
                effect { playlistChoices = MediaDocuments.library(repository.bootstrap(), "playlists").filterNot { it.source.optBoolean("readOnly") }; playlistTarget = item }
            })
            if (!offlineReadOnly && menuQueueIndex == null && activeCollection?.source?.optBoolean("localPlaylist") == true && activeCollection?.source?.optBoolean("readOnly") != true && item.source.optString("entryId").isNotBlank() && entries.any { it.occurrenceIdentity == item.occurrenceIdentity }) add(MenuAction("remove-playlist-item", "Remove from playlist", tone = ActionTone.Danger) {
                removal = PlaylistRemoval.stage(activeCollection!!, entries, item)
            })
            if (!offlineReadOnly && item.type == "playlist") {
                fun playlistDownload(audioOnly: Boolean) = effect {
                    withContext(Dispatchers.IO) {
                        com.vysp3r.anthology.PlaylistDownloads.operation(context, JSONObject().put("action", "enable").put("deviceId", deviceId)
                            .put("descriptor", JSONObject().put("kind", if (item.source.optBoolean("localPlaylist")) "local" else "upstream")
                                .put("surface", route).put("id", item.id).put("title", item.title).put("audioOnly", audioOnly)), profileId)
                    }
                    deviceRevision++
                }
                if (automaticDownloads == false) {
                    add(MenuAction("keep-playlist", "Download playlist on Wi-Fi") { playlistDownload(false) })
                    if (route == "video") add(MenuAction("keep-playlist-audio", "Download playlist audio on Wi-Fi") { playlistDownload(true) })
                }
                if (automaticDownloads == true) {
                    add(MenuAction("playlist-progress",automaticProgress,false) {})
                    if (route == "video") add(MenuAction("playlist-download-format", if (playlistAudioOnly) "Switch playlist downloads to video" else "Switch playlist downloads to audio only") {
                        playlistDownload(!playlistAudioOnly)
                    })
                    add(MenuAction("pause-playlist", if (automaticDownloadsPaused) "Resume playlist downloads" else "Pause playlist downloads") {
                        effect { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            com.vysp3r.anthology.PlaylistDownloads.operation(context, JSONObject().put("action", if (automaticDownloadsPaused) "resume" else "pause").put("deviceId", deviceId)
                                .put("descriptor", JSONObject().put("kind", if (item.source.optBoolean("localPlaylist")) "local" else "upstream")
                                    .put("surface", route).put("id", item.id)), profileId)
                        } }
                    })
                    if (!automaticDownloadsPaused && automaticDownloadsStatus in setOf("paused", "unavailable", "limit-reached", "ready", "partial")) add(MenuAction("retry-playlist", if (automaticDownloadsStatus == "partial") "Retry playlist downloads" else "Refresh playlist downloads") {
                        effect { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            com.vysp3r.anthology.PlaylistDownloads.operation(context, JSONObject().put("action", "retry").put("deviceId", deviceId)
                                .put("descriptor", JSONObject().put("kind", if (item.source.optBoolean("localPlaylist")) "local" else "upstream")
                                    .put("surface", route).put("id", item.id)), profileId)
                        } }
                    })
                    add(MenuAction("stop-playlist", "Remove automatic downloads", tone = ActionTone.Danger) { removingPlaylistDownloads = item })
                }
            }
            if (!offlineReadOnly && item.source.optBoolean("localPlaylist") && !item.source.optBoolean("readOnly")) add(MenuAction("rename-playlist", "Rename playlist") {
                renamingPlaylist = item; playlistName = item.title
            })
            if (!offlineReadOnly && menuQueueIndex == null && activeCollection?.source?.optBoolean("localPlaylist") == true && activeCollection?.source?.optBoolean("readOnly") != true) {
                val selected = entries.indexOfFirst { it.occurrenceIdentity == item.occurrenceIdentity }
                fun moveOccurrence(delta: Int) {
                    val collection = activeCollection ?: return
                    val original = entries.map { it.occurrenceIdentity }
                    val ordered = entries.toMutableList()
                    val next = selected + delta
                    if (selected !in ordered.indices || next !in ordered.indices) return
                    ordered.add(next, ordered.removeAt(selected))
                    effect {
                        require(entries.map { it.occurrenceIdentity } == original) { "Playlist changed. Reopen actions." }
                        repository.action("reorder-playlist", JSONObject().put("playlistId", collection.id).put("items", org.json.JSONArray(ordered.map { it.source.getString("entryId") })))
                        entries = ordered; musicLibraryRevision++
                    }
                }
                if (selected > 0) add(MenuAction("playlist-up", "Move earlier in playlist") { moveOccurrence(-1) })
                if (selected >= 0 && selected < entries.lastIndex) add(MenuAction("playlist-down", "Move later in playlist") { moveOccurrence(1) })
            }
            if (!offlineReadOnly && route == "video" && item.type == "playlist" && !item.source.optBoolean("localPlaylist") && menuLibrary != null) {
                val savedMirror = savedIn("savedPlaylists")
                if (canSearchOnline) add(MenuAction("save-mirror", if (savedMirror) "Refresh saved mirror" else "Save playlist mirror") {
                    effect { if (!savedMirror) repository.signal(item, "like", false)
                        val page = repository.refreshMirror(item)
                        if (activeCollection?.id == item.id) entries = MediaDocuments.page(page)
                        if (page.optBoolean("refreshFailed")) error = if (page.optBoolean("hasSnapshot")) "Refresh was incomplete or unavailable. The last complete mirror was retained." else "No complete playlist snapshot was available. Retry the refresh when the provider is available."
                        musicLibraryRevision++ }
                })
                if (savedMirror) add(MenuAction("remove-mirror", "Remove saved mirror", tone = ActionTone.Danger) {
                    effect {
                        repository.signal(item, "like", true); musicLibraryRevision++
                        if (activeCollection?.id == item.id) { activeCollection = null; destination = "library"; libraryFilter = "playlists"; heading = "Playlists"; token = ""; localQuery = ""; entries = MediaDocuments.library(repository.bootstrap(), "playlists") + MediaDocuments.library(repository.bootstrap(), "savedPlaylists") }
                        else entries = entries.filterNot { it.id == item.id }
                    }
                })
            }
            if (!item.source.optBoolean("localPlaylist")) {
                val url = runCatching { PublicLinks.publicUrl(item.id, item.type, route) }.getOrNull()
                if (url != null) {
                    add(MenuAction("share-link", "Share link") { runCatching { PublicLinks.share(context, url, item.title) }.onFailure { error = "No share application is available." } })
                    add(MenuAction("copy-link", "Copy link") { PublicLinks.copy(context, url) })
                    if (route == "video" && NativeVideoSession.itemFor(profileId)?.id == item.id) {
                        val timed = PublicLinks.publicUrl(item.id, item.type, route, (NativeVideoSession.player?.currentPosition ?: 0) / 1000.0)
                        add(MenuAction("share-timestamp", "Share link at current time") { runCatching { PublicLinks.share(context, timed, item.title) }.onFailure { error = "No share application is available." } })
                        add(MenuAction("copy-timestamp", "Copy link at current time") { PublicLinks.copy(context, timed) })
                    }
                }
            }
            if (!offlineReadOnly && menuLibrary != null && !item.source.optBoolean("localPlaylist")) {
                if (item.playable) add(MenuAction("not-interested", "Not interested") { effect { repository.signal(item, "dislike", false); musicLibraryRevision++ } })
                val creators = com.vysp3r.anthology.RecommendationFeedback.creatorIds(item.source, route)
                creators.forEach { creator -> add(MenuAction("hide-$creator", if (route == "music") "Hide artist from recommendations" else "Hide channel from recommendations") {
                    effect { repository.action("hide-creator", JSONObject().put("creatorId", creator).put("item", JSONObject().put("id", creator).put("title", item.artist).put("type", if (route == "music") "artist" else "channel"))); musicLibraryRevision++ }
                }) }
            }
            if (!offlineReadOnly && item.source.optBoolean("localPlaylist")) add(MenuAction("delete-playlist", "Delete playlist", tone = ActionTone.Danger) { deletingPlaylist = item })
            if (route == "video" && item.playable && menuQueueIndex == null && NativeVideoSession.itemFor(profileId) != null) {
                add(MenuAction("next-video", "Play next") { effect { NativeVideoSession.enqueue(item, next = true) } })
                add(MenuAction("queue-video", "Add to queue") { effect { NativeVideoSession.enqueue(item) } })
            }
            if (route == "music" && item.playable && menuQueueIndex == null) {
                add(MenuAction("play-next", "Play next") { enqueueMusic(item, true) })
                add(MenuAction("queue", "Add to end of queue") { enqueueMusic(item, false) })
            }
            if (menuQueueIndex != null && item.playable) {
                val queueItems = if (route == "music") MediaDocuments.objects(controller.snapshot()?.optJSONArray("items")) else NativeVideoSession.queueFor(profileId).map { it.source }
                val currentIndex = if (route == "music") controller.snapshot()?.optInt("index", -1) ?: -1 else NativeVideoSession.queueIndexFor(profileId)
                val selectedIndex = menuQueueIndex ?: -1
                if (selectedIndex in queueItems.indices && selectedIndex != currentIndex && currentIndex >= 0) {
                    fun editQueue(delta: Int?, playNext: Boolean = false) {
                        effect {
                            if (route == "video") {
                                if (playNext) NativeVideoSession.playNextQueued(profileId, selectedIndex, item, currentIndex)
                                else NativeVideoSession.editQueued(profileId, selectedIndex, item, delta)
                            }
                            else {
                                val latest = controller.snapshot() ?: error("Playback stopped")
                                val copy = MediaDocuments.objects(latest.optJSONArray("items")).toMutableList()
                                val active = latest.getInt("index"); val selected = selectedIndex
                                val occurrence = item.source.optString("queueOccurrence")
                                require(copy.map { it.toString() } == queueItems.map { it.toString() } && active == currentIndex &&
                                    copy.getOrNull(selected)?.optString("id") == item.id &&
                                    (occurrence.isBlank() || copy.getOrNull(selected)?.optString("queueOccurrence") == occurrence)) {
                                    "Queue changed. Open the item actions again."
                                }
                                if (playNext) copy.musicPlayNext(active, selected)
                                else if (delta == null) copy.removeAt(selected) else {
                                    val queuePosition = selected + delta
                                    require(queuePosition > active && queuePosition in copy.indices)
                                    copy.add(queuePosition, copy.removeAt(selected))
                                }
                                controller.command("queue", JSONObject().put("items", org.json.JSONArray(copy)).put("index", active))
                                if(delta == null) {
                                    queueUndo = MusicQueueUndo(queueItems.map { it.toString() }, copy.map { it.toString() }, active,
                                        android.os.SystemClock.elapsedRealtime() + 30_000)
                                    queueNotice = "Removed from queue"
                                }
                            }
                            if (route == "music") snapshot = controller.snapshot()
                        }
                    }
                    if (selectedIndex > currentIndex) add(MenuAction("remove-queue", "Remove from queue", tone = ActionTone.Danger) { editQueue(null) })
                    if (selectedIndex < currentIndex || selectedIndex > currentIndex + 1) add(MenuAction("play-next", "Play next") { editQueue(-1, playNext = true) })
                    if (selectedIndex > currentIndex + 1) add(MenuAction("move-up", "Move earlier") { editQueue(-1) })
                    if (selectedIndex > currentIndex && selectedIndex < queueItems.lastIndex) add(MenuAction("move-down", "Move later") { editQueue(1) })
                }
            }
            val kind = if (item.type in setOf("artist", "channel")) "follow" else "like"
            if (!offlineReadOnly && menuLibrary != null && !item.source.optBoolean("localPlaylist") &&
                (item.playable || item.type in (if (route == "music") setOf("artist", "album", "playlist") else setOf("channel")))) {
                val saved = if (kind == "follow") savedIn("follows") else listOf("likes", "albums", "savedPlaylists").any(::savedIn)
                val label = if (kind == "follow") {
                    if (route == "music") if (saved) "Unfollow artist" else "Follow artist"
                    else if (saved) "Unsubscribe from channel" else "Subscribe to channel"
                } else if (saved) "Remove from library" else "Save to library"
                add(MenuAction(if (saved) "remove" else "save", if (route == "music" && item.playable) {
                    if (saved) "Remove from Liked songs" else "Like song"
                } else label) {
                    if (route == "music") toggleMusicSignal(item, kind, saved) else effect { repository.signal(item, kind, saved) }
                })
            }
        }.map { it.copy(enabled = it.enabled && !busy, group = mediaActionGroup(it.id)) }
            .sortedBy { listOf("Playback", "Library", "On this device", "Explore").indexOf(it.group) }, onDismiss = { menu = null })
    }
    details?.let { document ->
        androidx.compose.ui.window.Dialog(onDismissRequest = { details = null }, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
            AppScreen(document.optJSONObject("item")?.optString("title") ?: "Video details", onBack = { details = null }) {
                Text(document.optString("description"))
                val mediaId = document.optJSONObject("item")?.optString("id").orEmpty()
                MediaDocuments.objects(document.optJSONArray("chapters")).forEach { chapter ->
                    FocusAction(chapter.optString("title"), enabled = NativeVideoSession.itemFor(profileId)?.id == mediaId, onClick = {
                        NativeVideoSession.player?.let { engine ->
                            val seconds = chapter.optDouble("startSeconds", 0.0).coerceIn(0.0, 86400.0)
                            engine.seekTo((seconds * 1000).toLong().coerceAtMost(engine.duration.coerceAtLeast(0)))
                        }
                        details = null
                    })
                }
                FocusAction("Related videos", onClick = {
                    details = null; activeVideo = null
                    load("Related videos") { JSONObject().put("items", document.optJSONArray("related") ?: org.json.JSONArray()) }
                })
            }
        }
    }
    playlistTarget?.let { target ->
        AdaptiveActionMenu("Choose playlist", playlistChoices.map { playlist ->
            MenuAction(playlist.id, playlist.title) {
                effect { repository.action("add-playlist-item", JSONObject().put("playlistId", playlist.id).put("item", target.source)) }
            }
        }, { playlistTarget = null })
    }
    removingPlaylistDownloads?.let { playlist ->
        AlertDialog(onDismissRequest = { removingPlaylistDownloads = null }, title = { Text("Remove automatic downloads?") },
            text = { Text("Stop keeping ${playlist.title} downloaded. Media shared with another selected playlist or independently saved is retained.") },
            confirmButton = { TextButton(onClick = {
                removingPlaylistDownloads = null
                effect { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    com.vysp3r.anthology.PlaylistDownloads.operation(context, JSONObject().put("action", "remove").put("deviceId", deviceId)
                        .put("descriptor", JSONObject().put("kind", if (playlist.source.optBoolean("localPlaylist")) "local" else "upstream")
                            .put("surface", route).put("id", playlist.id).put("title", playlist.title)), profileId)
                } }
            }) { Text("Remove") } }, dismissButton = { TextButton(onClick = { removingPlaylistDownloads = null }) { Text("Cancel") } })
    }
    if (recommendationActions && destination == "discovery") AdaptiveActionMenu("Recommendations", listOf(
        MenuAction("reset", "Reset recommendations", enabled = !busy) {
            effect { repository.action("reset-recommendations"); discovery.invalidate(); musicLibraryRevision++; discoveryRevision++ }
        }
    ), onDismiss = { recommendationActions = false })

    if (clearingHistory) AlertDialog(onDismissRequest = { clearingHistory = false }, title = { Text("Clear history?") }, text = {
        Column {
            Text("Delete ${if (route == "music") "listening" else "watch"} history and saved playback positions? When history or progress sharing is enabled, that removal also syncs to paired devices. Your likes, playlists and downloaded files are kept.")
        }
    }, confirmButton = { TextButton(onClick = {
        clearingHistory = false
        effect {
            if (route == "music") MusicPlaybackService.instance?.discardCurrentListening(profileId)
            else NativeVideoSession.discardCurrentHistory(profileId)
            repository.action("clear-history")
            entries = emptyList(); watched = emptyMap()
            musicLibrary = null; musicLibraryRevision++
        }
    }) { Text("Clear history") } }, dismissButton = { TextButton(onClick = { clearingHistory = false }) { Text("Cancel") } })
    deletingPlaylist?.let { playlist ->
        AlertDialog(onDismissRequest = { deletingPlaylist = null }, title = { Text("Delete playlist?") },
            text = { Text("Delete ${playlist.title} from your library? Downloaded files remain on this device.") },
            confirmButton = { TextButton(onClick = {
                deletingPlaylist = null
                effect {
                    try { repository.action("delete-playlist", JSONObject().put("playlistId", playlist.id)); entries = entries.filterNot { it.id == playlist.id } }
                    finally { if (route == "music") { musicLibrary = null; musicLibraryRevision++ } }
                }
            }) { Text("Delete") } }, dismissButton = { TextButton(onClick = { deletingPlaylist = null }) { Text("Cancel") } })
    }
    removingDownload?.let { item ->
        AlertDialog(onDismissRequest = { removingDownload = null }, title = { Text(if (item.source.optBoolean("automaticCache")) "Remove from cache?" else "Remove download?") },
            text = { Text("Remove ${item.title} from this device?") },
            confirmButton = { TextButton(onClick = {
                removingDownload = null
                effect { downloads.remove(item); deviceRevision++; entries = entries.filterNot { it.source.optString("manifestKey") == item.source.optString("manifestKey") } }
            }) { Text("Remove") } }, dismissButton = { TextButton(onClick = { removingDownload = null }) { Text("Cancel") } })
    }
    playlistName?.let { name ->
        androidx.compose.ui.window.Dialog(onDismissRequest = { if (!busy) { keyboard?.hide(); playlistName = null; renamingPlaylist = null } }) {
        Surface(shape = MaterialTheme.shapes.extraLarge) {
        Column(Modifier.widthIn(max = 480.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (renamingPlaylist != null) "Rename playlist" else "Create playlist", style = MaterialTheme.typography.headlineSmall)
            NativeTextField(name, { playlistName = it.take(120) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(enabled = !busy, onClick = { keyboard?.hide(); playlistName = null; renamingPlaylist = null }) { Text("Cancel") }
            TextButton(enabled = name.isNotBlank() && !busy && pendingOperation == null, onClick = {
                val rename = renamingPlaylist
                if (rename != null) effect {
                    repository.action("rename-playlist", JSONObject().put("playlistId", rename.id).put("name", name.trim()))
                    if (activeCollection?.id == rename.id) activeCollection = rename.copy(title = name.trim())
                    entries = entries.map { if (it.id == rename.id) it.copy(title = name.trim(), source = JSONObject(it.source.toString()).put("title", name.trim())) else it }
                    playlistName = null; renamingPlaylist = null; musicLibraryRevision++
                } else {
                val operation = NativeApiClient.newOperationId()
                effect {
                    journal.begin(operation); pendingOperation = operation
                    val created = try { repository.createPlaylist(name.trim(), operation) }
                    finally { if (route == "music") { musicLibrary = null; musicLibraryRevision++ } }
                    journal.completed(operation); pendingOperation = null; keyboard?.hide(); playlistName = null
                    if (route == "video" && libraryFilter == "playlists" && activeCollection == null) {
                        val library = JSONObject().put("library", JSONObject().put("playlists",
                            org.json.JSONArray().put(created.getJSONObject("playlist"))))
                        entries = (entries + MediaDocuments.library(library, "playlists")).distinctBy { it.id }
                    }
                }
                }
            }) { Text(if (renamingPlaylist != null) "Save" else "Create") }
            }
        }
        }
        }
    }
}
