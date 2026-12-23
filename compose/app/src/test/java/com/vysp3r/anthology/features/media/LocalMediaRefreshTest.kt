package com.vysp3r.anthology.features.media

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LocalMediaRefreshTest {
    @Test fun idleDoesNotReadAndBurstsConflateUntilTheNextRefresh() = runTest {
        var signal: (() -> Unit)? = null
        var reads = 0
        val job = launch { observeLocalMedia({ listener -> signal = listener; java.io.Closeable { signal = null } }) { reads++ } }
        runCurrent()
        assertEquals(1, reads)
        advanceTimeBy(60_000); runCurrent()
        assertEquals(1, reads)
        signal!!(); runCurrent()
        assertEquals(2, reads)
        repeat(100) { signal!!() }; runCurrent()
        assertEquals(2, reads)
        advanceTimeBy(2_000); runCurrent()
        assertEquals(3, reads)
        advanceTimeBy(60_000); runCurrent()
        assertEquals(3, reads)
        job.cancelAndJoin()
        assertNull(signal)
    }

    @Test fun writesDuringReadAreRetainedAndResumeRechecksTheStore() = runTest {
        var signal: (() -> Unit)? = null
        var reads = 0
        val subscribe: (() -> Unit) -> java.io.Closeable = { listener ->
            signal = listener; java.io.Closeable { signal = null }
        }
        val first = launch { observeLocalMedia(subscribe) { reads++; if (reads == 1) signal!!() } }
        runCurrent(); assertEquals(1, reads)
        advanceTimeBy(2_000); runCurrent(); assertEquals(2, reads)
        first.cancelAndJoin(); assertNull(signal)
        val resumed = launch { observeLocalMedia(subscribe) { reads++ } }
        runCurrent(); assertEquals(3, reads)
        resumed.cancelAndJoin(); assertNull(signal)
    }
}
