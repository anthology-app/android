package com.vysp3r.anthology.local

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.vysp3r.anthology.PublicChannelBrowse
import com.vysp3r.anthology.api.SubscriptionFeedSession
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/** Synthetic archive/migration fixtures; these checks never contact a public provider. */
class LibraryProviderParityTest {
    private val context=ApplicationProvider.getApplicationContext<Context>()
    private val names=mutableListOf<String>()
    private fun name()="library-provider-${UUID.randomUUID()}.sqlite".also { names+=it }
    private fun command(action:String)=JSONObject().put("action",action)
    private fun item(id:String="abcdefghijk",published:Long=1000)=JSONObject().put("id",id).put("type","video").put("title","Synthetic upload").put("channelId","UCfixture").put("channel","Fixture").put("publishedAt",published)
    private fun follow(store:LocalLibrary,enabled:Boolean=true) {
        store.action("video",command(if(enabled) "signal" else "remove-signal").put("kind","follow").put("subjectId","UCfixture").put("item",JSONObject().put("id","UCfixture").put("type","channel").put("title","Fixture")))
    }
    @After fun cleanup() { names.forEach(context::deleteDatabase) }

    @Test fun sameIdentityKeepsIndependentMusicAndVideoKindsAcrossRestartsAndCacheClear() {
        val name=name()
        LocalLibrary(context,name).use { store ->
            store.remember("music",JSONArray().put(item().put("type","music-video")))
            store.remember("video",JSONArray().put(item()))
            assertEquals("music-video",store.bootstrap("music").getJSONObject("library").getJSONArray("catalog").getJSONObject(0).getString("type"))
            assertEquals("video",store.bootstrap("video").getJSONObject("library").getJSONArray("catalog").getJSONObject(0).getString("type"))
            store.clearMetadataCache()
        }
        LocalLibrary(context,name).use { store ->
            assertEquals("music-video",store.bootstrap("music").getJSONObject("library").getJSONArray("catalog").getJSONObject(0).getString("type"))
            assertEquals("video",store.bootstrap("video").getJSONObject("library").getJSONArray("catalog").getJSONObject(0).getString("type"))
        }
    }

    @Test fun sharedSchemaNineUpgradeKeepsJournalAndSeedsLocalMediaContexts() {
        val name=name(); var operations=0L
        LocalLibrary(context,name).use { store ->
            store.remember("music",JSONArray().put(item().put("type","song")))
            val db=store.databaseForTests()
            db.rawQuery("SELECT COUNT(*) FROM sync_ops",emptyArray()).use { it.moveToFirst(); operations=it.getLong(0) }
            for(trigger in listOf("android_media_context_insert","android_media_context_update","android_subscription_unfollow")) db.execSQL("DROP TRIGGER $trigger")
            for(table in listOf("android_media_contexts","android_subscription_items","android_subscription_channels",
                "android_search_queries","android_library_pins")) db.execSQL("DROP TABLE $table")
            db.version=9
        }
        LocalLibrary(context,name).use { store ->
            assertEquals(12,store.databaseForTests().version)
            assertEquals("song",store.bootstrap("music").getJSONObject("library").getJSONArray("catalog").getJSONObject(0).getString("type"))
            store.databaseForTests().rawQuery("SELECT COUNT(*) FROM sync_ops",emptyArray()).use { it.moveToFirst(); assertEquals(operations,it.getLong(0)) }
        }
    }

    @Test fun subscriptionArchiveRetainsOrderingAndProviderCursorAcrossRestart() {
        val name=name()
        LocalLibrary(context,name).use { store ->
            follow(store)
            val channel=store.subscriptions { it.reconcile(); it.next(100000,false) }!!
            store.subscriptions { it.save(channel,JSONObject().put("items",JSONArray().put(item("abcdefghijk",100)).put(item("lmnopqrstuv",200))).put("providerCursor","public-fixture-next"),100000) }
        }
        LocalLibrary(context,name).use { store ->
            val cursor=store.subscriptions { it.reconcile(); it.next(100001,true) }!!
            assertEquals("public-fixture-next",cursor.cursor)
            val before=store.subscriptions { it.response() }.getJSONArray("items")
            assertEquals("lmnopqrstuv",before.getJSONObject(0).getString("id"))
            assertEquals("abcdefghijk",before.getJSONObject(1).getString("id"))
            store.subscriptions { it.failure(cursor,100001) }
            assertNull(store.subscriptions { it.next(100002,true) })
            assertEquals(2,store.subscriptions { it.response(true) }.getJSONArray("items").length())
        }
    }

    @Test fun unfollowAndImmediateRefollowRejectAnOldInFlightPage() {
        LocalLibrary(context,name()).use { store ->
            follow(store)
            val old=store.subscriptions { it.reconcile(); it.next(100000,false) }!!
            follow(store,false); follow(store)
            val fresh=store.subscriptions { it.reconcile(); it.next(100000,false) }!!
            assertNotEquals(old.follow,fresh.follow)
            val page=JSONObject().put("items",JSONArray().put(item())).put("providerCursor",JSONObject.NULL)
            assertFalse(store.subscriptions { it.save(old,page,100001) })
            assertEquals(0,store.subscriptions { it.response() }.getJSONArray("items").length())
            assertTrue(store.subscriptions { it.save(fresh,page,100002) })
            follow(store,false)
            assertEquals(0,store.subscriptions { it.reconcile(); it.response() }.getJSONArray("items").length())
        }
    }

    @Test fun partialSubscriptionPageKeepsUsableRowsWithoutAdvancingItsDurableCursor() {
        LocalLibrary(context,name()).use { store ->
            follow(store)
            val channel=store.subscriptions { it.reconcile(); it.next(100000,false) }!!
            store.subscriptions { it.save(channel,JSONObject().put("items",JSONArray().put(item())).put("providerCursor","must-not-skip-to-this").put("snapshotSafe",false),100000) }
            assertEquals(1,store.subscriptions { it.response(true) }.getJSONArray("items").length())
            assertNull(store.subscriptions { it.next(100001,true) })
            val retry=store.subscriptions { it.next(130001,true) }!!
            assertNull(retry.cursor); assertEquals(0,retry.pages)
        }
    }

    @Test fun fullDurableArchiveStillVisitsOtherChannelsAndKeepsOlderUploadsInTheSession() {
        LocalLibrary(context,name()).use { store ->
            follow(store)
            store.action("video",command("signal").put("kind","follow").put("subjectId","UCsecond").put("item",JSONObject().put("id","UCsecond").put("type","channel").put("title","Second")))
            val session=SubscriptionFeedSession(0)
            store.subscriptions {
                val archive=SubscriptionFeedStore(store.databaseForTests(),128)
                archive.reconcile()
                val first=archive.next(100000,false)!!
                val uploads=JSONArray()
                repeat(128) { index -> uploads.put(item(index.toString().padStart(11,'a'),1000L+index)) }
                val firstPage=JSONObject().put("items",uploads).put("providerCursor","first-older")
                archive.save(first,firstPage,100000)
                session.advanced(first,firstPage)
                val full=archive.response()
                assertEquals(128,full.getJSONArray("items").length())
                assertTrue(full.getBoolean("subscriptionRefreshPending"))
                assertFalse(full.getBoolean("complete"))
                session.merge(full.getJSONArray("items"),archive.memberships())
                val second=archive.next(100001,true,checkpoints=session.checkpoints())!!
                assertNotEquals(first.id,second.id)
                val older=JSONArray().put(item("zzzzzzzzzzz",100))
                val secondPage=JSONObject().put("items",older).put("providerCursor",JSONObject.NULL)
                archive.save(second,secondPage,100001)
                session.advanced(second,secondPage)
                val durable=archive.response().getJSONArray("items")
                assertEquals(128,durable.length())
                assertFalse((0 until durable.length()).any { durable.getJSONObject(it).getString("id")=="zzzzzzzzzzz" })
                session.merge(archive.sessionRows(second,older),archive.memberships())
                val visible=session.response(archive.response(checkpoints=session.checkpoints())).getJSONArray("items")
                assertEquals(129,visible.length())
                assertEquals("zzzzzzzzzzz",visible.getJSONObject(128).getString("id"))
                assertEquals(first.id,archive.next(100002,true,checkpoints=session.checkpoints())!!.id)
            }
        }
    }

    @Test fun restrictedMirrorOccurrencesRemainUnavailableAndCanRecoverIndependently() {
        LocalLibrary(context,name()).use { store ->
            fun snapshot(available:Boolean)=JSONObject().put("complete",true).put("items",JSONArray().put(item().put("available",available)).put(item().put("available",available)))
            store.replaceMirror("video","PLfixture",snapshot(false))
            val unavailable=store.mirror("video","PLfixture")!!.getJSONArray("items")
            assertEquals(2,unavailable.length()); assertFalse(unavailable.getJSONObject(0).getBoolean("available")); assertFalse(unavailable.getJSONObject(1).getBoolean("available"))
            val identities=(0 until 2).map { unavailable.getJSONObject(it).getString("entryId") }
            store.replaceMirror("video","PLfixture",snapshot(true))
            val restored=store.mirror("video","PLfixture")!!.getJSONArray("items")
            assertEquals(identities,(0 until 2).map { restored.getJSONObject(it).getString("entryId") })
            assertTrue(restored.getJSONObject(0).optBoolean("available",true)); assertTrue(restored.getJSONObject(1).optBoolean("available",true))
        }
    }

    @Test fun evictedPagePrefixRewindsAfterRestartWhileActiveSessionKeepsItsNextCursor() {
        val name=name()
        val uploads=JSONArray()
        repeat(300) { index -> uploads.put(item(index.toString().padStart(11,'a'),1000L+index)) }
        val page=JSONObject().put("items",uploads).put("providerCursor","after-first-300")
        LocalLibrary(context,name).use { store ->
            follow(store)
            store.subscriptions {
                val archive=SubscriptionFeedStore(store.databaseForTests(),128)
                archive.reconcile()
                val first=archive.next(100000,false)!!
                archive.save(first,page,100000)
                val session=SubscriptionFeedSession(0)
                session.advanced(first,page)
                session.merge(archive.sessionRows(first,uploads),archive.memberships())
                assertEquals(300,session.response(archive.response(checkpoints=session.checkpoints())).getJSONArray("items").length())
                val continued=archive.next(100001,true,checkpoints=session.checkpoints())!!
                assertEquals("after-first-300",continued.cursor)
                assertEquals(1,continued.pages)
                val durable=archive.next(100001,true)!!
                assertNull(durable.cursor); assertEquals(0,durable.pages)
            }
        }
        LocalLibrary(context,name).use { store ->
            store.subscriptions {
                val archive=SubscriptionFeedStore(store.databaseForTests(),128)
                archive.reconcile()
                val replay=archive.next(100002,true)!!
                assertNull(replay.cursor); assertEquals(0,replay.pages)
                archive.save(replay,page,100002)
                val session=SubscriptionFeedSession(0)
                session.advanced(replay,page)
                session.merge(archive.sessionRows(replay,uploads),archive.memberships())
                val continued=archive.next(100003,true,checkpoints=session.checkpoints())!!
                assertEquals("after-first-300",continued.cursor)
                val last=JSONObject().put("items",JSONArray().put(item("zzzzzzzzzzz",100))).put("providerCursor",JSONObject.NULL)
                archive.save(continued,last,100003)
                session.advanced(continued,last)
                session.merge(archive.sessionRows(continued,last.getJSONArray("items")),archive.memberships())
                assertNull(archive.next(100004,true,checkpoints=session.checkpoints()))
                val completed=session.response(archive.response(checkpoints=session.checkpoints()))
                assertTrue(completed.getBoolean("complete"))
                assertTrue(completed.isNull("continuation"))
                assertEquals(301,completed.getJSONArray("items").length())
            }
        }
    }

    @Test fun clearingMetadataRetainsPortableLibraryAndInvalidatesLateRecommendations() {
        LocalLibrary(context,name()).use { store ->
            follow(store)
            store.action("video",command("set-like").put("mediaId","abcdefghijk").put("liked",true).put("item",item()))
            val generation=store.bootstrap("video").getJSONObject("library").getLong("recommendationGeneration")
            val channel=store.subscriptions { it.reconcile(); it.next(100000,false) }!!
            store.subscriptions { it.save(channel,JSONObject().put("items",JSONArray().put(item())).put("providerCursor","fixture-next"),100000) }
            store.clearMetadataCache()
            assertFalse(store.subscriptions { it.save(channel,JSONObject().put("items",JSONArray().put(item())),100001) })
            val library=store.bootstrap("video").getJSONObject("library")
            assertEquals(1,library.getJSONArray("likes").length()); assertEquals(1,library.getJSONArray("follows").length()); assertEquals(1,library.getJSONArray("catalog").length())
            assertEquals(0,store.subscriptions { it.response() }.getJSONArray("items").length())
            assertFalse(store.action("video",command("cache-recommendations").put("expectedGeneration",generation).put("items",JSONArray().put(item())))!!.getBoolean("ok"))
        }
    }

    @Test fun metadataBudgetTrimKeepsPortableRowsAndRejectsAnOldPageOrSession() {
        LocalLibrary(context,name()).use { store ->
            follow(store)
            store.action("video",command("set-like").put("mediaId","abcdefghijk").put("liked",true).put("item",item()))
            val playlist=store.action("video",command("create-playlist").put("name","Kept fixture"))!!.getJSONObject("playlist").getString("id")
            store.action("video",command("add-playlist-item").put("playlistId",playlist).put("item",item()))
            store.action("video",command("playback-progress").put("mediaId","abcdefghijk").put("item",item()).put("positionSeconds",42).put("playId","trim-fixture"))
            val browsed=JSONArray()
            repeat(140) { browsed.put(item(it.toString().padStart(11,'a'))) }
            store.remember("video",browsed)
            val channel=store.subscriptions { it.reconcile(); it.next(100000,false) }!!
            val page=JSONObject().put("items",JSONArray().put(item())).put("providerCursor","old-public-cursor")
            val session=SubscriptionFeedSession(0)
            store.subscriptions {
                it.save(channel,page,100000)
                session.merge(it.response().getJSONArray("items"),it.memberships())
            }
            val stale=store.subscriptions { it.next(100001,true) }!!
            val db=store.databaseForTests()
            fun count(table:String)=db.rawQuery("SELECT COUNT(*) FROM "+table,emptyArray()).use { it.moveToFirst(); it.getLong(0) }
            val before=listOf("media","creators","likes","follows","playlists","playlist_entries","history","positions").associateWith(::count)
            store.trimMetadataCache(128)
            for((table,expected) in before) assertEquals(table,expected,count(table))
            db.rawQuery("SELECT COUNT(*) FROM android_media_metadata WHERE kind IN ('media','creator')",emptyArray()).use { it.moveToFirst(); assertTrue(it.getInt(0)<=128) }
            assertFalse(store.subscriptions { it.save(stale,page,100002) })
            store.subscriptions { session.merge(JSONArray(),it.memberships()) }
            assertEquals(0,session.response(JSONObject().put("complete",true)).getJSONArray("items").length())
            assertEquals(1,store.action("video",command("playlist-items").put("playlistId",playlist))!!.getJSONArray("items").length())
        }
    }

    @Test fun channelSortChoicesComeFromPublicChipEndpoints() {
        fun chip(label:String,token:String)=JSONObject().put("chipCloudChipRenderer",JSONObject().put("text",JSONObject().put("simpleText",label)).put("navigationEndpoint",JSONObject().put("continuationCommand",JSONObject().put("token",token))))
        val root=JSONObject().put("contents",JSONArray().put(chip("Popular","fixture-popular")).put(chip("Oldest","fixture-oldest")).put(chip("Unsupported","ignored")))
        val choices=PublicChannelBrowse.sortEndpoints(root)
        assertEquals(setOf("popular","oldest"),choices.keys)
        assertEquals("fixture-popular",choices.getValue("popular").getString("continuation"))
        assertTrue(PublicChannelBrowse.sortEndpoints(JSONObject()).isEmpty())
    }

    @Test fun oversizedOrDeepProviderTreesCannotBeCommittedAsExhaustedPages() {
        fun next()=JSONObject().put("continuationItemRenderer",JSONObject().put("continuationEndpoint",JSONObject().put("continuationCommand",JSONObject().put("token","must-not-be-skipped"))))
        val padding=JSONArray()
        repeat(20001) { padding.put(JSONObject().put("padding","synthetic")) }
        padding.put(next())
        val oversized=JSONObject().put("contents",padding)
        assertFalse(PublicChannelBrowse.sortEndpointsWithStatus(oversized).second)
        val large=PublicChannelBrowse.parsePage(oversized,"UCfixture","Fixture")
        assertFalse(large.safe)
        assertNull(large.cursor)
        var deep=next()
        repeat(45) { deep=JSONObject().put("contents",deep) }
        assertFalse(PublicChannelBrowse.parsePage(deep,"UCfixture","Fixture").safe)
        val chip=JSONObject().put("chipCloudChipRenderer",JSONObject().put("text",JSONObject().put("simpleText","Popular")).put("navigationEndpoint",deep))
        assertFalse(PublicChannelBrowse.sortEndpointsWithStatus(chip).second)
    }

    @Test fun deepMediaMenusDoNotHideSiblingSortControlsOrListContinuation() {
        var menu=JSONObject().put("label","Unused synthetic menu")
        repeat(45) { menu=JSONObject().put("contents",menu) }
        val media=JSONObject().put("videoRenderer",JSONObject().put("videoId","abcdefghijk").put("menu",menu))
        val chip=JSONObject().put("chipCloudChipRenderer",JSONObject().put("text",JSONObject().put("simpleText","Popular"))
            .put("navigationEndpoint",JSONObject().put("continuationCommand",JSONObject().put("token","synthetic-popular"))))
        val next=JSONObject().put("continuationItemRenderer",JSONObject().put("continuationEndpoint",JSONObject().put("continuationCommand",JSONObject().put("token","synthetic-next"))))
        val root=JSONObject().put("contents",JSONArray().put(media).put(chip).put(next))
        val sorts=PublicChannelBrowse.sortEndpointsWithStatus(root)
        assertTrue(sorts.second)
        assertEquals("synthetic-popular",sorts.first.getValue("popular").getString("continuation"))
        val cursor=PublicChannelBrowse.continuation(root)
        assertTrue(cursor.second)
        assertEquals("synthetic-next",cursor.first)
    }

    @Test fun channelLockupWithoutPerTileCreatorAvatarRemainsACompletePage() {
        com.vysp3r.anthology.LocalMediaProvider(context)
        fun text(value:String)=JSONObject().put("text",JSONObject().put("content",value))
        // Channel lockups use the compact display count consumed by NewPipe.
        val row=JSONObject().put("metadataParts",JSONArray().put(text("1.2K views")).put(text("2 days ago")))
        val metadata=JSONObject().put("lockupMetadataViewModel",JSONObject().put("title",JSONObject().put("content","Synthetic channel upload"))
            .put("metadata",JSONObject().put("contentMetadataViewModel",JSONObject().put("metadataRows",JSONArray().put(row)))))
        val image=JSONObject().put("thumbnailViewModel",JSONObject().put("overlays",JSONArray())
            .put("image",JSONObject().put("sources",JSONArray().put(JSONObject().put("url","https://i.ytimg.com/vi/abcdefghijk/hqdefault.jpg").put("width",480).put("height",360)))))
        val lockup=JSONObject().put("contentId","abcdefghijk").put("contentType","LOCKUP_CONTENT_TYPE_VIDEO").put("metadata",metadata).put("contentImage",image)
        val page=PublicChannelBrowse.parsePage(JSONObject().put("contents",JSONArray().put(JSONObject().put("lockupViewModel",lockup))),"UCfixture","Fixture")
        assertEquals(page.warnings.toString(),1,page.items.size)
        assertTrue(page.warnings.toString(),page.safe)
        val item=page.items.single() as org.schabi.newpipe.extractor.stream.StreamInfoItem
        assertEquals("Fixture",item.uploaderName)
        assertTrue(item.uploaderAvatars.isEmpty())
        assertEquals(1200L,item.viewCount)
    }

    @Test fun continuationBelongsToTheSelectedGridOrReturnedContinuationAction() {
        fun next(token:String)=JSONObject().put("continuationItemRenderer",JSONObject().put("continuationEndpoint",JSONObject().put("continuationCommand",JSONObject().put("token",token))))
        val unselected=JSONObject().put("tabRenderer",JSONObject().put("content",JSONObject().put("contents",JSONArray().put(next("wrong-unselected")))))
        val selected=JSONObject().put("tabRenderer",JSONObject().put("selected",true).put("content",JSONObject().put("contents",JSONArray().put(next("selected-grid")))))
        val root=JSONObject().put("contents",JSONObject().put("twoColumnBrowseResultsRenderer",JSONObject().put("tabs",JSONArray().put(unselected).put(selected))))
            .put("unrelatedEntity",next("wrong-entity"))
        assertEquals("selected-grid",PublicChannelBrowse.continuation(root).first)
        assertTrue(PublicChannelBrowse.continuation(root).second)
        val action=JSONObject().put("appendContinuationItemsAction",JSONObject().put("continuationItems",JSONArray().put(next("appended-list"))))
        val more=JSONObject().put("onResponseReceivedActions",JSONArray().put(action)).put("unrelatedEntity",next("wrong-next-entity"))
        assertEquals("appended-list",PublicChannelBrowse.continuation(more).first)
        assertTrue(PublicChannelBrowse.continuation(more).second)
        val header=JSONObject().put("reloadContinuationItemsCommand",JSONObject().put("slot","RELOAD_CONTINUATION_SLOT_HEADER").put("continuationItems",JSONArray().put(next("wrong-header"))))
        val body=JSONObject().put("reloadContinuationItemsCommand",JSONObject().put("slot","RELOAD_CONTINUATION_SLOT_BODY").put("continuationItems",JSONArray().put(next("sorted-body"))))
        val reordered=JSONObject().put("onResponseReceivedActions",JSONArray().put(header).put(body))
        assertEquals("sorted-body",PublicChannelBrowse.continuation(reordered).first)
        assertTrue(PublicChannelBrowse.continuation(reordered).second)
        val malformed=JSONObject().put("responseContext",JSONObject())
        assertFalse(PublicChannelBrowse.parsePage(malformed,"UCfixture","Fixture").safe)
    }
}
