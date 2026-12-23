package com.vysp3r.anthology.ui

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.indication
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.state.ToggleableState

enum class ActionPresentation { Row, Card, Toolbar, Filter }

/** Release-driven Select handling: repeats never dispatch actions and hold never also clicks. */
class SelectKeyGesture(private val holdMillis: Long = 700L) {
    private var pressedAt: Long? = null
    fun down(eventTime: Long, repeat: Int) { if (repeat == 0 && pressedAt == null) pressedAt = eventTime }
    fun up(eventTime: Long): Boolean? {
        val start = pressedAt ?: return null
        pressedAt = null
        return eventTime - start >= holdMillis
    }
    fun cancel() { pressedAt = null }
}

class FocusMemory internal constructor(
    private val read: () -> String,
    private val write: (String) -> Unit
) {
    private val targets = mutableMapOf<String, FocusRequester>()
    val lastId: String get() = read()
    fun requester(id: String): FocusRequester = targets.getOrPut(id) { FocusRequester() }
    fun record(id: String) = write(id)
    fun detach(id: String, requester: FocusRequester) { if (targets[id] === requester) targets.remove(id) }
    fun restore(fallbackId: String) {
        // A removed row must not leave the whole screen without a focus target.
        val target = targets[read()] ?: targets[fallbackId]
        val restored = target != null && runCatching { target.requestFocus() }.isSuccess
        if (!restored && target !== targets[fallbackId]) runCatching { targets[fallbackId]?.requestFocus() }
    }
}

@Composable
fun rememberFocusMemory(scope: String): FocusMemory {
    var last by rememberSaveable(scope) { mutableStateOf("") }
    return remember(scope) { FocusMemory({ last }, { last = it }) }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun RestoreDirectionalFocus(memory: FocusMemory, fallbackId: String, restorationKey: Any) {
    val directional = LocalAppLayout.current in listOf(AppLayout.Compact, AppLayout.Tv)
    val menuReturn = LocalDirectionalFocusReturn.current
    val window = androidx.compose.ui.platform.LocalWindowInfo.current
    val inputMode = androidx.compose.ui.platform.LocalInputModeManager.current
    LaunchedEffect(memory, restorationKey, directional, window.isWindowFocused, inputMode.inputMode) {
        if (directional && window.isWindowFocused) {
            inputMode.requestInputMode(androidx.compose.ui.input.InputMode.Keyboard)
            androidx.compose.runtime.withFrameNanos { }
            if (menuReturn?.restoreMenuOpener() != true) memory.restore(fallbackId)
        }
    }
}

/** Use for action rows, not text inputs: native caret and text-selection keys remain untouched. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
enum class ActionTone { Neutral, Primary, Danger }

@Composable
fun FocusAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onHeldSelect: (() -> Unit)? = null,
    heldSelectLabel: String = "Show actions",
    memory: FocusMemory? = null,
    focusId: String = label,
    contentPadding: PaddingValues = PaddingValues(horizontal = if (LocalAppLayout.current == AppLayout.Compact) 8.dp else 16.dp,
        vertical = when (LocalAppLayout.current) { AppLayout.Compact -> 4.dp; AppLayout.Tv -> 8.dp; else -> 12.dp }),
    supportingText: String? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    stackedIcon: Boolean = false,
    labelMaxLines: Int = Int.MAX_VALUE,
    supportingMaxLines: Int = Int.MAX_VALUE,
    presentation: ActionPresentation = ActionPresentation.Row,
    checked: Boolean? = null,
    emphasizeChecked: Boolean = true,
    selected: Boolean? = null,
    trailingContent: (@Composable () -> Unit)? = null,
    showSupportingInCompact: Boolean = false,
    centerLabel: Boolean = false,
    supportingMinLines: Int = 1,
    labelMinLines: Int = 1,
    tone: ActionTone = ActionTone.Neutral,
    cardBackground: Boolean = true,
    headlineContent: (@Composable () -> Unit)? = null,
    supportingContent: (@Composable () -> Unit)? = null,
    statusText: String? = null,
    content: (@Composable () -> Unit)? = null
) {
    var focused by remember { mutableStateOf(false) }
    val gesture = remember { SelectKeyGesture() }
    val requester = remember(memory, focusId) { memory?.requester(focusId) ?: FocusRequester() }
    val focusReturn = LocalDirectionalFocusReturn.current
    androidx.compose.runtime.DisposableEffect(memory, focusId, requester, focusReturn) {
        focusReturn?.attach(requester)
        onDispose { memory?.detach(focusId, requester); focusReturn?.detach(requester) }
    }
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val haptics = LocalHapticFeedback.current
    val click by rememberUpdatedState(onClick)
    val hold by rememberUpdatedState(onHeldSelect)
    val compact = LocalAppLayout.current == AppLayout.Compact
    val colors = MaterialTheme.colorScheme
    val toolbar = presentation == ActionPresentation.Toolbar || presentation == ActionPresentation.Filter
    val filter = presentation == ActionPresentation.Filter
    val card = !toolbar && (presentation == ActionPresentation.Card || stackedIcon)
    val touch = LocalAppLayout.current in setOf(AppLayout.Phone, AppLayout.Tablet)
    val filledPrimary = tone == ActionTone.Primary && touch
    val emphasized = enabled && (focused || pressed || (emphasizeChecked && checked == true) || selected == true)
    val restingColor = if (tone == ActionTone.Danger) colors.errorContainer else if (filledPrimary) colors.primary else if (tone == ActionTone.Primary) colors.primaryContainer else if (filter) Color.Transparent else if (toolbar) Color.Transparent else if (card && cardBackground) colors.surfaceContainerLow else Color.Transparent
    val tint by animateColorAsState(
        if (emphasized && tone == ActionTone.Neutral) colors.secondaryContainer else restingColor,
        animationSpec = tween(if (LocalReducedMotion.current) 0 else 120), label = "action emphasis")
    Surface(
        color = tint,
        contentColor = if (!enabled) colors.onSurface.copy(alpha = .38f) else if (tone == ActionTone.Danger) colors.onErrorContainer else if (filledPrimary) colors.onPrimary else if (tone == ActionTone.Primary) colors.onPrimaryContainer else if (emphasized) colors.onSecondaryContainer else colors.onSurface,
        shape = when {
            compact -> MaterialTheme.shapes.small
            touch && toolbar -> MaterialTheme.shapes.extraLarge
            touch && card -> MaterialTheme.shapes.large
            else -> MaterialTheme.shapes.medium
        },
        border = if (focused) BorderStroke(if (LocalAppLayout.current == AppLayout.Tv) 4.dp else 3.dp, colors.primary)
            else if (((emphasizeChecked && checked == true) || selected == true) && enabled) BorderStroke(1.dp, colors.primary)
            else if (filter) BorderStroke(1.dp, colors.outlineVariant)
            else null,
        modifier = modifier.fillMaxWidth().heightIn(min = if (LocalAppLayout.current == AppLayout.Tv) 56.dp else 48.dp).focusRequester(requester)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) { memory?.record(focusId); focusReturn?.record(requester) } else gesture.cancel()
            }
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                val select = native.keyCode == AndroidKeyEvent.KEYCODE_DPAD_CENTER ||
                    native.keyCode == AndroidKeyEvent.KEYCODE_ENTER || native.keyCode == AndroidKeyEvent.KEYCODE_NUMPAD_ENTER ||
                    native.keyCode == AndroidKeyEvent.KEYCODE_SPACE
                if (!enabled || !select) false else {
                    when (native.action) {
                        AndroidKeyEvent.ACTION_DOWN -> gesture.down(native.eventTime, native.repeatCount)
                        AndroidKeyEvent.ACTION_UP -> {
                            val held = if (native.isCanceled) { gesture.cancel(); null } else gesture.up(native.eventTime)
                            if (held == true && onHeldSelect != null) onHeldSelect()
                            else if (held != null) onClick()
                        }
                    }
                    true
                }
            }
            .semantics(mergeDescendants = true) {
                role = if (checked == null) Role.Button else Role.Switch
                if (selected != null) this.selected = selected
                if (checked != null) toggleableState = ToggleableState(checked)
                if (!enabled) disabled()
                onClick { if(enabled) { click(); true } else false }
                if (onHeldSelect != null) onLongClick(label = if (compact) "Hold Select: $heldSelectLabel" else heldSelectLabel) {
                    if(enabled) { hold?.invoke(); true } else false
                }
            }
            .semantics {
                if (onHeldSelect != null) customActions = listOf(CustomAccessibilityAction(heldSelectLabel) {
                    if (enabled) { hold?.invoke(); true } else false
                })
            }
            .hoverable(interactions, enabled)
            .indication(interactions, LocalIndication.current)
            .focusable(enabled, interactions)
            .pointerInput(enabled, onHeldSelect != null) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val press = PressInteraction.Press(down.position)
                    interactions.tryEmit(press)
                    var released = false
                    try {
                        // A consumed scroll, leaving the target or pointer cancellation aborts
                        // the entire hold. Menus open on release, never underneath a finger.
                        val up = waitForUpOrCancellation()
                        if (up != null) {
                            up.consume()
                            released = true
                            interactions.tryEmit(PressInteraction.Release(press))
                            if (hold != null && up.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis) {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                hold?.invoke()
                            } else click()
                        }
                    } finally {
                        if (!released) interactions.tryEmit(PressInteraction.Cancel(press))
                    }
                }
            }
    ) {
        val labels: @Composable () -> Unit = {
            if (headlineContent != null) headlineContent() else Text(label, style = if (toolbar) MaterialTheme.typography.labelLarge else if (stackedIcon && LocalAppLayout.current != AppLayout.Compact) MaterialTheme.typography.titleMedium else if (card || LocalAppLayout.current == AppLayout.Compact) MaterialTheme.typography.labelLarge else MaterialTheme.typography.bodyLarge, minLines = labelMinLines, maxLines = labelMaxLines, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                textAlign = if (centerLabel || (card && (stackedIcon || leadingIcon == null))) androidx.compose.ui.text.style.TextAlign.Center else androidx.compose.ui.text.style.TextAlign.Start,
                modifier = Modifier.fillMaxWidth())
            if (supportingContent != null) supportingContent()
            else if (!supportingText.isNullOrBlank() && (showSupportingInCompact || LocalAppLayout.current != AppLayout.Compact))
                Text(supportingText, modifier = if(stackedIcon || centerLabel) Modifier.fillMaxWidth() else Modifier,
                    textAlign = if(stackedIcon || centerLabel) androidx.compose.ui.text.style.TextAlign.Center else androidx.compose.ui.text.style.TextAlign.Start,
                    style = if (touch && !stackedIcon && !toolbar) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall, minLines = supportingMinLines, maxLines = supportingMaxLines, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    color = if (!enabled) colors.onSurface.copy(alpha = .38f)
                        else if (tone == ActionTone.Danger) colors.onErrorContainer
                        else if (filledPrimary) colors.onPrimary
                        else if (tone == ActionTone.Primary) colors.onPrimaryContainer
                        else if (emphasized) colors.onSecondaryContainer else colors.onSurfaceVariant)
            if (!statusText.isNullOrBlank()) Text(statusText, style = MaterialTheme.typography.labelSmall,
                color = if (emphasized) colors.onSecondaryContainer else colors.onSurfaceVariant)
        }
        if (content != null) Box(Modifier.padding(contentPadding)) { content() }
        else if (stackedIcon) Column(Modifier.padding(contentPadding),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) {
            leadingIcon?.invoke()
            labels()
        } else Row(Modifier.padding(contentPadding), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            leadingIcon?.invoke()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) { labels() }
            trailingContent?.invoke()
            if (onHeldSelect != null && LocalAppLayout.current == AppLayout.Compact && trailingContent == null)
                Text("⋮", style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.clearAndSetSemantics {})
        }
    }
}
