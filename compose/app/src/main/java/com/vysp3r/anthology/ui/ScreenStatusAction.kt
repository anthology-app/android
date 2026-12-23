package com.vysp3r.anthology.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*

/** Freshness and offline explanations stay behind an existing toolbar action. */
@Composable
internal fun ScreenStatusAction(details: String?) {
    val connection = LocalProfileConnectionNotice.current
    val connectionAttention = connection?.let { it.offline || it.reconnecting } == true
    if (details.isNullOrBlank() && !connectionAttention) return
    var expanded by remember { mutableStateOf(false) }
    AppHeaderAction(if (connectionAttention) connection!!.label else "Content information",
        if (connectionAttention) Icons.Default.CloudOff else Icons.Default.Info) {
        if (details.isNullOrBlank()) connection?.open?.invoke() else expanded = true
    }
    if (expanded) {
        ReadOnlyInfoDialog("Content information", { expanded = false },
            secondaryAction = if (connectionAttention) MenuAction("connection", "Connection details") {
                expanded = false
                connection?.open?.invoke()
            } else null) {
            Text(listOfNotNull(connection?.label, details).joinToString("\n\n"))
        }
    }
}
