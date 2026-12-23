package com.vysp3r.anthology.features.media

import androidx.compose.runtime.*
import androidx.compose.foundation.lazy.LazyListState
import com.vysp3r.anthology.ui.ScreenMemoryKey
import org.json.JSONObject

internal data class MediaViewState(val title: String, val items: List<MediaEntry>, val continuation: String, val purpose: String, val collection: MediaEntry?, val sections: List<Pair<String, List<MediaEntry>>>, val scrollIndex: Int, val scrollOffset: Int, val focusedId: String, val destination: String, val consumedCursors: Set<String>, val autoContinue: Boolean, val metadata: JSONObject = JSONObject(), val submitted: String = "", val resultType: String = "", val filterQuery: String = "")

/** Profile/session-owned browsing only. Requests, editors, credentials and playback stay outside. */
internal class MediaBrowseState(route: String, offlineReadOnly: Boolean, filter: String, sort: String, initialMusicExpanded: Boolean) {
    companion object { val Key = ScreenMemoryKey<MediaBrowseState>() }
    var heading by mutableStateOf(if (route == "music") "Music" else "Videos")
    var committedQuery by mutableStateOf("")
    var query by mutableStateOf("")
    var localQuery by mutableStateOf("")
    var browseMetadata by mutableStateOf(JSONObject())
    var destination by mutableStateOf(if (offlineReadOnly) "library" else if (route == "music") "library" else "subscriptions")
    var searchType by mutableStateOf("")
    var libraryFilter by mutableStateOf(filter)
    var librarySort by mutableStateOf(sort)
    var downloadedItems by mutableStateOf<List<MediaEntry>?>(null)
    var cachedItems by mutableStateOf<List<MediaEntry>?>(null)
    var musicLibrary by mutableStateOf<JSONObject?>(null)
    var deviceItems by mutableStateOf<Map<String, MediaEntry>?>(null)
    var entries by mutableStateOf(emptyList<MediaEntry>())
    var artistSections by mutableStateOf(emptyList<Pair<String, List<MediaEntry>>>())
    var watched by mutableStateOf(emptyMap<String, JSONObject>())
    val browseListState = androidx.compose.foundation.lazy.LazyListState()
    var token by mutableStateOf("")
    var continuationPurpose by mutableStateOf("")
    var consumedCursors: Set<String> = emptySet()
    var autoContinue by mutableStateOf(true)
    var musicQueueExpanded by mutableStateOf(false)
    var expandedMusic by mutableStateOf(initialMusicExpanded)
    var activeCollection by mutableStateOf<MediaEntry?>(null)
    val history = mutableStateListOf<MediaViewState>()
    var lastFocus by mutableStateOf("")
    val rowAnchors = object : LinkedHashMap<List<String>,String>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<List<String>,String>?) = size > 32
    }
    var browseLoaded by mutableStateOf(false)
    val libraryListStates = musicLibraryFilters.associate { (filter, _) -> filter to LazyListState() }
}
