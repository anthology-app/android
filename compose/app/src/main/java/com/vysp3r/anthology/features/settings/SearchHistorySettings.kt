package com.vysp3r.anthology.features.settings

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.vysp3r.anthology.local.LocalLibrary
import com.vysp3r.anthology.ui.FocusAction
import com.vysp3r.anthology.ui.RequestStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun SearchHistorySettings(profileId: String) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var preferences by remember(profileId) { mutableStateOf<Pair<Boolean, Boolean>?>(null) }
    var saving by remember(profileId) { mutableStateOf(false) }
    var confirmClear by remember(profileId) { mutableStateOf(false) }
    var status by remember(profileId) { mutableStateOf("") }
    var failed by remember(profileId) { mutableStateOf(false) }
    LaunchedEffect(profileId) {
        try {
            preferences = withContext(Dispatchers.IO) { LocalLibrary(context).use { it.searchPreferences() } }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true; status = "Search settings could not be read." }
    }
    fun update(success: String = "", change: (LocalLibrary) -> Unit) {
        if (saving) return
        saving = true
        scope.launch {
            try {
                preferences = withContext(Dispatchers.IO) {
                    LocalLibrary(context).use { library -> change(library); library.searchPreferences() }
                }
                failed = false; status = success
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { failed = true; status = "Search settings could not be saved." }
            finally { saving = false }
        }
    }
    preferences?.let { (paused, live) ->
        SettingsDestination("pause-search-history", "Pause search history", "Keep existing recent searches and stop saving new ones.",
            checked = paused, enabled = !saving) { update { it.configureSearch(paused = !paused) } }
        SettingsDestination("live-search-suggestions", "Live search suggestions", "Send partial search terms to YouTube for suggestions.",
            checked = live, enabled = !saving) { update { it.configureSearch(live = !live) } }
        FocusAction("Clear search history", { confirmClear = true }, enabled = !saving, supportingText = "Remove recent searches from Music and Videos.")
    }
    if (status.isNotEmpty()) RequestStatus(status, isError = failed)
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("Clear search history?") },
        text = { Text("Remove recent searches from Music and Videos on this device.") },
        confirmButton = {
            TextButton(onClick = {
                confirmClear = false
                update("Search history cleared.") { it.clearSearchHistory() }
            }) { Text("Clear history") }
        },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
    )
}
