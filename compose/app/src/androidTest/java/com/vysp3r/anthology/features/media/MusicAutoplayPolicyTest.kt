package com.vysp3r.anthology.features.media

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicAutoplayPolicyTest {
    private val origin = "00000000-0000-0000-0000-000000000001"

    @Test
    fun freshPicksPreferTheAnchorIntersectionAndHonorLocalFeedback() {
        val currentOnly = song(1)
        val common = song(2)
        val blocked = song(3)
        val alreadyQueued = song(4)
        val anchorOnly = song(5)
        val result = MusicAutoplay.fresh(listOf(currentOnly, alreadyQueued, common, blocked),
            listOf(common, blocked, anchorOnly), listOf(alreadyQueued), feedback(blocked),
            setOf(alreadyQueued.id))
        assertEquals(listOf(common.id, currentOnly.id, anchorOnly.id), result.map { it.id })
    }

    @Test
    fun fallbackReplaysTheLeastRecentEligibleRelatedSongBeforeTheCurrentSong() {
        val current = song(1)
        val oldest = song(2)
        val newer = song(3)
        val blocked = song(4)
        val recent = linkedSetOf(oldest.id, newer.id, current.id)
        val candidates = listOf(newer, blocked, oldest)
        val library = feedback(blocked)
        assertEquals(oldest.id, MusicAutoplay.replay(current, candidates, recent, library, emptySet())?.id)
        assertEquals(newer.id, MusicAutoplay.replay(current, candidates, recent, library, setOf(oldest.id))?.id)
        assertEquals(current.id, MusicAutoplay.replay(current, candidates, recent, library, setOf(oldest.id, newer.id))?.id)
    }

    @Test
    fun trimsPlayedGeneratedEntriesWithoutDroppingManualOccurrencesOrMovingTheActiveSong() {
        val manual = (1..460).map { MediaDocuments.musicQueueItem(song(it)) }
        val previousAuto = (461..499).map { MusicAutoplay.entry(song(it), origin) }
        val current = MusicAutoplay.entry(song(500), origin)
        val additions = (501..510).map { MusicAutoplay.entry(song(it), origin) }
        val (result, index) = requireNotNull(MusicAutoplay.append(
            JSONArray(manual + previousAuto + current), 499, additions))
        val entries = MediaDocuments.objects(result)
        assertEquals(500, entries.size)
        assertEquals(manual, entries.take(manual.size))
        assertSame(current, entries[index])
        assertEquals(additions, entries.drop(index + 1))
        assertTrue(entries.take(index).count(MusicAutoplay::suggested) <= MusicAutoplay.recentLimit)
    }

    private fun feedback(blocked: MediaEntry) = JSONObject().put("dislikes", JSONArray().put(
        JSONObject().put("subjectId", blocked.id)))

    private fun song(number: Int) = requireNotNull(MediaDocuments.entry(
        JSONObject().put("id", number.toString().padStart(11, '0')).put("title", "Test song $number")
            .put("artist", "Artist").put("type", "song")
    ))
}
