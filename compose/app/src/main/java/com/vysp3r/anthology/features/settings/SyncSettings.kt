package com.vysp3r.anthology.features.settings

import android.content.SharedPreferences
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.vysp3r.anthology.features.media.observeLocalMedia
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.vysp3r.anthology.local.LocalLibrary
import com.vysp3r.anthology.sync.*
import com.vysp3r.anthology.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date

private enum class ForgetConfirmation { FORGET, PAIR_AGAIN }

@Composable
fun SyncSettings() {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf(SyncManager.status(context)) }
    val work by remember(context) { SyncScheduler.work(context) }.collectAsState(initial = emptyList())
    val running = status.enabled && work.any { it.state == androidx.work.WorkInfo.State.RUNNING }
    var busy by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    var address by remember { mutableStateOf(status.address) }
    val normalizedAddress = remember(address) { runCatching { SyncPairing.address(address) }.getOrNull() }
    val invalidAddress = address.isNotBlank() && normalizedAddress == null
    var error by remember { mutableStateOf<String?>(null) }
    var showConnection by remember { mutableStateOf(false) }
    var verifyPairing by remember { mutableStateOf(false) }
    var forgetConfirmation by remember { mutableStateOf<ForgetConfirmation?>(null) }
    var hasPermission by remember { mutableStateOf(SyncManager.hasNetworkPermission(context)) }
    var localPending by remember(status.paired) { mutableStateOf<Int?>(null) }
    var permissionAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val action = permissionAction; permissionAction = null
        hasPermission = granted
        if (granted) {
            error = null
            action?.invoke()
        } else error = "Allow local network access in Android settings to reach Desktop."
    }
    fun withPermission(action: () -> Unit) {
        if (SyncManager.hasNetworkPermission(context)) action()
        else { permissionAction = action; permission.launch(SyncManager.LOCAL_PERMISSION) }
    }
    fun action(operation: suspend () -> Unit) {
        if (busy) return
        busy = true; error = null
        scope.launch {
            try { operation() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { error = SyncManager.message(failure) }
            finally { busy = false }
        }
    }
    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        result.contents?.let { value ->
            if (value.length <= 4096) { code = value; error = null } else error = "This QR code is too large. Scan the code in desktop Sync settings."
        }
    }
    DisposableEffect(context, lifecycle) {
        val prefs = SyncManager.preferences(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> status = SyncManager.status(context) }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                code = ""
                verifyPairing = false
            }
            if (event == Lifecycle.Event.ON_RESUME) hasPermission = SyncManager.hasNetworkPermission(context)
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener); lifecycle.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(context, lifecycle, status.paired, status.pending, status.lastActivity, running) {
        if (!status.paired || running) return@LaunchedEffect
        localPending = null
        lifecycle.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            observeLocalMedia({ notify ->
                val subscriptions = listOf("music", "video").map { route ->
                    LocalLibrary.observeChanges(context, route, callback = notify)
                }
                java.io.Closeable { subscriptions.forEach { it.close() } }
            }) {
                localPending = withContext(Dispatchers.IO) {
                    try { LocalLibrary(context).use { it.syncPending() } }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                }
            }
        }
    }

    val retryAt = if (status.enabled && status.error != null && !running && hasPermission) {
        val now = System.currentTimeMillis()
        work.asSequence().filter { it.state == androidx.work.WorkInfo.State.ENQUEUED && it.runAttemptCount > 0 }
            .map { it.nextScheduleTimeMillis }.filter { it in (now + 1)..(now + 24 * 60 * 60 * 1000L) }.minOrNull()
    } else null

    SettingToggle("Sync with desktop", status.enabled, enabled = !busy) {
        if (it) withPermission { action { SyncManager.setEnabled(context, true) } }
        else action { SyncManager.setEnabled(context, false) }
    }
    if (status.paired) {
        val receiving = status.enabled && hasPermission &&
            (status.catchingUp || (status.transferActive && status.received > 0))
        val received = status.received.toLong()
        val receiveTotal = status.receiveRemaining?.let { received + it }
        val sendTotal = status.sendRemaining?.let { status.sent.toLong() + it } ?: 0
        val sending = status.enabled && hasPermission && (running || status.transferActive) && sendTotal > 0
        val numbers = NumberFormat.getIntegerInstance()
        val recovery = status.recovery.takeIf { status.enabled && hasPermission && !running }
        Text(when {
            !status.enabled -> "Sync paused"
            !hasPermission -> "Local network access needed"
            running && status.catchingUp && sending && status.sendRemaining != 0 -> "Syncing library updates…"
            running && status.catchingUp -> "Receiving library updates…"
            running && sending && status.sendRemaining != 0 -> "Sending library updates…"
            running && receiving && receiveTotal == received -> "Finishing sync…"
            running -> "Syncing…"
            recovery == SyncRecovery.PAIR_AGAIN -> "Pair Desktop again"
            recovery == SyncRecovery.UPDATE_APPS -> "Update both apps"
            retryAt != null -> "Waiting to retry"
            status.error != null -> "Sync needs attention"
            status.transferActive || status.catchingUp -> "Waiting to resume sync"
            status.lastSuccess == 0L -> "Ready for first sync"
            (localPending ?: status.pending) > 0 -> "Library changes waiting"
            else -> "Up to date"
        }, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleMedium)
        if (receiving) {
            if (receiveTotal != null && receiveTotal > 0) {
                Text("${numbers.format(received)} of ${numbers.format(receiveTotal)} desktop updates received",
                    style = MaterialTheme.typography.bodyMedium)
                LinearProgressIndicator(progress = { (received.toDouble() / receiveTotal).toFloat() },
                    modifier = Modifier.fillMaxWidth())
            } else {
                if (received > 0) Text("${numbers.format(received)} desktop updates received",
                    style = MaterialTheme.typography.bodyMedium)
                if (running) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
        if (sending) {
            Text("${numbers.format(status.sent)} of ${numbers.format(sendTotal)} updates sent to Desktop",
                style = MaterialTheme.typography.bodyMedium)
            LinearProgressIndicator(progress = { (status.sent.toDouble() / sendTotal).toFloat() },
                modifier = Modifier.fillMaxWidth())
        }
        if (running && !receiving && !sending) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        Text(if (status.lastSuccess == 0L) "No successful sync yet" else
            "Last synced ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(status.lastSuccess))}")
        val pending = if (running) status.pending else localPending ?: status.pending
        if (!sending && pending > 0) Text(if (pending == 1) "1 library update waiting to send" else "$pending library updates waiting to send")
        retryAt?.let { Text("Next background attempt around ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it))}.") }
        (error ?: status.error?.takeIf { status.enabled && !running })?.let { RequestStatus(it, isError = true) }
        status.sharingNotice?.takeIf { status.enabled }?.let { RequestStatus(it) }
        if (status.enabled) {
            val label = when {
                !hasPermission -> "Allow local network access"
                recovery == SyncRecovery.PAIR_AGAIN -> "Pair again"
                recovery == SyncRecovery.UPDATE_APPS -> "Check again"
                else -> "Sync now"
            }
            FocusAction(label, {
                if (recovery == SyncRecovery.PAIR_AGAIN) forgetConfirmation = ForgetConfirmation.PAIR_AGAIN
                else withPermission { SyncScheduler.now(context) }
            }, enabled = !busy && !running, presentation = ActionPresentation.Card, tone = ActionTone.Primary)
        }
    } else if (status.enabled) {
        SectionHeading("Pair a desktop")
        Text("On Anthology Desktop, open Preferences → Sync and create a pairing code.")
        if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) FocusAction("Scan QR code", {
            scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setPrompt("Scan the pairing code shown by Anthology Desktop")
                .setBeepEnabled(false).setBarcodeImageEnabled(false).setOrientationLocked(false))
        }, enabled = !busy, presentation = ActionPresentation.Card)
        val pairing = remember(code) { code.takeIf { it.isNotBlank() }?.let { runCatching { SyncPairing.parse(it) } } }
        NativeTextField(code, { code = it.take(4096); error = null }, modifier = Modifier.fillMaxWidth(),
            label = { Text("Pairing code") }, enabled = !busy, isError = pairing?.isFailure == true,
            supportingText = { Text(if (pairing?.isFailure == true) "Paste the complete pairing code from Desktop." else "Paste the code from Desktop or scan its QR code.") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            visualTransformation = PasswordVisualTransformation(), singleLine = true)
        FocusAction("Pair desktop", {
            if (SyncManager.hasNetworkPermission(context)) verifyPairing = true
            else withPermission { if (code.isNotBlank()) verifyPairing = true }
        }, enabled = !busy && !invalidAddress && pairing?.isSuccess == true, presentation = ActionPresentation.Card, tone = ActionTone.Primary)
        error?.let { RequestStatus(it, isError = true) }
        val invitation = pairing?.getOrNull()
        if (verifyPairing && invitation != null) AlertDialog(
            onDismissRequest = { verifyPairing = false },
            title = { Text("Verify desktop fingerprint") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(normalizedAddress ?: invitation.address)
                    Text("Compare this fingerprint with the one shown on Anthology Desktop.")
                    SelectionContainer { Text(invitation.fingerprint.chunked(8).joinToString(" ")) }
                }
            },
            confirmButton = { TextButton(onClick = {
                verifyPairing = false
                action { SyncManager.pair(context, code, address); code = ""; address = SyncManager.status(context).address; showConnection = false }
            }) { Text("Fingerprint matches") } },
            dismissButton = { TextButton(onClick = { verifyPairing = false }) { Text("Cancel") } })
    } else {
        Text("Keep Anthology open on your desktop to sync over your LAN or VPN. Both apps work offline; changes wait safely on each device.", style = MaterialTheme.typography.bodyMedium)
        error?.let { RequestStatus(it, isError = true) }
    }
    if (busy) CircularProgressIndicator(Modifier.size(24.dp))

    if (status.paired || status.enabled) {
        FocusAction(if (showConnection) "Hide connection details" else "Connection details",
            { showConnection = !showConnection }, enabled = !busy)
        if (showConnection) {
            if (status.paired) {
                SelectionContainer { Text("Desktop fingerprint\n" + status.fingerprint.chunked(8).joinToString(" ")) }
            }
            if (status.enabled) {
                val addressLabel = if (status.paired) "Desktop HTTPS address" else "Desktop HTTPS address (optional override)"
                NativeTextField(address, { address = it.take(2048); error = null }, modifier = Modifier.fillMaxWidth(),
                    label = { Text(addressLabel) }, isError = invalidAddress, supportingText = { Text(when {
                        invalidAddress -> "Enter an HTTPS address, such as https://192.168.1.10:8743."
                        status.paired -> "Update this if Desktop moves to a new LAN or VPN address."
                        else -> "The pairing code supplies the address."
                    }) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), singleLine = true, enabled = !busy)
                if (status.paired) FocusAction("Save address", { action { SyncManager.updateAddress(context, address); address = SyncManager.status(context).address } },
                    enabled = !busy && normalizedAddress != null && normalizedAddress != status.address, presentation = ActionPresentation.Card)
            } else if (status.paired) SelectionContainer { Text(status.address) }
            if (status.paired) FocusAction("Forget desktop", { forgetConfirmation = ForgetConfirmation.FORGET }, enabled = !busy,
                presentation = ActionPresentation.Card, tone = ActionTone.Danger)
        }
    }
    if (status.paired) {
        SectionHeading("Activity sharing")
        SettingToggle("Share watch and listening history", status.history, enabled = !busy) { action { SyncManager.sharing(context, it, status.resume) } }
        SettingToggle("Share playback progress and watched state", status.resume, enabled = !busy) { action { SyncManager.sharing(context, status.history, it) } }
        Text("Enable each type of sharing on both devices.", style = MaterialTheme.typography.bodySmall)
    }
    forgetConfirmation?.let { confirmation ->
        val pairAgain = confirmation == ForgetConfirmation.PAIR_AGAIN
        AlertDialog(
            onDismissRequest = { forgetConfirmation = null },
            title = { Text(if (pairAgain) "Pair again?" else "Forget desktop?") },
            text = {
                Text(if (pairAgain) "Your library stays on this device. Create a new pairing code in Desktop’s Sync settings."
                    else "Your library stays on this device. To revoke access while the connection is unavailable or sync is paused, remove this device in Desktop’s Sync settings.")
            },
            confirmButton = { TextButton(onClick = {
                forgetConfirmation = null
                action {
                    SyncManager.forget(context)
                    address = ""; code = ""; showConnection = false
                    if (pairAgain) SyncManager.setEnabled(context, true)
                }
            }) { Text(if (pairAgain) "Pair again" else "Forget desktop") } },
            dismissButton = { TextButton(onClick = { forgetConfirmation = null }) { Text("Cancel") } })
    }

}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun HistoryRecordingSettings() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var paused by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(context) {
        try { paused = withContext(Dispatchers.IO) { LocalLibrary(context).use { it.historyPaused() } }; loaded = true }
        catch (_: Exception) { error = "History settings could not be read. Reopen your library and try again." }
    }
    if (loaded) SettingToggle("Pause playback history", paused) { value ->
        scope.launch {
            try {
                withContext(Dispatchers.IO) { LocalLibrary(context).use { it.action("music", org.json.JSONObject().put("action", "pause-history").put("paused", value)) } }
                paused = value; error = null
            } catch (_: Exception) { error = "History settings could not be saved. Check device storage and try again." }
        }
    }
    var confirm by remember { mutableStateOf<String?>(null) }
    if (loaded) for (mode in listOf("music", "video")) {
        FocusAction("Clear $mode history", { confirm = mode })
    }
    confirm?.let { mode ->
        AlertDialog(onDismissRequest = { confirm = null },
            title = { Text("Clear $mode history?") },
            text = { Text("Remove $mode plays and saved positions. Each change follows its own sharing setting. Other media and searches are kept.") },
            confirmButton = { TextButton(onClick = {
                confirm = null
                scope.launch {
                    try {
                        val profile = com.vysp3r.anthology.NativeSecurity.localOwner(context)?.getString("profileId") ?: error("Missing profile")
                        if (mode == "music") com.vysp3r.anthology.MusicPlaybackService.instance?.discardCurrentListening(profile)
                        else com.vysp3r.anthology.features.media.NativeVideoSession.discardCurrentHistory(profile)
                        withContext(Dispatchers.IO) {
                            LocalLibrary(context).use { it.action(mode, org.json.JSONObject().put("action", "clear-history")) }
                        }
                        error = null
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { error = "Could not clear $mode history." }
                }
            }) { Text("Clear history") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } })
    }
    Text("Pausing stops recording new plays and positions on this device. Existing activity stays in your library.", style = MaterialTheme.typography.bodySmall)
    error?.let { RequestStatus(it, isError = true) }
}
