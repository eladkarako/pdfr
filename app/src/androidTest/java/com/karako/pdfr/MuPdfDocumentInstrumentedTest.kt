package com.karako.pdfr

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.artifex.mupdf.fitz.Context
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.PDFPage
import com.karako.pdfr.data.DocumentMetadataDraft
import com.karako.pdfr.data.DocumentPasswordRequiredException
import com.karako.pdfr.data.DocumentWrongPasswordException
import com.karako.pdfr.data.MuPdf
import com.karako.pdfr.data.MuPdfDocument
import com.karako.pdfr.data.NormalizeOptions
import com.karako.pdfr.data.PdfFit
import com.karako.pdfr.data.PdfLabelSide
import com.karako.pdfr.data.PdfMetadata
import com.karako.pdfr.data.PdfWriteOptions
import com.karako.pdfr.data.Qpdf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Exercises the real native MuPDF library on the device: opening, layout,
 * rendering, text selection, and the reorder/rotate/normalize rewrites.
 *
 * All MuPDF work is dispatched to [MuPdf.dispatcher], exactly like the app.
 */
@RunWith(AndroidJUnit4::class)
class MuPdfDocumentInstrumentedTest {

    private lateinit var dir: File

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        dir = File(context.cacheDir, "pdfr-tests-${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun <T> onMuPdf(block: () -> T): T = runBlocking(MuPdf.dispatcher) { block() }

    private fun pdf(name: String, pages: Int): File {
        val file = File(dir, name)
        TestPdfWriter.write(file, (1..pages).map { "Fixture page $it" })
        return file
    }

    private fun open(file: File, password: String? = null): MuPdfDocument =
        onMuPdf { MuPdfDocument.open(file, file.name, password) }

    private fun close(doc: MuPdfDocument) {
        onMuPdf { doc.close() }
    }

    private fun textOf(doc: MuPdfDocument, page: Int): String =
        onMuPdf { doc.selectAll(page)?.text.orEmpty() }

    @Test
    fun opensPdfAndReportsInfo() {
        val file = pdf("basic.pdf", 3)
        val doc = open(file)
        try {
            assertEquals(3, onMuPdf { doc.countPages() })

            val info = onMuPdf { doc.info() }
            assertTrue(info.isPdf)
            assertEquals("PDF", info.kind)
            assertEquals(file.name, info.fileName)
            assertFalse(info.encrypted)
            assertFalse(doc.isReflowable)

            val bounds = onMuPdf { doc.pageBounds(0) }
            assertNotNull(bounds)
            assertTrue(bounds!!.width > 0f)
            assertTrue(bounds.height > 0f)
        } finally {
            close(doc)
        }
    }

    @Test
    fun rendersPageAtRequestedWidth() {
        val doc = open(pdf("render.pdf", 1))
        try {
            val rendered = onMuPdf { doc.renderPage(0, 400) }
            assertNotNull(rendered)
            assertTrue(rendered!!.bitmap.width in 1..400)
            assertTrue(rendered.bitmap.height > 0)
            assertFalse(rendered.bitmap.isRecycled)
        } finally {
            close(doc)
        }
    }

    @Test
    fun rendersFixedLayoutPageProportionallyAtZoom() {
        val doc = open(pdf("render-zoom.pdf", 1))
        try {
            val normal = onMuPdf { doc.renderPage(0, 400) }
            val zoomed = onMuPdf { doc.renderPage(0, 800) }
            assertNotNull(normal)
            assertNotNull(zoomed)

            val normalWidth = normal!!.bitmap.width
            val zoomedWidth = zoomed!!.bitmap.width
            // A fixed-layout page is rasterised at the requested zoom, so the
            // wider request produces a proportionally larger bitmap.
            assertEquals(2.0, zoomedWidth.toDouble() / normalWidth, 0.05)
            assertEquals(
                2.0,
                zoomed.bitmap.height.toDouble() / normal.bitmap.height,
                0.05,
            )
        } finally {
            close(doc)
        }
    }

    @Test
    fun reflowAtHigherZoomRepaginatesWithoutLosingText() {
        val file = File(dir, "zoom-notes.txt").apply {
            writeText(
                (1..120).joinToString("\n\n") {
                    "Paragraph $it: the quick brown fox jumps over the lazy dog " +
                            "while a second sentence makes the line wrap more than once."
                },
            )
        }

        val doc = open(file)
        try {
            assertTrue(doc.isReflowable)

            // 100%: the reader lays the page out at the full viewport width
            // and height. 200% halves both values, which is what a narrow
            // reflow does; more text then has to move to further pages.
            assertTrue(onMuPdf { doc.layout(400f, 800f, 11f) })
            val normalPages = onMuPdf { doc.countPages() }
            assertTrue(normalPages >= 1)
            assertTrue(textOf(doc, 0).contains("Paragraph 1"))

            assertTrue(onMuPdf { doc.layout(200f, 400f, 11f) })
            val zoomedPages = onMuPdf { doc.countPages() }
            assertTrue(
                "zoomed layout had $zoomedPages pages, normal had $normalPages",
                zoomedPages > normalPages,
            )
            assertTrue(textOf(doc, 0).contains("Paragraph 1"))
            val tail = buildString {
                if (zoomedPages >= 2) append(textOf(doc, zoomedPages - 2))
                append(textOf(doc, zoomedPages - 1))
            }
            assertTrue(
                "last paragraph missing after zoom reflow: '${tail.takeLast(300)}'",
                tail.contains("Paragraph 120"),
            )

            val rendered = onMuPdf { doc.renderPage(0, 200) }
            assertNotNull(rendered)
            assertTrue(rendered!!.bitmap.width > 0)
        } finally {
            close(doc)
        }
    }

    @Test
    fun selectsAllTextOnAPage() {
        val doc = open(pdf("select.pdf", 1))
        try {
            val selection = onMuPdf { doc.selectAll(0) }
            assertNotNull(selection)
            assertTrue(selection!!.text.contains("Fixture page 1"))
            assertTrue(selection.quads.isNotEmpty())
        } finally {
            close(doc)
        }
    }

    @Test
    fun pageTextMatchesSelectAllWithoutQuads() {
        val doc = open(pdf("copy-all.pdf", 3))
        try {
            for (index in 0 until 3) {
                val text = onMuPdf { doc.pageText(index) }
                assertNotNull(text)
                // Copy all only needs the characters, so the text must be the
                // same the selection menu would produce.
                assertEquals(textOf(doc, index), text)
                assertTrue(text!!.contains("Fixture page ${index + 1}"))
            }
        } finally {
            close(doc)
        }
    }

    @Test
    fun reorderKeepsRequestedOrderAndDuplicates() {
        val source = pdf("reorder-source.pdf", 4)
        val target = File(dir, "reordered.pdf")

        assertTrue(
            onMuPdf {
                MuPdfDocument.savePdfCopy(
                    source = source,
                    password = null,
                    destination = target,
                    pageIndices = intArrayOf(2, 0, 0, 3),
                    options = MuPdfDocument.PDF_REWRITE_OPTIONS,
                )
            },
        )

        val doc = open(target)
        try {
            assertEquals(4, onMuPdf { doc.countPages() })
            listOf(3, 1, 1, 4).forEachIndexed { index, expected ->
                val text = textOf(doc, index)
                assertTrue(
                    "page $index should contain 'Fixture page $expected' but was: $text",
                    text.contains("Fixture page $expected"),
                )
            }
        } finally {
            close(doc)
        }
    }

    @Test
    fun rewriteKeepsAllPages() {
        val source = pdf("rewrite-source.pdf", 5)
        val target = File(dir, "rewrite.pdf")

        assertTrue(
            onMuPdf {
                MuPdfDocument.savePdfCopy(
                    source = source,
                    password = null,
                    destination = target,
                    pageIndices = null,
                    options = MuPdfDocument.PDF_REWRITE_OPTIONS,
                )
            },
        )
        assertTrue(target.length() > 0L)

        val doc = open(target)
        try {
            assertEquals(5, onMuPdf { doc.countPages() })
            assertTrue(textOf(doc, 4).contains("Fixture page 5"))
        } finally {
            close(doc)
        }
    }

    @Test
    fun metadataRewriteUpdatesAndRemovesValues() {
        val source = pdf("metadata-source.pdf", 1)
        val edited = File(dir, "metadata-edited.pdf")

        assertTrue(
            onMuPdf {
                MuPdfDocument.savePdfCopy(
                    source = source,
                    password = null,
                    destination = edited,
                    pageIndices = null,
                    options = MuPdfDocument.PDF_REWRITE_OPTIONS,
                    metadata = mapOf(
                        Document.META_INFO_TITLE to "Edited title",
                        Document.META_INFO_AUTHOR to "Edited author",
                        Document.META_INFO_CREATIONDATE to "D:20260102030405",
                    ),
                )
            },
        )

        val doc = open(edited)
        try {
            val info = onMuPdf { doc.info() }
            assertEquals("Edited title", info.title)
            assertEquals("Edited author", info.author)
            assertEquals("2026-01-02T03:04:05", info.created)
            assertNull(info.subject)
        } finally {
            close(doc)
        }

        // An empty value is how the editor removes a property. The title key
        // remains part of the rewrite map, but MuPDF must not keep the text.
        val cleared = File(dir, "metadata-cleared.pdf")
        assertTrue(
            onMuPdf {
                MuPdfDocument.savePdfCopy(
                    source = edited,
                    password = null,
                    destination = cleared,
                    pageIndices = null,
                    options = MuPdfDocument.PDF_REWRITE_OPTIONS,
                    metadata = mapOf(Document.META_INFO_TITLE to ""),
                )
            },
        )

        val clearedDoc = open(cleared)
        try {
            val info = onMuPdf { clearedDoc.info() }
            assertNull(info.title)
            assertEquals("Edited author", info.author)
        } finally {
            close(clearedDoc)
        }
    }

    @Test
    fun pdfMetadataReadsAndWritesInfoAndXmp() {
        val source = pdf("metadata-xmp-source.pdf", 1)
        val edited = File(dir, "metadata-xmp-edited.pdf")

        assertTrue(
            onMuPdf {
                MuPdfDocument.savePdfCopy(
                    source = source,
                    password = null,
                    destination = edited,
                    pageIndices = null,
                    options = MuPdfDocument.PDF_REWRITE_OPTIONS,
                    metadataUpdate = PdfMetadata.Update(
                        info = mapOf(
                            "Title" to "Info title",
                            "Company" to "ACME",
                            "CreationDate" to "D:20260102030405",
                        ),
                        xmp = mapOf(
                            "dc:title" to "XMP title",
                            "xmp:Label" to "Green",
                            "xmp:CreateDate" to "2026-01-02T03:04:05",
                        ),
                    ),
                )
            },
        )

        val doc = open(edited)
        try {
            val info = onMuPdf { doc.info() }
            assertEquals("Info title", info.title)
            assertEquals("ACME", info.pdfInfo["Company"])
            assertEquals("Green", info.pdfXmp["xmp:Label"])
            assertEquals("2026-01-02T03:04:05", info.pdfInfo["CreationDate"])
            assertEquals("2026-01-02T03:04:05", info.created)

            val draft = DocumentMetadataDraft.from(info)
            assertEquals(
                "ACME",
                draft.fields.first { it.key == "info:Company" }.value,
            )
            assertEquals(
                "Green",
                draft.fields.first { it.key == "xmp:xmp:Label" }.value,
            )
        } finally {
            close(doc)
        }

        // Clearing the slots must delete the entries, including the XMP
        // property and the custom Info key.
        val cleared = File(dir, "metadata-xmp-cleared.pdf")
        assertTrue(
            onMuPdf {
                MuPdfDocument.savePdfCopy(
                    source = edited,
                    password = null,
                    destination = cleared,
                    pageIndices = null,
                    options = MuPdfDocument.PDF_REWRITE_OPTIONS,
                    metadataUpdate = PdfMetadata.Update(
                        info = mapOf("Title" to null, "Company" to null),
                        xmp = mapOf("dc:title" to null, "xmp:Label" to null),
                    ),
                )
            },
        )

        val clearedDoc = open(cleared)
        try {
            val info = onMuPdf { clearedDoc.info() }
            assertNull(info.title)
            assertNull(info.pdfInfo["Company"])
            assertNull(info.pdfXmp["xmp:Label"])
        } finally {
            close(clearedDoc)
        }
    }

    @Test
    fun rotate180TurnsOnlyListedPages() {
        val source = pdf("rotate-source.pdf", 4)
        val target = File(dir, "rotated.pdf")

        assertTrue(
            onMuPdf {
                MuPdfDocument.savePdfCopy(
                    source = source,
                    password = null,
                    destination = target,
                    pageIndices = null,
                    rotatePages = intArrayOf(0, 2),
                    options = MuPdfDocument.PDF_REWRITE_OPTIONS,
                )
            },
        )

        assertEquals(180, rotationOf(target, 0))
        assertEquals(0, rotationOf(target, 1))
        assertEquals(180, rotationOf(target, 2))
        assertEquals(0, rotationOf(target, 3))
    }

    @Test
    fun qpdfNormalizeCanLinearizeAndTagPdfA() {
        val source = pdf("normalize-source.pdf", 3)
        val target = File(dir, "normalized.pdf")

        assertTrue(Qpdf.isAvailable())
        val error = runBlocking(Qpdf.dispatcher) {
            Qpdf.normalize(
                source = source,
                destination = target,
                password = null,
                options = NormalizeOptions(
                    linearize = true,
                    pdfA = true,
                ),
            )
        }
        assertNull(error)
        assertTrue(target.length() > 0L)

        // qpdf's linearized layout starts with a dictionary containing
        // /Linearized near the top of the file.
        val header = String(target.readBytes(), Charsets.ISO_8859_1)
        assertTrue(header.take(8192).contains("/Linearized"))
        assertTrue(header.contains("/GTS_PDFA1"))
        assertTrue(header.contains("pdfaid:part"))

        val doc = open(target)
        try {
            assertEquals(3, onMuPdf { doc.countPages() })
            assertTrue(textOf(doc, 2).contains("Fixture page 3"))
        } finally {
            close(doc)
        }
    }

    @Test
    fun qpdfFixesPdf() {
        val source = pdf("fix-source.pdf", 3)
        val target = File(dir, "fixed.pdf")

        assertTrue(Qpdf.isAvailable())
        val error = runBlocking(Qpdf.dispatcher) {
            Qpdf.fix(source, target, null)
        }
        assertNull(error)
        assertTrue(target.length() > 0L)

        // The repair cycle ends with a normal rewrite, so no QDF markers are
        // left in the output.
        val header = String(target.readBytes(), Charsets.ISO_8859_1)
        assertFalse(header.contains("%QDF"))

        val doc = open(target)
        try {
            assertEquals(3, onMuPdf { doc.countPages() })
            assertTrue(textOf(doc, 2).contains("Fixture page 3"))
        } finally {
            close(doc)
        }
    }

    @Test
    fun rejectsOutOfRangeReorderPages() {
        val source = pdf("bad-reorder.pdf", 3)
        val target = File(dir, "bad-reorder-out.pdf")

        assertFalse(
            onMuPdf {
                MuPdfDocument.savePdfCopy(
                    source = source,
                    password = null,
                    destination = target,
                    pageIndices = intArrayOf(0, 3),
                    options = MuPdfDocument.PDF_REWRITE_OPTIONS,
                )
            },
        )
        assertFalse(target.exists())
    }

    @Test
    fun encryptedPdfRequiresTheRightPassword() {
        val plain = pdf("plain-to-encrypt.pdf", 2)
        val encrypted = File(dir, "encrypted.pdf")

        assertTrue(onMuPdf { encryptWithMuPdf(plain, encrypted, PASSWORD) })

        assertThrows(DocumentPasswordRequiredException::class.java) {
            open(encrypted)
        }
        assertThrows(DocumentWrongPasswordException::class.java) {
            open(encrypted, "not-the-password")
        }

        val doc = open(encrypted, PASSWORD)
        try {
            assertEquals(2, onMuPdf { doc.countPages() })
            assertTrue(onMuPdf { doc.info().encrypted })
        } finally {
            close(doc)
        }
    }

    @Test
    fun rewriteOfEncryptedPdfIsUnencrypted() {
        val plain = pdf("plain-rewrite.pdf", 3)
        val encrypted = File(dir, "encrypted-source.pdf")
        val rewritten = File(dir, "rewritten.pdf")

        assertTrue(onMuPdf { encryptWithMuPdf(plain, encrypted, PASSWORD) })
        assertTrue(
            onMuPdf {
                MuPdfDocument.savePdfCopy(
                    source = encrypted,
                    password = PASSWORD,
                    destination = rewritten,
                    pageIndices = intArrayOf(1),
                    options = MuPdfDocument.PDF_REWRITE_OPTIONS,
                )
            },
        )

        // No password: a successful open proves the rewrite removed encryption.
        val doc = open(rewritten)
        try {
            assertEquals(1, onMuPdf { doc.countPages() })
            assertFalse(onMuPdf { doc.info().encrypted })
            assertTrue(textOf(doc, 0).contains("Fixture page 2"))
        } finally {
            close(doc)
        }
    }

    @Test
    fun plainTextReflowsAndTogglesMonospace() {
        val file = File(dir, "notes.txt").apply {
            writeText(
                """
                PDFr plain text fixture
                =======================

                The quick brown fox jumps over the lazy dog.
                Pack my box with five dozen liquor jugs.

                A second paragraph with enough words to wrap across a line.
                """.trimIndent(),
            )
        }

        val doc = open(file)
        try {
            assertTrue(doc.isReflowable)
            assertTrue(doc.isPlainText)
            assertTrue(onMuPdf { doc.layout(400f, 800f, 11f) })
            assertTrue(onMuPdf { doc.countPages() } >= 1)

            val rendered = onMuPdf { doc.renderPage(0, 400) }
            assertNotNull(rendered)
            assertTrue(rendered!!.bitmap.width > 0)

            // Turning the override off switches <pre> to a proportional font.
            assertTrue(onMuPdf { doc.applyMonospace(false) })
            assertTrue(onMuPdf { doc.layout(400f, 800f, 11f) })
            assertTrue(textOf(doc, 0).contains("quick brown fox"))

            // And back on again.
            assertTrue(onMuPdf { doc.applyMonospace(true) })
            assertTrue(onMuPdf { doc.layout(400f, 800f, 11f) })
        } finally {
            close(doc)
        }
    }

    @Test
    fun saveAsPdfWritesReflowableTextAtTheRequestedPageSize() {
        val source = File(dir, "conversion-fixture.txt").apply {
            writeText(
                """
                PDF conversion fixture
                ======================

                The quick brown fox jumps over the lazy dog.
                Pack my box with five dozen liquor jugs.
                """.trimIndent(),
            )
        }
        val target = File(dir, "conversion-fixture.pdf")

        val doc = open(source)
        val pages = try {
            assertTrue(doc.isReflowable)
            assertTrue(onMuPdf { doc.layout(595f, 842f, 11f) })
            val count = onMuPdf { doc.countPages() }
            assertTrue(count >= 1)
            assertTrue(onMuPdf { doc.saveAsPdf(target) })
            count
        } finally {
            close(doc)
        }

        assertTrue(target.length() > 0L)
        val converted = open(target)
        try {
            assertTrue(onMuPdf { converted.info().isPdf })
            assertEquals(pages, onMuPdf { converted.countPages() })

            val bounds = onMuPdf { converted.pageBounds(0) }
            assertNotNull(bounds)
            assertEquals(595f, bounds!!.width, 1f)
            assertEquals(842f, bounds.height, 1f)
            assertTrue(textOf(converted, 0).contains("PDF conversion fixture"))
        } finally {
            close(converted)
        }
    }

    @Test
    fun nfoAndTextExtensionsArePlainText() {
        for (extension in listOf("nfo", "text", "txt", "log")) {
            val file = File(dir, "readme.$extension").apply {
                writeText("PDFr $extension fixture\n\nThe quick brown fox jumps over the lazy dog.\n")
            }
            val doc = open(file)
            try {
                assertTrue(".$extension should reflow", doc.isReflowable)
                assertTrue(".$extension should be plain text", doc.isPlainText)
                assertTrue(onMuPdf { doc.layout(400f, 800f, 11f) })
                assertTrue(textOf(doc, 0).contains("quick brown fox"))
            } finally {
                close(doc)
            }
        }
    }

    @Test
    fun sourceAndConfigFilesOpenAsPlainText() {
        val samples = mapOf(
            "cfg" to "key=value\nsecond=line",
            "ini" to "[section]\nkey=value",
            "yaml" to "key: value\nlist:\n  - one",
            "yml" to "key: value",
            "json" to "{\"key\":\"value\"}",
            "csv" to "name,value\nalpha,1",
            "tsv" to "name\tvalue\nalpha\t1",
            "c" to "int main(void) { return 0; }",
            "cpp" to "#include <iostream>\nint main() { return 0; }",
            "js" to "console.log('hello');",
            "sh" to "#!/bin/sh\necho hello",
            "xml" to "<root><item>value</item></root>",
            // No MuPDF handler and no known extension: the fallback has to
            // detect the bytes as text and retry through a .txt copy.
            "xyz" to "unknown suffix but still plain text",
        )

        for ((extension, body) in samples) {
            val file = File(dir, "sample.$extension").apply { writeText(body) }
            val doc = open(file)
            try {
                assertTrue(".$extension should reflow", doc.isReflowable)
                assertTrue(".$extension should be plain text", doc.isPlainText)
                assertTrue(".$extension layout failed", onMuPdf { doc.layout(400f, 800f, 11f) })
                val text = textOf(doc, 0)
                assertTrue(".$extension produced no text: '$text'", text.isNotBlank())
            } finally {
                close(doc)
            }
        }
    }

    @Test
    fun markdownOpensAndReflowsIncludingLongSuffixes() {
        // .markdown/.mdown/.mkd/.mkdn are not MuPDF extensions, so the reader
        // copies them to a temporary .md before opening.
        for (extension in listOf("md", "markdown", "mdown", "mkd", "mkdn")) {
            val file = File(dir, "guide.$extension").apply {
                writeText(
                    """
                    # PDFr Markdown fixture

                    A paragraph with **bold text** and a [link](https://mupdf.com/).

                    - first item
                    - second item with `inline code`
                    """.trimIndent(),
                )
            }
            val doc = open(file)
            try {
                assertTrue(".$extension should reflow", doc.isReflowable)
                assertTrue(onMuPdf { doc.layout(400f, 800f, 11f) })
                assertTrue(onMuPdf { doc.countPages() } >= 1)
                assertTrue(
                    ".$extension text was: ${textOf(doc, 0)}",
                    textOf(doc, 0).contains("PDFr Markdown fixture"),
                )
            } finally {
                close(doc)
            }
        }
    }

    @Test
    fun selectAllIncludesSeparateTextBlocks() {
        // TestPdfWriter puts the title and the footer in two independent text
        // blocks. A rectangle selection only walks the flow it starts in, so
        // this guards the native block walker used by "Select all".
        val file = pdf("blocks.pdf", 1)
        val doc = open(file)
        try {
            val selection = onMuPdf { doc.selectAll(0) }
            assertNotNull(selection)
            val text = selection!!.text
            assertTrue("selection text was: $text", text.contains("Fixture page 1"))
            assertTrue(
                "selection text was: $text",
                text.contains("PDFr generated fixture - page 1 of 1"),
            )
            assertTrue(
                "expected at least one quad per text block, got ${selection.quads.size}",
                selection.quads.size >= 2,
            )
        } finally {
            close(doc)
        }
    }

    @Test
    fun imageOpensAsSinglePageDocument() {
        val file = File(dir, "image.png")
        val bitmap = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.rgb(40, 110, 200))
            file.outputStream().use { out ->
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
            }
        } finally {
            bitmap.recycle()
        }

        val doc = open(file)
        try {
            assertEquals(1, onMuPdf { doc.countPages() })
            assertFalse(doc.isReflowable)
            val rendered = onMuPdf { doc.renderPage(0, 400) }
            assertNotNull(rendered)
            assertTrue(rendered!!.bitmap.width > 0)
        } finally {
            close(doc)
        }
    }

    @Test
    fun saveAsPdfWritesAnImageOnOnePage() {
        val source = File(dir, "convert-image.png")
        val bitmap = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.rgb(200, 90, 40))
            source.outputStream().use { out ->
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
            }
        } finally {
            bitmap.recycle()
        }

        val target = File(dir, "convert-image.pdf")
        val doc = open(source)
        try {
            assertEquals(1, onMuPdf { doc.countPages() })
            assertTrue(onMuPdf { doc.saveAsPdf(target) })
        } finally {
            close(doc)
        }

        assertTrue(target.length() > 0L)
        val converted = open(target)
        try {
            assertTrue(onMuPdf { converted.info().isPdf })
            assertEquals(1, onMuPdf { converted.countPages() })
            val bounds = onMuPdf { converted.pageBounds(0) }
            assertNotNull(bounds)
            assertTrue(bounds!!.width > 0f)
            assertTrue(bounds.height > 0f)
        } finally {
            close(converted)
        }
    }

    @Test
    fun savePdfCopyResizesOnlyTheRequestedPages() {
        val source = pdf("resize-source.pdf", 2)
        val target = File(dir, "resize-target.pdf")

        val saved = onMuPdf {
            MuPdfDocument.savePdfCopy(
                source = source,
                password = null,
                destination = target,
                pageIndices = null,
                options = MuPdfDocument.PDF_REWRITE_OPTIONS,
                resizePages = intArrayOf(0),
                pageWidthPt = 595f,
                pageHeightPt = 842f,
            )
        }
        assertTrue(saved)
        assertTrue(target.length() > 0L)

        val resized = open(target)
        try {
            assertEquals(2, onMuPdf { resized.countPages() })

            val first = onMuPdf { resized.pageBounds(0) }
            assertNotNull(first)
            assertEquals(595f, first!!.width, 1f)
            assertEquals(842f, first.height, 1f)

            // Only page 1 was listed, so page 2 keeps the fixture's Letter box.
            val second = onMuPdf { resized.pageBounds(1) }
            assertNotNull(second)
            assertEquals(612f, second!!.width, 1f)
            assertEquals(792f, second.height, 1f)

            // Resizing changes the paper, not the content.
            assertTrue(textOf(resized, 0).contains("Fixture page 1"))
        } finally {
            close(resized)
        }
    }

    @Test
    fun saveAsPdfFitsImageIntoTheChosenPageSize() {
        val source = File(dir, "sized-image.png")
        val bitmap = Bitmap.createBitmap(48, 32, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.rgb(40, 120, 200))
            source.outputStream().use { out ->
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
            }
        } finally {
            bitmap.recycle()
        }

        val target = File(dir, "sized-image.pdf")
        val doc = open(source)
        try {
            assertTrue(onMuPdf { doc.saveAsPdf(target, 400f, 300f) })
        } finally {
            close(doc)
        }

        val converted = open(target)
        try {
            assertEquals(1, onMuPdf { converted.countPages() })
            val bounds = onMuPdf { converted.pageBounds(0) }
            assertNotNull(bounds)
            assertEquals(400f, bounds!!.width, 1f)
            assertEquals(300f, bounds.height, 1f)
        } finally {
            close(converted)
        }
    }

    @Test
    fun writePdfKeepsSourcePageSizesAndDrawsEveryLabel() {
        val source = pdf("write-keep-source.pdf", 2)
        val target = File(dir, "write-keep.pdf")

        val doc = open(source)
        try {
            assertTrue(
                onMuPdf {
                    doc.writePdf(
                        target,
                        PdfWriteOptions(
                            widthPt = 0f,
                            heightPt = 0f,
                            pages = intArrayOf(0, 1),
                            keepPageSize = true,
                            topTitle = "Top title",
                            bottomTitle = "Bottom title",
                            dateSide = PdfLabelSide.LEFT,
                            sizeSide = PdfLabelSide.RIGHT,
                        ),
                    )
                },
            )
        } finally {
            close(doc)
        }

        val converted = open(target)
        try {
            assertEquals(2, onMuPdf { converted.countPages() })
            val first = onMuPdf { converted.pageBounds(0) }
            assertNotNull(first)
            assertEquals(612f, first!!.width, 1f)
            assertEquals(792f, first.height, 1f)

            val text = textOf(converted, 0)
            assertTrue("content missing: $text", text.contains("Fixture page 1"))
            assertTrue("top title missing: $text", text.contains("Top title"))
            assertTrue("bottom title missing: $text", text.contains("Bottom title"))
            assertTrue(
                "date label missing: $text",
                Regex("""\d{4}-\d{2}-\d{2}""").containsMatchIn(text),
            )
            assertTrue("size label missing: $text", text.contains("LETTER"))
        } finally {
            close(converted)
        }
    }

    @Test
    fun writePdfTruncatesAnOverlongTitleInsideItsTopBand() {
        val source = pdf("long-title-source.pdf", 1)
        val target = File(dir, "long-title.pdf")
        val tail = "TAIL-MUST-NOT-APPEAR"
        val title = "A very long label " + "word ".repeat(200) + tail

        val doc = open(source)
        try {
            assertTrue(
                onMuPdf {
                    doc.writePdf(
                        target,
                        PdfWriteOptions(
                            widthPt = 0f,
                            heightPt = 0f,
                            pages = intArrayOf(0),
                            keepPageSize = true,
                            topTitle = title,
                        ),
                    )
                },
            )
        } finally {
            close(doc)
        }

        val converted = open(target)
        try {
            val selection = onMuPdf { converted.selectAll(0) }
            assertNotNull(selection)
            val text = selection!!.text
            assertTrue("the label was not drawn: $text", text.contains("A very long label"))
            assertFalse(
                "the overlong label was not truncated: $text",
                text.contains(tail),
            )

            // The title band is 18 pt tall at the top of the page. Content
            // starts well below it, so every quad near the top belongs to the
            // label. A wrapped second line would add another quad and its
            // bottom would cross the band.
            val band = 18f
            val labelQuads = selection.quads.filter { it.ulY < 40f }
            assertEquals(
                "the label wrapped onto a second line: $labelQuads",
                1,
                labelQuads.size,
            )
            val quad = labelQuads.single()
            val bottom = maxOf(quad.llY, quad.lrY)
            assertTrue(
                "the label drew past its band: $quad",
                bottom <= band + 0.5f,
            )
        } finally {
            close(converted)
        }
    }

    @Test
    fun writePdfWorksFromAnImage() {
        val image = File(dir, "write-image.png")
        val bitmap = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(20, 90, 200))
        image.outputStream().use { out ->
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
        }
        bitmap.recycle()
        val target = File(dir, "write-image.pdf")

        val doc = open(image)
        try {
            assertTrue(onMuPdf { doc.info().isImage })
            assertEquals(1, onMuPdf { doc.countPages() })
            val source = onMuPdf { doc.pageBounds(0) }
            assertNotNull(source)
            val sourceBounds = source!!
            assertTrue(
                onMuPdf {
                    doc.writePdf(
                        target,
                        PdfWriteOptions(
                            widthPt = sourceBounds.width,
                            heightPt = sourceBounds.height,
                            pages = intArrayOf(0),
                            fit = PdfFit.CONTAIN,
                        ),
                    )
                },
            )
        } finally {
            close(doc)
        }

        val converted = open(target)
        try {
            assertTrue(onMuPdf { converted.info().isPdf })
            assertEquals(1, onMuPdf { converted.countPages() })
            val rendered = onMuPdf { converted.renderPage(0, 120) }
            assertNotNull(rendered)
            val pixel = rendered!!.bitmap.getPixel(
                rendered.bitmap.width / 2,
                rendered.bitmap.height / 2,
            )
            assertEquals(20.0, Color.red(pixel).toDouble(), 8.0)
            assertEquals(90.0, Color.green(pixel).toDouble(), 8.0)
            assertEquals(200.0, Color.blue(pixel).toDouble(), 8.0)
        } finally {
            close(converted)
        }
    }

    @Test
    fun writePdfWorksFromPlainText() {
        val text = File(dir, "write-notes.txt").apply {
            writeText(
                "Convert me from plain text.\n\n" +
                        "The second paragraph proves the reflowed page was drawn " +
                        "into the new PDF.",
            )
        }
        val target = File(dir, "write-notes.pdf")

        val doc = open(text)
        try {
            assertTrue(doc.isReflowable)
            assertTrue(onMuPdf { doc.layout(400f, 800f, 11f) })
            val pages = onMuPdf { doc.countPages() }
            assertTrue(pages >= 1)
            val bounds = onMuPdf { doc.pageBounds(0) }
            assertNotNull(bounds)
            assertTrue(
                onMuPdf {
                    doc.writePdf(
                        target,
                        PdfWriteOptions(
                            widthPt = bounds!!.width,
                            heightPt = bounds.height,
                            pages = IntArray(pages) { it },
                            fit = PdfFit.CONTAIN,
                        ),
                    )
                },
            )
        } finally {
            close(doc)
        }

        val converted = open(target)
        try {
            assertTrue(onMuPdf { converted.info().isPdf })
            val text0 = textOf(converted, 0)
            assertTrue("plain text missing: $text0", text0.contains("Convert me from plain text."))
        } finally {
            close(converted)
        }
    }

    @Test
    fun writePdfUsesTheRequestedPageSizeAndPageOrder() {
        val source = pdf("write-resize-source.pdf", 3)
        val target = File(dir, "write-resize.pdf")

        val doc = open(source)
        try {
            assertTrue(
                onMuPdf {
                    doc.writePdf(
                        target,
                        PdfWriteOptions(
                            widthPt = 400f,
                            heightPt = 300f,
                            pages = intArrayOf(2, 0),
                            fit = PdfFit.CONTAIN,
                            marginTopPt = 12f,
                            marginBottomPt = 12f,
                            marginLeftPt = 12f,
                            marginRightPt = 12f,
                        ),
                    )
                },
            )
        } finally {
            close(doc)
        }

        val converted = open(target)
        try {
            assertEquals(2, onMuPdf { converted.countPages() })
            for (index in 0 until 2) {
                val bounds = onMuPdf { converted.pageBounds(index) }
                assertNotNull(bounds)
                assertEquals(400f, bounds!!.width, 1f)
                assertEquals(300f, bounds.height, 1f)
            }
            assertTrue(textOf(converted, 0).contains("Fixture page 3"))
            assertTrue(textOf(converted, 1).contains("Fixture page 1"))
        } finally {
            close(converted)
        }
    }

    @Test
    fun writePdfRefusesMarginsThatLeaveNoContent() {
        val source = pdf("write-bad-margins.pdf", 1)
        val target = File(dir, "write-bad-margins-out.pdf")

        val doc = open(source)
        try {
            assertFalse(
                onMuPdf {
                    doc.writePdf(
                        target,
                        PdfWriteOptions(
                            widthPt = 200f,
                            heightPt = 200f,
                            pages = intArrayOf(0),
                            marginLeftPt = 120f,
                            marginRightPt = 120f,
                        ),
                    )
                },
            )
        } finally {
            close(doc)
        }
        assertFalse(target.exists())
    }

    @Test
    fun monospaceToggleIsRejectedForPdf() {
        val doc = open(pdf("no-monospace.pdf", 1))
        try {
            assertFalse(doc.isPlainText)
            assertFalse(onMuPdf { doc.applyMonospace(false) })
        } finally {
            close(doc)
        }
    }

    /**
     * Reads the effective `/Rotate` value without going through
     * [MuPdfDocument], which intentionally keeps the reader API high level.
     */
    private fun rotationOf(file: File, index: Int): Int = onMuPdf {
        Context.init()
        var document: Document? = null
        var pdf: com.artifex.mupdf.fitz.PDFDocument? = null
        try {
            document = Document.openDocument(file.absolutePath)
            pdf = document.asPDF() ?: return@onMuPdf 0
            val page = pdf.loadPage(index) as? PDFPage ?: return@onMuPdf 0
            try {
                val value = page.getObject().getInheritable("Rotate")
                if (value != null && value.isInteger) value.asInteger() else 0
            } finally {
                runCatching { page.destroy() }
            }
        } finally {
            runCatching { pdf?.destroy() }
            runCatching { document?.destroy() }
        }
    }

    /**
     * Re-saves [source] with MuPDF's AES-256 encryption. Must run on the MuPDF
     * dispatcher because it creates native objects.
     */
    private fun encryptWithMuPdf(source: File, target: File, password: String): Boolean {
        Context.init()

        var document: Document? = null
        var pdf: com.artifex.mupdf.fitz.PDFDocument? = null
        return try {
            document = Document.openDocument(source.absolutePath)
            pdf = document.asPDF() ?: return false
            pdf.save(
                target.absolutePath,
                "encrypt=aes-256,user-password=$password,owner-password=$password",
            )
            target.length() > 0L
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { pdf?.destroy() }
            runCatching { document?.destroy() }
        }
    }

    private companion object {
        const val PASSWORD = "pdfr-test"
    }
}
