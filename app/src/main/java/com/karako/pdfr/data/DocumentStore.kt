package com.karako.pdfr.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.karako.pdfr.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * A reader only needs one document at a time, so incoming files are copied
 * into a single cache directory. The copy is what makes the Share button
 * reliable: the original content:// URI may be readable only by us, while the
 * cached file can be handed to any app through FileProvider.
 */
object DocumentStore {

    // Only characters that are illegal on Android's filesystems (or control
    // characters) are replaced. Everything else - Hebrew, Arabic, CJK, accents,
    // emoji - survives, so the cached file still has a readable name.
    private val illegalChars = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")

    fun displayName(context: Context, uri: Uri): String? {
        val queried = runCatching {
            context.contentResolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        }.getOrNull()?.takeIf { it.isNotBlank() }
        if (queried != null) return queried

        // A few providers do not return DISPLAY_NAME. Their last path segment
        // is only useful when it looks like a real file name, not an opaque
        // document id such as "msf:1234".
        // Uri.lastPathSegment is already percent-decoded.
        return runCatching { uri.lastPathSegment }.getOrNull()
            ?.substringAfterLast('/')
            ?.trim()
            ?.takeIf {
                it.length <= StorageConfig.MAX_PATH_SEGMENT_LENGTH &&
                        DocumentFormats.extensionOf(it) != null
            }
    }

    /**
     * Reads the source file's last-modified time, in milliseconds. Providers
     * are inconsistent: DocumentsProvider reports milliseconds while
     * MediaStore reports seconds, so the value is normalised.
     */
    fun sourceLastModified(context: Context, uri: Uri): Long? {
        val fromDocuments = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
            }
        }.getOrNull()

        // DocumentsProvider is the common case; skip the MediaStore query when
        // it already answered, because each query is a binder round-trip to the
        // provider and startup should not pay for a fallback it does not need.
        normaliseTimestamp(fromDocuments)?.let { return it }

        val fromMediaStore = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns.DATE_MODIFIED),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
            }
        }.getOrNull()

        return normaliseTimestamp(fromMediaStore)
    }

    fun sourceCreated(context: Context, uri: Uri): Long? {
        // MediaStore exposes DATE_ADDED (seconds since the epoch), which is the
        // closest provider-level "creation" value. DocumentsProvider has no
        // creation column, so it is queried only as a best effort.
        val added = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns.DATE_ADDED),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
            }
        }.getOrNull()
        return normaliseTimestamp(added)
    }

    /**
     * Best-effort preservation of a file's last-modified time on the target of
     * a "Save as" operation. SAF providers are not required to accept either
     * column, so unsupported updates are ignored.
     */
    fun applyLastModified(context: Context, uri: Uri, millis: Long?) {
        val value = millis?.takeIf { it > 0 } ?: return

        runCatching {
            context.contentResolver.update(
                uri,
                ContentValues().apply {
                    put(DocumentsContract.Document.COLUMN_LAST_MODIFIED, value)
                },
                null,
                null,
            )
        }
        runCatching {
            context.contentResolver.update(
                uri,
                ContentValues().apply {
                    put(
                        MediaStore.MediaColumns.DATE_MODIFIED,
                        value / StorageConfig.MILLIS_PER_SECOND
                    )
                },
                null,
                null,
            )
        }
    }

    private fun normaliseTimestamp(value: Long?): Long? {
        if (value == null || value <= 0L) return null
        return if (value < StorageConfig.EPOCH_MILLIS_THRESHOLD) {
            value * StorageConfig.MILLIS_PER_SECOND
        } else {
            value
        }
    }

    suspend fun import(
        context: Context,
        uri: Uri,
        displayName: String?,
        lastModified: Long? = null,
    ): File =
        withContext(Dispatchers.IO) {
            // A cancelled open must not import or clean up at all: its caller
            // has already moved on to another document.
            ensureActive()

            val root = File(context.cacheDir, StorageConfig.CACHE_DIR).apply { mkdirs() }

            // Remember what was there before this import. Only those entries may
            // be removed at the end. Each import keeps its own target and drops
            // every other document, so a second import that is still running
            // would otherwise be able to delete the newer copy (and the reader
            // would then open a file that no longer exists).
            val stale = root.listFiles()?.toList().orEmpty()

            // Every import gets its own directory. Re-importing a document with
            // the same display name therefore cannot overwrite - or truncate -
            // the file that is currently on screen.
            val dir = File(root, UUID.randomUUID().toString()).apply { mkdirs() }
            val target = File(
                dir,
                safeFileName(displayName ?: StorageConfig.FALLBACK_NAME),
            )
            val staging = File(dir, StorageConfig.IMPORT_STAGING_NAME)

            try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    staging.outputStream().use { output -> input.copyTo(output) }
                } ?: throw IOException(
                    context.getString(R.string.error_file_unreadable),
                )

                if (staging.length() == 0L) {
                    throw IOException(context.getString(R.string.error_file_empty))
                }

                if (!staging.renameTo(target)) {
                    staging.copyTo(target, overwrite = true)
                    staging.delete()
                }
            } catch (e: Exception) {
                dir.deleteRecursively()
                throw e
            }

            // Keep the source timestamp on the cached copy. Save as and the
            // reader's own rewrites can then carry it through unchanged.
            lastModified?.takeIf { it > 0L }?.let { target.setLastModified(it) }

            // The new document is now the only one worth keeping. Skip anything
            // that appeared after this import started: that is another import's
            // document, not a leftover. A cancelled import must not delete
            // anything either, or it could remove the file the newer open is
            // about to show.
            ensureActive()
            stale.forEach { child -> runCatching { child.deleteRecursively() } }
            target
        }

    /**
     * Deletes every cached document except [keep].
     *
     * A collection rather than a single file on purpose: the reader currently
     * shows one document at a time, but a split view or tabs would need every
     * open copy to survive the same sweep.
     */
    suspend fun cleanup(context: Context, keep: Collection<File> = emptyList()) =
        withContext(Dispatchers.IO) {
            removeStaleFiles(File(context.cacheDir, StorageConfig.CACHE_DIR), keep)
        }

    /**
     * Allocates a cache file for a reordered, rotated, converted or fixed
     * rewrite. Each rewrite gets its own directory so the visible file name can
     * stay readable without colliding with the document it replaces.
     */
    fun derivedFile(context: Context, displayName: String): File {
        val root = File(context.cacheDir, StorageConfig.CACHE_DIR).apply { mkdirs() }
        val dir = File(root, UUID.randomUUID().toString()).apply { mkdirs() }
        return File(dir, safeFileName(displayName))
    }

    /**
     * Deletes a cache document (and its now-empty per-import directory) after
     * the reader has replaced it. The documents root is never removed.
     */
    fun discard(file: File) {
        MetadataSidecar.delete(file)
        file.delete()
        val parent = file.parentFile ?: return
        val root = parent.parentFile ?: return
        if (parent != root && parent.list()?.isEmpty() == true) {
            parent.delete()
        }
    }

    /**
     * Returns a copy for sharing under the user-edited display name. The
     * original cache file keeps its internal suffix so MuPDF can still open
     * it; this copy only exists to give the share target the right name.
     */
    fun shareCopy(
        context: Context,
        file: File,
        displayName: String,
        lastModified: Long? = null,
    ): File {
        val root = File(context.cacheDir, StorageConfig.CACHE_DIR).apply { mkdirs() }
        // Sharing is rare, so old share directories are cleared here rather
        // than adding another cleanup hook.
        root.listFiles()
            ?.filter {
                it.isDirectory && it.name.startsWith(StorageConfig.SHARE_DIR_PREFIX)
            }
            ?.forEach { child -> runCatching { child.deleteRecursively() } }
        val dir = File(root, StorageConfig.SHARE_DIR_PREFIX + UUID.randomUUID())
            .apply { mkdirs() }
        val target = File(dir, safeFileName(displayName))
        file.copyTo(target, overwrite = true)
        lastModified?.takeIf { it > 0L }?.let { target.setLastModified(it) }
        return target
    }

    private fun removeStaleFiles(root: File, keep: Collection<File>) {
        // Older builds stored the document directly in root; newer ones keep it
        // in a per-import directory. Keep whichever entry owns each open file.
        val keepEntries = keep.mapNotNullTo(HashSet()) { file ->
            file.parentFile ?: file
        }
        root.listFiles()?.forEach { child ->
            if (child !in keepEntries) {
                // Cleanup races with other imports and with Android deleting the
                // cache itself. A directory that disappears mid-walk must not
                // abort the import that triggered the cleanup, so each entry
                // fails on its own.
                runCatching { child.deleteRecursively() }
            }
        }
    }

    internal fun safeFileName(raw: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\')
        val cleaned = base
            .replace(illegalChars, "_")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trimStart('.')
            .ifBlank { StorageConfig.FALLBACK_NAME }

        val extension = DocumentFormats.extensionOf(cleaned)?.lowercase()

        val stem = if (extension != null) {
            cleaned.dropLast(extension.length + 1).trimEnd()
        } else {
            cleaned
        }.ifBlank { StorageConfig.FALLBACK_NAME }

        // Cap the stem by UTF-8 byte length (not character count) so a long
        // CJK name still fits Android's per-file name limit.
        val suffix = extension?.let { ".$it" }.orEmpty()
        val maxStemBytes =
            (StorageConfig.MAX_NAME_BYTES - suffix.toByteArray(Charsets.UTF_8).size)
                .coerceAtLeast(StorageConfig.MIN_STEM_BYTES)
        return truncateUtf8(stem, maxStemBytes) + suffix
    }

    private fun truncateUtf8(value: String, maxBytes: Int): String {
        if (value.toByteArray(Charsets.UTF_8).size <= maxBytes) return value

        val out = StringBuilder()
        var bytes = 0
        var index = 0
        while (index < value.length) {
            val codePoint = value.codePointAt(index)
            val size = String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8).size
            if (bytes + size > maxBytes) break
            out.appendCodePoint(codePoint)
            bytes += size
            index += Character.charCount(codePoint)
        }
        return out.toString().trimEnd().ifBlank { StorageConfig.FALLBACK_NAME }
    }
}
