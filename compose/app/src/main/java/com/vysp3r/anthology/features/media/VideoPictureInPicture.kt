package com.vysp3r.anthology.features.media

import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.os.Build
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.util.Consumer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.Player

/** System PiP projects the retained player; normal UI and dialogs are absent from the floating window. */
@androidx.media3.common.util.UnstableApi
@Composable
internal fun VideoPictureInPicture(activity: ComponentActivity, player: Player?, authorized: Boolean,
    watchVisible: Boolean, onExpand: () -> Unit, content: @Composable () -> Unit) {
    if (Build.VERSION.SDK_INT < 26 || !activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
        content(); return
    }
    var pip by remember(activity) { mutableStateOf(activity.isInPictureInPictureMode) }
    var pipSession by remember(activity) { mutableStateOf(pip) }
    val currentPlayer by rememberUpdatedState(player)
    val currentAuthorized by rememberUpdatedState(authorized)
    val currentWatchVisible by rememberUpdatedState(watchVisible)
    val expanded by rememberUpdatedState(onExpand)
    val savedUi = rememberSaveableStateHolder()
    fun eligible() = currentAuthorized && currentWatchVisible && currentPlayer?.isPlaying == true &&
        !activity.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked
    fun parameters(): PictureInPictureParams {
        val size = currentPlayer?.videoSize
        val ratio = if (size != null && size.width > 0 && size.height > 0)
            (size.width * size.pixelWidthHeightRatio / size.height).coerceIn(.42f, 2.39f) else 16f / 9f
        return PictureInPictureParams.Builder().setAspectRatio(Rational((ratio * 1000).toInt(), 1000)).apply {
            if (Build.VERSION.SDK_INT >= 31) { setAutoEnterEnabled(eligible()); setSeamlessResizeEnabled(true) }
        }.build()
    }
    fun updateParameters() { runCatching { activity.setPictureInPictureParams(parameters()) } }
    DisposableEffect(activity) {
        val modeListener = Consumer<PictureInPictureModeChangedInfo> { info ->
            val previous = pip
            pip = info.isInPictureInPictureMode
            if (pip) pipSession = true
            if (previous && !pip) expanded()
        }
        val leaving = Runnable {
            if (Build.VERSION.SDK_INT < 31 && eligible()) {
                runCatching { activity.enterPictureInPictureMode(parameters()) }
                    .onFailure { android.util.Log.w("AnthologyPip", "System PiP entry failed", it) }
            }
        }
        val lifecycle = LifecycleEventObserver { _, event ->
            // Closing the system window or locking the device must not leave invisible PiP audio running.
            if (event == Lifecycle.Event.ON_STOP && pipSession) currentPlayer?.pause()
            if (event == Lifecycle.Event.ON_RESUME && !pip) pipSession = false
        }
        activity.addOnPictureInPictureModeChangedListener(modeListener)
        activity.addOnUserLeaveHintListener(leaving)
        activity.lifecycle.addObserver(lifecycle)
        onDispose {
            activity.removeOnPictureInPictureModeChangedListener(modeListener)
            activity.removeOnUserLeaveHintListener(leaving)
            activity.lifecycle.removeObserver(lifecycle)
            if (Build.VERSION.SDK_INT >= 31) runCatching {
                activity.setPictureInPictureParams(PictureInPictureParams.Builder().setAutoEnterEnabled(false).build())
            }
        }
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) { updateParameters() }
        }
        player?.addListener(listener)
        updateParameters()
        onDispose { player?.removeListener(listener) }
    }
    SideEffect { updateParameters() }
    LaunchedEffect(pip, authorized, player) {
        if (pip && (!authorized || player == null)) activity.finish()
    }
    if (pip) Surface(Modifier.fillMaxSize(), color = Color.Black) {
        if (authorized && player != null) VideoSurface(player, Modifier.fillMaxSize(), controls = false, pictureInPicture = true)
    } else savedUi.SaveableStateProvider("application") { content() }
}
