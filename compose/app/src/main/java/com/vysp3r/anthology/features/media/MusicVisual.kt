package com.vysp3r.anthology.features.media

import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.ui.AppLayout
import com.vysp3r.anthology.ui.LocalAppLayout
import com.vysp3r.anthology.ui.LocalReducedMotion
import org.json.JSONObject

/** Muted purpose-separated visual only; MusicPlaybackService always owns sound, queue and listening. */
@UnstableApi
@Composable
fun MusicVisual(profileId: String, deviceId: String, snapshot: JSONObject, expanded: Boolean,
    enabled: Boolean, offline: Boolean, api: NativeApiClient,
    presentation: @Composable (@Composable () -> Unit, (@Composable () -> Unit)?, (() -> Unit)?) -> Unit = { visual, _, _ -> visual() }) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val sourceId = snapshot.optJSONObject("item")?.optString("id").orEmpty()
    val supported = enabled && !offline && LocalAppLayout.current != AppLayout.Compact && !LocalReducedMotion.current
    val epoch = api.generation
    var foreground by remember(lifecycle) { mutableStateOf(lifecycle.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    var failed by remember(sourceId, profileId, epoch, supported) { mutableStateOf(false) }
    var fullscreen by remember(sourceId, profileId, epoch, supported) { mutableStateOf(false) }
    val player = remember(sourceId, profileId, deviceId, api, epoch, supported, expanded) {
        if (!supported || !expanded || sourceId.isBlank()) return@remember null
        val factory = DataSource.Factory { VideoRelaySource({ api.generation == epoch }, surface = "music-visual") }
        ExoPlayer.Builder(context.applicationContext).setMediaSourceFactory(DefaultMediaSourceFactory(factory))
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(3000, 10000, 500, 1000).build())
            .build().apply { volume = 0f; repeatMode = Player.REPEAT_MODE_ONE; setHandleAudioBecomingNoisy(false) }
    }
    LaunchedEffect(expanded, player, failed) { if (!expanded || player == null || failed) fullscreen = false }
    val showFullscreen = fullscreen && expanded && player != null && !failed
    com.vysp3r.anthology.ui.FullscreenOrientation(showFullscreen)
    LaunchedEffect(player, expanded) {
        if (player == null || !expanded || player.mediaItemCount > 0 || failed) return@LaunchedEffect
        try {
            val response = api.post("music", JSONObject().put("action", "visual").put("mediaId", sourceId).put("deviceId", deviceId))
            require(response.optString("sourceId") == sourceId && api.generation == epoch)
            val format = MediaDocuments.objects(response.optJSONArray("formats")).firstOrNull {
                it.optBoolean("hasVideo") && it.optString("codecs").contains("avc1") &&
                    MediaRelayPolicy.allowed(VideoFormatSession.absolute(it.optString("relay")), "music-visual")
            } ?: error("No supported visual")
            player.setMediaItem(MediaItem.Builder().setUri(VideoFormatSession.absolute(format.getString("relay")))
                .setMimeType(format.getString("mimeType").substringBefore(';')).build())
            player.prepare()
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true; player.pause() }
    }
    LaunchedEffect(player, snapshot, expanded, foreground, failed) {
        if (player == null) return@LaunchedEffect
        if (!expanded || !foreground || snapshot.optString("state") != "playing" || failed || api.generation != epoch) player.pause()
        else {
            val duration = player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
            val target = (snapshot.optDouble("position", 0.0) * 1000).toLong().coerceAtLeast(0) % duration
            if (kotlin.math.abs(player.currentPosition - target) > 1500) player.seekTo(target)
            player.volume = 0f; player.play()
        }
    }
    DisposableEffect(player, lifecycle) {
        if (player == null) return@DisposableEffect onDispose {}
        foreground = lifecycle.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) { foreground = false; player.pause() }
            if (event == Lifecycle.Event.ON_START) foreground = true
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }
    DisposableEffect(player) {
        if (player == null) return@DisposableEffect onDispose {}
        val listener = object: Player.Listener {
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) { failed = true; player.pause() }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener); player.release() }
    }
    // Fullscreen occupies the player sheet's existing window. It must not add a
    // second rotating dialog or give the muted visual ownership of audio controls.
    val fullscreenContent: (@Composable () -> Unit)? = if (showFullscreen && player != null) {
        {
            FullscreenVideo(player, onExit = { fullscreen = false }, controls = false, footer = {
                MusicTransport(snapshot.optString("state") == "playing") { command ->
                    val service = com.vysp3r.anthology.MusicPlaybackService.instance
                    if (service?.snapshot()?.optString("profileId") == profileId)
                        service.command(JSONObject().put("action", command))
                }
            })
        }
    } else null
    presentation({
        if (expanded && enabled && LocalAppLayout.current != AppLayout.Compact) {
            if (failed || player == null) MusicArtwork(profileId, sourceId)
            else Box(Modifier.fillMaxSize().clip(MaterialTheme.shapes.extraLarge)) {
                VideoSurface(player, Modifier.fillMaxSize(), controls = false)
                Surface(Modifier.align(Alignment.BottomEnd).padding(8.dp), shape = MaterialTheme.shapes.medium,
                    color = androidx.compose.ui.graphics.Color.Black.copy(alpha = .7f), contentColor = androidx.compose.ui.graphics.Color.White) {
                    MediaIconButton("Fullscreen video", Icons.Default.Fullscreen) { fullscreen = true }
                }
            }
        }
    }, fullscreenContent, if (showFullscreen) ({ fullscreen = false }) else null)

}

@Composable
private fun MusicArtwork(profileId: String, sourceId: String) {
    val bitmap = com.vysp3r.anthology.MusicPlaybackService.instance?.visibleArtwork(profileId, sourceId)
    if (bitmap != null && !bitmap.isRecycled) androidx.compose.foundation.Image(
        bitmap = bitmap.asImageBitmap(), contentDescription = "Current track artwork",
        modifier = Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Fit)
    else Text("Artwork unavailable")
}
