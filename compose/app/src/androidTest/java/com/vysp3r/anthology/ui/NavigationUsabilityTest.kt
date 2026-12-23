package com.vysp3r.anthology.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.features.settings.SettingsScreen
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection

@OptIn(ExperimentalTestApi::class)
class NavigationUsabilityTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun mediaTabsKeepIndependentOriginsAcrossRecreationAndProfiles() {
        var owner by mutableStateOf("navigation-${java.util.UUID.randomUUID()}")
        lateinit var navigation: AppNavigationState
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            navigation = rememberAppNavigation(owner)
            AnthologyTheme {
                AppScreen(navigation.page.value, { navigation.back() }) {
                    FocusAction("Open music", { navigation.selectTab("music") })
                    FocusAction("Open videos", { navigation.selectTab("video") })
                    FocusAction("Manage downloads", { navigation.open("offline-settings") })
                    FocusAction("Open settings", { navigation.open("settings") })
                }
            }
        }
        compose.onNodeWithText("Open videos").performClick()
        compose.onNodeWithText("Open settings").performClick()
        compose.onNodeWithText("Manage downloads").performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.runOnIdle { assertEquals("settings", navigation.page.value) }
        compose.onNodeWithContentDescription("Back").performClick()
        compose.runOnIdle { assertEquals("video", navigation.page.value) }
        compose.onNodeWithText("Open music").performClick()
        compose.onNodeWithText("Manage downloads").performClick()
        compose.onNodeWithText("Open videos").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.runOnIdle { assertEquals("video", navigation.page.value) }
        compose.runOnIdle { owner = "navigation-${java.util.UUID.randomUUID()}" }
        compose.runOnIdle { assertEquals("music", navigation.page.value) }
    }

    @Test fun predictiveBackCancellationKeepsTheScreenAndCommitReturnsOnce() {
        var backs = 0
        compose.setContent {
            AnthologyTheme(layout = AppLayout.Phone) {
                AppScreen("Item details", { backs++ }) { FocusAction("Item", {}) }
            }
        }
        val dispatcher = compose.activity.onBackPressedDispatcher
        compose.runOnIdle { dispatcher.dispatchOnBackStarted(androidx.activity.BackEventCompat(0f, 0f, 0f, 0)) }
        compose.runOnIdle { dispatcher.dispatchOnBackProgressed(androidx.activity.BackEventCompat(80f, 0f, .7f, 0)) }
        compose.runOnIdle { dispatcher.dispatchOnBackCancelled() }
        compose.runOnIdle { assertEquals(0, backs) }
        compose.onNodeWithText("Item details").assertIsDisplayed()
        compose.runOnIdle { dispatcher.dispatchOnBackStarted(androidx.activity.BackEventCompat(0f, 0f, 0f, 0)) }
        compose.runOnIdle { dispatcher.dispatchOnBackProgressed(androidx.activity.BackEventCompat(100f, 0f, 1f, 0)) }
        compose.runOnIdle { dispatcher.onBackPressed() }
        compose.runOnIdle { assertEquals(1, backs) }
    }

    @Test fun compactPrimaryActionStaysVisibleAndHeldActionIsAccessible() {
        var saved = 0
        var menu = 0
        compose.setContent {
            AnthologyTheme(layout = AppLayout.Compact) {
                AppScreen("Edit contact", actions = {
                    AppActionBar(listOf(MenuAction("cancel", "Cancel editing") {},
                        MenuAction("save", "Save contact changes", tone = ActionTone.Primary) { saved++ }))
                }) {
                    AppItemRow("Contact", {}, onActions = { menu++ })
                }
            }
        }
        compose.onNodeWithText("Save contact changes").assertIsDisplayed().performClick()
        val actions = compose.onNodeWithText("Contact").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        compose.runOnIdle { assertTrue(actions.single().action()); assertEquals(1, saved); assertEquals(1, menu) }
    }

}
