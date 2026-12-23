package com.vysp3r.anthology

import org.junit.Assert.*
import org.junit.Test

class MusicStartupTimingTest {
    @Test fun oneMonotonicSampleIncludesServiceStartupAndEndsOnce() {
        var now=1000L;val output=mutableListOf<String>()
        val timing=MusicStartupTiming({now},output::add)
        timing.start(900);now=1100;timing.stage("source-ready");timing.stage("source-ready")
        now=1200;timing.stage("decoder-ready");now=1250;timing.finish();timing.finish()
        assertEquals(3,output.size)
        assertTrue(output.last().contains("durationMs=350 status=ok trigger=selection source=stream"))
        assertFalse(timing.active())
    }
    @Test fun replacementPauseAndTimeoutDoNotBecomeSuccessfulSamples() {
        var now=1000L;val output=mutableListOf<String>()
        val timing=MusicStartupTiming({now},output::add)
        timing.start();now+=50;timing.start(kind="automatic");timing.source("prepared")
        now+=60;timing.finish("timeout")
        assertTrue(output[0].contains("status=aborted"));assertTrue(output[1].contains("status=timeout trigger=automatic source=prepared"))
        assertFalse(output.any { it.contains("status=ok") })
        timing.start(Long.MAX_VALUE,"resume");now+=20;timing.finish()
        assertTrue(output.last().contains("durationMs=20"))
    }
    @Test fun arbitraryLabelsCannotLeakIntoDiagnostics() {
        val timing=MusicStartupTiming({1000L}) { fail("Unexpected diagnostic") }
        for(action in listOf<()->Unit>({timing.start(kind="private-song")},{timing.source("secret-url")},{timing.stage("profile-id")},{timing.finish("token")})) {
            try { action();fail("Unbounded label") } catch(_:IllegalArgumentException) {}
        }
    }
}
