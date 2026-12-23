package com.vysp3r.anthology.state

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.webkit.CookieManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.PlaylistDownloads
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.security.LegacyStorageMigration
import com.vysp3r.anthology.security.MediaPreferencesMigration
import com.vysp3r.anthology.security.OfflineContent
import com.vysp3r.anthology.security.OfflineSnapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/** Stable device library identity; the legacy fields permit reading older saved metadata. */
data class Profile(val id: String, val username: String, val role: String, val mustChangePin: Boolean,
    val twoFactorEnabled: Boolean, val weekStart: Int = 0, val dateFormat: String = "dmy",
    val clock24: Boolean = true, val mustSetupMfa: Boolean = false) {
    val requiresSetup: Boolean get() = false
}
data class SessionState(
    val restoring: Boolean = true,
    val busy: Boolean = false,
    val profile: Profile? = null,
    val error: String? = null,
    val offlineReadOnly: Boolean = false,
    val networkAvailable: Boolean = true,
    val reconnecting: Boolean = false,
    val sessionNeedsSignIn: Boolean = false,
    val connectionIssue: String? = null,
    val signInRequested: Boolean = false,
    val reconnection: Int = 0,
    val mediaMigrating: Boolean = false,
    val mediaMigrationError: String? = null,
)

/** Opens device-owned storage without credentials, server registration or session refresh. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SessionModel(application: Application) : AndroidViewModel(application) {
    val api = NativeApiClient(application)
    private val mutable = MutableStateFlow(SessionState())
    val state = mutable.asStateFlow()
    private var work: Job? = null
    private var mediaMigrationJob: Job? = null
    private var mediaMigrationSerial = 0L
    private var boundPlatformOwner: String? = null
    private var storageReady = false
    private val platformListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, name ->
        if (name == null || name in setOf("local-owner", "local-revoked", "grant")) checkPlatformOwner()
    }

    init {
        NativeSecurity.prefs(application).registerOnSharedPreferenceChangeListener(platformListener)
        restore()
    }

    /** Keep playback from reading records after an explicit local storage reset. */
    private fun checkPlatformOwner() {
        val expected = boundPlatformOwner ?: return
        if (NativeSecurity.localOwner(getApplication())?.optString("profileId") == expected) return
        boundPlatformOwner = null
        work?.cancel()
        mediaMigrationSerial++
        mediaMigrationJob?.cancel()
        api.invalidateSession(clearCookie = true)
        com.vysp3r.anthology.features.media.NativeMusicCoordinator.detach()
        com.vysp3r.anthology.features.media.NativeVideoSession.stop()
        com.vysp3r.anthology.MusicPlaybackService.instance?.stopPlayback()
        PlaylistDownloads.cancel(getApplication())
        mutable.value = SessionState(restoring = false,
            error = "Device library access changed. Reopen your local library to continue.",
            networkAvailable = OfflineContent.connected(getApplication()))
    }

    fun restore() = restoreSession(true)
    fun refreshSettingsSession() = restoreSession(false)

    private fun restoreSession(showLoading: Boolean) {
        work?.cancel()
        work = viewModelScope.launch {
            if (showLoading) mutable.value = mutable.value.copy(restoring = true, error = null)
            try {
                // The migration document is bundled and network-disabled. Retain original records.
                if (!storageReady) {
                    LegacyStorageMigration(getApplication()).use { it.importExisting() }
                    storageReady = true
                }
                val owner = withContext(Dispatchers.IO) { NativeSecurity.ensureLocal(getApplication()) }
                val id = owner.getString("profileId")
                var migrationWarning: String? = null
                withContext(Dispatchers.IO) {
                    val oldProfile = runCatching {
                        OfflineSnapshots(getApplication()).use { it.read(id, "profile") }
                    }.getOrNull()
                    try { MediaPreferencesMigration.migrate(getApplication(), id, oldProfile) }
                    catch (_: Exception) { migrationWarning = "Some old preferences could not be imported. Original data was retained." }
                }
                clearRetiredCookies()
                boundPlatformOwner = id
                api.setOperationProfile(id)
                mutable.value = SessionState(restoring = false,
                    profile = Profile(id, "Your library", "local", false, false),
                    error = migrationWarning,
                    networkAvailable = OfflineContent.connected(getApplication()),
                    reconnection = mutable.value.reconnection)
                com.vysp3r.anthology.sync.SyncScheduler.reconcile(getApplication())
                PlaylistDownloads.schedule(getApplication())
                com.vysp3r.anthology.MediaDownloadJobs.schedule(getApplication())
                startMediaMigration(id)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                mutable.value = mutable.value.copy(restoring = false, busy = false,
                    networkAvailable = OfflineContent.connected(getApplication()),
                    error = "Your local library could not be opened. Retry when device storage is available; original data was retained.")
            }
        }
    }

    /** Cookie removal leaves the imported IndexedDB/localStorage records untouched. */
    private suspend fun clearRetiredCookies() {
        val preferences = NativeSecurity.prefs(getApplication())
        if (preferences.getBoolean("local-client-cookies-cleared-v1", false)) return
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine<Unit> { continuation ->
                CookieManager.getInstance().removeAllCookies {
                    if (continuation.isActive) continuation.resume(Unit)
                }
            }
        }
        withContext(Dispatchers.IO) {
            CookieManager.getInstance().flush()
            check(preferences.edit().putBoolean("local-client-cookies-cleared-v1", true).commit())
        }
    }

    /** Connectivity only affects public-provider access; the library remains writable offline. */
    suspend fun reconnectWhileForeground() {
        val manager = getApplication<Application>().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        callbackFlow {
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { trySend(Unit) }
                override fun onLost(network: Network) { trySend(Unit) }
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { trySend(Unit) }
            }
            var registered = false
            try { manager.registerDefaultNetworkCallback(callback); registered = true }
            catch (_: Exception) { /* Initial state still allows all local operations. */ }
            trySend(Unit)
            awaitClose { if (registered) runCatching { manager.unregisterNetworkCallback(callback) } }
        }.collect {
            val connected = OfflineContent.connected(getApplication())
            val previous = mutable.value
            mutable.value = previous.copy(networkAvailable = connected,
                reconnection = previous.reconnection + if (connected && !previous.networkAvailable) 1 else 0)
        }
    }

    fun onResume() {
        checkPlatformOwner()
        if (mutable.value.profile != null) com.vysp3r.anthology.sync.SyncScheduler.reconcile(getApplication())
        mutable.value = mutable.value.copy(networkAvailable = OfflineContent.connected(getApplication()))
    }

    /** Retained entry point for the older storage UI: local mode has no read-only session. */
    fun openOffline() = restore()
    fun retryMediaMigration() { mutable.value.profile?.let { startMediaMigration(it.id) } }

    private fun startMediaMigration(profileId: String) {
        if (NativeSecurity.localOwner(getApplication())?.optString("profileId") != profileId) return
        mediaMigrationJob?.cancel()
        val serial = ++mediaMigrationSerial
        val ticket = api.generation
        mediaMigrationJob = viewModelScope.launch {
            mutable.value = mutable.value.copy(mediaMigrating = true, mediaMigrationError = null)
            try {
                com.vysp3r.anthology.security.LegacyMediaMigration(getApplication()).migrate(profileId) {
                    ticket == api.generation && serial == mediaMigrationSerial
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (ticket == api.generation && serial == mediaMigrationSerial)
                    mutable.value = mutable.value.copy(mediaMigrationError = "Some existing downloads could not be migrated. Originals were retained; retry when storage is available.")
            } finally {
                if (ticket == api.generation && serial == mediaMigrationSerial)
                    mutable.value = mutable.value.copy(mediaMigrating = false)
            }
        }
    }

    override fun onCleared() {
        NativeSecurity.prefs(getApplication()).unregisterOnSharedPreferenceChangeListener(platformListener)
        api.invalidateSession()
        super.onCleared()
    }
}
