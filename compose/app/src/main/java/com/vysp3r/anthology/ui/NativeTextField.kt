package com.vysp3r.anthology.ui

import androidx.compose.foundation.layout.ime

import android.view.KeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation

/**
 * Touch uses the normal editor. Compact/TV focus browses fields without opening IME;
 * Select enters editing, Select or Back returns to directional navigation. Up/Down
 * navigate single-line fields and retain native caret movement while editing multiline.
 */
@Composable
fun NativeTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = LocalTextStyle.current,
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    interactionSource: MutableInteractionSource? = null,
    shape: Shape = MaterialTheme.shapes.medium,
    colors: TextFieldColors = OutlinedTextFieldDefaults.colors(),
    onDirectionalSubmit: (() -> Unit)? = null
) {
    val directional = LocalAppLayout.current in listOf(AppLayout.Compact, AppLayout.Tv)
    val keyboardMode = androidx.compose.ui.platform.LocalInputModeManager.current.inputMode == androidx.compose.ui.input.InputMode.Keyboard
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var focused by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    fun leaveEditing() { editing = false; keyboard?.hide() }
    val imeVisible = androidx.compose.foundation.layout.WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
    BackHandler(!directional && focused && imeVisible) { keyboard?.hide(); focus.clearFocus() }
    BackHandler(directional && focused && editing) { leaveEditing() }
    val compact = LocalAppLayout.current == AppLayout.Compact
    val input = if (!directional) modifier.onFocusChanged { focused = it.isFocused }.onPreviewKeyEvent { event ->
        val key = event.nativeKeyEvent
        if (keyboardMode && key.keyCode == KeyEvent.KEYCODE_DPAD_CENTER && enabled && !readOnly) {
            if (key.action == KeyEvent.ACTION_UP) keyboard?.show()
            true
        } else false
    } else modifier.pointerInput(enabled, readOnly) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            if (enabled && !readOnly) editing = true
        }
    }.semantics {
        if (enabled && !readOnly) stateDescription = if (editing) "Editing. Select or Back to finish" else "Select to edit"
    }.onFocusChanged {
        focused = it.isFocused
        if (!it.isFocused) editing = false
    }.onPreviewKeyEvent { event ->
        val key = event.nativeKeyEvent
        when {
            key.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || (key.keyCode == KeyEvent.KEYCODE_ENTER && (!editing || singleLine)) -> {
                if (key.action == KeyEvent.ACTION_UP && enabled && !readOnly) {
                    if (editing) {
                        leaveEditing()
                        if (key.keyCode == KeyEvent.KEYCODE_ENTER) onDirectionalSubmit?.invoke()
                    } else { editing = true; keyboard?.show() }
                }
                true
            }
            key.action == KeyEvent.ACTION_DOWN && (singleLine || !editing) -> when (key.keyCode) {
                KeyEvent.KEYCODE_DPAD_DOWN -> { leaveEditing(); focus.moveFocus(FocusDirection.Down) }
                KeyEvent.KEYCODE_DPAD_UP -> { leaveEditing(); focus.moveFocus(FocusDirection.Up) }
                else -> false
            }
            else -> false
        }
    }
    // Wait for the editor connection after changing readOnly before asking Android to show IME.
    LaunchedEffect(directional, editing, focused) {
        if (directional && focused) {
            if (editing) keyboard?.show() else keyboard?.hide()
            // Material's editor owns its focus scrolling. A second explicit
            // bring-into-view request races that animation on compact TV layouts.
        }
    }
    OutlinedTextField(value = value, onValueChange = onValueChange, modifier = input, enabled = enabled,
        readOnly = readOnly || directional && !editing, textStyle = textStyle, label = label,
        placeholder = placeholder, leadingIcon = leadingIcon, trailingIcon = trailingIcon,
        // Compact editing hints use semantics instead of a blank line per field.
        // Real help/errors remain visible; TV keeps its stable editing hint.
        supportingText = supportingText ?: if (directional && !compact && enabled && !readOnly) {
            { Text(if (!focused) " " else if (editing) "Select/Back: done" else "Select to edit", maxLines = 1) }
        } else null, isError = isError, visualTransformation = visualTransformation,
        keyboardOptions = if (directional || keyboardMode) keyboardOptions.copy(showKeyboardOnFocus = false) else keyboardOptions,
        keyboardActions = keyboardActions, singleLine = singleLine, maxLines = if (compact && !singleLine) maxLines.coerceAtMost(maxOf(4, minLines)) else maxLines, minLines = minLines,
        interactionSource = interactionSource, shape = shape, colors = colors)
}

/** Header Back follows system Back: dismiss the touch keyboard before leaving content. */
@Composable
internal fun rememberKeyboardFirstBack(onBack: () -> Unit): () -> Unit {
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val imeVisible = androidx.compose.foundation.layout.WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
    val directional = LocalAppLayout.current in listOf(AppLayout.Compact, AppLayout.Tv)
    return { if (imeVisible && !directional) { keyboard?.hide(); focus.clearFocus() } else onBack() }
}
