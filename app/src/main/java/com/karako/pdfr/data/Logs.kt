package com.karako.pdfr.data

import android.util.Log

/**
 * PDFr's only logging entry point.
 *
 * The app has no network permission, no analytics and no crash reporter, so a
 * failure that is not written to logcat is lost. Every catch that turns an
 * exception into a short user-facing message also logs the exception here, so
 * `tools\logcat-app.bat` and `timestamp` in a bug report still carry the native
 * MuPDF/qpdf reason behind "Save failed" or "Convert failed".
 *
 * One tag keeps the log filter simple: `adb logcat -s PDFr`.
 */
object Logs {

    /** Used by `adb logcat -s PDFr` and `tools\logcat-app.bat`. */
    const val TAG = "PDFr"

    /** Something the reader asked for failed; the user sees a generic message. */
    fun failure(operation: String, error: Throwable) {
        Log.e(TAG, operation, error)
    }

    /** Recoverable, expected condition worth seeing in a log without a stack. */
    fun warning(operation: String, detail: String) {
        Log.w(TAG, "$operation: $detail")
    }
}
