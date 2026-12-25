# PDFr tools

Windows helpers for building, installing, testing and documenting PDFr, plus
the generators for the manual-test documents.

Every batch file and script works from the repository root and from `tools\`.
They locate the repository relative to themselves, and the ones that call
Gradle enter the root before building, so neither the starting directory nor a
`..\` in a relative path matters.

Each chapter below covers one tool: how to run it, the variations worth knowing,
and what it leaves behind.

## Before the first run

Make sure `ANDROID_SDK_ROOT` is set (or the SDK is in the default
`%LOCALAPPDATA%\Android\Sdk`). Node.js 18 or newer must be on `PATH`; the
scripts use only built-in modules, so there is nothing to install with npm. The
Windows batch files are thin wrappers that check for `node` and run the `.js`
program next to them. Everything can be overridden:

| Variable | Default | Meaning |
| --- | --- | --- |
| `ANDROID_SDK_ROOT` / `ANDROID_HOME` | auto-detected | Android SDK location |
| `ADB` | `%ANDROID_SDK_ROOT%\platform-tools\adb.exe` | adb binary |
| `EMULATOR` | `%ANDROID_SDK_ROOT%\emulator\emulator.exe` | emulator binary |
| `PDFR_AVD` | `pdfr_full` | AVD to start (override if your AVD has another name) |
| `PDFR_FIXTURES` | `<repo>\build\test-fixtures` | generated fixture folder |

### Quick start

```bat
tools\create-test-avd.bat
tools\start-emulator.bat
tools\install-debug.bat
tools\push-fixtures.bat
tools\manual-testing.bat
```

### Where the tools write

| Path | Contents |
| --- | --- |
| `build\app\outputs\apk\` | APKs and the instrumented test APK |
| `build\test-fixtures\` | generated documents, Gutenberg books and the colour sampler |
| `build\reader-actions\` | `reader-actions.js` screenshots and `window.xml` |
| `build\reader-checks\` | `reader-checks.bat` screenshots and `results.txt` |
| `build\zoom-probe\` | `zoom-probe.js` before/down/mid/late/settled PNGs |
| `build\promo\` | promo screenshots, MP4 and poster |
| `build\logs\` | output of the `__*.cmd` build helpers |

Generated Gradle output lives under `<repo>\build\app`, and release APKs/AABs
are mirrored to `<repo>\build\release` after `assembleRelease` or
`bundleRelease`.

Long-running commands stream their output live and also write it to a log
(`runTee` in `lib\common.js`). stdout and stderr are mirrored as they arrive,
and Ctrl+C or SIGTERM is forwarded to the child, so Gradle, adb and the
emulator stop cleanly instead of leaving an orphan behind. `push-fixtures.js`
and `capture-promo.js` use it for generation, pushes and builds.

## AVDs

### `create-test-avd.bat [name] [ram-mb]`

Creates the phone emulator used by the screenshots, probes and instrumented
tests.

```bat
tools\create-test-avd.bat
```

Variations:

```bat
:: A larger AVD for a machine with more RAM.
tools\create-test-avd.bat pdfr_full 4096

:: Pin an older API or image when a specific level is needed.
node tools\create-test-avd.js -Name pdfr_api36 -Api 36
```

It looks for the SDK in `ANDROID_SDK_ROOT`, `ANDROID_HOME` or
`%LOCALAPPDATA%\Android\Sdk`, then asks `sdkmanager` for the newest
`default`/`x86_64` system image (installed or available) and installs it when
needed. No API level is hard-coded, so the AVD follows the current SDK
automatically. It then creates a Pixel 5 AVD with 1536 MB RAM and a 512 MB SD
card. `-Api`, `-Abi`, `-Tag` and `-Device` override the image and hardware
profile.

Result: an AVD named `pdfr_full` (or the name you passed). Re-running the script
recreates the AVD with the same name, so it is safe to run again after a broken
boot.

### `create-tv-avd.bat [name] [ram-mb]`

Creates the Android TV emulator used for the D-pad and leanback checks.

```bat
tools\stop-emulator.bat
tools\create-tv-avd.bat
tools\start-emulator.bat pdfr_tv
tools\run-instrumented-tests.bat com.karako.pdfr.TvSupportInstrumentedTest
tools\run-instrumented-tests.bat com.karako.pdfr.TvInputInstrumentedTest
```

Stop the phone AVD first: each AVD is a large RAM consumer and the test runner
uses the first connected device. `start-emulator.bat` refuses to add a second
device, and `run-instrumented-tests.bat` refuses to choose between two.

`TvSupportInstrumentedTest` only reads the manifest, so it also runs on the
phone AVD. `TvInputInstrumentedTest` needs television UI mode, starts the reader
from the leanback launcher and drives the D-pad through the overflow menu,
Settings and the Convert dialog; it is reported as skipped on a phone.

It asks `sdkmanager` for the newest `android-tv`/`x86_64` system image (currently
`android-36`, because Android TV does not publish an x86_64 image for every
release) and installs it when needed (a large download on the first run). It
then creates a 1080p TV AVD named `pdfr_tv` and enables the D-pad and a keyboard
in the generated config. Pass `-SkipInstall` to use only an already-installed
image, or `-Name`/`-RamMb` to override the defaults:

```bat
node tools\create-tv-avd.js -Name pdfr_tv -RamMb 2048
```

Result: a TV AVD that runs the same APK as a phone. The leanback launcher entry
is an extra intent filter and the TV features are declared optional, so the
accessibility tests run unchanged: `hw.keyboard=yes` gives them the Tab key.

Both AVD scripts treat `sdkmanager`/`avdmanager` output on stderr as normal
text, so warnings such as the newer SDK tools' `sdkmanager` deprecation notice
do not abort the run.

### `start-emulator.bat [avd]`

Starts an AVD without a snapshot and waits until Android has finished booting.

```bat
tools\start-emulator.bat
tools\start-emulator.bat pdfr_tv
```

The AVD defaults to `PDFR_AVD` (`pdfr_full`). A missing AVD produces the list of
installed AVDs instead of a boot loop. The script refuses to start when adb
already reports a connected device, so a phone and a TV AVD cannot end up
running together: stop the current one first with `tools\stop-emulator.bat`.

Result: an emulator window in the background, and a command prompt that only
returns once `sys.boot_completed` is `1`. The first boot after
`create-test-avd.bat` takes the longest.

### `stop-emulator.bat`

```bat
tools\stop-emulator.bat
```

Sends `adb emu kill` to every connected emulator serial, so a stray second AVD
cannot keep holding RAM. Physical devices are left alone.

Result: the emulator window closes and adb reports no device. Use it after the
instrumented tests or a capture run to release the RAM, and before switching
between the phone and TV AVDs.

### Low-RAM machines

One emulator at a time is the rule everywhere, but a low-RAM host needs one
more: Gradle and the AVD should not hold their heaps at the same time. Build
first, release the daemon, then boot one AVD.

```bat
:: one command: build, stop the daemon, start the AVD, run, stop the AVD
tools\run-instrumented-tests.bat --start-emulator

:: the same steps by hand
gradlew.bat assembleDebug
gradlew.bat --stop
tools\start-emulator.bat pdfr_full
tools\run-instrumented-tests.bat com.karako.pdfr.DocumentStoreInstrumentedTest
tools\stop-emulator.bat
```

- `create-test-avd.bat` defaults to 1536 MB. Drop to 1024 MB
  (`tools\create-test-avd.bat pdfr_full 1024`) when the host swaps; the
  instrumented suite still fits, only the animation-heavy manual checks get
  slower.
- The Gradle daemon keeps roughly 1-2 GB resident. `gradlew.bat --stop` frees it
  immediately; the next build pays a cold start, which is cheaper than swapping
  while an AVD boots.
- Never run `capture-promo.js` or `reader-checks.bat` alongside the instrumented
  suite: each builds or drives an emulator of its own.
- Close Android Studio while a command-line suite runs. Its Gradle daemon and
  the test daemon are separate processes with separate heaps.
- `tools\stop-emulator.bat` sends `adb emu kill` to every connected emulator, so
  a stray second AVD cannot keep the RAM.

## Build and install

### Brand, package and JNI symbol audit

The app was renamed to **PDFr** / `com.karako.pdfr`; treat the old name as
forbidden in anything that ships. After a rename, or before a release, check
every layer, not only the Kotlin sources:

```bat
:: text: code, resources, Gradle, scripts, READMEs
rg -i "<old-name>" -g "!build/**" -g "!.git/**"

:: binaries: JNI entry points must name the current package
"%ANDROID_SDK_ROOT%\ndk\...\llvm-readelf" -s app\src\main\jniLibs\*\libqpdfjni.so ^
  | findstr /i "Java_com_karako_pdfr_ <old-name>"

:: the packaged app
"%ANDROID_SDK_ROOT%\build-tools\<version>\aapt2" dump badging ^
  build\app\outputs\apk\debug\app-x86_64-debug.apk ^
  | findstr /i "package label <old-name>"
```

- `libqpdf` itself contains the standard PDF term for a page-tree node in its
  error messages. That is terminology, not the old brand; do not patch the
  vendored static library for it.
- A stale `.so` is the usual leftover: rebuild `libqpdfjni.so` for every ABI and
  confirm the exported symbols are `Java_com_karako_pdfr_data_Qpdf_*`.
- `app/build/`, `.gradle/` and `build/` are generated. Delete them
  (`tools\__clean_hard.cmd`) when a search only matches an old build output.

### `install-debug.bat [abi]`

Builds and installs the debug APK that the scripts drive.

```bat
tools\install-debug.bat
tools\install-debug.bat arm64-v8a
```

Without an argument the script asks the connected device for
`ro.product.cpu.abi` and installs the matching split. Pass `x86_64`,
`arm64-v8a`, `armeabi-v7a` or `x86` to override it.

Result: `:app:assembleDebug` runs from the repository root, the matching
`app-<abi>-debug.apk` is installed with `adb install -r`, and the app is ready
for `open-fixture.bat` and the reader scripts. It works when started from
`tools\` as well as from the root.

### `__build.cmd`

```bat
tools\__build.cmd
```

Stops the Gradle daemon, runs `clean assembleRelease`, and writes the full log
to `build\logs\__build.log`.

Result: release APKs/AABs in `build\app\outputs\` and a mirror in
`build\release\`. The console shows the same output as the log.

### `__clean_hard.cmd`

```bat
tools\__clean_hard.cmd
```

Removes the project and user Gradle caches, then runs `gradlew clean`. The log
lands in `build\logs\__clean_hard.log`.

Result: the next build downloads dependencies again. Use it when a build fails
in a way that `clean` alone does not fix; expect a slow first build afterwards.

### `__clear_logs.cmd`

```bat
tools\__clear_logs.cmd
```

Deletes the files in `build\logs` and any logs left over from the old layout.

Result: an empty log folder, ready for the next `__build.cmd`,
`__verify_apk.cmd` or `__clean_hard.cmd` run.

### `__verify_apk.cmd [apk]`

```bat
tools\__verify_apk.cmd
tools\__verify_apk.cmd build\app\outputs\apk\release\app-arm64-v8a-release.apk
```

Verifies the signature with `jarsigner` and `apksigner`. Without an argument it
checks `build\app\outputs\apk\release\app-arm64-v8a-release.apk`. The script
finds the newest installed `build-tools`, skips a checker with a warning when it
is unavailable, and writes `build\logs\__verify_apk.log`.

Result: a non-zero exit code and a readable reason when the APK is unsigned or
the certificate is wrong; `[OK]` when both checkers agree.

### `__keystore_generate.cmd`

```bat
tools\__keystore_generate.cmd
```

Runs `__keystore_generate.js` to create or verify `keystore.properties` and the
keystore it points at. Node is looked up on `PATH` first, then in
`tools\node.exe` (where `make_test_files.cmd` downloads it).

Result: a release keystore and a matching `keystore.properties`, or a check of
the existing pair. Keep both files out of version control.

### `build-qpdf-android.js`

Builds the static qpdf library and the JNI bridge for Android, then refreshes
`app\src\main\jniLibs`.

```bat
node tools\build-qpdf-android.js
node tools\build-qpdf-android.js -Abis arm64-v8a -Clean
```

| Option | Default | Meaning |
| --- | --- | --- |
| `-Abis` | all four | `armeabi-v7a`, `arm64-v8a`, `x86`, `x86_64` |
| `-QpdfVersion` | `latest` | qpdf source release; `latest` asks the GitHub releases API |
| `-JpegVersion` | `latest` | libjpeg-turbo source release; same lookup |
| `-AndroidPlatform` | `android-24` | minimum API used by the NDK build |
| `-Ndk` | `ANDROID_NDK_ROOT` | NDK location |
| `-Sdk` | `ANDROID_SDK_ROOT` / `ANDROID_HOME` | SDK location |
| `-Clean` | off | rebuild the work tree from scratch |
| `-SkipDownload` | off | reuse the sources in `build\qpdf\src` |

`latest` queries `api.github.com/repos/<owner>/<repo>/releases/latest`, ignores
pre-releases and logs the resolved version. When GitHub is unreachable, or the
tag is not a plain `x.y.z`, the script falls back to the version pinned in the
script (`12.4.4` for qpdf, `3.2.2` for libjpeg-turbo) so an offline build still
works. Export `GITHUB_TOKEN` to raise the unauthenticated API rate limit. Pass
an explicit version, for example `-QpdfVersion 12.4.3`, to pin a build.

Result: a stripped `libqpdfjni.so` per ABI in
`app\src\main\jniLibs\<abi>\`, plus the CMake work tree under `build\qpdf\`.
Rebuild the app afterwards; the JNI bridge is what exposes qpdf to Kotlin.
MuPDF is not built here: the app links the `com.artifex.mupdf:fitz` AAR from
Maven, so its version is bumped in `app/build.gradle.kts`.

## Tests

### `run-unit-tests.bat [class[#method]]`

Runs the JVM tests and prints the report path.

```bat
tools\run-unit-tests.bat
tools\run-unit-tests.bat com.karako.pdfr.data.AppSettingsTest
tools\run-unit-tests.bat com.karako.pdfr.data.PageRangesTest#parsesRanges
```

The optional argument is passed to Gradle as `--tests`, so a class or a single
`Class#method` both work. No device is needed.

Result: `:app:testDebugUnitTest` runs from the repository root,
`build\app\reports\tests\testDebugUnitTest\index.html` holds the report, and the
script exits non-zero on a failure.

### Android lint (`gradlew :app:lintDebug`)

Not wrapped by a script because it needs no arguments. It checks the debug
variant and fails on errors.

```bat
cmd /c "gradlew.bat :app:lintDebug --console=plain"
```

Current state: zero errors. `MissingTranslation` is disabled in
`app/build.gradle.kts` because `TranslationResourcesTest` already fails the
build when a full translation misses a base string, and it understands that
`values-en-rGB`, `values-fr-rCA` and `values-b+es+419` are deliberate partial
overlays; lint reports every base string as missing in `en` because of the
British overlay alone.

The remaining warnings are accepted: en-dash typography in the translations, the
`many` quantity for Spanish/French/Portuguese (it only applies past a million
pages), two strings that could be plurals, newer Gradle/dependency versions, the
API-33-only `localeConfig` attribute, the `values-iw`/`he` alias, and the two
Compose dialog-height reads that use `screenHeightDp` instead of the window
container size. `res/xml/network_security_config.xml` carries a `tools:ignore`
with its rationale instead of leaving two blanket warnings.

### `run-instrumented-tests.bat [class] [--start-emulator]`

Builds the app and test APKs, installs both, and runs `AndroidJUnitRunner` on
the device.

```bat
tools\run-instrumented-tests.bat
tools\run-instrumented-tests.bat com.karako.pdfr.AccessibilityInstrumentedTest
tools\run-instrumented-tests.bat com.karako.pdfr.TvSupportInstrumentedTest
tools\run-instrumented-tests.bat com.karako.pdfr.TvInputInstrumentedTest
```

The class filter maps to `am instrument -e class`. The script uses the first
connected device, so it refuses to run when more than one is attached: keep one
phone or TV AVD running and stop it before starting the other. `--start-emulator`
starts the AVD only after the build and stops the Gradle daemon first, so Gradle
and the emulator do not compete for RAM; without it, the script fails early with
a hint when no device is attached.

The build runs from the repository root, so the script also works when started
in `tools\`. It inspects the runner's own report (`FAILURES!!!`,
`INSTRUMENTATION_FAILED`, `INSTRUMENTATION_ABORTED`, `Process crashed`) because
`adb shell am instrument` returns 0 even when a test fails.

Result: `[OK] Instrumented tests passed.` with exit code 0, or `[FAIL]` with a
suggestion to re-run a single class. The APKs stay installed on the device.

### `reader-checks.bat [-Section ...]`

Automated on-device regression checks for the reader.

```bat
tools\reader-checks.bat
tools\reader-checks.bat -Section text
tools\reader-checks.bat -Section empty,text,selection,metadata,exit
tools\reader-checks.bat -Section gestures -SkipRoot
```

Sections: `empty`, `text`, `selection`, `metadata`, `gestures`, `exit`
(default `all`). It checks the disabled toolbar with no document, plain-text
defaults and toggles, native selection plus the Copy/Copy all touch menu, the
editable info dialog, and pinch behaviour. Selection is long-pressed in the
wrapped, paged and horizontally scrolled layouts, and the clipboard is read
back through the filename field: Copy must yield one word, while Copy all must
start at the first line, skip line numbers and reach `L040` of `long.txt`,
which is taller than the viewport. A check also proves the two copies read
back different text, so a stale field cannot make both pass.

Reads Compose through `uiautomator dump --windows` (the text context menu is its
own popup window, so the app and popup hierarchies are merged) and compares
screenshots for the pixel-only checks. A long press is injected as one
`input swipe x y x y 1500`: separate `input motionevent` calls each start a new
gesture, so Compose ends the hold immediately and never begins a selection.
`-SkipRoot` avoids an `adb root` restart
that can resize the viewport between screenshots; `-KeepOpen` leaves the app on
whatever the last check opened. Screen coordinates default to 1080x2340; use
`-ScreenWidth`, `-ScreenHeight` and `-EventDevice` on another device.

If `build\test-fixtures` was removed by a clean, the script regenerates the
documents it opens - `sample.pdf`, `notes.txt` and `long.txt` - before the first
check, without downloading the Gutenberg books.

Result: `build\reader-checks\results.txt` plus the screenshots, and a non-zero
exit code on any failure. The gesture section needs adb root, exactly like
`zoom-probe.js`; the other sections also run on a retail device.

### `reader-actions.js <action>`

Drives the single-finger reader actions and captures screenshots. It sends
`adb shell input` events, so it needs no root and works on a normal device.

```bat
tools\open-fixture.bat sample.pdf
node tools\reader-actions.js -Action long-press
```

Actions, grouped by what they exercise:

| Group | Actions |
| --- | --- |
| Page menu and selection | `long-press`, `tap`, `select-all`, `copy` |
| Overflow menu and dialogs | `menu`, `menu-mirror`, `info`, `metadata`, `metadata-apply` |
| Text and plain-text toggles | `text-size`, `text-size-apply`, `toggle-single-page`, `toggle-line-wrap`, `toggle-align-right`, `toggle-line-numbers` |
| Settings | `settings`, `theme-system`, `theme-light`, `theme-dark`, `theme-amoled`, `language`, `language-hebrew`, `language-system` |
| Inspection | `scroll`, `screenshot`, `list` |

Useful variations:

```bat
:: Keep runs side by side.
node tools\reader-actions.js -Action info -Prefix sample-info

:: Tap somewhere else (screen fractions).
node tools\reader-actions.js -Action long-press -X 0.5 -Y 0.3

:: A phone with another toolbar layout.
node tools\reader-actions.js -Action menu -MenuX 0.93 -MenuY 0.06

:: List what the current screen exposes when a label cannot be found.
node tools\reader-actions.js -Action list

:: Switch the UI to any offered language, from any current UI language.
node tools\reader-actions.js -Action language -Language pt-BR

:: Clear the override and follow the system language again.
node tools\reader-actions.js -Action language -Language system
```

The menu actions find the visible **Select all**, **Copy**, **Document info**,
**Text size** or toggle label through `uiautomator`, so they do not hard-code a
pixel position. Theme actions match both the English and Hebrew labels. The
`language` action reads the combo's current caption to open it and then taps the
row by its native name, so it works after any earlier language switch; its
`-Language` values are `system`, `en`, `en-GB`, `he`, `ar`, `fr`, `fr-CA`, `de`,
`es`, `es-419`, `pt`, `pt-BR`, `ru`, `ja`, `zh-CN`, `zh-TW`, `ko` and `hi`.
`-ScreenWidth`/`-ScreenHeight` match the coordinates to the device.

Result: a PNG (and, for menu actions, the `window.xml` used to find the button)
in `build\reader-actions\`. Check that:

- the long-press menu shows only **Select all** and nothing is highlighted before
  it is tapped;
- after Select all, every text line on the page is highlighted and only **Copy**
  remains;
- Copy empties the clipboard toast and dismisses the menu;
- on plain text the touch menu offers only Copy and Copy all, the line numbers
  are never copied, and Copy all copies the whole document even when the
  selection is a few words;
- the metadata editor keeps its draft when dismissed and shows Apply/Cancel at
  the top, and Apply reloads with the edited name;
- the text-size dialog stays inside 5-40 pt and applies to EPUB/Markdown but not
  to a PDF;
- the info and metadata dialogs scroll and never cover more than three quarters
  of the screen;
- the page bar stays under the toolbar without fading, follows the UI language
  by default and can be forced LTR or RTL from **Settings…**;
- the settings dialog lists the four themes in the required order and switches
  the palette as soon as a row is tapped;
- switching to עברית mirrors menus, dialogs and the page bar while the main
  toolbar stays left-to-right; plain text and PDF pages keep their own
  direction;
- the language combo aligns the English name and native name columns, and a
  switch to any of the other languages reloads with translated captions
  (Japanese and Chinese keep their own left-to-right layout).

### `zoom-probe.js <action>`

Records what the reader looks like before, during and after a two-finger
gesture, then scores how much the reading area changed between `late` and
`settled`.

```bat
tools\start-emulator.bat
tools\install-debug.bat

:: Fixed-layout PDF: pinch around the title of page 3.
tools\open-fixture.bat sample.pdf
node tools\zoom-probe.js -Action pinch-out -CenterY 0.17

:: Reflowable text: pinch, then pan with two fingers.
tools\open-fixture.bat notes.txt
node tools\zoom-probe.js -Action pinch-out
node tools\zoom-probe.js -Action pan

:: Back to 100% and sharpen.
node tools\zoom-probe.js -Action pinch-in -StartGap 780 -EndGap 120
```

Actions: `pinch-out`, `pinch-in`, `pan`, `double-tap`.

| Option | Default | Meaning |
| --- | --- | --- |
| `-CenterX` / `-CenterY` | `0.5` / `0.45` | gesture midpoint, as screen fractions |
| `-StartGap` / `-EndGap` | `280` / `620` | finger distance for a pinch |
| `-Gap` | `420` | finger distance for a pan |
| `-StartY` / `-EndY` | `1700` / `900` | pan start and end |
| `-Steps` | `8` | intermediate events |
| `-SettleMs` | `700` | wait for the deferred render |
| `-LateDelayMs` | `400` | delay before the `late` frame |
| `-OutDir` / `-Prefix` | `build\zoom-probe` / `zoom` | output location and name |
| `-EventDevice` | `/dev/input/event2` | multitouch device |
| `-ScreenWidth` / `-ScreenHeight` | `1080` / `2340` | device size |
| `-SkipRoot` | off | skip `adb root` when adbd is already root |

The pinch and pan actions use Linux multitouch events, which is the only way adb
can press two fingers at once. They need `adb root`, which works on an emulator
(and on debuggable engineering builds), not on a retail phone.

Result: `-before`, `-down`, `-mid`, `-late` and `-settled` PNGs in
`build\zoom-probe\`. Check that:

- `down` still shows the old size, while `mid` already shows the page enlarged
  under the fingers (live resize, not a snap after the gesture);
- the touched point stays in place between `down` and `mid`;
- `late` and `settled` score as stable (mean under 1.5, fewer than 2% of sampled
  pixels changed): the debounced bitmap/reflow landed at exactly the live size.
  The toolbar and the fading page badge are excluded from the comparison;
- a two-finger `pan` moves the content without changing its size.

Reflowable documents repaginate when the deferred layout lands after the finger
lift, so `late` (still the old pages, scaled) and `settled` (new pagination)
differ by design. Use fixed-layout `sample.pdf` for the no-jump check; for
reflowable text, confirm that the content under the midpoint stays put during
the gesture and that scrolling afterwards feels normal.

Use `-SkipRoot` when adbd is already root (the usual emulator state). Plain
`adb root` can restart adbd, resize the viewport for a frame and trigger an
extra reflow, which looks like a jump between `before` and `down`.

Moving `-CenterX` away from 0.5 is the quickest way to confirm a pinch anchors
on the midpoint between the fingers instead of drifting towards the starter
finger. The same actions are available from `manual-testing.bat` as option 11.

### `gestures.js <gesture>`

Sends reader gestures to the connected device.

```bat
node tools\gestures.js pinch-out
node tools\gestures.js double-tap
```

Gestures: `pinch-out`, `pinch-in`, `double-tap`, `select-word`, `swipe-up`.
Options: `-EventDevice`, `-ScreenWidth`, `-ScreenHeight`, `-Steps`.

The pinch gestures use Linux multitouch events, which is the only way adb can
press two fingers at once. They need `adb root`, which works on an emulator (and
on debuggable engineering builds), not on a retail phone.

Coordinates default to a 1080x2340 phone/AVD. Override `-ScreenWidth` and
`-ScreenHeight` for another device. The multitouch device defaults to the
emulator's `/dev/input/event2`; use `adb shell getevent -lp` to find another:

```bat
node tools\gestures.js pinch-out -ScreenWidth 1440 -ScreenHeight 3120
adb shell getevent -lp
```

Use the event device whose name contains `multi_touch`.

Result: the gesture plays on the device. Nothing is written to disk; use
`zoom-probe.js` when you want screenshots and a stability score, or
`reader-actions.js` for the single-finger menu actions.

## Device probes

### `tv-remote.bat` / `tv-remote.js`

Drives a television remote and reads the focus back. It is the fastest way to
answer "what does the remote think is focused right now" without running a test.

```bat
tools\tv-remote.bat -Action info
tools\tv-remote.bat -Action open -Fixture sample.pdf
tools\tv-remote.bat -Action dump
tools\tv-remote.bat -Action dump -All
tools\tv-remote.bat -Action walk -Steps 12
tools\tv-remote.bat -Action key -Keys RIGHT,DOWN,CENTER
tools\tv-remote.bat -Action stop
```

| Action | What it does |
| --- | --- |
| `dump` | prints the focused control; `-All` also lists every labelled node |
| `walk` | presses Down `-Steps` times, prints the focused caption after each |
| `key` | presses `-Keys` in order, prints the caption after each |
| `open` | pushes `-Fixture` into the app cache and sends `ACTION_VIEW` |
| `stop` | force-stops `com.karako.pdfr` |
| `info` | serial, SDK, `ro.build.characteristics`, TV/non-TV, focused caption |

Keys: `UP`, `DOWN`, `LEFT`, `RIGHT`, `CENTER`/`OK`/`SELECT`, `ENTER`, `BACK`,
`TAB`, `MENU`, `HOME`, `PLAYPAUSE`, `INFO`, or any `KEYCODE_*` name. Defaults:
`-Fixture sample.pdf`, `-Steps 10`, `-DelayMs 400`, `-WaitMs 2500`. It uses the
single connected device and refuses to guess when more than one is attached.

`open` copies the fixture into the app's cache with `run-as`, so it needs a
debuggable build (the debug APK is). The `file://` URI and `ACTION_VIEW` are the
same path the "Open with" menu uses.

The same actions are available from `manual-testing.bat` as option 20.

### `device-probe.bat` / `device-probe.js`

Wraps the one-line adb checks a focus or D-pad investigation needs, so the
answer is repeatable and the parsing is tested.

```bat
tools\device-probe.bat -Action info
tools\device-probe.bat -Action ime
tools\device-probe.bat -Action pid -Package com.karako.pdfr
tools\device-probe.bat -Action log -Tag PDFrDpad -Lines 40 -Clear
tools\device-probe.bat -Action focus
tools\device-probe.bat -Action selftest
```

| Action | What it does |
| --- | --- |
| `info` | serial, model, SDK, ABI, `ro.build.characteristics`, TV/non-TV |
| `ime` | `mInputShown`, `mShowRequested`, `mCurMethodId`, `mServedView`, plus a warning when the IME is up |
| `pid` | `pidof` for `-Package`, or "not running" |
| `log` | last `-Lines` of `logcat -d`; `-Tag` filters, `-Clear` clears first |
| `focus` | focused caption through `uiautomator` |
| `selftest` | checks `lib\diagnostics.js` parsers without a device |

`-Action ime` is the one to run first when a remote cannot leave a text field:
an IME that is up consumes `DPAD_UP`/`DPAD_DOWN` before Compose sees them.

The same probes are available from `manual-testing.bat` as option 21.

## Fixtures and device files

### `make_test_files.cmd`

Generates the documents used for manual testing into
`build\test-fixtures\` (`../build/test-fixtures/` from the script's point of
view).

```bat
tools\make_test_files.cmd
tools\make_test_files.cmd --out build\my-fixtures --pages 30 --no-gutenberg
```

Everything except the encrypted PDF is produced with Node's built-in modules.
The encrypted PDF needs `qpdf` on `PATH` or next to the script.
`make_test_files.cmd` downloads Node and qpdf into `tools\` when they are
missing from the folder or `PATH`, and uses `curl` and `7z`.

Options:

```text
--out DIR                output directory (default: <repo>/build/test-fixtures)
--pages N                number of pages in sample.pdf (default 14)
--password TEXT          password for dummy-encrypted.pdf (default secret)
--no-encrypted           skip dummy-encrypted.pdf
--no-gutenberg            skip the Project Gutenberg downloads
--gutenberg-timeout MS   per-download timeout in milliseconds (default 30000)
```

Output:

| File | Contents |
| --- | --- |
| `sample.pdf` | 14 letter-size pages labelled `Sample page 1` ... `Sample page 14`. |
| `dummy.pdf` | A one-page PDF. |
| `dummy-encrypted.pdf` | A one-page PDF encrypted with AES-256 (password `secret`). |
| `notes.txt` | Plain text with long lines, indentation and literal angle brackets. |
| `README.nfo` | A small ASCII-art readme that exercises the `.nfo` plain-text path. |
| `book.text` | Long reflowable paragraphs for the `.text` plain-text path. |
| `alice.epub` | A minimal two-chapter EPUB 3 book. |
| `sample.cbz` | Three solid-colour PNG pages. |
| `guide.md` | Markdown headings, lists, a link, a code block, a quote and a long paragraph. |
| `guide.markdown` | Same content with a suffix MuPDF does not know, to exercise the temporary `.md` alias. |
| `config.yaml` | A small YAML file, opened through the temporary `.txt` text path. |
| `main.c` | A small C source file, also opened as plain text. |
| `image.png` | A 480x320 solid-colour image, one page when opened. |
| `image.ppm` | A 480x320 binary PPM, exercising the PNM/PAM handler. |
| `gutenberg/` | Public-domain EPUB, TXT and HTML books from Project Gutenberg, plus `SOURCES.txt` listing each URL and eBook id. |
| `gutenberg/gutenberg-color.pdf` | Six colourful A4 pages built from Project Gutenberg excerpts, used for screenshots and promo recordings. |

The generated PDFs are real, text-extractable documents (base-14 Helvetica), so
selection, reordering, rotation and qpdf linearization all work on them.

Gutenberg fixtures:

| File | Book | Format |
| --- | --- | --- |
| `alice-gutenberg.epub` | *Alice's Adventures in Wonderland* | EPUB |
| `pride-and-prejudice.epub` | *Pride and Prejudice* | EPUB with images |
| `sherlock-holmes.txt` | *The Adventures of Sherlock Holmes* | plain text |
| `yellow-wallpaper.html` | *The Yellow Wallpaper* | HTML |

They are public-domain works downloaded from `https://www.gutenberg.org/`. Each
file's source URL is recorded in `gutenberg/SOURCES.txt`. Downloads are skipped
(with a warning) when offline, so fixture generation still succeeds without a
network.

Result: the documents above in the chosen folder. `push-fixtures.bat` copies
them to the device, and `open-fixture.bat` opens one by name.

### `fetch-gutenberg.js`

The standalone Node.js equivalent of the Gutenberg part of the generator. It
uses only the standard library.

```bash
node tools/make_test_files.js --out build/test-fixtures
node tools/fetch-gutenberg.js --out build/test-fixtures/gutenberg
```

Variations: `--list` prints the known books, `--only <slug>` downloads one
(`alice`, `pride`, `sherlock`, `yellow`). The JavaScript generator also
downloads the Gutenberg books itself unless you pass `--no-gutenberg`.

Result: the same `gutenberg/` folder and `SOURCES.txt`, without the full fixture
generator.

### `push-fixtures.bat [-SkipGenerate] [-NoGutenberg] [-Source DIR] [-Dest PATH]`

Generates the fixtures and copies them to the device's shared Downloads folder.

```bat
tools\push-fixtures.bat
tools\push-fixtures.bat -SkipGenerate
node tools\push-fixtures.js -NoGutenberg
```

It runs `make_test_files.js` into `PDFR_FIXTURES` (default
`build\test-fixtures`), creates `/sdcard/Download/pdfr-fixtures/`, and pushes
every file individually, including `gutenberg/`. After each push it reads the
size back from the device and fails when it differs, so a truncated transfer
cannot pass silently. It then asks MediaStore to scan the files and checks the
rows, warning (without failing) when indexing has not caught up yet. A `-Dest`
outside `/sdcard` or `/storage/emulated/0` is refused, because a private path
would defeat the point.

The full run is streamed to the console and appended to
`build\logs\push-fixtures-<timestamp>.log`, so a slow Gutenberg download or a
stalled transfer can be inspected while it runs.

Result: the fixtures are on shared storage and visible in the device's
Downloads and in the app's picker. The encrypted PDF password is `secret`.

### `open-fixture.bat <name-or-path> [mime-type]`

Copies a fixture to shared storage, verifies it, then opens it in PDFr.

```bat
tools\open-fixture.bat sample.pdf
tools\open-fixture.bat notes.txt text/plain
tools\open-fixture.bat C:\docs\paper.pdf
tools\open-fixture.bat -Method picker gutenberg\gutenberg-color.pdf
```

The name is looked up in the current directory, the repository root and
`PDFR_FIXTURES`, so both `sample.pdf` and `build\test-fixtures\sample.pdf`
work from the root or from `tools\`. A file outside the fixture folder is
copied to `/sdcard/Download/pdfr-fixtures` under its own name. The MIME type is
guessed from the extension unless you pass one.

The file is pushed to shared storage, never to the app's private cache, and the
size is verified before opening. The preferred route sends the app a
`content://com.android.externalstorage.documents/...` URI for that file. If the
platform refuses the grant, the script restarts PDFr and drives the system
picker: **Open document**, **Show roots**, **Downloads**, the fixture folder,
then the file. Success means the page field is still on screen after a short
settle, so the toolbar that composes during a refused read cannot be mistaken
for an opened document; an error pane falls back to the picker instead. The
picker tap is retried once because a tap during the launch animation can be
swallowed. `-Method intent` or `-Method picker` forces one route.

Result: PDFr opens the fixture in the reader, and the same file stays in the
device's Downloads for a manual open. Run it before any `reader-actions.js`,
`zoom-probe.js` or `reader-checks.bat` action that needs a document.

### `show-cache.bat`

```bat
tools\show-cache.bat
```

`run-as` listing of `cache/documents`, including the per-import folders.

Result: the cache file names and sizes. Use it after reordering, rotating,
converting, resizing pages or fixing: the new copy should be there and the
replaced one should be gone.

### `logcat-app.bat`

```bat
tools\logcat-app.bat
```

Prints the last 400 log lines for the app PID, or recent `AndroidRuntime`
crashes when the process is not running.

Result: a readable excerpt on the console. Useful after a failed conversion, a
native qpdf/MuPDF error, or a crash that does not reach the UI.

## Manual walkthrough

### `manual-testing.bat`

Interactive menu for the scenarios below.

```bat
tools\push-fixtures.bat
tools\manual-testing.bat
```

The menu covers pushing fixtures, opening each format, zoom probes, selection,
the overflow mirror, promo capture, settings, every offered language, the TV
banner and the cache/log helpers. Choose a number and follow the prompt.

Result: the chosen scenario runs on the connected device. The checklist below is
the same route, in order, for a full manual pass:

1. **Open a PDF** - `sample.pdf` shows 14 pages and the page indicator.
2. **Double-tap zoom** - glides from 100% to 200%, 400%, 600%, then back to
   100%. Every intermediate value is allowed.
3. **Pinch zoom** - two-finger spread clamps at 600%, pinch together clamps at
   100%. Single-finger scrolling still works while zoomed. `zoom-probe.js`
   records the sequence for later inspection.
4. **Text selection** - long-press anywhere on a page to open the page menu,
   choose **Select all**, and check that every text block (including footers)
   is highlighted and that **Copy** appears. Tapping the page dismisses it.
   `reader-actions.js -Action select-all` repeats this automatically.
5. **Reorder pages** - overflow menu -> Reorder pages -> `1-3,7,9-14,3` on
   `sample.pdf` produces an 11-page `sample (reordered).pdf`. `show-cache.bat`
   should show the new name; the old cache file is gone. Pages not listed are
   deleted, so the result keeps only page 1-3, 7, 9-14 and then page 3 again.
6. **Rotate 180°** - overflow -> Rotate 180° -> keep the full range to turn every
   page upside down, or enter `2,4` to rotate only those pages.
7. **Convert to PDF** - overflow -> Convert to PDF (formerly Normalize) ->
   choose options and apply. qpdf writes `... (converted).pdf`; the new copy
   opens with the same page count. With **Linearize** selected the first 8 KiB
   of the file should contain `/Linearized`; with **PDF/A-2b** selected it
   should contain `/GTS_PDFA1` and `pdfaid:part`. Try a run with image
   optimisation and JPEG quality 70 to confirm the images still render.
8. **Fix PDF** - overflow -> Fix PDF -> qpdf writes `... (fixed).pdf` and opens
   it with the same content. With no document open, the overflow menu offers
   only **Fix PDF**; choosing it opens the picker and repairs the selected PDF
   as soon as it loads. The entry is absent for plain text, EPUB, images and
   other non-PDF documents.
9. **Encrypted PDF** - open `dummy-encrypted.pdf`, password `secret`. Reorder,
   rotate, convert or fix it; the replacement opens without a password.
10. **TXT reading** - open `notes.txt`, `README.nfo` or `book.text`. The custom
    plain-text view shows one continuous page, line numbers and wrapped lines;
    the overflow menu starts with **Copy all**, then a divider, then the
    settings: single page, line wrap, alignment, line numbers, text size and
    monospace. Long-press selects the text on one line and shows a touch menu
    with **Copy** (the selection, greyed out when empty) and **Copy all** (the
    whole document, whatever is selected); there is no **Select all**. Text
    size is 5-40 pt and starts at 12 pt.
11. **Plain-text toggles** - turn single page off to page the text vertically;
    turn line wrap off to pan long lines horizontally; turn align right on to
    move both the text and the line-number gutter to the right side; turn line
    numbers off to hide the gutter. Options survive rotation and the next file.
12. **EPUB reflow** - open `alice.epub`; the text fills the reader width and
    text size enlarges the layout. Pinch and double-tap are disabled for
    reflowable documents; use the menu's text size instead.
13. **Markdown** - open `guide.md`; headings, lists and paragraphs should
    reflow. `guide.markdown` also works through the temporary `.md` alias.
    Office files (DOCX/XLSX/PPTX/HWPX) are not supported.
14. **Source and config text** - open `config.yaml` and `main.c`; both should
    reflow as monospace plain text. Copy `notes.txt` to `notes.xyz` and open it:
    the unknown suffix must fall back to text detection. JSON, CSV, TSV, shell
    scripts and other source files use the same path.
15. **Images and PNM** - open `image.png` and `image.ppm`; each is a one-page
    document that stays sharp when zoomed.
16. **Metadata editor** - tap the **i** button. Filename, extension and every
    metadata field the document already has are editable; dates use
    `yyyy-MM-ddThh:mm:ss` and have date/time pickers. Clearing a field removes
    its value. **Apply** rewrites the cache file and reloads it; **Cancel**
    discards the draft; dismissing the dialog keeps it for the next open.
    Share and Save as use the edited name and timestamp.
17. **Save as** - with any document open, tap the middle **Save** button, pick a
    destination, and confirm the copy has the same name, extension and content.
    Re-download the saved file and check that its modified time matches the
    source where the provider supports timestamps.
18. **Gutenberg samples** - open a book from `gutenberg/`: EPUB, plain text and
    HTML should all render and reflow.
19. **Page bar** - scroll to the end of `sample.pdf`. The page field should
    change to the last page as soon as that page occupies most of the screen,
    not after the previous page has completely left. The current number is
    centred, the total is slightly larger and centred in its slot, and the jump
    icon uses the normal text colour. Type a page number and press the jump
    button; tap into the field on another page and scroll without dismissing the
    keyboard: the field must keep showing the real page. Tap the reader once to
    commit the value and drop the keyboard. In **Settings… → Page bar direction**
    try **Follow language**, **Left-to-right** and **Right-to-left**; the buttons
    and the page field mirror, while the toolbar above never does. Hold a page
    button: it stays visibly pressed until release, then activates.
20. **Rotation / process death** - rotate while reading, then enable
    "Don't keep activities" in Developer options and reopen. The file, page and
    monospace state should be restored.
21. **Overflow mirror** - open any document and tap the overflow button. The
    first four entries are the toolbar actions in the same left-to-right order:
    **Share**, **Document info**, **Open**, **Save as**, each with its
    leading icon, followed by a divider and the document actions. With no
    document open the mirrored entries are disabled except **Open**.
    `reader-actions.js -Action menu-mirror` captures the menu.
22. **Promo capture** - `capture-promo.js` rebuilds, generates the colourful
    Gutenberg sampler, records the screenshots and MP4, and composes the poster.
    Check that `gutenberg-color.pdf` opens with six A4 pages of readable text
    and that the poster shows the chosen screenshots without stretching.
23. **Page size** - open `sample.pdf` and choose overflow -> **Page size…**.
    Keep the default full range and A4: the new `sample (page size).pdf` opens
    with every page box at 595.28 x 841.89 pt while the text stays where it was.
    Repeat with `2-3` and A5 to resize only those pages, and with a custom
    size in each unit (mm, cm, in, pt, px, em) to check the point summary.
    Open `image.png`, choose **Page size** and confirm the image is fitted and
    centred on the chosen sheet. The entry is absent for EPUB, CBZ and text.
24. **Exit** - the overflow menu ends with a divider, **Settings…** and **Exit**,
    with or without a document open. Choosing Exit removes the task from recents
    and stops the process: `adb shell pidof com.karako.pdfr` prints nothing
    afterwards.
25. **Theme** - overflow -> **Settings…** -> **Theme**. The four rows are ordered
    **Same as system**, **Light**, **Dark**, **AMOLED black**. A row applies
    immediately: Light stays light with the device in dark mode, Dark uses grey
    surfaces, and AMOLED black uses pure black backgrounds and surfaces. The
    status/navigation bar icons stay readable in each mode. Reopen the app and
    the choice is still there. `reader-actions.js -Action theme-amoled`
    captures the result.
26. **Language** - overflow -> **Settings…** -> **Language**. The language row is
    a closed combo box: it shows the current choice, and opening it lists every
    language as two aligned columns, English name and the language's own name,
    so a row can be recognised whichever UI language is active. The picker and
    `xml/locales_config.xml` are generated from the `values-*` folders, so a new
    translation appears without editing a list. Hebrew is stored as the modern
    `he` tag even though its resource folder keeps Android's legacy `iw`
    qualifier. Choosing **עברית** reloads the activity and the menus, dialogs
    and page bar become Hebrew with a right-to-left layout; the toolbar keeps
    Share → Info → Open → Save → Menu left-to-right, and `notes.txt` still
    starts left-aligned unless **Align right** is on. The same reload happens
    for **English**, **English (United Kingdom)**, **Arabic**, **French**,
    **French (Canada)**, **German**, **Spanish**, **Spanish (Latin America)**,
    **Portuguese**, **Portuguese (Brazil)**, **Russian**, **Japanese**,
    **Chinese (China)**, **Chinese (Taiwan)**, **Korean** and **Hindi**.
    **System default** clears the override. `reader-actions.js -Action language
    -Language ja` (any tag from the list, plus `system`) drives the combo from
    the current UI language; `-Action language-hebrew` and `-Action
    language-system` remain shortcuts, and `manual-testing.bat` option 19
    prompts for any tag.
27. **Keyboard and mouse** - with a hardware keyboard, Tab moves through the
    toolbar in Share, Info, Open, Save, Menu order in every language (the
    toolbar does not mirror), and then into the reader and dialogs; Shift+Tab
    reverses it. The focused button gets a primary-coloured ring, hovering with
    a mouse shows the same ring, and pressing shows a coloured ripple. Arrow keys
    work in the settings and metadata dialogs.
28. **Android TV** - install the same APK on a TV or the TV emulator. PDFr
    appears in the leanback launcher with its 320x180 banner, the D-pad moves
    focus between toolbar buttons and menu rows, and the settings dialog scrolls
    with the remote. `make-tv-banner.js` regenerates the banner.

## Capture

### `capture-promo.js`

Produces the screenshots, the short MP4 and the poster used for release notes
and store listings.

```bat
:: Build, start the AVD, capture everything, stop the AVD.
node tools\capture-promo.js -StartEmulator

:: Reuse the current build and connected device, skip the video.
node tools\capture-promo.js -SkipBuild -SkipVideo

:: Leave the emulator running for another capture.
node tools\capture-promo.js -KeepEmulator
```

| Option | Meaning |
| --- | --- |
| `-OutDir` | output folder, default `build\promo` |
| `-StartEmulator` | start the AVD after the build, then stop it at the end |
| `-SkipBuild` | reuse the existing debug APK |
| `-SkipVideo` | skip the scrolling MP4 |
| `-KeepEmulator` | do not stop an emulator that the script started |

It builds the debug APK before it touches the emulator, then generates
fixtures, installs the app and drives the reader through a small tour. The
capture uses `gutenberg/gutenberg-color.pdf`, a six-page A4 sampler built by
`make_test_files.js` from public-domain Gutenberg excerpts. Its large colour
areas survive video compression and make the reading UI easy to see in a
thumbnail. `SOURCES.txt` records the source eBooks.

Output in `build\promo\`:

| File | Contents |
| --- | --- |
| `01-empty.png` | Empty state with the document actions disabled. |
| `02-pdf-cover.png`, `03-pdf-colour.png` | Two pages of the colour sampler. |
| `04-overflow.png` | The overflow menu with the mirrored toolbar entries. |
| `05-info.png` | The document-info editor. |
| `06-epub.png` | A reflowable EPUB. |
| `pdfr-promo.mp4` | Scrolling and the overflow menu, scaled to 720 px wide. |
| `poster.png` | 3-4 screenshots composed into a shareable poster. |
| `README.txt` | A short index of the captured assets. |
| `capture.log` | The streamed Gradle, fixture and emulator output. |

The same steps are available from `manual-testing.bat` as options 13 and 14.

### `make-poster.js`

Composes 3-4 screenshots into `poster.png` with a dark gradient, rounded cards
and a title, using the bundled PNG and raster helpers (no ImageMagick, ffmpeg
or System.Drawing).

```bat
node tools\make-poster.js -OutDir build\promo
node tools\make-poster.js -OutDir build\promo -Images 02-pdf-cover.png,04-overflow.png,06-epub.png
node tools\make-poster.js -OutDir build\promo -Columns 1 -Width 1000
```

| Option | Default | Meaning |
| --- | --- | --- |
| `-OutDir` | `build\promo` | folder with the screenshots |
| `-Images` | preferred four | comma-separated or array of file names |
| `-OutputName` | `poster.png` | output file |
| `-Title` / `-Subtitle` | `PDFr` / `Read anything.` | heading text |
| `-Width` | `1600` | canvas width |
| `-Columns` | `2` | `1` gives a vertical strip |
| `-Background` / `-BackgroundEnd` | `#0F1720` / `#22384D` | gradient |
| `-Accent` / `-Foreground` | `#E0A526` / `#F5F1E8` | highlight and text colours |

Without `-Images` it picks `02-pdf-cover`, `03-pdf-colour`, `04-overflow` and
`06-epub`, falling back to the PNGs that exist.

Result: `poster.png` in the chosen folder, with the screenshots cropped to a
common card size rather than stretched.

### `make-tv-banner.js`

Draws the 320x180 Android TV banner (document sheet, `PDFr`, `Read anything`)
with the bundled PNG and raster helpers.

```bat
node tools\make-tv-banner.js
node tools\make-tv-banner.js -OutFile C:\tmp\banner.png
```

Without `-OutFile` it writes
`app\src\main\res\drawable-nodpi\tv_banner.png`.

Result: the banner used by the leanback launcher. Re-run it after changing the
app's colours or name, then rebuild the APK.

### `png-selftest.bat`

Checks the bundled PNG reader and writer in `tools/lib/png.js` without a device,
network or npm package.

```bat
tools\png-selftest.bat
```

The fixtures are built by the test itself with an independent chunk writer and
an independent scanline-filter encoder, so a mistake shared by the reader and
the writer cannot make a round trip pass by accident. The checks cover:

- an RGBA write/read round trip and the exact bytes written by the Sub filter;
- all five PNG scanline filters, grey, RGB, palette, grey+alpha and RGBA;
- the `tRNS` colour key for grey and RGB and the palette alpha table;
- malformed input: a missing palette, an out-of-range palette index, a flipped
  byte that invalidates a CRC, a missing `IEND`, a short image stream and a
  decompression bomb;
- rejected bit depths, interlaced files and mismatched `encodePng` data.

Result: one `[OK]` line per check and a non-zero exit code on failure. The
reader expands every supported colour type to RGBA and refuses anything that
would silently produce wrong pixels, so the drawing helpers can keep assuming
the `{ width, height, data }` shape.
