# 01 – Android TV and leanback testing

## When to use this

Use this when an app has to run on a phone **and** on Android TV from the same
APK, and you want tests that prove the TV behaviour instead of only reading the
manifest.

The hard part is not "does the TV build compile". It is:

- the TV and the phone share one APK, so a test must know which form factor it
  is on;
- the TV has no touch screen, so every interaction is a D-pad or a remote key;
- a test that silently passes on a phone while never exercising TV behaviour is
  worse than no test.

---

## Mental model: one APK, two form factors

A single APK can serve both if the TV pieces are additive:

- an extra `LEANBACK_LAUNCHER` intent filter on the same activity;
- a 320x180 banner in a density-independent drawable folder;
- `android.software.leanback` declared as a **not required** feature;
- the touch-screen feature **not** required.

The device decides at runtime which mode it is in. Detect it from the UI mode,
not from the presence of a launcher icon:

```kotlin
val uiMode = context.resources.configuration.uiMode
val isTelevision =
    uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION
```

`UiModeManager.currentModeType` is the other supported check. Prefer the
`Configuration` value inside composables (`LocalConfiguration.current`) so the
value follows configuration changes.

**Rule of thumb:** never branch TV behaviour on a build flag or a product
flavour when the platform already tells you the UI mode. One APK plus runtime
detection keeps the phone and TV builds identical.

---

## Split the tests: manifest vs behaviour

Use two layers.

### Layer 1 – manifest checks (run everywhere)

These are cheap, deterministic and device-independent:

- the leanback launcher intent resolves to the main activity;
- the phone launcher entry still exists;
- the banner is exactly 320x180;
- `supportsRtl` is on;
- the leanback feature is declared optional.

They must run on the phone AVD **and** the TV AVD. They catch packaging
regressions without needing a TV.

### Layer 2 – behaviour checks (TV only)

These need the real television configuration:

- the device reports television UI mode and the leanback feature;
- launching from the leanback intent opens the reader;
- the D-pad moves focus through the toolbar, menu and dialogs;
- Back closes the popup/dialog and leaves the reader alive.

They belong in a separate class. Do **not** put them in the manifest class,
because that class is supposed to pass on a phone.

---

## Skip, do not fail, on the wrong form factor

A TV behaviour test on a phone AVD should be reported as **skipped**, not
failed and not silently passed.

Use JUnit's assumption mechanism:

```kotlin
@Before
fun requireTelevision() {
    assumeTrue(
        "TV input checks need the leanback AVD",
        isTelevision(),
    )
}
```

Why `Assume`:

- the same test APK runs on both AVDs, so the suite stays installable
  everywhere;
- the report distinguishes "not applicable" from "broken";
- a CI job can run the whole test APK on a phone without a special filter.

**Anti-patterns:**

```kotlin
// BAD: silently passes without testing anything.
if (!isTelevision()) return

// BAD: fails the phone run for an environment it cannot satisfy.
assertTrue(isTelevision())
```

`Assume` is the only one that produces the right report.

---

## Launch from the leanback intent

The TV launcher does not send the same intent as the phone launcher. Test the
real path:

```kotlin
val intent = Intent(Intent.ACTION_MAIN)
    .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
    .setPackage(context.packageName)
val resolved = context.packageManager.resolveActivity(intent, 0)
```

Then start the app from that intent and assert the empty reader is on screen.
Do not launch the activity class directly for this case; that would skip the
manifest contract you are trying to prove.

---

## Drive the remote like the remote

`Instrumentation` can inject the same key codes a remote sends:

```kotlin
instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
```

Key codes worth knowing:

| Key | Code | Typical use |
| --- | --- | --- |
| Up / Down / Left / Right | `KEYCODE_DPAD_UP` … | focus traversal |
| Centre / OK / Select | `KEYCODE_DPAD_CENTER` | activate the focused control |
| Enter | `KEYCODE_ENTER` | activate a focused text field or button |
| Back | `KEYCODE_BACK` | close popup/dialog, then leave screen |
| Menu | `KEYCODE_MENU` | open an overflow menu where supported |

For focus-ring tests that need the key-up phase separately, send down and up
yourself with a small delay:

```kotlin
instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
Thread.sleep(80)
instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_UP, keyCode))
```

**Always wait for the app window to own focus before sending a key.** A key sent
during a transition goes to the previous window and the test then measures the
wrong screen.

```kotlin
private fun waitForWindowFocus(scenario: ActivityScenario<*>) {
    repeat(50) {
        var focused = false
        scenario.onActivity { focused = it.hasWindowFocus() }
        if (focused) return
        Thread.sleep(100)
    }
}
```

---

## Assert focus ownership, not pixels

A screenshot cannot tell you whether the accessibility tree thinks a row is
focused. A D-pad bug often looks correct (the ring is painted) while the tree
still reports the previous control.

Assert in this order:

1. the target node **exists**;
2. it is **enabled** where relevant;
3. it **owns focus** (or its caption is the settled caption);
4. the **effect** happened (dialog closed, screen changed).

Prefer captions over coordinates. Coordinates differ between a 1080p phone and
a 1080p TV, and a test that hard-codes a pixel is a future flake.

---

## Settle the UI before the next key

Compose and the accessibility tree update a frame or two after the real focus
change. If you press Down again immediately, you can press into the old focus
target.

Two useful waits:

- **caption stability** – poll the focused caption until it has not changed for
  ~250 ms;
- **node disappearance** – poll until the old node is gone.

```kotlin
private fun settledCaption(timeoutMs: Long = 2000): String? {
    var last: String? = null
    var stableSince = 0L
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        val now = focusedCaption()
        if (now != last) {
            last = now
            stableSince = System.currentTimeMillis()
        } else if (System.currentTimeMillis() - stableSince >= 250) {
            return now
        }
        Thread.sleep(50)
    }
    return last
}
```

Use a fixed `Thread.sleep` only for animation settling, and always comment why.
Polling is better because it is both faster and more tolerant.

---

## Back semantics on TV

Back is consumed in this order:

1. an open popup (overflow menu);
2. an open dialog;
3. the activity.

A TV test should prove that Back closes the top layer **and leaves the layer
below it alive**:

```text
open menu  -> Back -> menu gone, reader still shows the document
open dialog -> Back -> dialog gone, reader still shows the document
```

If the reader also disappears, Back was handled by the activity instead of the
popup/dialog. That is a real regression, not a test artefact.

---

## Checklist

- [ ] One APK, TV support added through manifest + runtime UI-mode detection.
- [ ] Manifest-only tests run on both AVDs.
- [ ] Behaviour tests live in their own class.
- [ ] Behaviour tests `assumeTrue(television)` in `@Before`.
- [ ] Leanback launch is tested through `CATEGORY_LEANBACK_LAUNCHER`.
- [ ] Every key is sent only after the app window has focus.
- [ ] Assertions check focus/caption, not pixel coordinates.
- [ ] The next key is sent only after the caption has settled.
- [ ] Back is tested for the top layer **and** the layer below.
- [ ] Only one AVD is running at a time (see skill 04).

---

## Project specifics (PDFr)

### Devices and AVDs

| Item | Value |
| --- | --- |
| Phone AVD | `pdfr_full` (default `PDFR_AVD`) |
| TV AVD | `pdfr_tv` |
| TV image | newest `android-tv` / `x86_64` image, currently `android-36` |
| TV hardware | 1080p, D-pad + keyboard enabled (`hw.keyboard=yes`) |
| Same APK | yes; TV is an extra launcher filter plus optional features |

Create the TV AVD once:

```bat
tools\create-tv-avd.bat
```

### Test classes

| Class | Runs on | What it proves |
| --- | --- | --- |
| `TvSupportInstrumentedTest` | phone + TV | leanback entry resolves to `MainActivity`, phone launcher entry still exists, banner is 320x180, `supportsRtl` is on |
| `TvInputInstrumentedTest` | TV only (`assumeTrue`) | television UI mode + leanback feature, leanback launch, D-pad through menu/Settings/dialogs, Back behaviour |

`TvInputInstrumentedTest` lives at
`app/src/androidTest/java/com/karako/pdfr/TvInputInstrumentedTest.kt`.

### The real TV menu order (document open)

```text
Share document
Document info
Open document
Save as (PDF)
Convert to PDF…
Fix PDF
Copy all
Reorder pages…
Rotate 180°…
Page size…
Settings…
Exit
```

This order is asserted by `dpadWalksTheMenuRowsInOrder`,
`settingsAndExitSitBelowTheDocumentActions` and
`dpadReachesExitWithADocumentOpen`.

### Exact captions used by the tests

| Meaning | String resource | Rendered value |
| --- | --- | --- |
| Open | `R.string.open_another` | `Open document` |
| Overflow button | `R.string.more_options` | (icon label) |
| Save as (menu) | `R.string.save_as_named` with `"PDF"` | `Save as (PDF)` |
| Share row | `R.string.share_document` | `Share document` |
| Info row | `R.string.document_info` | `Document info` |
| Convert row | `R.string.convert_to_pdf` | `Convert to PDF…` |
| Convert title | `R.string.convert_title` | `Convert to PDF` |
| Convert body | `R.string.convert_body` | (dialog body) |
| Settings row | `R.string.settings_open` | `Settings…` |
| Settings title | `R.string.settings_title` | `Settings` |
| Exit row | `R.string.exit` | `Exit` |
| File properties | `R.string.file_properties` | (section header) |

`Convert to PDF…` is the marker that the overflow menu is open.

### Commands

```bat
tools\stop-emulator.bat
tools\start-emulator.bat pdfr_tv
tools\run-instrumented-tests.bat com.karako.pdfr.TvSupportInstrumentedTest
tools\run-instrumented-tests.bat com.karako.pdfr.TvInputInstrumentedTest
```

One test at a time while iterating:

```bat
tools\run-instrumented-tests.bat "com.karako.pdfr.TvInputInstrumentedTest#dpadWalksTheMenuRowsInOrder"
```

### Current status

- The four original TV tests were verified green on `pdfr_tv`:
  `televisionModeReportsTheLeanbackFeature`,
  `leanbackLauncherIntentStartsTheReader`,
  `dpadOpensSettingsAndBackReturnsToTheReader`,
  `dpadActivatesCancelInTheConvertDialog`.
- Seven new TV tests were added: `dpadWalksTheMenuRowsInOrder`,
  `dpadReachesSettingsWithADocumentOpen`, `dpadReachesExitWithADocumentOpen`,
  `dpadDownLeavesTheConvertPagesField`, `dpadBackClosesTheMenuAndKeepsTheReader`,
  `dpadOpensDocumentInfoAndBackReturnsToTheReader`,
  `dpadBackDismissesTheConvertDialog`.
- `dpadDownLeavesTheConvertPagesField` is currently **red** at its IME
  assertion; see skill 02 for the root cause and the open fix.
