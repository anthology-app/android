package com.vysp3r.anthology

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class MusicTrackBufferTest {
    @Test fun reserveRequiresContiguousCoverageAndStopsAtHoles() {
        val dir=Files.createTempDirectory("music-reserve-test").toFile()
        val chunk=MusicTrackBuffer.CHUNK_BYTES
        val buffer=MusicTrackBuffer.create(dir,6L*chunk)!!
        try {
            buffer.write(0,ByteArray(chunk));buffer.write(2L*chunk,ByteArray(chunk))
            assertEquals(chunk-19L,buffer.contiguousBytes(19))
            assertEquals(0L,buffer.contiguousBytes(chunk.toLong()))
            buffer.write(chunk.toLong(),ByteArray(chunk))
            assertEquals(3L*chunk-19,buffer.contiguousBytes(19))
            assertEquals(4L*chunk,MusicTrackBuffer.preloadReserve(2L*1024*1024,120000))
            assertEquals(2L*1024*1024,MusicTrackBuffer.preloadReserve(8L*1024*1024,120000))
        } finally { buffer.close();dir.delete() }
    }
    @Test fun wholeSongUsesUnlinkedFileAndExactChunks() {
        val dir=Files.createTempDirectory("music-buffer-test").toFile()
        val size=MusicTrackBuffer.CHUNK_BYTES
        val buffer=MusicTrackBuffer.create(dir,size+7L)!!
        try {
            assertEquals(0,dir.listFiles()!!.size)
            assertNull(buffer.read(0));assertFalse(buffer.complete())
            val first=ByteArray(size){(it%251).toByte()};val last=ByteArray(7){9}
            buffer.write(size.toLong(),last);buffer.write(0,first)
            assertTrue(buffer.complete());assertArrayEquals(first,buffer.read(0));assertArrayEquals(last,buffer.read(size.toLong()))
            try { buffer.write(1,last);fail("Unaligned write accepted") } catch(_:IllegalArgumentException) {}
            buffer.close();assertNull(buffer.read(0));assertFalse(buffer.complete());buffer.close()
        } finally { buffer.close();dir.delete() }
    }
    @Test fun boundedStorageAndUpcomingQueuePolicy() {
        val dir=Files.createTempDirectory("music-buffer-test").toFile()
        try { assertNull(MusicTrackBuffer.create(dir,0));assertNull(MusicTrackBuffer.create(dir,MusicTrackBuffer.MAX_BYTES+1)) } finally { dir.delete() }
        assertEquals(1,MusicTrackBuffer.nextIndex(0,3,"off"));assertNull(MusicTrackBuffer.nextIndex(2,3,"off"))
        assertEquals(0,MusicTrackBuffer.nextIndex(2,3,"all"));assertNull(MusicTrackBuffer.nextIndex(0,3,"one"));assertNull(MusicTrackBuffer.nextIndex(0,1,"all"))
        assertFalse(MusicTrackBuffer.prepareNext(4999,180000,false));assertTrue(MusicTrackBuffer.prepareNext(5000,180000,false))
        assertTrue(MusicTrackBuffer.prepareNext(0,180000,true));assertFalse(MusicTrackBuffer.prepareNext(0,0,true))
        assertFalse(MusicTrackBuffer.prepareNext(-1,180000,true));assertFalse(MusicTrackBuffer.prepareNext(180001,180000,true))
    }
}
