package com.vysp3r.anthology.features.media

import org.junit.Assert.*
import org.junit.Test

class MusicUsabilityTest {
    @Test fun undoRestoresOnlyTheUnchangedQueueBeforeExpiry() {
        val before = listOf("playing", "removed", "later")
        val after = listOf("playing", "later")
        val undo = MusicQueueUndo(before, after, 0, 30000)
        assertEquals(before, undo.restore(after, 0, 29999))
        assertNull(undo.restore(after, 0, 30000))
        assertNull(undo.restore(after, 1, 100))
        assertNull(undo.restore(after + "new song", 0, 100))
        assertNull(undo.restore(listOf("later", "playing"), 0, 100))
    }
    @Test fun seekingHasPredictableStepsAndBounds() {
        assertEquals(30.0, musicRemoteSeek(20.0, 100.0, 1), 0.0)
        assertEquals(10.0, musicRemoteSeek(20.0, 100.0, -1), 0.0)
        assertEquals(0.0, musicRemoteSeek(3.0, 100.0, -1), 0.0)
        assertEquals(100.0, musicRemoteSeek(95.0, 100.0, 1), 0.0)
        assertEquals(10.0, musicRemoteSeek(Double.NaN, 100.0, 1), 0.0)
        assertEquals(0.0, musicRemoteSeek(50.0, Double.NaN, 1), 0.0)
    }
}
