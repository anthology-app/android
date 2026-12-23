package com.vysp3r.anthology.features.media

import com.vysp3r.anthology.LocalMediaStreams

object MediaRelayPolicy {
    fun allowed(address: String, surface: String = "video"): Boolean =
        surface in setOf("video", "music-visual") &&
            (LocalMediaStreams.allowed(address) || LocalMediaStreams.generatedManifest(address))

    fun rangeLength(header: String, start: Long, requestedEnd: Long, knownTotal: Long?, maximum: Int = 262144): Pair<Int, Long> {
        val match = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)").matchEntire(header)
            ?: throw IllegalArgumentException("Invalid video range")
        val receivedStart = match.groupValues[1].toLong()
        val finish = match.groupValues[2].toLong()
        val total = match.groupValues[3].toLong()
        require(start >= 0 && total > start && receivedStart == start && finish == minOf(requestedEnd, total - 1))
        require(knownTotal == null || knownTotal == total)
        val length = finish - start + 1
        require(length in 1..maximum)
        return Pair(length.toInt(), total)
    }
}
