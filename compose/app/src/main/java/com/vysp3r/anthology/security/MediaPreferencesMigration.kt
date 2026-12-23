package com.vysp3r.anthology.security

import android.content.Context
import android.util.Base64
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.local.LocalLibrary
import org.json.JSONArray
import org.json.JSONObject

/** One-time promotion of inert preferences/queue metadata; original origin records are never deleted. */
object MediaPreferencesMigration {
    fun migrate(context: Context, profileId: String, profile: JSONObject? = null) {
        require(profileId.matches(Regex("[A-Za-z0-9_.:-]{1,160}")))
        require(NativeSecurity.localOwner(context)?.optString("profileId") == profileId)
        val preferences = NativeSecurity.prefs(context)
        val marker = "compose-media-preferences-migrated:$profileId"
        LegacyStorageMigration(context).use { legacy ->
            if (!preferences.getBoolean(marker, false)) {
                val edit = preferences.edit()
                fun value(key: String): String? = legacy.read("preferences", key)?.optString("value")?.takeUnless { it == "null" }
                fun claimed(name: String): String? {
                    value("$name:$profileId")?.let { return it }
                    val claim = "compose-legacy-preference-claim:$name"
                    val claimant = preferences.getString(claim, null)
                    if (claimant != null && claimant != profileId) return null
                    val old = value(name) ?: return null
                    edit.putString(claim, profileId)
                    return old
                }
                val musicRaw = claimed("youtube-music-preferences")
                require(musicRaw == null || musicRaw.length <= 1_000_000)
                val music = musicRaw?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
                fun boolean(name: String, value: Boolean) { if (!preferences.contains(name)) edit.putBoolean(name, value) }
                boolean("compose-music-autoplay-$profileId", music.optBoolean("autoplay", false))
                boolean("compose-music-fullscreen-video-$profileId", music.optBoolean("fullscreenVideo", false))
                boolean("compose-music-visual-explicit:$profileId", music.has("fullscreenVideo"))
                boolean("music-bluetooth-$profileId", music.optBoolean("bluetoothAutostart", false))
                // This marker is independent of resetting local preferences; old server settings never reappear.
                boolean("compose-music-visuals-migrated:$profileId", value("youtube-music-preferences:$profileId:visuals-migrated") == "true")
                boolean("compose-video-autoplay-$profileId", claimed("youtube-recommendation-autoplay") == "true")
                for ((legacyName, nativeName) in listOf("youtube-music-volume" to "compose-music-volume-$profileId", "youtube-player-volume" to "compose-video-volume-$profileId")) {
                    val volume = claimed(legacyName)?.toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.0..1.0 }
                    if (volume != null && !preferences.contains(nativeName)) edit.putFloat(nativeName, volume.toFloat())
                }
                fun queue(nativeKey: String, source: JSONObject?, musicQueue: Boolean) {
                    if (source == null || preferences.contains(nativeKey)) return
                    val normalized = normalizeQueue(source, musicQueue) ?: return
                    val bytes = normalized.toString().toByteArray(Charsets.UTF_8)
                    edit.putString(nativeKey, Base64.encodeToString(NativeSecurity.encrypt(bytes, nativeKey), Base64.NO_WRAP))
                    bytes.fill(0)
                }
                val savedMusic = value("youtube-music-session-v1:$profileId")?.takeIf { it.length <= 1_000_000 }
                    ?.let { runCatching { JSONObject(it) }.getOrNull() }
                if (savedMusic?.optBoolean("enabled") == true) queue("compose-music-session:$profileId", savedMusic.optJSONObject("session"), true)
                val videoOwner = NativeSecurity.localOwner(context)?.optString("videoOwner")
                if (!videoOwner.isNullOrBlank()) {
                    val savedVideo = value("phase4-youtube-queue:$videoOwner")?.takeIf { it.length <= 1_000_000 }
                        ?.let { runCatching { JSONObject(it) }.getOrNull() }
                    queue("compose-video-session:$profileId", savedVideo, false)
                }
                check(edit.putBoolean(marker, true).commit()) { "Media preference migration was not saved" }
            }
        }
        // Legacy theme/reduced-effects are synchronized profile fields, not localStorage entries.
        // Import once to the new device-local preference; subsequent server changes must not override it.
        val appearanceMarker = "compose-appearance-migrated:$profileId"
        if (profile != null && profile.has("theme") && !preferences.getBoolean(appearanceMarker, false)) {
            val key = "compose-appearance:$profileId"
            val edit = preferences.edit()
            if (!preferences.contains(key)) {
                val mode = when (profile.optString("theme")) { "light" -> "Light"; "dark" -> "Dark"; "oled" -> "Oled"; else -> "Automatic" }
                edit.putString(key, mode).putBoolean("$key:effects", profile.optBoolean("reduceEffects"))
                    .putBoolean("$key:contrast", profile.optBoolean("highContrast"))
                    .putString("$key:text-scale", profile.optString("textScale").takeIf { it in listOf("normal", "large", "extra-large") } ?: "normal")
            }
            check(edit.putBoolean(appearanceMarker, true).commit())
        }
    }

    private val queueControls = Regex("[\\u0000-\\u001f\\u007f]")
    private val queueMediaId = Regex("[A-Za-z0-9_-]{11}")
    private val queueEntryId = Regex("[A-Za-z0-9_.:@-]{1,256}")
    private val queueManifest = Regex("[A-Za-z0-9_.:|\\-]+")
    private val queueArtistId = Regex("UC[A-Za-z0-9_-]{2,126}")
    private val queueAlbumId = Regex("MPRE[A-Za-z0-9_-]{2,124}")

    /** Normalize the complete explicit order; capabilities, URLs and classification never persist. */
    fun normalizeQueue(value: JSONObject, music: Boolean): JSONObject? {
        val source = value.optJSONArray("items") ?: return null
        val current = value.optInt("index", -1)
        if (current !in 0 until source.length()) return null
        val items = JSONArray(); var index = -1
        fun text(value: String, maximum: Int) = value.replace(queueControls, " ").trim().take(maximum)
        for (i in 0 until source.length()) {
            val item = source.optJSONObject(i) ?: continue
            val id = item.optString("id")
            val title = text(item.optString("title"), 300)
            val type = if (music) item.optString("type") else "video"
            if (!item.optBoolean("available", true) || !id.matches(queueMediaId) || title.isBlank() || (music && type !in setOf("song", "music-video"))) continue
            if (i == current) index = items.length()
            val duration = item.optDouble("durationSeconds", 0.0).takeIf { it.isFinite() }?.coerceIn(0.0, 86400.0) ?: 0.0
            items.put(JSONObject().put("id", id).put("title", title).put("type", type)
                .put("artist", text(item.optString("artist", item.optString("channel", item.optString("author"))), 160))
                .put("album", text(item.optString("album"), 300)).put("durationSeconds", duration).put("available", true).apply {
                    item.optString("entryId").takeIf { it.matches(queueEntryId) }?.let { put("entryId", it) }
                    item.optString("manifestKey").takeIf { it.length in 1..800 && it.matches(queueManifest) }
                        ?.let { put("manifestKey", it) }
                    com.vysp3r.anthology.features.media.MusicAutoplay.copyQueueFields(item, this)
                    if (music) {
                        item.optString("artistId").takeIf { it.matches(queueArtistId) }?.let { put("artistId", it) }
                        item.optString("albumId").takeIf { it.matches(queueAlbumId) }?.let { put("albumId", it) }
                        val artists = item.optJSONArray("artists")
                        val normalizedArtists = JSONArray()
                        for (j in 0 until minOf(artists?.length() ?: 0, 20)) {
                            val artist = artists?.optJSONObject(j) ?: continue
                            val artistId = artist.optString("id")
                            val name = text(artist.optString("name", artist.optString("title")), 160)
                            if (artistId.matches(queueArtistId) && name.isNotBlank())
                                normalizedArtists.put(JSONObject().put("id", artistId).put("name", name))
                        }
                        put("artists", normalizedArtists)
                    }
                })
        }
        if (index < 0) return null
        val duration = items.getJSONObject(index).optDouble("durationSeconds").takeIf { it > 0 } ?: 86400.0
        return JSONObject().put("items", items).put("index", index)
            .put("position", (value.optDouble("position", 0.0).takeIf { it.isFinite() } ?: 0.0).coerceIn(0.0, duration))
            .put("paused", true)
    }

    fun adoptVisualSetting(context: Context, profileId: String, serverSettings: JSONObject) {
        require(NativeSecurity.localOwner(context)?.optString("profileId") == profileId)
        val preferences = NativeSecurity.prefs(context)
        val marker = "compose-music-visuals-migrated:$profileId"
        if (preferences.getBoolean(marker, false)) return
        val edit = preferences.edit()
        if (!preferences.getBoolean("compose-music-visual-explicit:$profileId", false))
            edit.putBoolean("compose-music-fullscreen-video-$profileId", serverSettings.optBoolean("fullscreenVideo", false))
        check(edit.putBoolean(marker, true).commit())
    }
    fun saveQueue(context: Context, profileId: String, surface: String, value: JSONObject, positionCapturedWhilePaused: Boolean = false) {
        require(surface in setOf("music", "video"))
        require(NativeSecurity.localOwner(context)?.optString("profileId") == profileId)
        val key = "compose-$surface-session:$profileId"
        val normalized = rememberedQueue(context, profileId, normalizeQueue(value, surface == "music") ?: return)
        if (normalized == null) { NativeSecurity.prefs(context).edit().remove(key).apply(); return }
        if (positionCapturedWhilePaused || LocalLibrary.playbackHistoryPaused(context, profileId)) {
            LocalLibrary.retainQueuePosition(normalized, savedQueue(context, profileId, surface))
        }
        val bytes = normalized.toString().toByteArray(Charsets.UTF_8)
        try {
            val encoded = Base64.encodeToString(NativeSecurity.encrypt(bytes, key), Base64.NO_WRAP)
            NativeSecurity.prefs(context).edit().putString(key, encoded).apply()
        } finally { bytes.fill(0) }
    }
    fun savedQueue(context: Context, profileId: String, surface: String): JSONObject? {
        require(surface in setOf("music", "video"))
        if (NativeSecurity.localOwner(context)?.optString("profileId") != profileId) return null
        val key = "compose-$surface-session:$profileId"
        return NativeSecurity.prefs(context).getString(key, null)?.let {
            runCatching { rememberedQueue(context, profileId, JSONObject(String(NativeSecurity.decrypt(Base64.decode(it, Base64.NO_WRAP), key), Charsets.UTF_8))) }.getOrNull()
        }
    }
    private fun rememberedQueue(context: Context, owner: String, value: JSONObject): JSONObject? {
        val item = com.vysp3r.anthology.PlaybackPreferences.rememberItem(context, owner)
        val queue = com.vysp3r.anthology.PlaybackPreferences.rememberQueue(context, owner)
        if (!item && !queue) return null
        val copy = JSONObject(value, value.keys().asSequence().toList().toTypedArray())
        if (!queue) {
            val selected = copy.getJSONArray("items").optJSONObject(copy.optInt("index", -1)) ?: return null
            copy.put("items", JSONArray().put(selected)).put("index", 0)
        }
        if (!item) copy.put("index", 0).put("position", 0.0)
        return copy
    }
}
