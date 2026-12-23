package com.vysp3r.anthology.features.media

import com.vysp3r.anthology.MusicRecordingFallback
import com.vysp3r.anthology.RecommendationFeedback
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Device-local queue fields. Each insertion has an identity even if the same song appears twice. */
internal object MusicAutoplay {
    const val batchSize = 10
    const val queueLimit = 500
    const val recentLimit = 32
    private val occurrence = Regex("[a-f0-9-]{36}")

    fun copyQueueFields(from: JSONObject, to: JSONObject) {
        for (field in listOf("queueOccurrence", "autoplayOrigin")) {
            from.optString(field).takeIf(occurrence::matches)?.let { to.put(field, it) }
        }
    }

    /** Build owned rows once, off the main thread. Never modify a published queue. */
    fun playbackQueue(items: Iterable<MediaEntry>): JSONArray {
        val used = hashSetOf<String>()
        return JSONArray().apply {
            for (item in items) {
                require(item.playable)
                val track = MediaDocuments.musicQueueItem(item)
                if (!track.has("queueOccurrence") || !used.add(track.getString("queueOccurrence")))
                    track.put("queueOccurrence", UUID.randomUUID().toString().also { used.add(it) })
                put(track)
            }
        }
    }

    fun withOccurrences(queue: JSONArray): JSONArray {
        val used = hashSetOf<String>()
        val result = JSONArray()
        for (i in 0 until queue.length()) {
            val track = queue.getJSONObject(i)
            val key = track.optString("queueOccurrence")
            result.put(if (occurrence.matches(key) && used.add(key)) track
                else JSONObject(track, track.keys().asSequence().toList().toTypedArray())
                    .put("queueOccurrence", UUID.randomUUID().toString().also { used.add(it) }))
        }
        return result
    }

    fun suggested(track: JSONObject) = track.has("autoplayOrigin") || track.optString("queueSource") == "autoplay"
    fun origin(track: JSONObject) = track.optString("autoplayOrigin", track.getString("queueOccurrence"))

    fun entry(song: MediaEntry, origin: String): JSONObject = MediaDocuments.musicQueueItem(song).apply {
        remove("manifestKey")
        put("queueOccurrence", UUID.randomUUID().toString())
        put("autoplayOrigin", origin)
    }

    fun fresh(current: List<MediaEntry>, anchor: List<MediaEntry>, known: List<MediaEntry>,
        library: JSONObject, excluded: Set<String>): List<MediaEntry> {
        val shared = anchor.mapTo(hashSetOf()) { it.id }
        val eligible = current.sortedByDescending { it.id in shared } + anchor
        val knownRecordings = known.mapNotNull { recording(it) }
        val selected = mutableListOf<MediaEntry>()
        for (item in eligible.distinctBy { it.id }) {
            if (item.id in excluded || !allowed(item, library)) continue
            val candidateRecording = recording(item)
            if (candidateRecording != null && (knownRecordings.any(candidateRecording::matches) ||
                    selected.any { previous -> recording(previous)?.let(candidateRecording::matches) == true })) continue
            selected.add(item)
            if (selected.size == batchSize) break
        }
        return selected
    }

    fun replay(current: MediaEntry, candidates: List<MediaEntry>, recent: Set<String>, library: JSONObject,
        unavailable: Set<String>): MediaEntry? {
        val currentRecording = recording(current)
        val age = recent.withIndex().associate { it.value to it.index }
        return (candidates.distinctBy { it.id }.filter {
            it.id != current.id && !(currentRecording != null && recording(it)?.let(currentRecording::matches) == true)
        }.sortedBy { age[it.id] ?: -1 } + current).firstOrNull { it.id !in unavailable && allowed(it, library) }
    }

    fun allowed(item: MediaEntry, library: JSONObject) =
        item.playable && item.type != "live" && !item.source.optBoolean("isLive") &&
            RecommendationFeedback.allowed(item.source, library, "music")

    private fun recording(item: MediaEntry) = MusicRecordingFallback.read(MediaDocuments.musicQueueItem(item))

    /** Trim only generated entries behind the current song. Preserve the exact active occurrence. */
    fun append(queue: JSONArray, index: Int, additions: List<JSONObject>): Pair<JSONArray, Int>? {
        if (additions.isEmpty()) return null
        val tracks = MediaDocuments.objects(queue)
        val past = tracks.indices.filter { it < index && suggested(tracks[it]) }
        val count = maxOf(0, past.size - recentLimit, tracks.size + additions.size - queueLimit)
        val removed = past.take(count).toSet()
        val retained = tracks.filterIndexed { position, _ -> position !in removed }
        val next = additions.take((queueLimit - retained.size).coerceAtLeast(0))
        return if (next.isEmpty()) null else JSONArray(retained + next) to (index - removed.size)
    }
}
