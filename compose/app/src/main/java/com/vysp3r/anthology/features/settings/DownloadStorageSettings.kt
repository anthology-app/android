package com.vysp3r.anthology.features.settings

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.*
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import com.vysp3r.anthology.ManagedMediaStore
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.ui.*

@Composable
internal fun DownloadStorageSettings() {
    val context = LocalContext.current
    var maximum by remember { mutableIntStateOf(com.vysp3r.anthology.DownloadPreferences.maxVideoHeight(context)) }
    var choosingQuality by remember { mutableStateOf(false) }
    var movingRoute by remember { mutableStateOf<String?>(null) }
    SettingsDestination("download-resolution", "Maximum video download resolution", "${maximum}p · independent of playback quality") { choosingQuality = true }
    if (choosingQuality) AdaptiveActionMenu("Maximum video download resolution",
        com.vysp3r.anthology.DownloadPreferences.resolutions.map { height -> MenuAction("height-$height", "${height}p") {
            com.vysp3r.anthology.DownloadPreferences.setMaxVideoHeight(context, height); maximum = height; choosingQuality = false
        } }, { choosingQuality = false })
    DownloadDestinationSettings("music", movingRoute, { movingRoute = it })
    DownloadDestinationSettings("video", movingRoute, { movingRoute = it })
}

@Composable
private fun DownloadDestinationSettings(route: String, movingRoute: String?, onMoveChanged: (String?) -> Unit) {
    val context = LocalContext.current
    val preferences = remember(context) { NativeSecurity.prefs(context) }
    val suffix = "-$route"
    val label = if (route == "music") "Music" else "Video"
    var information by remember { mutableStateOf("") }
    var choosing by remember { mutableStateOf(false) }
    var confirmMove by remember { mutableStateOf(false) }
    var moveJob by remember { mutableStateOf<Job?>(null) }
    var cancelling by remember { mutableStateOf(false) }
    val moveProgress = remember { MutableStateFlow(0) }
    val processed by moveProgress.collectAsState()
    val scope = rememberCoroutineScope()
    val moving = movingRoute == route
    var revision by remember { mutableIntStateOf(0) }
    var storage by remember { mutableStateOf("Loading destination…") }
    DisposableEffect(preferences) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key in setOf("media-tree", "media-external", "media-tree$suffix", "media-external$suffix", "media-destination$suffix")) revision++
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    LaunchedEffect(revision) {
        storage = withContext(Dispatchers.IO) {
            val destination = com.vysp3r.anthology.DownloadPreferences.destination(preferences, route)
            val tree = destination.tree.takeIf { it.isNotBlank() }
            when {
                tree != null -> try {
                    val root = Uri.parse(tree)
                    val document = DocumentsContract.buildDocumentUriUsingTree(root, DocumentsContract.getTreeDocumentId(root))
                    val name = context.contentResolver.query(document, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null }
                    name?.let { "Folder: $it" } ?: "Selected folder · unavailable"
                } catch (_: Exception) { "Selected folder · unavailable" }
                destination.external.isNotBlank() -> "SD card app folder"
                else -> "App internal storage"
            }
        }
    }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) try {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            preferences.edit().putBoolean("media-destination$suffix", true).putString("media-tree$suffix", uri.toString()).remove("media-external$suffix").putBoolean("media-enabled", true).apply()
            information = "New media downloads will use the selected folder. Existing downloads stay where they are."
        } catch (_: Exception) { information = "Folder access was not granted. Existing downloads were retained." }
    }
    SettingsDestination("download-destination-$route", "$label download destination", storage, enabled = movingRoute == null) { choosing = true }
    SettingsDestination("move-downloads-$route", "Move existing $label downloads", "Copy and verify $label downloads at the destination above.",
        enabled = movingRoute == null) { confirmMove = true }
    if (moving) {
        RequestStatus(if (cancelling) "Cancelling $label download move…" else "Moving $label downloads · $processed processed")
        FocusAction("Cancel move", {
            cancelling = true
            moveJob?.cancel()
        }, enabled = !cancelling)
    }
    val success = information.takeIf { it.startsWith("New media downloads will use") || it == "Download move finished." || it == "No existing downloads to move." }.orEmpty()
    ActionConfirmation(success) { if (information == success) information = "" }
    if (information.isNotBlank() && success.isBlank()) RequestStatus(information)
    if (confirmMove) androidx.compose.ui.window.Dialog(onDismissRequest = { confirmMove = false },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            AppScreen("Move downloads?", { confirmMove = false }, actions = {
                AppActionBar(listOf(MenuAction("move", "Move") {
                    confirmMove = false
                    val profile = NativeSecurity.localOwner(context)?.optString("profileId") ?: return@MenuAction
                    if (movingRoute != null) return@MenuAction
                    information = ""
                    moveProgress.value = 0
                    onMoveChanged(route)
                    moveJob = scope.launch {
                        try {
                            val count = withContext(Dispatchers.IO) {
                                ManagedMediaStore(context).use { store ->
                                    store.moveDownloads(profile, { isActive }, route) { moveProgress.value = it }
                                }
                            }
                            information = if (count == 0) "No existing downloads to move." else "Download move finished."
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            information = "Move cancelled. Verified files remain usable in their current locations."
                            throw cancelled
                        }
                        catch (_: Exception) { information = "Move stopped. Verified files remain usable; other originals were retained. Stop playback and check folder access and free space before retrying." }
                        finally {
                            moveJob = null
                            cancelling = false
                            onMoveChanged(null)
                        }
                    }
                }, MenuAction("cancel", "Cancel") { confirmMove = false }))
            }) {
                Text("Destination: $storage")
                Text("Copy and verify your $label downloads, including paused downloads. Old files are removed only after verification.")
                Text("Stop playback first. Keep this screen open; cancellation retains completed work. Automatic song cache stays where it is.")
            }
        }
    }
    if (choosing) AdaptiveActionMenu("Save new $label downloads to", buildList {
        add(MenuAction("internal", "App internal storage") {
            choosing = false
            preferences.edit().putBoolean("media-enabled", true).putBoolean("media-destination$suffix", true).remove("media-tree$suffix").remove("media-external$suffix").apply()
            information = "New media downloads will use app internal storage. Existing downloads stay where they are."
        })
        context.getExternalFilesDirs(null).filterNotNull().filter {
            android.os.Environment.isExternalStorageRemovable(it) && android.os.Environment.getExternalStorageState(it) == android.os.Environment.MEDIA_MOUNTED
        }.forEachIndexed { index, file -> add(MenuAction("sd-$index", "SD card ${index + 1} · app folder") {
            choosing = false
            preferences.edit().putBoolean("media-enabled", true).putBoolean("media-destination$suffix", true).remove("media-tree$suffix").putString("media-external$suffix", file.absolutePath).apply()
            information = "New media downloads will use the SD card app folder. Existing downloads stay where they are."
        }) }
        add(MenuAction("folder", "Choose folder…") {
            choosing = false
            try { folder.launch(null) }
            catch (_: android.content.ActivityNotFoundException) { information = "No folder picker is installed. Choose app internal storage or an SD card app folder." }
        })
    }, { choosing = false })
}
