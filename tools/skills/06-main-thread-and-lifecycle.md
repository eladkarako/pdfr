# 06 – Main thread, threading and lifecycle

## When to use this

Use this when a screen stutters, a share/save/cleanup feels slow, or an Exit
action leaves a ghost task behind.

Android's main thread has roughly 16 ms per frame. Anything that touches the
filesystem, waits on a syscall, or copies a large file will miss frames. Move
that work off the main thread, and keep cleanup correct even when a coroutine is
cancelled.

---

## What actually blocks the main thread

These look harmless but are IO:

| Call | Why it matters |
| --- | --- |
| `File.lastModified()` | a `stat` syscall |
| `File.setLastModified(t)` | a `utime` syscall |
| `File.delete()` | filesystem metadata + possibly recursive work |
| `File.copyTo(...)` | reads and writes the whole file |
| `File.length()` | a `stat` syscall |
| `ContentResolver` queries | binder round-trip |
| `DocumentStore` copies / share copies | full file copy |
| Building a large bitmap | CPU + allocation |

A single one is cheap; several on a hot path (open, save, share, cleanup) add up
to visible jank.

---

## `withContext(Dispatchers.IO)`

Wrap the IO call, not the whole function:

```kotlin
val modified = withContext(Dispatchers.IO) {
    file.lastModified().takeIf { it > 0L }
}
```

```kotlin
withContext(Dispatchers.IO) { target.setLastModified(modified) }
```

```kotlin
withContext(Dispatchers.IO) { copy.delete() }
```

Rules:

- Keep the `withContext` block small and obvious.
- Return the value you need; do not capture mutable state across the boundary.
- Do not switch dispatchers for pure computation; `Dispatchers.Default` is for
  CPU work, `IO` for blocking calls.
- State flows and user messages stay on the main dispatcher (the default for
  `viewModelScope`).

---

## `NonCancellable` cleanup

A `finally` block that runs inside a cancelled coroutine may be cancelled
immediately, so a temporary file survives. Wrap cleanup that must happen:

```kotlin
} finally {
    withContext(Dispatchers.IO + NonCancellable) {
        raw?.delete()
        output?.delete()
    }
    _busy.value = false
}
```

Use it for:

- deleting temporary/raw/output files;
- deleting a decrypted copy that was never adopted;
- any resource release that must not be skipped.

Do not use `NonCancellable` for normal work; it defeats cancellation.

---

## Capture nullable state before `suspend`

Kotlin smart-casts do not survive a `suspend` boundary. If a `var` can be set to
`null` by another coroutine, copy it into a local first:

```kotlin
// BAD: raw may become null between the check and the call.
raw?.delete()

// GOOD: capture, null the field, then delete the local.
val rawFile = raw
raw = null
withContext(Dispatchers.IO) { rawFile?.delete() }
```

This also prevents double-delete races between the success path and `finally`.

---

## Sharing a file

A share action usually means: copy the file under the display name, then hand a
`content://` URI to the chooser.

- The **copy** is IO; do it on `Dispatchers.IO`.
- The **chooser** must be started on the main thread.
- Make the share function `suspend`, and launch it from a UI scope.

```kotlin
suspend fun shareDocument(...) {
    val shared = if (displayName != file.name) {
        withContext(Dispatchers.IO) {
            runCatching { copyForShare(file, displayName) }.getOrDefault(file)
        }
    } else {
        file
    }
    // start the chooser on the caller's (main) dispatcher
}
```

```kotlin
val share = {
    scope.launch {
        ShareSheet.shareDocument(...)
    }
}
```

A best-effort copy (`runCatching`) should fall back to the original file rather
than fail the whole share.

---

## Exit: remove the task, then end the process

`Activity.finishAndRemoveTask()` is asynchronous. Calling `exitProcess(0)` in
the same frame can leave an empty task in recents.

```kotlin
private fun exitTask(context: Context) {
    context.findActivity()?.finishAndRemoveTask()
    // Not a composition scope: removing the task disposes it, and a scoped
    // delay would be cancelled before it could end the process.
    CoroutineScope(Dispatchers.Main.immediate).launch {
        delay(EXIT_PROCESS_DELAY_MS)
        exitProcess(0)
    }
}
```

Why the delay:

- long enough for the task record to be removed;
- short enough to feel immediate;
- guarantees the process (and its native reader/convert threads) actually stops
  even if the launcher would keep it cached.

A `delay` on the main dispatcher posts to the same looper queue as
`Handler.postDelayed`, so the timing is unchanged, but the intent is expressed
with the same coroutine API the rest of the app uses.

`findActivity()` walks the `ContextWrapper` chain until it finds an `Activity`;
`LocalContext.current` is often a wrapper, not the activity.

Verification:

```bat
adb shell pidof com.karako.pdfr
```

Empty output after Exit means the process stopped.

---

## One dedicated thread for a native engine

Some native libraries keep state **per thread**: MuPDF creates a context for
the thread that calls it, and an object created in one context must not be
touched from another. A dispatcher that merely limits parallelism is not
enough for them — `Dispatchers.IO.limitedParallelism(1)` still runs each task
on whichever pool thread is free.

```kotlin
@OptIn(DelicateCoroutinesApi::class)
val dispatcher: CoroutineDispatcher = newSingleThreadContext("engine")
```

- `newSingleThreadContext` pins every task to one thread and names it, so a
  thread dump shows which engine is working.
- Its threads are daemons, so they cannot keep a JVM test alive.
- The dispatcher lives as long as the process; it is intentionally never
  closed. That is exactly what the "delicate" opt-in is warning about, and it
  is the right trade-off for a process-wide engine.
- Type the property as `CoroutineDispatcher`; call sites then do not inherit
  the experimental type.

Cleanup that must outlive the screen should run on its own scope:

```kotlin
private val scope = CoroutineScope(dispatcher + SupervisorJob() + CoroutineName(name))

fun execute(block: () -> Unit) {
    scope.launch { runCatching(block) }
}
```

`SupervisorJob` keeps one failed cleanup from cancelling the rest, and the
scope is not tied to any ViewModel, so a cancelled screen cannot drop a close.

---

## Deleting a cache directory without racing the next import

"Delete everything except the file I am using" is only safe when nothing else
is creating files at the same time. Two rules keep it that way:

1. A startup cleanup must finish before the first import starts. Keep its `Job`
   and `join()` it at the front of the open job.
2. An import should only delete entries it saw **before** it created its own
   directory. A snapshot makes a second, overlapping import's copy invisible to
   the first one's cleanup.

```kotlin
val stale = root.listFiles()?.toList().orEmpty()
val dir = File(root, UUID.randomUUID().toString()).apply { mkdirs() }
// ... write the copy ...
stale.forEach { child -> runCatching { child.deleteRecursively() } }
```

Without the snapshot, whichever import finishes last wins: it deletes the
other copy, and the reader then opens a file that no longer exists.

---

## Checklist

- [ ] No `File` metadata, copy or delete on the main thread.
- [ ] No provider query (`displayName`, `getType`) on the main thread.
- [ ] `withContext(Dispatchers.IO)` wraps only the blocking call.
- [ ] Cleanup that must run uses `Dispatchers.IO + NonCancellable`.
- [ ] Nullable fields are captured into locals before a `suspend` call.
- [ ] Share copies happen on IO; only the chooser is on main.
- [ ] Exit calls `finishAndRemoveTask()` before the delayed `exitProcess(0)`.
- [ ] `findActivity()` unwraps the context chain.
- [ ] Exit is verified with `pidof` (empty) and recents (no ghost task).
- [ ] No `Executors`, raw `Thread` or `Handler.postDelayed` left; a dedicated
      native thread is a `newSingleThreadContext` dispatcher.
- [ ] A startup cache cleanup is joined before the first import, and an import
      only deletes entries that existed when it started.

---

## Project specifics (PDFr)

### `ShareSheet.shareDocument`

`app/src/main/java/com/karako/pdfr/data/ShareSheet.kt` is now `suspend`. When the
display name differs from the cache file name it writes a share copy on
`Dispatchers.IO`:

```kotlin
val shared = if (displayName != file.name) {
    withContext(Dispatchers.IO) {
        runCatching {
            DocumentStore.shareCopy(context, file, displayName, lastModified)
        }.getOrDefault(file)
    }
} else {
    file
}
```

`ReaderApp` launches it from `rememberCoroutineScope()`:

```kotlin
val shareDocument = {
    val ready = state as? ReaderState.Ready
    if (ready != null) {
        scope.launch {
            ShareSheet.shareDocument(
                context = context,
                file = ready.file,
                mimeType = ready.mimeType,
                displayName = ready.displayName,
                lastModified = ready.lastModified,
            )
        }
    }
}
```

### `ReaderViewModel` IO moves

| Site | Change |
| --- | --- |
| open | display name and MIME type resolved with the import on IO; `Loading(null)` shown first, then `Loading(name)` |
| open | the startup cleanup is joined before the import; `DocumentStore.import` only deletes entries it saw before it started |
| unlock | `file.lastModified()` fallback on IO |
| saveAs | the target's `DISPLAY_NAME` is read back on IO with the copy |
| init | the saved path's `isFile` stat runs on IO; the restore waits for it, and a share intent that arrives first wins |
| open | plain text is split into lines on the MuPDF dispatcher and travels in `ReaderState.Ready.plainTextLines` |
| restore | `file.setLastModified(...)` moved to IO |
| encrypted-copy fallback | `copy.delete()` on IO |
| encrypted-copy cleanup | `Dispatchers.IO + NonCancellable` |
| convert | raw/output/target deletes on IO; cleanup `NonCancellable` |
| metadata rewrite | `setLastModified` on IO; output delete `NonCancellable` |
| reorder/rotate/normalize/fix | created/output deletes on IO; cleanup `NonCancellable` |

A saved-state `lastModified` is read first; only when it is absent does the code
`stat` the file on IO:

```kotlin
val savedModified = savedState.get<Long>(ReaderConfig.KEY_MTIME)
openJob = viewModelScope.launch {
    val lastModified = savedModified
        ?: withContext(Dispatchers.IO) { file.lastModified().takeIf { it > 0L } }
    load(...)
}
```

The startup cleanup is a stored job so `open()` can wait for it:

```kotlin
private val startupCleanup: Job = viewModelScope.launch {
    DocumentStore.cleanup(getApplication(), keep = listOfNotNull(savedFile))
}

// in open():
openJob = viewModelScope.launch {
    startupCleanup.join()
    ...
}
```

`cleanup`/`removeStaleFiles` take a `Collection<File>` even though the reader
shows one document: the sweep deletes every cache entry it is not told to keep,
so it is the one place that would silently break a split view or tabs. A
`File.exists()` check is a disk stat too — `init` runs it in its own coroutine on
IO rather than on the thread that creates the ViewModel.

Interrupted imports matter as much as slow ones: `DocumentStore.import` calls
`ensureActive()` before deleting the old entries, so a cancelled import cannot
remove the file a newer open is about to show.

### Failures are logged, not just shown

The app has no analytics and no crash reporter. Every catch that turns an
exception into "Save failed" or "Convert failed" used to be the only witness,
and `MuPdf.execute`/`Qpdf.rewrite` swallowed cleanup errors entirely. `Logs.kt`
is the single entry point:

```kotlin
object Logs {
    const val TAG = "PDFr"
    fun warn(message: String, error: Throwable? = null) { ... }
}
```

`adb logcat -s PDFr` shows the native reason behind a user-visible failure while
the UI still shows the localized message. The toast flow is a
`MutableSharedFlow(extraBufferCapacity = 16, onBufferOverflow = DROP_OLDEST)`, so
a burst keeps the newest notice instead of dropping later `tryEmit` calls.

### `MuPdf` and `Qpdf` dispatchers

`app/src/main/java/com/karako/pdfr/data/MuPdf.kt` and `Qpdf.kt` no longer build
an `Executors.newSingleThreadExecutor` and wrap it with
`asCoroutineDispatcher()`. Each exposes:

```kotlin
@OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
val dispatcher: CoroutineDispatcher = newSingleThreadContext("pdfr-mupdf")
```

The property is typed as `CoroutineDispatcher` so the experimental
`ExecutorCoroutineDispatcher` does not leak into every call site. MuPDF's
per-thread native context is why a single *thread* (not just single-threaded
execution) matters. `MuPdf.execute` now launches on
`CoroutineScope(dispatcher + SupervisorJob() + CoroutineName(...))`.

### Exit

`ReaderApp.kt` calls `exitTask(context)`. The helper is:

```kotlin
private fun exitTask(context: Context) {
    context.findActivity()?.finishAndRemoveTask()
    CoroutineScope(Dispatchers.Main.immediate).launch {
        delay(ReaderConfig.EXIT_PROCESS_DELAY_MS)
        exitProcess(0)
    }
}
```

The scope is created for the exit instead of taken from the composition: the
composition is disposed as the task is removed, which would cancel the delay.
`EXIT_PROCESS_DELAY_MS` (250) and `IME_HIDE_RETRY_MS` (150) live in
`ReaderConfig`. Imports: `kotlinx.coroutines.CoroutineScope`, `Dispatchers`,
`delay`, `launch`; `android.os.Handler` and `Looper` are gone.

### D-pad keyboard hide

`DpadFocus.kt` hides the television keyboard twice on focus. The second hide
used `View.postDelayed`, which could fire after the field was gone and drop the
keyboard of the next field; it now runs in the field's own
`rememberCoroutineScope()`, so dismissal cancels it:

```kotlin
keyboard?.hide()
scope.launch {
    delay(ReaderConfig.IME_HIDE_RETRY_MS)
    keyboard?.hide()
}
```

### Divider above Save as

In the overflow menu, a `HorizontalDivider()` is inserted immediately before the
Save-as row, separating "open/describe" entries from output actions. The user
asked for this as "add seperate above save as (ext)"; it is a divider, not a
second menu.

### Tests that guard this area

- `InputInstrumentedTest.exitRowStaysEnabledWithADocument` proves Exit is
  present and enabled with a document open.
- `InputInstrumentedTest.settingsAndExitSitBelowTheDocumentActions` proves Exit
  is below Settings and below the document actions.
- `TvInputInstrumentedTest.dpadReachesExitWithADocumentOpen` walks to Exit but
  does **not** press it (pressing it ends the test process).
- Manual Exit check: `adb shell pidof com.karako.pdfr` must print nothing.
