package com.vysp3r.anthology.features.media

import android.media.MediaDataSource
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.IOException

@UnstableApi
class LocalVideoSource(private val openMedia: (Uri) -> MediaDataSource, private val authorized: () -> Boolean): DataSource {
    private var source: MediaDataSource? = null
    private var position = 0L
    private var end = 0L
    private var uri: Uri? = null
    override fun addTransferListener(listener: TransferListener) = Unit
    override fun getUri() = uri
    override fun open(dataSpec: DataSpec): Long {
        if (!authorized()) throw IOException("Local access is locked")
        require(dataSpec.uri.scheme == "glasshaven-local" && dataSpec.httpMethod == DataSpec.HTTP_METHOD_GET)
        val media = openMedia(dataSpec.uri); source = media; uri = dataSpec.uri; position = dataSpec.position
        val total = media.size
        require(position in 0..total)
        end = if(dataSpec.length == C.LENGTH_UNSET.toLong()) total else minOf(total, position + dataSpec.length)
        return end - position
    }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (!authorized()) throw IOException("Local access is locked")
        if (length == 0) return 0
        if (position >= end) return C.RESULT_END_OF_INPUT
        val count = source?.readAt(position, buffer, offset, minOf(length.toLong(), end-position).toInt()) ?: throw IOException("Local media closed")
        if (count > 0) position += count
        return count
    }
    override fun close() { source?.close(); source = null; uri = null }
}
