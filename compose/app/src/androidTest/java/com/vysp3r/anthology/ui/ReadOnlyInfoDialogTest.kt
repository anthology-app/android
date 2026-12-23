package com.vysp3r.anthology.ui

import androidx.compose.runtime.*
import androidx.compose.material3.Text
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class ReadOnlyInfoDialogTest {
    @get:Rule val compose = createComposeRule()
    @Test fun statusReaderScrollsAndConnectionRecoveryRemainsReachable() {
        var recovery = false
        var layout = AppLayout.Phone
        compose.setContent { AnthologyTheme {
            layout = LocalAppLayout.current
            CompositionLocalProvider(LocalProfileConnectionNotice provides
                ProfileConnectionNotice("Offline", false, true, { recovery = true })) {
                AppScreen("Fixture", statusDetails = (1..40).joinToString("\n") { "Saved content line $it" }) { Text("Screen content") }
            }
        } }
        compose.onNodeWithContentDescription("Offline").performClick()
        compose.onNodeWithText("Content information").assertIsDisplayed()
        // The reader must not recursively offer another offline information dialog.
        compose.onAllNodesWithContentDescription("Offline").assertCountEquals(1)
        val scroll = compose.onNode(hasScrollAction() and hasAnyAncestor(isDialog()))
        if (layout in setOf(AppLayout.Compact, AppLayout.Tv)) {
            val close = if (layout == AppLayout.Compact) compose.onNodeWithContentDescription("Back") else compose.onNodeWithText("Close")
            close.performSemanticsAction(SemanticsActions.RequestFocus) { it() }
            repeat(35) { close.performKeyInput { pressKey(Key.DirectionDown) }; compose.waitForIdle() }
            scroll.assert(SemanticsMatcher("Reader reached end") {
                val range = it.config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange]
                range.value() >= range.maxValue()
            })
        } else scroll.performTouchInput { swipeUp() }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        java.io.File(instrumentation.targetContext.cacheDir, "content-information.png").outputStream().use {
            instrumentation.uiAutomation.takeScreenshot().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        compose.onNodeWithText("Connection details").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(recovery) }
        compose.onNodeWithText("Content information").assertDoesNotExist()
    }
}
