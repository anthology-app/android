package com.vysp3r.anthology.features.media

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.*
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.vysp3r.anthology.ui.*

internal fun mediaActionGroup(id: String): String = when {
    id in setOf("original", "open", "play-collection", "shuffle-collection", "play-next", "next-video", "queue", "queue-video", "radio", "remove-queue", "move-up", "move-down") -> "Playback"
    id in setOf("download", "pause-download", "keep", "remove-download", "keep-playlist", "stop-playlist", "playlist-progress", "pause-playlist", "retry-playlist", "playlist-download-format", "keep-playlist-audio") -> "On this device"
    id in setOf("save", "remove", "dislike", "remove-dislike", "add-playlist", "remove-playlist-item", "delete-playlist") || id.startsWith("follow-") -> "Library"
    else -> "Explore"
}

internal fun videoWatchStatus(item: MediaEntry): String? {
    val resume = MediaDocuments.resumeSeconds(item)
    if (resume > 0) return "Resume at ${mediaTime(resume.toDouble())}"
    val position = item.source.optDouble("positionSeconds", 0.0)
    val duration = item.source.optDouble("durationSeconds", 0.0)
    // The resume cutoff also avoids seeking into the last ten seconds. That is
    // not evidence of completion for a short clip; use actual completion/proportion.
    if (item.source.optBoolean("completed") || (position.isFinite() && duration.isFinite() && duration > 0 &&
            position / duration >= .95)) return "Finished watching"
    return "Previously watched".takeIf { item.source.optBoolean("watched") }
}

/** The artwork and title share one activation target on touch, keypad and TV. */
@Composable
internal fun VideoBrowseItem(item: MediaEntry, enabled: Boolean, memory: FocusMemory,
    onOpen: () -> Unit, onActions: () -> Unit, deviceStatus: String? = null,
    preview: (@Composable (Modifier) -> Unit)? = null, artwork: @Composable (Modifier) -> Unit) {
    val layout = LocalAppLayout.current
    val compact = layout == AppLayout.Compact
    val touchMenu = layout in setOf(AppLayout.Phone, AppLayout.Tablet)
    val title = communityTitle(item)
    val duration = item.source.optDouble("durationSeconds", 0.0)
    val watchStatus = videoWatchStatus(item)
    val shownDeviceStatus = deviceStatus ?: item.takeIf { it.source.has("manifestKey") }?.let(::musicDeviceStatus)
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var focused by remember { mutableStateOf(false) }
    Box(Modifier.hoverable(interaction).onFocusChanged { focused = it.hasFocus }) {
        FocusAction(title, onOpen, enabled = enabled, memory = memory, focusId = item.occurrenceIdentity,
            onHeldSelect = onActions, heldSelectLabel = "Playback, library and download actions",
            modifier = Modifier.semantics { watchStatus?.let { stateDescription = it } },
            contentPadding = PaddingValues(if (compact) 8.dp else 4.dp), content = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (!compact && item.playable) Box(Modifier.fillMaxWidth()) {
                        val imageModifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                        if ((hovered || focused) && preview != null) preview(imageModifier) else artwork(imageModifier)
                        val resume = MediaDocuments.resumeSeconds(item)
                        if (resume > 0 && duration.isFinite() && duration > 0) LinearProgressIndicator(
                            progress = { (resume / duration).toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter))
                        if (duration.isFinite() && duration > 0) Surface(
                            Modifier.align(Alignment.BottomEnd).padding(8.dp), shape = MaterialTheme.shapes.small,
                            color = Color.Black.copy(alpha = .8f), contentColor = Color.White
                        ) { Text(mediaTime(duration), Modifier.padding(horizontal = 6.dp, vertical = 3.dp), style = MaterialTheme.typography.labelMedium) }
                    }
                    Row(Modifier.heightIn(min = 48.dp).padding(end = if (touchMenu) 52.dp else 0.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (!compact && !item.playable) artwork(Modifier.size(56.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = if (compact) 2 else 3,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            val metadata = listOfNotNull(
                                item.artist.takeIf { it.isNotBlank() && it != item.title },
                                "Verified channel".takeIf { item.source.optBoolean("channelVerified") || item.source.optBoolean("verified") },
                                item.source.optString("subscriberCountText").takeIf { item.type == "channel" && it.isNotBlank() },
                                mediaTime(duration).takeIf { compact && duration.isFinite() && duration > 0 })
                            if (metadata.isNotEmpty()) Text(metadata.joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            if (watchStatus != null) Text(watchStatus, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            if (shownDeviceStatus != null) Text(shownDeviceStatus, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    val resume = MediaDocuments.resumeSeconds(item)
                    if (compact && resume > 0 && duration.isFinite() && duration > 0) LinearProgressIndicator(
                        progress = { (resume / duration).toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().padding(end = if (touchMenu) 52.dp else 0.dp))
                }
            })
        if (touchMenu) Box(Modifier.align(Alignment.BottomEnd).padding(bottom = 4.dp, end = 4.dp)) {
            MediaIconButton("Actions for $title", Icons.Default.MoreVert, onActions)
        }
    }
}
