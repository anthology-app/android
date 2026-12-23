package com.vysp3r.anthology.features.settings

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.vysp3r.anthology.MediaCachePreferences
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.local.LocalLibrary
import com.vysp3r.anthology.ui.AdaptiveActionMenu
import com.vysp3r.anthology.ui.MenuAction
import com.vysp3r.anthology.ui.RequestStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Cache maintenance stays off the main thread and never removes library records or media downloads. */
@Composable
internal fun MediaCacheSettings() {
    val context = LocalContext.current.applicationContext
    val owner = NativeSecurity.localOwner(context)?.optString("profileId").orEmpty()
    val scope = rememberCoroutineScope()
    var artwork by remember(owner) { mutableIntStateOf(MediaCachePreferences.artworkLimit(context)) }
    var metadata by remember(owner) { mutableIntStateOf(MediaCachePreferences.metadataLimit(context)) }
    var buffer by remember(owner) { mutableIntStateOf(MediaCachePreferences.videoBufferSeconds(context)) }
    var choosing by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    fun current() = owner.isNotBlank() && NativeSecurity.localOwner(context)?.optString("profileId") == owner
    fun operation(message: String, action: suspend () -> Unit) {
        if (busy || !current()) return
        busy = true; status = null
        scope.launch {
            try { action(); if (current()) { status = message; failed = false } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (current()) { status = "Cache settings could not be updated. Check device storage and try again."; failed = true } }
            finally { busy = false }
        }
    }
    SettingsDestination("artwork-cache-count", "Maximum cached images", if (artwork == 0) "Browsing thumbnail cache off" else "$artwork public browsing thumbnails", enabled = !busy && current()) { choosing = "artwork" }
    SettingsHint("Saved offline Music artwork is managed separately in Downloads & storage.")
    SettingsDestination("metadata-cache-count", "Metadata cache entries", "$metadata browsing entries · saved library items stay available", enabled = !busy && current()) { choosing = "metadata" }
    SettingsDestination("video-read-ahead", "Video read-ahead", if (buffer == 300) "Up to 5 minutes" else "Up to $buffer seconds", enabled = !busy && current()) { choosing = "buffer" }
    SettingsHint("Recorded video uses up to 256 MiB of temporary disk space and a 32 MiB sample target for read-ahead. Duration is constrained by these byte limits. Changes apply to the next player session. Live streams bypass the disk cache.")
    SettingsDestination("clear-artwork-cache", "Clear browsing thumbnails", "Remove temporary thumbnails used while browsing. Offline Music covers are kept.", enabled = !busy && current()) {
        operation("Browsing thumbnails cleared.") { OfflineStorage(context, owner).clearBrowsingArtwork() }
    }
    SettingsDestination("clear-metadata-cache", "Clear metadata cache", "Remove browsing snapshots and cached suggestions. Playlists, follows, likes, history and downloads are kept.", enabled = !busy && current()) {
        operation("Metadata cache cleared.") {
            withContext(Dispatchers.IO) { check(current()); LocalLibrary(context).use { it.clearMetadataCache() } }
        }
    }
    if (busy) SettingsHint("Updating cache…")
    status?.let { RequestStatus(it, isError = failed) }
    choosing?.let { kind ->
        val values = when (kind) {
            "artwork" -> (listOf(0, 64, 128, 256, 512, 1024, 2048, 5000, 10000) + artwork).distinct().sorted()
            "metadata" -> (listOf(128, 256, 512, 1024, 2048, 4096, 8192) + metadata).distinct().sorted()
            else -> listOf(20, 60, 300)
        }
        AdaptiveActionMenu(when (kind) { "artwork" -> "Maximum cached images"; "metadata" -> "Metadata cache entries"; else -> "Video read-ahead" },
            values.map { value -> MenuAction(value.toString(), when { kind != "buffer" && value == 0 -> "Off"; kind == "buffer" && value == 300 -> "5 minutes"; kind == "buffer" -> "$value seconds"; else -> value.toString() },
                selected = value == when (kind) { "artwork" -> artwork; "metadata" -> metadata; else -> buffer }) {
                choosing = null
                operation("Cache settings updated.") {
                    when (kind) {
                        "artwork" -> {
                            check(current()); MediaCachePreferences.setArtworkLimit(context, value); artwork = value
                            withContext(Dispatchers.IO) { check(current()); NativeApiClient.trimArtworkCache(context, value) }
                        }
                        "metadata" -> {
                            check(current()); MediaCachePreferences.setMetadataLimit(context, value); metadata = value
                            withContext(Dispatchers.IO) { check(current()); LocalLibrary(context).use { it.trimMetadataCache(value) } }
                        }
                        else -> { check(current()); MediaCachePreferences.setVideoBufferSeconds(context, value); buffer = value }
                    }
                }
            } }, { choosing = null })
    }
}
