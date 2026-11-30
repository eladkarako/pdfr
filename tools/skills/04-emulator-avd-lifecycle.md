# 04 – Emulator and AVD lifecycle

## When to use this

Use this when running instrumented tests or manual probes on Android emulators,
especially when more than one AVD (phone, TV, tablet) exists for the same app.

The goal is simple: **exactly one AVD, built before it boots, stopped before the
next one starts, and never selected by accident.**

---

## The one-AVD rule

Run one emulator at a time.

Why:

- each AVD reserves several gigabytes of RAM; two of them starve Gradle, adb and
  the host;
- `adb devices` becomes ambiguous, and most test runners take "the first
  device";
- a test can silently run against the wrong form factor.

Enforce it in three places, because a human will eventually run the scripts in
the wrong order:

1. **start** refuses to add a second device;
2. **run** refuses to guess between two devices;
3. **stop** kills every emulator serial, so a stray one cannot survive.

This is defence in depth, not redundancy.

---

## Build before you boot

Gradle and the emulator are both memory-hungry. On a low-RAM machine, booting
the emulator while Gradle compiles can make both thrash or fail.

Order:

```text
build APKs  ->  start emulator  ->  install  ->  run
```

The run script should accept an optional `--start-emulator` that starts the AVD
**after** the build, not before.

---

## Boot is not "adb sees it"

`adb wait-for-device` returns when adbd is up, which is well before Android has
finished booting. Wait for the boot property:

```bat
:wait_boot
set "BOOT="
"%ADB%" shell getprop sys.boot_completed > "%BOOT_FILE%" 2>nul
set /p BOOT=<"%BOOT_FILE%"
if not "%BOOT%"=="1" (
  ping -n 3 127.0.0.1 >nul
  goto wait_boot
)
```

Then make the screen usable:

```bat
"%ADB%" shell wm dismiss-keyguard
"%ADB%" shell input keyevent KEYCODE_WAKEUP
```

Start with `-no-snapshot-load -no-boot-anim` for a deterministic, reproducible
boot. Snapshots are faster but can hide a cold-start problem.

---

## Stop every emulator, leave physical devices alone

A `stop` command should not stop "the" emulator; it should stop **all**
`emulator-*` serials. A stray second AVD from an earlier session is exactly the
thing that breaks the next run.

```bat
for /f "tokens=1" %%A in ('"%ADB%" devices ^| findstr emulator-') do (
  "%ADB%" -s %%A emu kill >nul 2>&1
)
```

Filter on `emulator-` so a real phone plugged in for debugging is untouched.

Report failure when nothing was stopped, so a caller does not assume success.

---

## Select the device explicitly

When there is exactly one online device, use it. When there are none, explain
how to start one. When there are more than one, **refuse** and name them.

```js
function pickDevice(adb, requested) {
    if (requested) return requested;
    const devices = connectedDevices(adb);
    if (devices.length === 0) throw new Error('No device connected. Start one first.');
    if (devices.length > 1) {
        throw new Error(
            `${devices.length} devices are connected (${devices.join(', ')}). `
            + 'Keep one AVD running, or pass -Serial.',
        );
    }
    return devices[0];
}
```

`adb devices` output has a header line and may contain `offline` or
`unauthorized` entries. Match `^\S+\s+device$` for the online ones, and treat a
lone non-`device` entry as an error rather than "no device".

---

## ABI-split APKs

A build with ABI splits produces several APKs. Install the one that matches the
device:

```bat
"%ADB%" shell getprop ro.product.cpu.abi
```

Common ABIs: `x86_64` (emulator), `arm64-v8a` (modern phones), `armeabi-v7a`
(older phones), `x86` (older emulator).

The test APK is usually universal but its file name may include an ABI; pick the
matching one and fall back to any `*androidTest.apk`.

Version codes may carry an ABI suffix (for example `...0` universal, `+1` v7a,
`+2` arm64, `+3` x86, `+4` x86_64). Do not hard-code a single version code in a
check; derive it from the ABI.

---

## Checklist

- [ ] Only one AVD runs at a time.
- [ ] `start` refuses when any device is already connected.
- [ ] `run` refuses when more than one device is connected.
- [ ] `stop` kills every `emulator-*` serial and leaves physical devices.
- [ ] The build happens before the emulator boots.
- [ ] Boot waits for `sys.boot_completed=1`, not just `adb wait-for-device`.
- [ ] Keyguard dismissed and screen woken after boot.
- [ ] The ABI is read from the device and the matching split installed.
- [ ] An offline/unauthorized lone device is reported as an error.

---

## Project specifics (PDFr)

### Shared environment: `tools\_env.bat`

| Variable | Default |
| --- | --- |
| `PDFR_ROOT` | repository root, resolved from the script location |
| `ANDROID_SDK_ROOT` | `ANDROID_HOME` or `%LOCALAPPDATA%\Android\Sdk` |
| `ADB` | `%ANDROID_SDK_ROOT%\platform-tools\adb.exe` |
| `EMULATOR` | `%ANDROID_SDK_ROOT%\emulator\emulator.exe` |
| `PDFR_AVD` | `pdfr_full` |
| `PDFR_FIXTURES` | `<repo>\build\test-fixtures` |

`_env.bat` must never `exit /b` the caller's window; it ends with `exit /b 0`.

### Guards

| Script | Guard |
| --- | --- |
| `tools\start-emulator.bat` | refuses if adb reports any connected device; prints the serial and tells you to run `stop-emulator.bat` |
| `tools\run-instrumented-tests.bat` | refuses if `DEVICE_COUNT > 1`; refuses an offline/unauthorized lone device; builds before starting the AVD with `--start-emulator` |
| `tools\stop-emulator.bat` | `adb -s <serial> emu kill` for every `emulator-*` serial; physical devices untouched; errors if nothing was stopped |

### Build and install paths

```text
build\app\outputs\apk\debug\app-<abi>-debug.apk
build\app\outputs\apk\androidTest\debug\*androidTest.apk
```

Note the root `build\` directory, **not** `app\build\`. The Gradle root project
is the repository root, so outputs land under `build\app\...`.

`tools\install-debug.bat [abi]` builds `:app:assembleDebug` and installs the
matching split. Without an argument it reads `ro.product.cpu.abi`.

### Version-code suffixes

From `app/build.gradle.kts` output:

```text
debug/universal: 2611290
debug/armeabi-v7a: 2611291
debug/arm64-v8a: 2611292
debug/x86: 2611293
debug/x86_64: 2611294
```

The base is derived from `version.txt` (`26.11.29` → `261129`), and the last
digit is the ABI suffix.

### Commands

```bat
tools\stop-emulator.bat
tools\start-emulator.bat            :: phone (pdfr_full)
tools\start-emulator.bat pdfr_tv    :: TV
tools\install-debug.bat             :: build + install matching ABI
tools\install-debug.bat x86_64      :: force an ABI
```

### Gotchas seen in this repository

- The installed debug APK lives under `build\app\outputs\...`, not
  `app\build\outputs\...`. A `Get-Item app\build\...` check fails even when the
  build succeeded.
- `run-instrumented-tests.bat` captures `%~dp0` before the argument `shift`
  loop, because `shift` also moves `%0` and would otherwise break the path.
- `adb shell am instrument` returns 0 even when tests fail; the script inspects
  the runner report for `FAILURES!!!`, `INSTRUMENTATION_FAILED`,
  `INSTRUMENTATION_ABORTED` and `Process crashed`.
