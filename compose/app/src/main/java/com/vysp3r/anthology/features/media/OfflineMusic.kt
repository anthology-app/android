package com.vysp3r.anthology.features.media

import org.json.JSONArray
import org.json.JSONObject

/** Navigation metadata only. Actual complete local manifests remain the playback authority. */
internal fun offlineMusicRows(local: Collection<MediaEntry>, filter: String, collections: List<JSONObject>): List<MediaEntry> {
    val songs = local.filter { it.playable && it.available }.distinctBy { it.id }
    if (filter !in setOf("artists", "albums", "playlists")) return songs.filter { filter != "downloads" || !it.source.optBoolean("automaticCache") }
    fun group(id: String, title: String, type: String, tracks: List<MediaEntry>): MediaEntry = MediaEntry(id, title,
        "${tracks.size} available offline", type, true, JSONObject().put("id", id).put("title", title).put("type", type)
            .put("offlineCollection", true).put("items", JSONArray(tracks.map { it.source })))
    if (filter == "playlists") {
        val byId = songs.associateBy { it.id }
        return collections.filter { it.optString("type") == "playlist" }.mapNotNull { saved ->
            val tracks = MediaDocuments.objects(saved.optJSONArray("items")).mapNotNull { byId[it.optString("id")] }.distinctBy { it.id }
            if (tracks.isEmpty()) null else group(saved.getString("id"), saved.optString("title", "Playlist"), "playlist", tracks)
        }
    }
    return songs.groupBy { if (filter == "albums") it.source.optString("album") else it.artist }
        .filterKeys { it.isNotBlank() && it != "null" }.map { (label, tracks) ->
            group("offline-$filter-$label", label, if (filter == "albums") "album" else "artist", tracks)
        }.sortedBy { it.title.lowercase() }
}
