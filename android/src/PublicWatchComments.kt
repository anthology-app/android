package com.vysp3r.anthology

import androidx.core.text.HtmlCompat
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.comments.CommentsInfo
import org.schabi.newpipe.extractor.comments.CommentsInfoItem
import org.schabi.newpipe.extractor.stream.Description
import java.io.IOException
import java.util.UUID

/** Read-only comment pages. Continuations are scoped to one video and kept in memory. */
internal object PublicWatchComments {
    private data class Cursor(val mediaId: String, val page: Page, val createdAt: Long)
    private val cursors = object : LinkedHashMap<String, Cursor>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Cursor>?): Boolean = size > 32
    }

    fun page(mediaId: String, token: String): JSONObject {
        require(mediaId.matches(Regex("[A-Za-z0-9_-]{11}")))
        val address = "https://www.youtube.com/watch?v=$mediaId"
        if (token.isBlank()) {
            val first = CommentsInfo.getInfo(ServiceList.YouTube, address)
            if (first.isCommentsDisabled) return JSONObject().put("comments", JSONArray()).put("disabled", true)
            return response(mediaId, first.relatedItems, first.nextPage, first.errors)
        }

        val cursor = synchronized(cursors) { cursors[token] }
        if (cursor == null || cursor.mediaId != mediaId || System.currentTimeMillis() - cursor.createdAt > 10 * 60_000) {
            return JSONObject().put("expired", true)
        }
        val page = CommentsInfo.getMoreItems(ServiceList.YouTube, address, cursor.page)
        val next = page.nextPage?.takeUnless { it.sameContinuation(cursor.page) }
        return response(mediaId, page.items, next, page.errors)
    }

    private fun response(mediaId: String, comments: List<CommentsInfoItem>, next: Page?, errors: List<Throwable>): JSONObject {
        val rows = comments.asSequence().take(100).mapNotNull(::comment).distinctBy { it.getString("id") }.toList()
        if (rows.isEmpty() && errors.isNotEmpty()) throw IOException("Comments could not be loaded")
        val continuation = if (next != null && Page.isValid(next)) UUID.randomUUID().toString().also {
            synchronized(cursors) { cursors[it] = Cursor(mediaId, next, System.currentTimeMillis()) }
        } else ""
        return JSONObject().put("comments", JSONArray(rows)).put("continuation", continuation)
    }

    private fun comment(item: CommentsInfoItem): JSONObject? {
        val id = item.commentId?.takeIf { it.isNotBlank() && it.length <= 256 } ?: return null
        val description = item.commentText ?: return null
        val raw = description.content.orEmpty().take(16_000)
        val text = if (description.type == Description.Type.HTML) HtmlCompat.fromHtml(raw, HtmlCompat.FROM_HTML_MODE_COMPACT).toString() else raw
        if (text.isBlank()) return null
        return JSONObject().put("id", id).put("text", text.trim().take(8_000))
            .put("author", item.uploaderName.orEmpty().take(160))
            .put("date", item.textualUploadDate.orEmpty().take(120))
            .put("likes", item.likeCount).put("pinned", item.isPinned).put("creator", item.isChannelOwner)
    }

    private fun Page.sameContinuation(previous: Page): Boolean =
        url == previous.url && id == previous.id && ids == previous.ids && body.contentEquals(previous.body)
}
