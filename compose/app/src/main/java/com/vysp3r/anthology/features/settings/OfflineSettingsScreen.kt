package com.vysp3r.anthology.features.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.vysp3r.anthology.features.media.MediaArtwork
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.Alignment
import com.vysp3r.anthology.ManagedMediaStore
import com.vysp3r.anthology.features.media.observeLocalMedia
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*
import com.vysp3r.anthology.features.media.MediaEntry
import com.vysp3r.anthology.ui.*

private val appLabels = linkedMapOf(
    "music" to "Song cache",
    "music-artwork" to "Offline Music artwork",
    "browsing-artwork" to "Browsing thumbnails"
)
private data class StorageCleanup(val title: String, val description: String, val action: suspend () -> String)

@Composable
fun OfflineSettingsScreen(profileId: String, onBack: () -> Unit, api: com.vysp3r.anthology.api.NativeApiClient? = null, offline: Boolean = false, onPlay: ((String, MediaEntry) -> Unit)? = null, openStorageFromDownloads: (() -> Unit)? = null, networkAvailable: Boolean = true) {
    val openDownloads = openStorageFromDownloads != null
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val storage = remember(context, profileId) { OfflineStorage(context, profileId) }
    var snapshot by remember(profileId) { mutableStateOf<OfflineStorageSnapshot?>(null) }
    var busy by remember(profileId) { mutableStateOf(true) }
    var message by remember(profileId) { mutableStateOf("") }
    var section by rememberSaveable(profileId, openDownloads) { mutableStateOf(if (openDownloads) "downloads" else "overview") }
    var choosingLimit by remember(profileId) { mutableStateOf(false) }
    var completed by remember(profileId) { mutableStateOf("") }
    ActionConfirmation(completed) { completed = "" }
    var confirmation by remember(profileId) { mutableStateOf<StorageCleanup?>(null) }
    var entries by remember(profileId, section) { mutableStateOf<List<MediaEntry>?>(null) }
    var unavailableDownloads by remember(profileId, section) { mutableStateOf<String?>(null) }
    var selected by remember(profileId, section) { mutableStateOf<MediaEntry?>(null) }
    var statusFilter by rememberSaveable(profileId, section) { mutableStateOf("All") }
    var page by rememberSaveable(profileId, section) { mutableIntStateOf(0) }
    var refresh by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current
    val route = when (section) { "music-downloads" -> "music"; "video-downloads" -> "video"; else -> null }
    val showingItems = route != null || section in setOf("downloads", "cached-songs")
    suspend fun readEntries(route: String): List<MediaEntry>? = try { storage.list(route) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
    val loadMutex = remember(profileId, section) { Mutex() }
    suspend fun load() = loadMutex.withLock {
        if (!showingItems) {
            snapshot = storage.load()
            return@withLock
        }
        entries = try {
            when (section) {
                "downloads" -> {
                    val music = readEntries("music")
                    val videos = readEntries("video")
                    unavailableDownloads = when {
                        music == null && videos != null -> "Music downloads"
                        videos == null && music != null -> "Video downloads"
                        else -> null
                    }
                    (music.orEmpty() + videos.orEmpty()).takeIf { music != null || videos != null }
                }
                "cached-songs" -> storage.list("music", cached = true).filter { it.available }
                else -> storage.list(requireNotNull(route))
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
    }
    LaunchedEffect(profileId, section, refresh, networkAvailable, lifecycle) {
        lifecycle.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            busy = true
            if (showingItems) {
                var firstRead = true
                observeLocalMedia(ManagedMediaStore::observeChanges) {
                    try { load() }
                    finally { if (firstRead) { firstRead = false; busy = false } }
                }
            } else try { load() } finally { busy = false }
        }
    }
    fun mutate(action: suspend () -> String) {
        if (busy) return
        busy = true; message = ""
        scope.launch {
            try { val result = action(); load(); completed = result }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message = "The change could not be confirmed. Refresh storage before trying again." }
            finally { busy = false }
        }
    }
    fun back() { if (section == "overview" || (openDownloads && section == "downloads")) onBack() else { section = "overview"; message = "" } }
    val music = snapshot?.music
    val label = appLabels[section]
    val used = when (section) {
        "music" -> music?.optLong("storedBytes")
        "music-artwork" -> snapshot?.offlineArtworkBytes
        "browsing-artwork" -> snapshot?.browsingArtworkBytes
        else -> null
    }
    val limit = when (section) { "music" -> music?.optLong("limitMB")?.times(1024 * 1024); else -> null }
    val memory = rememberFocusMemory("storage-$profileId-$section")
    val items = remember(entries, statusFilter) {
        entries.orEmpty().filter { statusFilter == "All" || it.source.optString("downloadState") == statusFilter }
    }
    val lastPage = (items.size - 1).coerceAtLeast(0) / 20
    val currentPage = page.coerceAtMost(lastPage)
    val pageItems = remember(items, currentPage) { items.drop(currentPage * 20).take(20) }
    val visibleKeys = pageItems.map { it.source.getString("manifestKey") }
    val downloadFilter = "Download state"
    CompositionLocalProvider(LocalSettingsFocusMemory provides memory) {
    SettingsPage(when { route == "music" -> "Music downloads"; route == "video" -> "Video downloads"; section == "downloads" -> "Downloads"; section == "cached-songs" -> "Cached songs"; label != null -> label; else -> "Offline" }, ::back,
        wideOverview = section == "overview", scrollKey = "$profileId-$section-$currentPage-$statusFilter", headerActions = {
            if (openStorageFromDownloads != null && section == "downloads") {
                TextButton(onClick = openStorageFromDownloads, modifier = Modifier.directionalFocusTarget()) { Text("Storage") }
            }
            IconButton(onClick = { refresh++ }, enabled = !busy) { Icon(Icons.Default.Refresh, "Refresh storage") }
        }) {

        if (message.isNotBlank()) RequestStatus(message)
        when {
            showingItems -> {
                if (entries == null && !busy) RequestStatus("Offline media could not be read. Reconnect its storage and try again.")
                val unavailable = unavailableDownloads
                if (unavailable != null) RequestStatus("$unavailable could not be read. Reconnect its storage and refresh.", isError = true)
                if (entries?.isEmpty() == true && unavailable == null) Text(when (section) {
                    "cached-songs" -> "No cached songs."
                    "music-downloads" -> "No music downloads saved."
                    "video-downloads" -> "No video downloads saved."
                    else -> "No downloads saved."
                })
                if (section != "cached-songs" && entries != null) {
                    if (!networkAvailable && entries.orEmpty().any { !it.available }) {
                        RequestStatus("Connect to the internet to resume downloads.")
                    }
                    ChoiceAction(downloadFilter, statusFilter, listOf("All", "Ready offline", "Queued", "Downloading", "Paused", "Waiting for unmetered network", "Retry when connected", "Failed", "Incomplete").map { state ->
                        MenuAction(state, state, selected = statusFilter == state) { statusFilter = state; page = 0 }
                    }, memory = memory)
                }
                if (items.isEmpty() && !entries.isNullOrEmpty()) Text("No downloads match this filter.")
                pageItems.forEach { item ->
                    val surface = item.source.getString("downloadRoute")
                    val state = item.source.optString("downloadState")
                    val variant = if (item.source.optBoolean("audioOnly")) "Audio only · " else ""
                    val stored = item.source.optLong("storedBytes")
                    val expected = item.source.optLong("expectedBytes")
                    val transferring = state == "Queued" || state == "Downloading"
                    val waitingForNetwork = state == "Waiting for unmetered network"
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val progressText = if (!item.available && expected > 0) " / ${storageSize(expected)}" else ""
                            FocusAction(item.title, { selected = item }, modifier = Modifier.weight(1f), enabled = !busy,
                                supportingText = "$variant${storageSize(stored)}$progressText · $state",
                                leadingIcon = api?.let { artworkApi ->
                                    { MediaArtwork(item, profileId, surface, artworkApi, offline,
                                        Modifier.width(if (surface == "video") 64.dp else 40.dp).height(40.dp)) }
                                },
                                showSupportingInCompact = true, memory = memory, focusId = item.source.getString("manifestKey"))
                            if (!item.available && !transferring && !waitingForNetwork) {
                                TextButton(onClick = { mutate {
                                    storage.resume(surface, item)
                                    if (item.source.optBoolean("playlistDownload")) "Playlist downloads queued." else "Download queued."
                                } },
                                    enabled = !busy && !offline && networkAvailable, modifier = Modifier.directionalFocusTarget()) {
                                    Text(if (state == "Paused") "Resume" else "Retry")
                                }
                            }
                        }
                        if (transferring && expected > 0) {
                            LinearProgressIndicator(progress = { (stored.toDouble() / expected).toFloat().coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
                if (lastPage > 0) {
                    Text("Page ${currentPage + 1} of ${lastPage + 1}")
                    FocusAction("Previous page", { page = currentPage - 1 }, enabled = currentPage > 0)
                    FocusAction("Next page", { page = currentPage + 1 }, enabled = currentPage < lastPage)
                }
            }
            label != null -> {
                ContentPanel {
                Text(if (section == "browsing-artwork") "On this device" else "This profile on this device", style = MaterialTheme.typography.labelMedium)
                Text(if (used != null) "${storageSize(used)} saved" else "Storage unavailable", style = MaterialTheme.typography.titleMedium)
                Text(when(section) {
                    "music" -> "Songs saved automatically while listening. Oldest unused cached songs are removed when space is needed. Downloads you choose to keep are separate."
                    "music-artwork" -> "Album and playlist covers are saved encrypted for offline viewing, up to 8 MiB. Clearing them does not remove songs."
                    "browsing-artwork" -> "Temporary thumbnails used while browsing. They can load again when connected."
                    else -> "Saved media metadata for this profile."
                }, style = MaterialTheme.typography.bodySmall)
                if (used == null && !busy) RequestStatus("Device storage could not be read. Reopen your local library and try again.")
                if (limit != null) {
                    if (limit > 0) LinearProgressIndicator(progress = { ((used ?: 0L).toFloat() / limit).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    SettingsDestination("storage-limit", "Storage limit", cacheLimitLabel(limit), enabled = !busy) { choosingLimit = true }
                    Text(if (section == "music") "Choose 2–5 GB for regular listening, up to 10 GB if space allows. Caching pauses below 512 MB free. Active songs are retained while in use."
                        else "Reducing the limit removes older saved content. Off removes saved content and stops new caching.", style = MaterialTheme.typography.bodySmall)
                }
                val clearable = if (section == "music") music?.optLong("clearableBytes") else used
                val clearLabel = when (section) {
                    "music" -> "Clear song cache"
                    "music-artwork" -> "Clear offline Music artwork"
                    else -> "Clear browsing thumbnails"
                }
                FocusAction(clearLabel, {
                    val app = section
                    val size = storageSize(clearable ?: 0)
                    val description = when (app) {
                        "music" -> "Remove about $size of unused cached songs. Active songs and deliberate downloads are kept. The cache can fill again as you listen."
                        "music-artwork" -> "Remove about $size of album and playlist covers saved for offline viewing. Your library and downloads are kept."
                        else -> "Remove about $size of browsing thumbnails. Offline Music covers are kept."
                    }
                    confirmation = StorageCleanup("$clearLabel?", description) {
                        when (app) {
                            "music" -> {
                                val remaining = storage.clearMusic().getLong("storedBytes")
                                if (remaining > 0) "Unused song cache cleared. ${storageSize(remaining)} remains in use." else "Song cache cleared."
                            }
                            "music-artwork" -> { storage.clearApp(app); "Offline Music artwork cleared." }
                            else -> { storage.clearBrowsingArtwork(); "Browsing thumbnails cleared." }
                        }
                    }
                }, enabled = !busy && clearable != null && clearable > 0, tone = ActionTone.Danger)
                }
            }
            else -> {
                TvContentColumns(first = {
                ContentPanel {
                    Text(snapshot?.totalBytes?.let { "${storageSize(it)} saved" } ?: if (busy) "Loading usage…" else "Some storage is unavailable", style = MaterialTheme.typography.titleLarge)
                    Text("Your library on this device", style = MaterialTheme.typography.bodySmall)
                    StorageUsageLine("Music downloads", snapshot?.downloads?.get("music")?.bytes)
                    StorageUsageLine("Video downloads", snapshot?.downloads?.get("video")?.bytes)
                    StorageUsageLine("Automatic song cache", music?.optLong("storedBytes"))
                    StorageUsageLine("Offline Music artwork", snapshot?.offlineArtworkBytes)
                    StorageUsageLine("Browsing thumbnails", snapshot?.browsingArtworkBytes)
                }
                SectionHeading("Downloads")
                ContentPanel {
                SettingsDestination("all-downloads", "All downloads") { section = "downloads"; message = "" }
                SettingsDestination("cached-songs", "Cached songs") { section = "cached-songs"; message = "" }
                for ((id, title) in listOf("music" to "Music downloads", "video" to "Video downloads")) {
                    val usage = snapshot?.downloads?.get(id)
                    SettingsDestination("$id-downloads", title,
                        usage?.let { "${it.complete} complete · ${it.partial} incomplete · ${storageSize(it.bytes)}" } ?: if (busy) "Loading…" else "Storage unavailable") {
                        section = "$id-downloads"; message = ""
                    }
                }
        Text("Download destination applies to Music and Videos.", style = MaterialTheme.typography.bodySmall)
                DownloadStorageSettings()
                }
                }, second = {
                SectionHeading("Automatic storage")
                ContentPanel {
                for ((id, title) in appLabels) {
                    val bytes = when (id) {
                        "music" -> music?.optLong("storedBytes")
                        "music-artwork" -> snapshot?.offlineArtworkBytes
                        else -> snapshot?.browsingArtworkBytes
                    }
                    val cap = music?.optLong("limitMB")?.times(1024 * 1024)?.takeIf { id == "music" }
                    SettingsDestination(id, title, if (bytes == null) { if (busy) "Loading…" else "Storage unavailable" }
                        else "${storageSize(bytes)} saved · ${cap?.let { "Limit: ${cacheLimitLabel(it)}" } ?: "Automatic"}") {
                        section = id; message = ""
                    }
                }
                }
                })
            }
        }
    }
    }
    if (choosingLimit && label != null) AdaptiveActionMenu("$label storage limit", (if (section == "music") com.vysp3r.anthology.ManagedMediaStore.MUSIC_CACHE_LIMITS_MB
        else listOf(0L, 10L, 25L, 50L, 100L, 250L, 500L, 1024L)).map { mb ->
        MenuAction(mb.toString(), cacheLimitLabel(mb * 1024 * 1024), selected=limit==mb*1024*1024) {
            choosingLimit = false
            val app = section
            mutate { storage.limit(app, mb); "$label storage limit changed to ${cacheLimitLabel(mb * 1024 * 1024)}." }
        }
    }, { choosingLimit = false })
    RestoreDirectionalFocus(memory, if (showingItems) visibleKeys.firstOrNull() ?: downloadFilter else "music-downloads",
        listOf(section, statusFilter, currentPage, visibleKeys, selected == null, confirmation == null, busy))
    selected?.let { item ->
        val target = item.source.getString("downloadRoute")
        val current = entries?.firstOrNull { it.source.optString("manifestKey") == item.source.optString("manifestKey") } ?: item
        val state = current.source.optString("downloadState")
        val plan = current.source.optBoolean("playlistDownload")
        AdaptiveActionMenu(item.title, buildList {
            if (current.available && onPlay != null) add(MenuAction("play", "Play offline") {
                selected = null
                onPlay(target, current)
            })
            if (!current.available && state in setOf("Queued", "Downloading", "Waiting for unmetered network") && !offline) add(MenuAction("pause", if (item.source.optBoolean("playlistDownload")) "Pause playlist downloads" else "Pause download") {
                selected = null
                mutate { storage.pause(target, current); if (item.source.optBoolean("playlistDownload")) "Playlist downloads paused." else "Download paused." }
            })
            if (!current.available && state !in setOf("Queued", "Downloading", "Waiting for unmetered network") && !offline && networkAvailable) {
                val label = if (state == "Paused") (if (plan) "Resume playlist downloads" else "Resume download")
                    else (if (plan) "Retry playlist downloads" else "Retry download")
                add(MenuAction("resume", label) {
                    selected = null
                    mutate { storage.resume(target, current); if (plan) "Playlist downloads queued." else "Download queued." }
                })
            }
            add(MenuAction("remove", if (section == "cached-songs") "Remove cached song" else "Remove download", tone = ActionTone.Danger) {
                selected = null
                confirmation = StorageCleanup("Remove offline copy?", "Remove ${item.title} from this device (about ${storageSize(item.source.optLong("storedBytes"))})?") {
                    storage.remove(target, item)
                    if (section == "cached-songs") "Cached song removed." else "Download removed."
                }
            })
        }, { selected = null })
    }
    confirmation?.let { cleanup -> AlertDialog(onDismissRequest = { confirmation = null }, title = { Text(cleanup.title) }, text = { Text(cleanup.description) },
        confirmButton = { TextButton(enabled = !busy, onClick = { confirmation = null; mutate(cleanup.action) }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Remove") } },
        dismissButton = { TextButton(onClick = { confirmation = null }) { Text("Cancel") } }) }
}

@Composable
private fun StorageUsageLine(label: String, bytes: Long?) {
    Text("$label · ${bytes?.let(::storageSize) ?: "Unavailable"}", style = MaterialTheme.typography.bodySmall)
}
private fun cacheLimitLabel(bytes: Long): String = if (bytes == 0L) "Off" else storageSize(bytes)
internal fun storageSize(bytes: Long): String = when {
    bytes <= 0 -> "0 MB"
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${(bytes + 1023) / 1024} KB"
    bytes < 1024 * 1024 * 1024 -> String.format(java.util.Locale.getDefault(), "%.1f MB", bytes / (1024.0 * 1024))
    else -> String.format(java.util.Locale.getDefault(), "%.1f GB", bytes / (1024.0 * 1024 * 1024))
}
