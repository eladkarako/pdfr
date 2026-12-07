# PDFr instrumented tests (device)

These tests exercise the real MuPDF native library on an emulator or device.
They generate their own PDF/TXT/Markdown/image fixtures at runtime, so
nothing binary is committed.

```bat
tools\create-test-avd.bat
tools\start-emulator.bat
tools\install-debug.bat
tools\run-instrumented-tests.bat
```

`TvSupportInstrumentedTest` reads the manifest and runs on the phone and the TV
AVD. The D-pad/leanback behaviour needs a real television configuration and is
in `TvInputInstrumentedTest`, which skips on the phone AVD. Stop the phone AVD
before starting the TV one because each AVD is a large RAM consumer:

```bat
tools\stop-emulator.bat
tools\create-tv-avd.bat
tools\start-emulator.bat pdfr_tv
tools\run-instrumented-tests.bat com.karako.pdfr.TvSupportInstrumentedTest
tools\run-instrumented-tests.bat com.karako.pdfr.TvInputInstrumentedTest
```

Run one class or one test:

```bat
tools\run-instrumented-tests.bat com.karako.pdfr.MuPdfDocumentInstrumentedTest
adb shell am instrument -w -e class com.karako.pdfr.MuPdfDocumentInstrumentedTest#reorderKeepsRequestedOrderAndDuplicates com.karako.pdfr.test/androidx.test.runner.AndroidJUnitRunner
```

## Files

| File                                   | Purpose                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
|----------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `TestPdfWriter.kt`                     | A tiny PDF writer (no dependencies) using the built-in Helvetica font. Every page gets a visible, extractable label such as `Fixture page 3`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| `TestWait.kt`                          | Bounded polling helpers: `until` (a condition becomes true), `value` (a non-null read) and `stable` (a value that held still). Used by the UI tests instead of hand-rolled deadline loops.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| `MuPdfDocumentInstrumentedTest.kt`     | Opens, renders, selects text, reorders/rotates/normalizes/fixes, edits PDF metadata, and reopens rewritten PDFs. Also covers password prompts, AES-256 fixtures, the plain-text monospace toggle, Markdown (including long-suffix aliases), single-page images, and fixed-layout/reflowable zoom rendering.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
| `QpdfDecryptInstrumentedTest.kt`       | Calls qpdf's decrypt/restriction-removal bridge directly and opens an encrypted PDF through the real view model, proving the cached copy is unencrypted and opens with no password.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| `ImageMetadataInstrumentedTest.kt`     | Reads and writes JPEG/PNG/WebP metadata through the real Android `ExifInterface`, checks XMP/IPTC/ICC fallbacks and sidecar behaviour, and verifies that unsupported formats stay read-only.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
| `DocumentStoreInstrumentedTest.kt`     | Imports a document through `ContentResolver`, checks the cache layout, safe names and timestamps, stale-document cleanup, empty-file rejection, derived rewrite files, share copies and discard (including the metadata sidecar).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| `AppSettingsInstrumentedTest.kt`       | Stores and repairs the theme and language preferences, and checks that the locale-wrapped context selects the real Hebrew resources with an RTL layout direction (and English with LTR).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
| `LanguageResourcesInstrumentedTest.kt` | Walks the whole language catalog: every tag round-trips through preferences, wraps its canonical locale, and selects its own resources; checks the Japanese, Chinese, Korean, Hindi, Portuguese, French, Spanish and British English captions and the LTR/RTL layout of each family.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| `AccessibilityInstrumentedTest.kt`     | Reads the real accessibility tree: every toolbar button has a label and a 48dp target, the fixed left-to-right order holds in Hebrew, only the document actions are disabled with no file, and Tab reaches the overflow menu and opens it with the D-pad select key.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| `InputInstrumentedTest.kt`             | Drives the toolbar through the inputs a phone and a TV offer: announced names and roles, disabled actions stay visible but unclickable, Right skips the disabled key, D-pad centre and Enter open the menu, Back closes the menu and keeps the reader, touch and mouse taps click, a touch activates on release rather than press, a key activates on key-up, the focus ring survives key release, hover paints the dotted ring without clicking or stealing keyboard focus, tapping outside a Convert field clears focus but keeps the dialog, Up/Down leave the single-line Pages and margin fields for a control (not another field), the overflow menu keeps its document rows in order, Settings and Exit sit below the document actions, and Exit stays enabled with a document open. |
| `TvSupportInstrumentedTest.kt`         | Manifest-only checks that run on a phone or TV: the leanback launcher entry, the 320x180 banner, `supportsRtl`, and that the phone launcher entry still exists, so one APK serves both.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| `TvInputInstrumentedTest.kt`           | TV-only behaviour, skipped on the phone AVD: television UI mode plus the leanback feature, starting the reader from the leanback launcher, D-pad traversal to Settings and Exit and Back returning to the reader, the menu rows visited in order, D-pad focus/activation of Cancel in the Convert dialog, Down leaving the Convert Pages field with the soft keyboard hidden, Back closing the menu, opening Document info, and dismissing the Convert dialog.                                                                                                                                                                                                                                                                                                                              |

## What is covered

- PDF info (`kind`, `format`, page count, encryption flag).
- Page bounds and bitmap rendering.
- Text selection and copy input for the most important feature. `selectAll`
  walks native text blocks, so a page title and footer in separate blocks both
  contribute highlight quads and copy text.
- `Reorder`: page order and duplicates are preserved (`[2, 0, 0, 3]` becomes
  pages 3, 1, 1, 4 of the source).
- `Rotate 180°`: only the listed pages get `/Rotate 180`, the others stay at 0.
- `Normalize` (now the qpdf pass behind **Convert to PDF**): qpdf writes a file
  whose header contains `/Linearized` when linearization is selected, adds
  `/GTS_PDFA1` and `pdfaid:part` when PDF/A is selected, and the result still
  opens and renders with MuPDF.
- `Fix PDF`: qpdf's QDF repair cycle writes a normal PDF with no `%QDF` markers
  that still opens and renders every page with MuPDF.
- PDF metadata: a rewrite sets title/author/creation date, and an empty value
  removes the title while leaving the other properties intact.
- Out-of-range page indices are rejected without leaving a partial file.
- Encrypted PDFs: no/wrong/correct password behaviour.
- Opening an encrypted PDF stores an unencrypted cache copy with the password
  and editing restrictions removed; the original file is untouched.
- Rewriting an encrypted PDF produces an unencrypted copy that opens with no
  password.
- Plain text: reflow, rendering, selection, both monospace states, and the
  `.txt`/`.nfo`/`.text`/`.log` extensions.
- Markdown: reflow and text extraction for `.md`, `.markdown`, `.mdown`, `.mkd`
  and `.mkdn` (the longer suffixes go through a temporary `.md` copy).
- DOCX/XLSX/PPTX/HWPX: intentionally unsupported, so the reader must not claim
  them in the picker or the Open with/Share filters.
- Source/config text: `.cfg`, `.ini`, `.yaml`, `.yml`, `.json`, `.csv`, `.tsv`,
  `.c`, `.cpp`, `.js`, `.sh` and `.xml` open as plain text, and an unknown
  `.xyz` suffix falls back to text detection.
- PNG: opens as a one-page fixed-layout document and renders.
- Fixed-layout zoom: rendering at 800 px produces a bitmap proportionally
  larger than at 400 px.
- Reflow zoom: halving the layout width at the same em reflows long text onto
  more pages without losing the first or last paragraph.
- PDFs reject the text-only monospace override.
- `DocumentStore`: importing copies into `cache/documents/<uuid>/<name>`, keeps
  the source timestamp, sanitises illegal characters, rejects empty files,
  removes the previous document (only entries that existed when the import
  started, so a newer copy is never deleted), allocates unique rewrite
  directories, clears old share copies and deletes the sidecar with a discarded
  document.
- Accessibility: the toolbar's content descriptions, 48dp minimum touch targets,
  the fixed Share → Info → Open → Save → Menu order, the enabled state
  of each button in the empty state, Tab reaching the overflow menu, and
  KEYCODE_DPAD_CENTER opening it.
- Text fields: Up and Down move the focus out of a single-line field on every
  device, so the Convert dialog's Pages and margin fields cannot trap a remote
  or a hardware keyboard away from Cancel and Write PDF. Left and Right still
  move the caret, and Down lands on a control rather than on the next field.
- Tapping outside a Convert field clears its focus but keeps the dialog open.
- Activation timing: a touch fires on release, not on press, and a key fires on
  key-up, not key-down; the keyboard focus ring stays painted after the key is
  released.
- Overflow menu order: the document rows keep their fixed order, Settings and
  Exit sit below them, and Exit stays enabled while a document is open.
- Hebrew UI: the toolbar keeps its left-to-right order while its labels come
  from `values-iw`, and the overflow menu shows the translated entry.
- Every offered language: the stored tag is canonical, the wrapped context
  selects that locale, the close/share captions come from the right folder, the
  regional overlays win over their base language, and Hebrew and Arabic are RTL
  while Japanese, Chinese, Korean and Hindi stay LTR.
- TV manifest: `LEANBACK_LAUNCHER` resolves to `MainActivity`, the phone
  launcher entry remains, the banner is exactly 320x180, and
  `android:supportsRtl` stays on.
- TV input (leanback AVD only): the device reports television UI mode and the
  leanback feature, the leanback launcher intent opens the empty reader, the
  D-pad reaches Settings and Exit and Back closes the dialog without closing the
  reader, the menu rows are visited in order, the centre button focuses and
  presses Cancel in the Convert dialog, Down leaves the Convert Pages field
  with the soft keyboard hidden, Back closes the menu, Document info opens, and
  Back dismisses the Convert dialog.

The gesture itself (live resize under the fingers, anchored centroid, deferred
reflow, two-finger pan) cannot be driven through `am instrument`, because it
needs real multitouch. `tools\zoom-probe.js` records that check as a sequence
of screenshots, and `tools\reader-actions.js` covers long-press, Select all,
Copy and the menu/dialog checks; see `tools\README.md`.

`MuPdfDocumentInstrumentedTest` dispatches every MuPDF call through
`MuPdf.dispatcher` and every qpdf call through `Qpdf.dispatcher`, matching the
contract in the app.

## Waiting in a UI test

Use `TestWait` for anything that waits for a *state*:

```kotlin
// a condition becomes true
assertTrue(TestWait.until(2_000) { !isImeVisible(scenario) })

// a read produces a node, a caption, a window
val root = TestWait.value(5_000) {
    instrumentation.uiAutomation.rootInActiveWindow
        ?.takeIf { it.packageName == context.packageName }
} ?: error("the PDFr window did not become active")

// accept a caption only once it has stopped changing
val caption = TestWait.stable(stableForMs = 250) { focusedCaption() }
```

A plain `Thread.sleep` remains correct between an input event and the frame it
causes (there is no state to observe yet), and for animation settles such as
the 150 ms after a press. Keep those short and local; do not build a polling
loop by hand, because it either polls forever or sleeps longer than it needs to.

## Low-RAM machines

Each emulator is a large RAM consumer, and so is the Gradle daemon. Treat them
as mutually exclusive: build first, stop the daemon, then start one AVD.

```bat
:: build while no emulator runs
tools\run-instrumented-tests.bat --start-emulator

:: or, manually
gradlew.bat assembleDebug
gradlew.bat --stop
tools\start-emulator.bat
```

- One AVD at a time. `start-emulator.bat` refuses a second device and
  `run-instrumented-tests.bat` refuses to guess between two.
- After the suite, `tools\stop-emulator.bat` and `gradlew.bat --stop` release
  both the emulator RAM and the Gradle daemon (about 1-2 GB).
- `create-test-avd.bat` defaults to 1536 MB; pass a smaller value such as
  `tools\create-test-avd.bat pdfr_full 1024` if the host is low on RAM, and
  avoid the TV AVD and the phone AVD in the same session.
- Close Android Studio (and its Gradle daemon) while the AVD runs if the host
  still swaps; the command-line scripts never need it.
- Do not run `capture-promo.js`, `reader-checks.bat` and the instrumented suite
  at the same time: each starts its own build or emulator work.

