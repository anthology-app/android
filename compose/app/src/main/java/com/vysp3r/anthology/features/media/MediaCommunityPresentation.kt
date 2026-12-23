package com.vysp3r.anthology.features.media

import com.vysp3r.anthology.MediaMemoryBudget
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.PlaybackPreferences
import com.vysp3r.anthology.PublicCommunity
import com.vysp3r.anthology.VideoBranding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlin.coroutines.coroutineContext

private data class CommunityOwner(val profile: String = "", val offline: Boolean = true,
    val titles: Boolean = false, val thumbnails: Boolean = false, val revision: Int = 0)
private val LocalCommunityOwner = staticCompositionLocalOf { CommunityOwner() }
internal val LocalBrandingLookup = staticCompositionLocalOf<(String) -> VideoBranding> { PublicCommunity::branding }
private val LocalOriginals = compositionLocalOf<MutableMap<String, Boolean>?> { null }

@Composable
internal fun originalVideoAction(item: MediaEntry): com.vysp3r.anthology.ui.MenuAction? {
    val owner = LocalCommunityOwner.current
    val originals = LocalOriginals.current ?: return null
    if (owner.offline || !(owner.titles || owner.thumbnails) || !item.playable || item.source.has("manifestKey")) return null
    val original = originals[item.id] == true
    return com.vysp3r.anthology.ui.MenuAction("original", if (original) "Use DeArrow" else "Show original") {
        if (original) originals.remove(item.id) else originals[item.id] = true
    }
}

private val communityImages = ArtworkMemoryCache<Bitmap>()
internal fun clearCommunityPresentationCaches() {
    PublicCommunity.clearBranding()
    synchronized(communityImages) { communityImages.clear() }
}

/** Presentation-only overrides. Canonical items, playback queues, backups and sync keep provider metadata. */
@Composable
internal fun CommunityPresentation(profile: String, offline: Boolean, content: @Composable () -> Unit) {
    val app = LocalContext.current.applicationContext
    var revision by remember(profile) { mutableIntStateOf(0) }
    DisposableEffect(app, profile) {
        synchronized(communityImages) { communityImages.resize(MediaMemoryBudget.forDevice(app).artworkBytes) }
        val prefs = NativeSecurity.prefs(app)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key in setOf("dearrow-titles-$profile", "dearrow-thumbnails-$profile")) {
                PublicCommunity.clearBranding()
                synchronized(communityImages) { communityImages.clear() }
                revision++
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
            synchronized(communityImages) { communityImages.clear() }
        }
    }
    val owner = CommunityOwner(profile, offline, PlaybackPreferences.dearrowTitles(app, profile),
        PlaybackPreferences.dearrowThumbnails(app, profile), revision)
    val originals = remember(profile, revision) { mutableStateMapOf<String, Boolean>() }
    CompositionLocalProvider(LocalCommunityOwner provides owner, LocalOriginals provides originals, content = content)
}

@Composable
internal fun rememberCommunityBranding(item: MediaEntry, surface: String = "video"): VideoBranding {
    val app = LocalContext.current.applicationContext
    val owner = LocalCommunityOwner.current
    val lookup = LocalBrandingLookup.current
    val eligible = surface == "video" && LocalOriginals.current?.get(item.id) != true && !item.source.has("manifestKey") && item.playable && item.id.matches(Regex("[A-Za-z0-9_-]{11}")) &&
        owner.profile.isNotBlank() && !owner.offline && (owner.titles || owner.thumbnails)
    fun active() = eligible && NativeSecurity.localOwner(app)?.optString("profileId") == owner.profile &&
        (PlaybackPreferences.dearrowTitles(app, owner.profile) || PlaybackPreferences.dearrowThumbnails(app, owner.profile))
    var branding by remember(item.id, surface, owner, eligible) {
        mutableStateOf(if (active()) PublicCommunity.cachedBranding(item.id) ?: VideoBranding() else VideoBranding())
    }
    LaunchedEffect(item.id, surface, owner, eligible) {
        if (!active()) return@LaunchedEffect
        try {
            if (PublicCommunity.cachedBranding(item.id) == null) delay(120)
            if (!active()) return@LaunchedEffect
            val result = runInterruptible(Dispatchers.IO) { lookup(item.id) }
            if (active()) branding = result
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* The original title/thumbnail stays usable when community services fail. */ }
    }
    return branding
}

@Composable
internal fun communityTitle(item: MediaEntry, surface: String = "video"): String {
    val owner = LocalCommunityOwner.current
    val branding = rememberCommunityBranding(item, surface)
    return if (owner.titles) branding.title ?: item.title else item.title
}

/** Community images have their own exact allowlist and bounded memory cache, never the library artwork store. */
@Composable
internal fun communityThumbnail(item: MediaEntry, surface: String): Bitmap? {
    val app = LocalContext.current.applicationContext
    val owner = LocalCommunityOwner.current
    val branding = rememberCommunityBranding(item, surface)
    val address = branding.thumbnailUrl(item.id).takeIf { owner.thumbnails }
    val key = "${owner.profile}:$address"
    fun active() = address != null && !owner.offline && NativeSecurity.localOwner(app)?.optString("profileId") == owner.profile &&
        PlaybackPreferences.dearrowThumbnails(app, owner.profile)
    var picture by remember(key, owner) {
        mutableStateOf(if (active()) synchronized(communityImages) { communityImages.get(key) } else null)
    }
    LaunchedEffect(key, owner) {
        if (!active() || picture != null) return@LaunchedEffect
        try {
            val bitmap = runInterruptible(Dispatchers.IO) {
                if (!active()) return@runInterruptible null
                val bytes = PublicCommunity.thumbnailBytes(requireNotNull(address))
                try {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    require(bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096 && bounds.outWidth.toLong() * bounds.outHeight <= 16_777_216)
                    val options = BitmapFactory.Options().apply {
                        inSampleSize = 1
                        while (bounds.outWidth / inSampleSize > 256 || bounds.outHeight / inSampleSize > 256) inSampleSize *= 2
                    }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                } finally { bytes.fill(0) }
            }
            coroutineContext.ensureActive()
            if (active() && bitmap != null) {
                synchronized(communityImages) { communityImages.put(key, bitmap, bitmap.allocationByteCount.toLong()) }
                picture = bitmap
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Failed overrides leave the original provider artwork on screen. */ }
    }
    return picture
}
