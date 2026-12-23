package com.vysp3r.anthology.ui

import org.junit.Assert.*
import org.junit.Test

class AdaptivePolicyTest {
    @Test fun deviceTextScaleIsBoundedAndUnknownValuesUseSystemSize() {
        assertEquals(1f, appearanceTextMultiplier("normal"))
        assertEquals(1.15f, appearanceTextMultiplier("large"))
        assertEquals(1.3f, appearanceTextMultiplier("extra-large"))
        assertEquals(1f, appearanceTextMultiplier("100"))
    }
    @Test fun televisionOverridesNarrowWidth() {
        assertEquals(AppLayout.Tv, resolveAppLayout(true, 240, 240))
    }
    @Test fun compactAndTabletBoundariesDoNotPromoteRotatedPhone() {
        assertEquals(AppLayout.Compact, resolveAppLayout(false, 240, 240))
        assertEquals(AppLayout.Compact, resolveAppLayout(false, 320, 320))
        assertEquals(AppLayout.Phone, resolveAppLayout(false, 321, 321))
        assertEquals(AppLayout.Phone, resolveAppLayout(false, 900, 411))
        assertEquals(AppLayout.Tablet, resolveAppLayout(false, 600, 600))
        assertEquals(AppLayout.Phone, resolveAppLayout(false, 599, 800))
    }
    @Test fun oledOnlyAvailableWithoutDynamicColors() {
        assertFalse(availableAppearanceModes(true).contains(AppearanceMode.Oled))
        assertTrue(availableAppearanceModes(false).contains(AppearanceMode.Oled))
    }
    @Test fun selectRequiresReleaseAndHoldNeverBecomesTwoActions() {
        val gesture = SelectKeyGesture()
        assertNull(gesture.up(100))
        gesture.down(100, 0)
        gesture.down(500, 1)
        assertEquals(false, gesture.up(799))
        assertNull(gesture.up(800))
        gesture.down(1000, 0)
        gesture.down(1500, 3)
        assertEquals(true, gesture.up(1700))
        assertNull(gesture.up(1800))
    }
    @Test fun cancelledOrFocusLostHoldDoesNotActivate() {
        val gesture = SelectKeyGesture()
        gesture.down(100, 0)
        gesture.cancel()
        assertNull(gesture.up(1000))
        gesture.down(1000, 2)
        assertNull(gesture.up(2000))
    }
}
