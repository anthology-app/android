package com.vysp3r.anthology

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject

@RunWith(AndroidJUnit4::class)
class CarMusicResumeTest {
    @Test fun resumeIsOptInEncryptedAndBoundToExistingProfile() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val owner="car-test-owner";val other="car-test-other"
        fun grant(profile:String)=NativeSecurity.saveGrant(context,JSONObject().put("profileId",profile).put("token","A".repeat(43)))
        try {
            CarMusicResume.configure(context,owner,null);grant(owner)
            val snapshot=JSONObject().put("profileId",owner).put("args",JSONObject().put("position",47.5))
            CarMusicResume.save(context,snapshot)
            assertNull(CarMusicResume.restore(context))
            CarMusicResume.configure(context,owner,"AA:BB:CC:DD:EE:FF")
            CarMusicResume.save(context,snapshot)
            assertEquals(47.5,CarMusicResume.restore(context)!!.getJSONObject("args").getDouble("position"),0.001)
            assertFalse(NativeSecurity.prefs(context).getString("music-car-queue","")!!.contains(owner))
            assertEquals("AA:BB:CC:DD:EE:FF",CarMusicResume.address(context,owner))
            grant(other);assertNull(CarMusicResume.restore(context))
            grant(owner);NativeSecurity.clear(context);assertNull(CarMusicResume.restore(context))
            grant(owner);CarMusicResume.save(context,snapshot);CarMusicResume.configure(context,owner,null)
            assertNull(CarMusicResume.restore(context));assertFalse(CarMusicResume.enabled(context,owner))
        } finally {CarMusicResume.configure(context,owner,null);NativeSecurity.clear(context)}
    }
}
