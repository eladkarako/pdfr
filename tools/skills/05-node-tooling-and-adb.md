# 05 – Node.js tooling and adb helpers

## When to use this

Use this when writing or refactoring a helper script that drives adb, the
emulator, Gradle, fixtures or screenshots.

The guiding rule for this repository: **Node.js built-ins only, no npm, no
PowerShell, no Python.** The batch files are thin wrappers; the real logic lives
in `.js` files and shared code lives in `lib/`.

---

## Runtime rules

- Node.js 18+.
- Standard library only: `node:fs`, `node:path`, `node:os`,
  `node:child_process`, `node:zlib`, etc. No `npm install`.
- Windows-first, but avoid Windows-only APIs where a portable one exists.
- A `.bat` wrapper exists only so a human can double-click or type a short
  command. It must not contain logic.
- Do not add `.ps1` or `.py` scripts. If a PowerShell script exists, port it.

Wrapper shape:

```bat
@echo off
setlocal
call "%~dp0_env.bat"

where node >nul 2>nul
if errorlevel 1 (
  echo [PDFr] Node.js was not found on PATH.
  exit /b 1
)

node "%~dp0script.js" %*
exit /b %ERRORLEVEL%
```

`setlocal` prevents leaking variables into the caller. `exit /b` returns the
child's status instead of closing the window.

---

## `lib/` layout

Put shared code in `tools/lib/` and keep each module single-purpose. A helper
that is imported by more than one script belongs there; a helper used by one
script can stay local until a second script needs it.

Suggested modules:

| Module | Responsibility |
| --- | --- |
| `lib/common.js` | repo paths, SDK/adb/emulator resolution, process runners, logging, CLI parsing, fixtures, `runMain` |
| `lib/adb.js` | device listing/selection, serial-prefixed adb calls, shell helper |
| `lib/ui.js` | `uiautomator dump` parsing, focused caption, bounds, labels |
| `lib/png.js`, `lib/raster.js` | image read/write/draw without native tools |

Rule of thumb: if two scripts copy the same 10 lines, move those 10 lines into
`lib/` and import them.

---

## CLI conventions

Accept the same switch style as the scripts that came before, so muscle memory
and `.bat` wrappers keep working:

```text
-Action dump
-Keys RIGHT,DOWN,CENTER
-Steps 12
-Serial emulator-5554
-Fixture sample.pdf
```

`parseCli(argv, spec)` matches names without case, dashes or underscores, so
`-RamMb`, `--ram-mb` and `-rammb` are the same. A bare switch means `true`;
`-Flag false` also works. `list` values split on commas.

`runMain(main)` turns a thrown `Error` into a `[PDFr] ERROR: ...` line and exit
code 1, so every script reports failures the same way:

```js
if (require.main === module) runMain(() => main(process.argv.slice(2)));
```

---

## Process helpers

| Helper | Use |
| --- | --- |
| `run(file, args, opts)` | capture stdout/stderr; `allowFailure` to inspect instead of throw |
| `runStreaming` | inherit stdio, for interactive/long output |
| `runTee` | mirror output live **and** append to a log file; forwards SIGINT/SIGTERM |
| `runBatch*` | run a `.bat`/`.cmd` through `cmd.exe /d /c` |
| `say` / `step` / `warn` | consistent console prefixes |
| `sleep` | blocking sleep via `Atomics.wait` (no `setTimeout` needed) |
| `waitFor` / `waitUntilGone` | bounded polling with a label |

For long builds, prefer `runTee` so the output is visible and persisted.

---

## adb helpers

Keep serial handling in one place. A function that takes `(serial, args)` should
prefix `-s serial` exactly once.

```js
function adbArgs(serial, rest) {
    return serial ? ['-s', serial, ...rest] : rest;
}

function connectedDevices(adb) {
    const result = run(adb, ['devices'], { allowFailure: true });
    return String(result.stdout || '')
        .split(/\r?\n/)
        .map((line) => line.match(/^(\S+)\s+device$/))
        .filter(Boolean)
        .map((match) => match[1]);
}

function invokeAdb(adb, args) {
    const result = run(adb, args, { allowFailure: true });
    if (result.status !== 0) {
        const detail = (result.stderr || result.stdout).trim();
        throw new Error(`adb failed (${result.status}): ${args.join(' ')}\n${detail}`);
    }
    return result.stdout;
}
```

`pickDevice` enforces the one-AVD rule (see skill 04).

---

## Reading the UI: `uiautomator`

```js
run(adb, adbArgs(serial, ['shell', `uiautomator dump ${path}`]));
const xml = run(adb, adbArgs(serial, ['exec-out', 'cat', path])).stdout;
```

Parse `<node ...>` elements with a regex and decode XML entities. Keep the
attributes that matter: `text`, `content-desc`, `bounds`, `focused`, `enabled`,
`clickable`, `class`, `package`, `visible-to-user`.

Rules:

- retry the dump a few times while a window animates;
- drop nodes without `bounds`;
- a focused container may have no text — look for a labelled child inside its
  bounds (see skill 07);
- use `uiautomator dump --windows` when a popup is a separate window and you
  need both hierarchies merged.

---

## Opening a file inside the app's private cache

When the app must open a file it can read without a content-provider grant:

```text
1. adb push <local> /data/local/tmp/<name>
2. adb shell run-as <pkg> cp /data/local/tmp/<name> cache/<name>
3. adb shell rm -f /data/local/tmp/<name>
4. adb shell am force-stop <pkg>
5. adb shell am start -a android.intent.action.VIEW \
       -d file:///data/user/0/<pkg>/cache/<name> \
       -n <pkg>/.MainActivity
```

`run-as` requires a debuggable build. A `file://` URI in the app's own cache is
readable without a grant, and `ACTION_VIEW` is the same path "Open with" uses.

---

## Checklist

- [ ] Node built-ins only; no npm dependency added.
- [ ] No PowerShell/Python; logic is in `.js`, wrappers are thin `.bat`.
- [ ] Shared code lives in `lib/` and is imported, not copied.
- [ ] CLI uses the established `-Switch` style and `parseCli`.
- [ ] Failures go through `runMain` and produce a non-zero exit code.
- [ ] adb calls are serial-scoped in one helper.
- [ ] Device selection enforces one AVD.
- [ ] `uiautomator` dumps are retried and parsed defensively.
- [ ] Private-cache opens use `run-as` + `ACTION_VIEW`.
- [ ] Long output is streamed/tee'd, not buffered silently.

---

## Project specifics (PDFr)

### Modules

| Path | Exports / role |
| --- | --- |
| `tools/lib/common.js` | `REPO_ROOT`, `resolveSdk/Adb/Emulator`, `fixturesDir`, `outDir`, `ensureFixtures`, `say/step/warn`, `sleep`, `waitFor`, `waitUntilGone`, `run`, `runStreaming`, `runTee`, `runBatch*`, `parseCli`, `runMain`, `which`, `isFile`, `ensureDir` |
| `tools/lib/adb.js` | `adbArgs`, `connectedDevices`, `pickDevice`, `invokeAdb`, `adbShell` |
| `tools/lib/ui.js` | `decodeEntities`, `parseNodes`, `dumpUi(adb, serial, dumpPath?)`, `visible`, `labelOf`, `boundsOf`, `centerOf`, `focusedNode`, `focusedCaption` |
| `tools/lib/diagnostics.js` | `parseImeState`, `parsePid`, `isTelevisionCharacteristics`, `tailLines` |
| `tools/lib/png.js` | PNG reader/writer |
| `tools/lib/raster.js` | drawing helpers |

`lib/ui.js` imports `adbArgs` from `lib/adb.js`; `dumpUi` accepts an optional
dump path so callers can reuse their own file.

### `tools/tv-remote.js` + `tools/tv-remote.bat`

Manual TV probe. Actions:

| Action | What it does |
| --- | --- |
| `dump` | print the focused control (and every label with `-All`) |
| `walk` | press Down `-Steps` times, print the focused caption after each |
| `key` | press `-Keys RIGHT,DOWN,CENTER`, print the caption after each |
| `open` | push `-Fixture` into the app cache and send `ACTION_VIEW` |
| `stop` | `am force-stop com.karako.pdfr` |
| `info` | serial, SDK, `ro.build.characteristics`, TV/non-TV, focused caption |

Key map: `UP`, `DOWN`, `LEFT`, `RIGHT`, `CENTER`/`OK`/`SELECT`, `ENTER`, `BACK`,
`TAB`, `MENU`, `HOME`, `PLAYPAUSE`, `INFO`, or any `KEYCODE_*` name.

Defaults: `-Fixture sample.pdf`, `-Steps 10`, `-DelayMs 400`, `-WaitMs 2500`.
It uses `pickDevice` from `lib/adb.js` and refuses more than one device.

Example:

```bat
tools\tv-remote.bat -Action info
tools\tv-remote.bat -Action open -Fixture sample.pdf
tools\tv-remote.bat -Action key -Keys RIGHT,RIGHT,CENTER,DOWN,DOWN,DOWN,DOWN,CENTER
tools\tv-remote.bat -Action dump
```

### `tools/device-probe.js` + `tools/device-probe.bat`

Wraps the ad-hoc checks that used to be typed by hand. Actions: `info`, `ime`,
`pid`, `log`, `focus`, `selftest`.

```bat
tools\device-probe.bat -Action info
tools\device-probe.bat -Action ime
tools\device-probe.bat -Action pid -Package com.karako.pdfr
tools\device-probe.bat -Action log -Tag PDFrDpad -Lines 40 -Clear
tools\device-probe.bat -Action selftest
```

- `ime` parses `dumpsys input_method` via `lib/diagnostics.js` and warns when
  the keyboard is up.
- `pid` parses `pidof` output.
- `log` tails `logcat -d`, optionally clearing and filtering by tag.
- `selftest` needs no device and asserts the parsers against fixture text; it is
  the test candidate for this tool.

### `tools/capture-promo.js`

Uses `connectedDevices(adb)` from `lib/adb.js` for `getConnectedDevice()`.
It still has its own `invokeAdb(args)` wrapper (no serial) because it drives the
single connected device; that is acceptable but a candidate for consolidation.

### `tools/open-fixture.js`

Now imports `centerOf`, `dumpUi`, `labelOf`, `parseNodes` and `visible` from
`lib/ui.js`; only the DocumentsUI-specific helpers remain local. It keeps its
own dump path through the shared `dumpUi(adb, null, path)` overload.

### `tools/manual-testing.bat`

Entries 20 and 21 are wired:

```text
20. TV remote: focus dump / D-pad walk / open a fixture
21. Device probe: IME state / app pid / tagged log
```

- `:tvremote` offers dump / walk / open `sample.pdf` / info.
- `:deviceprobe` offers info / IME / pid / tagged log.

### `tools/README.md`

Documents the tooling, including the TV workflow and the one-AVD note. Keep the
`tv-remote.js` section in sync with the action list above.

### Package and activity

```text
APP_ID   = com.karako.pdfr
ACTIVITY = com.karako.pdfr/.MainActivity
TEST_RUNNER = com.karako.pdfr.test/androidx.test.runner.AndroidJUnitRunner
```
