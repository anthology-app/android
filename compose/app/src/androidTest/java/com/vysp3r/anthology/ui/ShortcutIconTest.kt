package com.vysp3r.anthology.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ShortcutIconTest {
    @get:Rule val compose = createComposeRule()
    @Test fun serviceLogosRemainVisibleInLightAndDarkThemes() {
        val mode = mutableStateOf(AppearanceMode.Light)
        compose.setContent { AnthologyTheme(AppearancePreferences(mode = mode.value)) {
            Surface { Column(Modifier.padding(8.dp)) {
                listOf("aiostreams.webp", "arma-reforger.svg", "searxng.webp", "libretranslate.webp").forEach { asset ->
                    Row { ShortcutIcon(asset, Modifier.size(40.dp).testTag(asset)); Text(asset.substringBefore('.')) }
                }
            } }
        } }
        val directory = java.io.File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "media-captures").apply { mkdirs() }
        for (theme in listOf(AppearanceMode.Light, AppearanceMode.Dark)) {
            compose.runOnIdle { mode.value = theme }
            compose.waitForIdle()
            for (asset in listOf("aiostreams.webp", "arma-reforger.svg")) {
                val bitmap = compose.onNodeWithTag(asset).captureToImage().asAndroidBitmap()
                var ink = 0
                for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
                    val pixel = bitmap.getPixel(x, y)
                    if (android.graphics.Color.alpha(pixel) > 240 &&
                        (if (theme == AppearanceMode.Light) android.graphics.Color.red(pixel) < 30 else android.graphics.Color.red(pixel) > 225)) ink++
                }
                assertTrue("$asset needs visible logo pixels in $theme", ink > bitmap.width * bitmap.height / 20)
            }
            java.io.File(directory, "shortcut-icons-$theme.png").outputStream().use {
                compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        assertEquals("aiostreams.webp", shortcutIconForUrl("https://aiostreams.vysp3r.com/"))
        assertNull(shortcutIconForUrl("https://aiostreams.vysp3r.com.evil.invalid/"))
    }
}
