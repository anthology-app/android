package com.vysp3r.anthology.features.media

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vysp3r.anthology.ui.*
import org.json.JSONObject

internal val LocalFlipTab = compositionLocalOf<((String) -> Unit)?> { null }

@Composable
internal fun FlipNavigation(
    route: String,
    section: String,
    searchLabel: String,
    search: (() -> Unit)?,
    more: () -> Unit
) {
    val tab = LocalFlipTab.current
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.surfaceContainer) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // Reserve two 48 dp actions and enough room for both tab labels.
            // Search remains in More if the text needs the extra width.
            val directSearch = maxWidth >= 96.dp + 108.dp * LocalDensity.current.fontScale
            Row(verticalAlignment = Alignment.CenterVertically) {
                for ((id, title) in listOf("music" to "Music", "video" to "Videos")) {
                    val active = id == route
                    // Reserve the outline for keypad focus, independently of tab selection.
                    FocusAction(title, { tab?.invoke(id) }, Modifier.weight(if (active) 1.2f else 1f)
                        .semantics { selected = active }, contentPadding = PaddingValues(3.dp),
                        headlineContent = {
                            val highlight = if (active) Modifier.background(colors.secondaryContainer,
                                MaterialTheme.shapes.small) else Modifier
                            Column(Modifier.fillMaxWidth().then(highlight).padding(vertical = 2.dp),
                                horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(title, style = MaterialTheme.typography.labelLarge, maxLines = 1,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                    color = if (active) colors.onSecondaryContainer else LocalContentColor.current)
                                if (active) Text(section, style = MaterialTheme.typography.labelMedium,
                                    color = colors.onSecondaryContainer, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        })
                }
                if (directSearch) IconButton(onClick = { search?.invoke() }, enabled = search != null,
                    modifier = Modifier.size(48.dp).directionalFocusTarget()) {
                    Icon(Icons.Default.Search, searchLabel)
                }
                MediaIconButton("More", Icons.Default.MoreHoriz, more)
            }
        }
    }
}

@Composable
internal fun FlipPlayback(
    title: String,
    playing: Boolean,
    expand: () -> Unit,
    toggle: () -> Unit,
    close: (() -> Unit)? = null,
    progress: Float? = null
) {
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.primaryContainer) {
        Box(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FocusAction(title, expand, Modifier.weight(1f).semantics {
                    contentDescription = if (close == null) "Expand music" else "Expand video"
                    stateDescription = if (playing) "Playing" else "Paused"
                }, labelMaxLines = 1, contentPadding = PaddingValues(horizontal = 6.dp),
                    leadingIcon = { Icon(Icons.Default.KeyboardArrowUp, null, Modifier.size(20.dp)) })
                IconButton(toggle, Modifier.size(48.dp).directionalFocusTarget()) {
                    Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                        if (playing) "Pause" else "Play", tint = colors.onPrimary,
                        modifier = Modifier.size(36.dp).background(colors.primary, CircleShape).padding(6.dp))
                }
                if (close != null) MediaIconButton("Close video", Icons.Default.Close, close)
            }
            if (progress != null) Box(Modifier.align(Alignment.TopStart)
                .fillMaxWidth(progress).height(2.dp).background(colors.primary))
        }
    }
}

@Composable
internal fun FlipMusicPlayback(snapshot: JSONObject, expand: () -> Unit, command: (String) -> Unit) {
    val active = snapshot.optBoolean("playWhenReady")
    val duration = snapshot.optDouble("duration")
    val position = snapshot.optDouble("position")
    val progress = if (duration.isFinite() && duration > 0 && position.isFinite())
        (position / duration).toFloat().coerceIn(0f, 1f) else null
    FlipPlayback(snapshot.getJSONObject("item").optString("title"), active, expand,
        { command(if (active) "pause" else "play") }, progress = progress)
}

@Composable
internal fun FlipSearch(label: String, initial: String, filter: Boolean, cancel: () -> Unit, submit: (String) -> Unit) {
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var draft by remember { mutableStateOf(initial) }
    val canSubmit = filter || draft.isNotBlank()
    val go = {
        if (canSubmit) {
            keyboard?.hide()
            submit(draft.trim())
        }
    }
    val back = { keyboard?.hide(); cancel() }
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AppSearchField(draft, { draft = it.take(200) }, Modifier.focusRequester(requester), label, onSearch = go)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FocusAction("Back", back, Modifier.weight(1f), centerLabel = true)
            FocusAction(if (filter) "Apply" else "Find", go, Modifier.weight(1f).semantics {
                contentDescription = if (filter) "Apply filter" else "Submit search"
            }, enabled = canSubmit, centerLabel = true, tone = ActionTone.Primary)
        }
        Text("Select to edit · Enter to ${if (filter) "apply" else "search"}",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    LaunchedEffect(Unit) { withFrameNanos { }; requester.requestFocus() }
}

private fun flipSubtitle(item: MediaEntry): String {
    if (!item.available) return if (item.source.has("manifestKey")) "Download incomplete" else "Unavailable"
    val type = when (item.type) {
        "music-video" -> "Music video"
        "audio", "track" -> "Song"
        else -> item.type.replaceFirstChar { it.uppercase() }
    }
    val duration = item.source.optDouble("durationSeconds")
    val detail = when {
        !item.playable -> type
        item.type == "live" -> "Live"
        duration.isFinite() && duration > 0 -> mediaTime(duration)
        else -> null
    }
    val creator = item.artist.takeUnless { it.isBlank() || it == item.title }
    return listOfNotNull(detail, creator).joinToString(" · ").ifBlank { type }
}

@Composable
internal fun FlipRows(rows: List<MediaEntry>, state: LazyListState, memory: FocusMemory, location: Any,
    enabled: Boolean, open: (MediaEntry) -> Unit, actions: (MediaEntry) -> Unit,
    more: () -> Unit, footer: @Composable () -> Unit) {
    val rowHeight = if (LocalDensity.current.fontScale > 1.15f) 60.dp else 48.dp
    LazyColumn(Modifier.fillMaxSize(), state = state) {
        itemsIndexed(rows, key = { _, item -> item.occurrenceIdentity }) { index, item ->
            val id = item.occurrenceIdentity
            val show = { memory.record(id); actions(item) }
            Box(Modifier.padding(start = 4.dp)) {
                if (index > 0) HorizontalDivider(Modifier.padding(start = 8.dp, end = 12.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FocusAction(item.title, { memory.record(id); open(item) },
                        Modifier.weight(1f).heightIn(min = rowHeight).onPreviewKeyEvent { event ->
                            if (!enabled) return@onPreviewKeyEvent false
                            val action = when (event.key) {
                                Key.DirectionLeft -> more
                                Key.DirectionRight -> show
                                else -> return@onPreviewKeyEvent false
                            }
                            if (event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) action()
                            true
                        }, enabled = enabled, memory = memory, focusId = id,
                        onHeldSelect = show, trailingContent = {},
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        labelMaxLines = 1, supportingMaxLines = 1, showSupportingInCompact = true,
                        supportingText = flipSubtitle(item))
                    MediaIconButton("Actions for ${item.title}", Icons.Default.MoreVert, show)
                }
            }
        }
        item(key = "flip-footer") { footer() }
    }
    // Wait for the lazy target to be attached. Avoid resetting scroll on a playback tick.
    LaunchedEffect(location, rows.isEmpty(), enabled) {
        if (!enabled || rows.isEmpty()) return@LaunchedEffect
        val key = memory.lastId
        val saved = if (key.isEmpty()) -1 else rows.indexOfFirst { it.occurrenceIdentity == key }
        val index = if (saved >= 0) saved else rows.indexOfFirst { it.available }.coerceAtLeast(0)
        if (state.layoutInfo.visibleItemsInfo.none { it.index == index }) state.scrollToItem(index)
        withFrameNanos { }
        memory.restore(rows[index].occurrenceIdentity)
    }
}
