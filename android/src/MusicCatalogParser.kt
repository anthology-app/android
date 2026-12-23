package com.vysp3r.anthology

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** Normalizes public Music artist/album shelves without retaining provider payloads. */
internal object MusicCatalogParser {
    fun officialRecordings(response: JSONObject): List<MusicRecordingFallback.Recording> {
        val contents = response.optJSONObject("contents") ?: return emptyList()
        val tab = objects(contents.optJSONObject("tabbedSearchResultsRenderer")?.optJSONArray("tabs"))
            .firstNotNullOfOrNull { it.optJSONObject("tabRenderer")?.optJSONObject("content") }
        val sections = objects((tab ?: contents).optJSONObject("sectionListRenderer")?.optJSONArray("contents"))
        return sections.asSequence().flatMap { objects(it.optJSONObject("musicShelfRenderer")?.optJSONArray("contents")).asSequence() }
            .mapNotNull { it.optJSONObject("musicResponsiveListItemRenderer") }.take(10)
            .filter { musicVideoType(it) in setOf("MUSIC_VIDEO_TYPE_ATV", "MUSIC_VIDEO_TYPE_OMV") }
            .mapNotNull(::item).filter { it.optString("type") == "song" && it.optBoolean("available") }
            .mapNotNull(MusicRecordingFallback::read).distinctBy { it.id }.toList()
    }

    private fun musicVideoType(value: JSONObject): String {
        val overlay = value.optJSONObject("overlay")?.optJSONObject("musicItemThumbnailOverlayRenderer")
            ?.optJSONObject("content")?.optJSONObject("musicPlayButtonRenderer")?.optJSONObject("playNavigationEndpoint")
        val title = objects(value.optJSONArray("flexColumns")).firstOrNull()?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
            ?.optJSONObject("text")
        return (listOf(overlay, value.optJSONObject("navigationEndpoint")) +
            objects(title?.optJSONArray("runs")).map { it.optJSONObject("navigationEndpoint") })
            .firstNotNullOfOrNull { it?.optJSONObject("watchEndpoint")?.optJSONObject("watchEndpointMusicSupportedConfigs")
                ?.optJSONObject("watchEndpointMusicConfig")?.optString("musicVideoType")?.takeIf(String::isNotBlank) }.orEmpty()
    }

    fun parse(id: String, response: JSONObject): JSONObject {
        val contents = response.optJSONObject("contents") ?: throw IOException("Public Music catalog has no contents")
        val root = contents.optJSONObject("singleColumnBrowseResultsRenderer")
            ?: contents.optJSONObject("twoColumnBrowseResultsRenderer") ?: throw IOException("Public Music catalog is unavailable")
        val sections = objects(root.optJSONArray("tabs")).mapNotNull {
            it.optJSONObject("tabRenderer")?.optJSONObject("content")?.optJSONObject("sectionListRenderer")
        }.flatMap { objects(it.optJSONArray("contents")) } + objects(root.optJSONObject("secondaryContents")
            ?.optJSONObject("sectionListRenderer")?.optJSONArray("contents"))
        val rows = linkedMapOf<String, JSONObject>(); val shelves = JSONArray()
        for (section in sections.take(30)) {
            val shelf = section.optJSONObject("musicShelfRenderer") ?: section.optJSONObject("musicCarouselShelfRenderer")
                ?: section.optJSONObject("musicPlaylistShelfRenderer") ?: continue
            val label = text(shelf.optJSONObject("title")).ifBlank {
                text(shelf.optJSONObject("header")?.optJSONObject("musicCarouselShelfBasicHeaderRenderer")?.optJSONObject("title"))
            }
            val normalized = objects(shelf.optJSONArray("contents")).take(500).mapNotNull { row ->
                val renderer = row.optJSONObject("musicResponsiveListItemRenderer") ?: row.optJSONObject("musicTwoRowItemRenderer")
                    ?: return@mapNotNull null
                item(renderer)
            }
            if (normalized.isNotEmpty()) {
                shelves.put(JSONObject().put("title", label).put("items", JSONArray(normalized)))
                normalized.forEach { rows.putIfAbsent(it.getString("type") + ":" + it.getString("id"), it) }
            }
        }
        if (rows.isEmpty()) throw IOException("No public music was found for this creator")
        // Artist shelves are discovery summaries rather than complete catalogs.
        return JSONObject().put("id", id).put("items", JSONArray(rows.values.take(500))).put("shelves", shelves)
            .put("complete", false).put("summary", true).put("snapshotSafe", false).put("continuation", "")
    }

    private fun item(value: JSONObject): JSONObject? {
        val flex = objects(value.optJSONArray("flexColumns")).mapNotNull {
            it.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text")
        }
        val title = text(value.optJSONObject("title")).ifBlank { text(flex.firstOrNull()) }
        if (title.isBlank()) return null
        val endpoint = value.optJSONObject("navigationEndpoint")
            ?: objects(flex.firstOrNull()?.optJSONArray("runs")).firstNotNullOfOrNull { it.optJSONObject("navigationEndpoint") }
        val video = value.optJSONObject("playlistItemData")?.optString("videoId").orEmpty().ifBlank {
            endpoint?.optJSONObject("watchEndpoint")?.optString("videoId").orEmpty()
        }
        val browse = endpoint?.optJSONObject("browseEndpoint")
        val browseId = browse?.optString("browseId").orEmpty()
        val pageType = browse?.optJSONObject("browseEndpointContextSupportedConfigs")
            ?.optJSONObject("browseEndpointContextMusicConfig")?.optString("pageType").orEmpty()
        val kind: String; val id: String
        when {
            video.matches(Regex("[A-Za-z0-9_-]{11}")) -> { kind = "song"; id = video }
            browseId.startsWith("UC") -> { kind = "artist"; id = browseId }
            browseId.startsWith("MPRE") || pageType == "MUSIC_PAGE_TYPE_ALBUM" -> { kind = "album"; id = browseId.removePrefix("VL") }
            browseId.startsWith("VL") -> { kind = "playlist"; id = browseId.removePrefix("VL") }
            else -> return null
        }
        if (!id.matches(Regex("[A-Za-z0-9_-]{2,256}"))) return null
        val subtitle = value.optJSONObject("subtitle") ?: flex.getOrNull(1)
        val creators = objects(subtitle?.optJSONArray("runs")).mapNotNull { run ->
            val creatorId = run.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId").orEmpty()
            val name = run.optString("text").trim()
            if (creatorId.startsWith("UC") && name.isNotBlank()) JSONObject().put("id", creatorId).put("name", name) else null
        }
        val artist = creators.firstOrNull()?.optString("name").orEmpty().ifBlank { text(subtitle).substringBefore(" • ") }
        val thumbnails = value.optJSONObject("thumbnailRenderer")?.optJSONObject("musicThumbnailRenderer")?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
            ?: value.optJSONObject("thumbnail")?.optJSONObject("musicThumbnailRenderer")?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
        val image = objects(thumbnails).map { it.optString("url") }.firstOrNull(PublicArtwork::allowed).orEmpty()
        return JSONObject().put("id", id).put("type", kind).put("title", title).put("artist", artist).put("author", artist)
            .put("artists", JSONArray(creators)).put("artwork", image)
            .put("available", value.optString("musicItemRendererDisplayPolicy") != "MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT").apply {
                creators.firstOrNull()?.optString("id")?.let { put("artistId", it) }
                if (kind == "song") put("isExplicit", objects(value.optJSONArray("badges")).any {
                    it.optJSONObject("musicInlineBadgeRenderer")?.optJSONObject("icon")?.optString("iconType") == "MUSIC_EXPLICIT_BADGE"
                })
                val fixed = objects(value.optJSONArray("fixedColumns")).mapNotNull {
                    it.optJSONObject("musicResponsiveListItemFixedColumnRenderer")?.optJSONObject("text")
                }.map(::text)
                val durationCandidates = fixed + objects(subtitle?.optJSONArray("runs")).map { it.optString("text").trim() }
                durationCandidates.firstOrNull { it.matches(Regex("[0-9]{1,2}:[0-9]{2}(?::[0-9]{2})?")) }?.let { duration ->
                    put("durationSeconds", duration.split(':').fold(0L) { total, part -> total * 60 + part.toLong() }.coerceAtMost(86400))
                }
            }
    }

    private fun objects(array: JSONArray?): List<JSONObject> = if (array == null) emptyList()
        else (0 until array.length()).mapNotNull(array::optJSONObject)
    private fun text(value: JSONObject?): String = value?.optString("simpleText").orEmpty().ifBlank {
        objects(value?.optJSONArray("runs")).joinToString("") { it.optString("text") }
    }.trim().take(2048)
}
