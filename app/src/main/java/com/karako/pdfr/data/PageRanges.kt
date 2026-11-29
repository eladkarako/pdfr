package com.karako.pdfr.data

/**
 * Parses a page selection such as `1-3,7,9-14,3`.
 *
 * - Page numbers are 1-based and refer to the document as it is now.
 * - Only digits, `-` and `,` are meaningful. Whitespace, dots and every other
 *   character are ignored, so a pasted `1. 3` still reads as `13` and an old
 *   `1-e` is not silently accepted as "to the end".
 * - Entries are kept in the order the reader typed them and may repeat,
 *   which is useful for building a reordered or duplicated PDF.
 * - The last page has to be written out. Dialogs fill it in for the user, so
 *   the field always starts with a real number instead of a shorthand.
 */
object PageRanges {

    sealed interface Result {
        data class Ok(val pages: IntArray) : Result
        data class Error(
            val reason: Reason,
            val token: String? = null,
            val page: Int? = null,
        ) : Result
    }

    enum class Reason {
        EMPTY,
        EMPTY_ENTRY,
        BAD_TOKEN,
        OUT_OF_RANGE,
        REVERSED,
        TOO_MANY,
    }

    /** Largest selection the parser accepts, to bound memory and work. */
    private const val MAX_PAGES = 50_000

    /**
     * Longest text the page-range fields accept. It is generous enough for a
     * full page list while keeping a paste of a huge document from freezing
     * the dialog.
     */
    const val MAX_INPUT_LENGTH = 500

    /**
     * Returns the range that selects every page of a [pageCount]-page document.
     * Dialogs use it as their starting value so the field never needs a
     * shorthand for the last page.
     */
    fun allPages(pageCount: Int): String {
        val last = pageCount.coerceAtLeast(1)
        return if (last == 1) "1" else "1-$last"
    }

    /** Everything that is not a digit, a comma or a dash is dropped. */
    private val ignored = Regex("[^0-9,-]")

    fun parse(input: String, pageCount: Int): Result {
        if (pageCount <= 0) return Result.Error(Reason.OUT_OF_RANGE)
        if (input.isBlank()) return Result.Error(Reason.EMPTY)

        val compact = input.replace(ignored, "")
        if (compact.isEmpty()) return Result.Error(Reason.EMPTY)

        val pages = ArrayList<Int>()

        for (token in compact.split(',')) {
            if (token.isEmpty()) return Result.Error(Reason.EMPTY_ENTRY)

            val dash = token.indexOf('-')
            if (dash != token.lastIndexOf('-')) {
                return Result.Error(Reason.BAD_TOKEN, token = token)
            }

            val first = if (dash < 0) token else token.substring(0, dash)
            val last = if (dash < 0) first else token.substring(dash + 1)
            if (first.isEmpty() || last.isEmpty()) {
                return Result.Error(Reason.BAD_TOKEN, token = token)
            }

            val start = resolve(first, pageCount)
                ?: return Result.Error(
                    Reason.OUT_OF_RANGE,
                    token = token,
                    page = first.toIntOrNull(),
                )
            val end = resolve(last, pageCount)
                ?: return Result.Error(
                    Reason.OUT_OF_RANGE,
                    token = token,
                    page = last.toIntOrNull(),
                )

            if (start > end) return Result.Error(Reason.REVERSED, token = token)

            if (pages.size + (end - start + 1) > MAX_PAGES) {
                return Result.Error(Reason.TOO_MANY)
            }
            for (page in start..end) pages.add(page)
        }

        if (pages.isEmpty()) return Result.Error(Reason.EMPTY)
        return Result.Ok(pages.toIntArray())
    }

    private fun resolve(part: String, pageCount: Int): Int? {
        val value = part.toIntOrNull() ?: return null
        return value.takeIf { it in 1..pageCount }
    }
}
