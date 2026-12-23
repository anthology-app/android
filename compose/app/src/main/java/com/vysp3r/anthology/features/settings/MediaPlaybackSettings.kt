package com.vysp3r.anthology.features.settings

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.vysp3r.anthology.CarMusicResume
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.ui.*

internal data class CarPlaybackStatus(val enabled: Boolean, val summary: String, val guidance: String)

/** Read-only readiness; displaying settings never scans, pairs or requests permission. */
@Suppress("DEPRECATION")
internal fun carPlaybackStatus(context: Context, owner: String): CarPlaybackStatus {
    if (owner.isEmpty() || NativeSecurity.localOwner(context)?.optString("profileId") != owner)
        return CarPlaybackStatus(false, "Unavailable", "Unlock this profile to configure auto-resume.")
    if (!CarMusicResume.enabled(context, owner)) return CarPlaybackStatus(false, "Off", "")
    if (!CarMusicResume.permitted(context)) return CarPlaybackStatus(true, "Needs permission", "Allow Nearby devices to resume when the app is closed.")
    return try {
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        when {
            adapter == null -> CarPlaybackStatus(true, "Bluetooth unavailable", "This device does not provide Bluetooth audio.")
            !adapter.isEnabled -> CarPlaybackStatus(true, "Bluetooth off", "Turn on Bluetooth in Android settings.")
            Build.VERSION.SDK_INT >= 31 && !context.getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName) ->
                CarPlaybackStatus(true, "Background access limited", "Android may block resume after stopping the app. Review its battery settings to allow background playback.")
            else -> CarPlaybackStatus(true, "On", "")
        }
    } catch (_: SecurityException) { CarPlaybackStatus(true, "Needs permission", "Allow Nearby devices in Android app permissions.") }
      catch (_: Exception) { CarPlaybackStatus(true, "Status unavailable", "Reopen this page to check auto-resume.") }
}

@Composable
private fun rememberPlaybackRevision(owner: String): Int {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    var revision by remember(owner) { mutableIntStateOf(0) }
    DisposableEffect(context, lifecycle, owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) revision++ }
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key in setOf("music-car-$owner", "music-background-resume-$owner", "music-auto-resume-$owner", "music-bluetooth-$owner", "music-car-queue")) revision++
        }
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: android.content.Intent?) { revision++ }
        }
        val filter = android.content.IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") context.registerReceiver(receiver, filter)
        lifecycle.lifecycle.addObserver(observer)
        NativeSecurity.prefs(context).registerOnSharedPreferenceChangeListener(listener)
        onDispose {
            lifecycle.lifecycle.removeObserver(observer)
            NativeSecurity.prefs(context).unregisterOnSharedPreferenceChangeListener(listener)
            context.unregisterReceiver(receiver)
        }
    }
    return revision
}

@Composable
private fun rememberCarStatus(owner: String, revision: Int): CarPlaybackStatus {
    val context = LocalContext.current
    var status by remember(owner) { mutableStateOf(CarPlaybackStatus(false, "Checking…", "")) }
    LaunchedEffect(owner, revision) { status = withContext(Dispatchers.IO) { carPlaybackStatus(context, owner) } }
    return status
}

@Composable
fun MediaPlaybackSettings(onEnableBackground: () -> Unit) {
    val context = LocalContext.current
    val owner = NativeSecurity.localOwner(context)?.optString("profileId").orEmpty()
    val revision = rememberPlaybackRevision(owner)
    val device = rememberCarStatus(owner, revision)
    fun ownsProfile() = owner.isNotEmpty() && NativeSecurity.localOwner(context)?.optString("profileId") == owner
    Column {
        SettingsDestination("auto-resume", "Auto-resume", "Resume Music on Bluetooth connection.",
            checked = device.enabled, enabled = owner.isNotEmpty()) {
            if (ownsProfile()) {
                if (device.enabled) CarMusicResume.setEnabled(context, owner, false) else onEnableBackground()
            }
        }
        if (device.enabled && device.guidance.isNotBlank()) {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(device.summary, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(device.guidance, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (device.summary in setOf("Needs permission", "Background access limited", "Bluetooth off")) {
                    FocusAction("Android settings", onClick = {
                        val intent = if (device.summary == "Bluetooth off") android.content.Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)
                            else android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${context.packageName}"))
                        try { context.startActivity(intent) } catch (_: android.content.ActivityNotFoundException) { }
                    }, memory = LocalSettingsFocusMemory.current, focusId = "auto-resume-android-settings")
                }
            }
        }
    }
}
