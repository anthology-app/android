package com.vysp3r.anthology.ui

import androidx.compose.runtime.*
import androidx.compose.ui.focus.FocusRequester
import kotlinx.coroutines.launch
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.border
import androidx.compose.ui.unit.dp

/** Only attached targets may regain focus when a directional menu closes. */
internal class DirectionalFocusReturn {
    private val attached = mutableSetOf<FocusRequester>()
    private var returning: FocusRequester? = null
    var current: FocusRequester? = null
        private set
    fun attach(target: FocusRequester) { attached.add(target) }
    fun detach(target: FocusRequester) {
        attached.remove(target)
        if (current === target) current = null
        if (returning === target) returning = null
    }
    fun record(target: FocusRequester) {
        current = target
        if (returning !== target) returning = null
    }
    fun prepareReturn(target: FocusRequester?) { returning = target?.takeIf { it in attached } }
    fun restoreMenuOpener(): Boolean {
        val target = returning ?: return false
        return target in attached && runCatching { target.requestFocus() }.isSuccess
    }
    fun restore(target: FocusRequester?) {
        if (target != null && target in attached) runCatching { target.requestFocus() }
    }
}

internal val LocalDirectionalFocusReturn = staticCompositionLocalOf<DirectionalFocusReturn?> { null }
internal val LocalFocusReturnScope = staticCompositionLocalOf<kotlinx.coroutines.CoroutineScope?> { null }

/** Snapshot the opener before the dialog installs its own focus targets. */
@Composable
internal fun RestoreMenuOpenerOnDispose() {
    val registry = LocalDirectionalFocusReturn.current
    val scope = LocalFocusReturnScope.current
    val directional = LocalAppLayout.current in setOf(AppLayout.Compact, AppLayout.Tv)
    val opener = remember { registry?.current }
    DisposableEffect(registry, scope, directional) {
        onDispose {
            if (directional) registry?.prepareReturn(opener)
            if (directional) scope?.launch {
                // Let the dialog window disappear before requesting parent focus.
                withFrameNanos { }
                registry?.restore(opener)
            }
        }
    }
}

/** Standard icon buttons participate in the same return-focus and visible-focus policy. */
@Composable
internal fun androidx.compose.ui.Modifier.directionalFocusTarget(): androidx.compose.ui.Modifier {
    val registry = LocalDirectionalFocusReturn.current
    val requester = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    val directional = LocalAppLayout.current in setOf(AppLayout.Compact, AppLayout.Tv)
    DisposableEffect(registry, requester) {
        registry?.attach(requester)
        onDispose { registry?.detach(requester) }
    }
    return this.focusRequester(requester).onFocusChanged {
        focused = it.isFocused
        if (it.isFocused) registry?.record(requester)
    }.then(if (focused && directional) androidx.compose.ui.Modifier.border(
        2.dp, androidx.compose.material3.MaterialTheme.colorScheme.primary,
        androidx.compose.material3.MaterialTheme.shapes.small) else androidx.compose.ui.Modifier)
}
