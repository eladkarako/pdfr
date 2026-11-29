package com.karako.pdfr.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfWriteOptionsTest {

    private fun options(
        widthPt: Float = 595f,
        heightPt: Float = 842f,
        keepPageSize: Boolean = false,
        normalize: NormalizeOptions = NormalizeOptions.convertDefaults(),
    ) = PdfWriteOptions(
        widthPt = widthPt,
        heightPt = heightPt,
        pages = intArrayOf(0),
        keepPageSize = keepPageSize,
        normalize = normalize,
    )

    @Test
    fun pageSizeIsRequiredOnlyWhenTheSourceIsNotPreserved() {
        assertTrue(options().sizeValid)
        assertFalse(options(widthPt = 0f).sizeValid)
        assertTrue(options(widthPt = 0f, keepPageSize = true).sizeValid)
    }

    @Test
    fun jpegQualityOnlyBlocksWhenImagesAreOptimised() {
        assertTrue(options().normalizeValid)
        assertTrue(
            options(normalize = NormalizeOptions(optimizeImages = false, jpegQuality = -1))
                .normalizeValid,
        )
        assertFalse(
            options(normalize = NormalizeOptions(optimizeImages = true, jpegQuality = -1))
                .normalizeValid,
        )
    }
}
