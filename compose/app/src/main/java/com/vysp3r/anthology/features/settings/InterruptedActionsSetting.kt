package com.vysp3r.anthology.features.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.ui.FocusAction

/** Read only the current profile's local journal; never replay or acknowledge a write here. */
@Composable
internal fun InterruptedActionsSetting(api: NativeApiClient, profileId: String, onOpen: () -> Unit) {
    var count by remember(api, profileId) { mutableIntStateOf(0) }
    var failed by remember(api, profileId) { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) revision++
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(api, profileId, revision) {
        failed = false
        try { count = api.pendingOperations().size }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
    }
    if (count > 0) SettingsDestination("operations", "Review interrupted actions",
        supportingText = if (count == 1) "1 action needs review" else "$count actions need review", onClick = onOpen)
    if (failed) {
        Text("Interrupted actions could not be checked.", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error)
        FocusAction("Retry checking interrupted actions", { revision++ })
    }
}
