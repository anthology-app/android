package com.vysp3r.anthology.features.settings

import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import com.vysp3r.anthology.api.*
import com.vysp3r.anthology.ui.ContentPanel
import com.vysp3r.anthology.ui.FocusAction

/** Reconciliation never dispatches the original operation or retains its request body. */
@Composable
fun PendingOperationsScreen(api: NativeApiClient, onBack: () -> Unit, onOpenApp: ((String) -> Unit)? = null) {
    val scope = rememberCoroutineScope()
    val generation = remember(api) { api.generation }
    var pending by remember { mutableStateOf<List<PendingNativeOperation>>(emptyList()) }
    var busy by remember { mutableStateOf(true) }
    var loaded by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var confirming by remember { mutableStateOf<PendingNativeOperation?>(null) }
    suspend fun refresh() {
        val rows = api.pendingOperations()
        if (api.generation == generation) { pending = rows; loaded = true }
    }
    LaunchedEffect(api) {
        try { refresh() } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { message = "Interrupted actions could not be loaded. Return to Settings and open this page again." }
        finally { busy = false }
    }
    SettingsPage("Review interrupted actions", onBack) {
        SettingsHint("This profile on this device. Check whether each change happened before trying again.")
        message?.let { com.vysp3r.anthology.ui.RequestStatus(it) }
        if (loaded && pending.isEmpty()) Text("Everything is up to date. No interrupted actions need review.")
        for (operation in pending) {
            ContentPanel {
            Text(operationTitle(operation.route,operation.action), style = MaterialTheme.typography.titleMedium)
            SettingsHint("${java.time.Instant.ofEpochMilli(operation.createdAt).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm"))} · ${if(operation.status=="pending") "Waiting for confirmation" else "Result unknown"}")
            FocusAction("Check whether it finished", enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    try {
                        val receipt = api.operation(operation.id)
                        if (api.generation == generation) {
                            message = when (receipt.state) {
                                OperationState.Complete -> "The server confirmed this action finished. Review the result in ${operationAppLabel(operation.route)}."
                                OperationState.Pending -> "This action is still being processed. Check again later before trying it again."
                                OperationState.Uncertain -> "We could not confirm whether this change happened. Check ${operationAppLabel(operation.route)} before trying again."
                            }
                            refresh()
                        }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { if (api.generation == generation) message = "We could not check the result. Open ${operationAppLabel(operation.route)} to see whether the change happened. This check did not repeat it." }
                    finally { busy = false }
                }
            })
            if(onOpenApp != null) FocusAction("Open ${operationAppLabel(operation.route)}", onClick={onOpenApp(if(operation.route=="video") "videos" else operation.route)})
            FocusAction("I checked the result…", enabled = !busy, onClick = { confirming = operation })
            }
        }
    }
    confirming?.let { operation ->
        AlertDialog(onDismissRequest = { confirming = null }, title = { Text("Mark action resolved?") },
            text = { Text("Confirm only after checking ${operationAppLabel(operation.route)} and determining whether the change happened. This clears the local warning and allows future actions; it does not repeat or undo this operation.") },
            confirmButton = { TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    try {
                        api.acknowledgeOperation(operation.id, confirmed = true)
                        if (api.generation == generation) { confirming = null; refresh() }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { message = "Could not mark this action resolved. Keep checking its result before trying again." }
                    finally { busy = false }
                }
            }) { Text("Mark resolved") } },
            dismissButton = { TextButton(onClick = { confirming = null }) { Text("Keep for review") } })
    }
}

internal fun operationAppLabel(route: String): String = when(route) {
    "mail" -> "Mail"
    "contacts" -> "Contacts"
    "calendar" -> "Calendar"
    "music" -> "Music"
    "video" -> "Videos"
    else -> "the affected app"
}
internal fun operationTitle(route: String, action: String): String = "${operationAppLabel(route)} · " + when {
    route=="mail" && action=="send" -> "Send message"
    route=="contacts" && action=="create" -> "Create contact"
    route=="contacts" && action=="import" -> "Import contacts"
    route=="calendar" && action=="create" -> "Create event or task"
    route=="calendar" && action=="import" -> "Import calendar"
    action=="create-playlist" -> "Create playlist"
    else -> "Interrupted change"
}
