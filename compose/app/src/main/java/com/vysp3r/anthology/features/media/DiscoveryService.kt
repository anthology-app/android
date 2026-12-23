package com.vysp3r.anthology.features.media

import com.vysp3r.anthology.RecommendationFeedback
import com.vysp3r.anthology.api.NativeApiClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.json.JSONArray

/** Network work receives only a public seed identity. Ranking and feedback remain on-device. */
data class DiscoveryShelf(val id: String, val title: String, val items: List<MediaEntry>)

class DiscoveryService(api: NativeApiClient, private val route: String) {
    private val repository = MediaRepository(api, route)
    private val lock = Mutex()
    private var due = 0L
    private var disconnected = false
    private var cached = emptyList<MediaEntry>()
    private var generation = 0L
    private var libraryGeneration = -1L
    var offline: Boolean = false; private set
    init { require(route in setOf("music", "video")) }

    fun invalidate() { generation++; due = 0; cached = emptyList() }
    private fun reconcile(document: JSONObject) {
        val current = (document.optJSONObject("library") ?: document).optLong("recommendationGeneration", 0)
        if (current > libraryGeneration) { libraryGeneration = current; invalidate() }
    }
    fun local(document: JSONObject): List<DiscoveryShelf> { reconcile(document); return shelves(document, cached) }

    /** A failed refresh retains complete old candidates and all useful local shelves. */
    suspend fun feed(document: JSONObject, refresh: Boolean = false, offline: Boolean = false): List<DiscoveryShelf> = lock.withLock {
        reconcile(document)
        if (offline) {
            disconnected = true
            return@withLock local(document)
        }
        if (!disconnected && !refresh && System.currentTimeMillis() < due) return@withLock local(document)
        disconnected = false
        val ticket = generation
        val library = document.optJSONObject("library") ?: document
        val follows = MediaDocuments.library(JSONObject().put("library", library), "follows")
            .filter { creator -> MediaDocuments.objects(library.optJSONArray("hiddenCreators")).none { it.optString("subjectId", it.optString("id")) == creator.id } }.take(2)
        val ranked = local(document).firstOrNull { it.id in setOf("quick", "recommendations") }?.items.orEmpty()
        val seeds = (ranked + MediaDocuments.library(JSONObject().put("library", library), "likes") +
            MediaDocuments.library(JSONObject().put("library", library), "history")).filter { it.playable }
            .let { DiscoveryPolicy.filter(it, document, route) }.distinctBy { it.id }.take(2)
        val additions = mutableListOf<MediaEntry>()
        var failed = false
        for (creator in follows) {
            try {
                val page = withTimeout(25_000) { repository.browse(creator.copy(type = if (route == "music") "artist" else "channel")) }
                additions += MediaDocuments.page(page).filter { it.playable }.take(50)
            } catch (_: TimeoutCancellationException) { failed = true }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { failed = true }
        }
        for (seed in seeds) {
            try { additions += MediaDocuments.page(withTimeout(25_000) { repository.radio(seed) }).filter { it.playable }.take(50) }
            catch (_: TimeoutCancellationException) { failed = true }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { failed = true }
        }
        if (generation != ticket) return@withLock local(document)
        val persisted = MediaDocuments.objects(library.optJSONArray("recommendationCandidates")).mapNotNull(MediaDocuments::entry)
        cached = DiscoveryPolicy.filter(additions + cached + persisted, document, route).take(300)
        if (additions.isNotEmpty()) {
            try {
                val result = repository.action("cache-recommendations", JSONObject().put("items", JSONArray(cached.map { it.source }))
                    .put("expectedGeneration", library.optLong("recommendationGeneration", 0)))
                if (result.optBoolean("stale")) {
                    invalidate()
                    val clean = JSONObject(document.toString())
                    (clean.optJSONObject("library") ?: clean).put("recommendationCandidates", JSONArray())
                    return@withLock shelves(clean, emptyList())
                }
                if (generation != ticket) return@withLock local(document)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* A cache write failure keeps the useful in-memory snapshot. */ }
        }
        this.offline = failed
        due = System.currentTimeMillis() + if (failed) 60_000 else 30 * 60_000
        shelves(document, cached)
    }

    private fun shelves(document: JSONObject, remote: List<MediaEntry>): List<DiscoveryShelf> {
        val library = document.optJSONObject("library") ?: document
        val wrapped = JSONObject().put("library", library)
        val likes = MediaDocuments.library(wrapped, "likes").filter { it.playable }
        val liked = likes.map { it.id }.toSet()
        val history = MediaDocuments.objects(library.optJSONArray("history")).associateBy { it.optString("mediaId", it.optString("subjectId")) }
        val positions = MediaDocuments.objects(library.optJSONArray("positions")).associateBy { it.optString("mediaId", it.optString("subjectId")) }
        val followed = MediaDocuments.library(wrapped, "follows").map { it.id }.toSet()
        val catalog = MediaDocuments.objects(library.optJSONArray("catalog")).mapNotNull { raw -> MediaDocuments.entry(raw.optJSONObject("payload") ?: raw) }
        val saved = catalog.filter { it.source.optBoolean("savedInPlaylist") }.map { it.id }.toSet()
        val persisted = MediaDocuments.objects(library.optJSONArray("recommendationCandidates")).mapNotNull(MediaDocuments::entry)
        val historyItems = MediaDocuments.library(wrapped, "history")
        val positionItems = MediaDocuments.library(wrapped, "positions")
        val pool = DiscoveryPolicy.filter(remote + persisted + likes + historyItems + positionItems + catalog.filter { it.source.optBoolean("savedInPlaylist") }, wrapped, route).filter { it.playable && (route != "music" || !it.source.optBoolean("isLive")) }.take(512)
        val affinity = mutableMapOf<String, Double>()
        historyItems.forEach { item -> RecommendationFeedback.creatorIds(item.source, route).forEach { id -> affinity[id] = (affinity[id] ?: 0.0) + (history[item.id]?.optLong("plays", 1) ?: 1).coerceAtMost(5) * 4 } }
        val candidates = pool.map { item ->
            val creators = RecommendationFeedback.creatorIds(item.source, route)
            val row = history[item.id]
            DiscoveryCandidate(item.id, creators, liked = item.id in liked, saved = item.id in saved || item.source.optBoolean("savedInPlaylist"),
                plays = row?.optLong("plays", 0) ?: 0, completed = positions[item.id]?.optBoolean("completed") ?: false,
                daysSincePlay = row?.optDouble("updatedAt")?.takeIf { it > 0 }?.let { (System.currentTimeMillis() - it) / 86_400_000.0 } ?: Double.POSITIVE_INFINITY,
                followed = creators.any { it in followed }, affinity = creators.sumOf { affinity[it] ?: 0.0 })
        }
        val byId = pool.associateBy { it.id }
        val ranking = rankDiscovery(candidates).mapNotNull(byId::get)
        val result = mutableListOf<DiscoveryShelf>()
        if (route == "music") {
            result += DiscoveryShelf("quick", "Quick picks", ranking.take(12))
            result += DiscoveryShelf("favorites", "Favorites mix", DiscoveryPolicy.filter(likes, wrapped, route).filterNot { it.source.optBoolean("isLive") }.take(30))
            val discovery = candidates.filter { it.discovery }.map { it.id }.toSet()
            result += DiscoveryShelf("discovery", "Discovery mix", ranking.filter { it.id in discovery }.take(24))
            val collections = MediaDocuments.objects(library.optJSONArray("recentCollections")).mapNotNull { MediaDocuments.entry(it.optJSONObject("payload") ?: it) }
            result += DiscoveryShelf("recent-collections", "Recent collections", collections.take(8))
            result += DiscoveryShelf("recommendations", "Recommended for you", ranking.take(24))
        } else {
            fun historyShelf(completed: Boolean) = DiscoveryPolicy.filter(positionItems, wrapped, route).filter { item ->
                val row = positions[item.id] ?: return@filter false
                !item.source.optBoolean("isLive") && row.optBoolean("completed") == completed && (completed || row.optDouble("positionSeconds") > 0)
            }.take(12)
            result += DiscoveryShelf("continue", "Continue watching", historyShelf(false))
            result += DiscoveryShelf("again", "Watch again", historyShelf(true))
            result += DiscoveryShelf("recommendations", "Recommended for you", DiscoveryPolicy.filter(ranking, wrapped, route, unwatched = true).take(30))
        }
        return result.filter { it.items.isNotEmpty() }
    }
}

/** Radio owns a distinct, explicit queue. A recommendation never replaces its seed. */
internal fun radioOrder(seed: MediaEntry, candidates: List<MediaEntry>, document: JSONObject): List<MediaEntry> {
    require(seed.playable)
    val songs = candidates.filter { it.playable && !it.source.optBoolean("isLive") }
    return listOf(seed) + DiscoveryPolicy.filter(songs, document, "music", excluded = setOf(seed.id)).take(499)
}
