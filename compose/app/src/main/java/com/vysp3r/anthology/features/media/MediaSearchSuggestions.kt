package com.vysp3r.anthology.features.media

import android.icu.lang.UCharacter
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import com.vysp3r.anthology.ui.FocusAction
import com.vysp3r.anthology.ui.directionalFocusTarget
import org.json.JSONArray

internal data class MediaSearchSuggestion(val text: String, val source: String) {
    val key = UCharacter.foldCase(text, true)

    companion object {
        fun read(values: JSONArray?, defaultSource: String) = buildList {
            for (index in 0 until minOf(values?.length() ?: 0, 8)) {
                val value = values?.optJSONObject(index)
                val text = value?.optString("text") ?: (values?.opt(index) as? String).orEmpty()
                if (text.isNotBlank() && text.length <= 200) add(MediaSearchSuggestion(text, value?.optString("source") ?: defaultSource))
            }
        }.distinctBy(MediaSearchSuggestion::key)

        fun merge(local: List<MediaSearchSuggestion>, live: List<MediaSearchSuggestion>): List<MediaSearchSuggestion> {
            val localKeys = local.mapTo(mutableSetOf(), MediaSearchSuggestion::key)
            val uniqueLive = live.filterNot { it.key in localKeys }
            val localCount = 8 - minOf(3, uniqueLive.size)
            val selectedLocal = local.take(localCount)
            return selectedLocal + uniqueLive.take(8 - selectedLocal.size)
        }
    }
}

@Composable
internal fun MediaSearchSuggestions(
    results: List<MediaSearchSuggestion>,
    enabled: Boolean,
    onSelect: (String) -> Unit,
    onRemove: (String) -> Unit,
) {
    if (results.isEmpty()) return
    val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    val height = (windowHeight * .35f).coerceIn(96.dp, 216.dp)
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = height)) {
            items(results, key = { it.key }) { result ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FocusAction(result.text, { onSelect(result.text) }, modifier = Modifier.weight(1f),
                        enabled = enabled, labelMaxLines = 2, showSupportingInCompact = true,
                        supportingText = when (result.source) {
                            "history" -> "Recent search"
                            "live" -> "YouTube suggestion"
                            else -> "In your library"
                        })
                    if (result.source == "history") {
                        IconButton(onClick = { onRemove(result.text) }, enabled = enabled,
                            modifier = Modifier.directionalFocusTarget()) {
                            Icon(Icons.Default.Close, contentDescription = "Remove recent search for ${result.text}")
                        }
                    }
                }
            }
        }
    }
}
