package com.vysp3r.anthology.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.Composable

/** Compact actions stay in one directional column; wider layouts wrap instead of clipping. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AdaptiveActions(content: @Composable () -> Unit) {
    if (LocalAppLayout.current == AppLayout.Compact) Column { content() }
    else FlowRow { content() }
}
