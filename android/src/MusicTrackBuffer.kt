package com.vysp3r.anthology

import java.io.File
import java.io.RandomAccessFile
import java.util.BitSet

/** Private, unlinked scratch file: bounded RAM, no retained download or crash residue. */
class MusicTrackBuffer private constructor(private val file:RandomAccessFile, private val length:Long):MusicRangeCache {
    private val present=BitSet()
    private var closed=false
    @Synchronized override fun read(position:Long):ByteArray? {
        if(closed || position<0 || position%CHUNK_BYTES!=0L || position>=length || !present.get((position/CHUNK_BYTES).toInt())) return null
        val bytes=ByteArray(minOf(CHUNK_BYTES.toLong(),length-position).toInt())
        file.seek(position); file.readFully(bytes); return bytes
    }
    @Synchronized override fun write(position:Long,bytes:ByteArray) {
        check(!closed)
        require(position>=0 && position<length && position%CHUNK_BYTES==0L && bytes.size.toLong()==minOf(CHUNK_BYTES.toLong(),length-position))
        file.seek(position); file.write(bytes); present.set((position/CHUNK_BYTES).toInt())
    }
    @Synchronized fun complete()=!closed && present.cardinality()==((length+CHUNK_BYTES-1)/CHUNK_BYTES).toInt()
    @Synchronized fun contiguousBytes(position:Long):Long {
        if(closed || position<0 || position>=length) return 0
        val first=(position/CHUNK_BYTES).toInt()
        return (minOf(length,present.nextClearBit(first).toLong()*CHUNK_BYTES)-position).coerceAtLeast(0)
    }
    @Synchronized override fun close(){ if(!closed) { closed=true; file.close(); present.clear() } }
    companion object {
        const val CHUNK_BYTES=262144
        const val MAX_BYTES=128L*1024*1024
        fun create(directory:File,length:Long):MusicTrackBuffer? {
            if(length !in 1..MAX_BYTES || directory.usableSpace<length+64L*1024*1024) return null
            var scratch:File?=null; var opened:RandomAccessFile?=null
            return try {
                scratch=File.createTempFile("music-buffer-",".tmp",directory)
                opened=RandomAccessFile(scratch,"rw")
                check(scratch.delete())
                MusicTrackBuffer(opened,length)
            } catch(_:Exception) { opened?.close(); scratch?.delete(); null }
        }
        fun nextIndex(index:Int,count:Int,repeat:String):Int? = when {
            count<2 || repeat=="one" -> null
            index+1<count -> index+1
            repeat=="all" -> 0
            else -> null
        }
        fun prepareNext(position:Long,duration:Long,currentBuffered:Boolean)=
            duration>0 && position in 0..duration && (currentBuffered || position>=5000L)
        // Byte coverage is conservative scheduling guidance, not a VBR time guarantee.
        fun preloadReserve(length:Long,durationMs:Long):Long =
            maxOf(4L*CHUNK_BYTES,if(durationMs>0) (length.toDouble()*30000/durationMs).toLong() else length)
    }
}
