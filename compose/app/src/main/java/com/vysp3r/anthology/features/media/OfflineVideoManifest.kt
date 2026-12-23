package com.vysp3r.anthology.features.media

import android.media.MediaDataSource
import org.json.JSONObject

object OfflineVideoManifest {
    private fun xml(value: String) = value.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")
    fun bytes(pair: JSONObject): ByteArray {
        val duration = pair.optJSONObject("metadata")?.optDouble("durationSeconds", 86400.0) ?: 86400.0
        require(duration.isFinite() && duration > 0 && duration <= 86400)
        val mediaId = pair.getString("mediaId")
        require(mediaId.matches(Regex("[A-Za-z0-9_-]{11}")))
        fun representation(kind: String): String {
            val component = pair.getJSONObject(kind)
            val length = component.getLong("expectedBytes")
            fun range(name: String): String {
                val value = component.getJSONObject(name); val start = value.getLong("start"); val end = value.getLong("end")
                require(start >= 0 && end >= start && end < length)
                return "$start-$end"
            }
            val mime = component.getString("mimeType").substringBefore(';')
            require(mime in setOf("video/mp4", "audio/mp4", "video/webm", "audio/webm"))
            return "<AdaptationSet contentType=\"$kind\" mimeType=\"$mime\" segmentAlignment=\"true\"><Representation id=\"${xml(component.getString("formatId"))}\" bandwidth=\"1\" codecs=\"${xml(component.optString("codecs"))}\"><BaseURL>glasshaven-local://video/$mediaId/$kind</BaseURL><SegmentBase indexRange=\"${range("indexRange")}\"><Initialization range=\"${range("initRange")}\"/></SegmentBase></Representation></AdaptationSet>"
        }
        return ("<?xml version=\"1.0\"?><MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\" type=\"static\" profiles=\"urn:mpeg:dash:profile:full:2011\" mediaPresentationDuration=\"PT${duration}S\"><Period>" + representation("audio") + representation("video") + "</Period></MPD>").toByteArray(Charsets.UTF_8)
    }
    fun source(bytes: ByteArray) = object: MediaDataSource() {
        private var closed = false
        override fun getSize() = bytes.size.toLong()
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            require(position >= 0 && offset >= 0 && size >= 0 && offset <= buffer.size - size)
            if (closed || position >= bytes.size) return -1
            val count = minOf(size, bytes.size - position.toInt())
            bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
            return count
        }
        override fun close() { closed = true }
    }
}
