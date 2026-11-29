package com.karako.pdfr.data

/** How source content is placed in the page's content box. */
enum class PdfFit {
    /** Show the whole page, leaving empty space on the shorter axis. */
    CONTAIN,

    /** Fill the content box and crop whatever falls outside it. */
    COVER,
}

/** Where a label is drawn on the page. */
enum class PdfLabelSide {
    NONE,
    LEFT,
    RIGHT,
}

/**
 * Everything the Convert to PDF writer needs.
 *
 * [pages] are zero-based page numbers of the document that is open now, in the
 * order they should appear in the result. [widthPt] and [heightPt] already
 * include the chosen orientation and are only used when [keepPageSize] is
 * false; otherwise every result page takes the size of its source page.
 * Margins are in points and leave blank space around the content; title and
 * footer bands are reserved on top of them so a label never sits on the
 * content itself.
 *
 * The writer always produces a plain PDF first. The caller then runs
 * [normalize] through qpdf; those are the lossless switches offered by Convert
 * to PDF, so the only lossy one is JPEG quality inside image optimisation.
 */
data class PdfWriteOptions(
    val widthPt: Float,
    val heightPt: Float,
    val pages: IntArray,
    /** Use each source page's own size instead of [widthPt] x [heightPt]. */
    val keepPageSize: Boolean = false,
    val fit: PdfFit = PdfFit.CONTAIN,
    val marginTopPt: Float = 0f,
    val marginBottomPt: Float = 0f,
    val marginLeftPt: Float = 0f,
    val marginRightPt: Float = 0f,
    val topTitle: String? = null,
    val bottomTitle: String? = null,
    val dateSide: PdfLabelSide = PdfLabelSide.NONE,
    val sizeSide: PdfLabelSide = PdfLabelSide.NONE,
    val normalize: NormalizeOptions = NormalizeOptions(),
) {

    val sizeValid: Boolean
        get() = keepPageSize || (
                widthPt.isFinite() && heightPt.isFinite() &&
                        widthPt in PageSize.MIN_POINTS..PageSize.MAX_POINTS &&
                        heightPt in PageSize.MIN_POINTS..PageSize.MAX_POINTS
                )

    val marginsValid: Boolean
        get() = listOf(marginTopPt, marginBottomPt, marginLeftPt, marginRightPt).all {
            it.isFinite() && it >= 0f
        }

    /** A quality value is only required when images will be re-encoded. */
    val normalizeValid: Boolean
        get() = !normalize.optimizeImages || normalize.jpegQualityValid
}
