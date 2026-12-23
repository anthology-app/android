package com.vysp3r.anthology.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal class ActionFeedback {
    private val actionInsets = mutableStateMapOf<Any, Int>()
    val actionInset: Int get() = actionInsets.values.maxOrNull() ?: 0
    fun setActionInset(owner: Any, pixels: Int) { actionInsets[owner] = pixels }
    fun removeActionInset(owner: Any) { actionInsets.remove(owner) }
    data class Notice(val id: Long, val message: String, val actionLabel: String?, val action: (() -> Unit)?)
    var notice by mutableStateOf<Notice?>(null)
        private set
    private var sequence = 0L
    fun show(message: String, actionLabel: String? = null, action: (() -> Unit)? = null): Long {
        val id = ++sequence
        notice = Notice(id, message, actionLabel, action)
        return id
    }
    fun dismiss(id: Long) { if (notice?.id == id) notice = null }
}
internal val LocalActionFeedback = staticCompositionLocalOf<ActionFeedback?> { null }

/** Overlay confirmations without changing content bounds; owned by the active session. */
@Composable
internal fun ActionFeedbackSurface(owner: Any?, content: @Composable () -> Unit) {
    val feedback = remember(owner) { ActionFeedback() }
    val host = remember(owner) { SnackbarHostState() }
    val notice = feedback.notice
    val actionInset = with(androidx.compose.ui.platform.LocalDensity.current) { feedback.actionInset.toDp() }
    LaunchedEffect(feedback, notice) {
        if (notice != null) {
            val result = host.showSnackbar(notice.message, notice.actionLabel,
                withDismissAction = notice.actionLabel != null, duration = SnackbarDuration.Short)
            if (result == SnackbarResult.ActionPerformed && feedback.notice?.id == notice.id) notice.action?.invoke()
            feedback.dismiss(notice.id)
        }
    }
    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalActionFeedback provides feedback, content = content)
        SnackbarHost(host, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().imePadding()
            .padding(bottom = actionInset).widthIn(max = 560.dp).padding(8.dp))
    }
}

/** Only confirmed success is transient; errors, recovery and uncertain writes stay persistent. */
@Composable
internal fun ActionConfirmation(message: String, consume: () -> Unit) {
    val feedback = LocalActionFeedback.current
    val latestConsume by rememberUpdatedState(consume)
    LaunchedEffect(message, feedback) {
        if (message.isNotBlank() && feedback != null) {
            feedback.show(message)
            latestConsume()
        }
    }
    if (feedback == null && message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
}
