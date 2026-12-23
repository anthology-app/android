package com.vysp3r.anthology.features.media

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.ui.*

/** Playback actions claim the mini-player for this profile until another medium plays. */
internal object MiniPlayerSelection {
    private var selection by mutableStateOf<Pair<String, String>?>(null)

    fun played(profileId: String, surface: String) {
        selection = profileId to surface
    }

    fun restored(profileId: String, surface: String) {
        if (selection?.first != profileId) played(profileId, surface)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun playMusic(profileId: String) {
        PlaybackHandoff.finishMusic()
        NativeVideoSession.cancelPending()
        played(profileId, "music")
        NativeVideoSession.player?.pause()
    }

    fun shows(profileId: String, surface: String) = selection == (profileId to surface)
}

/** Switching libraries does not replace the music service or its queue. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun MediaNavigationScaffold(page: String, selectedTab: String, onTab: (String) -> Unit,
    profileId: String, api: NativeApiClient, onOpenMusic: () -> Unit,
    onOpenVideo: () -> Unit = { onTab("video") }, offline: Boolean = false, content: @Composable () -> Unit) {
    val context = LocalContext.current.applicationContext
    val controller = remember(context, profileId) { MusicServiceController(context, profileId) }
    DisposableEffect(profileId, api.generation) {
        NativeMusicCoordinator.attach(context, profileId, api)
        onDispose { NativeMusicCoordinator.detach() }
    }
    var error by remember(profileId) { mutableStateOf<String?>(null) }
    val flip = LocalFlip.current
    val wide = LocalAppLayout.current in setOf(AppLayout.Tablet, AppLayout.Tv)
    val tabs = listOf(Triple("music", "Music", Icons.Default.MusicNote), Triple("video", "Videos", Icons.Default.VideoLibrary))
    val showVideo = MiniPlayerSelection.shows(profileId, "video") && NativeVideoSession.canShowMiniPlayer(profileId)
    val showMusic = MiniPlayerSelection.shows(profileId, "music")
    DisposableEffect(showVideo) {
        NativeVideoSession.miniVisible = showVideo
        onDispose { NativeVideoSession.miniVisible = false }
    }
    Box(Modifier.fillMaxSize()) {
    Row(Modifier.fillMaxSize().statusBarsPadding()) {
        if (wide) NavigationRail(Modifier.fillMaxHeight()) {
            tabs.forEach { (route, title, icon) ->
                NavigationRailItem(selected = selectedTab == route, onClick = { onTab(route) },
                    icon = { Icon(icon, null) }, label = { Text(title) })
            }
        }
        Column(Modifier.weight(1f).fillMaxHeight().then(if (flip) Modifier.navigationBarsPadding() else Modifier)) {
            // The bottom bar owns the phone's navigation inset; library content
            // must not reserve it a second time above the mini-player.
            Box(Modifier.weight(1f).then(if (wide) Modifier else Modifier.consumeWindowInsets(WindowInsets.navigationBars))) {
                CompositionLocalProvider(LocalFlipTab provides onTab, content = content)
            }
            if (flip && showVideo) CommunityPresentation(profileId, offline) { FloatingVideoPlayer(profileId, onOpenVideo) }
            if (page != "music" && showMusic) CrossTabMusicPlayer(profileId, api, offline, onOpenMusic) { command ->
                try {
                    controller.command(command)
                } catch (failure: Exception) { error = requestFailureMessage(failure) }
            }
            if (!wide && !flip) NavigationBar {
                tabs.forEach { (route, title, icon) ->
                    NavigationBarItem(selected = selectedTab == route, onClick = { onTab(route) },
                        icon = { Icon(icon, null) }, label = { Text(title) })
                }
            }
        }
    }
    if (!flip && showVideo) CommunityPresentation(profileId, offline) {
        FloatingVideoPlayer(profileId, onOpenVideo,
            Modifier.align(Alignment.BottomEnd).navigationBarsPadding()
                .padding(end = 12.dp, bottom = if (wide) 12.dp else 88.dp)
                .widthIn(max = if (wide) 320.dp else 240.dp).fillMaxWidth())
    }
    }
    error?.let { message -> AlertDialog(onDismissRequest = { error = null }, title = { Text("Playback") },
        text = { Text(message) }, confirmButton = { TextButton(onClick = { error = null }) { Text("Close") } }) }
}

@Composable
private fun CrossTabMusicPlayer(profileId: String, api: NativeApiClient, offline: Boolean, onOpen: () -> Unit, onCommand: (String) -> Unit) {
    val snapshot by NativeMusicCoordinator.snapshot.collectAsStateWithLifecycle()
    val playing = snapshot?.takeIf { it.optString("profileId") == profileId &&
        it.optString("state") !in setOf("stopped", "ended") && it.optJSONObject("item") != null } ?: return
    if (LocalFlip.current) {
        FlipMusicPlayback(playing, onOpen, onCommand)
        return
    }
    Box(Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp)) { FloatingMusicPlayer(playing, onOpen, onCommand) { MusicMiniPlayerArtwork(playing, profileId, api, offline) } }
}
