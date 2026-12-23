package com.vysp3r.anthology

import android.content.Context

/** Device-local playback policy. No preference is sent to a media provider. */
object PlaybackPreferences {
    fun musicSpeed(context: Context, owner: String) = NativeSecurity.prefs(context).getFloat("music-speed-$owner", 1f).let { if (it.isFinite()) it.coerceIn(.5f, 2f) else 1f }
    fun normalizeMusicVolume(context: Context, owner: String) = NativeSecurity.prefs(context).getBoolean("music-normalize-volume-$owner", false)
    fun preloadCount(context: Context, owner: String) = NativeSecurity.prefs(context).getInt("music-preload-$owner", 1).coerceIn(0, 5)
    fun rememberItem(context: Context, owner: String) = NativeSecurity.prefs(context).getBoolean("remember-item-$owner", true)
    fun rememberQueue(context: Context, owner: String) = NativeSecurity.prefs(context).getBoolean("remember-queue-$owner", true)
    fun musicAutoplay(context: Context, owner: String) = NativeSecurity.prefs(context).getBoolean("compose-music-autoplay-$owner", false)
    fun videoAutoplay(context: Context, owner: String) = NativeSecurity.prefs(context).getBoolean("compose-video-autoplay-$owner", false)
    fun sponsorBlock(context: Context, owner: String) = NativeSecurity.prefs(context).getBoolean("sponsorblock-$owner", false)
    fun sponsorMode(context: Context, owner: String, category: String): SponsorMode {
        val prefs = NativeSecurity.prefs(context)
        // Before category modes, enabling the master switch always skipped sponsors.
        val stored = prefs.getString("sponsorblock-mode-$category-$owner", null)
        if (stored != null) return SponsorMode.entries.firstOrNull { it.name == stored } ?: SponsorMode.Off
        return if (prefs.getBoolean("sponsorblock-$category-$owner", category == "sponsor")) SponsorMode.Auto else SponsorMode.Off
    }
    fun sponsorCategories(context: Context, owner: String) = PublicCommunityPolicy.categories.filterTo(mutableSetOf()) {
        sponsorMode(context, owner, it) != SponsorMode.Off
    }
    fun sponsorHighlights(context: Context, owner: String) = NativeSecurity.prefs(context).getBoolean("sponsorblock-highlights-$owner", false)
    fun dearrowTitles(context: Context, owner: String) = NativeSecurity.prefs(context).getBoolean("dearrow-titles-$owner", false)
    fun dearrowThumbnails(context: Context, owner: String) = NativeSecurity.prefs(context).getBoolean("dearrow-thumbnails-$owner", false)
    fun returnDislike(context: Context, owner: String) = NativeSecurity.prefs(context).getBoolean("return-dislike-$owner", false)
    fun previews(context: Context, owner: String) = NativeSecurity.prefs(context).getBoolean("video-previews-$owner", false)
}
