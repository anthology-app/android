@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
package com.vysp3r.anthology.ui

import androidx.compose.foundation.gestures.BringIntoViewSpec

/**
 * Compact forms scroll only enough to reveal the focused control. The framework's
 * television pivot is selected from device UI mode, not our presentation choice;
 * inheriting it for a compact viewport can alternate across a fractional pixel.
 * BringIntoViewSpec's default implementation is the pinned library's nearest-edge
 * policy. TV also leaves already-visible controls stationary.
 */
internal val CompactBringIntoViewSpec = object : BringIntoViewSpec {}

/** A fractional TV pivot can alternate after integer-pixel placement forever. */
internal class TvBringIntoViewSpec(private val delegate: BringIntoViewSpec) : BringIntoViewSpec by delegate {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        // Do not move a complete visible control toward the TV pivot on every key press.
        if (offset >= 0f && offset + size <= containerSize) return 0f
        val distance = delegate.calculateScrollDistance(offset, size, containerSize)
        return if (kotlin.math.abs(distance) < 1f) 0f else distance
    }
}
