package com.vysp3r.anthology.features.media

import com.vysp3r.anthology.RecommendationFeedback
import org.json.JSONObject

/** Deterministic, bounded local ranking with Desktop's favorite/follow/replay weights and diversity. */
internal data class DiscoveryCandidate(val id: String, val creators: Set<String>, val liked: Boolean = false,
    val saved: Boolean = false, val plays: Long = 0, val completed: Boolean = false,
    val daysSincePlay: Double = Double.POSITIVE_INFINITY, val followed: Boolean = false,
    val affinity: Double = 0.0, val daysSinceDiscovery: Double = 0.0) {
    val discovery get() = !liked && !saved && plays == 0L && !completed
    val score get() = 10.0 + (if (liked) 40 else 0) + (if (saved) 20 else 0) +
        ((plays.coerceAtLeast(1) - 1).coerceAtMost(4) * 7) + (if (completed) 18 else 0) +
        (if (followed) 50 else 0) + affinity.coerceIn(0.0, 20.0) + (15.0 - daysSinceDiscovery.coerceAtLeast(0.0)).coerceAtLeast(0.0) -
        (if (plays > 0) { if (daysSincePlay < 1) 30 else if (daysSincePlay < 7) 12 else 0 } else 0)
}

internal fun rankDiscovery(candidates: List<DiscoveryCandidate>, limit: Int = 30): List<String> {
    require(limit in 1..50)
    val pool = candidates.distinctBy { it.id }.take(512).toMutableList()
    val result = mutableListOf<DiscoveryCandidate>()
    val counts = mutableMapOf<String, Int>()
    while (result.size < limit && pool.isNotEmpty()) {
        val discoverySlot = result.size % 3 == 2 && pool.any { it.discovery }
        val eligible = pool.filter { !discoverySlot || it.discovery }
        val last = result.lastOrNull()
        val diverse = last != null && eligible.any { it.creators.intersect(last.creators).isEmpty() }
        val best = eligible.filter { !diverse || it.creators.intersect(last!!.creators).isEmpty() }
            .sortedWith(compareByDescending<DiscoveryCandidate> { candidate -> candidate.score - candidate.creators.sumOf { 45 * (counts[it] ?: 0) } }.thenBy { it.id }).first()
        result += best; pool.remove(best)
        best.creators.forEach { counts[it] = (counts[it] ?: 0) + 1 }
    }
    return result.map { it.id }
}

object DiscoveryPolicy {
    fun filter(items: List<MediaEntry>, document: JSONObject, route: String,
        excluded: Set<String> = emptySet(), unwatched: Boolean = false): List<MediaEntry> {
        val library = document.optJSONObject("library") ?: document
        val positions = MediaDocuments.objects(library.optJSONArray("positions")).associateBy { it.optString("mediaId", it.optString("subjectId")) }
        return items.filter { it.id !in excluded && RecommendationFeedback.allowed(it.source, document, route) &&
            (!unwatched || route != "video" || !(positions[it.id]?.optBoolean("completed") ?: it.source.optBoolean("completed"))) }
            .distinctBy { it.id }
    }
}
