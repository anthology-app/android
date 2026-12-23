package com.vysp3r.anthology.features.settings

import androidx.compose.runtime.*
import androidx.core.content.edit
import androidx.compose.ui.platform.LocalContext
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.PlaybackPreferences
import com.vysp3r.anthology.SponsorMode
import com.vysp3r.anthology.MusicPlaybackService
import com.vysp3r.anthology.MusicVolumeNormalization
import com.vysp3r.anthology.features.media.NativeMusicCoordinator
import com.vysp3r.anthology.security.MediaPreferencesMigration
import com.vysp3r.anthology.ui.*

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun configurePlaybackMemory(context: android.content.Context, owner: String, item: Boolean, queue: Boolean) {
    require(owner.isNotBlank() && NativeSecurity.localOwner(context)?.optString("profileId") == owner)
    val activeMusic = MusicPlaybackService.instance?.snapshot()?.takeIf { it.optString("profileId") == owner && (it.optJSONArray("items")?.length() ?: 0) > 0 }
    val music = activeMusic?.let { snapshot -> org.json.JSONObject(snapshot.toString()).put("items", org.json.JSONArray(
        com.vysp3r.anthology.features.media.MediaDocuments.objects(snapshot.optJSONArray("items")).map { entry -> org.json.JSONObject(entry.toString()).put("type", "song") })) }
        ?: MediaPreferencesMigration.savedQueue(context, owner, "music")
    val video = com.vysp3r.anthology.features.media.NativeVideoSession.memorySnapshot(owner)
        ?: MediaPreferencesMigration.savedQueue(context, owner, "video")
    val prefs = NativeSecurity.prefs(context)
    prefs.edit().putBoolean("remember-item-$owner", item).putBoolean("remember-queue-$owner", queue).apply {
        if (!item && !queue) remove("compose-music-session:$owner").remove("compose-video-session:$owner")
    }.apply()
    if (item || queue) for ((surface, snapshot) in listOf("music" to music, "video" to video)) {
        if (snapshot != null) MediaPreferencesMigration.saveQueue(context, owner, surface, snapshot)
    }
}

@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
fun PlaybackPreferenceSettings(onCarSetup: () -> Unit) {
    val context = LocalContext.current
    val owner = NativeSecurity.localOwner(context)?.optString("profileId").orEmpty()
    var revision by remember(owner) { mutableIntStateOf(0) }
    var speedMenu by remember { mutableStateOf(false) }
    var preloadMenu by remember { mutableStateOf(false) }
    var sponsorMenu by remember { mutableStateOf(false) }
    fun boolean(key: String, enabled: Boolean) {
        if (owner.isNotBlank() && NativeSecurity.localOwner(context)?.optString("profileId") == owner) {
            NativeSecurity.prefs(context).edit().putBoolean("$key-$owner", enabled).apply(); revision++
            if (key.startsWith("sponsorblock") || key == "return-dislike") com.vysp3r.anthology.features.media.NativeVideoSession.communityPreferencesChanged(owner)
            if (key.startsWith("dearrow-")) com.vysp3r.anthology.PublicCommunity.clearBranding()
            if (key == "compose-video-autoplay") com.vysp3r.anthology.features.media.NativeVideoSession.setAutoplay(owner, enabled)
        }
    }
    fun memory(item: Boolean, queue: Boolean) {
        if (owner.isBlank() || NativeSecurity.localOwner(context)?.optString("profileId") != owner) return
        configurePlaybackMemory(context, owner, item, queue)
        revision++
    }
    val musicAutoplay = remember(owner, revision) { PlaybackPreferences.musicAutoplay(context, owner) }
    val speed = remember(owner, revision) { PlaybackPreferences.musicSpeed(context, owner) }
    val preload = remember(owner, revision) { PlaybackPreferences.preloadCount(context, owner) }
    val normalize = remember(owner, revision) { PlaybackPreferences.normalizeMusicVolume(context, owner) }
    val videoAutoplay = remember(owner, revision) { PlaybackPreferences.videoAutoplay(context, owner) }
    val previews = remember(owner, revision) { PlaybackPreferences.previews(context, owner) }
    val rememberItem = remember(owner, revision) { PlaybackPreferences.rememberItem(context, owner) }
    val rememberQueue = remember(owner, revision) { PlaybackPreferences.rememberQueue(context, owner) }
    val sponsorBlock = remember(owner, revision) { PlaybackPreferences.sponsorBlock(context, owner) }
    val sponsorHighlights = remember(owner, revision) { PlaybackPreferences.sponsorHighlights(context, owner) }
    val returnDislike = remember(owner, revision) { PlaybackPreferences.returnDislike(context, owner) }
    val dearrowTitles = remember(owner, revision) { PlaybackPreferences.dearrowTitles(context, owner) }
    val dearrowThumbnails = remember(owner, revision) { PlaybackPreferences.dearrowThumbnails(context, owner) }
    SectionHeading("Music")
    ContentPanel {
        SettingsDestination("music-autoplay", "Music autoplay", "Keep playing suggested songs when the queue runs out.",
            checked = musicAutoplay, enabled = owner.isNotBlank()) {
            if (NativeSecurity.localOwner(context)?.optString("profileId") == owner) {
                NativeMusicCoordinator.setAutoplay(context, owner, !musicAutoplay)
                revision++
            }
        }
        SettingsDestination("music-speed", "Music playback speed", "${speed}×", enabled = owner.isNotBlank()) { speedMenu = true }
        SettingsDestination("music-normalize-volume", "Normalize Music volume",
            if (MusicVolumeNormalization.supported) "Balance quiet and loud songs with on-device audio processing."
            else "Available on Android 9 and later.",
            enabled = MusicVolumeNormalization.supported && owner.isNotBlank(),
            checked = normalize) {
            boolean("music-normalize-volume", !normalize)
        }
        SettingsDestination("music-preload", "Songs to preload", if (preload == 0) "Off" else "$preload upcoming songs",
            enabled = owner.isNotBlank()) { preloadMenu = true }
        MediaPlaybackSettings(onCarSetup)
    }
    SectionHeading("Video")
    ContentPanel {
        SettingsDestination("video-autoplay", "Video autoplay", "Play a related recommendation when the explicit queue ends.", checked = videoAutoplay) { boolean("compose-video-autoplay", !videoAutoplay) }
        SettingsDestination("video-previews", "Storyboard previews", "Load public YouTube storyboard images when a video receives pointer hover or directional focus.", checked = previews) { boolean("video-previews", !previews) }
    }
    SectionHeading("Session restore")
    ContentPanel {
        SettingsDestination("remember-item", "Remember last video and song", "Restore the last item and position when the app opens.", checked = rememberItem) { memory(!rememberItem, rememberQueue) }
        SettingsDestination("remember-queue", "Remember queues", "Keep queued items between sessions independently of the last-item preference.", checked = rememberQueue) { memory(rememberItem, !rememberQueue) }
    }
    SectionHeading("YouTube extras")
    ContentPanel {
        SettingsDestination("sponsorblock", "SponsorBlock", "Use community segment markers. Sends a partial video hash to sponsor.ajay.app. Off by default.", checked = sponsorBlock) { boolean("sponsorblock", !sponsorBlock) }
        SettingsDestination("sponsorblock-categories", "SponsorBlock categories", "Choose Off, Prompt or Auto for each type of segment.", enabled = sponsorBlock) { sponsorMenu = true }
        SettingsDestination("sponsorblock-highlights", "Highlight jump button", "Offer a button to jump to a community-marked highlight. Highlights never skip automatically.",
            enabled = sponsorBlock, checked = sponsorHighlights) { boolean("sponsorblock-highlights", !sponsorHighlights) }
        SettingsDestination("return-dislike", "Return YouTube Dislike", "Show public dislike estimates. Sends the video ID to returnyoutubedislikeapi.com. Separate from your local feedback. Off by default.", checked = returnDislike) { boolean("return-dislike", !returnDislike) }
        SettingsDestination("dearrow-titles", "DeArrow titles", "Use community titles to reduce clickbait. Sends a partial video hash to sponsor.ajay.app. Off by default.", checked = dearrowTitles) { boolean("dearrow-titles", !dearrowTitles) }
        SettingsDestination("dearrow-thumbnails", "DeArrow thumbnails", "Use community-selected video frames. Sends a partial video hash to sponsor.ajay.app and video IDs/timestamps to dearrow-thumb.ajay.app. Off by default.", checked = dearrowThumbnails) { boolean("dearrow-thumbnails", !dearrowThumbnails) }
    }
    var editing by remember(owner) { mutableStateOf<String?>(null) }
    val labels = mapOf("sponsor" to "Sponsors") + com.vysp3r.anthology.PublicCommunityPolicy.extraCategories
    if (sponsorMenu) AdaptiveActionMenu("SponsorBlock categories", labels.map { (category, title) ->
        val mode = PlaybackPreferences.sponsorMode(context, owner, category)
        MenuAction(category, "$title · $mode") { editing = category }
    }, { sponsorMenu = false })
    editing?.let { category ->
        val title = labels.getValue(category)
        AdaptiveActionMenu(if (category == "filler") "$title · may skip substantial parts" else title,
            SponsorMode.entries.map { mode ->
                MenuAction(mode.name, mode.name, selected = mode == PlaybackPreferences.sponsorMode(context, owner, category)) {
                    if (owner.isNotBlank() && NativeSecurity.isLocalOwner(context, owner)) {
                        NativeSecurity.prefs(context).edit { putString("sponsorblock-mode-$category-$owner", mode.name) }
                        com.vysp3r.anthology.features.media.NativeVideoSession.communityPreferencesChanged(owner)
                        revision++
                        sponsorMenu = true
                    }
                }
            }, { editing = null })
    }
    if (speedMenu) AdaptiveActionMenu("Music playback speed", listOf(.5f, .75f, 1f, 1.25f, 1.5f, 2f).map { speed -> MenuAction(speed.toString(), "$speed×", selected = PlaybackPreferences.musicSpeed(context, owner) == speed) {
        if (NativeSecurity.localOwner(context)?.optString("profileId") != owner) return@MenuAction
        NativeSecurity.prefs(context).edit().putFloat("music-speed-$owner", speed).apply()
        MusicPlaybackService.instance?.takeIf { it.snapshot().optString("profileId") == owner }?.command(org.json.JSONObject().put("action", "speed").put("value", speed)); revision++
    } }, { speedMenu = false })
    if (preloadMenu) AdaptiveActionMenu("Songs to preload", (0..5).map { count -> MenuAction(count.toString(), if (count == 0) "Off" else count.toString(), selected = PlaybackPreferences.preloadCount(context, owner) == count) {
        if (NativeSecurity.localOwner(context)?.optString("profileId") != owner) return@MenuAction
        NativeSecurity.prefs(context).edit().putInt("music-preload-$owner", count).apply(); revision++
    } }, { preloadMenu = false })
}
