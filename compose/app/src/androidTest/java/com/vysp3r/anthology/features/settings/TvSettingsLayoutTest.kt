package com.vysp3r.anthology.features.settings

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.vysp3r.anthology.ui.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class TvSettingsLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test fun tvConnectionFormUsesWidthAndKeepsSaveReachable() {
        val configuration = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration
        org.junit.Assume.assumeTrue("TV landscape viewport", configuration.screenWidthDp >= 900)
        var saved = false
        var fontScale = 1f
        compose.setContent {
            AnthologyTheme(preferences = AppearancePreferences(textScale = androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("text_scale") ?: "normal")) {
                fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
                CompositionLocalProvider(LocalAppLayout provides AppLayout.Tv) {
                    SettingsPage("Mail") {
                        ContentPanel {
                            StringForm(listOf(
                                FormField("username", "Username"), FormField("password", "Password", secret = true),
                                FormField("imap", "IMAP host"), FormField("imapPort", "IMAP port", "993"),
                                FormField("smtp", "SMTP host"), FormField("smtpPort", "SMTP port", "465")
                            ), "Save connection", false) { saved = true }
                        }
                    }
                }
            }
        }
        val username = compose.onNodeWithText("Username").fetchSemanticsNode().boundsInRoot
        val password = compose.onNodeWithText("Password").fetchSemanticsNode().boundsInRoot
        if (fontScale <= 1.1f) {
            assertEquals(username.top, password.top, 2f)
            assertTrue(password.left > username.left)
        } else {
            assertTrue("Large text retains readable stacked fields", password.top > username.top)
            compose.onNodeWithText("Save connection").performScrollTo()
        }
        compose.onNodeWithText("Save connection").assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        compose.onNodeWithText("Save connection").performKeyInput { pressKey(Key.DirectionCenter) }
        compose.runOnIdle { assertTrue(saved) }
    }
}
