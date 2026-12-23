package com.vysp3r.anthology.ui

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch

/** Bounded read-only text, with directional scrolling while Back/Close retains focus. */
@Composable
internal fun ReadOnlyInfoDialog(
    title: String,
    onDismiss: () -> Unit,
    secondaryAction: MenuAction? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    RestoreMenuOpenerOnDispose()
    val layout = LocalAppLayout.current
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val step = with(LocalDensity.current) { 96.dp.toPx() }
    val scrollKeys = Modifier.onPreviewKeyEvent { event ->
        if (layout !in setOf(AppLayout.Compact, AppLayout.Tv) || event.type != KeyEventType.KeyDown) false
        else {
            val delta = when (event.key) { Key.DirectionDown -> step; Key.DirectionUp -> -step; else -> 0f }
            if (delta != 0f && (if (delta > 0) scroll.canScrollForward else scroll.canScrollBackward)) {
                scope.launch { scroll.scrollBy(delta) }; true
            } else false
        }
    }
    // The reader describes its parent screen; it must not offer another nested status reader.
    CompositionLocalProvider(LocalProfileConnectionNotice provides null) {
        if (layout == AppLayout.Compact) {
            Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
                Box(Modifier.fillMaxSize().then(scrollKeys)) {
                    AppScreen(title, onBack = onDismiss, scrollState = scroll,
                        actions = secondaryAction?.let { action -> {
                            FocusAction(action.label, action.invoke, enabled = action.enabled)
                        } }, content = content)
                }
            }
        } else {
            AlertDialog(onDismissRequest = onDismiss, modifier = scrollKeys.then(
                if (layout == AppLayout.Tv) Modifier.padding(vertical = 24.dp).widthIn(min = 480.dp, max = 720.dp)
                else Modifier),
                title = { Text(title) },
                text = { Column(Modifier.verticalScroll(scroll), content = content) },
                confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
                dismissButton = secondaryAction?.let { action -> {
                    TextButton(onClick = action.invoke, enabled = action.enabled) { Text(action.label) }
                } })
        }
    }
}
