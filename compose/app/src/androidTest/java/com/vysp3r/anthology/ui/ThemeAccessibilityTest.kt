package com.vysp3r.anthology.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ThemeAccessibilityTest {
    @get:Rule val compose = createComposeRule()
    @Test fun highContrastPairsMeetReadableContrastInEveryAvailableTheme() {
        val mode = mutableStateOf(AppearanceMode.Light)
        var colors: ColorScheme? = null
        compose.setContent { AnthologyTheme(AppearancePreferences(mode = mode.value, highContrast = true)) {
            val current = MaterialTheme.colorScheme
            SideEffect { colors = current }
        } }
        for (theme in availableAppearanceModes(android.os.Build.VERSION.SDK_INT >= 31)) {
            compose.runOnIdle { mode.value = theme }
            compose.waitForIdle()
            compose.runOnIdle {
                val palette = requireNotNull(colors)
                val pairs = listOf(palette.primary to palette.onPrimary, palette.primaryContainer to palette.onPrimaryContainer,
                    palette.surface to palette.onSurface, palette.surfaceVariant to palette.onSurfaceVariant,
                    palette.secondary to palette.onSecondary, palette.error to palette.onError)
                for ((background, foreground) in pairs) assertTrue("$theme contrast", contrast(background, foreground) >= 4.5f)
                if (theme == AppearanceMode.Oled && android.os.Build.VERSION.SDK_INT < 31) assertEquals(Color.Black, palette.surface)
            }
        }
    }
    @Test fun ordinaryThemesSeparateTextAndControlsAcrossRaisedSurfaces() {
        val mode = mutableStateOf(AppearanceMode.Light)
        var colors: ColorScheme? = null
        compose.setContent { AnthologyTheme(AppearancePreferences(mode = mode.value)) {
            val current = MaterialTheme.colorScheme
            SideEffect { colors = current }
        } }
        for (theme in availableAppearanceModes(android.os.Build.VERSION.SDK_INT >= 31)) {
            compose.runOnIdle { mode.value = theme }
            compose.waitForIdle()
            compose.runOnIdle {
                val palette = requireNotNull(colors)
                val surfaces = listOf(palette.background, palette.surface, palette.surfaceVariant,
                    palette.surfaceContainerLowest, palette.surfaceContainerLow, palette.surfaceContainer,
                    palette.surfaceContainerHigh, palette.surfaceContainerHighest)
                for (surface in surfaces) {
                    assertTrue("$theme body text", contrast(surface, palette.onSurface) >= 4.5f)
                    assertTrue("$theme supporting text", contrast(surface, palette.onSurfaceVariant) >= 5f)
                    assertTrue("$theme control outline", contrast(surface, palette.outline) >= 3f)
                    assertTrue("$theme divider", contrast(surface, palette.outlineVariant) >= 1.6f)
                }
                assertTrue("$theme highlighted text", contrast(palette.secondaryContainer, palette.onSecondaryContainer) >= 4.5f)
            }
        }
    }
    @Test fun deviceFontPreferencePreservesAndroidAccessibilityScaling() {
        var outerScale = 0f
        var innerScale = 0f
        var reduced = false
        compose.setContent {
            outerScale = LocalDensity.current.fontScale
            AnthologyTheme(AppearancePreferences(textScale = "extra-large"), layout = AppLayout.Compact) {
                val density = LocalDensity.current
                val motion = LocalReducedMotion.current
                SideEffect { innerScale = density.fontScale; reduced = motion }
            }
        }
        compose.runOnIdle { assertEquals(outerScale * 1.3f, innerScale, .001f); assertTrue(reduced) }
    }
    private fun contrast(a: Color, b: Color): Float =
        (maxOf(a.luminance(), b.luminance()) + .05f) / (minOf(a.luminance(), b.luminance()) + .05f)
}
