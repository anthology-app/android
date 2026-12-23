@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
package com.vysp3r.anthology.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class CompactScrollingTest {
    @Test fun visibleFocusedFieldDoesNotChaseTelevisionPivot() {
        assertEquals(0f, CompactBringIntoViewSpec.calculateScrollDistance(142f, 168f, 528f), 0f)
        assertEquals(0f, CompactBringIntoViewSpec.calculateScrollDistance(143f, 168f, 528f), 0f)
    }
    @Test fun clippedFieldMovesOnlyToNearestVisibleEdge() {
        assertEquals(-8f, CompactBringIntoViewSpec.calculateScrollDistance(-8f, 84f, 192f), 0f)
        assertEquals(12f, CompactBringIntoViewSpec.calculateScrollDistance(120f, 84f, 192f), 0f)
        assertEquals(0f, CompactBringIntoViewSpec.calculateScrollDistance(-8f, 220f, 192f), 0f)
    }
    @Test fun tvKeepsVisibleControlsStationaryAndRevealsClippedControls() {
        val pivot = object : androidx.compose.foundation.gestures.BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) = offset - containerSize * .3f
        }
        val spec = TvBringIntoViewSpec(pivot)
        // Integer placement straddles the 158.4-pixel pivot on a 528-pixel viewport.
        assertEquals(0f, spec.calculateScrollDistance(158f, 80f, 528f), 0f)
        assertEquals(0f, spec.calculateScrollDistance(159f, 80f, 528f), 0f)
        for (offset in listOf(100f, 150f, 170f, 300f)) {
            assertEquals(0f, spec.calculateScrollDistance(offset, 80f, 528f), 0f)
        }
        for (offset in listOf(-10f, 480f, 530f)) {
            assertEquals(pivot.calculateScrollDistance(offset, 80f, 528f), spec.calculateScrollDistance(offset, 80f, 528f), 0f)
        }
    }
}
