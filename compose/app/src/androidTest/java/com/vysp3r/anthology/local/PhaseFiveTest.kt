package com.vysp3r.anthology.local

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import com.vysp3r.anthology.MediaMemoryBudget
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.PlaylistDownloads
import com.vysp3r.anthology.PlaylistPass
import com.vysp3r.anthology.features.media.*
import com.vysp3r.anthology.security.MediaPreferencesMigration
import com.vysp3r.anthology.ui.flipWindow
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/** Synthetic scale checks. Timings are observations, never device-independent deadlines. */
class PhaseFiveTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val runtime = Runtime.getRuntime()

    private fun <T> measured(label: String, action: () -> T): T {
        val start = SystemClock.elapsedRealtimeNanos()
        val result = action()
        val micros = (SystemClock.elapsedRealtimeNanos() - start) / 1000
        val used = (runtime.totalMemory() - runtime.freeMemory()) / 1024
        Log.i("ScaleProbe", "$label us=$micros heapKiB=$used pssKiB=${Debug.getPss()}")
        return result
    }

    @Test fun distinctLibraryAndQueue() {
        val manager = context.getSystemService(ActivityManager::class.java)
        Log.i("ScaleProbe", "heapMiB=${manager.memoryClass} lowRam=${manager.isLowRamDevice}")
        val name = "scale-${UUID.randomUUID()}.sqlite"
        try {
            LocalLibrary(context, name).use { library ->
                val db = library.databaseForTests()
                seedScaleLibrary(db)
                Log.i("ScaleProbe","dbBytes=${context.getDatabasePath(name).length()}")
                repeat(4) { pass ->
                    val doc = measured("bootstrap-$pass") { library.bootstrap("music").getJSONObject("library") }
                    val rows = measured("first-$pass") {
                        musicLibraryItems(doc,"songs").also { assertEquals("Song 5000",it.first().title) }
                    }
                    assertEquals(5000, rows.size)
                    assertFalse(doc.getJSONArray("likes").getJSONObject(0).getJSONObject("payload").has("savedInPlaylist"))
                    assertFalse(doc.getJSONArray("catalog").getJSONObject(0).getBoolean("savedInPlaylist"))
                    for (i in listOf(63,64,127,128,191,192,499,500,4999,0)) assertEquals("Song ${5000-i}",rows[i].title)
                    val activity = measured("activity-$pass") { library.playbackActivity("music") }
                    assertEquals(5000,activity.getJSONArray("history").length())
                    assertEquals(5000,activity.getJSONArray("positions").length())
                    val queue = measured("queue-$pass") {
                        MusicAutoplay.withOccurrences(MusicAutoplay.playbackQueue(rows))
                    }
                    assertEquals(5000,queue.length())
                    assertEquals("Song 1", QueueWindow(queue).last().title)
                    assertEquals(5000,(0 until queue.length()).map { queue.getJSONObject(it).getString("queueOccurrence") }.toSet().size)
                    val bytes = measured("serialize-$pass") { queue.toString().toByteArray().size }
                    Log.i("ScaleProbe","queueBytes=$bytes")
                    if (pass == 3) VideoPlaylistDownloadsTest.Fixture().use { fixture ->
                        val value = JSONObject().put("items", queue).put("index",4999)
                        measured("saveQueue") {
                            MediaPreferencesMigration.saveQueue(fixture.context,fixture.id,"music",value)
                        }
                        val saved = measured("readQueue") {
                            requireNotNull(MediaPreferencesMigration.savedQueue(fixture.context,fixture.id,"music"))
                        }
                        assertEquals(4999,saved.getInt("index"))
                        val restored = saved.getJSONArray("items")
                        assertEquals(5000,restored.length())
                        assertEquals(queue.getJSONObject(4999).getString("queueOccurrence"),
                            restored.getJSONObject(4999).getString("queueOccurrence"))
                    }
                }
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun flipWindowBoundaries() {
        assertTrue(flipWindow(400,540))
        assertTrue(flipWindow(240,320))
        assertFalse(flipWindow(400,541))
        assertFalse(flipWindow(401,540))
        assertFalse(flipWindow(320,240))
    }

    @Test fun budgetsAndDuplicateQueueKeys() {
        assertEquals(MediaMemoryBudget.Constrained, MediaMemoryBudget.select(false,192,2L shl 30))
        assertEquals(MediaMemoryBudget.Constrained, MediaMemoryBudget.select(false,128,4L shl 30))
        assertEquals(MediaMemoryBudget.Constrained, MediaMemoryBudget.select(true,256,4L shl 30))
        assertEquals(MediaMemoryBudget.Standard, MediaMemoryBudget.select(false,192,4L shl 30))
        val key = UUID.randomUUID().toString()
        val source = JSONObject().put("id","01234567890").put("type","song").put("title","Repeated")
            .put("queueOccurrence",key).put("manifestKey","copy")
        val entry = requireNotNull(MediaDocuments.entry(source))
        val queue = MusicAutoplay.playbackQueue(listOf(entry,entry))
        assertEquals(key, queue.getJSONObject(0).getString("queueOccurrence"))
        assertNotEquals(key, queue.getJSONObject(1).getString("queueOccurrence"))
        assertEquals("copy", queue.getJSONObject(1).getString("manifestKey"))
        assertEquals(key, source.getString("queueOccurrence"))
    }

    @Test fun journalAndCovers() {
        VideoPlaylistDownloadsTest.Fixture().use { f ->
            f.op("enable")
            val (state, plan) = f.selected("video")
            val page = JSONObject().put("membershipComplete",true).put("snapshotSafe",true)
                .put("pageCursor","scale").put("unavailable",0)
                .put("eligibleIds",JSONArray((1..5000).map { it.toString().padStart(11,'0') }))
            assertTrue(PlaylistDownloads.checkpoint(f.context,state,plan) { PlaylistPass.snapshot(it,page) })
            repeat(20) { i ->
                measured("commit-$i") {
                    assertTrue(PlaylistDownloads.checkpoint(f.context,state,plan) { PlaylistPass.record(it,true,1000) })
                }
            }
            val encoded = NativeSecurity.prefs(f.context).all.entries.single { it.key.startsWith("playlist-downloads-") }.value as String
            Log.i("ScaleProbe", "planBase64Bytes=" + encoded.length)
            assertTrue(encoded.length < 60000)
            val restored = f.selected("video").second
            assertEquals(20,restored.getInt("offset"))
            Log.i("ScaleProbe","planBytes=${restored.toString().toByteArray().size}")
        }
        val budget = MediaMemoryBudget.forDevice(context)
        Log.i("ScaleProbe","budget=$budget videoBytes=${budget.videoBytes}")
        val cache = ArtworkMemoryCache<Bitmap>(budget.artworkBytes)
        measured("covers") {
            repeat(48) { i ->
                val bitmap = Bitmap.createBitmap(256,256,Bitmap.Config.ARGB_8888)
                cache.put(i.toString(),bitmap,bitmap.allocationByteCount.toLong())
            }
        }
        val retained = (0..47).sumOf { cache.get(it.toString())?.allocationByteCount ?: 0 }
        Log.i("ScaleProbe","coverBytes=$retained")
        assertEquals(budget.artworkBytes, retained.toLong())
        assertNotNull(cache.get("47"))
        assertNull(cache.get("0"))
    }
}

internal fun seedScaleLibrary(db: io.requery.android.database.sqlite.SQLiteDatabase) {
    db.execSQL("""WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<5000)
        INSERT INTO media(id,provider,service_id,kind,title,duration,is_live,created_at,modified_at,music_byline)
        SELECT 'song-'||n,'youtube',printf('%011d',n),'song','Song '||n,180,0,n,n,'Artist' FROM seq""")
    db.execSQL("INSERT INTO likes(id,media_id,mode,created_at,modified_at) SELECT 'l'||id,id,'music',1,modified_at FROM media")
    db.execSQL("INSERT INTO history(id,media_id,mode,played_at,plays,created_at,modified_at) SELECT 'h'||id,id,'music',modified_at,1,1,modified_at FROM media")
    db.execSQL("INSERT INTO positions(id,media_id,mode,seconds,completed,created_at,modified_at) SELECT 'p'||id,id,'music',15,0,1,modified_at FROM media")
}
