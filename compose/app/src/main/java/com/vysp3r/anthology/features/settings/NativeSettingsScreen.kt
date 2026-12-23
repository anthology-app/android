package com.vysp3r.anthology.features.settings

import androidx.compose.runtime.*
import com.vysp3r.anthology.ui.*

@Composable
fun NativeSettingsScreen(onBack: () -> Unit, onCarSetup: () -> Unit, includeDeviceAccess: Boolean = true) {
    SettingsPage("Device settings", onBack) {
        if (includeDeviceAccess) SectionHeading("Application")
        ContentPanel {
            MediaPlaybackSettings(onCarSetup)
        }
    }
}
