package com.vysp3r.anthology.features.media

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.Player

/** Fullscreen replaces the watch content in its existing window and keeps the playback owner. */
@androidx.media3.common.util.UnstableApi
@Composable
internal fun FullscreenVideo(player: Player, onExit: () -> Unit, controls: Boolean = true,
    footer: (@Composable () -> Unit)? = null, videoOptions: (@Composable (Boolean) -> Unit)? = null) {
    BackHandler(onBack = onExit)
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window
    val compact = com.vysp3r.anthology.ui.LocalAppLayout.current == com.vysp3r.anthology.ui.AppLayout.Compact
    DisposableEffect(window, compact) {
        val controller = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        val previousBehavior = controller?.systemBarsBehavior
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            controller?.show(if (compact) WindowInsetsCompat.Type.navigationBars() else WindowInsetsCompat.Type.systemBars())
            previousBehavior?.let { controller.systemBarsBehavior = it }
        }
    }
    SideEffect {
        if (android.os.Build.VERSION.SDK_INT >= 30) window?.let {
            val attributes = it.attributes
            if (attributes.fitInsetsTypes != 0) {
                attributes.setFitInsetsTypes(0)
                it.attributes = attributes
            }
        }
    }
    Surface(Modifier.fillMaxSize(), color = Color.Black) {
        Box(Modifier.fillMaxSize()) {
            VideoSurface(player, Modifier.fillMaxSize(), controls = controls, options = videoOptions)
            if (footer != null) Surface(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(12.dp),
                color = Color.Black.copy(alpha = .7f), contentColor = Color.White, shape = MaterialTheme.shapes.large) {
                footer()
            }
            if (videoOptions == null) Surface(Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(12.dp),
                color = Color.Black.copy(alpha = .7f), contentColor = Color.White,
                shape = MaterialTheme.shapes.large) {
                MediaIconButton("Exit fullscreen", Icons.Default.FullscreenExit, onExit)
            }
        }
    }
}
