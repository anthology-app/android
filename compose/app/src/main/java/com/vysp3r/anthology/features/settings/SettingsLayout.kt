package com.vysp3r.anthology.features.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import com.vysp3r.anthology.ui.AppScreen

/** Forms stay readable; TV overview pages may use the available width for columns. */
@Composable
internal fun SettingsPage(
    title: String,
    onBack: (() -> Unit)? = null,
    scrollContent: Boolean = true,
    loading: Boolean = false,
    scrollKey: Any? = title,
    headerActions: (@Composable RowScope.() -> Unit)? = null,
    wideOverview: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    AppScreen(title, onBack, loading=loading, scrollContent = scrollContent, scrollKey = scrollKey,
        headerActions = headerActions, contentMaxWidth = if (wideOverview && com.vysp3r.anthology.ui.LocalAppLayout.current in setOf(com.vysp3r.anthology.ui.AppLayout.Tablet, com.vysp3r.anthology.ui.AppLayout.Tv)) 1200.dp else 720.dp, content = content)
}

/** Identical action sizing; narrow screens and large text keep full-width targets. */
@Composable
internal fun SettingsActions(content: @Composable (Modifier) -> Unit) {
    val configuration = LocalConfiguration.current
    val compact = com.vysp3r.anthology.ui.LocalAppLayout.current == com.vysp3r.anthology.ui.AppLayout.Compact
    val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
    if (configuration.screenWidthDp < (if (compact) 240 else 360) || fontScale >= 1.3f) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp)) {
            content(Modifier.fillMaxWidth())
        }
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp)) {
            content(Modifier.weight(1f))
        }
    }
}

@Composable
internal fun SettingsHint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Account and application destinations fit beside each other on a television. */
@Composable
internal fun SettingsOverview(
    first: @Composable ColumnScope.() -> Unit,
    second: @Composable ColumnScope.() -> Unit,
    administration: @Composable ColumnScope.() -> Unit
) {
    if (com.vysp3r.anthology.ui.LocalAppLayout.current in setOf(com.vysp3r.anthology.ui.AppLayout.Tablet, com.vysp3r.anthology.ui.AppLayout.Tv)) {
        com.vysp3r.anthology.ui.TvContentColumns(includeTablet = true, first = { first(); administration() }, second = second)
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { first(); second(); administration() }
    }
}
