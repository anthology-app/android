package com.vysp3r.anthology.features.media

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.vysp3r.anthology.*
import com.vysp3r.anthology.local.LocalLibrary
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

/** No provider requests: synthetic plan ownership, formats, persisted cursors and pair completion. */
class VideoPlaylistDownloadsTest {
    internal class Fixture(val id: String = "video-playlist-${UUID.randomUUID()}") : AutoCloseable {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(base.cacheDir, id).apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = directory
            override fun getCacheDir(): File = File(directory, "cache").apply { mkdirs() }
            override fun getDatabasePath(name: String): File = File(directory, name)
            override fun getSharedPreferences(name: String, mode: Int) = base.getSharedPreferences(id, mode)
        }
        val device = "fixture-video-playlist"
        init {
            NativeSecurity.saveGrant(context, JSONObject().put("profileId", id).put("musicOwner", "music-$id").put("videoOwner", "video-$id"))
            NativeSecurity.prefs(context).edit().putBoolean("media-enabled", true).commit()
        }
        fun descriptor(surface: String, id: String = "same-list") = JSONObject().put("surface", surface).put("kind", "local").put("id", id).put("title", "Synthetic playlist")
        fun op(action: String, surface: String = "video", id: String = "same-list", audioOnly: Boolean? = null): JSONObject =
            PlaylistDownloads.operation(context, JSONObject().put("action", action).put("deviceId", device)
                .put("descriptor", descriptor(surface,id).apply { if (audioOnly != null) put("audioOnly", audioOnly) }), this.id)
                .also { PlaylistDownloads.cancel(context) }
        fun selected(surface: String, id: String = "same-list"): Pair<JSONObject, JSONObject> {
            val state = PlaylistDownloads.states(context).single()
            val entries = state.getJSONArray("selections")
            return state to (0 until entries.length()).map(entries::getJSONObject).first { it.optString("surface", "music") == surface && it.getString("id") == id }
        }
        override fun close() {
            PlaylistDownloads.cancel(context)
            NativeSecurity.prefs(context).edit().clear().commit()
            directory.deleteRecursively()
        }
    }
    private fun manifest(format: String = "18", kind: String = "video") = JSONObject().put("mediaId", "ABCDEFGHIJK")
        .put("formatId", format).put("revision", "synthetic-revision").put("kind", kind).put("mimeType", "$kind/mp4")
        .put("chunkSize", 4).put("expectedBytes", 4)

    @Test fun videoPlansKeepDistinctOwnersAndPauseInvalidatesInFlightClaimsAcrossRestart() = Fixture().use { fixture ->
        fixture.op("enable", "music"); fixture.op("enable", "video")
        assertEquals(2, fixture.op("list").getJSONArray("selections").length())
        ManagedMediaStore(fixture.context).use { store ->
            val music = fixture.selected("music"); val video = fixture.selected("video")
            val musicArgs = PlaylistDownloads.claim(fixture.context, music.first, music.second, manifest("140", "audio"), store)
            val videoArgs = PlaylistDownloads.claim(fixture.context, video.first, video.second, manifest(), store)
            assertTrue(musicArgs.getString("key").startsWith("music-${fixture.id}|"))
            assertTrue(videoArgs.getString("key").startsWith("video-${fixture.id}|"))
            fixture.op("pause")
            assertFalse(PlaylistDownloads.active(fixture.context, video.first, video.second))
            assertTrue(runCatching { PlaylistDownloads.claim(fixture.context, video.first, video.second, manifest(), store) }.exceptionOrNull() is java.io.InterruptedIOException)
            assertTrue(fixture.op("list").getJSONArray("selections").let { rows -> (0 until rows.length()).map(rows::getJSONObject).first { it.getString("surface") == "video" }.getBoolean("paused") })
            fixture.op("resume")
            val resumed = fixture.selected("video")
            assertTrue(PlaylistDownloads.active(fixture.context, resumed.first, resumed.second))
            assertEquals(1, resumed.second.getJSONArray("keys").length())
            fixture.op("remove", "music")
            assertTrue(store.operation("get", videoArgs) is JSONObject)
            assertEquals(JSONObject.NULL, store.operation("get", musicArgs))
        }
    }

    @Test fun sharedVideoClaimsAndManualPromotionSurvivePlanRemovalAndCompleteSnapshotReconciliation() = Fixture().use { fixture ->
        fixture.op("enable", id = "first"); fixture.op("enable", id = "second")
        ManagedMediaStore(fixture.context).use { store ->
            val first = fixture.selected("video", "first"); val second = fixture.selected("video", "second")
            val args = PlaylistDownloads.claim(fixture.context, first.first, first.second, manifest(), store)
            PlaylistDownloads.claim(fixture.context, second.first, second.second, manifest(), store)
            PlaylistDownloads.reconcile(fixture.context, first.first, first.second, emptySet(), store) { true }
            assertTrue(store.operation("get", args) is JSONObject)
            assertEquals(0, fixture.selected("video", "first").second.getJSONArray("keys").length())
            store.operation("begin", JSONObject(args.toString()).put("manifest", manifest()))
            fixture.op("remove", id = "second")
            assertFalse((store.operation("get", args) as JSONObject).optBoolean("playlistSyncOwned"))
        }
    }

    @Test fun adaptiveVideoPairIsDurableUntilBothStreamsVerifyAndLastOwnerRemovalReleasesBoth() = Fixture().use { fixture ->
        fixture.op("enable")
        ManagedMediaStore(fixture.context).use { store ->
            val selected = fixture.selected("video")
            val video = PlaylistDownloads.claim(fixture.context, selected.first, selected.second, manifest("137"), store)
            val audio = PlaylistDownloads.claim(fixture.context, selected.first, selected.second, manifest("140", "audio"), store)
            val descriptor = JSONObject().put("mediaId", "ABCDEFGHIJK").put("videoFormatId", "137").put("audioFormatId", "140")
                .put("revision", "pair-revision").put("metadata", JSONObject().put("title", "Fixture"))
            val pair = PlaylistDownloads.pair(fixture.context, selected.first, selected.second, descriptor, listOf(video,audio))
            assertEquals(pair.getString("key"), PlaylistDownloads.pendingPairs(fixture.context, fixture.id, fixture.device).single().getString("key"))
            for ((index, args) in listOf(video,audio).withIndex()) {
                store.putJobChunk(args, 0, byteArrayOf(1,2,3,4)); store.operation("complete", args)
                NativeMediaPairCompletion.complete(store, JSONObject(args.toString()).put("pair", pair))
                val pairArgs = JSONObject(args.toString()).put("key", pair.getString("key"))
                if (index == 0) assertEquals(JSONObject.NULL, store.operation("getPair", pairArgs))
                else assertEquals("complete", (store.operation("getPair", pairArgs) as JSONObject).getString("state"))
            }
            PlaylistDownloads.pairComplete(fixture.context, selected.first, selected.second, pair.getString("key"))
            assertTrue(PlaylistDownloads.pendingPairs(fixture.context, fixture.id, fixture.device).isEmpty())
            fixture.op("remove")
            assertEquals(JSONObject.NULL, store.operation("get", video)); assertEquals(JSONObject.NULL, store.operation("get", audio))
            assertEquals(JSONObject.NULL, store.operation("getPair", JSONObject(video.toString()).put("key", pair.getString("key"))))
        }
    }

    @Test fun formatPolicyHonorsVideoCapChoosesAdaptiveAudioPairAndRejectsOngoingStreams() {
        fun format(id: Int, height: Int, video: Boolean, audio: Boolean, dash: Boolean) = JSONObject().put("itag", id)
            .put("height", height).put("hasVideo",video).put("hasAudio",audio).put("dashCapable",dash)
            .put("bitrate",1000).put("contentLength",4).put("contentRevision","revision-$id").put("mimeType",if(video) "video/mp4" else "audio/mp4")
            .put("codecs", if (video) "avc1.42C00A" else "mp4a.40.2")
            .apply { if(dash) { put("initRange",JSONObject().put("start",0).put("end",0));put("indexRange",JSONObject().put("start",1).put("end",1)) } }
        val document = JSONObject().put("item", JSONObject().put("id","ABCDEFGHIJK").put("title","Fixture"))
            .put("formats",JSONArray().put(format(18,360,true,true,false)).put(format(137,1080,true,false,true)).put(format(140,0,false,true,true)))
        val high = PlaylistDownloadFormats.prepare(document,"video","ABCDEFGHIJK",1080)
        assertEquals(2,high.getJSONArray("manifests").length())
        assertEquals("137",high.getJSONObject("pair").getString("videoFormatId"))
        assertEquals("video",high.getJSONArray("manifests").getJSONObject(1).getString("destinationRoute"))
        val low = PlaylistDownloadFormats.prepare(document,"video","ABCDEFGHIJK",720)
        assertEquals("18",low.getString("formatId"))
        val audio = PlaylistDownloadFormats.prepare(document, "video", "ABCDEFGHIJK", 1080, audioOnly = true)
        assertEquals("140", audio.getString("formatId"))
        assertEquals("video", audio.getString("destinationRoute"))
        assertEquals("audio", audio.getString("kind"))
        assertTrue(audio.getBoolean("audioOnly"))
        assertFalse(audio.getBoolean("dashCapable"))
        assertFalse(audio.has("pair"))
        document.getJSONObject("item").put("isLive",true)
        assertTrue(runCatching { PlaylistDownloadFormats.prepare(document,"video","ABCDEFGHIJK",1080) }.isFailure)
        assertTrue(runCatching { PlaylistDownloadFormats.prepare(document, "video", "ABCDEFGHIJK", 1080, audioOnly = true) }.isFailure)
    }

    @Test fun changingVideoPlanToAudioOnlyPreservesPausedAndSharedClaimsUntilReplacementCompletes() = Fixture().use { fixture ->
        fixture.op("enable")
        fixture.op("enable", id = "other-video")
        fun standaloneAudio() = manifest("140", "audio").put("audioOnly", true).put("dashCapable", false).put("destinationRoute", "video")
        ManagedMediaStore(fixture.context).use { store ->
            val original = fixture.selected("video")
            val other = fixture.selected("video", "other-video")
            val videoAudio = PlaylistDownloads.claim(fixture.context, original.first, original.second, manifest("140", "audio"), store)
            PlaylistDownloads.claim(fixture.context, other.first, other.second, manifest("140", "audio"), store)
            store.putJobChunk(videoAudio, 0, byteArrayOf(1, 2, 3, 4))
            store.operation("complete", videoAudio)
            assertTrue(PlaylistDownloads.checkpoint(fixture.context, original.first, original.second) {
                it.put("cursor","old-page").put("offset",3)
            })
            fixture.op("pause")
            val previousGeneration = fixture.selected("video").second.getString("generation")
            fixture.op("enable", audioOnly = true)
            val changed = fixture.selected("video").second
            assertTrue(changed.getBoolean("audioOnly"))
            assertTrue(changed.getBoolean("paused"))
            assertFalse(changed.has("cursor"))
            assertEquals(0, changed.getInt("offset"))
            assertNotEquals(previousGeneration, changed.getString("generation"))
            assertEquals(videoAudio.getString("key"), changed.getJSONArray("keys").getString(0))
            val listed = fixture.op("list").getJSONArray("selections")
            assertTrue(listed.getJSONObject(0).getBoolean("audioOnly"))
            assertFalse(listed.getJSONObject(1).getBoolean("audioOnly"))
            fixture.op("enable")
            assertTrue(fixture.selected("video").second.getBoolean("audioOnly"))

            fixture.op("resume")
            val resumed = fixture.selected("video")
            val replacement = PlaylistDownloads.claim(fixture.context, resumed.first, resumed.second, standaloneAudio(), store)
            val replacementKey = replacement.getString("key")
            assertEquals(videoAudio.getString("key") + "|audio", replacementKey)
            assertTrue(runCatching {
                PlaylistDownloads.reconcileMedia(fixture.context, resumed.first, resumed.second, "ABCDEFGHIJK", setOf(replacementKey), store) { true }
            }.isFailure)
            assertEquals(2, fixture.selected("video").second.getJSONArray("keys").length())
            store.putJobChunk(replacement, 0, byteArrayOf(1, 2, 3, 4))
            store.operation("complete", replacement)
            PlaylistDownloads.reconcileMedia(fixture.context, resumed.first, resumed.second, "ABCDEFGHIJK", setOf(replacementKey), store) { true }
            assertEquals(replacementKey, fixture.selected("video").second.getJSONArray("keys").getString(0))
            fixture.op("remove", id = "other-video")
            assertEquals(JSONObject.NULL, store.operation("get", videoAudio))
            assertTrue(store.operation("get", replacement) is JSONObject)
            store.operation("begin", JSONObject(replacement.toString()).put("manifest", standaloneAudio()))
            fixture.op("remove")
            assertFalse((store.operation("get", replacement) as JSONObject).optBoolean("playlistSyncOwned"))
        }
    }

    @Test fun localVideoPlaylistSnapshotRetainsOccurrencesAndRejectsChangedRestartCursor() = Fixture().use { fixture ->
        LocalLibrary(fixture.context).use { library ->
            val playlist = library.action("video",JSONObject().put("action","create-playlist").put("name","Fixture"))!!.getJSONObject("playlist").getString("playlistId")
            val item = JSONObject().put("id","ABCDEFGHIJK").put("type","video").put("title","Fixture")
            repeat(2) { library.action("video",JSONObject().put("action","add-playlist-item").put("playlistId",playlist).put("item",item)) }
            val body=JSONObject().put("action","list").put("surface","video").put("kind","local").put("id",playlist)
            val snapshot=NativeMusicApi.action(fixture.context,fixture.id,body,"playlist-downloads")
            assertEquals(2,snapshot.getJSONArray("items").length());assertTrue(snapshot.getBoolean("membershipComplete"))
            assertEquals(1,snapshot.getJSONArray("memberIds").length())
            val cursor=snapshot.getString("pageCursor")
            val compact = NativeMusicApi.action(fixture.context,fixture.id,JSONObject(body.toString()).put("membersOnly",true),"playlist-downloads")
            assertEquals(cursor,compact.getString("pageCursor"))
            assertEquals(1,compact.getJSONArray("eligibleIds").length())
            assertEquals(2,compact.getJSONArray("items").length())
            library.action("video",JSONObject().put("action","add-playlist-item").put("playlistId",playlist).put("item",item))
            val failure=runCatching { NativeMusicApi.action(fixture.context,fixture.id,JSONObject(body.toString()).put("cursor",cursor),"playlist-downloads") }.exceptionOrNull()
            assertTrue(failure is NativeHttpException && failure.status==409)
        }
    }

    @Test fun verifiedReplacementReleasesOnlyItsOwnOldClaimAndPreservesOtherPlan() = Fixture().use { fixture ->
        fixture.op("enable",id="first");fixture.op("enable",id="second")
        ManagedMediaStore(fixture.context).use { store ->
            val first=fixture.selected("video","first");val second=fixture.selected("video","second")
            val old=PlaylistDownloads.claim(fixture.context,first.first,first.second,manifest().put("revision","old"),store)
            PlaylistDownloads.claim(fixture.context,second.first,second.second,manifest().put("revision","old"),store)
            val replacement=PlaylistDownloads.claim(fixture.context,first.first,first.second,manifest().put("revision","new"),store)
            assertTrue(runCatching { PlaylistDownloads.reconcileMedia(fixture.context,first.first,first.second,"ABCDEFGHIJK",setOf(replacement.getString("key")),store) { true } }.isFailure)
            assertTrue(store.operation("get",old) is JSONObject)
            store.putJobChunk(replacement,0,byteArrayOf(1,2,3,4));store.operation("complete",replacement)
            PlaylistDownloads.reconcileMedia(fixture.context,first.first,first.second,"ABCDEFGHIJK",setOf(replacement.getString("key")),store) { true }
            val keys=fixture.selected("video","first").second.getJSONArray("keys")
            assertEquals(1,keys.length());assertEquals(replacement.getString("key"),keys.getString(0))
            assertTrue(store.operation("get",old) is JSONObject)
            fixture.op("remove",id="second")
            assertEquals(JSONObject.NULL,store.operation("get",old));assertTrue(store.operation("get",replacement) is JSONObject)
        }
    }

    @Test fun replacementCleanupDefersAllOldStreamsWhileOneIsPlayingAndKeepsIndependentCopy() = Fixture().use { fixture ->
        fixture.op("enable")
        ManagedMediaStore(fixture.context).use { store ->
            val selected=fixture.selected("video")
            fun claim(format: String,kind: String,revision: String): JSONObject {
                val args=PlaylistDownloads.claim(fixture.context,selected.first,selected.second,manifest(format,kind).put("revision",revision),store)
                store.putJobChunk(args,0,byteArrayOf(1,2,3,4));store.operation("complete",args)
                return args
            }
            val oldVideo=claim("137","video","old");val oldAudio=claim("140","audio","old")
            val replacementVideo=claim("137","video","new");val replacementAudio=claim("140","audio","new")
            val keep=setOf(replacementVideo.getString("key"),replacementAudio.getString("key"))
            val playing=store.offline(oldVideo).second
            try {
                PlaylistDownloads.reconcileMedia(fixture.context,selected.first,selected.second,"ABCDEFGHIJK",keep,store) { true }
                assertTrue(store.operation("get",oldVideo) is JSONObject);assertTrue(store.operation("get",oldAudio) is JSONObject)
            } finally { playing.close() }
            PlaylistDownloads.reconcileMedia(fixture.context,selected.first,selected.second,"ABCDEFGHIJK",keep,store) { true }
            assertEquals(JSONObject.NULL,store.operation("get",oldVideo));assertEquals(JSONObject.NULL,store.operation("get",oldAudio))
            // An explicit independent copy is retained even after its old plan claim is released.
            val independent=claim("18","video","manual")
            store.operation("begin",JSONObject(independent.toString()).put("manifest",manifest().put("revision","manual")))
            PlaylistDownloads.reconcileMedia(fixture.context,selected.first,selected.second,"ABCDEFGHIJK",keep,store) { true }
            assertTrue(store.operation("get",independent) is JSONObject)
            val held=fixture.selected("video").second.getJSONArray("keys")
            assertEquals(keep,(0 until held.length()).map(held::getString).toSet())
        }
    }

    @Test fun sharedDownloadsPauseStopsEveryOwningVideoPlanAndKeepsMusicPlanRunning() = Fixture().use { fixture ->
        fixture.op("enable",id="first");fixture.op("enable",id="second");fixture.op("enable","music")
        ManagedMediaStore(fixture.context).use { store ->
            val first=fixture.selected("video","first");val second=fixture.selected("video","second");val music=fixture.selected("music")
            PlaylistDownloads.claim(fixture.context,first.first,first.second,manifest(),store)
            PlaylistDownloads.claim(fixture.context,second.first,second.second,manifest(),store)
            val downloads=MediaDownloads(fixture.context,fixture.id,fixture.device,"video")
            runBlocking {
                val item=downloads.list().single()
                assertTrue(item.source.getBoolean("playlistDownload"));assertTrue(downloads.isDownloading(item))
                downloads.pause(item)
                assertFalse(downloads.isDownloading(item))
                assertEquals(listOf("paused"),downloads.downloadJobStates(listOf(item))[item.source.getString("manifestKey")])
            }
            assertFalse(PlaylistDownloads.active(fixture.context,first.first,first.second))
            assertFalse(PlaylistDownloads.active(fixture.context,second.first,second.second))
            assertTrue(fixture.selected("video","first").second.getBoolean("paused"))
            assertTrue(fixture.selected("video","second").second.getBoolean("paused"))
            assertTrue(PlaylistDownloads.active(fixture.context,music.first,music.second))
        }
    }
}
