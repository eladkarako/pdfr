package com.karako.pdfr.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.karako.pdfr.R
import com.karako.pdfr.data.NormalizeOptions
import com.karako.pdfr.data.PageRanges
import com.karako.pdfr.data.PageSize
import com.karako.pdfr.data.PageSizeUnit
import com.karako.pdfr.data.PaperSize
import com.karako.pdfr.data.PdfFit
import com.karako.pdfr.data.PdfLabelSide
import com.karako.pdfr.data.PdfWriteOptions

/**
 * Collects the options for Convert to PDF.
 *
 * The dialog is deliberately a blind writer: there is no second preview, so it
 * spells out the page range, the optional page size, how content is fitted,
 * the margins, the optional labels and the qpdf transformations. Page size is
 * optional because a PDF or TIFF already has page boxes; it starts switched on
 * for formats that do not. All lossless transformations start on, while image
 * optimisation (the only lossy step) starts off.
 */
@Composable
internal fun ConvertToPdfDialog(
    pageCount: Int,
    initialWidthPt: Float?,
    initialHeightPt: Float?,
    pageSizeOptional: Boolean,
    onDismiss: () -> Unit,
    onApply: (PdfWriteOptions) -> Unit,
) {
    val seedWidthPt = initialWidthPt ?: PaperSize.A4.widthPt
    val seedHeightPt = initialHeightPt ?: PaperSize.A4.heightPt
    val seedLandscape = seedWidthPt > seedHeightPt
    val seedPaper = PageSize.paperFor(
        if (seedLandscape) seedHeightPt else seedWidthPt,
        if (seedLandscape) seedWidthPt else seedHeightPt,
    )

    var range by rememberSaveable(pageCount) {
        mutableStateOf(PageRanges.allPages(pageCount))
    }
    var pageSizeEnabled by rememberSaveable { mutableStateOf(!pageSizeOptional) }
    var unitName by rememberSaveable { mutableStateOf(PageSizeUnit.MILLIMETERS.name) }
    val unit = PageSizeUnit.valueOf(unitName)
    var paperName by rememberSaveable { mutableStateOf(seedPaper?.name.orEmpty()) }
    var widthText by rememberSaveable {
        mutableStateOf(PageSize.format(PageSizeUnit.MILLIMETERS.fromPoints(seedWidthPt)))
    }
    var heightText by rememberSaveable {
        mutableStateOf(PageSize.format(PageSizeUnit.MILLIMETERS.fromPoints(seedHeightPt)))
    }
    var landscape by rememberSaveable { mutableStateOf(seedLandscape) }
    var fitName by rememberSaveable { mutableStateOf(PdfFit.CONTAIN.name) }
    var marginTop by rememberSaveable { mutableStateOf("0") }
    var marginBottom by rememberSaveable { mutableStateOf("0") }
    var marginLeft by rememberSaveable { mutableStateOf("0") }
    var marginRight by rememberSaveable { mutableStateOf("0") }
    var topTitle by rememberSaveable { mutableStateOf("") }
    var bottomTitle by rememberSaveable { mutableStateOf("") }
    var dateSideName by rememberSaveable { mutableStateOf(PdfLabelSide.NONE.name) }
    var sizeSideName by rememberSaveable { mutableStateOf(PdfLabelSide.NONE.name) }
    var normalizeOptions by remember { mutableStateOf(NormalizeOptions.convertDefaults()) }
    var qualityText by remember {
        mutableStateOf(normalizeOptions.jpegQuality.toString())
    }

    var paperMenuOpen by remember { mutableStateOf(false) }
    var unitMenuOpen by remember { mutableStateOf(false) }
    var orientationMenuOpen by remember { mutableStateOf(false) }
    var fitMenuOpen by remember { mutableStateOf(false) }
    var dateMenuOpen by remember { mutableStateOf(false) }
    var sizeMenuOpen by remember { mutableStateOf(false) }

    val rangeResult = remember(range, pageCount) { PageRanges.parse(range, pageCount) }
    val pages = (rangeResult as? PageRanges.Result.Ok)?.pages
    val rangeError = rangeResult as? PageRanges.Result.Error
    val widthPt = PageSize.pointsOrNull(widthText, unit)
    val heightPt = PageSize.pointsOrNull(heightText, unit)

    val finalWidth = if (widthPt != null && heightPt != null) {
        if (landscape) maxOf(widthPt, heightPt) else minOf(widthPt, heightPt)
    } else {
        null
    }
    val finalHeight = if (widthPt != null && heightPt != null) {
        if (landscape) minOf(widthPt, heightPt) else maxOf(widthPt, heightPt)
    } else {
        null
    }

    // Margins are checked against the page that will be used: the chosen size
    // when it is enabled, otherwise the page currently on screen (or A4 when
    // the source could not be measured).
    val referenceWidth = if (pageSizeEnabled) finalWidth else seedWidthPt
    val referenceHeight = if (pageSizeEnabled) finalHeight else seedHeightPt
    val topPt = marginPoints(marginTop)
    val bottomPt = marginPoints(marginBottom)
    val leftPt = marginPoints(marginLeft)
    val rightPt = marginPoints(marginRight)
    val marginsValid = topPt != null && bottomPt != null &&
            leftPt != null && rightPt != null &&
            referenceWidth != null && referenceHeight != null &&
            leftPt + rightPt < referenceWidth &&
            topPt + bottomPt < referenceHeight
    val quality = qualityText.toIntOrNull()
    val qualityValid = quality != null &&
            quality in NormalizeOptions.MIN_JPEG_QUALITY..NormalizeOptions.MAX_JPEG_QUALITY
    val normalizeValid = !normalizeOptions.optimizeImages || qualityValid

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

    fun updateQuality(text: String) {
        qualityText = text.filter(Char::isDigit).take(3)
        qualityText.toIntOrNull()?.let {
            normalizeOptions = normalizeOptions.copy(jpegQuality = it)
        }
    }

    fun apply() {
        val width = if (pageSizeEnabled) finalWidth ?: return else seedWidthPt
        val height = if (pageSizeEnabled) finalHeight ?: return else seedHeightPt
        val selected = pages?.takeIf { it.isNotEmpty() } ?: return
        val top = topPt ?: return
        val bottom = bottomPt ?: return
        val left = leftPt ?: return
        val right = rightPt ?: return
        if (!normalizeValid) return
        val jpeg = quality ?: normalizeOptions.jpegQuality
        onApply(
            PdfWriteOptions(
                widthPt = width,
                heightPt = height,
                pages = IntArray(selected.size) { selected[it] - 1 },
                keepPageSize = !pageSizeEnabled,
                fit = PdfFit.valueOf(fitName),
                marginTopPt = top,
                marginBottomPt = bottom,
                marginLeftPt = left,
                marginRightPt = right,
                topTitle = topTitle.takeIf { it.isNotBlank() },
                bottomTitle = bottomTitle.takeIf { it.isNotBlank() },
                dateSide = PdfLabelSide.valueOf(dateSideName),
                sizeSide = PdfLabelSide.valueOf(sizeSideName),
                normalize = normalizeOptions.copy(jpegQuality = jpeg),
            ),
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.convert_title)) },
        text = {
            Column(
                Modifier
                    .heightIn(max = dimensionResource(R.dimen.dialog_max_height))
                    .verticalScroll(rememberScrollState())
                    .dismissFocusOnTapOutside(),
            ) {
                Text(
                    text = stringResource(R.string.convert_body),
                    style = MaterialTheme.typography.bodyMedium,
                )

                ConvertSection(stringResource(R.string.convert_page_section), first = true)
                ValueTextField(
                    value = range,
                    onValueChange = { range = it.take(PageRanges.MAX_INPUT_LENGTH) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(stringResource(R.string.convert_pages)) },
                    isError = rangeError != null,
                    supportingText = {
                        when {
                            rangeError != null -> Text(pageRangeError(rangeError, pageCount))
                            pages != null -> Text(
                                pluralStringResource(
                                    R.plurals.convert_selected,
                                    pages.size,
                                    pages.size,
                                ),
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Text,
                        imeAction = ImeAction.Next,
                    ),
                )

                ConvertSection(stringResource(R.string.page_size_title))
                ConvertOption(
                    title = stringResource(R.string.page_size_title),
                    description = stringResource(R.string.convert_page_size_desc),
                    checked = pageSizeEnabled,
                    onCheckedChange = { pageSizeEnabled = it },
                )
                if (pageSizeEnabled) {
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
                                widthText = it.take(MAX_CONVERT_DIMENSION_LENGTH)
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
                                heightText = it.take(MAX_CONVERT_DIMENSION_LENGTH)
                                paperName = ""
                            },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            label = { Text(stringResource(R.string.page_size_height)) },
                            isError = heightText.isNotBlank() && heightPt == null,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Decimal,
                                imeAction = ImeAction.Next,
                            ),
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
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.convert_orientation),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Spacer(Modifier.height(4.dp))
                    Box {
                        ClassicButton(
                            onClick = { orientationMenuOpen = true },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                stringResource(
                                    if (landscape) R.string.convert_landscape
                                    else R.string.convert_portrait,
                                ),
                            )
                        }
                        DropdownMenu(
                            expanded = orientationMenuOpen,
                            onDismissRequest = { orientationMenuOpen = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.convert_portrait)) },
                                onClick = {
                                    orientationMenuOpen = false
                                    landscape = false
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.convert_landscape)) },
                                onClick = {
                                    orientationMenuOpen = false
                                    landscape = true
                                },
                            )
                        }
                    }
                }

                ConvertSection(stringResource(R.string.convert_layout_section))
                Text(
                    text = stringResource(R.string.convert_fit),
                    style = MaterialTheme.typography.labelLarge,
                )
                Spacer(Modifier.height(4.dp))
                Box {
                    ClassicButton(
                        onClick = { fitMenuOpen = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            stringResource(
                                if (PdfFit.valueOf(fitName) == PdfFit.COVER) {
                                    R.string.convert_fit_cover
                                } else {
                                    R.string.convert_fit_contain
                                },
                            ),
                        )
                    }
                    DropdownMenu(
                        expanded = fitMenuOpen,
                        onDismissRequest = { fitMenuOpen = false },
                    ) {
                        PdfFit.entries.forEach { fit ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        stringResource(
                                            if (fit == PdfFit.COVER) {
                                                R.string.convert_fit_cover
                                            } else {
                                                R.string.convert_fit_contain
                                            },
                                        ),
                                    )
                                },
                                onClick = {
                                    fitMenuOpen = false
                                    fitName = fit.name
                                },
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = stringResource(R.string.convert_margins),
                    style = MaterialTheme.typography.labelLarge,
                )
                Spacer(Modifier.height(6.dp))
                MarginCross(
                    top = marginTop,
                    onTopChange = { marginTop = it },
                    bottom = marginBottom,
                    onBottomChange = { marginBottom = it },
                    left = marginLeft,
                    onLeftChange = { marginLeft = it },
                    right = marginRight,
                    onRightChange = { marginRight = it },
                )
                if (!marginsValid) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.page_size_error),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                ConvertSection(stringResource(R.string.convert_labels_section))
                OutlinedTextField(
                    value = topTitle,
                    onValueChange = { topTitle = it.take(MAX_TITLE_LENGTH) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .dpadFocusTraversal(),
                    singleLine = true,
                    label = { Text(stringResource(R.string.convert_top_title)) },
                    keyboardOptions = dpadKeyboardOptions(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = bottomTitle,
                    onValueChange = { bottomTitle = it.take(MAX_TITLE_LENGTH) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .dpadFocusTraversal(),
                    singleLine = true,
                    label = { Text(stringResource(R.string.convert_bottom_title)) },
                    keyboardOptions = dpadKeyboardOptions(),
                )
                Spacer(Modifier.height(8.dp))
                LabelSideOption(
                    title = stringResource(R.string.convert_date),
                    value = PdfLabelSide.valueOf(dateSideName),
                    expanded = dateMenuOpen,
                    onExpandedChange = { dateMenuOpen = it },
                    onSelect = { dateSideName = it.name },
                )
                Spacer(Modifier.height(8.dp))
                LabelSideOption(
                    title = stringResource(R.string.convert_size),
                    value = PdfLabelSide.valueOf(sizeSideName),
                    expanded = sizeMenuOpen,
                    onExpandedChange = { sizeMenuOpen = it },
                    onSelect = { sizeSideName = it.name },
                )

                ConvertSection(stringResource(R.string.normalize_section_streams))
                ConvertOption(
                    title = stringResource(R.string.normalize_compress_streams),
                    description = stringResource(R.string.normalize_compress_streams_desc),
                    checked = normalizeOptions.compressStreams,
                    onCheckedChange = {
                        normalizeOptions = normalizeOptions.copy(compressStreams = it)
                    },
                )
                ConvertOption(
                    title = stringResource(R.string.normalize_decode_all),
                    description = stringResource(R.string.normalize_decode_all_desc),
                    checked = normalizeOptions.decodeAllStreams,
                    onCheckedChange = {
                        normalizeOptions = normalizeOptions.copy(decodeAllStreams = it)
                    },
                )
                ConvertOption(
                    title = stringResource(R.string.normalize_recompress_flate),
                    description = stringResource(R.string.normalize_recompress_flate_desc),
                    checked = normalizeOptions.recompressFlate,
                    onCheckedChange = {
                        normalizeOptions = normalizeOptions.copy(recompressFlate = it)
                    },
                )
                ConvertOption(
                    title = stringResource(R.string.normalize_compression_level),
                    description = stringResource(R.string.normalize_compression_level_desc),
                    checked = normalizeOptions.compressionLevel9,
                    onCheckedChange = {
                        normalizeOptions = normalizeOptions.copy(compressionLevel9 = it)
                    },
                )

                ConvertSection(stringResource(R.string.normalize_section_images))
                ConvertOption(
                    title = stringResource(R.string.normalize_optimize_images),
                    description = stringResource(R.string.normalize_optimize_images_desc),
                    checked = normalizeOptions.optimizeImages,
                    onCheckedChange = {
                        normalizeOptions = normalizeOptions.copy(optimizeImages = it)
                    },
                )
                ValueTextField(
                    value = qualityText,
                    onValueChange = ::updateQuality,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 4.dp),
                    enabled = normalizeOptions.optimizeImages,
                    singleLine = true,
                    label = { Text(stringResource(R.string.normalize_jpeg_quality)) },
                    isError = normalizeOptions.optimizeImages && !qualityValid,
                    supportingText = {
                        Text(
                            if (normalizeOptions.optimizeImages && !qualityValid) {
                                stringResource(R.string.normalize_quality_error)
                            } else {
                                stringResource(R.string.normalize_jpeg_quality_desc)
                            },
                        )
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { apply() }),
                )

                ConvertSection(stringResource(R.string.normalize_section_structure))
                ConvertOption(
                    title = stringResource(R.string.normalize_newline),
                    description = stringResource(R.string.normalize_newline_desc),
                    checked = normalizeOptions.newlineBeforeEndstream,
                    onCheckedChange = {
                        normalizeOptions = normalizeOptions.copy(newlineBeforeEndstream = it)
                    },
                )
                ConvertOption(
                    title = stringResource(R.string.normalize_remove_resources),
                    description = stringResource(R.string.normalize_remove_resources_desc),
                    checked = normalizeOptions.removeUnreferencedResources,
                    onCheckedChange = {
                        normalizeOptions =
                            normalizeOptions.copy(removeUnreferencedResources = it)
                    },
                )
                ConvertOption(
                    title = stringResource(R.string.normalize_externalize_images),
                    description = stringResource(R.string.normalize_externalize_images_desc),
                    checked = normalizeOptions.externalizeInlineImages,
                    onCheckedChange = {
                        normalizeOptions = normalizeOptions.copy(externalizeInlineImages = it)
                    },
                )

                ConvertSection(stringResource(R.string.normalize_section_output))
                ConvertOption(
                    title = stringResource(R.string.normalize_linearize),
                    description = stringResource(R.string.normalize_linearize_desc),
                    checked = normalizeOptions.linearize,
                    onCheckedChange = {
                        normalizeOptions = normalizeOptions.copy(linearize = it)
                    },
                )
                ConvertOption(
                    title = stringResource(R.string.normalize_pdfa),
                    description = stringResource(R.string.normalize_pdfa_desc),
                    checked = normalizeOptions.pdfA,
                    onCheckedChange = {
                        normalizeOptions = normalizeOptions.copy(pdfA = it)
                    },
                )

                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.convert_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            ClassicButton(
                onClick = ::apply,
                enabled = pages != null && pages.isNotEmpty() &&
                        marginsValid && normalizeValid,
                default = true,
            ) {
                Text(stringResource(R.string.convert_write))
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
private fun ConvertSection(title: String, first: Boolean = false) {
    if (!first) {
        Spacer(Modifier.height(10.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
    )
}

@Composable
private fun ConvertOption(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = {
                focusManager.clearFocus()
                onCheckedChange(it)
            },
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 4.dp),
        ) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium)
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Lays the four margin fields out like the page they describe: top and bottom
 * centred, left and right on either side.
 */
@Composable
private fun MarginCross(
    top: String,
    onTopChange: (String) -> Unit,
    bottom: String,
    onBottomChange: (String) -> Unit,
    left: String,
    onLeftChange: (String) -> Unit,
    right: String,
    onRightChange: (String) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        MarginField(
            value = top,
            onValueChange = onTopChange,
            label = stringResource(R.string.convert_margin_top),
            modifier = Modifier.fillMaxWidth(0.5f),
        )
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MarginField(
                value = left,
                onValueChange = onLeftChange,
                label = stringResource(R.string.convert_margin_left),
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(24.dp))
            MarginField(
                value = right,
                onValueChange = onRightChange,
                label = stringResource(R.string.convert_margin_right),
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(6.dp))
        MarginField(
            value = bottom,
            onValueChange = onBottomChange,
            label = stringResource(R.string.convert_margin_bottom),
            modifier = Modifier.fillMaxWidth(0.5f),
        )
    }
}

@Composable
private fun MarginField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
) {
    ValueTextField(
        value = value,
        onValueChange = { text ->
            onValueChange(
                text.filter { it.isDigit() || it == '.' || it == ',' }
                    .take(MAX_CONVERT_DIMENSION_LENGTH),
            )
        },
        modifier = modifier,
        singleLine = true,
        label = { Text(label) },
        isError = marginPoints(value) == null,
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Decimal,
            imeAction = ImeAction.Next,
        ),
    )
}

/**
 * A checkbox that reveals a two-value Left/Right picker while it is on. This
 * replaces the old three-value None/Left/Right list so an unused label reads
 * as an ordinary switch.
 */
@Composable
private fun LabelSideOption(
    title: String,
    value: PdfLabelSide,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSelect: (PdfLabelSide) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = value != PdfLabelSide.NONE,
            onCheckedChange = { checked ->
                focusManager.clearFocus()
                onSelect(
                    if (checked) {
                        PdfLabelSide.LEFT
                    } else {
                        PdfLabelSide.NONE
                    },
                )
            },
        )
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier
                .weight(1f)
                .padding(start = 4.dp),
        )
        if (value != PdfLabelSide.NONE) {
            Box {
                ClassicButton(onClick = { onExpandedChange(true) }) {
                    Text(
                        stringResource(
                            if (value == PdfLabelSide.RIGHT) {
                                R.string.convert_label_right
                            } else {
                                R.string.convert_label_left
                            },
                        ),
                    )
                }
                DropdownMenu(
                    expanded = expanded,
                    onDismissRequest = { onExpandedChange(false) },
                ) {
                    listOf(PdfLabelSide.LEFT, PdfLabelSide.RIGHT).forEach { side ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    stringResource(
                                        if (side == PdfLabelSide.RIGHT) {
                                            R.string.convert_label_right
                                        } else {
                                            R.string.convert_label_left
                                        },
                                    ),
                                )
                            },
                            onClick = {
                                onExpandedChange(false)
                                onSelect(side)
                            },
                        )
                    }
                }
            }
        }
    }
}

/** Margin text in millimetres, or null when it is missing or negative. */
private fun marginPoints(text: String): Float? {
    val value = text.trim().replace(',', '.').toFloatOrNull() ?: return null
    if (!value.isFinite() || value < 0f) return null
    return PageSizeUnit.MILLIMETERS.toPoints(value)
}

private const val MAX_CONVERT_DIMENSION_LENGTH = 12
private const val MAX_TITLE_LENGTH = 200
