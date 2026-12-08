package com.karako.pdfr.ui

import android.app.Application
import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.karako.pdfr.R
import com.karako.pdfr.data.AppSettings
import com.karako.pdfr.data.DocumentDates
import com.karako.pdfr.data.DocumentFormats
import com.karako.pdfr.data.DocumentInfo
import com.karako.pdfr.data.DocumentMetadataDraft
import com.karako.pdfr.data.DocumentPasswordRequiredException
import com.karako.pdfr.data.DocumentStore
import com.karako.pdfr.data.DocumentWrongPasswordException
import com.karako.pdfr.data.ImageMetadata
import com.karako.pdfr.data.Logs
import com.karako.pdfr.data.MetadataSidecar
import com.karako.pdfr.data.MuPdf
import com.karako.pdfr.data.MuPdfConfig
import com.karako.pdfr.data.MuPdfDocument
import com.karako.pdfr.data.PageBounds
import com.karako.pdfr.data.PageSize
import com.karako.pdfr.data.PageSizeTarget
import com.karako.pdfr.data.PdfWriteOptions
import com.karako.pdfr.data.PlainText
import com.karako.pdfr.data.Qpdf
import com.karako.pdfr.data.QpdfMessages
import com.karako.pdfr.data.ReaderDefaults
import com.karako.pdfr.data.RenderedPage
import com.karako.pdfr.data.SelectionQuad
import com.karako.pdfr.data.TextSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

sealed interface ReaderState {
    data object Empty : ReaderState
    data class Loading(val name: String?) : ReaderState

    data class Ready(
        val file: File,
        val displayName: String,
        val mimeType: String,
        val info: DocumentInfo,
        val pageCount: Int,
        val reflowable: Boolean,
        /** Source file timestamp in milliseconds, kept for Save as. */
        val lastModified: Long? = null,
        val monospace: Boolean,
        val monospaceAvailable: Boolean = false,
        /** Decoded text for the custom plain-text reader; null for other formats. */
        val plainText: String? = null,
        /**
         * [plainText] split into lines, prepared off the main thread. The
         * reader draws these directly, so a large file does not have to be
         * split again during composition.
         */
        val plainTextLines: List<String> = emptyList(),
        val textSizePt: Int,
        val singlePage: Boolean,
        val lineWrap: Boolean,
        val alignRight: Boolean,
        val lineNumbers: Boolean,
        val layoutVersion: Int = 0,
        val anchorPage: Int = 0,
        /**
         * Zoom the current reflow layout was produced at. The UI keeps showing
         * the old layout scaled by `zoom / layoutZoom` until the new layout is
         * ready, so a pinch never snaps to a new size.
         */
        val layoutZoom: Float = 1f,
    ) : ReaderState

    data class Locked(
        val file: File,
        val displayName: String,
        val mimeType: String,
        val wrongPassword: Boolean = false,
    ) : ReaderState

    data class Error(val message: String) : ReaderState
}

/**
 * The text menu for one page, in MuPDF page coordinates.
 *
 * A long-press only opens the menu: [quads] and [text] stay empty until the
 * reader chooses "Select all", so nothing is highlighted before that. Copying
 * uses the same [text] that is drawn.
 */
data class SelectionState(
    val page: Int,
    val quads: List<SelectionQuad>,
    val text: String,
) {
    val hasText: Boolean get() = text.isNotBlank() && quads.isNotEmpty()
}

class ReaderViewModel(
    application: Application,
    private val savedState: SavedStateHandle,
) : AndroidViewModel(application) {

    private val _state = MutableStateFlow<ReaderState>(ReaderState.Empty)
    val state: StateFlow<ReaderState> = _state.asStateFlow()

    private val _selection = MutableStateFlow<SelectionState?>(null)
    val selection: StateFlow<SelectionState?> = _selection.asStateFlow()

    /**
     * Edits made in the info dialog. Kept here rather than in the dialog so
     * dismissing and reopening shows the same draft. Apply writes it to the
     * cache file; Cancel discards it.
     */
    private val _infoDraft = MutableStateFlow<DocumentMetadataDraft?>(null)
    val infoDraft: StateFlow<DocumentMetadataDraft?> = _infoDraft.asStateFlow()

    /** True while a PDF is being rewritten and replaced. */
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    /**
     * True when opening an encrypted PDF left it readable but still restricted
     * because qpdf could not remove the restrictions. The reader offers an
     * optional owner-password prompt without hiding the document.
     */
    private val _ownerPasswordPrompt = MutableStateFlow(false)
    val ownerPasswordPrompt: StateFlow<Boolean> = _ownerPasswordPrompt.asStateFlow()

    /** True when the last owner password the reader typed was rejected. */
    private val _ownerPasswordRejected = MutableStateFlow(false)
    val ownerPasswordRejected: StateFlow<Boolean> = _ownerPasswordRejected.asStateFlow()

    /**
     * Short user-facing notices (toast text), produced on the main thread.
     *
     * Several operations can finish in the same frame (a conversion, its
     * success notice and a save failure, for example). Replaying nothing keeps
     * old toasts from appearing after the screen is recreated, and dropping the
     * *oldest* keeps the newest, most relevant notice instead of silently
     * discarding it the way a full buffer used to.
     */
    private val _messages = MutableSharedFlow<String>(
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var document: MuPdfDocument? = null
    private var openJob: Job? = null
    private var layoutJob: Job? = null
    private var selectionJob: Job? = null
    private var evictJob: Job? = null

    private var generation = 0
    private var viewport: Viewport? = null
    private var lastLayout: LayoutSpec? = null
    private var currentPage = 0

    /** Kept in memory only, so an encrypted PDF can be rewritten. */
    private var password: String? = null

    /**
     * The password supplied to open the current document. Unlike [password],
     * this stays set while an encrypted original is still being read, so an
     * owner-password retry can reopen it.
     */
    private var openPassword: String? = null

    // Defaults come from res/values/bools.xml and integers.xml. They are read
    // once; the view model then owns the live value and saves it in state.
    private val readerDefaults by lazy {
        ReaderDefaults(getApplication<Application>().resources)
    }
    private val textSettings by lazy {
        TextSettings.fromResources(getApplication<Application>().resources)
    }

    /**
     * Formats the ICC-profile fallback shown in the image metadata list. The
     * label is resolved here so the data layer never needs a Context.
     */
    private val iccProfileLabel: (Int) -> String by lazy {
        val app = getApplication<Application>()
        return@lazy { bytes: Int ->
            app.getString(R.string.metadata_icc_profile_size, bytes)
        }
    }

    private var monospace = false

    // Text options are global: they stay in effect when the next document is
    // opened, and survive rotation/process death through SavedStateHandle.
    private var textSizePt =
        textSettings.sizePtOrDefault(savedState.get(ReaderConfig.KEY_TEXT_SIZE))
    private var singlePage =
        savedState.get<Boolean>(ReaderConfig.KEY_SINGLE_PAGE)
            ?: readerDefaults.singlePage
    private var lineWrap =
        savedState.get<Boolean>(ReaderConfig.KEY_LINE_WRAP)
            ?: readerDefaults.lineWrap
    private var alignRight =
        savedState.get<Boolean>(ReaderConfig.KEY_ALIGN_RIGHT)
            ?: readerDefaults.alignRight
    private var lineNumbers =
        savedState.get<Boolean>(ReaderConfig.KEY_LINE_NUMBERS)
            ?: readerDefaults.lineNumbers

    private data class Viewport(
        val widthPx: Int,
        val heightPx: Int,
        val densityDpi: Int,
        val zoom: Float,
    )

    private data class LayoutSpec(
        val widthPt: Float,
        val heightPt: Float,
        val em: Float,
    )

    private data class LayoutResult(
        val page: Int,
        val pageCount: Int,
        val info: DocumentInfo,
    )

    private data class OpenedDocument(
        val document: MuPdfDocument,
        val info: DocumentInfo,
        val plainText: String?,
        /** [plainText] already split into lines, off the main thread. */
        val plainTextLines: List<String>,
        val layout: LayoutSpec?,
    )

    /** Native half of [openPrepared], before the plain text is decoded. */
    private data class PreparedDocument(
        val document: MuPdfDocument,
        val info: DocumentInfo,
        val layout: LayoutSpec?,
    )

    /**
     * Deletes documents left by earlier launches. [open] waits for it so the
     * delete cannot race the import that is about to create the next document.
     */
    private val startupCleanup: Job

    init {
        val savedFile = savedState.get<String>(ReaderConfig.KEY_PATH)?.let(::File)

        startupCleanup = viewModelScope.launch {
            DocumentStore.cleanup(getApplication(), keep = listOfNotNull(savedFile))
        }

        if (savedFile != null) {
            // The exists() check is a disk stat, so it runs on IO. It is not
            // part of startupCleanup: that job is joined by open(), and a slow
            // restore must not delay a document the viewer just shared in.
            viewModelScope.launch {
                val exists = withContext(Dispatchers.IO) { savedFile.isFile }
                // A share or Open-with intent can arrive before the stat
                // returns. Its Loading state (and openJob) must win.
                if (exists && openJob == null && _state.value is ReaderState.Empty) {
                    restore(savedFile)
                }
            }
        }
    }

    fun open(uri: Uri) {
        val app = getApplication<Application>()

        // Sharing PDFr's own document back to PDFr would only re-import the
        // file that is already open. Leave the viewer page position untouched.
        val current = (_state.value as? ReaderState.Ready)?.file
        if (current != null && uri.authority == "${app.packageName}.fileprovider") {
            return
        }

        _selection.value = null
        _infoDraft.value = null
        password = null
        openPassword = null
        _ownerPasswordPrompt.value = false
        _ownerPasswordRejected.value = false
        // Plain text is monospace by default; non-text documents reset this in
        // load(). Starting true makes the text override visible immediately.
        monospace = readerDefaults.monospace

        // Show the loading pane at once. The provider name and MIME type are
        // binder calls, so they are resolved inside the job with the import
        // instead of on the caller's (main) thread.
        _state.value = ReaderState.Loading(null)

        openJob?.cancel()
        openJob = viewModelScope.launch {
            // The startup cleanup removes every stale document. Let it finish
            // first, or it can delete the copy this import is about to open.
            startupCleanup.join()
            try {
                val (name, mime) = withContext(Dispatchers.IO) {
                    val displayName = DocumentStore.displayName(app, uri)
                    val mimeType = runCatching { app.contentResolver.getType(uri) }
                        .getOrNull()
                        ?.takeIf { it.isNotBlank() && it != DocumentFormats.OCTET_STREAM }
                        ?: DocumentFormats.mimeTypeForName(displayName.orEmpty())
                        ?: DocumentFormats.OCTET_STREAM
                    displayName to mimeType
                }
                _state.value = ReaderState.Loading(name)

                val (file, lastModified) = withContext(Dispatchers.IO) {
                    val modified = DocumentStore.sourceLastModified(app, uri)
                    val created = DocumentStore.sourceCreated(app, uri)
                    val imported = DocumentStore.import(app, uri, name, modified)
                    // Birth times cannot be assigned on Android, so keep the
                    // provider's best creation value beside the cached file.
                    if (created != null) {
                        MetadataSidecar.write(
                            imported,
                            mapOf(
                                DocumentMetadataDraft.KEY_FILE_CREATED to
                                        DocumentDates.formatIso(created),
                            ),
                        )
                    }
                    imported to modified
                }
                load(
                    file = file,
                    displayName = name ?: file.name,
                    mimeType = mime,
                    password = null,
                    startPage = 0,
                    lastModified = lastModified,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    fun unlock(password: String) {
        val locked = _state.value as? ReaderState.Locked ?: return
        if (password.isEmpty()) return

        _selection.value = null

        // Stay in the Locked state while authenticating. The password dialog
        // therefore remains on screen and can show an inline error instead of
        // closing and asking the reader to start over.
        openJob?.cancel()
        openJob = viewModelScope.launch {
            load(
                file = locked.file,
                displayName = locked.displayName,
                mimeType = locked.mimeType,
                password = password,
                startPage = savedState.get<Int>(ReaderConfig.KEY_PAGE) ?: 0,
                lastModified = savedState.get<Long>(ReaderConfig.KEY_MTIME)
                    ?: withContext(Dispatchers.IO) {
                        locked.file.lastModified().takeIf { it > 0L }
                    },
            )
        }
    }

    /**
     * Retries decrypting the current PDF with an owner password.
     *
     * The password that opens a PDF and the password that removes its editing
     * restrictions can differ. This retry runs the same in-place decryption
     * that opening the file already tried, so a successful attempt replaces the
     * still-restricted document with an unrestricted copy.
     */
    fun decryptWithOwnerPassword(password: String) {
        val ready = _state.value as? ReaderState.Ready ?: return
        if (password.isEmpty() || _busy.value) return

        _ownerPasswordPrompt.value = false
        _ownerPasswordRejected.value = false

        openJob?.cancel()
        openJob = viewModelScope.launch {
            load(
                file = ready.file,
                displayName = ready.displayName,
                mimeType = ready.mimeType,
                password = openPassword,
                startPage = currentPage,
                preservePrevious = true,
                lastModified = ready.lastModified,
                decryptPassword = password,
            )
        }
    }

    fun dismissOwnerPasswordPrompt() {
        _ownerPasswordPrompt.value = false
        _ownerPasswordRejected.value = false
    }

    /**
     * The UI reports its usable page area here. For reflowable documents this
     * is also the layout size; for fixed-layout documents it only affects how
     * pages are rasterised.
     */
    fun onViewportChanged(widthPx: Int, heightPx: Int, densityDpi: Int, zoom: Float) {
        if (widthPx <= 0 || heightPx <= 0 || densityDpi <= 0) return

        val next = Viewport(
            widthPx = widthPx,
            heightPx = heightPx,
            densityDpi = densityDpi,
            zoom = ZoomMath.clamp(zoom),
        )
        val previous = viewport
        if (next == previous) return
        viewport = next

        val doc = document ?: return
        if (doc.isReflowable) {
            // Plain text uses the custom Compose reader; re-laying it out in
            // MuPDF would only waste time and change pages nobody displays.
            if (!doc.isPlainText) scheduleReflow(doc, next)
        } else if (previous != null && previous.zoom != next.zoom) {
            // Pinch zoom changes the target width many times per second. Wait
            // for the gesture to settle before dropping the old bitmaps.
            evictJob?.cancel()
            evictJob = viewModelScope.launch {
                delay(ReaderConfig.BITMAP_EVICT_DEBOUNCE_MS)
                MuPdf.execute { doc.evictRenderedPages() }
            }
        }
    }

    fun onPageChanged(index: Int) {
        if (index < 0) return
        currentPage = index
        savedState[ReaderConfig.KEY_PAGE] = index
    }

    suspend fun renderPage(index: Int, widthPx: Int): RenderedPage? {
        val doc = document ?: return null
        return withContext(MuPdf.dispatcher) { doc.renderPage(index, widthPx) }
    }

    suspend fun pageBounds(index: Int): PageBounds? {
        val doc = document ?: return null
        return withContext(MuPdf.dispatcher) { doc.pageBounds(index) }
    }

    /**
     * Size of the page the reader is showing, in points, for the page-size
     * dialog. Null when no document is open or the page cannot be measured.
     */
    suspend fun currentPageSize(): Pair<Float, Float>? {
        val bounds = pageBounds(currentPage) ?: return null
        return bounds.width to bounds.height
    }

    /**
     * Opens the page's text menu without selecting anything. Called on a
     * long-press: the reader decides whether to select the whole page.
     */
    fun showSelectionMenu(page: Int) {
        selectionJob?.cancel()
        selectionJob = null
        ++selectionVersion
        _selection.value = SelectionState(page = page, quads = emptyList(), text = "")
    }

    /**
     * Selects the complete text of [page]. MuPDF's block walker is used instead
     * of a corner-to-corner rectangle, so text that lives in separate blocks or
     * columns is included too.
     */
    fun selectAll(page: Int) {
        val doc = document ?: return
        selectionJob?.cancel()
        val version = ++selectionVersion

        // Keep the menu visible while the native selection is prepared; the
        // Copy button appears as soon as the highlight is published.
        _selection.value = SelectionState(page = page, quads = emptyList(), text = "")

        selectionJob = viewModelScope.launch {
            val result = withContext(MuPdf.dispatcher) { doc.selectAll(page) }
            if (version != selectionVersion) return@launch
            if (result == null ||
                result.text.isBlank() ||
                result.quads.isEmpty()
            ) {
                clearSelection()
            } else {
                _selection.value = SelectionState(
                    page = page,
                    quads = result.quads,
                    text = result.text,
                )
            }
        }
    }

    fun clearSelection() {
        selectionVersion++
        selectionJob?.cancel()
        selectionJob = null
        _selection.value = null
    }

    /**
     * Collects the text of every page in reading order.
     *
     * Selection is deliberately limited to the current page, so Copy all is
     * the way to get the whole document without a cross-page selection model.
     */
    suspend fun allText(): String? {
        val doc = document ?: return null
        if (_busy.value) return null

        _busy.value = true
        return try {
            withContext(MuPdf.dispatcher) {
                val builder = StringBuilder()
                for (index in 0 until doc.countPages()) {
                    val page = doc.pageText(index) ?: continue
                    if (page.isBlank()) continue
                    if (builder.isNotEmpty()) builder.append("\n\n")
                    builder.append(page)
                }
                builder.toString().takeIf { it.isNotBlank() }
            }
        } finally {
            _busy.value = false
        }
    }

    /**
     * Reopens [ready] and writes it as a PDF at the requested page size.
     *
     * Used by the page-size dialog for images, which cannot be rewritten in
     * place the way a PDF can. Must be called on [MuPdf.dispatcher].
     */
    private fun convertImageToPdf(
        ready: ReaderState.Ready,
        target: File,
        widthPt: Float,
        heightPt: Float,
    ): Int? {
        val doc = runCatching {
            MuPdfDocument.open(ready.file, ready.displayName, password, ready.mimeType)
        }.getOrNull() ?: return null

        return try {
            val pages = doc.countPages()
            if (pages > 0 && doc.saveAsPdf(target, widthPt, heightPt)) pages else null
        } finally {
            runCatching { doc.close() }
        }
    }

    private var selectionVersion = 0

    private fun restore(file: File) {
        val name = savedState.get<String>(ReaderConfig.KEY_NAME)
            ?.takeIf { it.isNotBlank() }
            ?: file.name
        val mime = savedState.get<String>(ReaderConfig.KEY_MIME)
            ?: DocumentFormats.mimeTypeForName(name)
            ?: DocumentFormats.mimeTypeForFile(file)

        monospace =
            savedState.get<Boolean>(ReaderConfig.KEY_MONO) ?: readerDefaults.monospace
        val savedModified = savedState.get<Long>(ReaderConfig.KEY_MTIME)

        _state.value = ReaderState.Loading(name)
        openJob = viewModelScope.launch {
            val lastModified = savedModified
                ?: withContext(Dispatchers.IO) {
                    file.lastModified().takeIf { it > 0L }
                }
            load(
                file = file,
                displayName = name,
                mimeType = mime,
                password = null,
                startPage = savedState.get<Int>(ReaderConfig.KEY_PAGE) ?: 0,
                lastModified = lastModified,
            )
        }
    }

    /**
     * Opens [file] and applies the current reader layout and sidecar metadata.
     *
     * The caller owns the returned document and must close it. Kept separate
     * from [load] so an encrypted PDF can be opened once to detect encryption
     * and then reopened as the decrypted copy.
     */
    private suspend fun openPrepared(
        file: File,
        displayName: String,
        password: String?,
        mimeType: String,
        sidecar: Map<String, String>?,
    ): OpenedDocument {
        // Kept outside the dispatcher block so a cancellation that lands after
        // the native open can still close the document it produced.
        var prepared: PreparedDocument? = null
        // Disk work for the open: the file facts the info sheet prints and the
        // alias copy MuPDF may need for a suffix it does not know. Both are
        // plain IO, so they run before the serialized engine thread is taken;
        // otherwise a large file would be copied or scanned while every queued
        // render waits.
        var preparedCopy: File? = null
        return try {
            val (facts, copy) = withContext(Dispatchers.IO) {
                MuPdfDocument.readFileFacts(file, iccProfileLabel) to
                        MuPdfDocument.prepareCopy(file, mimeType)
            }
            preparedCopy = copy

            withContext(MuPdf.dispatcher) {
                val doc = MuPdfDocument.open(
                    file = file,
                    displayName = displayName,
                    password = password,
                    mimeType = mimeType,
                    iccProfileLabel = iccProfileLabel,
                    preparedCopy = copy,
                )
                try {
                    var appliedLayout: LayoutSpec? = null
                    if (doc.isReflowable) {
                        doc.applyReaderStyle(monospace)
                        val spec = layoutSpec(viewport ?: defaultViewport())
                        if (doc.layout(spec.widthPt, spec.heightPt, spec.em)) {
                            appliedLayout = spec
                        }
                    }
                    val documentInfo = DocumentMetadataDraft.applySidecar(doc.info(facts), sidecar)
                    if (documentInfo.pageCount <= 0) {
                        throw IOException(
                            localizedString(R.string.error_no_pages),
                        )
                    }
                    prepared = PreparedDocument(doc, documentInfo, appliedLayout)
                } catch (t: Throwable) {
                    runCatching { doc.close() }
                    throw t
                }
            }

            val opened = checkNotNull(prepared) {
                "openPrepared finished without a document"
            }

            // Decoding and splitting a large text file are plain IO/CPU work,
            // not MuPDF work. Keeping them off the native thread lets the
            // document that is still on screen keep rendering while the
            // replacement is prepared, and the split no longer shares the
            // serialized native dispatcher.
            val text = if (opened.document.isPlainText) {
                withContext(Dispatchers.IO) { PlainText.read(file) }
            } else {
                null
            }
            val lines = if (text != null) {
                withContext(Dispatchers.Default) { PlainText.lines(text) }
            } else {
                emptyList()
            }
            OpenedDocument(
                document = opened.document,
                info = opened.info,
                plainText = text,
                plainTextLines = lines,
                layout = opened.layout,
            )
        } catch (t: Throwable) {
            // Cancellation after the native open, or a failure while decoding,
            // would otherwise leave the document without an owner.
            withContext(NonCancellable + MuPdf.dispatcher) {
                prepared?.let { runCatching { it.document.close() } }
            }
            // The document owns the alias copy once open returns; if the open
            // never ran, nothing else would remove it.
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching { preparedCopy?.delete() }
            }
            throw t
        }
    }

    /**
     * Opens [file] and, on success, makes it the current document.
     *
     * The replacement document is opened before the previous one is closed, so
     * a failed rewrite can leave the reader exactly where it was. Set
     * [preservePrevious] for those rewrite calls; normal "open another file"
     * failures still drop the old document.
     */
    private suspend fun load(
        file: File,
        displayName: String,
        mimeType: String,
        password: String?,
        startPage: Int,
        preservePrevious: Boolean = false,
        lastModified: Long? = null,
        decryptPassword: String? = null,
    ): Boolean {
        val version = ++generation
        _ownerPasswordPrompt.value = false
        _ownerPasswordRejected.value = false

        // Non-PDF metadata lives in a sidecar beside the cache file. Read it
        // before opening so an edited display name and timestamp are used by
        // the reader, Save as and Share alike.
        val sidecar = withContext(Dispatchers.IO) { MetadataSidecar.read(file) }
        val effectiveName = sidecar
            ?.get(DocumentMetadataDraft.KEY_DISPLAY_NAME)
            ?.takeIf { it.isNotBlank() }
            ?: displayName
        val sidecarModified = if (
            sidecar?.containsKey(DocumentMetadataDraft.KEY_FILE_MODIFIED) == true
        ) {
            DocumentDates.parseIso(sidecar[DocumentMetadataDraft.KEY_FILE_MODIFIED])
        } else {
            null
        }
        val effectiveModified = sidecarModified ?: lastModified
        effectiveModified?.takeIf { it > 0L }?.let { modified ->
            withContext(Dispatchers.IO) { file.setLastModified(modified) }
        }

        // The reader resets its zoom when the document changes, so the first
        // layout must be built for 100% as well, not for the previous file's
        // pinch level.
        viewport = viewport?.copy(zoom = ZoomMath.MIN_ZOOM)

        layoutJob?.cancel()
        selectionJob?.cancel()
        _selection.value = null

        val app = getApplication<Application>()
        var source = file
        var sourcePassword = password
        var encryptedSource: File? = null
        var decryptedCopy: File? = null
        var decryptAttempted = false
        var adopted = false
        // Set when qpdf reports a bad password, so the reader can offer an
        // owner password without hiding the readable document.
        var offerOwnerPassword = false
        var ownerPasswordRejected = false

        try {
            lateinit var openedResult: OpenedDocument
            while (true) {
                val result = try {
                    openPrepared(
                        file = source,
                        displayName = effectiveName,
                        password = sourcePassword,
                        mimeType = mimeType,
                        sidecar = sidecar,
                    )
                } catch (t: Throwable) {
                    val copy = decryptedCopy
                    if (copy != null) {
                        // qpdf produced a copy MuPDF cannot open. Remove it and
                        // keep reading the encrypted original.
                        withContext(Dispatchers.IO) { copy.delete() }
                        decryptedCopy = null
                        source = file
                        sourcePassword = password
                        encryptedSource = null
                        continue
                    }
                    throw t
                }

                // qpdf removes the password and the editing restrictions that
                // a digital signature can impose. This happens once, while the
                // document is being opened, and is independent of any viewer
                // action. If qpdf cannot handle the file, MuPDF keeps reading
                // the encrypted original.
                if (!decryptAttempted && result.info.isPdf && result.info.encrypted) {
                    decryptAttempted = true
                    withContext(MuPdf.dispatcher) { result.document.close() }

                    val decrypted = withContext(Dispatchers.IO) {
                        DocumentStore.derivedFile(app, "decrypted.pdf")
                    }
                    decryptedCopy = decrypted

                    // A document can be readable with a user password while
                    // its restrictions only lift with an owner password, so
                    // try what the reader supplied first and then the empty
                    // password. An owner-password retry supplies exactly one
                    // candidate, because the user is naming the password.
                    val candidates = if (decryptPassword != null) {
                        listOf(decryptPassword)
                    } else {
                        buildList {
                            sourcePassword?.takeIf { it.isNotEmpty() }?.let(::add)
                            add("")
                        }
                    }
                    var error: String? = null
                    var passwordFailure = false
                    for (candidate in candidates) {
                        error = withContext(Qpdf.dispatcher) {
                            Qpdf.decrypt(source, decrypted, candidate)
                        }
                        if (error == null) break
                        passwordFailure = isPasswordFailure(error)
                        if (!passwordFailure) break
                    }
                    if (error != null) {
                        withContext(Dispatchers.IO) { decrypted.delete() }
                        decryptedCopy = null
                        if (decryptPassword != null) {
                            // The reader named a password, so keep the dialog
                            // open with an error instead of closing silently.
                            ownerPasswordRejected = true
                        } else {
                            offerOwnerPassword = passwordFailure
                        }
                        continue
                    }

                    withContext(Dispatchers.IO) {
                        effectiveModified?.takeIf { it > 0L }
                            ?.let { decrypted.setLastModified(it) }
                        sidecar?.let { MetadataSidecar.write(decrypted, it) }
                    }
                    encryptedSource = source
                    source = decrypted
                    sourcePassword = null
                    continue
                }

                openedResult = result
                break
            }

            val opened = openedResult.document
            val info = openedResult.info
            val plainText = openedResult.plainText
            val plainTextLines = openedResult.plainTextLines
            lastLayout = openedResult.layout

            if (version != generation) {
                withContext(MuPdf.dispatcher) { opened.close() }
                return false
            }

            val pageCount = info.pageCount.coerceAtLeast(1)
            val page = startPage.coerceIn(0, pageCount - 1)

            val previous = document
            document = opened
            currentPage = page
            adopted = true

            this.password = if (opened.needsPasswordToOpen) sourcePassword else null
            monospace = opened.isPlainText && monospace

            savedState[ReaderConfig.KEY_PATH] = source.absolutePath
            savedState[ReaderConfig.KEY_NAME] = effectiveName
            savedState[ReaderConfig.KEY_MIME] = mimeType
            savedState[ReaderConfig.KEY_PAGE] = page
            savedState[ReaderConfig.KEY_MONO] = monospace
            savedState[ReaderConfig.KEY_MTIME] = effectiveModified
            savedState[ReaderConfig.KEY_TEXT_SIZE] = textSizePt
            savedState[ReaderConfig.KEY_SINGLE_PAGE] = singlePage
            savedState[ReaderConfig.KEY_LINE_WRAP] = lineWrap
            savedState[ReaderConfig.KEY_ALIGN_RIGHT] = alignRight
            savedState[ReaderConfig.KEY_LINE_NUMBERS] = lineNumbers

            _state.value = ReaderState.Ready(
                file = source,
                displayName = effectiveName,
                mimeType = mimeType,
                info = info.copy(fileName = effectiveName),
                pageCount = pageCount,
                reflowable = opened.isReflowable,
                lastModified = effectiveModified,
                monospace = monospace,
                monospaceAvailable = opened.isPlainText,
                plainText = plainText,
                plainTextLines = plainTextLines,
                textSizePt = textSizePt,
                singlePage = singlePage,
                lineWrap = lineWrap,
                alignRight = alignRight,
                lineNumbers = lineNumbers,
                anchorPage = page,
                layoutZoom = ZoomMath.clamp((viewport ?: defaultViewport()).zoom),
            )
            _infoDraft.value = null

            // Remember the password that opened this document even when MuPDF
            // no longer asks for it, so an owner-password retry can reopen the
            // encrypted original. A decrypted copy needs no password again.
            openPassword = if (decryptedCopy != null) null else password
            if (decryptPassword != null) {
                _ownerPasswordRejected.value = ownerPasswordRejected
                _ownerPasswordPrompt.value = ownerPasswordRejected
            } else {
                _ownerPasswordPrompt.value = offerOwnerPassword
            }

            if (previous != null && previous !== opened) {
                MuPdf.execute { previous.close() }
            }
            encryptedSource?.let { old ->
                MuPdf.execute { DocumentStore.discard(old) }
            }
            return true
        } catch (e: DocumentPasswordRequiredException) {
            if (!preservePrevious) {
                discardPreviousDocument()
                lock(
                    file,
                    effectiveName,
                    mimeType,
                    wrongPassword = false,
                    lastModified = lastModified
                )
            }
            return false
        } catch (e: DocumentWrongPasswordException) {
            if (!preservePrevious) {
                discardPreviousDocument()
                lock(
                    file,
                    effectiveName,
                    mimeType,
                    wrongPassword = true,
                    lastModified = lastModified
                )
            }
            return false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!preservePrevious) {
                discardPreviousDocument()
                fail(e)
            }
            return false
        } finally {
            // A decrypted copy only becomes the document after it opens. On
            // every failure path the encrypted original is still intact.
            if (!adopted) {
                val copy = decryptedCopy
                withContext(Dispatchers.IO + NonCancellable) { copy?.delete() }
            }
        }
    }

    private fun discardPreviousDocument() {
        val previous = document
        document = null
        if (previous != null) MuPdf.execute { previous.close() }
    }

    /**
     * Decides whether a qpdf failure was a rejected password. Only then is an
     * owner password worth asking for; other failures are structural and the
     * prompt would be noise.
     */
    private fun isPasswordFailure(message: String): Boolean =
        message.contains("password", ignoreCase = true)

    private fun scheduleReflow(
        doc: MuPdfDocument,
        viewport: Viewport,
        force: Boolean = false,
    ) {
        val spec = layoutSpec(viewport)
        if (!force && spec == lastLayout) return

        val layoutZoom = ZoomMath.clamp(viewport.zoom)
        layoutJob?.cancel()
        val version = generation

        layoutJob = viewModelScope.launch {
            delay(ReaderConfig.REFLOW_DEBOUNCE_MS)

            // Read the sidecar and the file facts before taking the MuPDF
            // thread. The native dispatcher is serialized, so a disk read
            // inside it would stall every queued render; doing it first also
            // keeps the block below free of suspension points that could let
            // another task close the document half-way through.
            val disk = withContext(Dispatchers.IO) {
                MetadataSidecar.read(doc.file) to
                        MuPdfDocument.readFileFacts(doc.file, iccProfileLabel)
            }
            val sidecar = disk.first
            val facts = disk.second
            val result = withContext(MuPdf.dispatcher) {
                val mark = doc.makeBookmark(currentPage)
                doc.applyReaderStyle(monospace)
                if (!doc.layout(spec.widthPt, spec.heightPt, spec.em)) {
                    return@withContext null
                }
                lastLayout = spec
                val page = doc.pageForBookmark(mark)
                    ?: currentPage
                LayoutResult(
                    page = page,
                    pageCount = doc.countPages(),
                    info = DocumentMetadataDraft.applySidecar(doc.info(facts), sidecar),
                )
            } ?: return@launch

            if (version != generation) return@launch

            clearSelection()
            currentPage = result.page
            savedState[ReaderConfig.KEY_PAGE] = currentPage

            val ready = _state.value as? ReaderState.Ready ?: return@launch
            _state.value = ready.copy(
                info = result.info,
                pageCount = result.pageCount,
                layoutVersion = ready.layoutVersion + 1,
                anchorPage = result.page,
                layoutZoom = layoutZoom,
            )
        }
    }

    /** Turns the monospace override on or off for a plain-text document. */
    fun setMonospace(enabled: Boolean) {
        val ready = _state.value as? ReaderState.Ready ?: return
        if (!ready.monospaceAvailable || ready.monospace == enabled) return

        monospace = enabled
        savedState[ReaderConfig.KEY_MONO] = enabled
        _state.value = ready.copy(monospace = enabled)

        // The custom plain-text view re-renders from the new state. Only fall
        // back to a MuPDF reflow if the text could not be decoded.
        if (ready.plainText != null) return
        val doc = document ?: return
        scheduleReflow(doc, viewport ?: defaultViewport(), force = true)
    }

    /** Sets the reflowable text size. Plain text uses it directly. */
    fun setTextSizePt(points: Int) {
        val ready = _state.value as? ReaderState.Ready ?: return
        val value = textSettings.clampSizePt(points)
        if (value == textSizePt) return

        textSizePt = value
        savedState[ReaderConfig.KEY_TEXT_SIZE] = value
        _state.value = ready.copy(textSizePt = value)

        if (!ready.reflowable || ready.plainText != null) return
        val doc = document ?: return
        scheduleReflow(doc, viewport ?: defaultViewport(), force = true)
    }

    fun setSinglePage(enabled: Boolean) {
        val ready = _state.value as? ReaderState.Ready ?: return
        if (ready.singlePage == enabled) return
        singlePage = enabled
        savedState[ReaderConfig.KEY_SINGLE_PAGE] = enabled
        _state.value = ready.copy(singlePage = enabled)
    }

    fun setLineWrap(enabled: Boolean) {
        val ready = _state.value as? ReaderState.Ready ?: return
        if (ready.lineWrap == enabled) return
        lineWrap = enabled
        savedState[ReaderConfig.KEY_LINE_WRAP] = enabled
        _state.value = ready.copy(lineWrap = enabled)
    }

    fun setAlignRight(enabled: Boolean) {
        val ready = _state.value as? ReaderState.Ready ?: return
        if (ready.alignRight == enabled) return
        alignRight = enabled
        savedState[ReaderConfig.KEY_ALIGN_RIGHT] = enabled
        _state.value = ready.copy(alignRight = enabled)
    }

    fun setLineNumbers(enabled: Boolean) {
        val ready = _state.value as? ReaderState.Ready ?: return
        if (ready.lineNumbers == enabled) return
        lineNumbers = enabled
        savedState[ReaderConfig.KEY_LINE_NUMBERS] = enabled
        _state.value = ready.copy(lineNumbers = enabled)
    }

    /**
     * Replaces the current PDF with the supplied zero-based pages. Page order
     * and repeats are preserved and pages that are not listed are removed.
     */
    fun reorderPages(pageIndices: IntArray) {
        val ready = _state.value as? ReaderState.Ready ?: return
        if (!ready.info.isPdf) return
        if (pageIndices.isEmpty()) return
        if (pageIndices.any { it < 0 || it >= ready.pageCount }) return

        rewrite(ready, pages = pageIndices.copyOf(), rotate = null, kind = RewriteKind.REORDER)
    }

    /** Rotates the supplied zero-based pages 180 degrees, keeping the rest. */
    fun rotatePages(pageIndices: IntArray) {
        val ready = _state.value as? ReaderState.Ready ?: return
        if (!ready.info.isPdf) return
        if (pageIndices.isEmpty()) return
        if (pageIndices.any { it < 0 || it >= ready.pageCount }) return

        rewrite(ready, pages = null, rotate = pageIndices.copyOf(), kind = RewriteKind.ROTATE)
    }

    /**
     * Rewrites the current PDF through qpdf's QDF repair cycle, fixing stream
     * lengths and the cross-reference table.
     */
    fun fixPdf() {
        val ready = _state.value as? ReaderState.Ready ?: return
        if (!ready.info.isPdf) return

        rewrite(ready, pages = null, rotate = null, kind = RewriteKind.FIX)
    }

    /**
     * Sets the page box of [pageIndices] to [widthPt] x [heightPt].
     *
     * PDF pages keep their content at its current size and position; the box
     * only changes the paper they sit on. An image is a one-page document with
     * no page box of its own, so it is fitted into the new page and written as
     * a PDF.
     */
    fun setPageSize(pageIndices: IntArray, widthPt: Float, heightPt: Float) {
        val ready = _state.value as? ReaderState.Ready ?: return
        if (!ready.info.isPdf && !ready.info.isImage) return
        if (pageIndices.isEmpty()) return
        if (pageIndices.any { it < 0 || it >= ready.pageCount }) return
        if (widthPt < PageSize.MIN_POINTS || widthPt > PageSize.MAX_POINTS) return
        if (heightPt < PageSize.MIN_POINTS || heightPt > PageSize.MAX_POINTS) return

        rewrite(
            ready,
            pages = null,
            rotate = null,
            kind = RewriteKind.PAGE_SIZE,
            pageSize = PageSizeTarget(widthPt, heightPt, pageIndices.copyOf()),
        )
    }

    /**
     * Writes the open document as a new PDF and replaces the reader with it.
     *
     * The page content is replayed into a fresh PDF by MuPDF, then finished by
     * qpdf with the implicit lossless normalization. qpdf is preferred but its
     * absence is not fatal: the MuPDF output is a valid PDF and is kept.
     */
    fun convertToPdf(options: PdfWriteOptions) {
        val ready = _state.value as? ReaderState.Ready ?: return
        val doc = document ?: return
        if (_busy.value) return
        if (options.pages.isEmpty()) return
        if (options.pages.any { it < 0 || it >= ready.pageCount }) return
        if (!options.sizeValid || !options.marginsValid || !options.normalizeValid) return

        val app = getApplication<Application>()
        val displayName = derivedDisplayName(ready.displayName, RewriteKind.CONVERT)
        _busy.value = true
        clearSelection()

        viewModelScope.launch {
            var output: File? = null
            var raw: File? = null
            try {
                val target = withContext(Dispatchers.IO) {
                    DocumentStore.derivedFile(app, displayName)
                }
                output = target
                raw = File(target.parentFile, target.name + ".raw")

                val written = withContext(MuPdf.dispatcher) {
                    doc.writePdf(raw, options)
                }
                if (!written) {
                    _messages.tryEmit(localizedString(R.string.convert_failed))
                    return@launch
                }

                val error = if (options.normalize.hasWork) {
                    withContext(Qpdf.dispatcher) {
                        Qpdf.normalize(
                            source = raw,
                            destination = target,
                            password = null,
                            options = options.normalize,
                        )
                    }
                } else {
                    // Everything was switched off; keep MuPDF's valid output.
                    withContext(Dispatchers.IO) {
                        raw.copyTo(target, overwrite = true)
                    }
                    null
                }
                if (error != null) {
                    // MuPDF already wrote a valid PDF. Keep it when qpdf is
                    // unavailable or cannot finish this particular file.
                    withContext(Dispatchers.IO) {
                        raw.copyTo(target, overwrite = true)
                    }
                }
                val rawFile = raw
                raw = null
                withContext(Dispatchers.IO) { rawFile.delete() }

                ready.lastModified?.takeIf { it > 0L }?.let { modified ->
                    withContext(Dispatchers.IO) { target.setLastModified(modified) }
                }
                withContext(Dispatchers.IO) {
                    val createdIso = ready.info.fileCreated
                        ?.takeIf { it > 0L }
                        ?.let { DocumentDates.formatIso(it) }
                    if (createdIso != null) {
                        MetadataSidecar.write(
                            target,
                            mapOf(DocumentMetadataDraft.KEY_FILE_CREATED to createdIso),
                        )
                    }
                }

                val replaced = load(
                    file = target,
                    displayName = displayName,
                    mimeType = DocumentFormats.PDF,
                    password = null,
                    startPage = 0,
                    preservePrevious = true,
                    lastModified = ready.lastModified,
                )

                if (replaced) {
                    output = null // the reader now owns the file
                    MuPdf.execute { DocumentStore.discard(ready.file) }
                    _messages.tryEmit(localizedString(R.string.convert_done))
                } else {
                    withContext(Dispatchers.IO) { target.delete() }
                    output = null
                    _messages.tryEmit(localizedString(R.string.convert_failed))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.failure("Convert to PDF", e)
                _messages.tryEmit(localizedString(R.string.convert_failed))
            } finally {
                withContext(Dispatchers.IO + NonCancellable) {
                    raw?.delete()
                    output?.delete()
                }
                _busy.value = false
            }
        }
    }

    /** Explains why a file chosen for Fix PDF cannot be repaired. */
    fun reportFixNeedsPdf() {
        _messages.tryEmit(
            localizedString(R.string.fix_pdf_only_pdf),
        )
    }

    /**
     * Starts (or resumes) an info edit. The draft is kept in the ViewModel so
     * closing and reopening the dialog does not lose unsaved field changes.
     */
    fun beginInfoEdit() {
        val ready = _state.value as? ReaderState.Ready ?: return
        if (_infoDraft.value == null) {
            _infoDraft.value = DocumentMetadataDraft.from(ready.info, ready.lastModified)
        }
    }

    fun updateInfoDraft(draft: DocumentMetadataDraft) {
        _infoDraft.value = draft
    }

    fun cancelInfoEdit() {
        _infoDraft.value = null
    }

    /**
     * Writes the dialog's draft to the cached document and reloads it.
     *
     * PDFs get their Info dictionary and XMP stream rewritten (and are saved
     * without encryption, even if the source was encrypted). Other formats
     * store the values in a sidecar beside the cache file, because MuPDF
     * cannot rewrite EPUB, images or plain text in place. Either way the
     * display name and timestamps become the ones Save as and Share use.
     */
    fun applyInfoEdit() {
        val ready = _state.value as? ReaderState.Ready ?: return
        val draft = _infoDraft.value ?: return
        if (!draft.isValid || _busy.value) return

        val app = getApplication<Application>()
        val targetName = DocumentStore.safeFileName(draft.displayName)
        val modified = draft.fileModifiedMillis() ?: ready.lastModified
        // The edited extension is display-only. Sharing and Save as keep the
        // MIME type of the bytes that are actually in the cache file.
        val mime = ready.mimeType

        _busy.value = true
        clearSelection()

        viewModelScope.launch {
            var output: File? = null
            var partial = false
            try {
                if (ready.info.isPdf) {
                    val target = withContext(Dispatchers.IO) {
                        DocumentStore.derivedFile(app, "metadata.pdf")
                    }
                    output = target
                    val metadataChanged = draft.documentChanged(ready.info)
                    val saved = withContext(MuPdf.dispatcher) {
                        MuPdfDocument.savePdfCopy(
                            source = ready.file,
                            password = password,
                            destination = target,
                            pageIndices = null,
                            options = MuPdfDocument.PDF_REWRITE_OPTIONS,
                            metadataUpdate = if (metadataChanged) draft.pdfUpdate() else null,
                        )
                    }
                    if (!saved) {
                        _messages.tryEmit(localizedString(R.string.metadata_failed))
                        return@launch
                    }

                    modified?.takeIf { it > 0L }?.let { modifiedTime ->
                        withContext(Dispatchers.IO) { target.setLastModified(modifiedTime) }
                    }
                    // PDF metadata itself is in the bytes; the birth and
                    // modified times live beside the rewritten cache file.
                    withContext(Dispatchers.IO) {
                        MetadataSidecar.write(target, draft.fileTimestampValues())
                    }
                    val replaced = load(
                        file = target,
                        displayName = targetName,
                        mimeType = mime,
                        password = password,
                        startPage = currentPage,
                        preservePrevious = true,
                        lastModified = modified,
                    )
                    if (!replaced) {
                        _messages.tryEmit(localizedString(R.string.metadata_failed))
                        return@launch
                    }

                    output = null // the reader now owns the rewritten file
                    MuPdf.execute { DocumentStore.discard(ready.file) }
                } else if (ready.info.isImage) {
                    val changed = draft.changedFields(ready.info)
                    val result = withContext(Dispatchers.IO) {
                        val written = ImageMetadata.write(ready.file, changed)
                        // Values the image format cannot store (IPTC, the ICC
                        // description, HEIC metadata) stay beside the file,
                        // exactly like other non-PDF formats.
                        if (written.supported && written.complete) {
                            MetadataSidecar.write(ready.file, draft.identityValues())
                        } else {
                            MetadataSidecar.write(ready.file, draft.sidecarValues())
                        }
                        modified?.takeIf { it > 0L }?.let { ready.file.setLastModified(it) }
                        written
                    }
                    partial = !result.complete
                    val replaced = load(
                        file = ready.file,
                        displayName = targetName,
                        mimeType = mime,
                        password = password,
                        startPage = currentPage,
                        preservePrevious = true,
                        lastModified = modified,
                    )
                    if (!replaced) {
                        _messages.tryEmit(localizedString(R.string.metadata_failed))
                        return@launch
                    }
                } else {
                    withContext(Dispatchers.IO) {
                        MetadataSidecar.write(ready.file, draft.sidecarValues())
                        modified?.takeIf { it > 0L }?.let { ready.file.setLastModified(it) }
                    }
                    val replaced = load(
                        file = ready.file,
                        displayName = targetName,
                        mimeType = mime,
                        password = password,
                        startPage = currentPage,
                        preservePrevious = true,
                        lastModified = modified,
                    )
                    if (!replaced) {
                        _messages.tryEmit(localizedString(R.string.metadata_failed))
                        return@launch
                    }
                }

                _infoDraft.value = null
                _messages.tryEmit(
                    localizedString(
                        if (partial) R.string.metadata_partially_applied else R.string.metadata_applied,
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.failure("Apply metadata", e)
                _messages.tryEmit(localizedString(R.string.metadata_failed))
            } finally {
                withContext(Dispatchers.IO + NonCancellable) { output?.delete() }
                _busy.value = false
            }
        }
    }

    /**
     * Copies the document that is currently on screen to a user-chosen URI.
     * The bytes are copied verbatim, so the existing format (including any
     * reorder/rotate/convert result and its embedded metadata) is
     * preserved. File timestamp and display name are carried over where the
     * target provider supports it.
     */
    fun saveAs(target: Uri) {
        val ready = _state.value as? ReaderState.Ready ?: return
        if (_busy.value) return

        val app = getApplication<Application>()
        _busy.value = true
        viewModelScope.launch {
            try {
                val savedName = withContext(Dispatchers.IO) {
                    val output = app.contentResolver.openOutputStream(target, "wt")
                        ?: throw IOException(
                            localizedString(R.string.error_location_not_writable),
                        )
                    output.use { sink ->
                        ready.file.inputStream().use { source -> source.copyTo(sink) }
                    }
                    DocumentStore.applyLastModified(app, target, ready.lastModified)
                    // Reading the written name back is another provider query.
                    DocumentStore.displayName(app, target) ?: ready.displayName
                }
                _messages.tryEmit(localizedString(R.string.saved_as, savedName))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.failure("Save as", e)
                _messages.tryEmit(localizedString(R.string.save_failed))
            } finally {
                _busy.value = false
            }
        }
    }

    private fun rewrite(
        ready: ReaderState.Ready,
        pages: IntArray?,
        rotate: IntArray?,
        kind: RewriteKind,
        pageSize: PageSizeTarget? = null,
    ) {
        if (_busy.value) return

        val app = getApplication<Application>()
        _busy.value = true
        clearSelection()

        viewModelScope.launch {
            var output: File? = null
            try {
                var failure: String? = null
                output = withContext(
                    if (kind == RewriteKind.FIX) {
                        Qpdf.dispatcher
                    } else {
                        MuPdf.dispatcher
                    },
                ) {
                    val target =
                        DocumentStore.derivedFile(app, derivedDisplayName(ready.displayName, kind))
                    val saved = when (kind) {
                        RewriteKind.FIX -> {
                            val error = Qpdf.fix(
                                source = ready.file,
                                destination = target,
                                password = password,
                            )
                            failure = error
                            error == null
                        }

                        RewriteKind.PAGE_SIZE -> {
                            val size = pageSize
                            when {
                                size == null -> false
                                ready.info.isPdf -> MuPdfDocument.savePdfCopy(
                                    source = ready.file,
                                    password = password,
                                    destination = target,
                                    pageIndices = null,
                                    options = MuPdfDocument.PDF_REWRITE_OPTIONS,
                                    resizePages = size.pages,
                                    pageWidthPt = size.widthPt,
                                    pageHeightPt = size.heightPt,
                                )

                                else -> convertImageToPdf(
                                    ready,
                                    target,
                                    size.widthPt,
                                    size.heightPt,
                                ) != null
                            }
                        }

                        else -> MuPdfDocument.savePdfCopy(
                            source = ready.file,
                            password = password,
                            destination = target,
                            pageIndices = pages,
                            rotatePages = rotate,
                            options = MuPdfDocument.PDF_REWRITE_OPTIONS,
                        )
                    }
                    if (saved) {
                        ready.lastModified?.takeIf { it > 0L }
                            ?.let { target.setLastModified(it) }
                        target
                    } else {
                        target.delete()
                        null
                    }
                }

                val created = output
                if (created == null) {
                    val message = when {
                        kind == RewriteKind.FIX &&
                                failure == QpdfMessages.NOT_AVAILABLE ->
                            R.string.fix_pdf_unavailable

                        else -> R.string.rewrite_failed
                    }
                    _messages.tryEmit(localizedString(message))
                    return@launch
                }

                withContext(Dispatchers.IO) {
                    val createdIso = ready.info.fileCreated
                        ?.takeIf { it > 0L }
                        ?.let { DocumentDates.formatIso(it) }
                    if (createdIso != null) {
                        MetadataSidecar.write(
                            created,
                            mapOf(DocumentMetadataDraft.KEY_FILE_CREATED to createdIso),
                        )
                    }
                }

                val replaced = load(
                    file = created,
                    displayName = derivedDisplayName(ready.displayName, kind),
                    mimeType = DocumentFormats.PDF,
                    password = password,
                    startPage = 0,
                    preservePrevious = true,
                    lastModified = ready.lastModified,
                )

                if (replaced) {
                    output = null // the reader now owns the file
                    // Close the old document before unlinking its cache file.
                    MuPdf.execute { DocumentStore.discard(ready.file) }
                    _messages.tryEmit(localizedString(kind.doneMessage))
                } else {
                    withContext(Dispatchers.IO) { created.delete() }
                    output = null
                    _messages.tryEmit(localizedString(R.string.rewrite_failed))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.failure("Rewrite document", e)
                _messages.tryEmit(localizedString(R.string.rewrite_failed))
            } finally {
                withContext(Dispatchers.IO + NonCancellable) { output?.delete() }
                _busy.value = false
            }
        }
    }

    private fun derivedDisplayName(original: String, kind: RewriteKind): String {
        val dot = original.lastIndexOf('.')
        val stem = if (dot > 0) original.substring(0, dot) else original
        val suffix = " (${kind.label})"
        // Converting a document that was already converted should not pile up
        // " (converted)" over and over in the cached file name.
        return if (stem.endsWith(suffix)) "$stem.pdf" else "$stem$suffix.pdf"
    }

    private enum class RewriteKind(val label: String, val doneMessage: Int) {
        REORDER("reordered", R.string.reorder_done),
        ROTATE("rotated", R.string.rotate_done),
        FIX("fixed", R.string.fix_pdf_done),
        PAGE_SIZE("page size", R.string.page_size_done),
        CONVERT("converted", R.string.convert_done),
    }

    private fun layoutSpec(viewport: Viewport): LayoutSpec {
        val pointsPerPixel = ReaderConfig.POINTS_PER_INCH / viewport.densityDpi
        val zoom = ZoomMath.clamp(viewport.zoom)
        return LayoutSpec(
            widthPt = (viewport.widthPx * pointsPerPixel / zoom)
                .coerceAtLeast(MuPdfConfig.MIN_LAYOUT_PT),
            heightPt = (viewport.heightPx * pointsPerPixel / zoom)
                .coerceAtLeast(MuPdfConfig.MIN_LAYOUT_PT),
            em = textSizePt.toFloat(),
        )
    }

    private fun defaultViewport(): Viewport {
        val metrics = getApplication<Application>().resources.displayMetrics
        return Viewport(
            widthPx = metrics.widthPixels.coerceAtLeast(ReaderConfig.MIN_VIEWPORT_WIDTH_PX),
            heightPx = metrics.heightPixels.coerceAtLeast(ReaderConfig.MIN_VIEWPORT_HEIGHT_PX),
            densityDpi = metrics.densityDpi,
            zoom = 1f,
        )
    }

    private fun lock(
        file: File,
        displayName: String,
        mimeType: String,
        wrongPassword: Boolean,
        lastModified: Long?,
    ) {
        savedState[ReaderConfig.KEY_PATH] = file.absolutePath
        savedState[ReaderConfig.KEY_NAME] = displayName
        savedState[ReaderConfig.KEY_MIME] = mimeType
        savedState[ReaderConfig.KEY_MTIME] = lastModified

        _selection.value = null
        _state.value = ReaderState.Locked(
            file = file,
            displayName = displayName,
            mimeType = mimeType,
            wrongPassword = wrongPassword,
        )
    }

    /**
     * Resolves a string in the language picked in Settings.
     *
     * The ViewModel outlives an activity recreation, so the context is looked
     * up per call instead of being cached: a language change must not keep
     * returning the previous language's strings.
     */
    private fun localizedString(@StringRes id: Int, vararg args: Any): String =
        AppSettings.wrap(getApplication()).getString(id, *args)

    private fun fail(error: Exception) {
        Logs.failure("Open document", error)
        _selection.value = null
        _state.value = ReaderState.Error(
            error.message?.takeIf { it.isNotBlank() }
                ?: localizedString(R.string.error_generic),
        )
    }

    override fun onCleared() {
        openJob?.cancel()
        layoutJob?.cancel()
        selectionJob?.cancel()
        evictJob?.cancel()

        val closing = document
        document = null
        if (closing != null) {
            MuPdf.execute { closing.close() }
        }
    }
}
