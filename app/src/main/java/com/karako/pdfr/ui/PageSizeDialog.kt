package com.karako.pdfr.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.karako.pdfr.R
import com.karako.pdfr.data.PageRanges
import com.karako.pdfr.data.PageSize
import com.karako.pdfr.data.PageSizeUnit
import com.karako.pdfr.data.PaperSize

/**
 * Chooses a new page size for the listed pages.
 *
 * The paper list covers the ISO A, B and C series and the common North
 * American, ANSI and ARCH sheets; editing either dimension switches the dialog
 * to a custom size. When [currentWidthPt] and [currentHeightPt] describe the
 * page the reader is showing, the fields start from that size and a **Reset**
 * button returns to it without closing the dialog. The page box is expressed
 * in points, so millimetres, centimetres, inches, CSS pixels and 12 pt `em`
 * units all resolve to the same value on every screen.
 */
@Composable
internal fun PageSizeDialog(
    pageCount: Int,
    currentWidthPt: Float?,
    currentHeightPt: Float?,
    onDismiss: () -> Unit,
    onApply: (IntArray, Float, Float) -> Unit,
) {
    var range by rememberSaveable(pageCount) {
        mutableStateOf(PageRanges.allPages(pageCount))
    }
    var unitName by rememberSaveable { mutableStateOf(PageSizeUnit.MILLIMETERS.name) }
    val unit = PageSizeUnit.valueOf(unitName)
    val seedWidthPt = currentWidthPt ?: PaperSize.A4.widthPt
    val seedHeightPt = currentHeightPt ?: PaperSize.A4.heightPt
    val seedPaperName = PageSize.paperFor(seedWidthPt, seedHeightPt)?.name.orEmpty()
    var paperName by rememberSaveable { mutableStateOf(seedPaperName) }
    var widthText by rememberSaveable {
        mutableStateOf(PageSize.format(PageSizeUnit.MILLIMETERS.fromPoints(seedWidthPt)))
    }
    var heightText by rememberSaveable {
        mutableStateOf(PageSize.format(PageSizeUnit.MILLIMETERS.fromPoints(seedHeightPt)))
    }
    var paperMenuOpen by remember { mutableStateOf(false) }
    var unitMenuOpen by remember { mutableStateOf(false) }

    val rangeResult = remember(range, pageCount) { PageRanges.parse(range, pageCount) }
    val pages = (rangeResult as? PageRanges.Result.Ok)?.pages
    val rangeError = rangeResult as? PageRanges.Result.Error
    val widthPt = PageSize.pointsOrNull(widthText, unit)
    val heightPt = PageSize.pointsOrNull(heightText, unit)
    val sizeValid = widthPt != null && heightPt != null

    fun apply() {
        val w = widthPt ?: return
        val h = heightPt ?: return
        pages?.takeIf { it.isNotEmpty() }?.let { onApply(it, w, h) }
    }

    fun selectPaper(paper: PaperSize) {
        paperName = paper.name
        widthText = PageSize.format(unit.fromPoints(paper.widthPt))
        heightText = PageSize.format(unit.fromPoints(paper.heightPt))
    }

    fun selectUnit(next: PageSizeUnit) {
        if (next == unit) return
        PageSize.numberOrNull(widthText)?.let {
            widthText = PageSize.format(next.fromPoints(unit.toPoints(it)))
        }
        PageSize.numberOrNull(heightText)?.let {
            heightText = PageSize.format(next.fromPoints(unit.toPoints(it)))
        }
        unitName = next.name
    }

    fun reset() {
        paperName = seedPaperName
        widthText = PageSize.format(unit.fromPoints(seedWidthPt))
        heightText = PageSize.format(unit.fromPoints(seedHeightPt))
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.page_size_title)) },
        text = {
            Column(
                Modifier
                    .heightIn(max = dimensionResource(R.dimen.normalize_dialog_max_height))
                    .verticalScroll(rememberScrollState())
                    .dismissFocusOnTapOutside(),
            ) {
                Text(
                    text = stringResource(R.string.page_size_body),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(12.dp))
                ValueTextField(
                    value = range,
                    onValueChange = { range = it.take(PageRanges.MAX_INPUT_LENGTH) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(stringResource(R.string.page_size_hint)) },
                    isError = rangeError != null,
                    supportingText = {
                        when {
                            rangeError != null -> Text(pageRangeError(rangeError, pageCount))
                            pages != null -> Text(
                                pluralStringResource(
                                    R.plurals.page_size_selected,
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
                Spacer(Modifier.height(12.dp))
                Text(
                    text = stringResource(R.string.page_size_paper),
                    style = MaterialTheme.typography.labelLarge,
                )
                Spacer(Modifier.height(4.dp))
                Box {
                    ClassicButton(
                        onClick = { paperMenuOpen = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            if (paperName.isEmpty()) {
                                stringResource(R.string.page_size_custom)
                            } else {
                                paperName
                            },
                        )
                    }
                    DropdownMenu(
                        expanded = paperMenuOpen,
                        onDismissRequest = { paperMenuOpen = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.page_size_custom)) },
                            onClick = {
                                paperMenuOpen = false
                                paperName = ""
                            },
                        )
                        PaperSize.entries.forEach { paper ->
                            DropdownMenuItem(
                                text = { Text(paper.name) },
                                onClick = {
                                    paperMenuOpen = false
                                    selectPaper(paper)
                                },
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ValueTextField(
                        value = widthText,
                        onValueChange = {
                            widthText = it.take(MAX_DIMENSION_LENGTH)
                            paperName = ""
                        },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        label = { Text(stringResource(R.string.page_size_width)) },
                        isError = widthText.isNotBlank() && widthPt == null,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Decimal,
                            imeAction = ImeAction.Next,
                        ),
                    )
                    ValueTextField(
                        value = heightText,
                        onValueChange = {
                            heightText = it.take(MAX_DIMENSION_LENGTH)
                            paperName = ""
                        },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        label = { Text(stringResource(R.string.page_size_height)) },
                        isError = heightText.isNotBlank() && heightPt == null,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Decimal,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(onDone = { apply() }),
                    )
                    Box {
                        ClassicButton(onClick = { unitMenuOpen = true }) {
                            Text(unit.suffix)
                        }
                        DropdownMenu(
                            expanded = unitMenuOpen,
                            onDismissRequest = { unitMenuOpen = false },
                        ) {
                            PageSizeUnit.entries.forEach { candidate ->
                                DropdownMenuItem(
                                    text = { Text(candidate.suffix) },
                                    onClick = {
                                        unitMenuOpen = false
                                        selectUnit(candidate)
                                    },
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                if (widthPt != null && heightPt != null) {
                    Text(
                        text = stringResource(
                            R.string.page_size_points,
                            PageSize.format(widthPt),
                            PageSize.format(heightPt),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        text = stringResource(R.string.page_size_error),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Spacer(Modifier.height(8.dp))
                ClassicButton(onClick = ::reset) {
                    Text(stringResource(R.string.page_size_reset))
                }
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
                enabled = sizeValid && pages != null && pages.isNotEmpty(),
                default = true,
            ) {
                Text(stringResource(R.string.page_size_apply))
            }
        },
        dismissButton = {
            ClassicButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

private const val MAX_DIMENSION_LENGTH = 12
