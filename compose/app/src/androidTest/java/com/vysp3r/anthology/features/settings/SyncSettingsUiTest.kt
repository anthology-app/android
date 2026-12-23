package com.vysp3r.anthology.features.settings

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.sync.SyncManager
import com.vysp3r.anthology.sync.SyncRecovery
import com.vysp3r.anthology.ui.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

@OptIn(ExperimentalTestApi::class)
class SyncSettingsUiTest {
    @get:Rule val compose = createComposeRule()
    private val context: Context = ApplicationProvider.getApplicationContext()
    @After fun cleanup() = runBlocking { SyncManager.setEnabled(context, false) }

    @Test fun lightSettingsExposeKeyboardAccessibleDisabledControl() = settings(false)
    @Test fun darkSettingsExposeKeyboardAccessibleDisabledControl() = settings(true)

    @Test fun tvManualPairingAndKeyboardAddressRemainReachable() {
        settings(true, AppLayout.Tv, true)
        compose.onNodeWithText("Pair desktop").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("Connection details").performScrollTo().performClick()
        val address = compose.onNodeWithText("Desktop HTTPS address (optional override)")
        address.performScrollTo().performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        address.performKeyInput { pressKey(Key.DirectionCenter) }
        address.performTextInput("https://100.64.0.2:8743")
        compose.onNodeWithText("Find nearby desktop").assertDoesNotExist()
        compose.onNodeWithText("Pairing code").performScrollTo().assertHasClickAction()
        assertFalse(SyncManager.status(context).paired)
    }

    @Test fun pairingRequiresExplicitFingerprintConfirmation() {
        if (android.os.Build.VERSION.SDK_INT >= 37) {
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, SyncManager.LOCAL_PERMISSION)
        }
        settings(false, enabled = true)
        val code = compose.onNode(hasSetTextAction() and hasText("Pairing code"))
        code.performScrollTo().performTextInput("invalid")
        compose.onNodeWithText("Paste the complete pairing code from Desktop.").assertExists()
        compose.onNodeWithText("Pair desktop").performScrollTo().assertIsNotEnabled()
        val invitation = "anthology-sync://pair?address=https%3A%2F%2F100.64.0.2%3A8743" +
            "&fingerprint=${"1".repeat(64)}&secret=${"2".repeat(64)}"
        code.performScrollTo().performTextReplacement(invitation)
        compose.onNodeWithText("Pair desktop").performScrollTo().performClick()
        compose.onNodeWithText("Verify desktop fingerprint").assertIsDisplayed()
        compose.onNodeWithText("Fingerprint matches").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertFalse(SyncManager.status(context).paired)
    }

    @Test fun pausedCatchUpShowsExactProgressAndFallsBackForOlderDesktop() {
        if (android.os.Build.VERSION.SDK_INT >= 37) {
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, SyncManager.LOCAL_PERMISSION)
        }
        NativeSecurity.ensureLocal(context)
        settings(dark = true, enabled = true, transferInProgress = true)
        val fraction = ProgressBarRangeInfo(128f / 150, 0f..1f)
        val bar = SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, fraction)
        compose.onNodeWithText("Waiting to resume sync").assertIsDisplayed()
        compose.onNodeWithText("128 of 150 desktop updates received").assertIsDisplayed()
        compose.onNode(bar).assertIsDisplayed()
        compose.onNodeWithText("32 of 90 updates sent to Desktop").assertIsDisplayed()
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo,
            ProgressBarRangeInfo(32f / 90, 0f..1f))).assertIsDisplayed()
        SyncManager.preferences(context).edit().remove("receive_remaining").commit()
        compose.onNodeWithText("128 desktop updates received").assertIsDisplayed()
        compose.onNode(bar).assertDoesNotExist()
    }

    @Test fun recoveryPromptsPairingAndOffersACheckAfterUpdates() {
        if (android.os.Build.VERSION.SDK_INT >= 37) {
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, SyncManager.LOCAL_PERMISSION)
        }
        NativeSecurity.ensureLocal(context)
        settings(dark = false, enabled = true, transferInProgress = true)
        SyncManager.error(context, "Pairing expired", SyncRecovery.PAIR_AGAIN)
        compose.onNodeWithText("Pair Desktop again").assertIsDisplayed()
        compose.onNodeWithText("Pair again").performScrollTo().performClick()
        compose.onNodeWithText("Pair again?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertTrue(SyncManager.status(context).paired)

        SyncManager.error(context, "The apps use different sync versions.", SyncRecovery.UPDATE_APPS)
        compose.onNodeWithText("Update both apps").assertIsDisplayed()
        compose.onNodeWithText("Check again").performScrollTo().assertHasClickAction()
        compose.onNodeWithText("Sync now").assertDoesNotExist()
    }

    private fun settings(dark: Boolean, layout: AppLayout = AppLayout.Phone, enabled: Boolean = false,
        transferInProgress: Boolean = false) {
        val preferences = SyncManager.preferences(context).edit().clear().putBoolean("enabled", enabled)
        if (transferInProgress) preferences.putBoolean("paired", true).putBoolean("incoming_more", true)
            .putBoolean("transfer_active", true).putInt("transfer_received", 128).putLong("receive_remaining", 22)
            .putInt("transfer_sent", 32).putInt("send_remaining", 58)
        preferences.commit()
        compose.setContent {
            androidx.compose.material3.MaterialTheme(colorScheme = if (dark) androidx.compose.material3.darkColorScheme() else androidx.compose.material3.lightColorScheme()) {
                CompositionLocalProvider(LocalAppLayout provides layout) {
                    SettingsPage("Sync") { ContentPanel { SyncSettings() } }
                }
            }
        }
        compose.onNodeWithText("Sync with desktop").assertIsDisplayed().assertHasClickAction()
            .performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        assertEquals(enabled, SyncManager.enabled(context))
        if (enabled) return
        compose.onNodeWithText("Keep Anthology open on your desktop to sync over your LAN or VPN. Both apps work offline; changes wait safely on each device.").assertIsDisplayed()
        val directory = File(context.cacheDir, "sync-captures").apply { mkdirs() }
        File(directory, if(dark) "sync-dark.png" else "sync-light.png").outputStream().use { output ->
            compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output)
        }
    }
}
