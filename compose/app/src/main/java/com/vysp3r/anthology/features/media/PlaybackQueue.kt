package com.vysp3r.anthology.features.media

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.semantics.dismiss
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.ui.*
import org.json.JSONObject

@Composable
internal fun PlaybackDiagnostics(lines: List<String>, dismiss: () -> Unit, recovery: MenuAction?) {
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 480.dp).fillMaxWidth().safeDrawingPadding(),
            shape = MaterialTheme.shapes.large) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Playback diagnostics", style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() })
                HorizontalDivider()
                lines.forEach { line ->
                    Text(line, style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.fillMaxWidth().directionalFocusTarget().focusable().padding(4.dp))
                }
                if (recovery != null) FocusAction(recovery.label, { dismiss(); recovery.invoke() },
                    enabled = recovery.enabled, tone = ActionTone.Primary)
                FocusAction("Close", dismiss)
            }
        }
    }
}

internal val LocalMusicArtworkSize = compositionLocalOf { 280.dp }
internal val LocalCompactPlayerShort = compositionLocalOf { false }

/** Center the measured content, including transport, in the full safe viewport.
 * Clamp the header compensation when a short window has no spare space. */
private fun Modifier.balancePlayerGroup(bodyHeight: Dp, headerHeight: Dp) = layout { measurable, constraints ->
    val group = measurable.measure(constraints)
    val spareAbove = ((bodyHeight.roundToPx() - group.height) / 2).coerceAtLeast(0)
    val correction = minOf(headerHeight.roundToPx() / 2, spareAbove)
    layout(group.width, group.height) { group.placeRelative(0, -correction) }
}

/** Queue is a page of the expanded player, never a browse destination or playback owner. */
@Composable
internal fun MusicPlayerSheet(snapshot: JSONObject, queueExpanded: Boolean,
    onQueueExpanded: (Boolean) -> Unit, onDismiss: () -> Unit, onCommand: (String) -> Unit,
    onActions: (() -> Unit)? = null,
    stayAwake: Boolean = false,
    fullscreenContent: (@Composable () -> Unit)? = null,
    onExitFullscreen: (() -> Unit)? = null,
    controls: @Composable ColumnScope.() -> Unit = {},
    artwork: @Composable () -> Unit = {},
    queueContent: @Composable ColumnScope.() -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val back = { if (onExitFullscreen != null) onExitFullscreen() else if (queueExpanded) onQueueExpanded(false) else onDismiss() }
    val queueFocus = rememberFocusMemory("music-player-queue-toggle")
    var queueVisited by remember { mutableStateOf(queueExpanded) }
    LaunchedEffect(queueExpanded) { if (queueExpanded) queueVisited = true }
    val count = snapshot.optJSONArray("items")?.length() ?: 0
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var draggingPlayer by remember { mutableStateOf(false) }
    val offset by animateFloatAsState(dragOffset,
        animationSpec = if (draggingPlayer || LocalReducedMotion.current) snap() else spring(), label = "Player drag")
    val dismissPlayer by rememberUpdatedState(onDismiss)
    val dismissDistance = with(LocalDensity.current) { 72.dp.toPx() }
    Dialog(onDismissRequest = back, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        CompactStatusBar()
        KeepExpandedPlayerAwake(stayAwake)
        // Older Compose floating dialogs may retain platform bar fitting on API36.
        // Let AppScreen own the insets across the complete fullscreen window.
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        val lightBars = MaterialTheme.colorScheme.surface.luminance() > .5f
        SideEffect {
            window?.let {
                androidx.core.view.WindowCompat.getInsetsController(it, it.decorView).apply {
                    isAppearanceLightStatusBars = lightBars
                    isAppearanceLightNavigationBars = lightBars
                }
            }
            if (android.os.Build.VERSION.SDK_INT >= 30) window?.let {
                val attributes = it.attributes
                if (attributes.fitInsetsTypes != 0) {
                    attributes.setFitInsetsTypes(0)
                    it.attributes = attributes
                }
            }
        }
        BackHandler(onBack = back)
        val compact = LocalAppLayout.current == AppLayout.Compact
        if (fullscreenContent != null) fullscreenContent()
        else Surface(Modifier.fillMaxSize().graphicsLayer { translationY = offset }, color = MaterialTheme.colorScheme.surface) {
            BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding().then(if(LocalAppLayout.current==AppLayout.Tv) Modifier.padding(horizontal=24.dp,vertical=12.dp) else Modifier), contentAlignment = Alignment.TopCenter) {
                // Reserve space for title, seek, transport and options before allocating artwork.
                // Short/large-text windows scroll; controls never extend beyond the window.
                val tv = LocalAppLayout.current == AppLayout.Tv && maxWidth >= 640.dp
                val sideBySide = tv || (!compact && maxWidth >= 640.dp && maxWidth > maxHeight)
                val headerHeight = if (compact) 48.dp else 56.dp
                val bodyHeight = (maxHeight - headerHeight).coerceAtLeast(0.dp)
                val artworkSize = if (sideBySide) (maxHeight - 160.dp).coerceIn(64.dp, 420.dp)
                    else (maxHeight - 380.dp).coerceIn(64.dp, 360.dp)
                CompositionLocalProvider(LocalMusicArtworkSize provides artworkSize,
                    LocalCompactPlayerShort provides (compact && maxHeight < 360.dp)) {
                    Column(Modifier.widthIn(max = if (sideBySide) 1100.dp else 520.dp).fillMaxWidth().fillMaxHeight()
                        .padding(horizontal = if (compact) 8.dp else 16.dp)) {
                        Box(Modifier.fillMaxWidth().testTag("music-player-header").then(
                            if (!tv && !queueExpanded) Modifier
                                .semantics { contentDescription = "Swipe down to close player"; dismiss { dismissPlayer(); true } }
                                .pointerInput(dismissDistance) {
                                    detectVerticalDragGestures(
                                        onDragStart = { draggingPlayer = true },
                                        onDragCancel = { draggingPlayer = false; dragOffset = 0f },
                                        onDragEnd = {
                                            if (dragOffset >= dismissDistance) dismissPlayer()
                                            draggingPlayer = false
                                            dragOffset = 0f
                                        },
                                        onVerticalDrag = { change, amount ->
                                            change.consume()
                                            dragOffset = (dragOffset + amount).coerceAtLeast(0f)
                                        })
                                } else Modifier)) {
                        Row(Modifier.fillMaxWidth().heightIn(min = if (compact) 48.dp else 56.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (queueExpanded) {
                                if(tv) AppHeaderAction("Now playing", Icons.Default.ArrowBack, onClick=back)
                                else MediaIconButton("Back", Icons.Default.ArrowBack, back)
                            } else if(!compact) FocusAction("Up next ($count)", { onQueueExpanded(true) },
                                modifier=Modifier.widthIn(max=if(tv) 200.dp else 160.dp).semantics { contentDescription="Up next · $count" },
                                memory=queueFocus, focusId="up-next", contentPadding=PaddingValues(horizontal=8.dp,vertical=4.dp),
                                leadingIcon={ Icon(Icons.Default.QueueMusic,null) })
                            else FocusAction("Up next", { onQueueExpanded(true) }, modifier = Modifier.size(48.dp),
                                memory = queueFocus, focusId = "up-next", contentPadding = PaddingValues(0.dp),
                                content = { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Icon(Icons.Default.QueueMusic, "Up next · $count")
                                } })
                            if (queueExpanded) Text("Up next", Modifier.weight(1f).semantics { heading() },
                                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                            else if (LocalFlip.current) Text("Now playing", Modifier.weight(1f).padding(top = 8.dp),
                                style = MaterialTheme.typography.titleSmall, maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                            else if(tv) Text("Now playing", Modifier.weight(1f), style=MaterialTheme.typography.titleLarge,
                                textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                            else Spacer(Modifier.weight(1f).height(48.dp))
                            if (onActions != null && !queueExpanded) {
                                if(tv) AppHeaderAction("Player actions", Icons.Default.MoreVert, onClick=onActions)
                                else MediaIconButton("Player actions", Icons.Default.MoreVert, onActions)
                            }
                            else Spacer(Modifier.size(48.dp))
                        }
                        if (!tv && !queueExpanded) Box(Modifier.align(Alignment.TopCenter).padding(top = 8.dp)
                            .size(width = 40.dp, height = 4.dp).testTag("music-swipe-handle")
                            .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .5f), RoundedCornerShape(2.dp)))
                        }
                        if (queueExpanded) Column(Modifier.weight(1f).fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp), content = queueContent)
                        else if (sideBySide) Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f).balancePlayerGroup(bodyHeight, headerHeight), contentAlignment = Alignment.Center) { artwork() }
                            BoxWithConstraints(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                                Column(Modifier.fillMaxWidth().balancePlayerGroup(maxHeight, headerHeight).heightIn(max = maxHeight)) {
                                    Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()),
                                        verticalArrangement = Arrangement.spacedBy(4.dp), content = content)
                                    Column(Modifier.fillMaxWidth(), content = controls)
                                }
                            }
                        } else {
                            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                Column(Modifier.fillMaxWidth().balancePlayerGroup(maxHeight, headerHeight).heightIn(max = maxHeight)) {
                                    Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState())
                                        .padding(vertical = if (compact) 0.dp else 4.dp),
                                        verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 8.dp)) {
                                        artwork()
                                        content()
                                    }
                                    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), content = controls)
                                }
                            }
                        }
                        if (queueExpanded) {
                            if (!compact) Box(Modifier.padding(bottom = if (tv) 4.dp else 8.dp)) {
                                MusicQueuePlayer(snapshot, { onQueueExpanded(false) }, onCommand)
                            }
                        }
                    }
                }
            }
        }
        if (queueVisited && !queueExpanded) RestoreDirectionalFocus(queueFocus, "up-next", queueExpanded)
    }
}

/** A fixed queue footer uses the same row and transport targets as the rest of Music. */
@Composable
private fun MusicQueuePlayer(snapshot: JSONObject, onExpand: () -> Unit, onCommand: (String) -> Unit) {
    val item = snapshot.optJSONObject("item") ?: return
    val playing = snapshot.optBoolean("playWhenReady")
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                FocusAction("Now playing", onExpand,
                    modifier = Modifier.weight(1f), labelMaxLines = 2, supportingMaxLines = 1,
                    supportingText = item.optString("title").ifBlank { item.optString("author", item.optString("artist")) },
                    leadingIcon = { Icon(Icons.Default.KeyboardArrowDown, null) },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp))
                MediaIconButton(if (playing) "Pause" else "Play", if (playing) Icons.Default.Pause else Icons.Default.PlayArrow) {
                    onCommand(if (playing) "pause" else "play")
                }
                MediaIconButton("Next track", Icons.Default.SkipNext) { onCommand("next") }
            }
        }
    }
}

/** Audio follows the normal screen timeout unless the profile explicitly opts in. */
@Composable
private fun KeepExpandedPlayerAwake(enabled: Boolean) {
    val view = LocalView.current
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(view, lifecycle, enabled) {
        val previous = view.keepScreenOn
        val observer = androidx.lifecycle.LifecycleEventObserver { _, _ ->
            view.keepScreenOn = enabled && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
        }
        view.keepScreenOn = enabled && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); view.keepScreenOn = previous }
    }
}

private data class QueueDrag(val from: Int, val to: Int, val pointerY: Float)

/** Reads the caller's live authoritative queue. Occurrence indices also support duplicate tracks. */
@Composable
internal fun PlaybackQueueList(items: List<MediaEntry>, activeIndex: Int, modifier: Modifier = Modifier,
    onSelect: (Int) -> Unit, onActions: (Int) -> Unit, musicQueue: Boolean = false,
    onMove: ((Int, Int) -> Unit)? = null, artwork: @Composable (MediaEntry) -> Unit) {
    val state = rememberLazyListState(initialFirstVisibleItemIndex = activeIndex.coerceIn(0, maxOf(0, items.lastIndex)))
    val memory = rememberFocusMemory("playback-queue")
    val scope = rememberCoroutineScope()
    // Include occurrences and source data: duplicate IDs cannot identify a queue mutation.
    val queueIdentity = remember(items, onMove != null) {
        // Players replace the queue on every edit. Only drag needs a deep comparison.
        if (onMove == null) items else items.map { it.source.toString() }
    }
    val handles = remember(queueIdentity, activeIndex) { mutableMapOf<Int, Rect>() }
    var listOrigin by remember { mutableStateOf(Offset.Zero) }
    var dragging by remember(queueIdentity, activeIndex, onMove != null) { mutableStateOf<QueueDrag?>(null) }
    val latestMove by rememberUpdatedState(onMove)
    val edgeSize = with(LocalDensity.current) { 56.dp.toPx() }
    fun destination(pointerY: Float): Int {
        val visible = state.layoutInfo.visibleItemsInfo.filter { it.index > activeIndex }
        return visible.minByOrNull { kotlin.math.abs(pointerY - (it.offset + it.size / 2f)) }
            ?.index?.coerceIn(activeIndex + 1, items.lastIndex) ?: dragging?.to ?: activeIndex + 1
    }
    LaunchedEffect(dragging?.from, queueIdentity, activeIndex, onMove != null) {
        if (dragging == null) return@LaunchedEffect
        var previousFrame = withFrameNanos { it }
        while (dragging != null) {
            val frame = withFrameNanos { it }
            val seconds = ((frame - previousFrame) / 1_000_000_000f).coerceAtMost(.05f)
            previousFrame = frame
            val drag = dragging ?: break
            val info = state.layoutInfo
            val speed = when {
                drag.pointerY < info.viewportStartOffset + edgeSize ->
                    -((info.viewportStartOffset + edgeSize - drag.pointerY) / edgeSize).coerceIn(0f, 1f)
                drag.pointerY > info.viewportEndOffset - edgeSize ->
                    ((drag.pointerY - info.viewportEndOffset + edgeSize) / edgeSize).coerceIn(0f, 1f)
                else -> 0f
            }
            if (speed != 0f) {
                state.scrollBy(speed * edgeSize * 8f * seconds)
                dragging?.let { dragging = it.copy(to = destination(it.pointerY)) }
            }
        }
    }
    if (items.isEmpty()) Text("Your queue is empty. Choose something to play.", modifier)
    else Column(modifier.fillMaxWidth()) {
        if (musicQueue && activeIndex in items.indices && (!LocalFlip.current || items.size > 3)) TextButton(onClick = {
            scope.launch { state.scrollToItem(activeIndex.coerceIn(0, items.lastIndex)) }
        }) { Text("Jump to current song") }
        LazyColumn(Modifier.weight(1f).fillMaxWidth()
            .onGloballyPositioned { listOrigin = it.boundsInRoot().topLeft }
            // The list owns the gesture so recycling the source row during scrolling does not cancel it.
            // Only handle starts consume movement; rows keep normal scrolling and long-press actions.
            .pointerInput(queueIdentity, activeIndex, onMove != null) {
                if (onMove == null) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = true, pass = PointerEventPass.Initial)
                    val from = handles.entries.firstOrNull { it.value.contains(down.position + listOrigin) }?.key
                        ?: return@awaitEachGesture
                    if (from <= activeIndex) return@awaitEachGesture
                    val commit = latestMove ?: return@awaitEachGesture
                    // Claim only handle gestures in Initial, before LazyColumn's scrolling
                    // detector receives Main. Ordinary row starts remain entirely untouched.
                    down.consume()
                    try {
                        var dropped = false
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (change.isConsumed) break
                            change.consume()
                            if (!change.pressed) {
                                dropped = true
                                break
                            }
                            if (dragging != null || (change.position - down.position).getDistance() >= viewConfiguration.touchSlop) {
                                dragging = QueueDrag(from, destination(change.position.y), change.position.y)
                            }
                        }
                        val result = dragging
                        dragging = null
                        // Capture the callback at gesture start: its authoritative queue snapshot
                        // remains the final concurrency check if playback advances before dispatch.
                        if (dropped && result != null && result.from != result.to) commit(result.from, result.to)
                    } finally {
                        dragging = null
                    }
                }
            }, state = state, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        itemsIndexed(items, key = { index, item -> "$index:${item.id}" }) { index, item ->
            if (musicQueue) {
                val section = when {
                    index < activeIndex -> "Previously played"
                    index == activeIndex -> "Now playing"
                    item.source.optString("queueSource") == "autoplay" -> "Autoplay recommendations"
                    else -> "Up next"
                }
                val previousSection = when {
                    index == 0 -> ""
                    index - 1 < activeIndex -> "Previously played"
                    index - 1 == activeIndex -> "Now playing"
                    items[index - 1].source.optString("queueSource") == "autoplay" -> "Autoplay recommendations"
                    else -> "Up next"
                }
                // The current row already carries its own Now playing label.
                if (section != previousSection && !(LocalFlip.current && index == activeIndex)) SectionHeading(section)
            }
            val drag = dragging
            val insertBefore = drag?.to == index && drag.to < drag.from
            val insertAfter = drag?.to == index && drag.to > drag.from
            val insertionColor = MaterialTheme.colorScheme.primary
            Row(Modifier.fillMaxWidth().drawWithContent {
                drawContent()
                val thickness = 3.dp.toPx()
                if (insertBefore) drawRect(insertionColor, size = Size(size.width, thickness))
                if (insertAfter) drawRect(insertionColor, topLeft = Offset(0f, size.height - thickness), size = Size(size.width, thickness))
            }.then(if (drag?.from == index)
                Modifier.background(MaterialTheme.colorScheme.primaryContainer) else Modifier),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    AppItemRow(communityTitle(item, if (musicQueue) "music" else "video"), { onSelect(index) },
                        supportingText = listOfNotNull(
                            "Now playing".takeIf { index == activeIndex },
                            item.artist.takeIf { it.isNotBlank() }
                        ).joinToString(" · "),
                        onActions = { onActions(index) }, selected = index == activeIndex, directionalActionsButton = true,
                        leadingIcon = { artwork(item) }, memory = memory, focusId = "$index:${item.id}")
                }
                if (onMove != null && index > activeIndex) {
                    DisposableEffect(handles, index) { onDispose { handles.remove(index) } }
                    Box(Modifier.size(48.dp).onGloballyPositioned { handles[index] = it.boundsInRoot() }
                        .semantics {
                            contentDescription = "Drag to reorder ${item.title}"
                            customActions = buildList {
                                if (dragging == null && index > activeIndex + 1) add(androidx.compose.ui.semantics.CustomAccessibilityAction("Move earlier") { onMove(index, index - 1); true })
                                if (dragging == null && index < items.lastIndex) add(androidx.compose.ui.semantics.CustomAccessibilityAction("Move later") { onMove(index, index + 1); true })
                            }
                        }, contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.DragHandle, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    val arrowSize = if (LocalAppLayout.current == AppLayout.Compact) 24.dp else 32.dp
                    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
                    Column {
                        IconButton(modifier = Modifier.size(arrowSize), onClick = { onMove(index, index - 1) }, enabled = dragging == null && index > activeIndex + 1) {
                            Icon(Icons.Default.KeyboardArrowUp, "Move ${item.title} earlier", Modifier.size(18.dp))
                        }
                        IconButton(modifier = Modifier.size(arrowSize), onClick = { onMove(index, index + 1) }, enabled = dragging == null && index < items.lastIndex) {
                            Icon(Icons.Default.KeyboardArrowDown, "Move ${item.title} later", Modifier.size(18.dp))
                        }
                    }
                    }
                }
            }
        }
        }
    }
    if (items.isNotEmpty()) RestoreDirectionalFocus(memory, "${activeIndex.coerceIn(0, items.lastIndex)}:${items[activeIndex.coerceIn(0, items.lastIndex)].id}", "queue")
}

@Composable
internal fun VideoQueuePage(items: List<MediaEntry>, activeIndex: Int, close: () -> Unit,
    onSelect: (Int) -> Unit, onActions: (Int) -> Unit) {
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
            Column(Modifier.safeDrawingPadding()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MediaIconButton("Close queue", Icons.Default.ArrowBack, close)
                    Text("Up next", style = MaterialTheme.typography.titleMedium)
                }
                PlaybackQueueList(items, activeIndex, Modifier.weight(1f), onSelect, onActions, artwork = {})
            }
        }
    }
}

/** Videos queue disclosure remains beneath the current watch player. */
@Composable
internal fun WatchQueue(items: List<MediaEntry>, activeIndex: Int, onSelect: (Int) -> Unit,
    onActions: (Int) -> Unit, artwork: @Composable (MediaEntry) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    if (items.isEmpty()) return
    val page = LocalFlip.current || LocalAppLayout.current == AppLayout.Compact
    if (page && expanded) VideoQueuePage(items, activeIndex, { expanded = false },
        { expanded = false; onSelect(it) }, onActions)
    BackHandler(enabled = expanded) { expanded = false }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium) {
        Column {
            FocusAction("Queue · ${activeIndex + 1} / ${items.size}", { expanded = !expanded },
                supportingText = if (expanded) "Hide queue" else items.getOrNull(activeIndex + 1)?.let { "Up next: ${it.title}" } ?: "Show queue",
                trailingContent = { Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, null) })
            if (expanded && !page) PlaybackQueueList(items, activeIndex,
                Modifier.height(if (LocalAppLayout.current == AppLayout.Compact) 180.dp else 320.dp), onSelect, onActions, artwork = artwork)
        }
    }
}

/** One details request supplies both the watch information and its bounded suggestions. */
@androidx.media3.common.util.UnstableApi
@Composable
internal fun WatchDetails(item: MediaEntry, profileId: String, api: NativeApiClient, offline: Boolean,
    onSelect: (MediaEntry) -> Unit, onActions: (MediaEntry) -> Unit, onChannel: (MediaEntry) -> Unit,
    library: JSONObject? = null) {
    val generation = api.generation
    var document by remember(profileId, item.id, generation, offline) { mutableStateOf<JSONObject?>(null) }
    var failed by remember(profileId, item.id, generation, offline) { mutableStateOf(false) }
    var attempt by remember(profileId, item.id) { mutableIntStateOf(0) }
    LaunchedEffect(profileId, item.id, offline, api, generation, attempt) {
        if (offline) return@LaunchedEffect
        failed = false
        try {
            val result = api.post("video", JSONObject().put("action", "details").put("mediaId", item.id))
            if (api.generation != generation) return@LaunchedEffect
            require(result.optJSONObject("item")?.optString("id") == item.id)
            document = result
            NativeVideoSession.updateChapters(profileId, item.id, result)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (api.generation == generation) failed = true }
    }
    WatchInformation(item, document, offline, document == null && !failed && !offline, onChannel, onActions,
        channelArtwork = { channel -> MediaArtwork(channel, profileId, "video", api, offline, Modifier.size(40.dp)) })
    if (failed) {
        Text("Video details and suggestions are unavailable. Playback can continue.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        FocusAction("Retry details", { attempt++ })
    }
    val related = remember(document, item.id, library) {
        MediaDocuments.objects(document?.optJSONArray("related")).asSequence().mapNotNull(MediaDocuments::entry)
            .filter { it.playable && it.id != item.id && (library == null || com.vysp3r.anthology.RecommendationFeedback.allowed(it.source, library, "video")) }
            .distinctBy { it.id }.take(12).toList()
    }
    LaunchedEffect(profileId, item.id, document, library?.toString(), NativeVideoSession.queueFor(profileId).size, NativeVideoSession.queueIndexFor(profileId)) {
        NativeVideoSession.updateSuggestion(profileId, item.id, related, library)
    }
    if (!offline) {
        val live = item.source.optBoolean("isLive") || document?.optJSONObject("item")?.optBoolean("isLive") == true ||
            (NativeVideoSession.itemFor(profileId)?.id == item.id && NativeVideoSession.live)
        if (!live) {
            Column(Modifier.fillMaxWidth()) {
                HorizontalDivider()
                VideoCommentsSection(profileId, item.id, api)
                HorizontalDivider()
            }
        }
        VideoUpNext(profileId, onActions)
    }
    val previewId = NativeVideoSession.suggestion?.id.takeIf { NativeVideoSession.itemFor(profileId)?.id == item.id }
    val suggested = related.filterNot { it.id == previewId }
    if (suggested.isNotEmpty()) {
        var showAll by rememberSaveable(item.id) { mutableStateOf(false) }
        SectionHeading("Suggested videos")
        (if (showAll) suggested else suggested.take(4)).forEach { next ->
            key(next.id) {
                AppItemRow(communityTitle(next), { onSelect(next) }, supportingText = next.artist,
                    onActions = { onActions(next) }, showLeadingInCompact = true,
                    leadingIcon = {
                        Box {
                            MediaArtwork(next, profileId, "video", api, offline,
                                Modifier.width(if (LocalAppLayout.current == AppLayout.Compact) 64.dp else 112.dp).aspectRatio(16f / 9f))
                            val duration = next.source.optDouble("durationSeconds", 0.0)
                            if (duration.isFinite() && duration > 0) Surface(Modifier.align(Alignment.BottomEnd),
                                color = androidx.compose.ui.graphics.Color.Black.copy(alpha = .8f),
                                contentColor = androidx.compose.ui.graphics.Color.White) {
                                Text(mediaTime(duration), Modifier.padding(horizontal = 3.dp), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    })
            }
        }
        if (suggested.size > 4) TextButton(onClick = { showAll = !showAll }) {
            Text(if (showAll) "Show fewer suggestions" else "Show all suggestions")
        }
    }
}

/** The recommendation is a preview, separate from the user's explicit queue. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun VideoUpNext(profileId: String, onActions: (MediaEntry) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val preferences = remember(context) { com.vysp3r.anthology.NativeSecurity.prefs(context) }
    var enabled by remember(profileId) { mutableStateOf(com.vysp3r.anthology.PlaybackPreferences.videoAutoplay(context, profileId)) }
    DisposableEffect(preferences, profileId) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "compose-video-autoplay-$profileId") enabled = com.vysp3r.anthology.PlaybackPreferences.videoAutoplay(context, profileId)
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    FocusAction("Autoplay related videos", { NativeVideoSession.setAutoplay(profileId, !enabled) }, checked = enabled,
        emphasizeChecked = false, trailingContent = { Switch(checked = enabled, onCheckedChange = null) })
    if (NativeVideoSession.suggestion != null || NativeVideoSession.loadingSuggestion) SectionHeading("Up next")
    NativeVideoSession.suggestion?.let { next ->
        AppItemRow(communityTitle(next), { NativeVideoSession.playSuggestion(profileId, next.id) },
            supportingText = next.artist, onActions = {
                NativeVideoSession.cancelAutoplay()
                onActions(next)
            }, directionalActionsButton = true)
    }
    if (NativeVideoSession.loadingSuggestion) Text("Finding suggestions…", style = MaterialTheme.typography.bodySmall)
    if (NativeVideoSession.autoplayCountdown > 0) {
        Text("Playing next in ${NativeVideoSession.autoplayCountdown}…")
        FocusAction("Cancel autoplay", NativeVideoSession::cancelAutoplay)
    }
}

@Composable
internal fun WatchInformation(item: MediaEntry, document: JSONObject?, offline: Boolean, loading: Boolean,
    onChannel: (MediaEntry) -> Unit, onActions: (MediaEntry) -> Unit,
    channelArtwork: @Composable (MediaEntry) -> Unit) {
    var expanded by rememberSaveable(item.id) { mutableStateOf(false) }
    val metadata = remember(item, document) {
        JSONObject(item.source.toString()).also { merged ->
            document?.optJSONObject("item")?.let { fresh ->
                fresh.keys().forEach { field -> if (!fresh.isNull(field) && fresh.optString(field).isNotBlank()) merged.put(field, fresh.get(field)) }
            }
        }
    }
    val channelId = metadata.optString("channelId")
    val channelName = metadata.optString("channel").ifBlank { metadata.optString("author").ifBlank { item.artist } }
    val channel = channelId.takeIf { it.startsWith("UC") }?.let {
        MediaDocuments.entry(JSONObject().put("id", it).put("type", "channel").put("title", channelName.ifBlank { "Channel" })
            .put("artwork", metadata.optString("channelArtwork")))
    }
    val description = document?.optString("description")?.takeIf { it.isNotBlank() }
        ?: item.source.optString("description").takeIf { it.isNotBlank() }
    var descriptionOverflows by remember(description) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (channel != null) AppItemRow(channel.title, { onChannel(channel) },
            supportingText = metadata.optString("subscriberCountText").takeIf { it.isNotBlank() },
            enabled = !offline, onActions = if (offline) null else { { onActions(channel) } },
            leadingIcon = { channelArtwork(channel) }, showLeadingInCompact = true)
        else if (channelName.isNotBlank()) Text(channelName, style = MaterialTheme.typography.titleSmall)
        val views = metadata.optString("viewCountText").takeIf { it.isNotBlank() }
            ?: metadata.optLong("viewCount", -1).takeIf { it >= 0 }?.let { "${java.text.NumberFormat.getIntegerInstance().format(it)} views" }
        val published = metadata.optString("publishedText").takeIf { it.isNotBlank() }
        listOfNotNull(views, published).joinToString(" · ").takeIf { it.isNotBlank() }?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (description != null) ContentPanel {
            Text(description, maxLines = if (expanded) Int.MAX_VALUE else 3,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                onTextLayout = { if (!expanded) descriptionOverflows = it.hasVisualOverflow })
            if (descriptionOverflows || expanded) TextButton(onClick = { expanded = !expanded }, modifier = Modifier.directionalFocusTarget()) {
                Text(if (expanded) "Show less" else "Show more")
            }
        } else if (loading) RequestStatus("Loading description…")
    }
}

/** Keep playback controls visible while a remote scrolls descriptions and suggestions. */
@Composable
internal fun TvWatchLayout(player: @Composable ColumnScope.() -> Unit,
    details: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Bound the video by height as well as width; retain scroll fallback for large text.
        val playerWidth = minOf(maxWidth * .62f, (maxHeight - 160.dp).coerceAtLeast(160.dp) * (16f / 9f))
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.width(playerWidth).fillMaxHeight().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp), content = player)
            Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp), content = details)
        }
    }
}
