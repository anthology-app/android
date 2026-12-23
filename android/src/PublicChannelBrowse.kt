package com.vysp3r.anthology

import com.grack.nanojson.JsonParser
import com.grack.nanojson.JsonWriter
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.MultiInfoItemsCollector
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfoItemExtractor
import org.schabi.newpipe.extractor.services.youtube.YoutubeChannelHelper
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.services.youtube.extractors.YoutubeStreamInfoItemExtractor
import org.schabi.newpipe.extractor.services.youtube.extractors.YoutubeStreamInfoItemLockupExtractor
import java.io.IOException

/** Public, provider-offered channel ordering. Tokens contain no credentials or stream URLs. */
internal object PublicChannelBrowse {
    data class Result(val items: List<InfoItem>, val cursor: String?, val sorts: List<String>, val selected: String, val safe: Boolean,
        val warnings: List<String> = emptyList())
    private val service get() = ServiceList.YouTube

    fun fetch(id: String, name: String, tab: String, requested: String = "newest", cursor: String? = null): Result {
        require(id.matches(Regex("UC[A-Za-z0-9_-]{2,248}")))
        require(tab in setOf("videos", "livestreams") && requested in setOf("newest", "popular", "oldest"))
        if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
        var root: JSONObject
        var sorts: Map<String, JSONObject> = emptyMap()
        var sortTraversalComplete=true
        if (cursor != null) {
            require(cursor.length in 1..16384)
            root = post(JSONObject().put("continuation", cursor))
        } else {
            // Parameters are the same tab selectors used by the pinned extractor.
            val parameters = if (tab == "videos") "EgZ2aWRlb3PyBgQKAjoA" else "EgdzdHJlYW1z8gYECgJ6AA%3D%3D"
            root = JSONObject(JsonWriter.string(YoutubeChannelHelper.getChannelResponse(id, parameters, service.localization, service.contentCountry).jsonResponse))
            val sortResult=sortEndpointsWithStatus(root)
            sorts=sortResult.first
            sortTraversalComplete=sortResult.second
            if (requested != "newest") {
                val endpoint = sorts[requested] ?: throw IOException("This channel does not offer the selected order")
                root = post(endpoint)
            }
        }
        return parsePage(root,id,name,(listOf("newest")+sorts.keys).distinct(),requested,sortTraversalComplete)
    }

    internal fun parsePage(root: JSONObject, id: String, name: String, sorts: List<String> = listOf("newest"),
        requested: String = "newest", complete: Boolean = true): Result {
        val collector = MultiInfoItemsCollector(service.serviceId)
        val scope=listScope(root)
        var safe = complete && scope.known
        val warnings=linkedSetOf<String>()
        if(!complete) warnings+="sort-traversal-limit"
        if(!scope.known) warnings+="unknown-channel-list-scope"
        val uploadUrl = "https://www.youtube.com/channel/$id"
        val itemTraversalComplete=walk(scope.content) { value ->
            val video = value.optJSONObject("videoRenderer") ?: value.optJSONObject("gridVideoRenderer")
            val lockup = value.optJSONObject("lockupViewModel")?.takeIf { it.optString("contentType") == "LOCKUP_CONTENT_TYPE_VIDEO" }
            if (video != null || lockup != null) {
                try {
                    val raw = JsonParser.`object`().from((video ?: lockup!!).toString())
                    val extractor: StreamInfoItemExtractor = if (video != null) object : YoutubeStreamInfoItemExtractor(raw, service.getTimeAgoParser(service.localization)) {
                        override fun getUploaderName() = name
                        override fun getUploaderUrl() = uploadUrl
                        override fun isUploaderVerified() = false
                    } else object : YoutubeStreamInfoItemLockupExtractor(raw, service.getTimeAgoParser(service.localization)) {
                        // Channel tiles omit the per-tile creator/avatar used by
                        // search tiles. Match the pinned channel extractor's wrapper.
                        override fun isChannelOrCoursePlaylistLockupItem() = true
                        override fun getUploaderAvatars(): List<Image> = emptyList()
                        override fun getUploaderName() = name
                        override fun getUploaderUrl() = uploadUrl
                        override fun isUploaderVerified() = false
                    }
                    collector.commit(extractor)
                } catch (failure: Exception) { safe = false; warnings+="renderer-"+failure.javaClass.simpleName.take(80) }
                false
            } else !value.has("chipCloudChipRenderer") && !value.has("chipViewModel")
        }
        val next=continuation(scope.content)
        if(!itemTraversalComplete) warnings+="item-traversal-limit"
        if(!next.second) warnings+="continuation-traversal-limit"
        for(failure in collector.errors.take(8)) {
            val method=failure.stackTrace.firstOrNull { it.className.startsWith("org.schabi.newpipe.extractor") && it.methodName.matches(Regex("get[A-Za-z]{1,60}")) }?.methodName ?: "unknown"
            warnings+="collector-"+failure.javaClass.simpleName.take(80)+"-"+method
        }
        if(collector.items.size>500) warnings+="item-cap"
        if(collector.items.isEmpty()) {
            warnings+="empty-"+scope.kind
            warnings+="root-keys-"+root.keys().asSequence().filter { it.matches(Regex("[A-Za-z][A-Za-z0-9_]{0,63}")) }.sorted().take(6).joinToString("-")
        }
        return Result(collector.items.take(500), next.first, sorts, requested,
            safe && itemTraversalComplete && next.second && collector.errors.isEmpty() && collector.items.size <= 500,
            warnings.take(16))
    }

    private fun post(fields: JSONObject): JSONObject {
        val context = JSONObject(JsonWriter.string(YoutubeParsingHelper.prepareDesktopJsonBuilder(service.localization, service.contentCountry).done()))
        for (key in listOf("continuation", "browseId", "params")) if (fields.has(key)) context.put(key, fields.getString(key))
        if (!context.has("continuation") && !context.has("browseId")) throw IOException("Unsupported channel ordering endpoint")
        val response = YoutubeParsingHelper.getJsonPostResponse("browse", context.toString().toByteArray(Charsets.UTF_8), service.localization)
        return JSONObject(JsonWriter.string(response))
    }

    internal fun sortEndpoints(root: JSONObject): Map<String, JSONObject> = sortEndpointsWithStatus(root).first

    internal fun sortEndpointsWithStatus(root: JSONObject): Pair<Map<String,JSONObject>,Boolean> {
        val result = linkedMapOf<String, JSONObject>()
        var endpointsComplete=true
        val scope=listScope(root)
        val traversalComplete=walk(scope.content) { wrapper ->
            if(mediaTile(wrapper)) false else {
            val chip = wrapper.optJSONObject("chipCloudChipRenderer") ?: wrapper.optJSONObject("chipViewModel")
            if (chip == null) true else {
                val label = text(chip.opt("text")).trim().lowercase()
                val order = when (label) { "latest", "newest" -> "newest"; "popular", "most popular" -> "popular"; "oldest" -> "oldest"; else -> null }
                if (order != null) {
                    var endpoint: JSONObject? = null
                    val endpointComplete=walk(chip) { candidate ->
                        candidate.optJSONObject("continuationCommand")?.optString("token")?.takeIf { it.length in 1..16384 }?.let {
                            endpoint = JSONObject().put("continuation", it)
                        }
                        candidate.optJSONObject("browseEndpoint")?.let { browse ->
                            if (browse.optString("browseId").matches(Regex("UC[A-Za-z0-9_-]{2,248}")) && browse.optString("params").length in 1..16384)
                                endpoint = JSONObject().put("browseId", browse.getString("browseId")).put("params", browse.getString("params"))
                        }
                        true
                    }
                    endpointsComplete=endpointsComplete && endpointComplete
                    endpoint?.let { result[order] = it }
                }
                false
            }
            }
        }
        return result to (scope.known && traversalComplete && endpointsComplete)
    }

    internal fun continuation(root: JSONObject): Pair<String?,Boolean> {
        var token: String? = null
        val scope=listScope(root)
        val complete=walk(scope.content) { value ->
            value.optJSONObject("continuationItemRenderer")?.let { item ->
                token = item.optJSONObject("continuationEndpoint")?.optJSONObject("continuationCommand")?.optString("token")
                    ?.takeIf { it.length in 1..16384 }
            }
            !mediaTile(value) && !value.has("chipCloudChipRenderer") && !value.has("chipViewModel")
        }
        return token to (scope.known && complete)
    }

    /** Sort controls and list cursors are siblings of media tiles, never tile metadata. */
    private fun mediaTile(value: JSONObject) = value.has("videoRenderer") || value.has("gridVideoRenderer") || value.has("lockupViewModel")

    private data class ListScope(val content: JSONObject, val known: Boolean, val kind: String)

    /** Parse the selected list, excluding unrelated response/entity/menu continuations. */
    private fun listScope(root: JSONObject): ListScope {
        val tabs=root.optJSONObject("contents")?.optJSONObject("twoColumnBrowseResultsRenderer")?.optJSONArray("tabs")
        if(tabs!=null) {
            val candidates=(0 until tabs.length()).mapNotNull { tabs.optJSONObject(it)?.optJSONObject("tabRenderer") }
                .filter { it.optJSONObject("content")!=null }
            val selected=candidates.firstOrNull { it.optBoolean("selected") } ?: candidates.singleOrNull()
            return if(selected!=null) ListScope(JSONObject().put("contents",selected.getJSONObject("content")),true,"selected-tab")
                else ListScope(JSONObject(),false,"missing-selected-tab")
        }
        data class Command(val items: JSONArray, val priority: Int)
        val commands=mutableListOf<Command>()
        for(key in listOf("onResponseReceivedActions","onResponseReceivedEndpoints","onResponseReceivedCommands")) {
            val actions=root.optJSONArray(key) ?: continue
            for(index in 0 until actions.length()) {
                val action=actions.optJSONObject(index) ?: continue
                val append=action.optJSONObject("appendContinuationItemsAction")
                val command=append ?: action.optJSONObject("reloadContinuationItemsCommand") ?: continue
                val items=command.optJSONArray("continuationItems") ?: continue
                val slot=command.optString("slot")
                // Sort changes can replace the header chips before replacing
                // the video body. Header continuations are not upload pages.
                val priority=when {
                    slot=="RELOAD_CONTINUATION_SLOT_BODY" -> 3
                    slot.isBlank() && append!=null -> 2
                    slot.isBlank() -> 1
                    else -> 0
                }
                if(priority>0) commands+=Command(items,priority)
            }
        }
        commands.maxByOrNull { it.priority }?.let { return ListScope(JSONObject().put("contents",it.items),true,"continuation-items") }
        // The compact normalized form also supports synthetic recorded fixtures.
        return ListScope(root,root.has("contents") || root.has("chipCloudChipRenderer") || root.has("chipViewModel"),"compact-list")
    }

    private fun text(value: Any?): String = when (value) {
        is String -> value
        is JSONObject -> value.optString("simpleText").ifBlank { value.optString("content").ifBlank {
            value.optJSONArray("runs")?.let { runs -> (0 until runs.length()).joinToString("") { runs.optJSONObject(it)?.optString("text").orEmpty() } }.orEmpty()
        } }
        else -> ""
    }

    private fun walk(root: Any?, visit: (JSONObject) -> Boolean): Boolean {
        var remaining = 20000
        var complete=true
        fun next(value: Any?, depth: Int) {
            if (depth > 40 || --remaining < 0) { complete=false; return }
            when (value) {
                is JSONObject -> if (visit(value)) for (key in value.keys()) {
                    if(remaining<=0) { complete=false; break }
                    next(value.opt(key), depth + 1)
                }
                is JSONArray -> for (index in 0 until value.length()) {
                    if(remaining<=0) { complete=false; break }
                    next(value.opt(index), depth + 1)
                }
            }
        }
        next(root, 0)
        return complete
    }
}
