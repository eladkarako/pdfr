# 07 – Accessibility tree probing

## When to use this

Use this when you need to know what the UI *actually* exposes: which control is
focused, what its caption is, whether it is enabled, and where it sits. This is
the observation layer under every D-pad and keyboard test.

`uiautomator dump` is the cheapest cross-process way to read that tree from a
script; `AccessibilityNodeInfo` is the same data inside an instrumented test.

---

## The dump format

```xml
<hierarchy>
  <node text="" content-desc="More options" bounds="[900,40][1000,140]"
        class="android.widget.ImageButton" clickable="true" enabled="true"
        focused="false" visible-to-user="true" package="com.example.app" />
  ...
</hierarchy>
```

Useful attributes:

| Attribute | Meaning |
| --- | --- |
| `text` | visible text |
| `content-desc` | accessibility label |
| `bounds` | `[left,top][right,bottom]` in screen pixels |
| `focused` | owns input focus |
| `clickable` | responds to a click |
| `enabled` | not disabled |
| `class` | widget type (`android.widget.EditText`, `android.widget.TextView`, …) |
| `package` | owning app (separate popups have their own window) |
| `visible-to-user` | `false` for hidden/occluded nodes |

Parse with a regex over `<node ...>` and decode XML entities (`&amp;`,
`&#x2026;`, …). Drop nodes with no `bounds`; they cannot be tapped or compared.

```js
for (const match of xml.matchAll(/<node\b[^>]*>/g)) {
    const attributes = {};
    for (const pair of match[0].matchAll(/([\w:-]+)="([^"]*)"/g)) {
        attributes[pair[1]] = decodeEntities(pair[2]);
    }
    if (attributes.bounds) nodes.push(attributes);
}
```

Retry the dump a few times while a window animates; an empty or partial tree is
usually a timing problem, not a missing screen.

---

## The focused-row caption problem

Compose often exposes a focusable list row as a **container with no text**. The
label lives on a child `TextView` inside the container's bounds.

So `focused == "true"` can point at a node whose `text` and `content-desc` are
empty. Reading only the focused node's own label returns `""` and every
assertion looks broken.

Recipe:

1. find the focused node;
2. if it has its own label, use it;
3. otherwise, find the first labelled node whose bounds lie **inside** the
   focused node's bounds;
4. return that label.

```js
function focusedCaption(nodes) {
    const focused = nodes.find((node) => node.focused === 'true');
    if (!focused) return null;

    const own = labelOf(focused);
    if (own) return own;

    const box = boundsOf(focused);
    if (!box) return null;

    const inside = nodes.find((node) => {
        if (node === focused) return false;
        if (!labelOf(node)) return false;
        const b = boundsOf(node);
        return b !== null
            && b.left >= box.left && b.top >= box.top
            && b.right <= box.right && b.bottom <= box.bottom;
    });
    return inside ? labelOf(inside) : null;
}
```

This is why a menu row "reads" correctly on a TV even though the focused node
has no text.

---

## Bounds and ordering

Bounds are the only reliable way to order rows. Sort by `top` (then `left`) to
reconstruct the on-screen order:

```js
const rows = found.sort((a, b) => a.top - b.top).map((row) => row.label);
```

Assert the order you care about with a subsequence check, not an exact full-list
equality, unless the menu is closed and known. A new row added elsewhere should
not break an unrelated ordering test.

Centre of a node:

```js
const x = Math.round((bounds.left + bounds.right) / 2);
const y = Math.round((bounds.top + bounds.bottom) / 2);
```

---

## Tap and long-press injection

Tap:

```bat
adb shell input tap <x> <y>
```

Long press:

```bat
adb shell input swipe <x> <y> <x> <y> 1500
```

**Important:** a long press must be a single swipe with a duration. Sending
separate `input motionevent` down/move/up commands starts a new gesture each
time, so Compose ends the hold immediately and never begins a selection.

Hover (mouse):

```bat
adb shell input motionevent HOVER <x> <y>
```

---

## Staleness

`AccessibilityNodeInfo` objects are snapshots. After the UI changes:

- re-fetch the root (`waitForAppWindow()`), or
- call `refresh()` on the node and check the return value.

Reusing an old node after a dialog opened is a classic "the button is missing"
false negative.

---

## Inside an instrumented test

`AccessibilityNodeInfo` exposes the same fields:

```kotlin
node.text
node.contentDescription
node.isFocused
node.isEnabled
node.isClickable
node.isEditable
node.className
val rect = Rect().also { node.getBoundsInScreen(it) }
```

Walk children with `childCount` / `getChild(i)`. Always recycle nodes when the
API level requires it (or use the test framework's helpers).

Useful predicates:

```kotlin
fun findNode(root: AccessibilityNodeInfo, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo?
fun clickableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo?
```

A disabled control is still in the tree; assert `isEnabled == false` and
`isClickable == false` rather than expecting it to disappear.

---

## Checklist

- [ ] Dumps are retried; an empty tree is treated as timing, not absence.
- [ ] Nodes without bounds are ignored.
- [ ] Focused containers fall back to a labelled child inside their bounds.
- [ ] Rows are ordered by bounds, not by document order.
- [ ] Long press is one `input swipe ... <duration>`, never separate events.
- [ ] Nodes are refreshed/re-fetched after a UI change.
- [ ] Disabled controls are asserted as present-but-disabled.
- [ ] `--windows` is used when a popup is a separate window.

---

## Project specifics (PDFr)

### `tools/lib/ui.js`

| Function | Behaviour |
| --- | --- |
| `decodeEntities` | decodes numeric and named XML entities |
| `parseNodes(xml)` | regex-parses `<node>` into attribute objects with bounds |
| `dumpUi(adb, serial, dumpPath?)` | `uiautomator dump` + `exec-out cat`, 3 attempts, 400 ms apart |
| `visible(node)` | `visible-to-user !== 'false'` |
| `labelOf(node)` | trimmed `text`, else trimmed `content-desc` |
| `boundsOf(node)` | `{left, top, right, bottom}` or `null` |
| `centerOf(node)` | `{x, y}` or `null` |
| `focusedNode(nodes)` | first node with `focused === 'true'` |
| `focusedCaption(nodes)` | own label, else first labelled node inside the focused bounds |

Default dump path: `/sdcard/pdfr-window.xml`.

### `tools/tv-remote.js dump`

Prints one line:

```text
focused: [Save as (PDF)] class=android.view.View bounds=[..][..]
```

or `focused: none`. With `-All` it also lists every labelled node with class,
bounds, `focused` and `clickable`.

This is the fastest way to answer "what does the remote think is focused right
now" without running a test.

### Kotlin helpers in `InputInstrumentedTest`

| Helper | Role |
| --- | --- |
| `waitForAppWindow()` | re-fetch the active window root |
| `findNode(root, match)` | depth-first search |
| `waitForNode(attempts, match)` | bounded polling |
| `waitForNodeGone(attempts, match)` | bounded disappearance |
| `clickableAncestor(node)` | walk up to the clickable row |
| `boundsOf(node)` | `Rect` via `getBoundsInScreen` |
| `tapNode(node, source)` | inject a touch tap at the centre |
| `hover(x, y)` | inject a hover move |
| `focusedLabel()` | label of the focused node (own or child) |
| `waitForFocus(label)` | poll until a label owns focus |

### Kotlin helpers in `TvInputInstrumentedTest`

| Helper | Role |
| --- | --- |
| `settledCaption(timeoutMs)` | caption stable for ~250 ms |
| `waitForCaption(caption, timeoutMs)` | poll for an exact caption |
| `reachMenuRow(caption, attempts)` | walk Down until reached |
| `walkToCaption(target, steps)` | bounded walk |
| `walkMenuRows(stopAt, steps)` | record visited captions |
| `lastFocusWalk` | `" -> "`-joined diagnostic used in failure messages |

### Known reading quirks

- A focused menu row is a container with no text; its caption is a child
  `TextView` inside the row bounds. `focusedCaption` handles this.
- A focused `EditText` reports its value as `text`; the Convert Pages field is
  `1` for a one-page fixture and `1-14` for `sample.pdf`.
- `uiautomator dump` is a separate process and lags focus by a frame or two;
  always settle before reading.
