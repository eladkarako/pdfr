package com.karako.pdfr.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageRangesTest {

    private fun pages(input: String, pageCount: Int = 14): List<Int> {
        val result = PageRanges.parse(input, pageCount)
        check(result is PageRanges.Result.Ok) { "expected success but was $result" }
        return result.pages.toList()
    }

    private fun error(input: String, pageCount: Int = 14): PageRanges.Result.Error {
        val result = PageRanges.parse(input, pageCount)
        check(result is PageRanges.Result.Error) { "expected an error but was $result" }
        return result
    }

    @Test
    fun parsesCommaSeparatedPages() {
        assertArrayEquals(intArrayOf(1, 3, 7), pages("1,3,7").toIntArray())
    }

    @Test
    fun parsesInclusiveRanges() {
        assertArrayEquals(intArrayOf(2, 3, 4), pages("2-4").toIntArray())
    }

    @Test
    fun singlePageRangeIsAccepted() {
        assertArrayEquals(intArrayOf(3), pages("3-3").toIntArray())
    }

    @Test
    fun lastPageIsWrittenOutInsteadOfAnEndMarker() {
        assertArrayEquals(intArrayOf(13, 14), pages("13-14").toIntArray())
        // The old shorthand is no longer understood; a bare dash is a bad token.
        assertEquals(PageRanges.Reason.BAD_TOKEN, error("13-e").reason)
    }

    @Test
    fun ignoresWhitespaceAndPunctuationEverywhere() {
        assertArrayEquals(
            intArrayOf(1, 2, 3, 7, 9, 10, 11, 12, 13, 14, 3),
            pages(" 1 - 3 , 7 , 9 - 14 , 3 ").toIntArray(),
        )
        // A dot is dropped rather than splitting a number, as the dialog hints.
        assertArrayEquals(intArrayOf(13), pages("1.3").toIntArray())
    }

    @Test
    fun keepsOrderAndDuplicates() {
        assertArrayEquals(intArrayOf(3, 1, 3), pages("3,1,3").toIntArray())
    }

    @Test
    fun worksForSinglePageDocuments() {
        assertArrayEquals(intArrayOf(1), pages("1", pageCount = 1).toIntArray())
        assertEquals("1", PageRanges.allPages(1))
        assertEquals("1-14", PageRanges.allPages(14))
    }

    @Test
    fun rejectsBlankInput() {
        assertEquals(PageRanges.Reason.EMPTY, error("   ").reason)
    }

    @Test
    fun rejectsEmptyEntry() {
        assertEquals(PageRanges.Reason.EMPTY_ENTRY, error("1,,2").reason)
        assertEquals(PageRanges.Reason.EMPTY_ENTRY, error("1,").reason)
    }

    @Test
    fun rejectsBadTokens() {
        // A letter is dropped, so "1,a" leaves an empty entry rather than a
        // bad token; a malformed range is still reported as a bad token.
        assertEquals(PageRanges.Reason.EMPTY_ENTRY, error("1,a").reason)
        assertEquals(PageRanges.Reason.BAD_TOKEN, error("1-").reason)
        assertEquals(PageRanges.Reason.BAD_TOKEN, error("-3").reason)
        assertEquals(PageRanges.Reason.BAD_TOKEN, error("1-2-3").reason)
    }

    @Test
    fun rejectsOutOfRangePages() {
        val tooBig = error("15")
        assertEquals(PageRanges.Reason.OUT_OF_RANGE, tooBig.reason)
        assertEquals(15, tooBig.page)

        assertEquals(0, error("0").page)
        assertEquals(PageRanges.Reason.OUT_OF_RANGE, error("1-15").reason)
    }

    @Test
    fun rejectsReversedRanges() {
        val reversed = error("5-2")
        assertEquals(PageRanges.Reason.REVERSED, reversed.reason)
        assertEquals("5-2", reversed.token)
    }

    @Test
    fun rejectsDocumentsWithoutPages() {
        assertEquals(PageRanges.Reason.OUT_OF_RANGE, error("1", pageCount = 0).reason)
    }

    @Test
    fun enforcesPageLimit() {
        // 60,000 pages is above the 50,000-page safety cap.
        assertEquals(
            PageRanges.Reason.TOO_MANY,
            error(PageRanges.allPages(60_000), pageCount = 60_000).reason,
        )
    }

    @Test
    fun errorTokenIsNullForUnknownNumbers() {
        assertNull(error("nope").page)
        assertNull(error("99999999999999999999").page)
    }

    @Test
    fun allPagesDefaultSelectsEveryPage() {
        assertArrayEquals(
            intArrayOf(1, 2, 3, 4),
            pages(PageRanges.allPages(4), pageCount = 4).toIntArray(),
        )
    }

    @Test
    fun theInputLimitIsGenerousButBounded() {
        assertTrue(PageRanges.MAX_INPUT_LENGTH in 100..10_000)
        assertTrue(PageRanges.allPages(9999).length <= PageRanges.MAX_INPUT_LENGTH)
    }
}
