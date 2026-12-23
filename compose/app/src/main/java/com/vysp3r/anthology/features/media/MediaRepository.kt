package com.vysp3r.anthology.features.media

import com.vysp3r.anthology.api.NativeApiClient
import org.json.JSONArray
import org.json.JSONObject

private val artistChannelId = Regex("UC[A-Za-z0-9_-]{2,126}")
private val publicMediaId = Regex("[A-Za-z0-9_-]{11}")
private val playableMediaTypes = setOf("song", "music-video", "video", "audio", "track", "live")

data class MediaEntry(val id: String, val title: String, val artist: String, val type: String,
    val available: Boolean, val source: JSONObject) {
    val playable get() = available && id.matches(publicMediaId) && type in playableMediaTypes
}

internal val MediaEntry.videoQueueKey get() = source.optString("queueOccurrence").ifBlank { occurrenceIdentity }

internal fun MediaEntry.manualInsertion() = copy(source = JSONObject(source.toString()).apply {
    remove("queueSource")
    remove("autoplayOrigin")
    put("queueOccurrence", java.util.UUID.randomUUID().toString())
})

internal fun MutableList<JSONObject>.musicPlayNext(active: Int, selected: Int) {
    require(active in indices && selected in indices && active != selected)
    val chosen = this[selected]
    val next = if (selected < active) requireNotNull(MediaDocuments.entry(chosen)).manualInsertion().source
        else JSONObject(removeAt(selected).toString()).apply {
            remove("queueSource")
            remove("autoplayOrigin")
        }
    add(active + 1, next)
}

internal fun videoOrder(items: List<MediaEntry>, entry: MediaEntry): RestoredOrder {
    val playable = items.filter { it.playable }
    val selected = playable.indexOfFirst { it === entry }.takeIf { it >= 0 }
        ?: playable.indexOfFirst { it.id == entry.id && it.videoQueueKey == entry.videoQueueKey &&
            it.source.optString("manifestKey") == entry.source.optString("manifestKey") }
    if (selected < 0) return RestoredOrder(listOf(entry), 0)
    val seen = hashSetOf<String>()
    return RestoredOrder(playable.map { if (seen.add(it.videoQueueKey)) it else it.manualInsertion() }, selected)
}

internal val MediaEntry.occurrenceIdentity: String get() = source.optString("entryId").ifBlank { source.optString("manifestKey").ifBlank { "$type:$id" } }

/** Random access over the immutable service order. Keep at most three pages of
 * presentation objects, including when the active occurrence is near the end. */
internal class QueueWindow(override val size: Int, private val row: (Int) -> MediaEntry) : AbstractList<MediaEntry>() {
    constructor(source: JSONArray) : this(source.length(), { requireNotNull(MediaDocuments.entry(source.getJSONObject(it))) })
    private val pages = android.util.LruCache<Int,List<MediaEntry>>(3)
    override fun get(index: Int): MediaEntry {
        require(index in indices)
        val start = index / 64 * 64
        val page = pages[start] ?: (start until minOf(start + 64,size)).map(row).also { pages.put(start,it) }
        return page[index-start]
    }
}

internal data class RestoredOrder(val tracks: List<MediaEntry>, val selected: Int)

/** Map by ordinal before filtering. Legacy video queues can repeat an unkeyed
 * ID, so give those occurrences distinct keys before handing them to Media3. */
internal fun restoreOrder(saved: JSONObject, music: Boolean, offline: Boolean, copies: List<MediaEntry>): RestoredOrder? {
    val order = QueueWindow(saved.getJSONArray("items"))
    val active = saved.getInt("index")
    if (active !in order.indices) return null
    val available = copies.filter { it.available && !it.source.optBoolean("componentOnly") }
    val exact = available.associateBy { it.source.optString("manifestKey") }
    val byId = available.filter { music || !it.source.optBoolean("audioOnly") }.associateBy { it.id }
    val seen = hashSetOf<String>()
    var selected = -1
    val tracks = buildList {
        order.forEachIndexed { index, entry ->
            if (!entry.playable) return@forEachIndexed
            val manifest = entry.source.optString("manifestKey")
            val local = when {
                manifest.isNotBlank() -> exact[manifest]?.takeIf { it.id == entry.id } ?: return@forEachIndexed
                offline -> byId[entry.id] ?: return@forEachIndexed
                else -> null
            }
            val item = when {
                local == null -> entry
                music -> entry.copy(source = JSONObject(entry.source.toString()).put("manifestKey",local.source.getString("manifestKey")))
                else -> local.copy(source = JSONObject(local.source.toString()).apply {
                    MusicAutoplay.copyQueueFields(entry.source, this)
                    if (entry.source.has("entryId")) put("entryId",entry.source.getString("entryId"))
                })
            }
            if (index == active) selected = size
            if (!music && !seen.add(item.videoQueueKey)) {
                if (item.source.has("queueOccurrence")) add(item.manualInsertion())
                else add(item.copy(source = JSONObject(item.source.toString()).put("entryId",java.util.UUID.randomUUID().toString())))
            } else add(item)
        }
    }
    return if (selected < 0) null else RestoredOrder(tracks,selected)
}

object MediaDocuments {
    /** Keep navigation metadata with playback, never extractor handles or listening claims. */
    fun musicQueueItem(item: MediaEntry): JSONObject = JSONObject()
        .put("id", item.id).put("title", item.title).put("author", item.artist)
        .put("artist", item.artist).put("type", "song").put("kind", "audio").apply {
            put("recordingFallbackEligible", item.source.optBoolean("recordingFallbackEligible", item.type in setOf("song", "audio", "track")))
            (item.source.opt("isExplicit") as? Boolean)?.let { put("isExplicit", it) }
            item.source.optDouble("durationSeconds", 0.0).takeIf { it.isFinite() && it > 0 }?.let { put("durationSeconds", it.coerceAtMost(86400.0)) }
            for (field in listOf("artistId", "albumId", "album", "artwork", "entryId", "manifestKey")) {
                item.source.optString(field).takeIf { it.isNotBlank() && it != "null" }?.let { put(field, it.take(2048)) }
            }
            MusicAutoplay.copyQueueFields(item.source, this)
            put("artists", JSONArray(musicArtists(item).map { JSONObject().put("id", it.id).put("name", it.title) }))
        }
    fun musicArtists(item: MediaEntry): List<MediaEntry> {
        val artists = item.source.optJSONArray("artists")
        if (artists == null && item.type != "artist" && !item.source.has("artistId")) return emptyList()
        val candidates = objects(artists) + listOf(
            JSONObject().put("id", if (item.type == "artist") item.id else item.source.optString("artistId"))
                .put("name", if (item.type == "artist") item.title else item.artist))
        return candidates.mapNotNull { artist ->
            val id = artist.optString("id")
            val name = artist.optString("name", artist.optString("title")).trim().take(160)
            if (!id.matches(artistChannelId) || name.isBlank() || name == "null") null
            else entry(JSONObject().put("id", id).put("artistId", id).put("type", "artist")
                .put("title", name).put("artist", name))
        }.distinctBy { it.id }.take(20)
    }
    fun musicAlbum(item: MediaEntry): MediaEntry? {
        val id = item.source.optString("albumId")
        val title = item.source.optString("album")
        return if (!id.matches(Regex("(?:MPRE|OLAK5uy_)[A-Za-z0-9_-]{2,248}")) || title.isBlank()) null
        else entry(JSONObject().put("id", id).put("type", "album").put("title", title)
            .put("artist", item.artist).put("artistId", item.source.optString("artistId"))
            .put("artwork", item.source.optString("artwork")))
    }
    fun objects(value: JSONArray?): List<JSONObject> = if (value == null) emptyList()
        else (0 until value.length()).mapNotNull { value.optJSONObject(it) }
    fun entry(value: JSONObject): MediaEntry? {
        val id = value.optString("id", value.optString("mediaId"))
        if (id.isBlank()) return null
        return MediaEntry(id, value.optString("title", "Untitled"),
            value.optString("artist", value.optString("author", value.optString("channel"))), value.optString("type", "video"),
            value.optBoolean("available", true), value)
    }
    /** Only normalized item shelves, never recursive raw page trees or recommendations inside albums. */
    fun page(value: JSONObject): List<MediaEntry> =
        (objects(value.optJSONArray("items")) + objects(value.optJSONArray("shelves")).flatMap { objects(it.optJSONArray("items")) })
            .mapNotNull(::entry).distinctBy { it.source.optString("entryId").ifBlank { it.type + ":" + it.id } }
    fun watched(item: MediaEntry, history: JSONObject?): MediaEntry {
        if (history == null) return item
        val source = JSONObject(item.source, item.source.keys().asSequence().toList().toTypedArray()).put("watched", true)
        for (field in listOf("positionSeconds", "durationSeconds", "completed")) if (history.has(field)) source.put(field, history.get(field))
        return item.copy(source = source)
    }
    fun resumeSeconds(item: MediaEntry): Long {
        if (item.source.optBoolean("completed")) return 0
        val position = item.source.optDouble("positionSeconds", 0.0)
        val duration = item.source.optDouble("durationSeconds", 0.0)
        if (!position.isFinite() || position < 5 || position > 86400) return 0
        if (duration.isFinite() && duration > 0 && (position >= duration - 10 || position / duration >= .95)) return 0
        return position.toLong()
    }
    fun library(value: JSONObject, collection: String): List<MediaEntry> {
        val library = value.optJSONObject("library") ?: return emptyList()
        return objects(library.optJSONArray(collection)).mapNotNull { libraryRow(it,collection) }
            .distinctBy { it.type + ":" + it.id }
    }
    internal fun libraryRow(record: JSONObject, collection: String): MediaEntry? =
            if (collection == "playlists") entry(JSONObject().put("id", record.optString("playlistId"))
                .put("title", record.optString("name")).put("updatedAt", record.optLong("updatedAt")).put("type", "playlist").put("localPlaylist", true))
            else {
                val original = record.optJSONObject("payload") ?: record
                val payload = JSONObject(original, original.keys().asSequence().toList().toTypedArray())
                for (field in listOf("updatedAt", "createdAt", "playedAt")) if (record.has(field)) payload.put(field, record.get(field))
                payload.put("id", record.optString("subjectId", payload.optString("id", payload.optString("mediaId"))))
                if (collection == "follows") payload.put("type", "artist")
                if (collection == "albums") payload.put("type", "album")
                if (collection == "savedPlaylists") payload.put("type", "playlist").put("readOnly", true)
                entry(payload)?.let { if (collection == "history") watched(it, record) else it }
            }
}

class MediaRepository(private val api: NativeApiClient, val route: String) {
    init { require(route in setOf("music", "video")) }
    suspend fun bootstrap() = api.get(route)
    suspend fun playbackActivity() = api.get(route, mapOf("playbackActivity" to "true"))
    suspend fun search(query: String, type: String = "", rememberQuery: Boolean = false) =
        action("search", JSONObject().put("query", query).put("type", type).apply {
            if (rememberQuery) put("rememberQuery", true)
        })
    suspend fun browse(item: MediaEntry, tab: String? = null, sort: String? = null): JSONObject =
        if (item.source.optBoolean("localPlaylist")) action("playlist-items", JSONObject().put("playlistId", item.id))
        else if (item.source.optBoolean("readOnly")) action("mirror-items", JSONObject().put("browseId", item.id))
        else action("browse", JSONObject().put("kind", item.type).put("browseId", item.id).apply { tab?.let { put("tab", it) }; sort?.let { put("sort", it) } })
    suspend fun refreshMirror(item: MediaEntry) = action("browse", JSONObject().put("kind", item.type).put("browseId", item.id))
    suspend fun collection(item: MediaEntry): List<MediaEntry> {
        val result = linkedMapOf<String, MediaEntry>()
        val consumed = mutableSetOf<String>()
        var page = browse(item)
        while (true) {
            MediaDocuments.page(page).filter { it.playable }.forEach { entry -> result.putIfAbsent(entry.occurrenceIdentity, entry) }
            val token = page.optString("continuation").takeUnless { it == "null" }.orEmpty()
            if (token.isEmpty()) {
                check(page.optBoolean("complete", true)) { "Incomplete collection. Refresh before playing all." }
                return result.values.toList()
            }
            check(consumed.add(token)) { "Collection paging stopped before the last item." }
            page = continuation(token, page.optString("continuationPurpose", "browse"), item.id.takeIf { item.source.optBoolean("localPlaylist") })
        }
    }
    suspend fun radio(item: MediaEntry) = action("radio", JSONObject().put("mediaId", item.id))
    suspend fun signal(item: MediaEntry, kind: String, remove: Boolean) = action(if (remove) "remove-signal" else "signal",
        JSONObject().put("kind", kind).put("subjectId", item.id).apply { if (!remove) put("item", JSONObject(item.source.toString()).apply { if (item.type == "album") put("albumId", item.id) }) })
    suspend fun continuation(token: String, purpose: String, playlistId: String? = null): JSONObject = when {
        route == "video" && purpose == "subscriptions" -> action("subscriptions", JSONObject().put("continuation", token))
        purpose == "local-playlist" -> {
            require(!playlistId.isNullOrBlank())
            action("playlist-items", JSONObject().put("continuation", token).put("playlistId", playlistId))
        }
        else -> action("continue", JSONObject().put("continuation", token).put("continuationPurpose", purpose))
    }
    suspend fun createPlaylist(name: String, operationId: String) = api.post(route,
        JSONObject().put("action", "create-playlist").put("name", name), operationId)
    suspend fun action(name: String, fields: JSONObject = JSONObject()): JSONObject = api.post(route, fields.put("action", name))
}
