package com.vysp3r.anthology.features.media

import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.ui.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MediaNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun twoTabsRetainTheirBrowseMemoryAndHaveNoAppLauncher() {
        var page by mutableStateOf("music")
        val memories = mutableMapOf<String, ScreenMemory>()
        compose.setContent {
            AnthologyTheme(layout = AppLayout.Phone) {
                MediaNavigationScaffold(page, page, { page = it }, "navigation-fixture", NativeApiClient(), {}) {
                    CompositionLocalProvider(LocalScreenMemory provides memories.getOrPut(page) { ScreenMemory() }) {
                        val visits = rememberScreenValue("visits") { mutableIntStateOf(0) }
                        AppScreen("Library") {
                            Text("$page position ${visits.intValue}")
                            FocusAction("Browse further", { visits.intValue++ })
                        }
                    }
                }
            }
        }
        compose.onNodeWithText("Music").assertIsSelected()
        compose.onNodeWithText("Browse further").performClick()
        compose.onNodeWithText("Videos").performClick().assertIsSelected()
        compose.onNodeWithText("video position 0").assertIsDisplayed()
        compose.onNodeWithText("Music").performClick()
        compose.onNodeWithText("music position 1").assertIsDisplayed()
        for (name in listOf("Home", "Apps", "Mail", "Contacts", "Calendar", "RSS", "Weather", "Files"))
            compose.onNodeWithText(name).assertDoesNotExist()
    }

    @Test fun tabletRailExposesBothDestinations() {
        var page by mutableStateOf("video")
        compose.setContent {
            AnthologyTheme(layout = AppLayout.Tablet) {
                MediaNavigationScaffold(page, page, { page = it }, "rail-fixture", NativeApiClient(), {}) { Text("Library") }
            }
        }
        compose.onNodeWithText("Videos").assertIsSelected()
        compose.onNodeWithText("Music").performClick().assertIsSelected()
    }

    @Test fun installedAppExposesOnlyMediaAndOptionalSyncComponentsAndPermissions() {
        val context = compose.activity
        assertEquals("com.vysp3r.anthology.debug", context.packageName)
        assertEquals("Anthology Dev", context.applicationInfo.loadLabel(context.packageManager).toString())
        @Suppress("DEPRECATION")
        val installed = context.packageManager.getPackageInfo(context.packageName,
            PackageManager.GET_CONFIGURATIONS or PackageManager.GET_PERMISSIONS or PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or PackageManager.GET_PROVIDERS)
        val denied = listOf("READ_CONTACTS", "WRITE_CONTACTS", "ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "REQUEST_INSTALL_PACKAGES", "FOREGROUND_SERVICE_SPECIAL_USE")
        for (permission in denied) assertFalse(permission, installed.requestedPermissions.orEmpty().contains("android.permission.$permission"))
        // Optional QR pairing may request a camera; phones/tablets/TVs without one remain supported.
        assertTrue(installed.requestedPermissions.orEmpty().contains("android.permission.CAMERA"))
        for (feature in installed.reqFeatures.orEmpty().filter { it.name?.startsWith("android.hardware.camera") == true })
            assertEquals(feature.name,0,feature.flags and android.content.pm.FeatureInfo.FLAG_REQUIRED)
        val components = installed.activities.orEmpty().map { it.name } + installed.services.orEmpty().map { it.name } + installed.providers.orEmpty().map { it.name }
        for (retired in listOf("ServiceViewer", "DocumentsProvider", "NotificationStream", "NotificationDelivery", "UpdateProvider"))
            assertFalse(retired, components.any { retired in it })
        assertTrue(components.any { it.endsWith("MusicPlaybackService") })
        assertTrue(components.any { it.endsWith("MediaDownloadWorker") })
    }
}
