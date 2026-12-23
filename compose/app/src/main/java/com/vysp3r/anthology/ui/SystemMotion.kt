package com.vysp3r.anthology.ui

import android.provider.Settings
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext

/** Honor Android's Remove animations setting without periodic work or extra permissions. */
@Composable
internal fun systemReducedMotion(): Boolean {
    val resolver = LocalContext.current.applicationContext.contentResolver
    fun disabled() = runCatching { Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) <= 0f }.getOrDefault(false)
    var reduced by remember(resolver) { mutableStateOf(disabled()) }
    DisposableEffect(resolver) {
        val observer = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { reduced = disabled() }
        }
        resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer)
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return reduced
}

/** Fade only the arriving content; never animate bounds or keep departing screens alive. */
@Composable
internal fun rememberContentReveal(key: Any?): Float {
    val reduced = LocalReducedMotion.current
    val opacity = remember(key) { androidx.compose.animation.core.Animatable(if (reduced) 1f else .92f) }
    LaunchedEffect(key, reduced) {
        if (reduced) opacity.snapTo(1f)
        else opacity.animateTo(1f, androidx.compose.animation.core.tween(160))
    }
    return opacity.value
}
