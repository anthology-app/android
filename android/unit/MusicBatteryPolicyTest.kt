package com.vysp3r.anthology

import org.junit.Assert.*
import org.junit.Test

class MusicBatteryPolicyTest {
    @Test fun pausedAndDisconnectedPlayersHaveNoRepeatingProgressWork() {
        for (visible in listOf(false, true)) {
            assertNull(MusicBatteryPolicy.tickMillis(visible, false, false, false))
            assertNull(MusicBatteryPolicy.tickMillis(visible, true, false, true))
            assertTrue(MusicBatteryPolicy.tickMillis(visible, true, false, false)!! <= 2000)
            assertNotNull(MusicBatteryPolicy.tickMillis(visible, false, true, false))
        }
    }
    @Test fun unchangedPausedQueuesNeverRewriteButEditsAndSeeksPersistImmediately() {
        assertFalse(MusicBatteryPolicy.saveQueue(false, false, false, Long.MAX_VALUE))
        assertTrue(MusicBatteryPolicy.saveQueue(true, false, false, 0))
        assertTrue(MusicBatteryPolicy.saveQueue(false, true, false, 0))
        assertFalse(MusicBatteryPolicy.saveQueue(false, true, true, 29999))
        assertTrue(MusicBatteryPolicy.saveQueue(false, true, true, 30000))
    }
}
