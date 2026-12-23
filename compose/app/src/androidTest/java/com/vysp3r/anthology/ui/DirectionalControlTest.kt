package com.vysp3r.anthology.ui

import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
class DirectionalControlTest {
    @get:Rule val compose = createComposeRule()
    @Test fun touchHoldAndAccessibilityExposeActionsWithoutActivating() {
        var activated=0
        var menus=0
        val enabled=androidx.compose.runtime.mutableStateOf(true)
        compose.setContent {
            AnthologyTheme(layout=AppLayout.Phone) {
                FocusAction("Song", {activated++}, enabled=enabled.value, onHeldSelect={menus++})
            }
        }
        compose.onNodeWithText("Song").performTouchInput { down(center); advanceEventTime(800); moveTo(center) }
        compose.runOnIdle { assertEquals(0,menus); assertEquals(0,activated) }
        compose.onNodeWithText("Song").performTouchInput { up() }
        compose.runOnIdle { assertEquals(1,menus); assertEquals(0,activated) }
        compose.onNodeWithText("Song").performTouchInput { click() }
        compose.runOnIdle { assertEquals(1,menus); assertEquals(1,activated) }
        compose.onNodeWithText("Song").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnLongClick) { it() }
        compose.runOnIdle { assertEquals(2,menus) }
        compose.onNodeWithText("Song").performTouchInput { down(center); advanceEventTime(800); cancel() }
        compose.runOnIdle { assertEquals(2,menus); assertEquals(1,activated) }
        compose.onNodeWithText("Song").performTouchInput {
            down(center); advanceEventTime(800)
            moveTo(androidx.compose.ui.geometry.Offset(centerX, bottom + 100f)); up()
        }
        compose.runOnIdle { assertEquals(2,menus); assertEquals(1,activated); enabled.value=false }
        compose.onNodeWithText("Song").assertIsNotEnabled().performTouchInput { longClick() }
        compose.runOnIdle { assertEquals(2,menus); assertEquals(1,activated) }
    }
    @Test fun phoneActionMenuBackDismissesWithoutActivatingItem() {
        var activated=0
        compose.setContent {
            AnthologyTheme(layout=AppLayout.Phone) {
                val menu=androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
                FocusAction("Song", {activated++}, onHeldSelect={menu.value=true})
                if(menu.value) AdaptiveActionMenu("Track actions", listOf(MenuAction("queue", "Add to queue") {}, MenuAction("remove", "Remove download", tone = ActionTone.Danger) { activated++ }), {menu.value=false})
            }
        }
        compose.onNodeWithText("Song").performTouchInput { longClick() }
        compose.onNodeWithText("Add to queue").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(0,activated) }
        val context=androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val bitmap=requireNotNull(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        java.io.File(java.io.File(context.cacheDir,"navigation-captures").apply {mkdirs()},"phone-menu.png").outputStream().use {
            assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))
        }
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.onNodeWithText("Add to queue").assertDoesNotExist()
        compose.onNodeWithText("Song").assertIsDisplayed()
    }
    @Test fun multilineFieldHasExplicitEditingAndDirectionalExit() {
        compose.setContent {
            AnthologyTheme(layout = AppLayout.Compact) {
                androidx.compose.foundation.layout.Column {
                    val value = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("") }
                    NativeTextField(value.value, { value.value = it }, label = { androidx.compose.material3.Text("Notes") }, maxLines = 3)
                    FocusAction("Save notes", {})
                }
            }
        }
        compose.onNodeWithText("Notes").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus) { it() }
        compose.onNodeWithText("Notes").performKeyInput { pressKey(Key.DirectionCenter) }
        compose.onNodeWithText("Notes").performTextInput("Line one\nLine two")
        compose.onNodeWithText("Notes").performKeyInput { pressKey(Key.DirectionCenter); pressKey(Key.DirectionDown) }
        compose.onNodeWithText("Save notes").assertIsFocused()
    }

    @Test fun backFromDirectionalMenuRestoresOriginFocus() {
        compose.setContent {
            AnthologyTheme(layout = AppLayout.Compact) {
                val memory = rememberFocusMemory("menu-fixture")
                val menu = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
                FocusAction("Track actions", {}, onHeldSelect = { menu.value = true }, memory = memory, focusId = "track")
                RestoreDirectionalFocus(memory, "track", "menu-fixture")
                if (menu.value) AdaptiveActionMenu("Track", listOf(MenuAction("queue", "Add to queue") {}, MenuAction("remove", "Remove download", tone = ActionTone.Danger) {}), { menu.value = false })
            }
        }
        compose.onNodeWithText("Track actions").assertIsFocused().performKeyInput {
            keyDown(Key.DirectionCenter); advanceEventTime(800); keyUp(Key.DirectionCenter)
        }
        compose.onNodeWithText("Add to queue").assertIsDisplayed()
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()
        compose.onNodeWithText("Track actions").assertIsFocused()
        compose.onNodeWithText("Add to queue").assertDoesNotExist()
    }

    @Test fun heldSelectOpensOneMenuAndShortSelectActivatesOnce() {
        var activated = 0
        var menus = 0
        compose.setContent {
            AnthologyTheme(layout = AppLayout.Compact) {
                val memory = rememberFocusMemory("fixture")
                FocusAction("Song", { activated++ }, onHeldSelect = { menus++ }, memory = memory, focusId = "song")
                RestoreDirectionalFocus(memory, "song", "fixture")
            }
        }
        // Dialog/window attachment can finish after Compose first becomes idle.
        compose.waitUntil(5000) {
            compose.onAllNodes(hasText("Song") and isFocused()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Song").assertIsFocused().performKeyInput {
            keyDown(Key.DirectionCenter)
            advanceEventTime(800)
            keyUp(Key.DirectionCenter)
        }
        compose.runOnIdle { assertEquals(1, menus); assertEquals(0, activated) }
        compose.onNodeWithText("Song").performKeyInput { pressKey(Key.DirectionCenter) }
        compose.runOnIdle { assertEquals(1, menus); assertEquals(1, activated) }
        compose.onNodeWithText("Song").performKeyInput { pressKey(Key.Spacebar) }
        compose.runOnIdle { assertEquals(1, menus); assertEquals(2, activated) }
    }
}
