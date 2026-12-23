package com.vysp3r.anthology.features.media

import androidx.compose.runtime.*
import com.vysp3r.anthology.PublicCommunityPolicy
import com.vysp3r.anthology.SponsorMode
import com.vysp3r.anthology.SponsorSegment

/** One instance per loaded source. A control from an old instance cannot seek the next video. */
internal class VideoSegments(rows: List<SponsorSegment>, modes: Map<String, SponsorMode>) {
    private val enabled = rows.filter { it.highlight || modes[it.category] in listOf(SponsorMode.Auto, SponsorMode.Prompt) }
    private val automatic = enabled.filter { !it.highlight && modes[it.category] == SponsorMode.Auto }
    private val prompts = enabled.filter { !it.highlight && modes[it.category] == SponsorMode.Prompt }
    var markers by mutableStateOf(emptyList<Long>())
        private set
    var prompt by mutableStateOf<SponsorSegment?>(null)
        private set
    var undo by mutableStateOf<Skip?>(null)
        private set
    var highlight by mutableStateOf<Long?>(null)
        private set
    private var duration = -1L
    private var replay: Skip? = null
    data class Skip(val start: Long, val end: Long, val expires: Long)

    fun update(position: Long, length: Long, now: Long, playing: Boolean): Long? {
        if (duration != length) {
            duration = length
            markers = enabled.filter { length > 0 && PublicCommunityPolicy.matchesDuration(it, length) }
                .map { it.startMs }.distinct().sorted()
        }
        if (length <= 0) return null
        highlight = PublicCommunityPolicy.highlightTarget(enabled, position, length)
        if (undo?.let { now >= it.expires || position < it.end } == true) undo = null
        if (replay?.let { position in it.start until it.end } == true) return null
        replay = null
        if (playing) {
            val end = PublicCommunityPolicy.skipTarget(automatic, position, length)
            if (end > position) return skip(position, end, now)
        }
        prompt = prompts.firstOrNull { position in it.startMs until it.endMs && PublicCommunityPolicy.matchesDuration(it, length) }
        return null
    }

    fun accept(segment: SponsorSegment, position: Long, now: Long): Long? {
        if (prompt != segment || position !in segment.startMs until segment.endMs) return null
        return skip(position, segment.endMs, now)
    }

    private fun skip(position: Long, end: Long, now: Long): Long {
        prompt = null
        undo = Skip(position, end, now + 12_000)
        return end
    }

    fun undoSkip(expected: Skip, now: Long): Long? {
        if (undo != expected || now >= expected.expires) return null
        replay = expected
        undo = null
        prompt = null
        return expected.start
    }
}
