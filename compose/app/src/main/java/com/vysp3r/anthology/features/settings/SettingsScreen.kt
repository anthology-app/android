package com.vysp3r.anthology.features.settings

import com.vysp3r.anthology.ui.NativeTextField as OutlinedTextField
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.Alignment
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.ui.*
import org.json.JSONObject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(profileId: String, username: String, offline: Boolean, onBack: () -> Unit,
    onStorage: () -> Unit, onCarSetup: () -> Unit) {
    var section by rememberSaveable(profileId) { mutableStateOf<MediaSettingsSection?>(null) }
    var lastSection by rememberSaveable(profileId) { mutableStateOf("playback") }
    val focus = remember(profileId) { FocusMemory({ lastSection }, { lastSection = it }) }
    val selected = section
    if (selected == null) {
        CompositionLocalProvider(LocalSettingsFocusMemory provides focus) {
            SettingsPage("Settings", onBack) {
                ContentPanel {
                    for (entry in MediaSettingsSection.entries) {
                        SettingsDestination(entry.id, entry.title, entry.summary) { lastSection = entry.id; section = entry }
                        if (entry == MediaSettingsSection.Playback) {
                            SettingsDestination("offline", "Downloads & storage", "Saved music and videos", onClick = onStorage)
                        }
                    }
                }
                if (LocalAppLayout.current !in setOf(AppLayout.Tv, AppLayout.Tablet)) {
                    val prefs = LocalContext.current.getSharedPreferences("display", android.content.Context.MODE_PRIVATE)
                    var forced by remember { mutableStateOf(prefs.getBoolean("flip",false)) }
                    SettingsDestination("flip","Always use Flip layout","Use top tabs on taller portrait phones too. Short screens switch automatically.",checked = forced) {
                        forced = !forced
                        prefs.edit().putBoolean("flip",forced).apply()
                    }
                }
                Text("Anthology ${com.vysp3r.anthology.BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall)
                RestoreDirectionalFocus(focus, "playback", profileId)
            }
        }
        return
    }
    SettingsPage(selected.title, { section = null }) {
        when (selected) {
            MediaSettingsSection.Playback -> PlaybackPreferenceSettings(onCarSetup)
            MediaSettingsSection.Cache -> ContentPanel { MediaCacheSettings() }
            MediaSettingsSection.Library -> {
                ContentPanel { HistoryRecordingSettings() }
                ContentPanel { PortableLibrarySettings() }
            }
            MediaSettingsSection.Search -> ContentPanel { SearchHistorySettings(profileId) }
            MediaSettingsSection.Sync -> ContentPanel { SyncSettings() }
        }
    }
}

private enum class MediaSettingsSection(val id: String, val title: String, val summary: String) {
    Playback("playback", "Playback", "Music, video and autoplay"),
    Cache("cache", "Cache & buffering", "Artwork, metadata and video buffer"),
    Library("library", "Library", "Playback history and portable backups"),
    Search("search", "Search", "Recent searches and suggestions"),
    Sync("sync", "Sync", "Desktop pairing and sharing"),
}

data class FormField(val key: String, val label: String, val value: String = "", val secret: Boolean = false)

@Composable
fun StringForm(fields: List<FormField>, action: String, busy: Boolean, requiredKeys: Set<String> = emptySet(), onCancel: (() -> Unit)? = null, danger: Boolean = false, onSubmit: (JSONObject) -> Unit) {
    val values = remember(fields) { mutableStateMapOf<String,String>().apply { fields.forEach { put(it.key, it.value) } } }
    val lifecycle = LocalLifecycleOwner.current
    DisposableEffect(lifecycle, fields) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) fields.filter(FormField::secret).forEach { values[it.key] = "" } }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = LocalAppLayout.current == AppLayout.Tv && maxWidth / androidx.compose.ui.platform.LocalDensity.current.fontScale >= 640.dp
        val fieldContent: @Composable (FormField, Modifier) -> Unit = { field, fieldModifier ->
            OutlinedTextField(values[field.key].orEmpty(), { values[field.key] = it.take(if (field.secret) 1024 else 2048) },
                label = { Text(field.label) }, enabled = !busy, modifier = fieldModifier, singleLine = true,
                visualTransformation = if (field.secret) PasswordVisualTransformation() else VisualTransformation.None)
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (columns) fields.chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    pair.forEach { field -> key(field.key) { fieldContent(field, Modifier.weight(1f)) } }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            } else fields.forEach { field -> key(field.key) { fieldContent(field, Modifier.fillMaxWidth()) } }
        }
    }
    SettingsActions { actionModifier ->
    FocusAction(action, { val result = JSONObject(); fields.forEach { result.put(it.key, values[it.key].orEmpty()) }
        fields.filter(FormField::secret).forEach { values[it.key] = "" }; onSubmit(result) }, enabled = !busy && requiredKeys.all { !values[it].isNullOrBlank() }, presentation = ActionPresentation.Card, modifier = actionModifier, tone = if (danger) ActionTone.Danger else ActionTone.Primary,
        trailingContent = { if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) })
    if (onCancel != null) FocusAction("Cancel", onCancel, enabled = !busy, modifier = actionModifier, presentation = ActionPresentation.Card)
    }
}

@Composable
fun SettingToggle(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    FocusAction(label, { onChange(!checked) }, checked = checked, enabled = enabled, emphasizeChecked = false,
        memory = LocalSettingsFocusMemory.current, focusId = label,
        trailingContent = { Switch(checked = checked, onCheckedChange = null, enabled = enabled, modifier = Modifier.clearAndSetSemantics {}) })
}

internal val LocalSettingsFocusMemory = compositionLocalOf<FocusMemory?> { null }

/** Settings destinations share an icon gutter and a clear disclosure affordance. */
@Composable
internal fun SettingsDestination(id: String, label: String, supportingText: String? = null,
    checked: Boolean? = null, enabled: Boolean = true, onClick: () -> Unit) {
    val compact = LocalAppLayout.current == AppLayout.Compact
    val icon = when (id) {
        "profile", "username" -> Icons.Default.Person
        "security" -> Icons.Default.Security
        "appearance" -> Icons.Default.Palette
        "preferences" -> Icons.Default.Language
        "passphrase" -> Icons.Default.Lock
        "two-factor" -> Icons.Default.Security
        "sessions" -> Icons.Default.Devices
        "privacy" -> Icons.Default.PrivacyTip
        "offline", "music-downloads", "video-downloads" -> Icons.Default.Download
        "download-destination" -> Icons.Default.Folder
        "music", "storage-limit", "cache" -> Icons.Default.Storage
        "playback" -> Icons.Default.PlayCircleOutline
        "library" -> Icons.Default.LibraryMusic
        "search" -> Icons.Default.Search
        "sync" -> Icons.Default.Sync
        "operations" -> Icons.Default.SyncProblem
        "device" -> Icons.Default.Headphones
        "auto-resume" -> Icons.Default.Bluetooth
        "permissions" -> Icons.Default.Security
        else -> Icons.Default.Settings
    }
    Surface(color = androidx.compose.ui.graphics.Color.Transparent, shape = MaterialTheme.shapes.medium) {
        FocusAction(label, onClick, supportingText = supportingText, showSupportingInCompact = true,
            checked = checked, enabled = enabled, emphasizeChecked = false,
            memory = LocalSettingsFocusMemory.current, focusId = id,
            leadingIcon = if (compact) null else { {
                Surface(color = androidx.compose.ui.graphics.Color.Transparent, shape = MaterialTheme.shapes.small) {
                    Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                        Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } },
            trailingContent = if (checked != null) { {
                Switch(checked = checked, onCheckedChange = null, enabled = enabled,
                    modifier = Modifier.clearAndSetSemantics {})
            } } else { { Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) } })
    }
}
