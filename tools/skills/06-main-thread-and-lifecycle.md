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
    Handler(Looper.getMainLooper()).postDelayed({ exitProcess(0) }, 250)
}
```

Why the delay:

- long enough for the task record to be removed;
- short enough to feel immediate;
- guarantees the process (and its native reader/convert threads) actually stops
  even if the launcher would keep it cached.

`findActivity()` walks the `ContextWrapper` chain until it finds an `Activity`;
`LocalContext.current` is often a wrapper, not the activity.

Verification:

```bat
adb shell pidof com.karako.pdfr
```

Empty output after Exit means the process stopped.

---

## Checklist

- [ ] No `File` metadata, copy or delete on the main thread.
- [ ] `withContext(Dispatchers.IO)` wraps only the blocking call.
- [ ] Cleanup that must run uses `Dispatchers.IO + NonCancellable`.
- [ ] Nullable fields are captured into locals before a `suspend` call.
- [ ] Share copies happen on IO; only the chooser is on main.
- [ ] Exit calls `finishAndRemoveTask()` before the delayed `exitProcess(0)`.
- [ ] `findActivity()` unwraps the context chain.
- [ ] Exit is verified with `pidof` (empty) and recents (no ghost task).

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
| open | `file.lastModified()` moved to `Dispatchers.IO` |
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

### Exit

`ReaderApp.kt` now calls `exitTask(context)` instead of the old inline
`finishAndRemoveTask(); exitProcess(0)`. The helper is:

```kotlin
private fun exitTask(context: Context) {
    context.findActivity()?.finishAndRemoveTask()
    Handler(Looper.getMainLooper()).postDelayed({ exitProcess(0) }, 250)
}
```

Imports added: `android.os.Handler`, `android.os.Looper`.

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
