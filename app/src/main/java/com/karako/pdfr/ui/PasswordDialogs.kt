package com.karako.pdfr.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.karako.pdfr.R

/**
 * The two password dialogs: opening a locked document, and removing the
 * editing restrictions from one that already opened.
 *
 * Both are standalone dialogs owned by [DocumentReader], so they sit in their own
 * file instead of adding another 150 lines to ReaderApp.
 */

@Composable
internal fun PasswordDialog(
    displayName: String,
    wrongPassword: Boolean,
    onDismiss: () -> Unit,
    onUnlock: (String) -> Unit,
) {
    var password by remember { mutableStateOf("") }
    val submit = { if (password.isNotEmpty()) onUnlock(password) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.password_title)) },
        text = {
            Column(Modifier.dismissFocusOnTapOutside()) {
                Text(
                    text = stringResource(R.string.password_body, displayName),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(16.dp))
                PasswordField(
                    value = password,
                    onValueChange = { password = it },
                    label = stringResource(R.string.password_label),
                    isError = wrongPassword,
                    supportingText = if (wrongPassword) {
                        { Text(stringResource(R.string.password_wrong)) }
                    } else {
                        null
                    },
                    onDone = submit,
                )
            }
        },
        confirmButton = {
            ClassicButton(onClick = submit, enabled = password.isNotEmpty(), default = true) {
                Text(stringResource(R.string.unlock))
            }
        },
        dismissButton = {
            ClassicButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

/**
 * Offers to remove editing restrictions from a document that already opened.
 *
 * Cancelling keeps the document readable exactly as it is, so this is a
 * convenience, not a gate in front of the reader.
 */
@Composable
internal fun OwnerPasswordDialog(
    displayName: String,
    wrongPassword: Boolean,
    busy: Boolean,
    onDismiss: () -> Unit,
    onUnlock: (String) -> Unit,
) {
    var password by remember { mutableStateOf("") }
    val submit = { if (password.isNotEmpty()) onUnlock(password) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.owner_password_title)) },
        text = {
            Column(Modifier.dismissFocusOnTapOutside()) {
                Text(
                    text = stringResource(R.string.owner_password_body, displayName),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(16.dp))
                PasswordField(
                    value = password,
                    onValueChange = { password = it },
                    label = stringResource(R.string.owner_password_label),
                    isError = wrongPassword,
                    supportingText = if (wrongPassword) {
                        { Text(stringResource(R.string.owner_password_wrong)) }
                    } else {
                        null
                    },
                    onDone = submit,
                )
            }
        },
        confirmButton = {
            ClassicButton(
                onClick = submit,
                enabled = password.isNotEmpty() && !busy,
                default = true,
            ) {
                Text(stringResource(R.string.remove_restrictions))
            }
        },
        dismissButton = {
            ClassicButton(onClick = onDismiss, enabled = !busy) {
                Text(stringResource(R.string.keep_restrictions))
            }
        },
    )
}

/** A password field with a reveal button, shared by both password dialogs. */
@Composable
private fun PasswordField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    isError: Boolean,
    supportingText: @Composable (() -> Unit)?,
    onDone: () -> Unit,
) {
    var revealed by remember { mutableStateOf(false) }

    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier
            .fillMaxWidth()
            .dpadFocusTraversal(),
        singleLine = true,
        label = { Text(label) },
        isError = isError,
        supportingText = supportingText,
        visualTransformation = if (revealed) {
            VisualTransformation.None
        } else {
            PasswordVisualTransformation()
        },
        trailingIcon = {
            AccessibleIconButton(
                contentDescription = stringResource(
                    if (revealed) R.string.hide_password else R.string.show_password,
                ),
                onClick = { revealed = !revealed },
            ) {
                Icon(
                    painter = painterResource(
                        if (revealed) R.drawable.ic_visibility_off else R.drawable.ic_visibility,
                    ),
                    contentDescription = null,
                )
            }
        },
        keyboardOptions = dpadKeyboardOptions(
            KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
            ),
        ),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
    )
}
