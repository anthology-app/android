package com.vysp3r.anthology.ui

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import com.vysp3r.anthology.NativeSecurity

internal val MEDIA_TABS = listOf("music", "video")

/** Only route names survive recreation. Private items and drafts stay with their owners. */
internal class AppNavigationState(initialPage: String = "music", initialOrigins: List<String> = emptyList(), initialTab: String = initialPage) {
    val page = mutableStateOf(normalize(initialPage))
    var tab by mutableStateOf(normalize(initialTab).takeIf { it in MEDIA_TABS } ?: "music")
        private set
    private var origins by mutableStateOf(initialOrigins.takeLast(12).map(::normalize))
    fun open(destination: String, origin: String = page.value) {
        val target = normalize(destination)
        if (target in MEDIA_TABS) { selectTab(target); return }
        if (target == page.value) return
        origins = (origins + normalize(origin)).takeLast(12)
        page.value = target
    }
    fun selectTab(destination: String) {
        tab = normalize(destination).takeIf { it in MEDIA_TABS } ?: "music"
        page.value = tab
        origins = emptyList()
    }
    fun back() {
        page.value = origins.lastOrNull() ?: tab
        origins = origins.dropLast(1)
    }
    companion object {
        private fun normalize(route: String) = when (route) {
            "videos" -> "video"
            "music", "video", "settings", "offline-settings", "downloads", "passphrase", "two-factor" -> route
            else -> "music"
        }
        val Saver = listSaver<AppNavigationState, String>(
            save = { listOf(it.page.value, it.tab) + it.origins },
            restore = { AppNavigationState(it.firstOrNull() ?: "music", it.drop(2), it.getOrNull(1) ?: "music") })
    }
}

@Composable
internal fun rememberAppNavigation(profileId: String?): AppNavigationState = key(profileId) {
    val context = LocalContext.current
    val preferences = remember(context) { NativeSecurity.prefs(context) }
    val state = rememberSaveable(saver = AppNavigationState.Saver) {
        AppNavigationState(preferences.getString("media-tab-$profileId", "music") ?: "music")
    }
    LaunchedEffect(state.tab, profileId) {
        if (profileId != null) preferences.edit().putString("media-tab-$profileId", state.tab).apply()
    }
    state
}
