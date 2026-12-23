package com.vysp3r.anthology.features.media

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.shape.CircleShape
import org.json.JSONObject
import com.vysp3r.anthology.ui.*

internal fun musicSection(item: MediaEntry) = when (item.type) {
    "artist" -> "Artists"
    "album" -> "Albums"
    "playlist" -> "Playlists"
    "video", "music-video" -> "Music videos"
    else -> "Songs"
}

/** Artist shelves retain the normalized provider order and labels (including releases and related artists). */
internal fun musicArtistSections(page: JSONObject): List<Pair<String, List<MediaEntry>>> {
    val sections = mutableListOf<Pair<String, List<MediaEntry>>>()
    val covered = mutableSetOf<String>()
    MediaDocuments.objects(page.optJSONArray("shelves")).take(20).forEach { shelf ->
        val title = shelf.optString("title").trim().take(120)
        val groups = MediaDocuments.objects(shelf.optJSONArray("items")).take(500)
            .mapNotNull(MediaDocuments::entry).distinctBy { "${it.type}:${it.id}" }.groupBy(::musicSection)
        groups.forEach { (kind, items) ->
            val label = when {
                title.isBlank() || title.equals("Discovery", ignoreCase = true) -> kind
                groups.size == 1 -> title
                else -> "$title · $kind"
            }
            sections.add(label to items)
            items.forEach { covered.add("${it.type}:${it.id}") }
        }
    }
    // Some older/continuation responses contain only flat items. Type-based fallback
    // never guesses whether an album is a single or an artist is a recommendation.
    MediaDocuments.page(page).filterNot { "${it.type}:${it.id}" in covered }
        .groupBy(::musicSection).forEach { (kind, items) -> sections.add(kind to items) }
    return sections
}

/** Ordered, profile-owned content already returned by bootstrap; no fabricated recommendations. */
internal fun musicLibraryItems(library: JSONObject?, filter: String): List<MediaEntry> {
    if (library == null) return emptyList()
    val collections = when (filter) {
        "playlists" -> listOf("playlists", "savedPlaylists")
        "albums" -> listOf("albums")
        "artists" -> listOf("follows")
        "songs" -> listOf("likes")
        "recent" -> listOf("history")
        else -> listOf("playlists", "savedPlaylists", "albums", "follows", "likes")
    }
    // Index the complete, transaction-consistent snapshot before paging. A new sync
    // revision replaces this index as a unit. No offset can drift between queries.
    val keys = hashSetOf<String>()
    val records = buildList {
        for (collection in collections) {
            val source = library.optJSONArray(collection) ?: continue
            for (index in 0 until source.length()) {
                val record = source.optJSONObject(index) ?: continue
                val payload = record.optJSONObject("payload") ?: record
                val id = if (collection == "playlists") record.optString("playlistId")
                    else record.optString("subjectId",payload.optString("id",payload.optString("mediaId")))
                val type = when (collection) {
                    "playlists","savedPlaylists" -> "playlist"
                    "albums" -> "album"
                    "follows" -> "artist"
                    else -> payload.optString("type","video")
                }
                if (id.isNotBlank() && keys.add("$type:$id")) add(collection to record)
            }
        }
    }
    return QueueWindow(records.size) { index ->
        val (collection, record) = records[index]
        requireNotNull(MediaDocuments.libraryRow(record,collection))
    }
}

@Composable
internal fun MusicShelfHeading(title: String, onViewAll: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
        if (onViewAll != null) TextButton(onClick = onViewAll) { Text("View all") }
    }
}

@Composable
internal fun MusicLibrarySummary(count: Int, filter: String, sort: String, loaded: Boolean, onSort: (String) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    val noun = when(filter) { "artists" -> "artist"; "albums" -> "album"; "playlists" -> "playlist"; else -> "song" }
    Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically) {
        Text(if(loaded) "$count $noun${if(count==1) "" else "s"}" else "Your library",
            Modifier.weight(1f).padding(start=8.dp), style=MaterialTheme.typography.labelLarge,
            color=MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick={choosing=true}, modifier=Modifier.heightIn(min=48.dp).directionalFocusTarget()
            .semantics { contentDescription="Sort: " + musicSortChoices.first { it.first==sort }.second }) {
            Icon(Icons.Default.Sort, null, Modifier.size(20.dp))
            Spacer(Modifier.width(6.dp))
            Text("Sort")
        }
    }
    if(choosing) AdaptiveActionMenu("Sort music", musicSortChoices.map { (id,label) ->
        MenuAction(id,label,selected=id==sort) { onSort(id) }
    }, {choosing=false}, choice=true)
}

@Composable
internal fun MusicEmptyState(title: String, message: String, action: String? = null, onAction: () -> Unit = {}) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            if (action != null) TextButton(onClick = onAction) { Text(action) }
        }
    }
}

@Composable
internal fun MusicLoadingPlaceholder() {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        repeat(3) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(Modifier.size(48.dp), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh) {}
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(Modifier.fillMaxWidth(.7f).height(14.dp), shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainerHigh) {}
                    Surface(Modifier.fillMaxWidth(.45f).height(10.dp), shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainerLow) {}
                }
            }
        }
    }
}

/** One presentation for songs in search, collections and the library. */
@Composable
internal fun MusicSongRow(item: MediaEntry, current: Boolean, status: String?, enabled: Boolean,
    memory: FocusMemory, onOpen: () -> Unit, onActions: () -> Unit,
    focusId: String = "${item.type}:${item.id}",
    actionLabel: String = "Queue, library and download actions",
    artwork: @Composable () -> Unit) {
    AppItemRow(item.title, onOpen, enabled = enabled, selected = current,
        supportingText = listOfNotNull(musicSection(item).removeSuffix("s").takeIf { !item.playable && item.type !in setOf("album", "playlist") }, item.artist.takeIf { item.type != "playlist" && it.isNotBlank() && !(item.type == "artist" && it.equals(item.title, ignoreCase = true)) },
            mediaTime(item.source.optDouble("durationSeconds")).takeIf { item.source.optDouble("durationSeconds", 0.0) > 0 },
            "Now playing".takeIf { current }).joinToString(" · "),
        statusText = status, actionLabel = actionLabel,
        memory = memory, focusId = focusId, onActions = onActions, leadingIcon = artwork,
        showActionsButton = true)
}

@Composable
internal fun MusicCollectionCard(item: MediaEntry, enabled: Boolean, modifier: Modifier = Modifier,
    onOpen: () -> Unit, onActions: () -> Unit, memory: FocusMemory? = null,
    focusId: String = "${item.type}:${item.id}", artwork: @Composable () -> Unit) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (item.type == "artist") FocusAction(item.title, onOpen, enabled = enabled, onHeldSelect = onActions,
            memory = memory, focusId = focusId, contentPadding = PaddingValues(4.dp),
            content = {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(Modifier.widthIn(max = 160.dp).clip(CircleShape)) { artwork() }
                    Text(item.title, Modifier.fillMaxWidth(), style = MaterialTheme.typography.titleMedium,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
            })
        else FocusAction(item.title, onOpen, enabled = enabled, onHeldSelect = onActions,
            memory = memory, focusId = focusId,
            cardBackground = false, stackedIcon = true, leadingIcon = { Box(Modifier.clip(if (item.type == "artist") CircleShape else MaterialTheme.shapes.large)) { artwork() } }, labelMinLines = 2, labelMaxLines = 2,
            supportingText = item.artist.takeIf { item.type == "album" && it.isNotBlank() }, supportingMaxLines = 1,
            contentPadding = PaddingValues(8.dp))

    }
}

/** Scrollable choices also retain native keypad/TV focus behavior. */
@Composable
internal fun MusicChoices(choices: List<Pair<String, String>>, selected: String?, enabled: Boolean = true,
    choiceEnabled: (String) -> Boolean = { true }, groupedLibrary: Boolean = false, startAtSelected: Boolean = true,
    onSelect: (String) -> Unit) {
    val directional = LocalAppLayout.current in setOf(AppLayout.Compact, AppLayout.Tv)
    val first = if (startAtSelected) choices.indexOfFirst { it.first == selected }.coerceAtLeast(0) else 0
    LazyRow(state = rememberLazyListState(first), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        items(choices, key = { it.first }) { (id, label) ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (groupedLibrary && id == "downloaded") {
                    VerticalDivider(Modifier.height(28.dp))
                    Text("On this device", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (directional) FocusAction(label, { onSelect(id) }, enabled = enabled && choiceEnabled(id), selected = selected == id,
                    modifier = Modifier.widthIn(min = 80.dp, max = 180.dp), labelMaxLines = 2)
                else FilterChip(selected = selected == id, onClick = { onSelect(id) }, enabled = enabled && choiceEnabled(id), label = { Text(label) })
            }
        }
    }
}

internal fun musicDeviceStatus(item: MediaEntry?): String? = when {
    item == null -> null
    item.source.optBoolean("automaticCache") && item.available -> "Temporary cache · ready offline"
    item.available -> "Downloaded · ready offline"
    else -> {
        val total = item.source.optLong("expectedBytes")
        val stored = item.source.optLong("storedBytes")
        if (total > 0) "Download incomplete · ${(stored.toDouble() / total * 100).toInt().coerceIn(0, 100)}%" else "Download incomplete · resume to play offline"
    }
}

/** Keep library recovery/empty presentation outside the large screen coordinator. */
@Composable
internal fun MusicLibraryEmptyState(filter: String, unavailable: Boolean, failed: Boolean, retry: () -> Unit,
    offline: Boolean = false, onSearch: () -> Unit = {}, onStorage: (() -> Unit)? = null, onCreatePlaylist: (() -> Unit)? = null) {
    if (unavailable && failed) MusicEmptyState("Library unavailable", "Your music has not been removed. Try loading it again.", "Try again", retry)
    else if (unavailable) { MusicLoadingPlaceholder() }
    else when (filter) {
        "cached" -> MusicEmptyState("No temporarily cached songs", "Turn on Song cache, then listen online. Complete songs appear here automatically and may be removed to make space.",
            if (onStorage != null) "Open storage settings" else null, { onStorage?.invoke() })
        "downloaded" -> MusicEmptyState("No downloaded songs yet", "Download songs from their actions while online. Downloads stay on this device until you remove them.",
            if (offline) null else "Find music to download", onSearch)
        "playlists" -> MusicEmptyState("No playlists yet", "Create a playlist, then add songs from their actions.",
            if (!offline && onCreatePlaylist != null) "Create playlist" else null, { onCreatePlaylist?.invoke() })
        "albums" -> MusicEmptyState("No saved albums yet", "Save an album from its actions to find it here.", if (offline) null else "Find albums", onSearch)
        "artists" -> MusicEmptyState("No followed artists yet", "Follow an artist from their actions to find them here.", if (offline) null else "Find artists", onSearch)
        "recent" -> MusicEmptyState("No recently played music", "Songs you listen to appear here.", if (offline) null else "Find music", onSearch)
        else -> MusicEmptyState("No liked songs yet", "Like songs from search or the player to keep them here.", if (offline) null else "Find songs", onSearch)
    }
}

@Composable
internal fun MusicActionsHint(onDismiss: () -> Unit) {
    val directional = LocalAppLayout.current in setOf(AppLayout.Compact, AppLayout.Tv)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(if (directional) "Hold Select on a song for queue, library and download actions."
            else "Touch and hold a song, then release for queue, library and download actions.",
            Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp).directionalFocusTarget()) {
            Icon(Icons.Default.Close, contentDescription = "Dismiss song actions hint")
        }
    }
}
