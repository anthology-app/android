package com.vysp3r.anthology.features.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.vysp3r.anthology.api.NativeApiClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Decorative, opt-in and silent. Losing hover/focus cancels the request and animation. */
@Composable
internal fun VideoStoryboard(item: MediaEntry, profile: String, api: NativeApiClient, modifier: Modifier) {
    var frame by remember(item.id) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(item.id, api.generation) {
        try {
            delay(600)
            val response = MediaRepository(api, "video").action("storyboards", JSONObject().put("mediaId", item.id))
            val board = MediaDocuments.objects(response.optJSONArray("storyboards")).minByOrNull { it.optInt("width", Int.MAX_VALUE) } ?: return@LaunchedEffect
            val width = board.getInt("width"); val height = board.getInt("height")
            val columns = board.getInt("columns"); val rows = board.getInt("rows")
            require(width in 1..1024 && height in 1..1024 && columns in 1..30 && rows in 1..30)
            val bytes = api.mediaArtwork(board.getJSONArray("urls").getString(0), "video")
            val bitmap = withContext(Dispatchers.IO) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                require(bounds.outWidth in 1..8192 && bounds.outHeight in 1..8192 && bounds.outWidth.toLong() * bounds.outHeight <= 16_777_216)
                require(bounds.outWidth >= width * columns && bounds.outHeight >= height * rows)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("Preview unavailable")
            }
            val count = minOf(board.getInt("count"), columns * rows, 100)
            if (count <= 0) return@LaunchedEffect
            var index = 0
            while (true) {
                frame = withContext(Dispatchers.Default) { Bitmap.createBitmap(bitmap, (index % columns) * width, (index / columns) * height, width, height) }
                delay(800)
                index = (index + 1) % count
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* The ordinary thumbnail remains usable. */ }
    }
    val image = frame
    if (image == null) MediaArtwork(item, profile, "video", api, false, modifier)
    else Image(image.asImageBitmap(), null, modifier, contentScale = ContentScale.Crop)
}
