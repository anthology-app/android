package com.vysp3r.anthology.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.delay

/** One automatic request per cursor, only while its footer is actually visible. */
@Composable
fun AutoLoadMore(cursor: Any, enabled: Boolean, onLoad: () -> Unit) {
    var visible by remember { mutableStateOf(false) }
    var attempted by remember(cursor) { mutableStateOf(false) }
    val load by rememberUpdatedState(onLoad)
    Spacer(Modifier.fillMaxWidth().height(1.dp).testTag("load-more-sentinel").onGloballyPositioned {
        val bounds = it.boundsInWindow()
        visible = bounds.width > 0 && bounds.height > 0
    })
    LaunchedEffect(cursor, enabled, visible) {
        if (enabled && visible && !attempted) {
            delay(120)
            attempted = true
            load()
        }
    }
}
