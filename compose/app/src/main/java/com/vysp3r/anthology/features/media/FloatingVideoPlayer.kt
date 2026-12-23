package com.vysp3r.anthology.features.media

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player

/** A second presentation of the retained video session, with no independent player. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun FloatingVideoPlayer(profileId: String, onExpand: () -> Unit, modifier: Modifier = Modifier) {
    val item = NativeVideoSession.itemFor(profileId) ?: return
    val player = NativeVideoSession.player ?: return
    var playing by remember(player) { mutableStateOf(player.isPlaying) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    if (com.vysp3r.anthology.ui.LocalFlip.current) {
        Box(modifier.testTag("floating-video-player")) {
            FlipPlayback(communityTitle(item), playing, onExpand, {
            if (playing) player.pause() else if (NativeVideoSession.error != null) NativeVideoSession.retry()
            else { NativeVideoSession.cancelAutoplay(); player.play() }
            }, NativeVideoSession::stop)
        }
        return
    }
    Surface(modifier.testTag("floating-video-player"), shape = MaterialTheme.shapes.large, shadowElevation = 8.dp,
        color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column {
            Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text(communityTitle(item), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                MediaIconButton("Expand video", Icons.Default.OpenInFull, onExpand)
                MediaIconButton("Close video", Icons.Default.Close, NativeVideoSession::stop)
            }
            VideoSurface(player, Modifier.fillMaxWidth().aspectRatio(16f / 9f), controls = false)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                MediaIconButton("Previous video", Icons.Default.SkipPrevious, NativeVideoSession::previous)
                MediaIconButton(if (playing) "Pause video" else "Play video", if (playing) Icons.Default.Pause else Icons.Default.PlayArrow) {
                    if (playing) player.pause() else if (NativeVideoSession.error != null) NativeVideoSession.retry() else {
                        NativeVideoSession.cancelAutoplay()
                        if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
                        player.play()
                    }
                }
                IconButton(onClick = { NativeVideoSession.next() }, enabled = NativeVideoSession.queueIndexFor(profileId) < NativeVideoSession.queueFor(profileId).lastIndex || NativeVideoSession.suggestion != null) {
                    Icon(Icons.Default.SkipNext, "Next video")
                }
            }
            NativeVideoSession.error?.let { Text(it, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall) }
        }
    }
}
