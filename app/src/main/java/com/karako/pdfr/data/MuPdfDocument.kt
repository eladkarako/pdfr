package com.karako.pdfr.data

import android.graphics.Bitmap
import android.graphics.Color
import android.util.LruCache
import androidx.core.graphics.createBitmap
import com.artifex.mupdf.fitz.Context
import com.artifex.mupdf.fitz.Device
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.DocumentWriter
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFPage
import com.artifex.mupdf.fitz.Page
import com.artifex.mupdf.fitz.Path
import com.artifex.mupdf.fitz.Rect
import com.artifex.mupdf.fitz.RectI
import com.artifex.mupdf.fitz.Story
import com.artifex.mupdf.fitz.StructuredText
import com.artifex.mupdf.fitz.android.AndroidDrawDevice
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Bounds of a page in MuPDF's page coordinate space (72 dpi points). */
data class PageBounds(
    val x0: Float,
    val y0: Float,
    val x1: Float,
    val y1: Float,
) {
    val width: Float get() = x1 - x0
    val height: Float get() = y1 - y0
}

data class RenderedPage(
    val bitmap: Bitmap,
    val bounds: PageBounds,
)

data class SelectionQuad(
    val ulX: Float,
    val ulY: Float,
    val urX: Float,
    val urY: Float,
    val llX: Float,
    val llY: Float,
    val lrX: Float,
    val lrY: Float,
)

data class TextSelection(
    val quads: List<SelectionQuad>,
    val text: String,
)

/**
 * The parts of [DocumentInfo] that come from the file system instead of
 * MuPDF: size, timestamps and embedded image metadata.
 *
 * Reading them is plain disk IO, and for an image the EXIF, IPTC, PNG text and
 * ICC blocks can be several megabytes. [MuPdfDocument.info] is called on the
 * serialized engine thread, so a caller that is about to take that thread
 * prepares these facts on `Dispatchers.IO` with
 * [MuPdfDocument.readFileFacts] first.
 */
class FileFacts(
    val sizeBytes: Long,
    val modified: Long?,
    val created: Long?,
    /**
     * Embedded image fields, or null when the caller did not read them. Null
     * is not the same as empty: [MuPdfDocument.info] then reads them inline,
     * which it only has to do for an image whose bytes are recognised by
     * MuPDF but whose file name does not announce an image.
     */
    val imageFields: List<MetadataField>? = null,
)

/**
 * A single open MuPDF document.
 *
 * Every method must be called on PDFr's dedicated MuPDF thread (see [MuPdf]).
 * MuPDF's Java bindings use a per-thread context and its native objects are not
 * safe to use concurrently, so the dispatcher is the real serialization point.
 * The per-method monitors and the volatile [closed] flag guard the Kotlin-side
 * state (caches, close) against a call that escapes the dispatcher; they cannot
 * make a native call on a foreign thread safe.
 */
class MuPdfDocument private constructor(
    val file: File,
    val displayName: String,
    private val document: Document,
    val needsPasswordToOpen: Boolean,
    /** A temporary `.txt` copy used because MuPDF only recognises that suffix. */
    private val temporaryFile: File? = null,
    /** Localised label for an ICC profile that has no description. */
    private val iccProfileLabel: (Int) -> String = { "ICC profile ($it bytes)" },
) : AutoCloseable {

    val isReflowable: Boolean = runCatching { document.isReflowable }.getOrDefault(false)

    /**
     * MuPDF turns plain text into simple HTML. Only these documents get the
     * optional monospace override.
     */
    val isPlainText: Boolean = runCatching {
        DocumentFormats.isPlainTextName(file.name) ||
                document.getMetaData(Document.META_FORMAT)
                    ?.equals("Text", ignoreCase = true) == true
    }.getOrDefault(false)

    private val pageBounds = HashMap<Int, PageBounds>()

    private val bitmapCache = object : LruCache<Long, Bitmap>(bitmapCacheBytes()) {
        override fun sizeOf(key: Long, value: Bitmap): Int = value.byteCount
    }

    private val textCache = object : LruCache<Int, StructuredText>(MuPdfConfig.TEXT_CACHE_PAGES) {
        override fun entryRemoved(
            evicted: Boolean,
            key: Int,
            oldValue: StructuredText,
            newValue: StructuredText?,
        ) {
            if (evicted && oldValue !== newValue) runCatching { oldValue.destroy() }
        }
    }

    @Volatile
    private var closed = false

    /** Last plain-text font choice applied through [applyReaderStyle]. */
    private var monospaceText: Boolean? = null

    fun countPages(): Int = synchronized(this) {
        if (closed) return 0
        runCatching { document.countPages() }.getOrDefault(0)
    }

    /** Stable reading-position marker, used across reflow layouts. */
    fun makeBookmark(page: Int): Long = synchronized(this) {
        if (closed) return -1L
        runCatching {
            document.makeBookmark(document.locationFromPageNumber(page.coerceAtLeast(0)))
        }.getOrDefault(-1L)
    }

    fun pageForBookmark(mark: Long): Int? = synchronized(this) {
        if (closed || mark < 0L) return null
        runCatching {
            document.pageNumberFromLocation(document.findBookmark(mark))
        }.getOrNull()?.takeIf { it >= 0 }
    }

    /**
     * Applies a new reflow layout. Only meaningful for reflowable documents
     * (EPUB, FB2, ...). Fixed-layout documents keep their own page sizes.
     */
    fun layout(widthPt: Float, heightPt: Float, em: Float): Boolean = synchronized(this) {
        return !(closed || !isReflowable) && runCatching {
            document.layout(
                widthPt.coerceAtLeast(MuPdfConfig.MIN_LAYOUT_PT),
                heightPt.coerceAtLeast(MuPdfConfig.MIN_LAYOUT_PT),
                em.coerceIn(MuPdfConfig.MIN_EM, MuPdfConfig.MAX_EM),
            )
            clearCaches()
            true
        }.getOrDefault(false)
    }

    /**
     * Applies PDFr's user stylesheet to a reflowable document: zero page and
     * body margins so the text uses the full reader width, plus the preferred
     * font for plain-text files. Call [layout] afterwards to reflow.
     */
    fun applyReaderStyle(monospace: Boolean = false): Boolean = synchronized(this) {
        if (closed || !isReflowable) return false
        monospaceText = monospace
        applyReaderStyleLocked()
    }

    /**
     * Chooses the font family used by a plain-text document. MuPDF turns text
     * into `<pre>` blocks, which are monospace by default; turning the option
     * off applies a proportional font instead. Other reflowable formats are
     * left alone. Call [layout] afterwards to reflow with the new font.
     */
    fun applyMonospace(enabled: Boolean): Boolean = synchronized(this) {
        if (closed || !isReflowable || !isPlainText) return false
        monospaceText = enabled
        applyReaderStyleLocked()
    }

    private fun applyReaderStyleLocked(): Boolean = runCatching {
        val font = when {
            !isPlainText -> ""
            monospaceText == true -> MuPdfConfig.MONOSPACE_CSS
            else -> MuPdfConfig.PROPORTIONAL_CSS
        }
        document.style(true, MuPdfConfig.READER_CSS + font)
        clearCaches()
        true
    }.getOrDefault(false)

    fun pageBounds(index: Int): PageBounds? = synchronized(this) {
        if (closed) return null
        pageBounds[index]?.let { return it }

        val page = runCatching { document.loadPage(index) }.getOrNull() ?: return null
        try {
            val rect = runCatching { page.bounds }.getOrNull() ?: return null
            val bounds = PageBounds(rect.x0, rect.y0, rect.x1, rect.y1)
            if (bounds.width <= 0f || bounds.height <= 0f) return null
            pageBounds[index] = bounds
            bounds
        } finally {
            runCatching { page.destroy() }
        }
    }

    /**
     * Writes the open document to [destination] as a PDF.
     *
     * Every page is replayed into MuPDF's PDF writer at its current page size,
     * so text, images and vector art stay intact instead of being rasterised.
     * Reflowable documents are converted at whatever layout was applied before
     * this call. Must be called on [MuPdf.dispatcher].
     *
     * When [pageWidthPt] and [pageHeightPt] are given, every page is written at
     * that size instead: the content is scaled down/up to fit (aspect ratio
     * preserved) and centred. Images use this to become a page of the chosen
     * paper size.
     */
    fun saveAsPdf(
        destination: File,
        pageWidthPt: Float? = null,
        pageHeightPt: Float? = null,
    ): Boolean = synchronized(this) {
        if (closed) return false

        val target = if (pageWidthPt != null && pageHeightPt != null &&
            pageWidthPt > 0f && pageHeightPt > 0f
        ) {
            Rect(0f, 0f, pageWidthPt, pageHeightPt)
        } else {
            null
        }

        val temp = File(destination.parentFile, "${destination.name}.part")
        var writer: DocumentWriter? = null
        var success = false

        try {
            temp.delete()
            val output = DocumentWriter(
                temp.absolutePath,
                "pdf",
                MuPdfConfig.PDF_WRITE_OPTIONS,
            )
            writer = output

            for (index in 0 until countPages()) {
                val bounds = pageBounds(index) ?: return false
                val page = runCatching { document.loadPage(index) }.getOrNull()
                    ?: return false
                try {
                    val frame = target ?: Rect(bounds.x0, bounds.y0, bounds.x1, bounds.y1)
                    val matrix = if (target == null) {
                        Matrix.Identity()
                    } else {
                        val scale = minOf(
                            target.x1 / bounds.width,
                            target.y1 / bounds.height,
                        )
                        Matrix(
                            scale,
                            0f,
                            0f,
                            scale,
                            (target.x1 - bounds.width * scale) / 2f - bounds.x0 * scale,
                            (target.y1 - bounds.height * scale) / 2f - bounds.y0 * scale,
                        )
                    }
                    val device = output.beginPage(frame)
                    try {
                        page.run(device, matrix, null)
                        device.close()
                    } finally {
                        runCatching { device.destroy() }
                    }
                    output.endPage()
                } finally {
                    runCatching { page.destroy() }
                }
            }

            output.close()
            writer = null

            if (temp.length() <= 0L) return false
            if (destination.exists() && !destination.delete()) return false
            if (!temp.renameTo(destination)) {
                temp.copyTo(destination, overwrite = true)
                temp.delete()
            }

            success = destination.length() > 0L
            success
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { writer?.destroy() }
            runCatching { temp.delete() }
            if (!success) runCatching { destination.delete() }
        }
    }

    /**
     * Writes a new PDF built from [options] and the open document.
     *
     * Unlike [saveAsPdf], this is the general Convert to PDF writer: it can
     * pick pages, scale them into a content box with margins, choose contain or
     * cover, and draw optional titles, the date and the page size. Reflowable
     * documents keep the pagination and font size they have on screen, so the
     * page range always means the pages the reader sees.
     *
     * The result is a normal, unencrypted PDF; the caller can pass it through
     * qpdf afterwards. Must be called on [MuPdf.dispatcher].
     */
    fun writePdf(destination: File, options: PdfWriteOptions): Boolean = synchronized(this) {
        if (closed) return false
        if (!options.sizeValid || !options.marginsValid) return false
        if (options.pages.isEmpty()) return false

        val pageCount = countPages()
        if (options.pages.any { it < 0 || it >= pageCount }) return false

        val hasTop = !options.topTitle.isNullOrBlank() || options.dateSide != PdfLabelSide.NONE
        val hasBottom =
            !options.bottomTitle.isNullOrBlank() || options.sizeSide != PdfLabelSide.NONE
        val topBand = if (hasTop) LABEL_BAND_PT else 0f
        val bottomBand = if (hasBottom) LABEL_BAND_PT else 0f

        val temp = File(destination.parentFile, "${destination.name}.part")
        var writer: DocumentWriter? = null
        var success = false

        try {
            temp.delete()
            val output = DocumentWriter(
                temp.absolutePath,
                "pdf",
                MuPdfConfig.PDF_WRITE_OPTIONS,
            )
            writer = output

            for (index in options.pages) {
                val bounds = pageBounds(index) ?: return false
                // Keeping the source size means each page can be a different
                // shape; the margins and label bands are applied per page.
                val pageWidth = if (options.keepPageSize) bounds.width else options.widthPt
                val pageHeight = if (options.keepPageSize) bounds.height else options.heightPt
                val pageFrame = Rect(0f, 0f, pageWidth, pageHeight)
                val content = Rect(
                    options.marginLeftPt,
                    options.marginTopPt + topBand,
                    pageWidth - options.marginRightPt,
                    pageHeight - options.marginBottomPt - bottomBand,
                )
                if (content.x1 - content.x0 < 1f || content.y1 - content.y0 < 1f) {
                    return false
                }

                val contentWidth = content.x1 - content.x0
                val contentHeight = content.y1 - content.y0
                val page = runCatching { document.loadPage(index) }.getOrNull()
                    ?: return false
                try {
                    val device = output.beginPage(pageFrame)
                    try {
                        val scale = when (options.fit) {
                            PdfFit.CONTAIN -> minOf(
                                contentWidth / bounds.width,
                                contentHeight / bounds.height,
                            )

                            PdfFit.COVER -> maxOf(
                                contentWidth / bounds.width,
                                contentHeight / bounds.height,
                            )
                        }
                        val matrix = Matrix(
                            scale,
                            0f,
                            0f,
                            scale,
                            content.x0 + (contentWidth - bounds.width * scale) / 2f -
                                    bounds.x0 * scale,
                            content.y0 + (contentHeight - bounds.height * scale) / 2f -
                                    bounds.y0 * scale,
                        )

                        clipTo(device, content)
                        page.run(device, matrix, null)
                        device.popClip()

                        drawLabels(
                            device = device,
                            options = options,
                            width = pageWidth,
                            height = pageHeight,
                            topBand = topBand,
                            bottomBand = bottomBand,
                        )
                        device.close()
                    } finally {
                        runCatching { device.destroy() }
                    }
                    output.endPage()
                } finally {
                    runCatching { page.destroy() }
                }
            }

            output.close()
            writer = null

            if (temp.length() <= 0L) return false
            if (destination.exists() && !destination.delete()) return false
            if (!temp.renameTo(destination)) {
                temp.copyTo(destination, overwrite = true)
                temp.delete()
            }

            success = destination.length() > 0L
            success
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { writer?.destroy() }
            runCatching { temp.delete() }
            if (!success) runCatching { destination.delete() }
        }
    }

    /** Clips the writer to [rect] so cover scaling cannot spill into a margin. */
    private fun clipTo(device: Device, rect: Rect) {
        val path = Path()
        try {
            path.moveTo(rect.x0, rect.y0)
            path.lineTo(rect.x1, rect.y0)
            path.lineTo(rect.x1, rect.y1)
            path.lineTo(rect.x0, rect.y1)
            path.closePath()
            device.clipPath(path, false, Matrix.Identity())
        } finally {
            runCatching { path.destroy() }
        }
    }

    private fun drawLabels(
        device: Device,
        options: PdfWriteOptions,
        width: Float,
        height: Float,
        topBand: Float,
        bottomBand: Float,
    ) {
        val sidePad = LABEL_SIDE_PAD_PT

        if (topBand > 0f) {
            val top = options.marginTopPt
            val band = Rect(sidePad, top, width - sidePad, top + topBand)
            val date = options.dateSide
            if (date != PdfLabelSide.NONE) {
                drawLabel(
                    device = device,
                    text = dateLabel(),
                    rect = sideLabelRect(band, date, width),
                    align = if (date == PdfLabelSide.LEFT) "left" else "right",
                    sizePt = LABEL_FONT_PT,
                    bold = false,
                )
            }
            options.topTitle?.takeIf { it.isNotBlank() }?.let { title ->
                drawLabel(
                    device = device,
                    text = title,
                    rect = titleLabelRect(band, date, width),
                    align = "center",
                    sizePt = TITLE_FONT_PT,
                    bold = true,
                )
            }
        }

        if (bottomBand > 0f) {
            val bottom = height - options.marginBottomPt - bottomBand
            val band = Rect(sidePad, bottom, width - sidePad, bottom + bottomBand)
            val side = options.sizeSide
            if (side != PdfLabelSide.NONE) {
                drawLabel(
                    device = device,
                    text = pageSizeLabel(width, height),
                    rect = sideLabelRect(band, side, width),
                    align = if (side == PdfLabelSide.LEFT) "left" else "right",
                    sizePt = LABEL_FONT_PT,
                    bold = false,
                )
            }
            options.bottomTitle?.takeIf { it.isNotBlank() }?.let { title ->
                drawLabel(
                    device = device,
                    text = title,
                    rect = titleLabelRect(band, side, width),
                    align = "center",
                    sizePt = TITLE_FONT_PT,
                    bold = true,
                )
            }
        }
    }

    /** Space reserved at each side for the date or page-size label. */
    private fun sideLabelWidth(width: Float): Float =
        (width * LABEL_SIDE_FRACTION).coerceIn(LABEL_SIDE_MIN_PT, width * LABEL_SIDE_MAX_FRACTION)

    private fun sideLabelRect(band: Rect, side: PdfLabelSide, width: Float): Rect {
        if (side == PdfLabelSide.NONE) return band
        val sideWidth = sideLabelWidth(width)
        return if (side == PdfLabelSide.LEFT) {
            Rect(band.x0, band.y0, band.x0 + sideWidth, band.y1)
        } else {
            Rect(band.x1 - sideWidth, band.y0, band.x1, band.y1)
        }
    }

    /**
     * Keeps the title centred on the page while leaving room for a date or
     * page-size label, so the two never draw over each other.
     */
    private fun titleLabelRect(band: Rect, side: PdfLabelSide, width: Float): Rect {
        if (side == PdfLabelSide.NONE) return band
        val inset = sideLabelWidth(width) + LABEL_GAP_PT
        val left = band.x0 + inset
        val right = band.x1 - inset
        return if (right > left) Rect(left, band.y0, right, band.y1) else band
    }

    /**
     * Draws one line of text with MuPDF's HTML story engine, which handles
     * font fallback, shaping and bidi for the optional labels.
     */
    private fun drawLabel(
        device: Device,
        text: String,
        rect: Rect,
        align: String,
        sizePt: Float,
        bold: Boolean,
    ) {
        val weight = if (bold) "bold" else "normal"
        val html = "<div style=\"font-family: sans-serif; font-size: ${sizePt}pt; " +
                "font-weight: $weight; text-align: $align; line-height: 1.2; " +
                "color: #000000;\">${escapeHtml(text)}</div>"
        val story = runCatching { Story(html, LABEL_CSS, sizePt) }.getOrNull() ?: return
        try {
            // Lay the story out at the origin, then move it into the band.
            // The default HTML body margin would otherwise consume most of a
            // one-line band and make Story emit a broken text matrix, so the
            // user stylesheet removes it.
            val height = rect.y1 - rect.y0
            val local = Rect(0f, 0f, rect.x1 - rect.x0, height)
            // Truncate with an ellipsis instead of letting a long title wrap
            // past the band and draw over the page content.
            runCatching { story.place(local, Rect(), Story.FLAGS_NO_OVERFLOW) }
            // Story puts the first baseline about 0.9 em below the top of its
            // line box, so shifting by half the leftover band space centres
            // the glyphs vertically without guessing the font ascent.
            val lineHeight = sizePt * LABEL_LINE_HEIGHT
            val offset = ((height - lineHeight) / 2f).coerceAtLeast(0f)
            runCatching {
                story.draw(device, Matrix.Translate(rect.x0, rect.y0 + offset))
            }
        } finally {
            runCatching { story.destroy() }
        }
    }

    private fun dateLabel(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())

    private fun pageSizeLabel(width: Float, height: Float): String {
        val paper = PageSize.paperFor(width, height)?.name
        val size = PageSize.describe(width, height)
        return if (paper == null) size else "$paper · $size"
    }

    private fun escapeHtml(value: String): String = buildString(value.length + 8) {
        for (char in value) {
            when (char) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                '\n', '\r' -> append(' ')
                else -> append(char)
            }
        }
    }

    /**
     * Renders [index] at [targetWidthPx] pixels wide. The returned bitmap may
     * come from the small LRU cache.
     */
    fun renderPage(
        index: Int,
        targetWidthPx: Int,
        background: Int = Color.WHITE,
    ): RenderedPage? = synchronized(this) {
        if (closed) return null

        val bounds = pageBounds(index) ?: return null
        val width =
            targetWidthPx.coerceIn(MuPdfConfig.MIN_RENDER_WIDTH, MuPdfConfig.MAX_RENDER_WIDTH)

        // Very tall pages at 400% zoom could otherwise allocate a bitmap
        // large enough to exhaust the heap. Render above screen density but
        // cap the pixel budget and let the Image composable scale the result.
        val aspect = (bounds.height / bounds.width).coerceAtLeast(0.01f)
        val pixelCappedWidth = kotlin.math.sqrt(MuPdfConfig.MAX_RENDER_PIXELS / aspect).toInt()
        val renderWidth = width.coerceAtMost(pixelCappedWidth)
            .coerceIn(MuPdfConfig.MIN_RENDER_WIDTH, MuPdfConfig.MAX_RENDER_WIDTH)

        val key = (index.toLong() shl 32) or renderWidth.toLong()
        bitmapCache.get(key)?.let { cached ->
            return RenderedPage(cached, bounds)
        }

        val renderScale = renderWidth / bounds.width
        if (!renderScale.isFinite() || renderScale <= 0f) return null

        val ctm = Matrix(renderScale, renderScale)
        val ibox = RectI(
            Rect(bounds.x0, bounds.y0, bounds.x1, bounds.y1).transform(ctm),
        )
        val bitmapWidth = ibox.x1 - ibox.x0
        val bitmapHeight = ibox.y1 - ibox.y0
        if (bitmapWidth <= 0 || bitmapHeight <= 0) return null
        if (bitmapWidth > MuPdfConfig.MAX_BITMAP_DIMENSION || bitmapHeight > MuPdfConfig.MAX_BITMAP_DIMENSION) return null

        val page = runCatching { document.loadPage(index) }.getOrNull() ?: return null
        var bitmap: Bitmap? = null
        try {
            bitmap = createBitmap(bitmapWidth, bitmapHeight, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(background)

            val device = AndroidDrawDevice(bitmap, ibox.x0, ibox.y0)
            try {
                page.run(device, ctm, null)
                device.close()
            } finally {
                runCatching { device.destroy() }
            }

            bitmapCache.put(key, bitmap)
            return RenderedPage(bitmap, bounds)
        } catch (_: Throwable) {
            bitmap?.recycle()
            return null
        } finally {
            runCatching { page.destroy() }
        }
    }

    /**
     * Selects every text block on [index], in reading order.
     *
     * MuPDF's selection rectangle (`highlight`) is limited to the text flow it
     * starts in, so it can miss a second column or a detached block. Walking the
     * structured text's blocks includes all of them; each line contributes one
     * highlight quad.
     */
    fun selectAll(index: Int): TextSelection? = synchronized(this) {
        val text = structuredText(index) ?: return null

        return runCatching {
            val quads = ArrayList<SelectionQuad>()
            val copy = readTextBlocks(text, quads)
            if (quads.isEmpty()) null else TextSelection(quads, copy.trim())
        }.getOrNull()
    }

    /**
     * Extracts the text of [index] in reading order without building highlight
     * quads. Copy all only needs the characters, so this avoids one quad per
     * line on every page of the document.
     */
    fun pageText(index: Int): String? = synchronized(this) {
        val text = structuredText(index) ?: return null

        return runCatching {
            readTextBlocks(text, quads = null).trim()
        }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    private fun readTextBlocks(
        text: StructuredText,
        quads: MutableList<SelectionQuad>?,
    ): String {
        val blocks = text.blocks ?: return ""
        val copy = StringBuilder()

        for (block in blocks) {
            for (line in block.lines) {
                // MuPDF already computes the line box. Per-character quads
                // can be infinite for synthetic glyphs (for example the
                // newline at the end of a line), which would turn the
                // highlight into a page-sized rectangle.
                val bbox = line.bbox
                if (quads != null && bbox != null && !bbox.isEmpty && bbox.isValid) {
                    quads.add(bbox.toSelectionQuad())
                }
                for (ch in line.chars) {
                    if (Character.isValidCodePoint(ch.c)) copy.appendCodePoint(ch.c)
                }
                copy.append('\n')
            }
            copy.append('\n')
        }

        return copy.toString()
    }

    fun info(facts: FileFacts? = null): DocumentInfo = synchronized(this) {
        val format = meta(Document.META_FORMAT)
        // MuPDF reports "none" as the encryption method for unencrypted files.
        val encryption = meta(Document.META_ENCRYPTION)
            ?.takeUnless { it.equals("none", ignoreCase = true) }
        val pageCount = runCatching { document.countPages() }.getOrDefault(0)
        val kind = kindOf(format, file.name)
        val pdfMetadata = if (kind == DocumentFormats.PDF_KIND) PdfMetadata.read(document) else null
        val isImage = kind != DocumentFormats.PDF_KIND &&
                (DocumentFormats.isImageName(file.name) || DocumentFormats.isImageKind(kind))
        // Prefer the fields the caller read on Dispatchers.IO. The inline read
        // is only the fallback for a caller that did not prepare facts, or for
        // an extensionless image the file name could not predict.
        val imageFields = when {
            facts?.imageFields != null -> facts.imageFields
            isImage -> ImageMetadata.read(file, iccProfileLabel)
            else -> emptyList()
        }

        DocumentInfo(
            fileName = displayName,
            sizeBytes = facts?.sizeBytes ?: file.length(),
            pageCount = pageCount,
            kind = kind,
            format = format,
            encrypted = needsPasswordToOpen || encryption != null,
            encryption = encryption,
            title = meta(Document.META_INFO_TITLE),
            author = meta(Document.META_INFO_AUTHOR),
            subject = meta(Document.META_INFO_SUBJECT),
            keywords = meta(Document.META_INFO_KEYWORDS),
            creator = meta(Document.META_INFO_CREATOR),
            producer = meta(Document.META_INFO_PRODUCER),
            created = DocumentDates.normalise(meta(Document.META_INFO_CREATIONDATE)),
            modified = DocumentDates.normalise(meta(Document.META_INFO_MODIFICATIONDATE)),
            fileModified = facts?.modified ?: file.lastModified().takeIf { it > 0L },
            fileCreated = facts?.created ?: FileTimes.created(file),
            pdfInfo = pdfMetadata?.info ?: emptyMap(),
            pdfXmp = pdfMetadata?.xmp ?: emptyMap(),
            extraFields = imageFields,
        )
    }

    /** Drops rendered pages, keeping the document and its text cache alive. */
    fun evictRenderedPages() = synchronized(this) {
        bitmapCache.evictAll()
    }

    override fun close() {
        synchronized(this) {
            if (closed) return
            closed = true
            clearCaches()
            runCatching { document.destroy() }
            temporaryFile?.delete()
        }
    }

    private fun structuredText(index: Int): StructuredText? {
        if (closed) return null
        textCache.get(index)?.let { return it }

        val page = runCatching { document.loadPage(index) }.getOrNull() ?: return null
        try {
            val text = runCatching {
                page.toStructuredText("preserve-whitespace")
            }.getOrNull() ?: return null
            textCache.put(index, text)
            return text
        } finally {
            runCatching { page.destroy() }
        }
    }

    private fun clearCaches() {
        bitmapCache.evictAll()
        textCache.evictAll()
        pageBounds.clear()
    }

    private fun meta(key: String): String? = runCatching { document.getMetaData(key) }
        .getOrNull()
        ?.trim()
        ?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }

    companion object {
        /** Height reserved above and below the content for optional labels. */
        private const val LABEL_BAND_PT = 18f

        /** Distance from the page edge to a label. */
        private const val LABEL_SIDE_PAD_PT = 12f

        private const val LABEL_FONT_PT = 9f
        private const val TITLE_FONT_PT = 11f

        /** Width of a date or page-size label, as a share of the page. */
        private const val LABEL_SIDE_FRACTION = 0.24f
        private const val LABEL_SIDE_MIN_PT = 96f
        private const val LABEL_SIDE_MAX_FRACTION = 0.4f

        /** Gap between a side label and a centred title. */
        private const val LABEL_GAP_PT = 6f

        /** CSS line box used by [drawLabel]'s one-line story. */
        private const val LABEL_LINE_HEIGHT = 1.2f

        /** Removes the HTML body margin that breaks a one-line story band. */
        private const val LABEL_CSS = "body { margin: 0; padding: 0; }"

        /**
         * Rewrite options used by reorder, rotate and metadata writes.
         *
         * Kept as a member so existing callers can pass
         * `MuPdfDocument.PDF_REWRITE_OPTIONS`; the value itself is defined in
         * [MuPdfConfig].
         */
        const val PDF_REWRITE_OPTIONS = MuPdfConfig.PDF_REWRITE_OPTIONS

        /**
         * Saves a reordered, rotated or resized copy of [source] into
         * [destination].
         *
         * [pageIndices] are zero-based source page numbers. They are passed to
         * MuPDF in exactly the order given, so the reader can duplicate or
         * reorder pages. The rewrite always decrypts the result when written.
         *
         * [rotatePages] are zero-based source pages to turn upside down before
         * saving. They are applied before [pageIndices] is rearranged.
         *
         * [resizePages] are zero-based pages whose MediaBox and CropBox become
         * [pageWidthPt] x [pageHeightPt]. The page content is not scaled; it
         * keeps its position in page space, so a larger box adds space and a
         * smaller one hides whatever falls outside it.
         *
         * Must be called on [MuPdf.dispatcher].
         */
        fun savePdfCopy(
            source: File,
            password: String?,
            destination: File,
            pageIndices: IntArray?,
            rotatePages: IntArray? = null,
            options: String,
            metadata: Map<String, String>? = null,
            metadataUpdate: PdfMetadata.Update? = null,
            resizePages: IntArray? = null,
            pageWidthPt: Float = 0f,
            pageHeightPt: Float = 0f,
        ): Boolean {
            Context.init()

            val temp = File(destination.parentFile, "${destination.name}.part")
            var document: Document? = null
            var pdf: PDFDocument? = null

            return try {
                temp.delete()

                document = Document.openDocument(source.absolutePath)
                if (document.needsPassword() &&
                    !document.authenticatePassword(password.orEmpty())
                ) {
                    return false
                }

                pdf = document.asPDF() ?: return false
                val pageCount = pdf.countPages()

                if (rotatePages != null && rotatePages.isNotEmpty()) {
                    if (rotatePages.any { it < 0 || it >= pageCount }) return false
                    // A page can appear twice in a reorder request; rotating it
                    // twice would be a no-op, so only touch each index once.
                    for (index in rotatePages.toSortedSet()) {
                        val page = runCatching { pdf.loadPage(index) }.getOrNull()
                            ?: return false
                        try {
                            val pdfPage = page as? PDFPage ?: return false
                            val objectHandle = pdfPage.getObject()
                            val current = runCatching {
                                val value = objectHandle.getInheritable("Rotate")
                                if (value != null && value.isInteger) value.asInteger() else 0
                            }.getOrDefault(0)
                            val rotated = ((current + 180) % 360 + 360) % 360
                            objectHandle.put("Rotate", rotated)
                            pdfPage.update()
                        } finally {
                            runCatching { page.destroy() }
                        }
                    }
                }

                if (resizePages != null) {
                    if (resizePages.isEmpty()) return false
                    if (pageWidthPt <= 0f || pageHeightPt <= 0f) return false
                    if (resizePages.any { it < 0 || it >= pageCount }) return false
                    for (index in resizePages.toSortedSet()) {
                        val page = runCatching { pdf.loadPage(index) }.getOrNull()
                            ?: return false
                        try {
                            val pdfPage = page as? PDFPage ?: return false
                            val box = Rect(0f, 0f, pageWidthPt, pageHeightPt)
                            pdfPage.setPageBox(Page.MEDIA_BOX, box)
                            pdfPage.setPageBox(Page.CROP_BOX, Rect(box))
                            pdfPage.update()
                        } finally {
                            runCatching { page.destroy() }
                        }
                    }
                }

                if (pageIndices != null) {
                    if (pageIndices.isEmpty()) return false
                    if (pageIndices.any { it < 0 || it >= pageCount }) return false
                    pdf.rearrangePages(pageIndices)
                }

                if (metadata != null) {
                    metadata.forEach { (key, value) -> pdf.setMetaData(key, value) }
                }
                if (metadataUpdate != null && !PdfMetadata.apply(pdf, metadataUpdate)) {
                    return false
                }

                pdf.save(temp.absolutePath, options)
                if (temp.length() <= 0L) return false

                if (destination.exists() && !destination.delete()) return false
                if (!temp.renameTo(destination)) {
                    temp.copyTo(destination, overwrite = true)
                    temp.delete()
                }

                destination.length() > 0L
            } catch (_: Throwable) {
                false
            } finally {
                runCatching { pdf?.destroy() }
                runCatching { document?.destroy() }
                runCatching { temp.delete() }
            }
        }

        /**
         * Reads the file-system half of [DocumentInfo] — size, timestamps and,
         * for an image name, the embedded metadata — so a caller can do it on
         * `Dispatchers.IO` instead of the serialized engine thread and pass the
         * result to [info].
         */
        fun readFileFacts(
            file: File,
            iccProfileLabel: (Int) -> String = { "ICC profile ($it bytes)" },
        ): FileFacts = FileFacts(
            sizeBytes = file.length(),
            modified = file.lastModified().takeIf { it > 0L },
            created = FileTimes.created(file),
            imageFields = if (DocumentFormats.isImageName(file.name)) {
                ImageMetadata.read(file, iccProfileLabel)
            } else {
                null
            },
        )

        /**
         * Copies [file] next to itself with the canonical [suffix]. The copy is
         * byte-for-byte identical: no byte-order mark is added, so the bytes
         * MuPDF reads match the source file exactly.
         */
        private fun copyWithSuffix(file: File, suffix: String): File {
            val temp = File(file.parentFile, ".${java.util.UUID.randomUUID()}.$suffix")
            return try {
                file.copyTo(temp, overwrite = true)
                temp
            } catch (t: Throwable) {
                runCatching { temp.delete() }
                throw t
            }
        }

        /**
         * Returns the alias copy MuPDF needs for [file], or null when the file's
         * own extension is already understood.
         *
         * Copying a file is disk work, so a caller can run this on
         * `Dispatchers.IO` before taking the serialized engine thread and pass
         * the result to [open]. The caller owns the copy until [open] takes it
         * over; delete it if the open never happens.
         */
        fun prepareCopy(file: File, mimeType: String? = null): File? {
            val knownMime = DocumentFormats.mimeTypeForName(file.name)
            val mimeSuffix = if (knownMime == null) {
                DocumentFormats.muPdfSuffixForMime(mimeType)
            } else {
                null
            }
            val alias = DocumentFormats.muPdfAliasForName(file.name) ?: mimeSuffix
            return alias?.let { copyWithSuffix(file, it) }
        }

        /**
         * Opens [file] with MuPDF. If the document needs a password, [password]
         * must be the user's password; otherwise the appropriate typed
         * exception is thrown.
         *
         * [preparedCopy] is the result of [prepareCopy] when the caller already
         * made the alias copy on a background thread; [open] takes ownership of
         * it. Leaving it null copies inline, which is only appropriate when the
         * disk work is acceptable on the calling thread.
         */
        fun open(
            file: File,
            displayName: String,
            password: String?,
            mimeType: String? = null,
            iccProfileLabel: (Int) -> String = { "ICC profile ($it bytes)" },
            preparedCopy: File? = null,
        ): MuPdfDocument {
            // Touching Context first makes the native library load once, before
            // any document object is created.
            Context.init()

            // MuPDF picks its handler from the file extension. It does not
            // know `.nfo`, the longer Markdown suffixes, or source and
            // configuration formats such as `.json`, `.yaml` or `.cpp`. Its
            // magic-string overload is unusable in MuPDF 1.28.5 (the native
            // method reads the magic as an Archive and aborts), so give those
            // files a temporary copy with the canonical suffix. When the name
            // has no useful extension, a provider MIME type can supply one.
            val knownMime = DocumentFormats.mimeTypeForName(file.name)
            var temporaryFile = preparedCopy ?: prepareCopy(file, mimeType)

            val document = try {
                Document.openDocument((temporaryFile ?: file).absolutePath)
            } catch (first: Throwable) {
                // A truly unknown suffix may still be a text file. Retry it as
                // `.txt` only after MuPDF failed, and only when the bytes look
                // textual (a corrupt PDF or an image must not become raw text).
                if (temporaryFile == null &&
                    knownMime == null &&
                    DocumentFormats.looksLikeText(file)
                ) {
                    val temp = copyWithSuffix(file, "txt")
                    try {
                        val retried = Document.openDocument(temp.absolutePath)
                        temporaryFile = temp
                        retried
                    } catch (second: Throwable) {
                        runCatching { temp.delete() }
                        first.addSuppressed(second)
                        throw first
                    }
                } else {
                    runCatching { temporaryFile?.delete() }
                    throw first
                }
            }

            var needsPassword = false
            try {
                needsPassword = document.needsPassword()
                if (needsPassword) {
                    // Some documents are encrypted with an empty user password
                    // (permissions-only encryption). Try that before prompting.
                    val accepted = document.authenticatePassword(password.orEmpty())
                    if (!accepted) {
                        if (password == null) throw DocumentPasswordRequiredException()
                        throw DocumentWrongPasswordException()
                    }
                }
            } catch (t: Throwable) {
                runCatching { document.destroy() }
                runCatching { temporaryFile?.delete() }
                throw t
            }

            return MuPdfDocument(
                file,
                displayName,
                document,
                needsPassword,
                temporaryFile,
                iccProfileLabel,
            )
        }

        private fun bitmapCacheBytes(): Int {
            val heap = Runtime.getRuntime().maxMemory()
            return (heap / MuPdfConfig.CACHE_HEAP_DIVISOR)
                .coerceIn(MuPdfConfig.CACHE_MIN_BYTES, MuPdfConfig.CACHE_MAX_BYTES)
                .toInt()
        }

        private fun kindOf(format: String?, fileName: String): String {
            val value = format?.uppercase().orEmpty()
            return when {
                value.startsWith(DocumentFormats.PDF_KIND) -> DocumentFormats.PDF_KIND
                value.contains(DocumentFormats.EPUB_KIND) -> DocumentFormats.EPUB_KIND
                value.contains(DocumentFormats.XPS_KIND) -> DocumentFormats.XPS_KIND
                value.contains(DocumentFormats.CBZ_KIND) || value.contains("COMIC") ->
                    DocumentFormats.CBZ_KIND

                format != null -> format.substringBefore(' ').uppercase()
                else -> DocumentFormats.extensionOf(fileName)?.uppercase()
                    ?: DocumentFormats.DOCUMENT_KIND
            }
        }

        private fun Rect.toSelectionQuad() = SelectionQuad(
            ulX = x0,
            ulY = y0,
            urX = x1,
            urY = y0,
            llX = x0,
            llY = y1,
            lrX = x1,
            lrY = y1,
        )
    }
}
