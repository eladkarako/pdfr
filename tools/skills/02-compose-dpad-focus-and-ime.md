# 02 – Compose D-pad focus and the soft keyboard

## When to use this

Use this when:

- a TV remote or a hardware keyboard cannot move focus out of a text field;
- a D-pad key "does nothing" even though an `onPreviewKeyEvent` handler exists;
- a focus ring is painted but the next key goes somewhere else;
- you are adding a single-line field to a dialog that a remote must traverse.

This is the deepest lesson from the TV work, because the visible symptom
("the D-pad is trapped in the field") had a cause outside the field's own code.

---

## The Compose focus model in one page

- A composable becomes focusable with `Modifier.focusable()` (buttons, text
  fields and list rows already do this).
- `LocalFocusManager.current.moveFocus(FocusDirection.Down)` asks the focus
  system to find the next focusable node in that direction.
- `FocusRequester` requests focus explicitly.
- `Modifier.onPreviewKeyEvent { }` runs **top-down**: the outermost handler sees
  the key first. Returning `true` consumes it and stops propagation.
- `Modifier.onKeyEvent { }` runs **bottom-up**: the focused node sees the key
  first, then its ancestors.

So an ancestor `Column` with `onPreviewKeyEvent` can intercept a key before the
focused text field does — **but only if the key event reaches Compose at all**.

That last clause is the whole story of the TV bug.

---

## Why a text field traps the D-pad

A multi-line text field uses Up/Down to move the caret between lines, so it
consumes those keys. A single-line field has no vertical caret movement, but the
platform text input path still claims the arrow keys while the field is
focused.

Result: the field takes focus, the remote presses Down, the key is consumed by
the text-input stack, and focus never moves. The viewer is stuck in the field.

The fix is to intercept Up/Down **before** the field uses them and translate
them into focus moves:

```kotlin
@Composable
internal fun Modifier.dpadFocusTraversal(): Modifier {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    return onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        when (event.key) {
            Key.DirectionUp -> focusManager.moveFocus(FocusDirection.Up)
            Key.DirectionDown -> focusManager.moveFocus(FocusDirection.Down)
            Key.DirectionCenter, Key.Enter -> {
                keyboard?.show()
                true
            }
            else -> false
        }
    }
}
```

Notes:

- Left/Right are deliberately **not** intercepted: they still move the caret.
- `moveFocus` returns `Boolean`; return it so the event is consumed only when
  focus actually moved.
- `Key.DirectionCenter` / `Key.Enter` show the keyboard, because on a TV the
  keyboard is intentionally kept down (see below).

Apply it to the field itself:

```kotlin
OutlinedTextField(
    value = value,
    onValueChange = onValueChange,
    modifier = Modifier.fillMaxWidth().dpadFocusTraversal(),
    singleLine = true,
)
```

---

## The real culprit: the IME eats the D-pad first

This is the part that costs hours if you do not know it.

When the soft keyboard is **shown**, the IME window owns the arrow keys. The key
never reaches the Compose view, so `onPreviewKeyEvent` never fires — not on the
field, not on the dialog's `Column`, not anywhere in your Compose tree.

Observed sequence that proves it:

```text
# IME visible
adb shell dumpsys input_method | findstr mInputShown   -> mInputShown=true
adb shell input keyevent KEYCODE_DPAD_DOWN             -> nothing in logcat
# no "preview key=..." and no "moveFocus(...)" lines

# IME hidden (Back dismisses it without clearing field focus)
adb shell dumpsys input_method | findstr mInputShown   -> mInputShown=false
adb shell input keyevent KEYCODE_DPAD_DOWN
# logcat:
#   column preview key=Key code: 85899345920 type=KeyDown
#   preview key=Key code: 85899345920 type=KeyDown
#   moveFocus(Down)=true
```

So there are **two independent requirements**:

1. the Compose modifier must be attached (so it can handle the key);
2. the key must actually reach Compose (so the IME must not be up).

Requirement 2 is the one that is easy to miss, because the code looks correct
and the modifier's composition log still fires — composition is not key
delivery.

---

## Diagnosing the IME

Add a temporary log inside the preview handler and inside the dialog's ancestor
handler:

```kotlin
.onPreviewKeyEvent { event ->
    android.util.Log.d("Dpad", "preview key=${event.key} type=${event.type}")
    false
}
```

Then:

```bat
adb logcat -c
adb shell input keyevent KEYCODE_DPAD_DOWN
adb logcat -d | findstr Dpad
```

Interpretation:

| Observation | Meaning |
| --- | --- |
| No `preview` line at all | the key never reached Compose → IME (or another window) consumed it |
| `preview` fires but `moveFocus` does not | handler logic is wrong, or focus is not on the expected node |
| `moveFocus(Direction.Down)=false` | no focusable node in that direction; layout/order problem |
| `moveFocus(...)=true` but caption unchanged | accessibility tree lag, or the node has no caption |

Check the IME directly:

```bat
adb shell dumpsys input_method | findstr "mInputShown mServedView mCurMethodId"
```

A line like `mCurMethodId=com.google.android.inputmethod.latin/...` plus
`mInputShown=true` is the confirmation.

You can also hide it from adb without touching focus:

```bat
adb shell input keyevent KEYCODE_BACK
```

If the next D-pad press now reaches Compose, the IME was the blocker.

---

## Keyboard visibility controls

There are three levers, and they are not interchangeable.

### 1. `KeyboardOptions.showKeyboardOnFocus`

Recent Compose foundation versions expose a constructor property that asks the
field not to auto-show the IME when it gains focus:

```kotlin
KeyboardOptions(showKeyboardOnFocus = false)
```

The import is easy to get wrong:

```kotlin
// correct
import androidx.compose.foundation.text.KeyboardOptions
// wrong – this is a different type and will not compile the copy(...) call
// import androidx.compose.ui.text.input.KeyboardOptions
```

**Caution:** in the PDFr TV run this property compiled and installed but the
emulator still showed the IME when the Convert field took focus. Do not treat it
as a complete fix. Verify with `dumpsys input_method` on the actual device.

### 2. `LocalSoftwareKeyboardController`

Show or hide explicitly:

```kotlin
val keyboard = LocalSoftwareKeyboardController.current
keyboard?.show()
keyboard?.hide()
```

This is useful for "centre button summons the keyboard" behaviour, but it does
not prevent the system from showing the keyboard on focus.

### 3. `InputMethodManager`

The platform escape hatch, available from an Activity:

```kotlin
val imm = context.getSystemService(InputMethodManager::class.java)
imm.hideSoftInputFromWindow(activity.window.decorView.windowToken, 0)
```

Hiding the IME this way does **not** clear the field's focus, which is exactly
what a test needs: the field stays focused, the keyboard goes down, and the next
D-pad press reaches Compose.

---

## Design for a TV: keyboard down until asked for

On a TV there is no touch screen. The remote is the only pointer, and an open
IME makes the D-pad unusable for focus traversal. A workable interaction is:

1. field takes focus with the keyboard **down**;
2. D-pad Up/Down leaves the field;
3. Centre/Enter shows the keyboard;
4. once the keyboard is up, the IME owns the arrows and the caret moves
   normally while typing;
5. Back hides the keyboard without leaving the field.

On a phone, keep the normal behaviour: the keyboard appears as soon as the field
is focused, and the on-screen keyboard has its own arrow handling. Do not
consume Enter on a phone either; Enter must keep the field's `ImeAction`
(Next/Done). Only the TV branch turns Centre/Enter into "show the keyboard".

This is a **device-dependent policy**, so read the UI mode:

```kotlin
@Composable
internal fun keyboardOptionsForDevice(
    options: KeyboardOptions = KeyboardOptions.Default,
): KeyboardOptions {
    val configuration = LocalConfiguration.current
    val television = configuration.uiMode and Configuration.UI_MODE_TYPE_MASK ==
        Configuration.UI_MODE_TYPE_TELEVISION
    return if (television) options.copy(showKeyboardOnFocus = false) else options
}
```

If `showKeyboardOnFocus` proves unreliable on your target, the fallback is to
hide the IME explicitly when a TV field gains focus, and show it on
Centre/Enter. Keep that policy in one helper so every field behaves the same.

---

## Compose gotchas that break the helper

### `KeyboardOptions` lives in `foundation.text`

`androidx.compose.ui.text.input` has `KeyboardType`, `ImeAction` and
`VisualTransformation`, but **not** `KeyboardOptions`. Importing the wrong one
produces:

```text
Unresolved reference 'KeyboardOptions'
No parameter with name 'showKeyboardOnFocus' found
Cannot infer type for type parameter 'K' / 'V'
This declaration needs opt-in ... ExperimentalStdlibApi
```

The last three are cascades: the compiler resolved `copy(...)` to
`Map.copy`-like functions because the receiver type was unresolved. Fix the
import and they disappear.

### A `Modifier` extension that reads composition locals is `@Composable`

`LocalFocusManager`, `LocalConfiguration` and `LocalSoftwareKeyboardController`
are composition locals. A modifier factory that reads them must be
`@Composable`:

```kotlin
@Composable
internal fun Modifier.dpadFocusTraversal(): Modifier { ... }
```

Call it only from composable scope. If you see:

```text
@Composable invocations can only happen from the context of a @Composable function
```

the call site is outside composition, or you are calling a `@Composable`
function while building a non-composable value.

### Do not pass the same named argument twice

Adding `keyboardOptions = dpadKeyboardOptions()` while an existing
`keyboardOptions = KeyboardOptions(...)` is still present is a duplicate
argument. Wrap the existing value instead:

```kotlin
keyboardOptions = dpadKeyboardOptions(
    KeyboardOptions(
        keyboardType = KeyboardType.Password,
        imeAction = ImeAction.Done,
    ),
),
```

### Preview handlers only see keys that arrive

A `Column` with `onPreviewKeyEvent` is not a global key interceptor. If the IME
consumes the key first, the `Column` handler never runs. Always check IME state
before concluding the handler is misplaced.

---

## Checklist

- [ ] Every single-line field that a remote must traverse applies the
      D-pad-traversal modifier.
- [ ] Up/Down move focus; Left/Right still move the caret.
- [ ] Centre/Enter can summon the keyboard where the keyboard is kept down.
- [ ] `KeyboardOptions` is imported from `androidx.compose.foundation.text`.
- [ ] The modifier factory is `@Composable` if it reads composition locals.
- [ ] No duplicate `keyboardOptions` argument.
- [ ] On TV, verify with `dumpsys input_method` that the IME is actually down
      before blaming the handler.
- [ ] A test that sends a direction first hides the IME (or proves it is down).
- [ ] The same policy is applied on every device, not only TV, unless there is a
      documented reason to differ.

---

## Project specifics (PDFr)

### Files

| File | Role |
| --- | --- |
| `app/src/main/java/com/karako/pdfr/ui/DpadFocus.kt` | `Modifier.dpadFocusTraversal()` and `dpadKeyboardOptions()` |
| `app/src/main/java/com/karako/pdfr/ui/ValueTextField.kt` | applies both to the shared value field |
| `app/src/main/java/com/karako/pdfr/ui/ConvertToPdfDialog.kt` | title fields apply both |
| `app/src/main/java/com/karako/pdfr/ui/DocumentInfoDialog.kt` | file-name and metadata fields apply both |
| `app/src/main/java/com/karako/pdfr/ui/PageToolbar.kt` | `BasicTextField` wraps its numeric `KeyboardOptions` |
| `app/src/main/java/com/karako/pdfr/ui/ReaderApp.kt` | `PasswordField` applies both |

### Current helper shape

```kotlin
@Composable
internal fun Modifier.dpadFocusTraversal(): Modifier {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    return onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        when (event.key) {
            Key.DirectionUp -> focusManager.moveFocus(FocusDirection.Up)
            Key.DirectionDown -> focusManager.moveFocus(FocusDirection.Down)
            Key.DirectionCenter, Key.Enter -> {
                keyboard?.show()
                true
            }
            else -> false
        }
    }
}
```

`dpadKeyboardOptions()` currently returns
`options.copy(showKeyboardOnFocus = false)` when the UI mode is television.

### Where the trap shows up

The **Convert to PDF** dialog opens with the **Pages** field focused:

- one-page fixture → caption `1`;
- `sample.pdf` → caption `1-14`.

The margin fields contain `0`. Without the modifier, Down stays in the field and
the remote can never reach **Cancel** or **Write PDF**.

### Evidence collected

- With the IME visible (`mInputShown=true`,
  `com.google.android.inputmethod.latin/...LatinIME`), **no** Compose key logs
  fire for `KEYCODE_DPAD_DOWN`.
- After `KEYCODE_BACK` hides the IME (`mInputShown=false`), the same key produces:

  ```text
  column preview key=Key code: 85899345920 type=KeyDown
  preview key=Key code: 85899345920 type=KeyDown
  moveFocus(Down)=true
  ```

- The modifier's composition log fires regardless, which proves composition is
  not the same as key delivery.

### Resolved: hide the IME when a TV field gains focus

`showKeyboardOnFocus = false` is **not** enough on the `pdfr_tv` emulator: the
IME still appeared when the Convert field took focus, so the D-pad was still
eaten. The fix that worked is to hide the IME explicitly when a TV field gains
focus, then show it on Centre/Enter:

```kotlin
val scope = rememberCoroutineScope()
val hideImeOnFocus = onFocusChanged { state ->
    if (television && state.isFocused) {
        keyboard?.hide()
        // win the race with Compose's own show request
        scope.launch {
            delay(ReaderConfig.IME_HIDE_RETRY_MS)
            keyboard?.hide()
        }
    }
}
```

The retry runs in the field's own composition scope rather than
`View.postDelayed`: a posted hide survives the field and can drop the keyboard
of whatever the viewer focuses next, while a scoped coroutine is cancelled when
the field leaves the composition.

`TvInputInstrumentedTest#dpadDownLeavesTheConvertPagesField` now passes on
`pdfr_tv`: `waitForImeHidden(scenario)` is true and Down moves the focus out of
the Pages field while the Convert dialog stays open.

The two fallbacks that were considered and are **not** needed:

1. Activity-level `dispatchKeyEvent` interception — unnecessary once the IME is
   down, because Compose receives the key.
2. A focusable non-editing row that opens a dedicated keyboard surface — too
   large a change for the same result.

The phone keeps the normal behaviour: the keyboard appears as soon as a field is
focused, and `dpadFocusTraversal()` still hands Up/Down to focus traversal.

### Test helpers that depend on this

- `InputInstrumentedTest.hideSoftKeyboard(scenario)` calls
  `InputMethodManager.hideSoftInputFromWindow(...)` and waits ~300 ms.
- `TvInputInstrumentedTest.isImeVisible(scenario)` reads
  `ViewCompat.getRootWindowInsets(decorView)?.isVisible(WindowInsetsCompat.Type.ime())`.
- `TvInputInstrumentedTest.waitForImeHidden(scenario)` polls that check for up to
  2 s, because the field hides the IME once immediately and once 150 ms later.
