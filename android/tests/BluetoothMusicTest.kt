package com.vysp3r.anthology

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BluetoothMusicTest {
    @Test fun existingOutputsDoNotAutostartAndReconnectTriggersOnce() {
        val outputs=BluetoothMusicConnections()
        outputs.seed(listOf(11))
        assertFalse(outputs.add(listOf(11)))
        assertFalse(outputs.add(emptyList()))
        assertTrue(outputs.add(listOf(12,13)))
        assertFalse(outputs.add(listOf(12,13)))
        outputs.remove(listOf(11))
        assertTrue(outputs.add(listOf(11)))
    }
    @Test fun defaultOffAndSettingsAreProfileScoped() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val one="bluetooth-test-one"; val two="bluetooth-test-two"
        val prefs=NativeSecurity.prefs(context)
        prefs.edit().remove("music-bluetooth-$one").remove("music-bluetooth-$two").commit()
        try {
            assertFalse(BluetoothMusicResume.enabled(context,one))
            prefs.edit().putBoolean("music-bluetooth-$one",true).commit()
            assertTrue(BluetoothMusicResume.enabled(context,one))
            assertFalse(BluetoothMusicResume.enabled(context,two))
            assertFalse(BluetoothMusicResume.enabled(context,""))
        } finally { prefs.edit().remove("music-bluetooth-$one").remove("music-bluetooth-$two").commit() }
    }
}
