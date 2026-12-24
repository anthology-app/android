package com.vysp3r.anthology.features.media

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat

/** The player has its own window, so it cannot rely on the activity's system bar colors. */
@Composable
internal fun PlayerDialog(
    onDismissRequest: () -> Unit,
    fullscreen: Boolean,
    background: Color = MaterialTheme.colorScheme.background,
    content: @Composable () -> Unit
) {
    Dialog(onDismissRequest, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        val lightBars = !fullscreen && background.luminance() > .5f
        SideEffect {
            if (window == null) return@SideEffect
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = lightBars
                isAppearanceLightNavigationBars = lightBars
            }
            // Some floating dialogs retain platform bar fitting. The player handles its own insets.
            val attributes = window.attributes
            if (attributes.fitInsetsTypes != 0) {
                attributes.setFitInsetsTypes(0)
                window.attributes = attributes
            }
        }
        content()
    }
}
