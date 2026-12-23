package com.vysp3r.anthology

import android.os.Bundle
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.viewModels
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import com.vysp3r.anthology.state.SessionModel
import com.vysp3r.anthology.ui.*
import com.vysp3r.anthology.features.media.*
import com.vysp3r.anthology.features.settings.*

/** Music and Videos share a local library, navigation and device storage. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MainActivity : ComponentActivity() {
    private val session: SessionModel by viewModels()
    private lateinit var exports: FileExports
    private lateinit var carSetup: CarResumeSetup
    private var restoreVideoWatch by mutableStateOf(false)
    private var setupOpen by mutableStateOf(false)
    private var exitBackAt = 0L
    private var incomingShare by mutableStateOf<com.vysp3r.anthology.features.sharing.SharedEntry?>(null)
    private var pendingShortcut by mutableStateOf<String?>(null)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (AppTaskNavigation.redirectOrRegister(this)) return
        RetiredFeatures.disable(this)
        applyDefaultOrientation()
        enableEdgeToEdge()
        exports = FileExports(this)
        carSetup = CarResumeSetup(this)
        consumeEntry(intent)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) { session.reconnectWhileForeground() }
        }
        setContent {
            val state by session.state.collectAsStateWithLifecycle()
            AnthologyTheme(AppearancePreferences()) {
                BackHandler(LocalAppLayout.current in setOf(AppLayout.Compact, AppLayout.Tv)) {
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (exitBackAt > 0 && now - exitBackAt <= 2000) { exitBackAt = 0; moveTaskToBack(true) }
                    else { exitBackAt = now; android.widget.Toast.makeText(this@MainActivity, "Press Back again to exit", android.widget.Toast.LENGTH_SHORT).show() }
                }
                val lightBars = MaterialTheme.colorScheme.background.luminance() > 0.5f
                SideEffect {
                    androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = lightBars
                        isAppearanceLightNavigationBars = lightBars
                    }
                }
                VideoPictureInPicture(this@MainActivity, NativeVideoSession.player,
                    authorized = state.profile?.id?.let { id -> NativeVideoSession.itemFor(id) != null &&
                        NativeSecurity.localOwner(this@MainActivity)?.optString("profileId") == id } == true,
                    watchVisible = NativeVideoSession.watchVisible || NativeVideoSession.miniVisible,
                    onExpand = { restoreVideoWatch = true }) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        when {
                            setupOpen -> NativeSettingsScreen({ setupOpen = false }, { enableAutoResume() })
                            state.restoring -> Column(Modifier.safeDrawingPadding().padding(16.dp)) { Text("Opening Anthology…") }
                            state.profile == null -> Column(Modifier.safeDrawingPadding().padding(24.dp)) {
                                Text("Your library could not be opened", style = MaterialTheme.typography.titleLarge)
                                Text(state.error ?: "Device storage is unavailable. Your saved data has been retained.")
                                TextButton(onClick = session::restore) { Text("Retry") }
                            }
                            else -> key(state.profile!!.id) {
                                val profile = state.profile!!
                                val navigation = rememberAppNavigation(profile.id)
                                val page by navigation.page
                                var pendingVideoId by remember(profile.id) { mutableStateOf<String?>(null) }
                                var pendingOfflineItem by remember(profile.id) { mutableStateOf<MediaEntry?>(null) }
                                var pendingPublicLink by remember(profile.id) { mutableStateOf<String?>(null) }
                                var expandMusic by remember { mutableStateOf(false) }
                                val memories = remember(profile.id, session.api.generation, state.offlineReadOnly) { mutableMapOf<String, ScreenMemory>() }
                                LaunchedEffect(pendingShortcut) { pendingShortcut?.let { navigation.selectTab(it); pendingShortcut = null } }
                                LaunchedEffect(restoreVideoWatch) { if (restoreVideoWatch) navigation.selectTab("video") }
                                LaunchedEffect(incomingShare?.owner) {
                                    if (incomingShare?.owner != null && incomingShare?.owner != profile.id) incomingShare = null
                                }
                                BackHandler(page !in MEDIA_TABS) { navigation.back() }
                                ActionFeedbackSurface(listOf(profile.id, session.api.generation, state.offlineReadOnly)) {
                                    ConnectionFeedback(state) {
                                        MediaNavigationScaffold(page, navigation.tab, navigation::selectTab,
                                            profile.id, session.api, onOpenMusic = { navigation.selectTab("music"); expandMusic = true },
                                            onOpenVideo = { restoreVideoWatch = true; navigation.selectTab("video") }, offline = state.offlineReadOnly || !state.networkAvailable) {
                                            CompositionLocalProvider(LocalScreenMemory provides memories.getOrPut(page) { ScreenMemory() },
                                                LocalPublicLinkNavigation provides { target -> pendingPublicLink = PublicLinks.canonicalInput(target); navigation.selectTab(target.mode) }) {
                                                val shared = incomingShare
                                                if (shared != null && (shared.owner == null || shared.owner == profile.id)) {
                                                    com.vysp3r.anthology.features.sharing.ShareDestination(shared, profile.username, !state.networkAvailable,
                                                        onCancel = { incomingShare = null }, onOpen = { destination, mediaId, payload ->
                                                            pendingPublicLink = payload?.optString("publicLink")?.takeIf { it.isNotBlank() }
                                                            pendingVideoId = mediaId.takeIf { pendingPublicLink == null }
                                                            navigation.selectTab(destination); incomingShare = null
                                                        })
                                                } else when (page) {
                                                    "music", "video" -> MediaScreen(page, profile.id, session.api,
                                                        onBack = { moveTaskToBack(true) }, offlineReadOnly = state.offlineReadOnly,
                                                        initialVideoId = pendingVideoId, onVideoConsumed = { pendingVideoId = null },
                                                        initialMediaItem = pendingOfflineItem?.source, onMediaItemConsumed = { pendingOfflineItem = null },
                                                        initialSearch = pendingPublicLink, onSearchConsumed = { pendingPublicLink = null },
                                                        initialMusicExpanded = expandMusic, onMusicExpandedConsumed = { expandMusic = false },
                                                        initialWatchExpanded = restoreVideoWatch, onWatchExpandedConsumed = { restoreVideoWatch = false },
                                                        onStorage = { navigation.open("offline-settings") }, onSettings = { navigation.open("settings") },
                                                        rootTab = true, onDownloads = { navigation.open("downloads") }, networkAvailable = state.networkAvailable)
                                                    "offline-settings", "downloads" -> OfflineSettingsScreen(profile.id, navigation::back, session.api, state.offlineReadOnly,
                                                        networkAvailable = state.networkAvailable,
                                                        openStorageFromDownloads = if (page == "downloads") ({ navigation.open("offline-settings") }) else null, onPlay = { surface, item ->
                                                            pendingOfflineItem = item
                                                            navigation.selectTab(surface)
                                                        })
                                                    else -> SettingsScreen(profile.id, profile.username, state.offlineReadOnly, navigation::back,
                                                        onStorage = { navigation.open("offline-settings") }, onCarSetup = { enableAutoResume() })
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    private fun applyDefaultOrientation() {
        val configuration = resources.configuration
        val television = configuration.uiMode and android.content.res.Configuration.UI_MODE_TYPE_MASK == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
        val desired = when {
            television -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            configuration.smallestScreenWidthDp < 600 -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            else -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        if (requestedOrientation != desired) requestedOrientation = desired
    }
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // Fullscreen media owns its temporary landscape request and restores the prior policy.
        if (!isInPictureInPictureMode && requestedOrientation != android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE) applyDefaultOrientation()
    }
    private fun consumeEntry(incoming: Intent?) {
        pendingShortcut = when (incoming?.action) {
            "com.vysp3r.anthology.OPEN_MUSIC" -> "music"
            "com.vysp3r.anthology.OPEN_VIDEOS" -> "video"
            else -> null
        }
        try {
            com.vysp3r.anthology.features.sharing.SharedEntry.from(incoming, session.state.value.profile?.id)?.let { incomingShare = it }
        } catch (failure: Exception) { android.widget.Toast.makeText(this, failure.message ?: "Shared media is unavailable", android.widget.Toast.LENGTH_LONG).show() }
        incoming?.removeExtra(Intent.EXTRA_TEXT); incoming?.removeExtra(Intent.EXTRA_SUBJECT); incoming?.removeExtra(Intent.EXTRA_STREAM)
        incoming?.data = null
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); consumeEntry(intent) }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        carSetup.permissionResult(requestCode)
    }
    @Deprecated("Used by the retained platform updater")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        exports.result(requestCode, resultCode, data)
    }
    @android.annotation.SuppressLint("RestrictedApi") // ComponentActivity deliberately dispatches Compose key input through its superclass.
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.keyCode == android.view.KeyEvent.KEYCODE_MENU && event.action == android.view.KeyEvent.ACTION_UP) {
            openSetup(); return true
        }
        return super.dispatchKeyEvent(event)
    }
    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        return super.dispatchTouchEvent(event)
    }
    private fun enableAutoResume() {
        carSetup.show { _, error ->
            if (error != null) android.widget.Toast.makeText(this, error, android.widget.Toast.LENGTH_LONG).show()
        }
    }
    private fun openSetup() {
        setupOpen = true
    }
    override fun onStop() { exitBackAt = 0; super.onStop() }
    override fun onResume() { super.onResume(); if (!isFinishing) { session.onResume() } }
    override fun onDestroy() {
        if (::carSetup.isInitialized) carSetup.close()
        if (::exports.isInitialized) exports.cancel()
        super.onDestroy()
    }
}
