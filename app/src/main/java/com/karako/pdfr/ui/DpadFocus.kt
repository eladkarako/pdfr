package com.karako.pdfr.ui

import android.content.res.Configuration
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** True on a television, where the remote is the only pointer. */
@Composable
private fun isTelevision(): Boolean {
    val uiMode = LocalConfiguration.current.uiMode
    return uiMode and Configuration.UI_MODE_TYPE_MASK ==
            Configuration.UI_MODE_TYPE_TELEVISION
}

/**
 * Lets Up and Down leave a single-line text field.
 *
 * A text field consumes the D-pad to move its caret, which traps a remote
 * inside it: the Convert dialog opens on its page-range field, so without this
 * the Cancel and Write PDF buttons could never be reached with a D-pad. A
 * single-line field has no vertical caret movement to offer, so the two keys
 * move the focus instead. Left and Right still move the caret.
 *
 * Center and Enter open the soft keyboard, because on a television the keyboard
 * is deliberately kept hidden until it is asked for. Once it is up the IME owns
 * the arrow keys again, so the caret moves normally while typing.
 *
 * On a television the field also hides the keyboard as soon as it takes focus.
 * An IME that is already up consumes Up and Down before Compose sees them, so
 * the preview handler below would never run. Hiding it here is the reliable
 * part: `KeyboardOptions.showKeyboardOnFocus = false` alone did not keep the
 * keyboard down on the TV emulator.
 */
@Composable
internal fun Modifier.dpadFocusTraversal(): Modifier {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    val television = isTelevision()

    val hideImeOnFocus = onFocusChanged { state ->
        if (television && state.isFocused) {
            // Hide once now, then again after the field has requested the IME.
            // The second call wins the race with Compose's own show request.
            // The scope dies with the field, so a late hide can never drop the
            // keyboard of whatever the viewer has focused next.
            keyboard?.hide()
            scope.launch {
                delay(ReaderConfig.IME_HIDE_RETRY_MS)
                keyboard?.hide()
            }
        }
    }

    return hideImeOnFocus.onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        when (event.key) {
            Key.DirectionUp -> focusManager.moveFocus(FocusDirection.Up)
            Key.DirectionDown -> focusManager.moveFocus(FocusDirection.Down)
            Key.DirectionCenter, Key.Enter -> {
                // A phone's Enter belongs to the field (Next/Done). On a TV the
                // keyboard is hidden until it is asked for, so Centre/Enter is
                // the request.
                if (!television) return@onPreviewKeyEvent false
                keyboard?.show()
                true
            }

            else -> false
        }
    }
}

/**
 * Keeps the soft keyboard out of the way on a television.
 *
 * An IME that is already up consumes the D-pad before Compose sees it, so the
 * field would trap a remote again. A television has no touch screen and the
 * remote is the only pointer, so the field takes focus with the keyboard hidden
 * and [dpadFocusTraversal] shows it when the viewer presses the centre button.
 * Phones and tablets keep the normal behaviour: the keyboard appears as soon as
 * the field is focused.
 */
@Composable
internal fun dpadKeyboardOptions(
    options: KeyboardOptions = KeyboardOptions.Default,
): KeyboardOptions {
    return if (isTelevision()) options.copy(showKeyboardOnFocus = false) else options
}
