package com.vysp3r.anthology.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.vysp3r.anthology.state.SessionState

data class ProfileConnectionNotice(val label: String, val reconnecting: Boolean, val offline: Boolean, val open: () -> Unit, val connected: Boolean = false)
val LocalProfileConnectionNotice = staticCompositionLocalOf<ProfileConnectionNotice?> { null }

@Composable
fun ConnectionFeedback(state: SessionState, content: @Composable () -> Unit = {}) {
    var details by remember { mutableStateOf(false) }
    val label = if (state.networkAvailable) "Online" else "Offline · your library and downloaded media are available"
    CompositionLocalProvider(LocalProfileConnectionNotice provides ProfileConnectionNotice(
        label, reconnecting = false, offline = !state.networkAvailable,
        open = { details = true }, connected = state.networkAvailable)) { content() }
    if (details) {
        RestoreMenuOpenerOnDispose()
        AlertDialog(onDismissRequest = { details = false }, title = { Text("Connection") },
            text = { Column {
                Text(label)
                Text("Your library stays on this device. Searching, streaming and downloading public content require internet access.")
            } },
            confirmButton = { TextButton(onClick = { details = false }) { Text("Close") } })
    }
}
