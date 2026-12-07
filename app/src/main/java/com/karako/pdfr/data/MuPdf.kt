package com.karako.pdfr.data

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext

/**
 * MuPDF uses a per-thread context and its native objects are not safe to use
 * concurrently. Every MuPDF call in PDFr is therefore made on this one
 * background thread, and the UI only ever sees plain Kotlin data and Bitmaps.
 */
object MuPdf {

    private const val THREAD_NAME = "pdfr-mupdf"

    /**
     * The native context belongs to the thread that created it, so this must
     * stay on one fixed thread: a shared pool that merely limits parallelism
     * would hand later calls a different context. The context lives for the
     * whole process, so the dispatcher is deliberately never closed.
     */
    @OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
    val dispatcher: CoroutineDispatcher = newSingleThreadContext(THREAD_NAME)

    /**
     * Outlives [MuPdf.dispatcher]'s callers: cleanup queued here still runs
     * when the screen that started it has been cancelled and destroyed.
     */
    private val scope = CoroutineScope(
        dispatcher + SupervisorJob() + CoroutineName(THREAD_NAME),
    )

    /** Fire-and-forget cleanup that must outlive a cancelled ViewModel scope. */
    fun execute(block: () -> Unit) {
        // Log rather than swallow: a failed close leaves a document open on the
        // engine thread, and the only other symptom is a missing cache file
        // much later, in a different code path.
        scope.launch { runCatching(block).onFailure { Logs.failure("MuPDF task", it) } }
    }
}
