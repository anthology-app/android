package com.vysp3r.anthology.features.media

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.vysp3r.anthology.ManagedMediaStore
import com.vysp3r.anthology.PlaylistDownloads
import org.json.JSONObject

private data class LikedDownloadState(val enabled: Boolean, val status: String, val saved: Int?, val total: Int?, val progress: String)

/** Selection and jobs belong to the existing profile/device-bound download worker. */
@Composable
internal fun LikedMusicDownloads(profileId: String, deviceId: String, busy: Boolean, songs: List<MediaEntry>?, onChanged: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val songIds = remember(songs) { songs?.map { it.id }?.toSet() }
    val currentIds by rememberUpdatedState(songIds)
    val counts = remember(profileId, deviceId) { DownloadCountCache() }
    val downloads = remember(profileId, deviceId) { MediaDownloads(context, profileId, deviceId, "music") }
    var state by remember(profileId, deviceId) { mutableStateOf<LikedDownloadState?>(null) }
    var updating by remember { mutableStateOf(false) }
    var confirmRemoval by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    suspend fun operation(action: String): LikedDownloadState = withContext(Dispatchers.IO) {
        val response = PlaylistDownloads.operation(context, JSONObject().put("action", action).put("deviceId", deviceId)
            .put("descriptor", JSONObject().put("kind", "liked").put("id", "liked").put("title", "Liked songs")), profileId)
        val selected = MediaDocuments.objects(response.optJSONArray("selections"))
            .firstOrNull { it.optString("kind") == "liked" && it.optString("id") == "liked" }
        val ids = currentIds
        val saved = if (selected != null && ids != null) {
            val storageRevision = ManagedMediaStore.revision()
            counts.get(storageRevision, ids) ?: downloads.list().filter { it.available && it.id in ids }.distinctBy { it.id }.size.also {
                counts.put(storageRevision, ids, it)
            }
        } else null
        LikedDownloadState(selected != null, selected?.optString("status").orEmpty(), saved, ids?.size, selected?.let(::playlistProgress).orEmpty())
    }
    LaunchedEffect(profileId, deviceId, lifecycle, revision, songIds) {
        lifecycle.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                if (!updating) {
                    val readRevision = revision
                    try {
                        val refreshed = operation("list")
                        if (!updating && revision == readRevision) { state = refreshed; failure = false }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { if (!updating && revision == readRevision) failure = true }
                }
                delay(likedDownloadPollMillis(state?.status, failure))
            }
        }
    }
    fun update(action: String) {
        if (updating || busy) return
        updating = true
        revision++ // Ignore any status read started before this operation.
        scope.launch {
            try { state = operation(action); failure = false; onChanged() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { failure = true; state = null }
            finally { updating = false; revision++ }
        }
    }
    val selected = state?.enabled == true
    val label = when {
        updating -> "Updating downloads…"
        failure -> "Retry downloads"
        state == null -> "Loading downloads…"
        !selected -> "Download"
        state?.status in setOf("partial", "retrying", "limit-reached") -> state?.progress.orEmpty()
        state?.status == "waiting-unmetered" -> "Waiting for Wi-Fi"
        state?.status in setOf("queued", "syncing") -> "Downloading"
        state?.status in setOf("paused", "unavailable", "partial") -> "Auto-download paused"
        state?.status == "removing" -> "Removing downloads…"
        else -> "Auto-download on"
    }
    TextButton(enabled = !busy && !updating && (state != null || failure), onClick = {
        when {
            failure -> { failure = false; state = null; revision++ }
            selected -> confirmRemoval = true
            else -> update("enable")
        }
    }, modifier = Modifier.heightIn(min = 48.dp).semantics {
        stateDescription = when {
            state == null || failure -> "Download status unavailable"
            selected -> "Liked songs are kept downloaded on unmetered Wi-Fi"
            else -> "Automatic downloads are off"
        }
    }) {
        Icon(if (selected) Icons.Default.Check else Icons.Default.Download, null, Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Column {
            Text(label)
            if (selected && state?.saved != null && state?.total != null)
                Text("${state?.saved} of ${state?.total} saved", style = MaterialTheme.typography.labelSmall)
        }
    }
    if (selected && !failure && state?.status !in setOf("queued", "syncing", "removing") &&
        (state?.status in setOf("paused", "unavailable", "partial") || (state?.saved ?: 0) < (state?.total ?: 0)))
        TextButton(enabled = !busy && !updating, onClick = { update("retry") }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text("Retry downloads")
        }
    if (confirmRemoval) AlertDialog(onDismissRequest = { confirmRemoval = false },
        title = { Text("Stop downloading Liked songs?") },
        text = { Text("Turn off automatic downloads and remove copies saved only by this selection. Manually downloaded songs and songs kept by another playlist remain.") },
        confirmButton = { TextButton(enabled = !busy && !updating, onClick = {
            confirmRemoval = false; update("remove")
        }) { Text("Stop and remove") } },
        dismissButton = { TextButton(onClick = { confirmRemoval = false }) { Text("Cancel") } })
}


internal fun playlistProgress(plan: JSONObject): String = buildList {
    add(when (plan.optString("status")) {
        "ready" -> "Ready"
        "partial" -> "Partial"
        "retrying" -> "Retry pending"
        "limit-reached" -> "Over 5,000 entries"
        "waiting-unmetered" -> "Waiting for Wi-Fi"
        "queued" -> "Queued"
        "syncing" -> "Downloading"
        "removing" -> "Removing"
        "paused" -> "Paused"
        else -> "Unavailable"
    })
    if (plan.optInt("eligible") > 0) add("${plan.optInt("verified")} of ${plan.optInt("eligible")} verified")
    if (plan.optInt("failed") > 0) add("${plan.optInt("failed")} failed")
    if (plan.optInt("unavailable") > 0) add("${plan.optInt("unavailable")} unavailable")
}.joinToString(" · ")
