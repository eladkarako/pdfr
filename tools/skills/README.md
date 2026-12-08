# PDFr engineering skills

This folder is a durable, written-down memory of the decisions, reasoning,
rules of thumb, file locations and core handling that shaped the Android TV
work, the instrumented tests and the Node.js helper tooling in this repository.

It is written so the same knowledge can be reused on another Android project.
Each skill file has **one** project-specific section at the very end
(`## Project specifics (PDFr)`). Everything above that heading is deliberately
product-agnostic: it explains the platform behaviour, the failure modes and the
general recipe. The last section pins the idea to this repository with exact
paths, strings, commands and current status.

> Read a skill file top-to-bottom. The general part teaches the concept; the
> final section tells you exactly where it lives in PDFr and what is still
> unfinished.

---

## How to use this folder

| Situation | Start here |
| --- | --- |
| A D-pad or remote key does nothing in a Compose screen | [02 – Compose D-pad focus and IME](02-compose-dpad-focus-and-ime.md) |
| Adding a TV behaviour test or deciding whether a test should skip | [01 – Android TV and leanback testing](01-android-tv-and-leanback-testing.md) |
| Writing a new instrumented test or debugging a flaky one | [03 – Instrumented test authoring](03-instrumented-test-authoring.md) |
| The emulator, AVD, APK split or test runner is fighting you | [04 – Emulator and AVD lifecycle](04-emulator-avd-lifecycle.md) |
| Writing or refactoring a Node.js helper in `tools/` | [05 – Node tooling and adb](05-node-tooling-and-adb.md) |
| The UI janks, a share/cleanup blocks, or Exit misbehaves | [06 – Main thread and lifecycle](06-main-thread-and-lifecycle.md) |
| A label or focus cannot be found in the accessibility tree | [07 – Accessibility tree probing](07-accessibility-tree-probing.md) |

### Suggested reading order

The files build on each other in this order:

```text
01 Android TV and leanback testing
        │
        ├── 02 Compose D-pad focus and IME      (why the remote gets trapped)
        │
        ├── 03 Instrumented test authoring      (how the behaviour is asserted)
        │
        └── 07 Accessibility tree probing       (how the assertion is observed)
                    │
                    └── 04 Emulator and AVD lifecycle   (where it runs)
                                │
                                └── 05 Node tooling and adb (manual probing)
                                            │
                                            └── 06 Main thread and lifecycle
                                                (the product behaviour under test)
```

A minimal reading path for a new contributor is **01 → 02 → 03**. A contributor
who only touches the helper scripts can start at **05**.

---

## The rule that keeps these files useful

Every skill file is split in two:

1. **General, inclusive guidance** — platform behaviour, root causes, recipes,
   checklists and code patterns that apply to any Android/Compose project.
2. **One final `## Project specifics (PDFr)` section** — exact file paths,
   resource names, string values, commands, AVD names, known-good evidence and
   open problems for this repository only.

When the code changes, update the final section. When the platform lesson
changes, update the general part. Do not leak project names, screens or paths
into the general part; that is what keeps the top half portable.

---

## Skill index

| # | Skill | General part covers | Project section pins down |
| --- | --- | --- | --- |
| 01 | [Android TV and leanback testing](01-android-tv-and-leanback-testing.md) | One APK for phone + TV, manifest vs behaviour tests, `Assume` skipping, leanback launch, remote key injection, focus assertions, settling | `pdfr_tv`, `TvSupportInstrumentedTest`, `TvInputInstrumentedTest`, the real menu order, run commands |
| 02 | [Compose D-pad focus and IME](02-compose-dpad-focus-and-ime.md) | Focus system, `onPreviewKeyEvent` vs `onKeyEvent`, why text fields eat arrows, IME intercepting the D-pad, `KeyboardOptions`, keyboard show/hide, composable-modifier gotchas | `DpadFocus.kt`, every text field that applies it, the observed log evidence, the resolved IME fix |
| 03 | [Instrumented test authoring](03-instrumented-test-authoring.md) | Test skeleton, runtime fixtures, window-focus waits, polling over sleeps, actionable assertions, `Assume`, independence, naming | The 13 new tests, their helper functions, fixture values, exact run commands |
| 04 | [Emulator and AVD lifecycle](04-emulator-avd-lifecycle.md) | One-AVD-at-a-time rule, build-before-boot, boot polling, stopping every emulator, device selection, ABI split APKs | `_env.bat`, the three `.bat` guards, `build\app\outputs\...`, ABI version-code suffixes |
| 05 | [Node tooling and adb](05-node-tooling-and-adb.md) | Node-built-ins-only, `.bat` wrappers, `lib/` layout, PowerShell-style CLI parsing, adb helpers, `uiautomator` dumping, private-cache file opening | `tools/lib/*`, `tv-remote.js`, `device-probe.js`, `capture-promo.js`, `open-fixture.js`, `manual-testing.bat` entries 20/21 |
| 06 | [Main thread and lifecycle](06-main-thread-and-lifecycle.md) | What blocks the main thread, `Dispatchers.IO`, `NonCancellable` cleanup, nullable capture across `suspend`, share copies, dedicated single-thread dispatchers for native engines, cache-cleanup races, logging a swallowed failure, `finishAndRemoveTask` + delayed exit | `ReaderViewModel` IO moves and startup cleanup, `MuPdf`/`Qpdf` dispatchers, `Logs`/`PDFr` tag, `exitTask()`, the D-pad keyboard hide, the Save-as divider, the manual Exit check |
| 07 | [Accessibility tree probing](07-accessibility-tree-probing.md) | `uiautomator dump` format, node attributes, focused-row caption problem, bounds/ordering, tap and long-press injection, staleness | `tools/lib/ui.js`, `focusedCaption`, `tv-remote.js dump` output, the Kotlin node helpers |

---

## Current status snapshot

This is the honest state at the time these notes were written. Keep it current.

| Item | State |
| --- | --- |
| Phone AVD tests (`InputInstrumentedTest`, `AccessibilityInstrumentedTest`, `TvSupportInstrumentedTest`) | Green, 109/109; `TvInputInstrumentedTest` skips on the phone AVD. |
| TV AVD tests (`TvInputInstrumentedTest`) | **Green, 11/11** on `pdfr_tv` after the dialog/popup focus waits and the cache-cleanup fix. |
| `dpadDownLeavesTheConvertPagesField` | **Green.** Verified on `pdfr_tv`: the IME stays hidden and Down leaves the Pages field. |
| `showKeyboardOnFocus = false` on TV | **Not sufficient alone.** The IME still appeared when the Convert field took focus, so the field now also hides the IME on focus (immediately and again after 150 ms). |
| Test-side workaround | `hideSoftKeyboard()` before sending a direction makes the Compose handler fire; the general-input tests still use it where a phone IME may be up. |
| Product-side D-pad fix | **Done.** TV fields hide the IME on focus and show it on Centre/Enter; Up/Down move the focus on every device. |
| Cache-cleanup race | **Fixed.** `open()` joins the startup cleanup before importing, an import only removes entries that existed when it started, and `ensureActive()` stops a cancelled import before it deletes. |
| Threading | **Migrated.** `MuPdf` and `Qpdf` use `newSingleThreadContext` dispatchers; `Exit` and the D-pad keyboard hide use coroutine `delay`; the remaining `Handler`/`Thread`/`Executor` sites are gone. |
| Main-thread moves | Saved-path `isFile` stat on IO, plain-text decode on IO and line split on Default (both off the MuPDF thread), sidecar read before the reflow's native block, display name/MIME/timestamps on IO, `DocumentStore.cleanup` takes a keep-set. A cancelled open now closes the native document it had already opened. |
| Lint | **Green, zero errors.** `:app:lintDebug` caught the PNG `tIME` `java.time` crash on API 24-25; `MissingTranslation` is disabled because `TranslationResourcesTest` covers it more precisely. Accepted warnings are listed in `tools/README.md`. |
| Plurals | **Fixed.** Hebrew gained its `two` form, Russian `few`/`many`, Arabic `zero`/`two`/`few`/`many`; Japanese, Korean and the two Chinese folders dropped the unreachable `one` entry. |
| App bundles | **Language splits disabled** (`bundle { language { enableSplit = false } }`), so the runtime language switch can always resolve the chosen language. The launcher icon also has a monochrome layer for Android 13 themed icons. |
| Logging | **Added.** `Logs.kt` writes to logcat under `PDFr`; the previously silent catches (MuPDF cleanup, qpdf rewrite, convert/save/metadata) log before showing the short message. |
| UI-test waits | **Centralised.** `TestWait.until/value/stable` replaced the hand-rolled deadline loops in the three UI suites. |
| Node tooling refactor | `tools/lib/adb.js` added; `lib/ui.js`, `tv-remote.js`, `capture-promo.js` and `open-fixture.js` use it. `tools/lib/diagnostics.js` + `device-probe.js` added with a device-free self-test. |
| `manual-testing.bat` entries 20 and 21 | Wired: 20 = TV remote, 21 = device probe. |
| Commits | Nothing pushed. `26.12.7` work is committed on top of `26.11.30`. Still open: extracting the standalone dialogs out of `ReaderApp.kt` and a `DocumentSession` for the `load()` generation counter (deliberately deferred; both are large, low-risk-payoff refactors). |

---

## Quick command sheet

```bat
:: Phone AVD
tools\stop-emulator.bat
tools\start-emulator.bat
tools\run-instrumented-tests.bat com.karako.pdfr.InputInstrumentedTest
tools\run-instrumented-tests.bat com.karako.pdfr.AccessibilityInstrumentedTest
tools\run-instrumented-tests.bat com.karako.pdfr.TvSupportInstrumentedTest

:: TV AVD (never at the same time as the phone AVD)
tools\stop-emulator.bat
tools\start-emulator.bat pdfr_tv
tools\run-instrumented-tests.bat com.karako.pdfr.TvSupportInstrumentedTest
tools\run-instrumented-tests.bat com.karako.pdfr.TvInputInstrumentedTest

:: Manual TV probe
tools\tv-remote.bat -Action info
tools\tv-remote.bat -Action open -Fixture sample.pdf
tools\tv-remote.bat -Action dump
tools\tv-remote.bat -Action walk -Steps 12
tools\tv-remote.bat -Action key -Keys RIGHT,DOWN,CENTER

:: Device diagnostics (IME / pid / log / focus)
tools\device-probe.bat -Action info
tools\device-probe.bat -Action ime
tools\device-probe.bat -Action pid
tools\device-probe.bat -Action log -Tag PDFrDpad -Lines 40
tools\device-probe.bat -Action selftest

:: JVM tests (no device)
tools\run-unit-tests.bat
```

---

## Maintenance checklist

- [ ] A new test file was added → update the table in **03** and the file list in
      `app/src/androidTest/README.md`.
- [ ] A new text field was added → check it applies `dpadFocusTraversal()` and
      `dpadKeyboardOptions()`, then update **02**.
- [ ] A new helper script was added → put shared code in `tools/lib/`, update
      **05**, and wire a `.bat` wrapper only if a human will run it directly.
- [ ] An AVD guard changed → update **04**.
- [ ] A main-thread fix landed → update **06**.
- [ ] A catch was added that hides an exception → send it through `Logs`,
      then update **06**.
- [ ] The IME/D-pad issue is solved → flip the status rows in this README and in
      **02**, and remove the test-side workaround only if the product fix makes
      it unnecessary.
