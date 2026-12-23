package com.vysp3r.anthology

import org.json.JSONArray
import org.json.JSONObject

/** Local feedback shared by discovery, radio and autoplay. Never sent to a provider. */
object RecommendationFeedback {
    private fun objects(array: JSONArray?): List<JSONObject> = if (array == null) emptyList() else
        (0 until array.length()).mapNotNull { array.optJSONObject(it) }
    private fun identity(value: JSONObject): String = value.optString("subjectId").ifBlank {
        value.optString("creatorId").ifBlank { value.optString("id", value.optJSONObject("payload")?.optString("id").orEmpty()) }
    }
    fun creatorIds(item: JSONObject, route: String): Set<String> = buildSet {
        val creatorKind = if (route == "music") "artist" else "channel"
        if (item.optString("type", item.optString("kind")) == creatorKind)
            item.optString("id").takeIf { it.isNotBlank() && it != "null" }?.let(::add)
        val key = if (route == "music") "artistId" else "channelId"
        item.optString(key).takeIf { it.isNotBlank() && it != "null" }?.let(::add)
        if (route == "music") objects(item.optJSONArray("artists")).map { it.optString("id") }
            .filter { it.isNotBlank() }.forEach(::add)
    }
    fun allowed(item: JSONObject, document: JSONObject, route: String): Boolean {
        require(route in setOf("music", "video"))
        val library = document.optJSONObject("library") ?: document
        val id = item.optString("id", item.optString("mediaId"))
        if (objects(library.optJSONArray("dislikes")).any { identity(it) == id }) return false
        val creators = creatorIds(item, route)
        return objects(library.optJSONArray("hiddenCreators")).none { identity(it) in creators }
    }
    fun filter(items: JSONArray, document: JSONObject, route: String, excluded: Set<String> = emptySet()): JSONArray = JSONArray(
        objects(items).filter { it.optString("id", it.optString("mediaId")) !in excluded && allowed(it, document, route) }
            .distinctBy { it.optString("id", it.optString("mediaId")) })
}
