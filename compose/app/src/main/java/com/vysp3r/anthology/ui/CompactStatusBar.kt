package com.vysp3r.anthology.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/** Compact owns only the status bar; IME and navigation-bar insets remain intact. */
@Composable
internal fun CompactStatusBar(compact: Boolean = LocalAppLayout.current == AppLayout.Compact, dialogOnly: Boolean = false) {
    val view = LocalView.current
    if (dialogOnly && view.parent !is DialogWindowProvider) return
    val context = LocalContext.current
    val window = remember(view, context) {
        var owner: Context = context
        while (owner is ContextWrapper && owner !is Activity) owner = owner.baseContext
        (view.parent as? DialogWindowProvider)?.window ?: (owner as? Activity)?.window
    }
    DisposableEffect(window, compact) {
        val controller = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        val previousBehavior = controller?.systemBarsBehavior
        if (compact) {
            controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller?.hide(WindowInsetsCompat.Type.statusBars())
        }
        onDispose {
            if (compact) {
                controller?.show(WindowInsetsCompat.Type.statusBars())
                previousBehavior?.let { controller.systemBarsBehavior = it }
            }
        }
    }
}
