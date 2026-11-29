package com.karako.pdfr.data

/**
 * Details read from the document itself. [encrypted] describes the file on
 * disk; it does not mean the document is still locked.
 */
data class DocumentInfo(
    val fileName: String,
    val sizeBytes: Long,
    val pageCount: Int,
    val kind: String,
    val format: String? = null,
    val encrypted: Boolean = false,
    val encryption: String? = null,
    val title: String? = null,
    val author: String? = null,
    val subject: String? = null,
    val keywords: String? = null,
    val creator: String? = null,
    val producer: String? = null,
    val created: String? = null,
    val modified: String? = null,
    /**
     * Timestamp of the cached file in milliseconds, initially copied from the
     * original document. Editable in the info dialog and used by Save as and
     * Share.
     */
    val fileModified: Long? = null,
    /**
     * Creation timestamp of the cached file in milliseconds. Android cannot
     * change a birth time, so an edited value is stored beside the document
     * and used by the dialog, Save as and Share.
     */
    val fileCreated: Long? = null,
    /** Every Info dictionary property found in a PDF, including custom keys. */
    val pdfInfo: Map<String, String> = emptyMap(),
    /** Every simple XMP property found in a PDF, keyed by qualified name. */
    val pdfXmp: Map<String, String> = emptyMap(),
    /** Format-specific metadata that is not one of the standard slots. */
    val extraFields: List<MetadataField> = emptyList(),
) {
    val hasMetadata: Boolean
        get() = listOf(
            title, author, subject, keywords, creator, producer, created, modified,
        ).any { it != null }

    /** True for PDF documents; the page-rewrite actions are PDF-only. */
    val isPdf: Boolean
        get() = kind.equals(DocumentFormats.PDF_KIND, ignoreCase = true) ||
                format?.trim()?.uppercase()?.startsWith("PDF") == true

    /** True for still images, which show their own EXIF/XMP/PNG slots. */
    val isImage: Boolean
        get() = !isPdf && (
                DocumentFormats.isImageName(fileName) ||
                        DocumentFormats.isImageKind(kind) ||
                        DocumentFormats.isImageKind(format)
                )

    /** True for TIFF images: multi-page and already page-shaped. */
    val isTiff: Boolean
        get() = !isPdf && (
                fileName.substringAfterLast('.', "").lowercase() in setOf("tif", "tiff") ||
                        kind.trim().uppercase() in setOf("TIFF", "TIF") ||
                        format?.trim()?.uppercase() in setOf("TIFF", "TIF")
                )

    /** True when the source already has page boxes worth preserving. */
    val isPageable: Boolean
        get() = isPdf || isTiff
}

/** The document is encrypted and no password has been supplied yet. */
class DocumentPasswordRequiredException : Exception()

/** A password was supplied, but the document rejected it. */
class DocumentWrongPasswordException : Exception()
