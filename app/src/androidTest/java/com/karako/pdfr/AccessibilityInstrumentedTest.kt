package com.karako.pdfr

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.karako.pdfr.data.AppSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Reads the real accessibility tree of the reader.
 *
 * The toolbar is the one place where a keyboard, a TV remote and a screen
 * reader all have to agree, so the tests check its labels, its touch targets,
 * the fixed left-to-right order and the Tab chain that must still reach the
 * overflow menu when the document actions are disabled.
 */
@RunWith(AndroidJUnit4::class)
class AccessibilityInstrumentedTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext

    @After
    fun tearDown() {
        AppSettings.setLanguageTag(context, AppSettings.SYSTEM_LANGUAGE)
    }

    @Test
    fun toolbarExposesLabelsAndLargeEnoughTargets() {
        ActivityScenario.launch(MainActivity::class.java).use {
            val root = waitForAppWindow()

            val expected = listOf(
                R.string.share_document,
                R.string.document_info,
                R.string.open_another,
                R.string.save_as,
                R.string.more_options,
            )
            val nodes = expected.map { id ->
                val label = context.getString(id)
                val node = findNode(root) { it.contentDescription?.toString() == label }
                assertNotNull(
                    "the toolbar button '$label' is missing from the accessibility tree",
                    node
                )
                node!!
            }

            val density = context.resources.displayMetrics.density
            val minimum = 48 * density
            nodes.forEach { node ->
                val bounds = android.graphics.Rect()
                node.getBoundsInScreen(bounds)
                assertTrue(
                    "a toolbar target is smaller than 48dp: $bounds",
                    bounds.width() >= minimum && bounds.height() >= minimum,
                )
            }

            // Share, Info, Open, Save, Menu must stay in this order.
            val lefts = nodes.map { node ->
                val bounds = android.graphics.Rect()
                node.getBoundsInScreen(bounds)
                bounds.left
            }
            assertEquals(lefts.sorted(), lefts)
        }
    }

    @Test
    fun emptyStateDisablesOnlyTheDocumentActions() {
        ActivityScenario.launch(MainActivity::class.java).use {
            val root = waitForAppWindow()

            fun enabled(id: Int): Boolean {
                val label = context.getString(id)
                val node = findNode(root) { it.contentDescription?.toString() == label }
                assertNotNull(label, node)
                return node!!.isEnabled
            }

            assertFalse(enabled(R.string.share_document))
            assertFalse(enabled(R.string.document_info))
            assertFalse(enabled(R.string.save_as))
            // Open and the menu stay usable with no document.
            assertTrue(enabled(R.string.open_another))
            assertTrue(enabled(R.string.more_options))
        }
    }

    @Test
    fun tabReachesTheOverflowMenuAndOpensIt() {
        // The class has a Hebrew test; make sure this one starts from the
        // default language even if JUnit runs them in a different order.
        AppSettings.setLanguageTag(context, AppSettings.SYSTEM_LANGUAGE)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            // A previous scenario can still be finishing, so the active window
            // may be its stale one and injected keys would go nowhere. Wait for
            // this activity to own the input focus before traversing.
            waitForWindowFocus(scenario)
            Thread.sleep(300)
            waitForAppWindow()
            instrumentation.waitForIdleSync()
            val menuLabel = context.getString(R.string.more_options)

            // An overflow popup left open by an earlier test is its own window
            // and would receive the Tab keys, so close it before traversing.
            val exitLabel = context.getString(R.string.exit)
            if (waitForNode(attempts = 3) { it.text?.toString() == exitLabel } != null) {
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                assertTrue(
                    "a leftover overflow menu did not close",
                    waitForNodeGone { it.text?.toString() == exitLabel },
                )
            }

            // Wait until the empty state has settled and the menu reports
            // enabled, so the first Tab cannot land before the toolbar is
            // interactive.
            assertNotNull(
                "the overflow button never became enabled",
                waitForNode(attempts = 50) {
                    it.contentDescription?.toString() == menuLabel && it.isEnabled
                },
            )

            // Read the focus from a fresh snapshot every time. A snapshot taken
            // right after a Tab can still report the node that is about to lose
            // focus, and pressing OK then lands on the wrong button.
            fun focusedLabel(): String? {
                val root = instrumentation.uiAutomation.rootInActiveWindow ?: return null
                if (root.packageName != context.packageName) return null
                return findNode(root) { it.isFocused }?.contentDescription?.toString()
            }

            fun focusedInfo(): String {
                val root = instrumentation.uiAutomation.rootInActiveWindow ?: return "no-root"
                if (root.packageName != context.packageName) return "other:${root.packageName}"
                val found = mutableListOf<String>()
                fun walk(node: AccessibilityNodeInfo) {
                    if (node.isFocused) {
                        val rect = android.graphics.Rect()
                        node.getBoundsInScreen(rect)
                        found += "${node.className}/${node.contentDescription}/$rect"
                    }
                    for (index in 0 until node.childCount) {
                        node.getChild(index)?.let { walk(it) }
                    }
                }
                walk(root)
                return if (found.isEmpty()) "none" else found.joinToString(" | ")
            }

            // Record what Tab visits so a failure says whether traversal moved
            // at all or merely skipped the menu.
            val visited = mutableListOf<String>()

            // The accessibility tree reports the new focus before the window
            // really receives it, and the node can flicker out for a frame.
            // Pressing Enter in that window activates the previous button (the
            // Open document picker), so require the label to stay put for a
            // moment first.
            fun waitForMenuFocus(timeoutMs: Long = 1500): Boolean {
                val deadline = System.currentTimeMillis() + timeoutMs
                var stableSince = 0L
                while (System.currentTimeMillis() < deadline) {
                    if (focusedLabel() == menuLabel) {
                        if (stableSince == 0L) stableSince = System.currentTimeMillis()
                        if (System.currentTimeMillis() - stableSince >= 300) return true
                    } else {
                        stableSince = 0L
                    }
                    Thread.sleep(80)
                }
                return false
            }

            var reached = false
            var opened: AccessibilityNodeInfo? = null
            for (attempt in 0..12) {
                // A finishing scenario can steal focus between iterations.
                waitForWindowFocus(scenario)
                val info = focusedInfo()
                visited += "#$attempt $info focus=${hasWindowFocus(scenario)}"
                val label = focusedLabel()
                if (label == menuLabel && waitForMenuFocus()) {
                    reached = true
                    // KEYCODE_DPAD_CENTER is the select button on a TV remote.
                    waitForWindowFocus(scenario)
                    instrumentation.sendKeySync(
                        KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER),
                    )
                    Thread.sleep(80)
                    instrumentation.sendKeySync(
                        KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER),
                    )
                    opened = waitForNode(attempts = 20) { it.text?.toString() == exitLabel }
                    if (opened != null) break
                }
                waitForWindowFocus(scenario)
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)
                instrumentation.waitForIdleSync()
                Thread.sleep(100)
            }
            assertTrue("Tab never reached '$menuLabel'; visited $visited", reached)
            assertNotNull("the overflow menu did not open from the keyboard", opened)
        }
    }

    @Test
    fun hebrewKeepsTheToolbarOrderAndTranslatesTheMenu() {
        AppSettings.setLanguageTag(context, "he")
        val hebrew = AppSettings.wrap(context)

        ActivityScenario.launch(MainActivity::class.java).use {
            val root = waitForAppWindow()

            val expected = listOf(
                R.string.share_document,
                R.string.document_info,
                R.string.open_another,
                R.string.save_as,
                R.string.more_options,
            )
            val lefts = expected.map { id ->
                val label = hebrew.getString(id)
                assertFalse(
                    "Hebrew label for $id fell back to English",
                    label == context.getString(id)
                )
                val node = findNode(root) { it.contentDescription?.toString() == label }
                assertNotNull("'$label' is missing from the Hebrew toolbar", node)
                val bounds = android.graphics.Rect()
                node!!.getBoundsInScreen(bounds)
                bounds.left
            }

            // The toolbar does not mirror: Share stays left of Menu.
            assertEquals(lefts.sorted(), lefts)

            // The menu itself is translated and mirrored.
            val menuLabel = hebrew.getString(R.string.more_options)
            val menu = findNode(root) { it.contentDescription?.toString() == menuLabel }
            assertNotNull(menu)
            assertTrue(menu!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))

            val exitLabel = hebrew.getString(R.string.exit)
            val popup = waitForNode { it.text?.toString() == exitLabel }
            assertNotNull(
                "the Hebrew overflow menu is missing '$exitLabel'",
                popup,
            )

            // The popup is its own window and outlives the scenario for a
            // moment. Close it here so the next test starts from the toolbar.
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            assertTrue(
                "the Hebrew overflow menu did not close",
                waitForNodeGone { it.text?.toString() == exitLabel },
            )
        }
    }

    /**
     * Convert is the second way to produce a PDF, so its menu row has to be
     * announced, enabled, large enough to touch and placed immediately below
     * Save as. The fixture is opened through ACTION_VIEW, the same entry point
     * a file manager uses, so the test exercises the real document state rather
     * than an empty reader.
     */
    @Test
    fun convertMenuEntryIsAnnouncedAndSitsDirectlyBelowSaveAs() {
        AppSettings.setLanguageTag(context, AppSettings.SYSTEM_LANGUAGE)
        val fixture = File(context.cacheDir, "convert-menu-${System.nanoTime()}.pdf")
        TestPdfWriter.write(fixture, listOf("Convert menu fixture"))
        val intent = Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setData(Uri.fromFile(fixture))

        try {
            ActivityScenario.launch<MainActivity>(intent).use { scenario ->
                waitForWindowFocus(scenario)
                Thread.sleep(500)
                waitForAppWindow()

                // The menu keeps Save as disabled until the document is ready;
                // using it as the readiness gate avoids a race with the import.
                val saveAsLabel = context.getString(R.string.save_as)
                assertNotNull(
                    "the fixture never opened",
                    waitForNode(attempts = 100) {
                        it.contentDescription?.toString() == saveAsLabel && it.isEnabled
                    },
                )

                val menuLabel = context.getString(R.string.more_options)
                val menu = findNode(waitForAppWindow()) {
                    it.contentDescription?.toString() == menuLabel
                }
                assertNotNull(menu)
                assertTrue(menu!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))

                val convertLabel = context.getString(R.string.convert_to_pdf)
                val convertText = waitForNode { it.text?.toString() == convertLabel }
                assertNotNull("the Convert to PDF menu entry is missing", convertText)
                val convert = clickableAncestor(convertText!!)
                assertNotNull("Convert is not exposed as a clickable row", convert)
                convert!!

                assertTrue("Convert must stay enabled for an open document", convert.isEnabled)
                assertTrue("Convert must stay clickable", convert.isClickable)
                assertTrue(
                    "Convert must stay important for accessibility",
                    convert.isImportantForAccessibility,
                )

                val density = context.resources.displayMetrics.density
                val convertBounds = android.graphics.Rect()
                convert.getBoundsInScreen(convertBounds)
                assertTrue(
                    "the Convert target is shorter than 48dp: $convertBounds",
                    convertBounds.height() >= 48 * density,
                )

                // Save as carries the format, for example "Save as (PDF)".
                val saveMenuLabel = context.getString(R.string.save_as_named, "PDF")
                val saveText = waitForNode { it.text?.toString() == saveMenuLabel }
                assertNotNull("the Save as menu entry is missing", saveText)
                val save = clickableAncestor(saveText!!)
                assertNotNull("Save as is not exposed as a clickable row", save)
                val saveBounds = android.graphics.Rect()
                save!!.getBoundsInScreen(saveBounds)

                // Rows are stacked without a gap. A different row between the
                // two would push Convert down by at least its own height.
                val gap = convertBounds.top - saveBounds.bottom
                assertTrue(
                    "Convert is not directly below Save as: gap=${gap}px, " +
                            "save=$saveBounds, convert=$convertBounds",
                    gap >= -density && gap <= 2 * density,
                )

                // Leave the popup closed for the next test.
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            }
        } finally {
            fixture.delete()
        }
    }

    /**
     * Walks from a menu caption to the row that owns the click action.
     *
     * Material's menu row and the Compose text inside it can surface as
     * separate accessibility nodes: the caption carries the text while the
     * clickable row is its parent. Using the parent keeps the bounds, enabled
     * state and click target of the row that a screen reader actually selects.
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

    private fun waitForAppWindow(): AccessibilityNodeInfo =
        TestWait.value(5_000) {
            instrumentation.uiAutomation.rootInActiveWindow
                ?.takeIf { it.packageName == context.packageName }
        } ?: error("the PDFr window did not become active")

    /** Waits until [scenario]'s activity, not a finishing one, has input focus. */
    private fun waitForWindowFocus(scenario: ActivityScenario<MainActivity>) {
        if (!TestWait.until(10_000) { hasWindowFocus(scenario) }) {
            error("the PDFr activity did not gain window focus")
        }
    }

    private fun hasWindowFocus(scenario: ActivityScenario<MainActivity>): Boolean {
        var focused = false
        scenario.onActivity { focused = it.hasWindowFocus() }
        return focused
    }

    /**
     * Looks for [predicate] in the active window and in every other window the
     * app owns, because a menu popup is its own window and may not be the one
     * `rootInActiveWindow` reports while it is still animating in.
     */
    private fun waitForNode(
        attempts: Int = 50,
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? =
        TestWait.value(timeoutMs = attempts * TestWait.INTERVAL_MS) {
            findNodeNow(predicate)
        }

    /** Scans every live window once; the polling and the deadline live in [TestWait]. */
    private fun findNodeNow(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val roots = mutableListOf<AccessibilityNodeInfo>()
        instrumentation.uiAutomation.rootInActiveWindow?.let { roots += it }
        runCatching { instrumentation.uiAutomation.windows }
            .getOrNull()
            ?.mapNotNull { it.root }
            ?.let { roots += it }

        roots.forEach { root ->
            findNode(root, predicate)?.let { return it }
        }
        return null
    }

    /** Waits until [predicate] matches nothing in any window the app owns. */
    private fun waitForNodeGone(
        attempts: Int = 40,
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ): Boolean = TestWait.until(timeoutMs = attempts * TestWait.INTERVAL_MS) {
        findNodeNow(predicate) == null
    }

    private fun findNode(
        root: AccessibilityNodeInfo,
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? {
        if (predicate(root)) return root
        for (index in 0 until root.childCount) {
            val child = root.getChild(index) ?: continue
            val match = findNode(child, predicate)
            if (match != null) return match
        }
        return null
    }
}
