package com.vysp3r.anthology.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext

/** Video temporarily owns phone orientation; disposal restores the application's prior policy. */
@Composable
fun FullscreenOrientation(active: Boolean) {
    val context = LocalContext.current
    val small = LocalAppLayout.current in setOf(AppLayout.Phone, AppLayout.Compact)
    DisposableEffect(context, active, small) {
        var current: Context? = context
        while (current is ContextWrapper && current !is Activity) current = current.baseContext
        val activity = current as? Activity
        val previous = activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        if (active && small) activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        onDispose { if (active && small) activity?.requestedOrientation = previous }
    }
}
