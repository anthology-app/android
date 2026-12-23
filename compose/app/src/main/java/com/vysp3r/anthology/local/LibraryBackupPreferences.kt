package com.vysp3r.anthology.local

import android.content.Context
import android.content.SharedPreferences
import com.vysp3r.anthology.NativeSecurity
import org.json.JSONObject

/** Explicit Desktop-to-Android preference mapping. Destinations and external-service consent never cross devices. */
internal class LibraryBackupPreferences(private val prefs:SharedPreferences, private val owner:String) {
    constructor(context:Context):this(NativeSecurity.prefs(context),NativeSecurity.localOwner(context)?.optString("profileId").orEmpty())
    private val booleans get()=mapOf(
        "autoplay_video" to "compose-video-autoplay-$owner", "autoplay_music" to "compose-music-autoplay-$owner",
        "remember_playback" to "remember-item-$owner", "remember_queue" to "remember-queue-$owner",
        "theater_mode" to "video-theater-$owner", "video_previews" to "video-previews-$owner")
    fun exportNormalization(root: JSONObject) {
        val key = "music-normalize-volume-$owner"
        if (owner.isNotBlank() && prefs.contains(key)) root.put("music_normalization",prefs.getBoolean(key,false))
    }
    fun exportInto(settings:JSONObject) {
        if(owner.isBlank()) return
        // Remove stale SQL copies: the currently effective Android preference is authoritative.
        for(key in booleans.keys+setOf("music_preload","download_height","playback_height","artwork_cache_images","metadata_cache_entries","sponsorblock","return_youtube_dislike",
            "dearrow_titles","dearrow_thumbnails","sponsorblock_highlights")+com.vysp3r.anthology.PublicCommunityPolicy.extraCategories.keys.map { "sponsorblock_$it" }) settings.remove(key)
        for((portable,device) in booleans) settings.put(portable,prefs.getBoolean(device,portable in setOf("remember_playback","remember_queue")).toString())
        settings.put("music_preload",prefs.getInt("music-preload-$owner",1).coerceIn(0,5).toString())
        settings.put("download_height",prefs.getInt("download-video-height",1080).toString())
        settings.put("playback_height",prefs.getInt("video-quality-height-$owner",0).toString())
        settings.put("artwork_cache_images",prefs.getInt("artwork-count-$owner",256).coerceIn(0,10000).toString())
        settings.put("metadata_cache_entries",prefs.getInt("metadata-count-$owner",512).coerceIn(128,8192).toString())
    }
    /** Existing device preferences win. Called only after the library transaction has committed. */
    fun restore(settings:JSONObject, normalization: Boolean? = null) {
        if(owner.isBlank()) return
        val editor=prefs.edit()
        val volumeKey = "music-normalize-volume-$owner"
        if (normalization != null && !prefs.contains(volumeKey)) editor.putBoolean(volumeKey,normalization)
        for((portable,device) in booleans) if(settings.has(portable) && !prefs.contains(device)) editor.putBoolean(device,settings.getString(portable)=="true")
        fun integer(portable:String,device:String,supported:Set<Int>) {
            val value=settings.optString(portable).toIntOrNull()
            if(value in supported && !prefs.contains(device)) editor.putInt(device,value!!)
        }
        integer("music_preload","music-preload-$owner",(0..5).toSet())
        integer("download_height","download-video-height",setOf(144,240,360,480,720,1080,1440,2160))
        integer("playback_height","video-quality-height-$owner",setOf(0,144,240,360,480,720,1080,1440,2160,4320))
        fun count(portable:String,device:String,range:IntRange) {
            val value=settings.optString(portable).toIntOrNull()
            if(value!=null && value in range && !prefs.contains(device)) editor.putInt(device,value)
        }
        count("artwork_cache_images","artwork-count-$owner",0..10000)
        count("metadata_cache_entries","metadata-count-$owner",128..8192)
        // SharedPreferences updates memory atomically; disk persistence cannot roll back a committed library.
        editor.apply()
    }
}
