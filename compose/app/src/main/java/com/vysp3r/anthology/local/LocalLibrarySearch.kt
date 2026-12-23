package com.vysp3r.anthology.local

import android.icu.lang.UCharacter
import org.json.JSONObject

/** Purely on-device presentation filtering. Occurrences are retained; no provider call is made. */
object LocalLibrarySearch {
    internal fun terms(query: String): List<String> = fold(query).trim().split(Regex("\\s+")).filter(String::isNotBlank)

    fun filter(items:List<JSONObject>,query:String):List<JSONObject> {
        val terms = terms(query)
        if(terms.isEmpty()) return items
        return items.filter { item ->
            val payload=item.optJSONObject("payload") ?: item
            val haystack=fold(listOf("title","name","artist","channel","author","album").joinToString(" ") { payload.optString(it) })
            terms.all(haystack::contains)
        }
    }
    fun sort(items:List<JSONObject>,order:String):List<JSONObject> = when(order) {
        "title" -> items.sortedBy { fold((it.optJSONObject("payload") ?: it).optString("title",it.optString("name"))) }
        "creator" -> items.sortedBy { val p=it.optJSONObject("payload") ?: it; fold(p.optString("channel",p.optString("artist",p.optString("author")))) }
        "duration" -> items.sortedByDescending { (it.optJSONObject("payload") ?: it).optDouble("durationSeconds",0.0) }
        "oldest" -> items.sortedBy { it.optLong("updatedAt",it.optLong("playedAt")) }
        "newest" -> items.sortedByDescending { it.optLong("updatedAt",it.optLong("playedAt")) }
        else -> items
    }
    private fun fold(value:String)=UCharacter.foldCase(value,true)
}
