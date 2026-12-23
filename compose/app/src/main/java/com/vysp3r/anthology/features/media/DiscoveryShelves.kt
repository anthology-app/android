package com.vysp3r.anthology.features.media

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.vysp3r.anthology.ui.FocusAction
import com.vysp3r.anthology.ui.directionalFocusTarget

/** The same shelves work with touch, keyboard and directional focus; no hover is required. */
@Composable
fun DiscoveryShelves(shelves: List<DiscoveryShelf>, onOpen: (MediaEntry) -> Unit,
    onActions: (MediaEntry) -> Unit, enabled: Boolean = true,
    onPlay: ((List<MediaEntry>, Int) -> Unit)? = null,
    onShelfActions: ((MediaEntry, List<MediaEntry>) -> Unit)? = null,
    playCardInOrder: Boolean = true,
    available: (MediaEntry) -> Boolean = { true },
    artwork: @Composable (MediaEntry, Modifier) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        shelves.forEach { shelf ->
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(shelf.title, style = MaterialTheme.typography.titleLarge)
                val tracks = shelf.items.filter { it.playable && available(it) }
                if (onPlay != null && tracks.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilledTonalButton({ onPlay(tracks, 0) }, enabled = enabled, contentPadding = PaddingValues(horizontal = 12.dp)) { Text("Play") }
                        TextButton({ onPlay(tracks.shuffled(), 0) }, enabled = enabled && tracks.size > 1) { Text("Shuffle") }
                    }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(shelf.items, key = { it.occurrenceIdentity }) { item ->
                        val actions = { if (onShelfActions != null) onShelfActions(item, tracks) else onActions(item) }
                        Column(Modifier.width(184.dp)) {
                            FocusAction(item.title, {
                                if (onPlay != null && playCardInOrder && item.playable) onPlay(tracks, tracks.indexOf(item))
                                else onOpen(item)
                            }, enabled = enabled && (!item.playable || available(item)), onHeldSelect = actions,
                                stackedIcon = true, cardBackground = false, labelMinLines = 2, labelMaxLines = 2,
                                supportingText = item.artist.takeIf { it.isNotBlank() }, supportingMaxLines = 1,
                                contentPadding = PaddingValues(6.dp), leadingIcon = {
                                    artwork(item, Modifier.fillMaxWidth().aspectRatio(if (item.type in setOf("video", "live")) 16f / 9 else 1f))
                                })
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End) {
                                IconButton(actions, enabled = enabled, modifier = Modifier.size(48.dp).directionalFocusTarget()
                                    .semantics { contentDescription = "Actions for ${item.title}" }) { Icon(Icons.Default.MoreHoriz, null) }
                            }
                        }
                    }
                }
            }
        }
    }
}
