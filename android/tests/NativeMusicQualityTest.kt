package com.vysp3r.anthology

import org.junit.Assert.assertEquals
import org.junit.Test

class NativeMusicQualityTest {
    @Test fun automaticQualityUsesBalancedAudioUnlessConstrained() {
        for(mask in 0..15) {
            val metered=mask and 1!=0; val dataSaver=mask and 2!=0; val batterySaver=mask and 4!=0; val recovering=mask and 8!=0
            assertEquals(if(mask==0) "normal" else "low",NativeMusicQuality.choose("auto",metered,dataSaver,batterySaver,recovering))
            for(manual in listOf("low","normal","high")) assertEquals(manual,NativeMusicQuality.choose(manual,metered,dataSaver,batterySaver,recovering))
        }
    }
}
