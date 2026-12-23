package com.vysp3r.anthology

object PlaylistDownloadPolicy {
    fun unmetered(connected: Boolean, markedUnmetered: Boolean, systemMetered: Boolean) = connected && markedUnmetered && !systemMetered
    fun removable(key: String, playlistOwned: Boolean, remaining: Set<String>) = playlistOwned && key !in remaining
    fun selectionIdentity(surface: String, kind: String, id: String): String {
        require(surface in setOf("music", "video"))
        require(kind in setOf("liked", "local", "upstream") && (surface == "music" || kind != "liked"))
        require(id.matches(Regex("[A-Za-z0-9_.:-]{1,256}")))
        return "$surface:$kind:$id"
    }
}
