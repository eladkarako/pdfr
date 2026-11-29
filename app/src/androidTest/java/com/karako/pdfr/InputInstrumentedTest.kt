package com.karako.pdfr

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.karako.pdfr.data.AppSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/**
 * Exercises the same toolbar through every input a phone or a TV offers.
 *
 * The D-pad and keyboard cases are what a TV remote sends: focus has to move
 * between the enabled keys and the centre button has to activate one. The
 * touch and mouse cases cover a phone and a mouse: a tap clicks, hovering only
 * paints the focus rectangle, and a mouse button clicks. The checks read the
 * real accessibility tree and real screenshots, so they fail if the visual cue
 * or the announced label disappears.
 *
 * Every case runs on a phone AVD and on the TV AVD: nothing here depends on
 * the device claiming a leanback feature, only on the input events the system
 * delivers.
 */
@RunWith(AndroidJUnit4::class)
class InputInstrumentedTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private val openLabel get() = context.getString(R.string.open_another)
    private val menuLabel get() = context.getString(R.string.more_options)
    private val exitLabel get() = context.getString(R.string.exit)
    private val emptyTitle get() = context.getString(R.string.empty_title)
    private val saveAsLabel get() = context.getString(R.string.save_as)
    private val convertLabel get() = context.getString(R.string.convert_to_pdf)
    private val convertTitle get() = context.getString(R.string.convert_title)
    private val convertBody get() = context.getString(R.string.convert_body)

    @After
    fun tearDown() {
        AppSettings.setLanguageTag(context, AppSettings.SYSTEM_LANGUAGE)
    }

    @Test
    fun toolbarActionsAreAnnouncedAsNamedButtons() {
        withReader { _ ->
            val labels = listOf(
                context.getString(R.string.share_document),
                context.getString(R.string.document_info),
                openLabel,
                context.getString(R.string.save_as),
                menuLabel,
            )
            labels.forEach { label ->
                val node = findNode(waitForAppWindow()) {
                    it.contentDescription?.toString() == label
                }
                assertNotNull("'$label' is missing from the accessibility tree", node)
                assertEquals(
                    "'$label' must be announced as a button",
                    "android.widget.Button",
                    node!!.className?.toString(),
                )
                assertTrue("'$label' must stay clickable", node.isClickable)
            }
        }
    }

    @Test
    fun disabledDocumentActionsAreStillAnnouncedButNotClickable() {
        withReader { _ ->
            listOf(
                context.getString(R.string.share_document),
                context.getString(R.string.document_info),
                context.getString(R.string.save_as),
            ).forEach { label ->
                val node = findNode(waitForAppWindow()) {
                    it.contentDescription?.toString() == label
                }
                assertNotNull("'$label' disappeared with no document", node)
                assertFalse("'$label' must be disabled with no document", node!!.isEnabled)
                assertTrue(
                    "'$label' must stay important for accessibility",
                    node.isImportantForAccessibility,
                )
            }

            listOf(openLabel, menuLabel).forEach { label ->
                val node = findNode(waitForAppWindow()) {
                    it.contentDescription?.toString() == label
                }
                assertNotNull(label, node)
                assertTrue("'$label' must stay enabled with no document", node!!.isEnabled)
                assertTrue("'$label' must be focusable", node.isFocusable)
            }
        }
    }

    @Test
    fun remoteDpadSkipsDisabledKeysAndReachesTheMenu() {
        withReader { scenario ->
            focusOpen(scenario)
            assertEquals(openLabel, focusedLabel())

            // Save as sits between Open and Menu but is disabled with no
            // document, so one Right must land on Menu, not on a dead key.
            sendDpad(scenario, KeyEvent.KEYCODE_DPAD_RIGHT)
            assertTrue(
                "Right from '$openLabel' did not reach '$menuLabel'",
                waitForFocus(menuLabel),
            )
        }
    }

    @Test
    fun remoteCenterOpensTheMenu() {
        withReader { scenario ->
            focusOpen(scenario)
            sendDpad(scenario, KeyEvent.KEYCODE_DPAD_RIGHT)
            assertTrue(waitForFocus(menuLabel))

            // KEYCODE_DPAD_CENTER is the select button on a TV remote.
            sendKeyPair(scenario, KeyEvent.KEYCODE_DPAD_CENTER)
            assertNotNull(
                "the centre button did not open the overflow menu",
                waitForNode { it.text?.toString() == exitLabel },
            )
        }
    }

    @Test
    fun keyboardEnterOpensTheMenu() {
        withReader { scenario ->
            focusOpen(scenario)
            sendDpad(scenario, KeyEvent.KEYCODE_DPAD_RIGHT)
            assertTrue(waitForFocus(menuLabel))

            sendKeyPair(scenario, KeyEvent.KEYCODE_ENTER)
            assertNotNull(
                "Enter did not open the overflow menu",
                waitForNode { it.text?.toString() == exitLabel },
            )
        }
    }

    @Test
    fun keyboardBackClosesTheMenuAndKeepsTheReader() {
        withReader { scenario ->
            focusOpen(scenario)
            sendDpad(scenario, KeyEvent.KEYCODE_DPAD_RIGHT)
            assertTrue(waitForFocus(menuLabel))
            sendKeyPair(scenario, KeyEvent.KEYCODE_ENTER)
            assertNotNull(waitForNode { it.text?.toString() == exitLabel })

            // The popup owns window focus while it is open, so waiting for the
            // activity to regain it would always time out. BACK must go to the
            // focused popup window; the activity check comes after it closes.
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            assertTrue(
                "Back did not close the overflow menu",
                waitForNodeGone { it.text?.toString() == exitLabel },
            )
            assertNotNull(
                "Back closed the reader instead of the menu",
                waitForNode { it.text?.toString() == emptyTitle },
            )
        }
    }

    @Test
    fun touchTapOpensTheMenu() {
        withReader { _ ->
            val menu = findNode(waitForAppWindow()) {
                it.contentDescription?.toString() == menuLabel
            }
            assertNotNull(menu)
            tapNode(menu!!, InputDevice.SOURCE_TOUCHSCREEN)
            assertNotNull(
                "a touch tap did not open the overflow menu",
                waitForNode { it.text?.toString() == exitLabel },
            )
        }
    }

    @Test
    fun mouseClickOpensTheMenu() {
        withReader { _ ->
            val menu = findNode(waitForAppWindow()) {
                it.contentDescription?.toString() == menuLabel
            }
            assertNotNull(menu)
            val bounds = boundsOf(menu!!)
            hover(bounds.exactCenterX(), bounds.exactCenterY())
            tapNode(menu, InputDevice.SOURCE_MOUSE)
            assertNotNull(
                "a mouse click did not open the overflow menu",
                waitForNode { it.text?.toString() == exitLabel },
            )
        }
    }

    @Test
    fun mouseHoverPaintsTheFocusRingWithoutClicking() {
        withReader { _ ->
            val menu = findNode(waitForAppWindow()) {
                it.contentDescription?.toString() == menuLabel
            }
            assertNotNull(menu)
            val bounds = boundsOf(menu!!)

            val before = screenshot()
            hover(bounds.exactCenterX(), bounds.exactCenterY())
            Thread.sleep(500)
            val after = screenshot()

            val changed = ringChange(before, after, bounds)
            assertTrue(
                "hovering '$menuLabel' did not paint the dotted focus ring " +
                    "($changed pixels changed in the ring band)",
                changed > 40,
            )
            assertNull(
                "hover must not click the button",
                waitForNode(attempts = 5) { it.text?.toString() == exitLabel },
            )
        }
    }

    @Test
    fun mouseHoverKeepsTheKeyboardFocusWhereItWas() {
        withReader { scenario ->
            focusOpen(scenario)
            val menu = findNode(waitForAppWindow()) {
                it.contentDescription?.toString() == menuLabel
            }
            assertNotNull(menu)
            val bounds = boundsOf(menu!!)

            hover(bounds.exactCenterX(), bounds.exactCenterY())
            Thread.sleep(300)
            assertEquals(
                "hovering the mouse moved the keyboard focus",
                openLabel,
                focusedLabel(),
            )
        }
    }

    @Test
    fun touchActivatesToolbarButtonOnReleaseNotPress() {
        withReader { _ ->
            val menu = findNode(waitForAppWindow()) {
                it.contentDescription?.toString() == menuLabel
            }
            assertNotNull(menu)
            val bounds = boundsOf(menu!!)
            val x = bounds.exactCenterX()
            val y = bounds.exactCenterY()
            val downTime = SystemClock.uptimeMillis()

            sendPointer(
                InputDevice.SOURCE_TOUCHSCREEN,
                MotionEvent.ACTION_DOWN,
                downTime,
                downTime,
                x,
                y,
                pressed = true,
            )
            Thread.sleep(250)
            assertNull(
                "holding the button down already activated it",
                waitForNode(attempts = 5) { it.text?.toString() == exitLabel },
            )

            sendPointer(
                InputDevice.SOURCE_TOUCHSCREEN,
                MotionEvent.ACTION_UP,
                downTime,
                SystemClock.uptimeMillis(),
                x,
                y,
                pressed = false,
            )
            instrumentation.waitForIdleSync()
            assertNotNull(
                "releasing the button did not activate it",
                waitForNode { it.text?.toString() == exitLabel },
            )
        }
    }

    @Test
    fun keyboardActivatesToolbarButtonOnKeyUpNotKeyDown() {
        withReader { scenario ->
            focusOpen(scenario)
            sendDpad(scenario, KeyEvent.KEYCODE_DPAD_RIGHT)
            assertTrue(waitForFocus(menuLabel))
            waitForWindowFocus(scenario)

            instrumentation.sendKeySync(
                KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER),
            )
            Thread.sleep(250)
            assertNull(
                "holding Enter down already activated the button",
                waitForNode(attempts = 5) { it.text?.toString() == exitLabel },
            )

            instrumentation.sendKeySync(
                KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER),
            )
            instrumentation.waitForIdleSync()
            assertNotNull(
                "releasing Enter did not activate the button",
                waitForNode { it.text?.toString() == exitLabel },
            )
        }
    }

    @Test
    fun keyboardFocusRingStaysPaintedAfterKeyRelease() {
        withReader { scenario ->
            focusOpen(scenario)
            sendDpad(scenario, KeyEvent.KEYCODE_DPAD_RIGHT)
            assertTrue(waitForFocus(menuLabel))
            Thread.sleep(200)

            val menu = findNode(waitForAppWindow()) {
                it.contentDescription?.toString() == menuLabel
            }
            assertNotNull(menu)
            val bounds = boundsOf(menu!!)

            // sendDpad already released the key; the ring must still be there.
            val focused = screenshot()
            assertEquals(
                "the key-up moved focus off '$menuLabel'",
                menuLabel,
                focusedLabel(),
            )

            // Move the keyboard focus away and capture the same band again.
            sendDpad(scenario, KeyEvent.KEYCODE_DPAD_LEFT)
            assertTrue(waitForFocus(openLabel))
            Thread.sleep(200)
            val unfocused = screenshot()

            val changed = ringChange(focused, unfocused, bounds)
            assertTrue(
                "the focus ring disappeared when the key was released " +
                    "($changed pixels changed in the ring band)",
                changed > 40,
            )
        }
    }

    /**
     * A tap on non-interactive dialog text must close the keyboard without
     * dismissing the dialog. The fixture is opened through ACTION_VIEW so the
     * Convert entry is enabled, then the Pages field is focused and a body
     * paragraph is tapped.
     */
    @Test
    fun tappingOutsideAConvertFieldClearsFocusAndKeepsTheDialog() {
        AppSettings.setLanguageTag(context, AppSettings.SYSTEM_LANGUAGE)
        val fixture = File(context.cacheDir, "convert-focus-${System.nanoTime()}.pdf")
        TestPdfWriter.write(fixture, listOf("Convert focus fixture"))
        val intent = Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setData(Uri.fromFile(fixture))

        try {
            ActivityScenario.launch<MainActivity>(intent).use { scenario ->
                waitForWindowFocus(scenario)
                Thread.sleep(500)
                waitForAppWindow()

                assertNotNull(
                    "the fixture never opened",
                    waitForNode(attempts = 100) {
                        it.contentDescription?.toString() == saveAsLabel && it.isEnabled
                    },
                )

                val menu = findNode(waitForAppWindow()) {
                    it.contentDescription?.toString() == menuLabel
                }
                assertNotNull(menu)
                assertTrue(menu!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))

                val convertText = waitForNode { it.text?.toString() == convertLabel }
                assertNotNull("the Convert menu entry is missing", convertText)
                val convert = clickableAncestor(convertText!!)
                assertNotNull("Convert is not exposed as a clickable row", convert)
                assertTrue(convert!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                assertNotNull(
                    "the Convert dialog did not open",
                    waitForNode { it.text?.toString() == convertTitle },
                )

                // The range field holds "1" for this one-page fixture, so it is
                // the only editable field with that value.
                val field = waitForNode {
                    it.isEditable && it.text?.toString() == "1"
                }
                assertNotNull("the Pages field is missing", field)
                tapNode(field!!, InputDevice.SOURCE_TOUCHSCREEN)
                assertNotNull(
                    "the Pages field did not take input focus",
                    waitForNode(attempts = 20) { it.isEditable && it.isFocused },
                )

                val body = waitForNode { it.text?.toString() == convertBody }
                assertNotNull("the dialog body is missing", body)
                tapNode(body!!, InputDevice.SOURCE_TOUCHSCREEN)

                assertTrue(
                    "tapping outside the field did not clear its focus",
                    waitForNodeGone(attempts = 20) { it.isEditable && it.isFocused },
                )
                assertNotNull(
                    "tapping outside the field closed the dialog",
                    waitForNode { it.text?.toString() == convertTitle },
                )
            }
        } finally {
            fixture.delete()
        }
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private fun withReader(body: (ActivityScenario<MainActivity>) -> Unit) {
        AppSettings.setLanguageTag(context, AppSettings.SYSTEM_LANGUAGE)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            waitForWindowFocus(scenario)
            Thread.sleep(300)
            waitForAppWindow()
            instrumentation.waitForIdleSync()
            body(scenario)
        }
    }

    private fun focusOpen(scenario: ActivityScenario<MainActivity>) {
        val open = waitForNode(attempts = 50) {
            it.contentDescription?.toString() == openLabel && it.isEnabled
        }
        assertNotNull("'$openLabel' never became enabled", open)
        open!!.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        assertTrue(
            "'$openLabel' did not take keyboard focus",
            waitForFocus(openLabel),
        )
        waitForWindowFocus(scenario)
    }

    private fun sendDpad(scenario: ActivityScenario<MainActivity>, keyCode: Int) {
        waitForWindowFocus(scenario)
        instrumentation.sendKeyDownUpSync(keyCode)
        instrumentation.waitForIdleSync()
        Thread.sleep(150)
    }

    private fun sendKeyPair(scenario: ActivityScenario<MainActivity>, keyCode: Int) {
        waitForWindowFocus(scenario)
        instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        Thread.sleep(80)
        instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        instrumentation.waitForIdleSync()
        Thread.sleep(150)
    }

    private fun waitForFocus(label: String, attempts: Int = 40): Boolean {
        repeat(attempts) {
            if (focusedLabel() == label) return true
            Thread.sleep(50)
        }
        return false
    }

    private fun focusedLabel(): String? {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return null
        if (root.packageName != context.packageName) return null
        return findNode(root) { it.isFocused }?.contentDescription?.toString()
    }

    private fun waitForAppWindow(): AccessibilityNodeInfo {
        repeat(50) {
            val root = instrumentation.uiAutomation.rootInActiveWindow
            if (root != null && root.packageName == context.packageName) return root
            Thread.sleep(100)
        }
        error("the PDFr window did not become active")
    }

    private fun waitForNode(
        attempts: Int = 50,
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? {
        repeat(attempts) {
            val roots = mutableListOf<AccessibilityNodeInfo>()
            instrumentation.uiAutomation.rootInActiveWindow?.let { roots += it }
            runCatching { instrumentation.uiAutomation.windows }
                .getOrNull()
                ?.mapNotNull { it.root }
                ?.let { roots += it }

            roots.forEach { root ->
                findNode(root, predicate)?.let { return it }
            }
            Thread.sleep(100)
        }
        return null
    }

    private fun waitForNodeGone(
        attempts: Int = 40,
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ): Boolean {
        repeat(attempts) {
            if (waitForNode(attempts = 1, predicate = predicate) == null) return true
            Thread.sleep(100)
        }
        return false
    }

    private fun findNode(
        root: AccessibilityNodeInfo,
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? {
        if (predicate(root)) return root
        for (index in 0 until root.childCount) {
            val child = root.getChild(index) ?: continue
            val match = findNode(child, predicate) ?: continue
            return match
        }
        return null
    }

    /**
     * Walks from a menu caption to the row that owns the click action. Material
     * can expose the caption and the clickable row as separate nodes, so the
     * parent is what actually responds to a screen reader's click.
     */
    private fun clickableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        repeat(5) {
            val candidate = current ?: return null
            if (candidate.isClickable) return candidate
            current = runCatching { candidate.parent }.getOrNull()
        }
        return null
    }

    private fun boundsOf(node: AccessibilityNodeInfo): Rect {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        return rect
    }

    private fun tapNode(node: AccessibilityNodeInfo, source: Int) {
        val bounds = boundsOf(node)
        val x = bounds.exactCenterX()
        val y = bounds.exactCenterY()
        val downTime = SystemClock.uptimeMillis()
        sendPointer(source, MotionEvent.ACTION_DOWN, downTime, downTime, x, y, pressed = true)
        Thread.sleep(60)
        sendPointer(
            source,
            MotionEvent.ACTION_UP,
            downTime,
            SystemClock.uptimeMillis(),
            x,
            y,
            pressed = false,
        )
        instrumentation.waitForIdleSync()
        Thread.sleep(300)
    }

    private fun hover(x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        sendPointer(
            InputDevice.SOURCE_MOUSE,
            MotionEvent.ACTION_HOVER_ENTER,
            now,
            now,
            x,
            y,
            pressed = false,
        )
        sendPointer(
            InputDevice.SOURCE_MOUSE,
            MotionEvent.ACTION_HOVER_MOVE,
            now,
            SystemClock.uptimeMillis(),
            x,
            y,
            pressed = false,
        )
        instrumentation.waitForIdleSync()
    }

    private fun sendPointer(
        source: Int,
        action: Int,
        downTime: Long,
        eventTime: Long,
        x: Float,
        y: Float,
        pressed: Boolean,
    ) {
        val event = if (source == InputDevice.SOURCE_MOUSE) {
            // The property setters for buttonState/actionButton are not in the
            // public Kotlin stubs, so build the mouse event through the full
            // obtain() overload that takes them explicitly.
            val properties = arrayOf(
                MotionEvent.PointerProperties().apply {
                    id = 0
                    toolType = MotionEvent.TOOL_TYPE_MOUSE
                },
            )
            val coords = arrayOf(
                MotionEvent.PointerCoords().apply {
                    this.x = x
                    this.y = y
                    pressure = if (pressed) 1f else 0f
                    size = 1f
                },
            )
            MotionEvent.obtain(
                downTime,
                eventTime,
                action,
                1,
                properties,
                coords,
                0,
                if (pressed) MotionEvent.BUTTON_PRIMARY else 0,
                1f,
                1f,
                0,
                0,
                InputDevice.SOURCE_MOUSE,
                0,
            )
        } else {
            MotionEvent.obtain(downTime, eventTime, action, x, y, 0).apply {
                this.source = source
            }
        }
        try {
            instrumentation.uiAutomation.injectInputEvent(event, true)
        } finally {
            event.recycle()
        }
    }

    private fun screenshot(): Bitmap {
        repeat(10) {
            val shot = instrumentation.uiAutomation.takeScreenshot()
            if (shot != null) {
                // Screenshots can be HARDWARE bitmaps, whose pixels cannot be
                // read; copy once so every check sees a plain ARGB buffer.
                return if (shot.config == Bitmap.Config.HARDWARE) {
                    shot.copy(Bitmap.Config.ARGB_8888, false)
                } else {
                    shot
                }
            }
            Thread.sleep(100)
        }
        error("the screen could not be captured")
    }

    /**
     * Counts pixels that changed between the two screenshots in the narrow band
     * where [classicButton] paints the dotted focus rectangle. The band starts
     * outside the one-pixel bevel and ends before the centred icon, so only the
     * ring can change it. Comparing pixels instead of counting dark ones keeps
     * the check working on the dark and AMOLED themes, where the ring is white.
     */
    private fun ringChange(before: Bitmap, after: Bitmap, bounds: Rect): Int {
        val density = context.resources.displayMetrics.density
        val low = (7 * density).toInt()
        val high = (12 * density).toInt()
        var changed = 0
        for (y in bounds.top until bounds.bottom) {
            for (x in bounds.left until bounds.right) {
                val edge = minOf(
                    x - bounds.left,
                    bounds.right - 1 - x,
                    y - bounds.top,
                    bounds.bottom - 1 - y,
                )
                if (edge < low || edge > high) continue
                val first = before.getPixel(x, y)
                val second = after.getPixel(x, y)
                val delta = abs(Color.red(first) - Color.red(second)) +
                    abs(Color.green(first) - Color.green(second)) +
                    abs(Color.blue(first) - Color.blue(second))
                if (delta > 60) changed += 1
            }
        }
        return changed
    }

    private fun waitForWindowFocus(scenario: ActivityScenario<MainActivity>) {
        repeat(100) {
            if (hasWindowFocus(scenario)) return
            Thread.sleep(100)
        }
        error("the PDFr activity did not gain window focus")
    }

    private fun hasWindowFocus(scenario: ActivityScenario<MainActivity>): Boolean {
        var focused = false
        scenario.onActivity { focused = it.hasWindowFocus() }
        return focused
    }
}
