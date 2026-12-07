# 03 – Instrumented test authoring

## When to use this

Use this when adding a test that must run on a real device or emulator: it needs
the native library, a real accessibility tree, real key injection, a real
`ContentResolver`, or the actual window/lifecycle behaviour.

JVM unit tests cannot cover any of those. Instrumented tests are slower and
flakier, so they must be written defensively.

---

## Skeleton

```kotlin
@RunWith(AndroidJUnit4::class)
class FeatureInstrumentedTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @After
    fun tearDown() {
        AppSettings.setLanguageTag(context, AppSettings.SYSTEM_LANGUAGE)
    }

    @Test
    fun subjectDoesTheThing() {
        withFeature { scenario ->
            // arrange, act, assert
        }
    }
}
```

Rules:

- `InstrumentationRegistry.getInstrumentation()` once per class.
- `targetContext` (the app under test), not `context` (the test APK).
- `@After` resets any global preference the test touched.
- Launch activities with `ActivityScenario.launch(intent).use { ... }` so the
  activity is always closed.
- Put scenario/helper builders at the bottom of the file, not between tests.

---

## Fixtures: generate at runtime

Never commit binary fixtures when a tiny writer can produce them.

A minimal runtime PDF writer needs no dependencies and gives real,
text-extractable pages. Each page should carry a visible, unique label so a
selection/copy assertion can prove the right page was read.

Rules:

- write fixtures into `context.cacheDir`, not external storage;
- include `System.nanoTime()` in the name so parallel or repeated runs do not
  collide;
- delete the fixture in `finally`;
- assert that the fixture actually opened before asserting anything else.

```kotlin
val fixture = File(context.cacheDir, "feature-${System.nanoTime()}.pdf")
TestPdfWriter.write(fixture, listOf("Feature fixture"))
val intent = Intent(context, MainActivity::class.java)
    .setAction(Intent.ACTION_VIEW)
    .setData(Uri.fromFile(fixture))
try {
    ActivityScenario.launch<MainActivity>(intent).use { scenario -> ... }
} finally {
    fixture.delete()
}
```

---

## Wait for the window, then wait for the node

There are three distinct waits, and mixing them up is the usual source of flake.

### 1. Window focus

Before sending any key or pointer event:

```kotlin
private fun waitForWindowFocus(scenario: ActivityScenario<*>) {
    repeat(50) {
        var focused = false
        scenario.onActivity { focused = it.hasWindowFocus() }
        if (focused) return
        Thread.sleep(100)
    }
    fail("the app window never took focus")
}
```

### 2. Content

Poll the accessibility tree until the node you need exists:

```kotlin
private fun waitForNode(
    attempts: Int = 50,
    predicate: (AccessibilityNodeInfo) -> Boolean,
): AccessibilityNodeInfo? {
    repeat(attempts) {
        val root = waitForAppWindow()
        findNode(root) { predicate(it) }?.let { return it }
        Thread.sleep(100)
    }
    return null
}
```

### Dialogs are their own window

`Activity.hasWindowFocus()` is **false** while a `Dialog`/`AlertDialog` is up,
because the dialog owns a separate window. A helper that insists on the
activity's focus times out inside every dialog test:

```kotlin
// BAD inside a dialog: the activity window never has focus.
sendDpad(scenario, KeyEvent.KEYCODE_DPAD_DOWN)

// GOOD: send to whichever window owns focus.
private fun sendDpadToWindow(keyCode: Int) {
    instrumentation.sendKeyDownUpSync(keyCode)
    instrumentation.waitForIdleSync()
    Thread.sleep(150)
}
```

The same applies to hiding the IME. `hideSoftInputFromWindow(activity.window
.decorView.windowToken, 0)` cannot hide a keyboard attached to the dialog's
window. Check the real state and let the IME consume one Back:

```kotlin
private fun hideDialogKeyboard(scenario: ActivityScenario<*>) {
    hideSoftKeyboard(scenario)                 // covers the activity window
    if (!isImeShown()) return
    shell("input keyevent 4")                  // IME eats Back, dialog stays
    instrumentation.waitForIdleSync()
    Thread.sleep(400)
}

private fun isImeShown(): Boolean =
    Regex("mInputShown=(true|false)")
        .find(shell("dumpsys input_method"))
        ?.groupValues?.get(1) == "true"
```

Do **not** send Back unconditionally: if no IME is up, Back dismisses the
dialog and the failure looks unrelated.

### A new window needs focus before it gets keys

A dialog's text appears in the accessibility tree as soon as it composes, but
its **window** can take focus a moment later. A key pressed in that gap goes to
the window that still has focus — the activity — so Back looks like it did
nothing: the reader stays, the dialog stays, and the assertion fails. This is
intermittent, because it depends on how busy the device is.

Wait for a signal that belongs to the new window, then give it a short settle:

```kotlin
// Dialog body text proves it composed, not that it owns the focus.
assertNotNull(waitForNode { it.text?.toString() == bodyText })
// An editable child that is focused can only happen once the dialog window
// is active, because focus follows the active window.
assertNotNull(waitForNode { it.isEditable && it.isFocused })
Thread.sleep(200)
```

For a dialog without a field, wait for a body node unique to it and settle
200–250 ms. The same rule applies to a popup menu: wait until one of its rows
owns the focus before sending Back or Centre.

### Below-the-fold fields

A tall dialog exposes only the visible children in the accessibility tree, and
`ACTION_SCROLL_FORWARD` scrolls a whole page, which can jump over a short
section. Do not fight the scroll position: walk there with the D-pad, which is
the behaviour under test and makes Compose bring the focused field into view.

```kotlin
repeat(16) {
    val margin = findNode(waitForAppWindow()) {
        it.isEditable && it.isFocused && it.text?.toString() == "0"
    }
    if (margin != null) return margin
    sendDpadToWindow(KeyEvent.KEYCODE_DPAD_DOWN)
}
```

Hide the keyboard again after the field gains focus, then send the key that the
test is about.

### 3. Disappearance

Poll until the old node is gone (menu closed, dialog dismissed). In PDFr the
suites use the shared `TestWait` helper rather than hand-rolled loops:

```kotlin
private fun waitForNodeGone(
    attempts: Int = 40,
    predicate: (AccessibilityNodeInfo) -> Boolean,
): Boolean = TestWait.until(timeoutMs = attempts * TestWait.INTERVAL_MS) {
    findNodeNow(predicate) == null
}
```

A generic version for a new project is the same shape:

```kotlin
fun until(timeoutMs: Long, intervalMs: Long = 100, condition: () -> Boolean): Boolean {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        if (condition()) return true
        Thread.sleep(intervalMs)
    }
    return condition()          // do not lose a flip at the deadline
}
```

`TestWait` in this repo offers three forms:

| Function | Use for |
| --- | --- |
| `until(timeoutMs) { condition }` | a boolean becomes true (IME gone, focus arrived) |
| `value(timeoutMs) { supplier() }` | a non-null read (window root, node, caption) |
| `stable(stableForMs = 250) { supplier() }` | a value that must hold still (focus that flickers on the way in) |

`Thread.sleep` is acceptable **inside** a polling helper. A bare
`Thread.sleep(1000)` in a test is a smell: it is either too short (flake) or too
long (slow), and it hides the condition you actually care about. It remains the
right tool between an input event and the frame it causes, where there is no
state to read yet.

---

## Assertions must explain the failure

A bare `assertTrue(result)` produces a useless report. Compute the diagnostic
first, then assert with a message that names the screen and the observed state.

```kotlin
val walk = walkMenuRows(stopAt = convertLabel, steps = 6)
assertEquals(
    "the D-pad walk must follow the toolbar order; saw $walk",
    expected,
    walk.take(expected.size),
)
```

**Important Kotlin detail:** the failure message is evaluated when the assertion
is called. If a helper mutates a diagnostic field *during* the call, put the
helper call on its own line first. Do not rely on a string template that reads
a field the helper is about to overwrite.

```kotlin
// GOOD: the walk has already been recorded.
val reached = reachMenuRow(exitLabel, attempts = 18)
assertTrue("never reached Exit; saw $lastFocusWalk", reached)

// BAD: lastFocusWalk may be read before reachMenuRow updates it.
assertTrue("never reached Exit; saw $lastFocusWalk", reachMenuRow(exitLabel))
```

---

## Environment-specific tests

If a test needs a specific device configuration, skip with an assumption:

```kotlin
@Before
fun requireTelevision() {
    assumeTrue("needs the leanback AVD", isTelevision())
}
```

Never `return` early (reports a pass without testing) and never assert the
environment (fails on a valid phone run). `Assume` is the only option that
produces a truthful "skipped".

---

## Independence

Each test must pass alone and in any order.

- reset the UI language in the helper, not in the test body;
- do not depend on a previous test's document;
- do not leave a dialog open (use `use { }` and Back/close in `finally` where
  needed);
- delete fixtures;
- if a test presses Exit, it kills the process — that test must run last or in
  its own invocation.

---

## Naming

Use a subject-first sentence that reads as the guarantee:

```text
dpadDownLeavesTheConvertPagesField
overflowMenuKeepsTheDocumentRowsInOrder
settingsAndExitSitBelowTheDocumentActions
exitRowStaysEnabledWithADocument
```

Avoid `testFoo` and `shouldBar`. The name should tell a reviewer what breaks if
the test fails.

---

## Checklist

- [ ] `@RunWith(AndroidJUnit4::class)` and `targetContext`.
- [ ] Fixtures generated at runtime with unique names and deleted in `finally`.
- [ ] The fixture is proven open before the real assertions.
- [ ] Window focus is awaited before any key/pointer event.
- [ ] Nodes are polled, not slept on, with a bounded timeout.
- [ ] Assertions carry a message that includes the observed state.
- [ ] Diagnostics are computed before the assertion that reports them.
- [ ] Environment-specific tests use `assumeTrue`.
- [ ] Global settings reset in `@After`.
- [ ] The test passes alone and in any order.
- [ ] No test presses Exit unless it is isolated.

---

## Project specifics (PDFr)

### Test files

`app/src/androidTest/java/com/karako/pdfr/`:

| File | Focus |
| --- | --- |
| `TestPdfWriter.kt` | dependency-free PDF writer used by UI tests |
| `InputInstrumentedTest.kt` | toolbar/remote/keyboard/mouse/touch, menu order, D-pad fields |
| `AccessibilityInstrumentedTest.kt` | labels, 48dp targets, order, Hebrew, menu entry |
| `TvSupportInstrumentedTest.kt` | manifest-only, runs on phone + TV |
| `TvInputInstrumentedTest.kt` | TV-only behaviour, skipped on phone |
| `MuPdfDocumentInstrumentedTest.kt` | MuPDF rendering, selection, reorder/rotate/normalize/fix, encryption |
| `QpdfDecryptInstrumentedTest.kt` | qpdf decrypt bridge |
| `DocumentStoreInstrumentedTest.kt` | import/copy/cleanup/share/discard |
| `ImageMetadataInstrumentedTest.kt` | EXIF/XMP/IPTC/ICC |
| `AppSettingsInstrumentedTest.kt` | theme/language preferences |
| `LanguageResourcesInstrumentedTest.kt` | every language tag + RTL/LTR |

### The new tests

`InputInstrumentedTest` (8):

```text
tappingOutsideAConvertFieldClearsFocusAndKeepsTheDialog
dpadDownLeavesTheConvertPagesField
dpadUpLeavesAConvertMarginField
dpadDownLeavesAConvertMarginField
dpadDownFromThePagesFieldFocusesAControlNotAnotherField
overflowMenuKeepsTheDocumentRowsInOrder
settingsAndExitSitBelowTheDocumentActions
exitRowStaysEnabledWithADocument
```

`TvInputInstrumentedTest` (7):

```text
dpadWalksTheMenuRowsInOrder
dpadReachesSettingsWithADocumentOpen
dpadReachesExitWithADocumentOpen
dpadDownLeavesTheConvertPagesField
dpadBackClosesTheMenuAndKeepsTheReader
dpadOpensDocumentInfoAndBackReturnsToTheReader
dpadBackDismissesTheConvertDialog
```

### Helpers in `InputInstrumentedTest`

| Helper | Purpose |
| --- | --- |
| `withReader` | launch the empty reader, reset language |
| `withDocument` | write a one-page PDF, `ACTION_VIEW`, wait for Save as enabled |
| `withConvertDialog` | `withDocument` + open overflow + click Convert + wait for title |
| `openOverflowWithPointer` | click the overflow button, wait for the Convert row |
| `menuRowsInOrder` | collect menu captions sorted by `bounds.top` |
| `hideSoftKeyboard` | hide the IME without clearing field focus |
| `hideDialogKeyboard` | hide the IME attached to a dialog (checks `dumpsys`, one Back if needed) |
| `isImeShown` / `shell` | read `mInputShown` / run a shell command through `UiAutomation` |
| `sendDpad` | wait for window focus, inject key, idle, short settle |
| `sendDpadToWindow` | inject a direction while a dialog owns the window |
| `focusAMarginField` | walk Down from Pages until a margin field is focused |
| `editableSummary` | focused + editable nodes for a failure message |
| `sendKeyPair` | separate down/up for focus-ring tests |
| `waitForNode` / `waitForNodeGone` | bounded polling through `TestWait` |
| `findNodeNow` | one scan of every live window, without polling |
| `clickableAncestor` | find the clickable row around a text node |
| `boundsOf` | `Rect` of a node |
| `tapNode` | inject a touch tap at the node centre |
| `hover` | inject a hover move |
| `screenshot` / `ringChange` | pixel comparison for the focus ring |

### Helpers in `TvInputInstrumentedTest`

| Helper | Purpose |
| --- | --- |
| `withPdf` | write a one-page PDF, `ACTION_VIEW`, wait for Save as enabled |
| `openOverflowWithDpad` | focus the overflow button and press Centre |
| `openConvertWithDpad` | walk to Convert and press Centre |
| `reachMenuRow` | walk Down until a caption is focused |
| `walkToCaption` | walk to a target, bounded |
| `walkMenuRows` | record the visited captions in order |
| `settledCaption` | caption stable for ~250 ms |
| `waitForCaption` | poll for an exact caption |
| `sendMenuKey` | key while a popup/dialog owns focus |
| `sendDpad` / `sendKeyPair` | window-focused key injection |
| `isImeVisible` | `WindowInsetsCompat.Type.ime()` visibility |
| `lastFocusWalk` | `" -> "`-joined diagnostic used in messages |

### Fixture values

- One-page fixture → Convert Pages caption `1`, margin fields `0`.
- `sample.pdf` → Convert Pages caption `1-14`.
- `TestPdfWriter.write(file, listOf("Menu fixture"))` / `"TV fixture"`.

### Exact commands

```bat
tools\run-instrumented-tests.bat "com.karako.pdfr.InputInstrumentedTest#dpadDownLeavesAConvertMarginField"
tools\run-instrumented-tests.bat "com.karako.pdfr.TvInputInstrumentedTest#dpadWalksTheMenuRowsInOrder"
```

The script builds `:app:assembleDebug :app:assembleDebugAndroidTest`, installs
the matching ABI split, runs `AndroidJUnitRunner`, and inspects the report for
`FAILURES!!!`, `INSTRUMENTATION_FAILED`, `INSTRUMENTATION_ABORTED` and
`Process crashed` because `am instrument` exits 0 even on failure.

### Current status

- The TV suite is green on `pdfr_tv`: `TvInputInstrumentedTest` 11/11 and
  `TvSupportInstrumentedTest` 4/4.
- The phone `InputInstrumentedTest` is green except for the two margin-field
  tests while they were being reworked; the Pages, menu-order, Settings/Exit and
  tap-outside tests pass on `pdfr_full`.
- `TvInputInstrumentedTest` reports 11 skipped tests on the phone AVD.
- `dpadDownLeavesTheConvertPagesField` passes on both AVDs: the TV hides the IME
  on focus, and the phone hides it in the test before sending Down. See skill 02.
- Two phone-only pitfalls were fixed in the tests: dialogs own the window focus
  (use `sendDpadToWindow`), and the activity token cannot hide a dialog IME
  (use `hideDialogKeyboard`).
