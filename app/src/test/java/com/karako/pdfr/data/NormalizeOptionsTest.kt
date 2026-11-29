package com.karako.pdfr.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NormalizeOptionsTest {

    @Test
    fun defaultsAreUsefulAndSafe() {
        val options = NormalizeOptions()

        assertTrue(options.compressStreams)
        assertTrue(options.newlineBeforeEndstream)
        assertTrue(options.removeUnreferencedResources)
        assertFalse(options.decodeAllStreams)
        assertFalse(options.recompressFlate)
        assertFalse(options.compressionLevel9)
        assertFalse(options.optimizeImages)
        assertFalse(options.externalizeInlineImages)
        assertFalse(options.linearize)
        assertFalse(options.pdfA)
        assertTrue(options.hasWork)
    }

    @Test
    fun convertDefaultsEnableEveryLosslessStep() {
        val options = NormalizeOptions.convertDefaults()

        assertTrue(options.compressStreams)
        assertTrue(options.decodeAllStreams)
        assertTrue(options.recompressFlate)
        assertTrue(options.compressionLevel9)
        assertFalse(options.optimizeImages)
        assertTrue(options.newlineBeforeEndstream)
        assertTrue(options.removeUnreferencedResources)
        assertTrue(options.externalizeInlineImages)
        assertTrue(options.linearize)
        assertTrue(options.pdfA)
        assertTrue(options.jpegQualityValid)
    }

    @Test
    fun turningEveryOptionOffLeavesNoWork() {
        val options = NormalizeOptions(
            compressStreams = false,
            decodeAllStreams = false,
            recompressFlate = false,
            compressionLevel9 = false,
            optimizeImages = false,
            newlineBeforeEndstream = false,
            removeUnreferencedResources = false,
            externalizeInlineImages = false,
            linearize = false,
            pdfA = false,
        )

        assertFalse(options.hasWork)
    }

    @Test
    fun jpegQualityMustBeValidWhenImagesAreOptimized() {
        assertTrue(NormalizeOptions(optimizeImages = true, jpegQuality = 0).jpegQualityValid)
        assertTrue(NormalizeOptions(optimizeImages = true, jpegQuality = 100).jpegQualityValid)
        assertFalse(NormalizeOptions(optimizeImages = true, jpegQuality = -1).jpegQualityValid)
        assertFalse(NormalizeOptions(optimizeImages = true, jpegQuality = 101).jpegQualityValid)
    }

    @Test
    fun invalidJpegQualityIsIgnoredWhenImagesAreNotOptimized() {
        val options = NormalizeOptions(
            optimizeImages = false,
            jpegQuality = 101,
        )

        assertFalse(options.jpegQualityValid)
        assertFalse(options.optimizeImages)
    }

    @Test
    fun anImageOnlyRunNeedsImageOptimization() {
        val options = NormalizeOptions(
            compressStreams = false,
            newlineBeforeEndstream = false,
            removeUnreferencedResources = false,
            optimizeImages = true,
            jpegQuality = 70,
        )

        assertTrue(options.hasWork)
        assertTrue(options.jpegQualityValid)
    }
}
