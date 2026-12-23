package com.vysp3r.anthology.features.sharing

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.vysp3r.anthology.ui.AppLayout
import com.vysp3r.anthology.ui.AnthologyTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class TvShareDestinationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun sharedVideoOpensOnlyMediaDestinations() {
        val text = "https://youtu.be/ABCDEFGHIJK"
        var opened: Pair<String, String?>? = null
        compose.setContent {
            val pixels = LocalConfiguration.current.screenWidthDp * LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(pixels / 960f)) {
                AnthologyTheme(layout = AppLayout.Tv) {
                    Box(Modifier.size(960.dp, 480.dp)) {
                        ShareDestination(SharedEntry(text, "fixture"), "Alex", false, {},
                            onOpen = { destination, id, _ -> opened = destination to id })
                    }
                }
            }
        }
        compose.onNodeWithText("Open in Videos").assertIsDisplayed()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus) { it() }
        compose.onNodeWithText("Open in Videos").performKeyInput { pressKey(Key.DirectionCenter) }
        compose.waitUntil(5000) { opened != null }
        compose.runOnIdle { assertEquals("video" to "ABCDEFGHIJK", opened) }
    }
}
