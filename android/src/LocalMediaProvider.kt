package com.vysp3r.anthology

import android.content.Context
import com.vysp3r.anthology.local.LocalLibrary
import com.vysp3r.anthology.local.SearchQueries
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.exceptions.AccountTerminatedException
import org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException
import org.schabi.newpipe.extractor.exceptions.PaidContentException
import org.schabi.newpipe.extractor.exceptions.PrivateContentException
import org.schabi.newpipe.extractor.exceptions.YoutubeMusicPremiumContentException
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.Stream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.SubtitlesStream
import org.schabi.newpipe.extractor.stream.VideoStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

internal class PublicPlaybackConnectionFailure : IOException("Could not reach the public media provider. Check the connection and retry.")
internal class PublicMusicUnavailable : IOException("This song is unavailable for public playback.")

/** Blocking public-provider boundary; invoke on an IO dispatcher.
 * Only public queries/identities leave the device. Library state stays local.
 */
class LocalMediaProvider(context: Context) {
    private val context = context.applicationContext
    init { initialize() }
    fun request(surface: String, body: JSONObject): JSONObject {
        if (!com.vysp3r.anthology.security.OfflineContent.connected(context)) throw IOException("Connect to the internet to access public media.")
        require(surface in setOf("music", "video"))
        if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
        return try {
            when (body.optString("action")) {
                "search" -> search(surface, body.getString("query"), body.optString("type"))
                "live-search-suggestions" -> liveSearchSuggestions(body.getString("query"))
                "browse" -> browse(surface, body.getString("browseId"), body.optString("kind"), body.optString("tab", "videos"), body.optString("sort", "newest"))
                "subscription-page" -> channelPage(surface, body.getString("browseId"), body.optString("title", body.getString("browseId")), "videos", "newest", body.optString("providerCursor").takeIf { it.isNotBlank() && it != "null" })
                "continue" -> continuation(surface, body.getString("continuation"))
                "details", "detail", "watch", "video-details" -> details(surface, mediaId(body))
                "related", "radio", "recommendations" -> related(surface, mediaId(body))
                "formats" -> formats(surface, body)
                "visual" -> formats(surface, body).put("sourceId", mediaId(body))
                "thumbnails", "channel-artwork", "artwork" -> artworkResponse(surface, body)
                "durations" -> durations(body)
                "prepare", "renew", "download" -> if (surface == "music" && body.optString("purpose") == "playback" &&
                    body.optString("action") != "download") prepareMusicPlayback(body) else prepare(surface, body)
                "dash" -> dash(surface, body)
                "captions" -> captionTracks(stream(mediaId(body), body.optBoolean("refresh")))
                "caption" -> caption(body)
                "top-comments" -> {
                    require(surface == "video")
                    PublicWatchComments.page(mediaId(body), body.optString("continuation"))
                }
                "storyboards" -> storyboards(body)
                else -> throw IOException("Unsupported public media operation")
            }
        } catch (cancelled: java.io.InterruptedIOException) { throw cancelled }
        catch (_: InterruptedException) { Thread.currentThread().interrupt(); throw java.io.InterruptedIOException() }
        catch (restricted: PublicMusicAgeRestricted) { throw restricted }
        catch (unavailable: PublicMusicUnavailable) { throw unavailable }
        catch (invalid: IllegalArgumentException) { throw invalid }
        catch (failure: ProviderStepException) {
            throw IOException("Public media is unavailable. Check the connection and retry.", IOException(failure.message))
        }
        catch (failure: Exception) {
            if (surface == "video" && body.optString("action") in setOf("formats", "dash") &&
                generateSequence<Throwable>(failure) { it.cause }.take(8).any {
                    it is java.net.SocketException || it is java.net.SocketTimeoutException || it is java.net.UnknownHostException
                }) throw PublicPlaybackConnectionFailure()
            // Extractor exceptions may contain signed URLs and request bodies.
            val types = generateSequence<Throwable>(failure) { it.cause }.take(8)
                .map { it.javaClass.simpleName }.joinToString("/")
            throw IOException("Public media is unavailable. Check the connection and retry.", IOException("public-provider: $types"))
        }
    }

    private fun search(surface: String, query: String, category: String): JSONObject {
        require(query.isNotBlank() && query.length <= 1024)
        if (surface == "music" && category.isBlank()) return mixedMusicSearch(query)
        val filter = if (surface == "music") when (category) {
            "video", "videos", "music-video" -> "music_videos"
            "artists", "artist" -> "music_artists"
            "albums", "album" -> "music_albums"
            "playlists", "playlist" -> "music_playlists"
            else -> "music_songs"
        } else when (category) {
            "video", "videos" -> "videos"
            "channel", "channels" -> "channels"
            "playlist", "playlists" -> "playlists"
            else -> "all"
        }
        val handler = service.searchQHFactory.fromQuery(query, listOf(filter), "")
        fun next(cursor: Page): JSONObject {
            val result = SearchInfo.getMoreItems(service, handler, cursor)
            return page(surface, result.items, result.nextPage, result.errors.isEmpty(), category, ::next)
        }
        val result = SearchInfo.getInfo(service, handler)
        return page(surface, result.relatedItems, result.nextPage, result.errors.isEmpty(), category, ::next)
    }

    private fun liveSearchSuggestions(query: String): JSONObject {
        require(query.length >= 2 && SearchQueries.valid(query))
        if (!LocalLibrary(context).use { it.liveSearchSuggestionsEnabled() }) return JSONObject()
        val values = service.suggestionExtractor.suggestionList(query).asSequence().map(String::trim)
            .filter { SearchQueries.valid(it) }.distinct().take(8).toList()
        return JSONObject().put("suggestions", JSONArray(values))
    }

    private fun mixedMusicSearch(query: String): JSONObject {
        val categories = listOf("songs", "artists", "albums", "playlists", "videos")
        val futures = discovery.invokeAll(categories.map { category -> java.util.concurrent.Callable { search("music", query, category) } },
            45, java.util.concurrent.TimeUnit.SECONDS)
        val shelves = JSONArray(); val flattened = JSONArray(); var partial = false
        categories.forEachIndexed { index, category ->
            val result = runCatching { futures[index].get() }.getOrNull()
            if (result == null) partial = true else {
                val rows = objects(result.getJSONArray("items")).take(12)
                if (rows.isNotEmpty()) shelves.put(JSONObject().put("title", category.replaceFirstChar { it.uppercase() }).put("items", JSONArray(rows)))
                rows.forEach { flattened.put(it) }
            }
        }
        if (flattened.length() == 0) throw IOException("Public Music search is unavailable")
        // Mixed discovery is a bounded overview. Selecting a category exposes its
        // normal provider continuation without repeating or inventing a cursor.
        return JSONObject().put("items", flattened).put("shelves", shelves).put("complete", false)
            .put("partial", partial).put("continuation", "").put("summary", true)
    }

    private fun browse(surface: String, identity: String, kind: String, requestedTab: String = "videos", sort: String = "newest"): JSONObject {
        val id = identity.removePrefix("channel/")
        if (surface == "music" && kind == "album" && id.startsWith("MPRE")) return musicCatalog(id)
        if (kind in setOf("artist", "channel")) {
            val url = PublicPlaybackPolicy.creatorAddress(id)
            val channel = providerStep("creator-metadata") { ChannelInfo.getInfo(service, url) }
            // Topic/artist channels can legitimately have no video-site tabs.
            // Their public Music catalog remains available without an account.
            if (surface == "music" && kind == "artist" && channel.tabs.isEmpty())
                return musicCatalog(channel.id.removePrefix("channel/")).put("title", channel.name).put("artwork", artwork(channel.avatars))
            val tab = providerStep("creator-tabs") {
                channel.tabs.firstOrNull { requestedTab in it.contentFilters }
                    ?: channel.tabs.firstOrNull() ?: throw IOException("Creator has no public media")
            }
            fun next(cursor: Page): JSONObject {
                val result = ChannelTabInfo.getMoreItems(service, tab, cursor)
                return page(surface, result.items, result.nextPage, result.errors.isEmpty(), "", ::next)
            }
            val selected = tab.contentFilters.firstOrNull().orEmpty()
            val response = if (selected in setOf("videos", "livestreams"))
                channelPage(surface, channel.id.removePrefix("channel/"), channel.name, selected, sort)
            else {
                require(sort == "newest") { "This channel tab does not offer the selected order" }
                val result = providerStep("creator-items") { ChannelTabInfo.getInfo(service, tab) }
                page(surface, result.relatedItems, result.nextPage, result.errors.isEmpty(), "", ::next).put("sorts", JSONArray().put("newest"))
            }
            return response
                .put("title", channel.name).put("id", channel.id.removePrefix("channel/")).put("description", channel.description)
                .put("artwork", artwork(channel.avatars))
                .put("tabs", JSONArray(channel.tabs.flatMap { it.contentFilters }.distinct().filter { it in setOf("videos", "livestreams", "playlists") }))
                .put("selectedTab", selected)
        }
        require(id.matches(Regex("[A-Za-z0-9_.-]{1,256}")))
        val url = "https://www.youtube.com/playlist?list=$id"
        val playlist = PlaylistInfo.getInfo(service, url)
        fun next(cursor: Page): JSONObject {
            val result = PlaylistInfo.getMoreItems(service, url, cursor)
            return page(surface, result.items, result.nextPage, result.errors.isEmpty(), "playlist-snapshot", ::next)
        }
        return page(surface, playlist.relatedItems, playlist.nextPage, playlist.errors.isEmpty(), "playlist-snapshot", ::next)
            .put("title", playlist.name).put("id", id).put("kind", kind)
            .put("totalItems", playlist.streamCount).put("artwork", artwork(playlist.thumbnails))
    }

    private fun channelPage(surface: String, channel: String, name: String, tab: String, sort: String, cursor: String? = null): JSONObject {
        val result = providerStep("creator-items") { PublicChannelBrowse.fetch(channel, name, tab, sort, cursor) }
        val values = JSONArray()
        for (item in result.items) {
            if (item is StreamInfoItem && (item.isShortFormContent || !PublicBrowsePolicy.available(item.contentAvailability?.name ?: "UNKNOWN"))) continue
            normalize(surface, item)?.let(values::put)
        }
        val token = result.cursor?.let { providerCursor -> UUID.randomUUID().toString().also { local ->
            synchronized(cursors) { cursors[local] = Cursor(surface, System.currentTimeMillis()) { channelPage(surface, channel, name, tab, sort, providerCursor) } }
        } }.orEmpty()
        return JSONObject().put("items", values).put("continuation", token).put("continuationPurpose", "browse")
            .put("providerCursor", result.cursor ?: JSONObject.NULL).put("complete", result.cursor == null)
            .put("snapshotSafe", result.safe).put("sourceCount", result.items.size)
            .put("providerWarnings", JSONArray(result.warnings))
            .put("sorts", JSONArray(result.sorts)).put("selectedSort", result.selected)
    }

    private fun musicCatalog(id: String): JSONObject = providerStep("music-catalog") {
        require(id.matches(Regex("(?:UC|MPRE)[A-Za-z0-9_-]{2,248}")))
        MusicCatalogParser.parse(id, publicMusicRequest("browse", JSONObject().put("browseId", id)))
    }

    private fun publicMusicRequest(endpoint: String, body: JSONObject): JSONObject {
        val client = JSONObject().put("clientName", "WEB_REMIX")
            .put("clientVersion", org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper.getYoutubeMusicClientVersion())
            .put("hl", "en-GB").put("gl", "US").put("platform", "DESKTOP").put("utcOffsetMinutes", 0)
        body.put("context", JSONObject().put("client", client))
        val response = NewPipe.getDownloader().postWithContentTypeJson(
            "https://music.youtube.com/youtubei/v1/$endpoint?prettyPrint=false",
            org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper.getYoutubeMusicHeaders(),
            body.toString().toByteArray(Charsets.UTF_8))
        if (response.responseCode() != 200) throw IOException("Public Music lookup is unavailable")
        return JSONObject(response.responseBody())
    }

    private fun page(surface: String, source: List<InfoItem>, next: Page?, safe: Boolean,
        category: String, loader: (Page) -> JSONObject): JSONObject {
        val rows = JSONArray(); var snapshotSafe = safe && source.size <= 500
        for (item in source.take(500)) {
            if (item is StreamInfoItem && item.isShortFormContent) continue
            if (item is StreamInfoItem && !PublicBrowsePolicy.available(item.contentAvailability?.name ?: "UNKNOWN") && category != "playlist-snapshot") continue
            val normalized = normalize(surface, item, category)
            if (normalized == null) snapshotSafe = false else rows.put(normalized)
        }
        val more = Page.isValid(next)
        val token = if (more) UUID.randomUUID().toString().also {
            synchronized(cursors) { cursors[it] = Cursor(surface, System.currentTimeMillis(), { loader(next!!) }) }
        } else ""
        return JSONObject().put("items", rows).put("continuation", token).put("continuationPurpose", "browse")
            .put("complete", !more).put("snapshotSafe", snapshotSafe).put("sourceCount", source.size)
    }

    private fun continuation(surface: String, token: String): JSONObject {
        val cursor = synchronized(cursors) { cursors[token] } ?: throw IOException("Browse results expired. Search again.")
        require(cursor.surface == surface)
        if (System.currentTimeMillis() - cursor.created > 30 * 60_000) throw IOException("Browse results expired. Search again.")
        return cursor.load()
    }

    private fun normalize(surface: String, item: InfoItem, category: String = ""): JSONObject? {
        val kind: String; val id: String
        try {
            when (item) {
                is StreamInfoItem -> { kind = if (surface == "music" && category in setOf("video", "videos", "music-video")) "music-video" else if (surface == "music") "song" else "video"; id = service.streamLHFactory.getId(item.url) }
                is ChannelInfoItem -> { kind = if (surface == "music") "artist" else "channel"; id = creatorId(item.url) }
                is PlaylistInfoItem -> { kind = if (category in setOf("albums", "album")) "album" else "playlist"; id = service.playlistLHFactory.getId(item.url) }
                else -> return null
            }
        } catch (_: Exception) { return null }
        val artist = when (item) { is StreamInfoItem -> item.uploaderName; is PlaylistInfoItem -> item.uploaderName; else -> item.name }
        return JSONObject().put("id", id).put("type", kind).put("title", item.name)
            .put("artist", artist).put("author", artist).put("artwork", artwork(item.thumbnails)).put("available", item !is StreamInfoItem || PublicBrowsePolicy.available(item.contentAvailability?.name ?: "UNKNOWN")).apply {
                if (item is StreamInfoItem) {
                    put("durationSeconds", item.duration.coerceAtLeast(0)); put("isLive", ongoingLive(item.streamType.name))
                    put("channelVerified", item.isUploaderVerified).put("channelArtwork", artwork(item.uploaderAvatars))
                    item.uploadDate?.instant?.toEpochMilli()?.takeIf { it > 0 }?.let { put("publishedAt", it) }
                    item.textualUploadDate?.takeIf { it.isNotBlank() }?.let { put("publishedText", it.take(256)) }
                    if (item.viewCount >= 0) put("viewCountText", item.viewCount.toString())
                    runCatching { creatorId(item.uploaderUrl) }.getOrNull()?.let {
                        put("artistId", it); put("channelId", it)
                        put("artists", JSONArray().put(JSONObject().put("id", it).put("name", artist)))
                    }
                }
            }
    }

    private fun stream(media: String, refresh: Boolean = false, retryCancelled: Boolean = true): StreamInfo {
        require(media.matches(Regex("[A-Za-z0-9_-]{11}")))
        val pending = java.util.concurrent.CompletableFuture<StreamInfo>()
        val existing = synchronized(streams) {
            if (!refresh) streams[media]?.takeIf { System.currentTimeMillis() - it.first < 5 * 60_000 }?.let { return it.second }
            streamRequests.putIfAbsent(media, pending)
        }
        if (existing != null) {
            try { return existing.get() }
            catch (failure: java.util.concurrent.ExecutionException) {
                val cause = failure.cause ?: failure
                if (retryCancelled && cause is InterruptedException) return stream(media, refresh, retryCancelled = false)
                throw cause
            }
        }
        try {
            val result = StreamInfo.getInfo(service, "https://www.youtube.com/watch?v=$media")
            if (result.isShortFormContent) throw IOException("Shorts are excluded")
            synchronized(streams) { streams[media] = System.currentTimeMillis() to result }
            pending.complete(result)
            return result
        } catch (failure: Throwable) {
            synchronized(streams) { streamRequests.remove(media, pending) }
            pending.completeExceptionally(if (Thread.currentThread().isInterrupted) InterruptedException() else failure)
            throw failure
        } finally {
            synchronized(streams) { streamRequests.remove(media, pending) }
        }
    }

    private fun item(surface: String, stream: StreamInfo): JSONObject = JSONObject()
        .put("id", stream.id).put("type", if (surface == "music") "song" else "video")
        .put("title", stream.name).put("artist", stream.uploaderName).put("author", stream.uploaderName)
        .put("durationSeconds", stream.duration.coerceAtLeast(0)).put("isLive", ongoingLive(stream.streamType.name))
        .put("channelVerified", stream.isUploaderVerified).put("channelArtwork", artwork(stream.uploaderAvatars))
        .put("artwork", artwork(stream.thumbnails)).apply {
            runCatching { creatorId(stream.uploaderUrl) }.getOrNull()?.let { put("artistId", it); put("channelId", it) }
        }

    private fun details(surface: String, media: String): JSONObject {
        val info = stream(media)
        val related = related(surface, media).getJSONArray("items")
        return JSONObject().put("item", item(surface, info)).put("description", info.description.content)
            .put("chapters", JSONArray(info.streamSegments.take(500).map {
                JSONObject().put("title", it.title).put("startSeconds", it.startTimeSeconds)
            })).put("items", related).put("related", related)
    }

    private fun artworkResponse(surface: String, body: JSONObject): JSONObject {
        val rows = JSONArray()
        val media = body.optJSONArray("mediaIds")
        if (media != null) for (index in 0 until minOf(media.length(), 100)) {
            val id = media.optString(index)
            if (id.matches(Regex("[A-Za-z0-9_-]{11}"))) rows.put(JSONObject().put("id", id).put("artwork", "https://i.ytimg.com/vi/$id/hqdefault.jpg"))
        }
        val channels = body.optJSONArray("channelIds")
        if (channels != null) for (index in 0 until minOf(channels.length(), 20)) {
            val id = channels.optString(index)
            if (id.matches(Regex("UC[A-Za-z0-9_-]{2,126}"))) runCatching {
                val info = ChannelInfo.getInfo(service, "https://www.youtube.com/channel/$id")
                rows.put(JSONObject().put("id", id).put("artwork", artwork(info.avatars)))
            }
        }
        val items = body.optJSONArray("items")
        if (items != null) for (index in 0 until minOf(items.length(), 20)) items.optJSONObject(index)?.let { requested ->
            val id = requested.optString("id")
            when (requested.optString("type")) {
                "song", "video", "music-video" -> if (id.matches(Regex("[A-Za-z0-9_-]{11}")))
                    rows.put(JSONObject().put("id", id).put("artwork", "https://i.ytimg.com/vi/$id/hqdefault.jpg"))
                "artist", "channel", "album", "playlist" -> runCatching {
                    val value = browse(surface, id, requested.optString("type"))
                    rows.put(JSONObject().put("id", id).put("artwork", value.optString("artwork")))
                }
            }
        }
        return JSONObject().put("artwork", rows)
    }

    private fun durations(body: JSONObject): JSONObject {
        val result = JSONArray(); val ids = body.optJSONArray("mediaIds") ?: JSONArray()
        // Discovery already carries durations. Enrichment reuses resolved metadata without
        // extracting an entire screen's playback formats as a background side effect.
        for (index in 0 until minOf(ids.length(), 100)) {
            val id = ids.optString(index)
            val cached = synchronized(streams) { streams[id]?.second }
            if (cached != null && cached.duration > 0) result.put(JSONObject().put("id", id).put("durationSeconds", cached.duration))
        }
        return JSONObject().put("durations", result)
    }

    private fun related(surface: String, media: String): JSONObject {
        val rows = JSONArray(stream(media).relatedItems.take(100).filterNot { it is StreamInfoItem && it.isShortFormContent }
            .mapNotNull { normalize(surface, it) })
        val filtered = LocalLibrary(context).use { RecommendationFeedback.filter(rows, it.bootstrap(surface), surface, setOf(media)) }
        return JSONObject().put("items", filtered).put("complete", true)
    }

    private fun captionTracks(info: StreamInfo): JSONObject = JSONObject().put("captions", JSONArray(info.subtitles.take(64).mapNotNull { track ->
        if (!PublicPlaybackPolicy.captionAddress(track.content)) null else JSONObject()
            .put("id", captionIdentity(track))
            .put("language", track.languageTag).put("label", track.displayLanguageName)
            .put("automatic", track.isAutoGenerated).put("mimeType", captionMime(track))
    }))

    private fun captionMime(track: SubtitlesStream) = track.format?.mimeType ?: "application/ttml+xml"

    private fun captionIdentity(track: SubtitlesStream) = PublicPlaybackPolicy.captionIdentity(
        track.languageTag, track.isAutoGenerated, track.displayLanguageName, captionMime(track))

    private fun caption(body: JSONObject): JSONObject {
        // Refresh metadata on each user selection; signed caption URLs never enter disk storage.
        val (track, content) = captionDocument(body, refresh = true)
        return JSONObject().put("manifestUrl", LocalMediaStreams.manifest(content)).put("mimeType", captionMime(track))
            .put("language", track.languageTag).put("label", track.displayLanguageName).put("automatic", track.isAutoGenerated)
    }

    private fun captionDocument(body: JSONObject, refresh: Boolean): Pair<SubtitlesStream, ByteArray> {
        val info = stream(mediaId(body), refresh)
        val requested = body.getString("trackId")
        val track = info.subtitles.take(64).firstOrNull { captionIdentity(it) == requested }
            ?: throw IOException("Captions are no longer available. Select another track.")
        require(PublicPlaybackPolicy.captionAddress(track.content))
        val response = NewPipe.getDownloader().get(track.content)
        if (response.responseCode() != 200) throw IOException("Captions expired or unavailable. Try selecting the track again.")
        val content = response.responseBody().toByteArray(Charsets.UTF_8)
        require(content.size in 1..2_097_152) { "Caption response is invalid" }
        return track to content
    }

    private fun storyboards(body: JSONObject): JSONObject {
        val boards = stream(mediaId(body)).previewFrames.take(8).mapNotNull { board ->
            val urls = board.urls.filter { PublicArtwork.allowed(it) }
            if (urls.isEmpty() || board.frameWidth <= 0 || board.frameHeight <= 0 || board.durationPerFrame <= 0) null else JSONObject()
                .put("urls", JSONArray(urls)).put("width", board.frameWidth).put("height", board.frameHeight)
                .put("columns", board.framesPerPageX).put("rows", board.framesPerPageY)
                .put("count", board.totalCount).put("interval", board.durationPerFrame)
        }
        return JSONObject().put("storyboards", JSONArray(boards))
    }

    private fun formats(surface: String, body: JSONObject): JSONObject {
        val info = stream(mediaId(body), body.optBoolean("refresh"))
        val all = (info.audioStreams + info.videoStreams + info.videoOnlyStreams).mapNotNull { format(info.id, it) }.toMutableList()
            .distinctBy { it.getInt("itag") }.toMutableList()
        val live = ongoingLive(info.streamType.name)
        if (live && body.optString("purpose") == "download") throw IOException("Ongoing live streams cannot be downloaded. Try again after the recording is complete.")
        // Finite fragments reported by a live extractor are not complete recordings.
        if (live) all.clear()
        if (live && body.optString("purpose") != "download") {
            listOf("hls" to info.hlsUrl, "dash" to info.dashMpdUrl).forEachIndexed { index, (protocol, address) ->
                if (LocalMediaStreams.allowed(address)) all.add(JSONObject().put("itag", 900000 + index).put("formatId", (900000 + index).toString())
                    .put("isLive", true).put("protocol", protocol).put("contentLength", -1).put("hasAudio", true).put("hasVideo", true)
                    .put("height", 0).put("relay", address).put("handle", LocalMediaStreams.register(address))
                    .put("mimeType", if (protocol == "hls") "application/x-mpegURL" else "application/dash+xml").put("qualityLabel", "Live · adaptive"))
            }
        }
        return JSONObject().put("item", item(surface, info)).put("formats", JSONArray(all)).put("durationSeconds", info.duration)
            .put("isLive", live).put("captions", captionTracks(info).getJSONArray("captions"))
    }

    private fun prepareMusicPlayback(body: JSONObject): JSONObject {
        val id = mediaId(body)
        val alternateId = body.optString("playbackSourceId")
        if (body.optString("action") == "renew") {
            val resolution = JSONObject().put("mediaId", id).put("refresh", true)
            if (alternateId.isNotBlank()) {
                if (!MusicRecordingFallback.verified(id, alternateId)) throw PublicMusicAgeRestricted()
                resolution.put("mediaId", alternateId)
            }
            val selected = NativeMusicApi.selectExactFormat(formats("music", resolution), body)
            if (alternateId.isNotBlank()) selected.put("playbackSourceId", alternateId)
            return JSONObject().put("selected", selected)
        }
        val original = try {
            formats("music", body)
        } catch (failure: Exception) {
            val causes = generateSequence<Throwable>(failure) { it.cause }.take(8).toList()
            if (causes.any { it is PrivateContentException || it is PaidContentException ||
                    it is YoutubeMusicPremiumContentException || it is GeographicRestrictionException ||
                    it is AccountTerminatedException }) throw PublicMusicUnavailable()
            if (causes.none { it is org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException }) throw failure
            return musicRecordingFallback(id, body)
        }
        val selected = NativeMusicApi.playbackAudioFormat(original, body.optString("quality"))
        return original.put("selected", selected)
    }

    private fun musicRecordingFallback(id: String, body: JSONObject): JSONObject {
        val original = body.optJSONObject("item") ?: throw PublicMusicAgeRestricted()
        val requested = MusicRecordingFallback.read(original)?.takeIf { it.id == id && original.optBoolean("recordingFallbackEligible", true) }
            ?: throw PublicMusicAgeRestricted()
        val artist = original.optString("artist", original.optString("author")).take(160)
        // Same public Music Videos filter used by the pinned NewPipe search extractor.
        val search = JSONObject().put("query", "${requested.title} $artist".trim()).put("params", "Eg-KAQwIABABGAAgACgAMABqChAEEAUQAxAKEAk%3D")
        val alternate = PublicProviderDownloader.withDeadline(20_000) {
            val candidates = MusicCatalogParser.officialRecordings(publicMusicRequest("search", search)).filter(requested::matches).take(2)
            candidates.firstNotNullOfOrNull { candidate ->
                try {
                    val resolved = formats("music", JSONObject().put("mediaId", candidate.id))
                    if (resolved.optJSONObject("item")?.optString("id") != candidate.id || resolved.optBoolean("isLive") ||
                        !MusicRecordingFallback.durationMatches(requested.seconds, resolved.optDouble("durationSeconds"))) null
                    else NativeMusicApi.playbackAudioFormat(resolved, body.optString("quality")).put("playbackSourceId", candidate.id)
                } catch (cancelled: java.io.InterruptedIOException) { throw cancelled }
                catch (_: org.schabi.newpipe.extractor.exceptions.ExtractionException) { null }
                catch (_: IOException) { null }
            }
        } ?: throw PublicMusicAgeRestricted()
        MusicRecordingFallback.remember(id, alternate.getString("playbackSourceId"))
        return JSONObject().put("item", LocalLibrary.metadata(original)).put("selected", alternate)
    }

    private fun prepare(surface: String, body: JSONObject): JSONObject {
        val response = formats(surface, JSONObject(body.toString()).put("refresh", body.optString("action") == "renew" || body.optBoolean("refresh")))
        val all = objects(response.getJSONArray("formats"))
        val requested = body.optString("formatId").toIntOrNull() ?: body.optInt("itag", -1)
        val candidates = if (requested >= 0) all.filter { !it.optBoolean("isLive") && it.getInt("itag") == requested }
            else all.filter { it.optBoolean("hasAudio") && !it.optBoolean("hasVideo") && it.optString("mimeType").contains("mp4") }
        val selected = (if (body.optString("quality") == "low") candidates.minByOrNull { it.optLong("bitrate") }
            else candidates.maxByOrNull { it.optLong("bitrate") }) ?: throw IOException("No supported public stream")
        if (body.has("expectedBytes")) require(selected.getLong("contentLength") == body.getLong("expectedBytes")) { "Saved media changed; restart the download" }
        if (body.has("revision")) require(selected.getString("contentRevision") == body.getString("revision")) { "Saved media changed; restart the download" }
        val owner = NativeSecurity.localOwner(context) ?: throw IOException("Local library is not ready")
        LocalLibrary(context).use { it.remember(surface, JSONArray().put(response.getJSONObject("item"))) }
        return response.put("selected", selected).put("generation", "local-public")
            .put("deviceOwner", owner.getString(if (surface == "music") "musicOwner" else "videoOwner"))
            .put("listening", JSONObject().put("eligible", true))
    }

    private fun format(media: String, stream: Stream): JSONObject? {
        if (!stream.isUrl || !LocalMediaStreams.allowed(stream.content)) return null
        val itag = stream.itagItem ?: return null
        val length = itag.contentLength
        if (length <= 0) return null
        val video = stream is VideoStream
        val audio = stream is AudioStream || (stream is VideoStream && !stream.isVideoOnly)
        val codec = when (stream) { is AudioStream -> stream.codec; is VideoStream -> stream.codec; else -> "" }
        val mime = stream.format?.mimeType ?: if (video) "video/mp4" else "audio/mp4"
        return JSONObject().put("itag", itag.id).put("formatId", itag.id.toString()).put("contentLength", length)
            .put("contentRevision", revision(media, itag.id, length, itag.lastModified)).put("hasAudio", audio).put("hasVideo", video)
            .put("height", if (video) itag.height.coerceAtLeast(0) else 0).put("width", if (video) itag.width.coerceAtLeast(0) else 0)
            .put("bitrate", itag.bitrate.coerceAtLeast(1)).put("mimeType", mime).put("codecs", codec)
            .put("handle", LocalMediaStreams.register(stream.content)).put("relay", stream.content)
            .put("dashCapable", itag.indexEnd > itag.indexStart && itag.initEnd >= itag.initStart)
            .put("initRange", JSONObject().put("start", itag.initStart).put("end", itag.initEnd))
            .put("indexRange", JSONObject().put("start", itag.indexStart).put("end", itag.indexEnd))
    }

    private fun dash(surface: String, body: JSONObject): JSONObject {
        val response = formats(surface, body); val formats = objects(response.getJSONArray("formats"))
        val video = formats.firstOrNull { it.optInt("itag") == body.getInt("videoItag") } ?: throw IOException("Video format unavailable")
        val audio = formats.firstOrNull { it.optInt("itag") == body.getInt("audioItag") } ?: throw IOException("Audio format unavailable")
        require(video.optBoolean("dashCapable") && audio.optBoolean("dashCapable"))
        fun representation(format: JSONObject, kind: String): String {
            val init = format.getJSONObject("initRange"); val index = format.getJSONObject("indexRange")
            return "<AdaptationSet contentType=\"$kind\" mimeType=\"${xml(format.getString("mimeType"))}\"><Representation id=\"${format.getInt("itag")}\" bandwidth=\"${format.getLong("bitrate")}\" codecs=\"${xml(format.getString("codecs"))}\"><BaseURL>${xml(format.getString("relay"))}</BaseURL><SegmentBase indexRange=\"${index.getLong("start")}-${index.getLong("end")}\"><Initialization range=\"${init.getLong("start")}-${init.getLong("end")}\"/></SegmentBase></Representation></AdaptationSet>"
        }
        val duration = response.optLong("durationSeconds").coerceAtLeast(1)
        val xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\" type=\"static\" mediaPresentationDuration=\"PT${duration}S\" minBufferTime=\"PT1.5S\" profiles=\"urn:mpeg:dash:profile:isoff-on-demand:2011\"><Period>${representation(video, "video")}${representation(audio, "audio")}</Period></MPD>"
        return JSONObject().put("selected", video).put("audio", audio).put("manifestUrl", LocalMediaStreams.manifest(xml.toByteArray(Charsets.UTF_8)))
    }

    companion object {
        private class ProviderStepException(message: String): IOException(message)
        private fun <T> providerStep(name: String, operation: () -> T): T = try { operation() }
            catch (cancelled: java.io.InterruptedIOException) { throw cancelled }
            catch (failure: Exception) {
                // Class names and fixed phase names make diagnostics useful without
                // retaining extractor messages, response bodies, or signed URLs.
                val types = generateSequence<Throwable>(failure) { it.cause }.take(8)
                    .map { it.javaClass.simpleName }.joinToString("/")
                throw ProviderStepException("$name: $types")
            }
        private val service get() = ServiceList.YouTube
        private var initialized = false
        private val discovery = java.util.concurrent.Executors.newFixedThreadPool(2) { work ->
            Thread(work, "anthology-public-discovery").apply { isDaemon = true }
        }
        private data class Cursor(val surface: String, val created: Long, val load: () -> JSONObject)
        private val cursors = object : LinkedHashMap<String, Cursor>(16, .75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Cursor>?) = size > 128
        }
        private val streams = object : LinkedHashMap<String, Pair<Long, StreamInfo>>(8, .75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, StreamInfo>>?) = size > 16
        }
        private val streamRequests = mutableMapOf<String, java.util.concurrent.CompletableFuture<StreamInfo>>()
        @Synchronized private fun initialize() {
            if (!initialized) { NewPipe.init(PublicProviderDownloader()); initialized = true }
        }
        private fun mediaId(body: JSONObject): String = body.optString("mediaId", body.optString("id"))
        private fun creatorId(address: String): String = service.channelLHFactory.getId(address).removePrefix("channel/")
        private fun artwork(images: List<Image>): String = images.filter { PublicArtwork.allowed(it.url) }
            .minByOrNull { if (it.width >= 480) it.width else 10000 - it.width }?.url.orEmpty()
        private fun objects(array: JSONArray): List<JSONObject> = (0 until array.length()).mapNotNull { array.optJSONObject(it) }
        internal fun ongoingLive(type: String) = PublicPlaybackPolicy.ongoingLive(type)
        internal fun revision(media: String, itag: Int, bytes: Long, modified: Long): String = MessageDigest.getInstance("SHA-256")
            .digest("$media|$itag|$bytes|$modified".toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        private fun xml(value: String): String = value.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")
    }
}
