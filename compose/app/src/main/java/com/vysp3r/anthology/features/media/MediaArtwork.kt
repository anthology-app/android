package com.vysp3r.anthology.features.media

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import com.vysp3r.anthology.security.LegacyStorageMigration
import com.vysp3r.anthology.api.NativeApiClient

internal val LocalMediaArtworkRepository = staticCompositionLocalOf<MediaArtworkRepository?> { null }

/** Rows share bounded decoded artwork, while their effects still own cancellation. */
@Composable
fun MediaArtwork(item: MediaEntry, profileId: String, surface: String, api: NativeApiClient, offline: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    val communityPicture = communityThumbnail(item, surface)
    val epoch = api.generation
    val shared = LocalMediaArtworkRepository.current
    val fallback = if (shared == null) remember(context, profileId, api, epoch, offline) {
        MediaArtworkRepository(context, profileId, api, offline)
    } else null
    if (fallback != null) DisposableEffect(fallback) { onDispose { fallback.close() } }
    val repository = shared ?: requireNotNull(fallback)
    val cacheEpoch = LegacyStorageMigration.artworkEpoch()
    val source = item.source
    val manifestKey = source.optString("manifestKey")
    var picture by remember(repository, surface, item.id, item.type, source.optString("artwork"), manifestKey, cacheEpoch) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(repository, surface, item.id, item.type, source.optString("artwork"), manifestKey, item.available, cacheEpoch) {
        try {
            repository.load(item, surface) { preview -> picture = preview.asImageBitmap() }
                ?.let { picture = it.asImageBitmap() }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Decorative artwork never blocks the underlying item/action. */ }
    }
    androidx.compose.material3.Surface(modifier.size(56.dp), shape = if (item.type in setOf("artist", "channel")) androidx.compose.foundation.shape.CircleShape else androidx.compose.material3.MaterialTheme.shapes.medium,
        color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh) {
        androidx.compose.animation.Crossfade(targetState = communityPicture?.asImageBitmap() ?: picture, label = "Artwork") { bitmap ->
        if (bitmap != null) Image(bitmap, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize())
        else androidx.compose.foundation.layout.Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) {
            androidx.compose.material3.Icon(if (item.type in setOf("artist", "channel")) androidx.compose.material.icons.Icons.Default.AccountCircle
                else if (item.type == "album") androidx.compose.material.icons.Icons.Default.Album
                else if (item.type == "playlist") androidx.compose.material.icons.Icons.Default.QueueMusic
                else if (surface == "music") androidx.compose.material.icons.Icons.Default.MusicNote
                else androidx.compose.material.icons.Icons.Default.PlayArrow, contentDescription = null,
                tint = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant)
        }
        }
    }
}
