package com.karako.pdfr.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.karako.pdfr.R
import com.karako.pdfr.data.PageRanges

/**
 * The page-range dialogs behind Reorder and Rotate.
 *
 * They share their validation text with the page-size and Convert dialogs
 * through [pageRangeError], so they live together instead of inside the
 * 2,000-line ReaderApp.
 */

@Composable
internal fun ReorderPagesDialog(
    pageCount: Int,
    onDismiss: () -> Unit,
    onApply: (IntArray) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val result = remember(query, pageCount) { PageRanges.parse(query, pageCount) }
    val pages = (result as? PageRanges.Result.Ok)?.pages
    val error = result as? PageRanges.Result.Error

    fun apply() {
        pages?.takeIf { it.isNotEmpty() }?.let(onApply)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.reorder_title)) },
        text = {
            Column(Modifier.dismissFocusOnTapOutside()) {
                Text(
                    text = stringResource(R.string.reorder_body),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(12.dp))
                ValueTextField(
                    value = query,
                    onValueChange = { query = it.take(PageRanges.MAX_INPUT_LENGTH) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(stringResource(R.string.reorder_hint)) },
                    isError = error != null && query.isNotBlank(),
                    supportingText = {
                        when {
                            query.isBlank() -> Text(stringResource(R.string.reorder_help))
                            error != null -> Text(pageRangeError(error, pageCount))
                            pages != null -> Text(
                                pluralStringResource(
                                    R.plurals.reorder_selected,
                                    pages.size,
                                    pages.size,
                                ),
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Text,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { apply() }),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.rewrite_replace_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            ClassicButton(
                onClick = ::apply,
                enabled = pages != null && pages.isNotEmpty(),
                default = true,
            ) {
                Text(stringResource(R.string.reorder_apply))
            }
        },
        dismissButton = {
            ClassicButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
internal fun RotatePagesDialog(
    pageCount: Int,
    onDismiss: () -> Unit,
    onApply: (IntArray) -> Unit,
) {
    var query by rememberSaveable(pageCount) {
        mutableStateOf(PageRanges.allPages(pageCount))
    }
    val result = remember(query, pageCount) { PageRanges.parse(query, pageCount) }
    val pages = (result as? PageRanges.Result.Ok)?.pages
    val error = result as? PageRanges.Result.Error

    fun apply() {
        pages?.takeIf { it.isNotEmpty() }?.let(onApply)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.rotate_title)) },
        text = {
            Column(Modifier.dismissFocusOnTapOutside()) {
                Text(
                    text = stringResource(R.string.rotate_body),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(12.dp))
                ValueTextField(
                    value = query,
                    onValueChange = { query = it.take(PageRanges.MAX_INPUT_LENGTH) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(stringResource(R.string.rotate_hint)) },
                    isError = error != null && query.isNotBlank(),
                    supportingText = {
                        when {
                            error != null -> Text(pageRangeError(error, pageCount))
                            pages != null -> Text(
                                pluralStringResource(
                                    R.plurals.rotate_selected,
                                    pages.size,
                                    pages.size,
                                ),
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Text,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { apply() }),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.rewrite_replace_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            ClassicButton(
                onClick = ::apply,
                enabled = pages != null && pages.isNotEmpty(),
                default = true,
            ) {
                Text(stringResource(R.string.rotate_apply))
            }
        },
        dismissButton = {
            ClassicButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

/** The localized reason a page range was rejected, shared by every range field. */
@Composable
internal fun pageRangeError(error: PageRanges.Result.Error, pageCount: Int): String =
    when (error.reason) {
        PageRanges.Reason.EMPTY -> stringResource(R.string.page_error_empty)
        PageRanges.Reason.EMPTY_ENTRY -> stringResource(R.string.page_error_empty_entry)
        PageRanges.Reason.BAD_TOKEN -> stringResource(
            R.string.page_error_token,
            error.token.orEmpty(),
        )

        PageRanges.Reason.OUT_OF_RANGE -> stringResource(
            R.string.page_error_range,
            error.page ?: 0,
            pageCount,
        )

        PageRanges.Reason.REVERSED -> stringResource(R.string.page_error_reversed)
        PageRanges.Reason.TOO_MANY -> stringResource(R.string.page_error_too_many)
    }
