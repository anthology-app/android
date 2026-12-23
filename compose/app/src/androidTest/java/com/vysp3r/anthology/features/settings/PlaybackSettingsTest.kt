package com.vysp3r.anthology.features.settings

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.*
import com.vysp3r.anthology.ui.AnthologyTheme
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*

class PlaybackSettingsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val profile = "playback-settings-fixture"
    @Before fun seed() {
        NativeSecurity.saveGrant(context, JSONObject().put("profileId", profile))
        CarMusicResume.configure(context, profile, null)
        NativeSecurity.prefs(context).edit().putBoolean("music-bluetooth-$profile", false).commit()
    }
    @After fun cleanup() { CarMusicResume.configure(context, profile, null) }
    @Test fun unifiedAutoResumeRequestsSetupAndCanBeDisabled() {
        var setup = 0
        compose.setContent { AnthologyTheme { NativeSettingsScreen({}, { setup++ }) } }
        compose.onNodeWithText("VPN automation").assertDoesNotExist()
        compose.onNodeWithText("App updates").assertDoesNotExist()
        compose.onNodeWithText("Updates with Obtainium").assertDoesNotExist()
        compose.onNodeWithText("Auto-resume").performScrollTo().assertIsOff().performClick()
        assertEquals(1, setup)
        // A setup callback alone must not enable background playback.
        assertFalse(CarMusicResume.enabled(context, profile))
        compose.runOnIdle { CarMusicResume.setEnabled(context, profile, true) }
        compose.waitUntil(8000) {
            compose.onAllNodes(hasText("Auto-resume") and isOn()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Auto-resume").performScrollTo().assertIsOn().performClick()
        compose.waitUntil(8000) { !CarMusicResume.enabled(context, profile) }
        compose.onNodeWithText("Auto-resume").assertIsOff()
        capture()
    }
    @Test fun mainSettingsDoNotOfferInAppUpdateActions() {
        compose.setContent { AnthologyTheme {
            SettingsScreen(profile, "Your library", offline = false, onBack = {}, onStorage = {}, onCarSetup = {})
        } }
        compose.onNodeWithText("Playback").assertExists()
        compose.onNodeWithText("App updates").assertDoesNotExist()
        compose.onNodeWithText("Updates with Obtainium").assertDoesNotExist()
    }
    @Test fun settingsMusicAutoplayUsesTheMusicQueuePreference() {
        val prefs = NativeSecurity.prefs(context)
        prefs.edit().remove("compose-music-autoplay-$profile").remove("compose-video-autoplay-$profile").commit()
        compose.setContent { AnthologyTheme {
            SettingsScreen(profile, "Your library", offline = false, onBack = {}, onStorage = {}, onCarSetup = {})
        } }
        compose.onNodeWithText("Playback").performClick()
        compose.onNodeWithText("Music autoplay").performScrollTo().assertIsOff().performClick()
        compose.onNodeWithText("Music autoplay").assertIsOn()
        assertTrue(PlaybackPreferences.musicAutoplay(context, profile))
        assertFalse(PlaybackPreferences.videoAutoplay(context, profile))
        compose.onNodeWithText("Music autoplay").performClick()
        assertFalse(PlaybackPreferences.musicAutoplay(context, profile))
    }
    @Test fun readinessAndEnablementStayBoundToTheUnlockedProfile() {
        assertEquals("Off", carPlaybackStatus(context, profile).summary)
        CarMusicResume.setEnabled(context, profile, true)
        val status = carPlaybackStatus(context, profile)
        assertTrue(status.enabled)
        assertTrue(status.summary in setOf("On", "Needs permission", "Bluetooth unavailable",
            "Bluetooth off", "Background access limited", "Status unavailable"))
        if (status.summary != "On") assertTrue(status.guidance.isNotBlank())
        NativeSecurity.saveGrant(context, JSONObject().put("profileId", "other-owner"))
        val unavailable = carPlaybackStatus(context, profile)
        assertEquals("Unavailable", unavailable.summary)
        assertFalse(unavailable.enabled)
        assertFalse(CarMusicResume.enabled(context, "other-owner"))
    }
    private fun capture() {
        compose.waitForIdle()
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        val directory = java.io.File(context.cacheDir, "playback-captures").apply { mkdirs() }
        java.io.File(directory, "overview.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
}
