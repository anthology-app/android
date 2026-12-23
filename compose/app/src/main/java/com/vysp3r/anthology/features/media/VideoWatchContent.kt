package com.vysp3r.anthology.features.media

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.ui.FocusAction
import com.vysp3r.anthology.ui.RequestStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.NumberFormat

private data class WatchComment(val id: String, val text: String, val author: String, val details: String) {
    companion object {
        fun parse(value: JSONObject, number: NumberFormat): WatchComment? {
            val id = value.optString("id").takeIf { it.isNotBlank() } ?: return null
            val text = value.optString("text").takeIf { it.isNotBlank() } ?: return null
            val details = buildList {
                value.optString("date").takeIf { it.isNotBlank() }?.let(::add)
                val likes = value.optInt("likes", -1)
                if (likes >= 0) add("${number.format(likes)} ${if (likes == 1) "like" else "likes"}")
                if (value.optBoolean("pinned")) add("Pinned")
                if (value.optBoolean("creator")) add("Creator")
            }.joinToString(" · ")
            return WatchComment(id, text, value.optString("author").ifBlank { "YouTube viewer" }, details)
        }
    }
}

private data class CommentRequest(val cursor: String)
private data class CommentFailure(val message: String, val retryCursor: String)
private const val MAX_COMMENTS = 500

@Composable
internal fun VideoCommentsSection(profileId: String, mediaId: String, api: NativeApiClient) {
    val generation = api.generation
    var expanded by remember(profileId, mediaId, api, generation) { mutableStateOf(false) }
    var comments by remember(profileId, mediaId, api, generation) { mutableStateOf(emptyList<WatchComment>()) }
    var disabled by remember(profileId, mediaId, api, generation) { mutableStateOf(false) }
    var cursor by remember(profileId, mediaId, api, generation) { mutableStateOf("") }
    var request by remember(profileId, mediaId, api, generation) { mutableStateOf<CommentRequest?>(CommentRequest("")) }
    var failure by remember(profileId, mediaId, api, generation) { mutableStateOf<CommentFailure?>(null) }
    FocusAction(if (expanded) "Hide top comments" else "Top comments", onClick = { expanded = !expanded },
        trailingContent = { Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, null) })

    LaunchedEffect(expanded, request, profileId, mediaId, api, generation) {
        val current = request ?: return@LaunchedEffect
        if (!expanded) return@LaunchedEffect
        failure = null
        try {
            val page = api.post("video", JSONObject().put("action", "top-comments").put("mediaId", mediaId).put("continuation", current.cursor))
            if (page.optBoolean("expired")) {
                failure = CommentFailure("This comments page expired.", "")
            } else {
                val incoming = withContext(Dispatchers.Default) {
                    val number = NumberFormat.getIntegerInstance()
                    MediaDocuments.objects(page.optJSONArray("comments")).mapNotNull { WatchComment.parse(it, number) }
                }
                disabled = page.optBoolean("disabled")
                comments = (if (current.cursor.isBlank()) incoming else comments + incoming).distinctBy { it.id }.take(MAX_COMMENTS)
                cursor = page.optString("continuation").takeIf { it != current.cursor }.orEmpty()
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            failure = CommentFailure(if (current.cursor.isBlank()) "Could not load comments." else "Could not load more comments.", current.cursor)
        }
        request = null
    }

    if (!expanded) return
    if (comments.isNotEmpty()) LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
        items(comments, key = { it.id }) { WatchCommentRow(it) }
    }
    val problem = failure
    when {
        request != null -> RequestStatus(if (comments.isEmpty()) "Loading comments…" else "Loading more comments…")
        problem != null -> {
            RequestStatus(problem.message, isError = true)
            FocusAction(if (problem.retryCursor.isBlank() && comments.isNotEmpty()) "Reload comments" else "Retry comments",
                onClick = { request = CommentRequest(problem.retryCursor) })
        }
        disabled -> Text("Comments are unavailable for this video.")
        comments.isEmpty() -> Text("No comments.")
    }
    if (request == null && problem == null && cursor.isNotBlank() && comments.size < MAX_COMMENTS) {
        FocusAction("Load more comments", onClick = { request = CommentRequest(cursor) })
    }
}

@Composable
private fun WatchCommentRow(comment: WatchComment) {
    var expanded by remember(comment.id) { mutableStateOf(false) }
    var overflow by remember(comment.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(comment.author, style = MaterialTheme.typography.titleSmall)
        if (comment.details.isNotBlank()) Text(comment.details, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        SelectionContainer {
            Text(comment.text, style = MaterialTheme.typography.bodyMedium,
                maxLines = if (expanded) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (!expanded) overflow = it.hasVisualOverflow })
        }
        if (overflow || expanded) TextButton(onClick = { expanded = !expanded }) {
            Text(if (expanded) "Show less" else "Show full comment")
        }
    }
}
