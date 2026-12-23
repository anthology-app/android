package com.vysp3r.anthology.ui

import org.junit.Assert.*
import org.junit.Test

class MediaNavigationStateTest {
    @Test fun removedRoutesCannotBeRestoredOrOpened() {
        for (route in listOf("home", "mail", "calendar", "notifications", "files", "web", "infrastructure")) {
            val state = AppNavigationState(route)
            assertEquals("music", state.page.value)
            state.open(route)
            assertEquals("music", state.page.value)
        }
    }
    @Test fun sharedSettingsReturnToTheSelectedTabWithoutAccumulatingTabHistory() {
        val state = AppNavigationState("videos")
        state.open("settings")
        state.open("offline-settings")
        state.back()
        assertEquals("settings", state.page.value)
        state.back()
        assertEquals("video", state.page.value)
        state.selectTab("music")
        state.back()
        assertEquals("music", state.page.value)
    }
}
