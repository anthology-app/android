package com.vysp3r.anthology.features.media

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.border
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.key.onPreviewKeyEvent
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.ui.*
import org.json.JSONObject

internal fun mediaTime(seconds: Double): String {
    val total = if (seconds.isFinite()) seconds.toLong().coerceIn(0, 86400) else 0
    return if (total >= 3600) "%d:%02d:%02d".format(total / 3600, total / 60 % 60, total % 60)
        else "%d:%02d".format(total / 60, total % 60)
}

@Composable
internal fun MediaNavigation(selected: String, music: Boolean = true, onSelect: (String) -> Unit) {
    if (music) return
    val destinations = listOf("subscriptions" to "Subscriptions", "search" to "Search", "library" to "Library")
    val icons = listOf(Icons.Default.Subscriptions, Icons.Default.Search, Icons.Default.VideoLibrary)
    if (LocalAppLayout.current == AppLayout.Compact) {
        AppNavigation(destinations.map { AppDestination(it.first, it.second) }, selected, onSelect)
    } else if (LocalAppLayout.current == AppLayout.Tv) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            destinations.forEachIndexed { index, (id, label) ->
                FocusAction(label, { onSelect(id) }, selected = selected == id, modifier = Modifier.weight(1f),
                    leadingIcon = { Icon(icons[index], null) })
            }
        }
    } else {
        NavigationBar(windowInsets = WindowInsets(0, 0, 0, 0), containerColor = MaterialTheme.colorScheme.background) {
            destinations.forEachIndexed { index, (id, label) ->
                NavigationBarItem(selected = selected == id, onClick = { onSelect(id) },
                    icon = { Icon(icons[index], contentDescription = null) }, label = { Text(label, maxLines = 1) })
            }
        }
    }
}

/** A projection of the service snapshot; expanding this surface never starts playback. */
@Composable
internal fun FloatingMusicPlayer(snapshot: JSONObject, onExpand: () -> Unit, onCommand: (String) -> Unit,
    artwork: @Composable () -> Unit) {
    val compact = LocalAppLayout.current == AppLayout.Compact
    val item = snapshot.optJSONObject("item") ?: return
    val playing = snapshot.optBoolean("playWhenReady")
    var titleFocused by remember { mutableStateOf(false) }
    val duration = snapshot.optDouble("duration", 0.0)
    val position = snapshot.optDouble("position", 0.0)
    val progress = if (duration.isFinite() && duration > 0 && position.isFinite())
        (position / duration).toFloat().coerceIn(0f, 1f) else 0f
    Surface(shape = RoundedCornerShape(if (compact) 8.dp else 32.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(if (compact) 4.dp else 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!compact) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(progress = { progress }, modifier = Modifier.size(48.dp), strokeWidth = 2.dp,
                    trackColor = MaterialTheme.colorScheme.outlineVariant)
                Box(Modifier.size(40.dp).clip(CircleShape)) { artwork() }
            }
            Column(Modifier.weight(1f).clip(RoundedCornerShape(8.dp))
                .border(if (titleFocused) 2.dp else 0.dp,
                    if (titleFocused) MaterialTheme.colorScheme.primary else Color.Transparent, RoundedCornerShape(8.dp))
                .onFocusChanged { titleFocused = it.isFocused }
                .semantics { stateDescription = if (playing) "Playing" else "Paused" }
                .clickable(role = Role.Button, onClickLabel = "Open now playing", onClick = onExpand)
                .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.Center) {
                Text(item.optString("title", "Now playing"), style = MaterialTheme.typography.titleSmall,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (!compact) Text(item.optString("author", item.optString("artist")).ifBlank { "Now playing" },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            MediaIconButton(if (playing) "Pause" else "Play", if (playing) Icons.Default.Pause else Icons.Default.PlayArrow) {
                onCommand(if (playing) "pause" else "play")
            }
            if (!compact) MediaIconButton("Next track", Icons.Default.SkipNext) { onCommand("next") }
        }
    }
}

@Composable
internal fun MusicMiniPlayerArtwork(snapshot: JSONObject, profileId: String, api: NativeApiClient, offline: Boolean) {
    val item = snapshot.optJSONObject("item")?.let(MediaDocuments::entry) ?: return
    MediaArtwork(item.copy(type = "song"), profileId, "music", api, offline, Modifier.size(44.dp))
}

@Composable
internal fun MediaIconButton(label: String, icon: ImageVector, onClick: () -> Unit) {
    IconButton(onClick, modifier = Modifier.size(48.dp).directionalFocusTarget()) { Icon(icon, contentDescription = label) }
}

/** State is supplied by the playback owner; this control never owns playback. */
@Composable
internal fun MediaOptionButton(label: String, icon: ImageVector, active: Boolean = false,
    state: String? = null, onClick: () -> Unit) {
    FilledTonalIconButton(onClick = onClick,
        modifier = Modifier.size(48.dp).directionalFocusTarget().semantics { if (state != null) stateDescription = state },
        colors = IconButtonDefaults.filledTonalIconButtonColors(
            containerColor = if (active) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
            contentColor = if (active) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)) {
        Icon(icon, contentDescription = label)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MusicPlaybackOptions(repeat: String, video: Boolean, showVideo: Boolean,
    onVideo: () -> Unit, onShuffle: () -> Unit, onRepeat: () -> Unit,
    extraOptions: @Composable () -> Unit = {}) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (showVideo) MediaOptionButton("Music video", Icons.Default.OndemandVideo, video, if (video) "On" else "Off", onVideo)
        MediaOptionButton("Shuffle upcoming", Icons.Default.Shuffle, onClick = onShuffle)
        MediaOptionButton("Repeat", if (repeat == "one") Icons.Default.RepeatOne else Icons.Default.Repeat,
            repeat != "off", when (repeat) { "one" -> "One song"; "all" -> "All songs"; else -> "Off" }, onRepeat)
        extraOptions()
    }
}

@Composable
internal fun MusicTransport(playing: Boolean, onCommand: (String) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically) {
        MediaIconButton("Previous track", Icons.Default.SkipPrevious) { onCommand("previous") }
        FilledIconButton(onClick = { onCommand(if (playing) "pause" else "play") }, modifier = Modifier.size(if (LocalAppLayout.current == AppLayout.Compact) 48.dp else 64.dp).directionalFocusTarget(), shape = CircleShape) {
            Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (playing) "Pause" else "Play", Modifier.size(36.dp))
        }
        MediaIconButton("Next track", Icons.Default.SkipNext) { onCommand("next") }
    }
}

/** Seeking and transport stay outside the artwork/details scroll area. */
@Composable
internal fun MusicPlayerControls(snapshot: JSONObject, onCommand: (String, JSONObject) -> Unit) {
    val message = when {
        snapshot.optString("error").isNotBlank() -> snapshot.optString("error")
        snapshot.optString("state") == "waiting" -> "Waiting for connection…"
        snapshot.optString("state") == "loading" -> snapshot.optString("retryReason")
            .takeIf { it.isNotBlank() }?.let { "$it Retrying…" } ?: "Buffering…"
        else -> null
    }
    if (message != null) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(message, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
            color = if (snapshot.optString("error").isNotBlank()) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant)
        if (snapshot.optBoolean("canRetry")) TextButton(onClick = { onCommand("play", JSONObject()) }) { Text("Retry") }
    }
    val duration = snapshot.optDouble("duration", 0.0).takeIf { it.isFinite() && it > 0 } ?: 0.0
    if (duration > 0) {
        var seeking by remember(snapshot.optJSONObject("item")?.optString("id")) { mutableStateOf<Float?>(null) }
        val television = LocalAppLayout.current == AppLayout.Tv
        Slider(modifier = Modifier.directionalFocusTarget().onPreviewKeyEvent { event ->
                val key = event.nativeKeyEvent
                val direction = when(key.keyCode) { android.view.KeyEvent.KEYCODE_DPAD_LEFT -> -1; android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> 1; else -> 0 }
                if(!television || direction == 0) false else {
                    if(key.action == android.view.KeyEvent.ACTION_DOWN && key.repeatCount == 0) {
                        val position = musicRemoteSeek(snapshot.optDouble("position",0.0), duration, direction)
                        onCommand("seek",JSONObject().put("position",position))
                    }
                    true
                }
            }.semantics { contentDescription = "Playback position"; stateDescription = "${mediaTime(seeking?.toDouble() ?: snapshot.optDouble("position", 0.0))} of ${mediaTime(duration)}" },
            value = seeking ?: (snapshot.optDouble("position", 0.0).takeIf { it.isFinite() } ?: 0.0).toFloat().coerceIn(0f, duration.toFloat()),
            onValueChange = { seeking = it }, valueRange = 0f..duration.toFloat(),
            onValueChangeFinished = {
                val position = seeking; seeking = null
                if (position != null) onCommand("seek", JSONObject().put("position", position.toDouble()))
            })
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(mediaTime(seeking?.toDouble() ?: snapshot.optDouble("position", 0.0)), style = MaterialTheme.typography.labelMedium)
            Text(mediaTime(duration), style = MaterialTheme.typography.labelMedium)
        }
        if(television) Text("Left / Right: seek 10 seconds", style=MaterialTheme.typography.labelMedium,
            color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
    MusicTransport(snapshot.optBoolean("playWhenReady")) { onCommand(it, JSONObject()) }
}
