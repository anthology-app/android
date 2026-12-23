package com.vysp3r.anthology.features.media

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.vysp3r.anthology.ui.*
import org.json.JSONObject

internal data class PlaylistRemoval(val playlist: String, val entry: String, val media: String,
    val title: String, val previous: String, val next: String) {
    fun fields() = JSONObject().put("playlistId",playlist).put("entryId",entry).put("subjectId",media)
        .put("previous",previous).put("next",next)

    companion object {
        fun stage(playlist: MediaEntry, entries: List<MediaEntry>, item: MediaEntry): PlaylistRemoval? {
            val entry = item.source.optString("entryId").takeIf { it.isNotBlank() } ?: return null
            val index = entries.indexOfFirst { it.occurrenceIdentity == entry }
            if (index < 0) return null
            fun anchor(i: Int) = entries.getOrNull(i)?.occurrenceIdentity.orEmpty()
            return PlaylistRemoval(playlist.id,entry,item.id,item.title,anchor(index-1),anchor(index+1))
        }
    }
}

@Composable
internal fun PlaylistRemovalDialog(pending: PlaylistRemoval, resolve: (undo: Boolean) -> Unit) {
    val memory = rememberFocusMemory("remove-${pending.entry}")
    Dialog(onDismissRequest = { resolve(true) }) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp),verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Removed from playlist", style = MaterialTheme.typography.titleMedium)
                Text(pending.title,maxLines = 1,overflow = TextOverflow.Ellipsis)
                FocusAction("Undo", { resolve(true) },memory = memory)
                FocusAction("Done", { resolve(false) },memory = memory)
            }
        }
        RestoreDirectionalFocus(memory,"Undo",pending.entry)
    }
}
