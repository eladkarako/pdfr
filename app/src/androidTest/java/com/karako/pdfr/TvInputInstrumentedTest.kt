package com.karako.pdfr

import android.app.UiModeManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.karako.pdfr.data.AppSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Drives the reader the way a TV remote does.
 *
 * The manifest checks in [TvSupportInstrumentedTest] run on every device. These
 * cases need a real television configuration: they start the app from the
 * leanback launcher and move the D-pad through the overflow menu and a dialog.
 * On the phone AVD they are skipped instead of failing, so the same test APK
 * still runs there. Start the leanback AVD to execute them:
 *
 * ```bat
 * tools\start-emulator.bat pdfr_tv
 * tools\run-instrumented-tests.bat com.karako.pdfr.TvInputInstrumentedTest
 * ```
 */
@RunWith(AndroidJUnit4::class)
class TvInputInstrumentedTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private val openLabel get() = context.getString(R.string.open_another)
    private val menuLabel get() = context.getString(R.string.more_options)
    private val emptyTitle get() = context.getString(R.string.empty_title)
    private val saveAsLabel get() = context.getString(R.string.save_as)
    private val saveAsRow get() = context.getString(R.string.save_as_named, "PDF")
    private val shareRow get() = context.getString(R.string.share_document)
    private val documentInfoRow get() = context.getString(R.string.document_info)
    private val filePropertiesLabel get() = context.getString(R.string.file_properties)
    private val convertLabel get() = context.getString(R.string.convert_to_pdf)
    private val convertTitle get() = context.getString(R.string.convert_title)
    private val convertBody get() = context.getString(R.string.convert_body)
    private val cancelLabel get() = context.getString(R.string.cancel)
    private val settingsRow get() = context.getString(R.string.settings_open)
    private val settingsTitle get() = context.getString(R.string.settings_title)
    private val exitLabel get() = context.getString(R.string.exit)

    @Before
    fun requireTelevision() {
        // Skip on the phone AVD; run on the leanback AVD only.
        assumeTrue(
            "TV input checks need the leanback AVD " +
                "(tools\\start-emulator.bat pdfr_tv)",
            isTelevision(),
        )
    }

    @After
    fun tearDown() {
        AppSettings.setLanguageTag(context, AppSettings.SYSTEM_LANGUAGE)
    }

    @Test
    fun televisionModeReportsTheLeanbackFeature() {
        val configuration = context.resources.configuration
        assertEquals(
            "the TV AVD must boot in television UI mode",
            Configuration.UI_MODE_TYPE_TELEVISION,
            configuration.uiMode and Configuration.UI_MODE_TYPE_MASK,
        )
        assertTrue(
            "the TV system image must declare the leanback feature",
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK),
        )

        val uiModeManager = context.getSystemService(UiModeManager::class.java)
        assertNotNull("UiModeManager is missing on the TV AVD", uiModeManager)
        assertEquals(
            Configuration.UI_MODE_TYPE_TELEVISION,
            uiModeManager!!.currentModeType,
        )
    }

    @Test
    fun leanbackLauncherIntentStartsTheReader() {
        AppSettings.setLanguageTag(context, AppSettings.SYSTEM_LANGUAGE)
        val intent = context.packageManager
            .getLeanbackLaunchIntentForPackage(context.packageName)
        assertNotNull("the leanback launcher entry is missing", intent)
        assertEquals(Intent.ACTION_MAIN, intent!!.action)

        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            waitForWindowFocus(scenario)
            waitForAppWindow()
            assertNotNull(
                "the leanback entry did not reach the empty reader",
                waitForNode { it.text?.toString() == emptyTitle },
            )
        }
    }

    @Test
    fun dpadOpensSettingsAndBackReturnsToTheReader() {
        withReader { scenario ->
            openOverflowWithDpad(scenario)

            val reachedSettings = reachMenuRow(settingsRow)
            assertTrue(
                "the D-pad never reached the '$settingsRow' row; saw $lastFocusWalk",
                reachedSettings,
            )
            sendMenuKey(KeyEvent.KEYCODE_DPAD_CENTER)
            assertNotNull(
                "the centre button did not open the Settings dialog",
                waitForNode { it.text?.toString() == settingsTitle },
            )
            // The title proves the dialog composed, not that its window owns
            // the focus yet. A Back sent in that gap goes to the reader.
            Thread.sleep(250)

            // Back must dismiss the dialog and leave the reader behind it.
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            assertTrue(
                "Back did not close the Settings dialog",
                waitForNodeGone { it.text?.toString() == settingsTitle },
            )
            assertNotNull(
                "Back closed the reader instead of the dialog",
                waitForNode { it.text?.toString() == emptyTitle },
            )
        }
    }

    /**
     * A PDF is opened through ACTION_VIEW so the Convert row is enabled, then
     * the whole trip is done with the remote: open the menu, walk to Convert,
     * walk down the form to Cancel and press the centre button.
     */
    @Test
    fun dpadActivatesCancelInTheConvertDialog() {
        AppSettings.setLanguageTag(context, AppSettings.SYSTEM_LANGUAGE)
        val fixture = File(context.cacheDir, "tv-convert-${System.nanoTime()}.pdf")
        TestPdfWriter.write(fixture, listOf("TV convert fixture"))
        val intent = Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setData(Uri.fromFile(fixture))

        try {
            ActivityScenario.launch<MainActivity>(intent).use { scenario ->
                waitForWindowFocus(scenario)
                Thread.sleep(500)
                waitForAppWindow()

                assertNotNull(
                    "the fixture never opened; windows: ${windowSummary()}",
                    waitForNode(attempts = 100) {
                        it.contentDescription?.toString() == saveAsLabel && it.isEnabled
                    },
                )

                openConvertWithDpad(scenario)

                // The dialog is a long form and opens on the page-range field,
                // so the remote has to walk down to the buttons.
                val cancel = waitForNode { it.text?.toString() == cancelLabel }
                assertNotNull("the Cancel button is missing", cancel)
                val reachedCancel = walkToCaption(cancelLabel, steps = 40)
                assertTrue(
                    "the D-pad never reached the '$cancelLabel' button; saw $lastFocusWalk",
                    reachedCancel,
                )

                sendMenuKey(KeyEvent.KEYCODE_DPAD_CENTER)
                assertTrue(
                    "the centre button did not press Cancel",
                    waitForNodeGone { it.text?.toString() == convertBody },
                )
                assertNotNull(
                    "Cancel closed the reader instead of the dialog",
                    waitForNode {
                        it.contentDescription?.toString() == saveAsLabel && it.isEnabled
                    },
                )
            }
        } finally {
            fixture.delete()
        }
    }

    /**
     * The popup follows the toolbar order, so a viewer only has to learn one
     * direction: Share → Document info → Open → Save as → Convert.
     */
    @Test
    fun dpadWalksTheMenuRowsInOrder() {
        withPdf { scenario ->
            openOverflowWithDpad(scenario)

            val expected = listOf(shareRow, documentInfoRow, openLabel, saveAsRow, convertLabel)
            val seen = walkMenuRows(convertLabel, steps = 6)
            assertEquals(
                "the D-pad walk must follow the toolbar order; saw $lastFocusWalk",
                expected,
                seen.take(expected.size),
            )
        }
    }

    /** Settings is below the fold once a document adds rows; the remote must still reach it. */
    @Test
    fun dpadReachesSettingsWithADocumentOpen() {
        withPdf { scenario ->
            openOverflowWithDpad(scenario)
            assertTrue(
                "the D-pad never reached the '$settingsRow' row; saw $lastFocusWalk",
                reachMenuRow(settingsRow, attempts = 16),
            )
        }
    }

    /**
     * Exit is the last row with a document open. The walk stops there instead of
     * pressing it, because Exit removes the task and ends the test process.
     */
    @Test
    fun dpadReachesExitWithADocumentOpen() {
        withPdf { scenario ->
            openOverflowWithDpad(scenario)
            assertTrue(
                "the D-pad never reached the '$exitLabel' row; saw $lastFocusWalk",
                reachMenuRow(exitLabel, attempts = 18),
            )
        }
    }

    /** Down must leave the Pages field so a remote can reach Cancel and Write PDF. */
    @Test
    fun dpadDownLeavesTheConvertPagesField() {
        withPdf { scenario ->
            openConvertWithDpad(scenario)
            assertTrue(
                "the Convert dialog did not start on the Pages field; saw ${settledCaption()}",
                waitForCaption("1"),
            )
            assertTrue(
                "the soft keyboard must stay hidden on a TV, or it eats the D-pad",
                waitForImeHidden(scenario),
            )

            sendMenuKey(KeyEvent.KEYCODE_DPAD_DOWN)
            val after = settledCaption()
            assertNotEquals("Down kept the focus in the Pages field", "1", after)
            assertNotNull(
                "Down closed the Convert dialog",
                waitForNode { it.text?.toString() == convertTitle },
            )
        }
    }

    /** Back closes the menu and leaves the document on screen. */
    @Test
    fun dpadBackClosesTheMenuAndKeepsTheReader() {
        withPdf { scenario ->
            openOverflowWithDpad(scenario)

            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            assertTrue(
                "Back did not close the overflow menu",
                waitForNodeGone { it.text?.toString() == convertLabel },
            )
            assertNotNull(
                "Back closed the reader instead of the menu",
                waitForNode { it.contentDescription?.toString() == saveAsLabel && it.isEnabled },
            )
        }
    }

    /** Document info is the second row and its own Back returns to the reader. */
    @Test
    fun dpadOpensDocumentInfoAndBackReturnsToTheReader() {
        withPdf { scenario ->
            openOverflowWithDpad(scenario)
            assertTrue(
                "the D-pad never reached '$documentInfoRow'; saw $lastFocusWalk",
                reachMenuRow(documentInfoRow),
            )

            sendMenuKey(KeyEvent.KEYCODE_DPAD_CENTER)
            assertNotNull(
                "the centre button did not open Document info",
                waitForNode { it.text?.toString() == filePropertiesLabel },
            )
            // Let the dialog window take the focus before Back, or the reader
            // window receives the key and the dialog stays up.
            Thread.sleep(250)

            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            assertTrue(
                "Back did not close Document info",
                waitForNodeGone { it.text?.toString() == filePropertiesLabel },
            )
            assertNotNull(
                "Back closed the reader instead of the dialog",
                waitForNode { it.contentDescription?.toString() == saveAsLabel && it.isEnabled },
            )
        }
    }

    /** Back closes the Convert dialog without touching the document behind it. */
    @Test
    fun dpadBackDismissesTheConvertDialog() {
        withPdf { scenario ->
            openConvertWithDpad(scenario)

            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            assertTrue(
                "Back did not close the Convert dialog",
                waitForNodeGone { it.text?.toString() == convertBody },
            )
            assertNotNull(
                "Back closed the reader instead of the dialog",
                waitForNode { it.contentDescription?.toString() == saveAsLabel && it.isEnabled },
            )
        }
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    /** Opens a one-page PDF and fails unless the reader accepts it. */
    private fun withPdf(body: (ActivityScenario<MainActivity>) -> Unit) {
        AppSettings.setLanguageTag(context, AppSettings.SYSTEM_LANGUAGE)
        val fixture = File(context.cacheDir, "tv-${System.nanoTime()}.pdf")
        TestPdfWriter.write(fixture, listOf("TV fixture"))
        val intent = Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setData(Uri.fromFile(fixture))

        try {
            ActivityScenario.launch<MainActivity>(intent).use { scenario ->
                waitForWindowFocus(scenario)
                Thread.sleep(500)
                waitForAppWindow()
                assertNotNull(
                    "the fixture never opened; windows: ${windowSummary()}",
                    waitForNode(attempts = 100) {
                        it.contentDescription?.toString() == saveAsLabel && it.isEnabled
                    },
                )
                body(scenario)
            }
        } finally {
            fixture.delete()
        }
    }

    /** Opens the overflow menu and walks to Convert, leaving the dialog open. */
    private fun openConvertWithDpad(scenario: ActivityScenario<MainActivity>) {
        openOverflowWithDpad(scenario)
        assertTrue(
            "the D-pad never reached the '$convertLabel' row; saw $lastFocusWalk",
            reachMenuRow(convertLabel),
        )
        sendMenuKey(KeyEvent.KEYCODE_DPAD_CENTER)
        assertNotNull(
            "the centre button did not open the Convert dialog",
            waitForNode { it.text?.toString() == convertBody },
        )
        // The body text is in the tree as soon as the dialog composes, which can
        // still be before its window owns the focus. A key sent in that gap goes
        // to the reader and the dialog ignores it. The Pages field taking focus
        // proves the dialog window is the active one.
        assertNotNull(
            "the Convert dialog never took focus on its Pages field",
            waitForNode { it.isEditable && it.isFocused },
        )
        Thread.sleep(200)
    }

    /**
     * Walks down the popup and returns the captions in the order the focus
     * visited them, stopping once [stopAt] is reached.
     */
    private fun walkMenuRows(stopAt: String, steps: Int): List<String> {
        val seen = mutableListOf<String>()
        repeat(steps) {
            val current = settledCaption()
            seen += current ?: "none"
            if (current == stopAt) {
                lastFocusWalk = seen.joinToString(" -> ")
                return seen
            }
            sendMenuKey(KeyEvent.KEYCODE_DPAD_DOWN)
        }
        val current = settledCaption()
        seen += current ?: "none"
        lastFocusWalk = seen.joinToString(" -> ")
        return seen
    }

    /** True while the soft keyboard occupies part of the screen. */
    private fun isImeVisible(scenario: ActivityScenario<MainActivity>): Boolean {
        var visible = false
        scenario.onActivity { activity ->
            visible = ViewCompat.getRootWindowInsets(activity.window.decorView)
                ?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }
        return visible
    }

    /**
     * Waits for the soft keyboard to leave. The field hides it on focus and
     * again shortly afterwards to win the race with Compose's own show
     * request, so a single read taken as the dialog opens can still see it.
     */
    private fun waitForImeHidden(
        scenario: ActivityScenario<MainActivity>,
        timeoutMs: Long = 2000,
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!isImeVisible(scenario)) return true
            Thread.sleep(100)
        }
        return false
    }

    private fun isTelevision(): Boolean {
        val mode = context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
        return mode == Configuration.UI_MODE_TYPE_TELEVISION
    }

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

    /** Focuses Open, then walks right until the overflow button is focused. */
    private fun openOverflowWithDpad(scenario: ActivityScenario<MainActivity>) {
        val open = waitForNode(attempts = 50) {
            it.contentDescription?.toString() == openLabel && it.isEnabled
        }
        assertNotNull("'$openLabel' never became enabled", open)
        assertTrue(open!!.performAction(AccessibilityNodeInfo.ACTION_FOCUS))
        assertTrue(
            "'$openLabel' did not take D-pad focus",
            waitForCaption(openLabel),
        )
        waitForWindowFocus(scenario)

        // With a document open, Save as sits between Open and Menu and stays
        // enabled, so one Right is not enough.
        var moves = 0
        while (settledCaption() != menuLabel && moves < 4) {
            sendDpad(scenario, KeyEvent.KEYCODE_DPAD_RIGHT)
            moves += 1
        }
        assertTrue(
            "Right from '$openLabel' did not reach '$menuLabel'",
            settledCaption() == menuLabel,
        )
        Thread.sleep(250)

        // KEYCODE_DPAD_CENTER is the select button on a TV remote.
        sendKeyPair(scenario, KeyEvent.KEYCODE_DPAD_CENTER)
        // Convert is the last row that is always present and never appears on
        // the toolbar, so it is a reliable sign that the popup is up. Exit and
        // Settings sit below the fold once a document adds its extra rows.
        assertNotNull(
            "the centre button did not open the overflow menu",
            waitForNode { it.text?.toString() == convertLabel },
        )
        // A popup composes its rows before it owns the window focus. A key
        // sent in that gap goes to the reader underneath, so wait until one of
        // the rows is focused before sending Back or another Centre press.
        assertTrue(
            "the overflow menu never took the focus; saw ${settledCaption()}",
            waitForMenuFocus(),
        )
    }

    /**
     * True once a popup row owns the focus. The row must be one of the menu
     * captions, so the toolbar button that opened the popup cannot pass for it.
     */
    private fun waitForMenuFocus(timeoutMs: Long = 2000): Boolean {
        val rows = setOf(
            shareRow,
            documentInfoRow,
            openLabel,
            saveAsRow,
            saveAsLabel,
            convertLabel,
            settingsRow,
            exitLabel,
        )
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val caption = focusedCaption()
            if (caption != null && caption in rows) return true
            Thread.sleep(50)
        }
        return false
    }

    private var lastFocusWalk = ""

    /**
     * Walks down the open popup until [caption] owns the focus. Disabled rows
     * are skipped by the platform, so the number of steps depends on the state.
     */
    private fun reachMenuRow(caption: String, attempts: Int = 14): Boolean =
        walkToCaption(caption, steps = attempts)

    /**
     * Presses [keyCode] until [caption] owns the focus. Every press waits for
     * the focus to settle first: key events arrive asynchronously, so a read
     * taken too early still reports the row that had the focus before, and a
     * second press based on that stale reading overshoots the intended target.
     */
    private fun walkToCaption(
        caption: String,
        keyCode: Int = KeyEvent.KEYCODE_DPAD_DOWN,
        steps: Int = 14,
    ): Boolean {
        val seen = mutableListOf<String>()
        repeat(steps) {
            val current = settledCaption()
            seen += current ?: "none"
            if (current == caption) {
                lastFocusWalk = seen.joinToString(" -> ")
                return true
            }
            sendMenuKey(keyCode)
        }
        val current = settledCaption()
        seen += current ?: "none"
        lastFocusWalk = seen.joinToString(" -> ")
        return current == caption
    }

    /** Sends a key while the popup or a dialog owns the window focus. */
    private fun sendMenuKey(keyCode: Int) {
        instrumentation.sendKeyDownUpSync(keyCode)
        instrumentation.waitForIdleSync()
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

    /**
     * Waits until [caption] owns the focus and has stayed there for a moment.
     * The accessibility tree updates a frame or two after the real focus, so a
     * single read can point at the row that is about to lose it.
     */
    private fun waitForCaption(caption: String, timeoutMs: Long = 1500): Boolean =
        settledCaption(timeoutMs) == caption

    /**
     * Returns the focused caption once it has stopped changing.
     *
     * Key events are delivered asynchronously: a read taken right after a press
     * can still report the row that had the focus before it, and a second press
     * based on that stale reading overshoots the intended row. Waiting for the
     * caption to hold still keeps one press per step.
     */
    private fun settledCaption(timeoutMs: Long = 2000): String? {
        val deadline = System.currentTimeMillis() + timeoutMs
        var last: String? = null
        var changedAt = System.currentTimeMillis()
        while (System.currentTimeMillis() < deadline) {
            val current = focusedCaption()
            if (current != last) {
                last = current
                changedAt = System.currentTimeMillis()
            } else if (System.currentTimeMillis() - changedAt >= 250) {
                return current
            }
            Thread.sleep(50)
        }
        return last
    }

    /**
     * Returns the caption of the focused node. The active window wins, so a
     * menu popup is read instead of the toolbar button that opened it. A menu
     * row exposes its label on a child text node on the TV, while a toolbar
     * button keeps it in its content description.
     */
    private fun focusedCaption(): String? {
        val active = instrumentation.uiAutomation.rootInActiveWindow
        if (active != null && active.packageName == context.packageName) {
            findNode(active) { it.isFocused }?.let { return captionOf(it) }
        }

        runCatching { instrumentation.uiAutomation.windows }
            .getOrNull()
            ?.mapNotNull { it.root }
            ?.forEach { root ->
                if (root.packageName != context.packageName) return@forEach
                findNode(root) { it.isFocused }?.let { return captionOf(it) }
            }
        return null
    }

    /**
     * Reads a node's own caption or, when the focused node is a container, the
     * first caption below it. A menu row exposes its label on a child text node
     * on the TV, while a toolbar button keeps it in its content description.
     */
    private fun captionOf(node: AccessibilityNodeInfo): String? {
        val own = node.text?.toString()?.takeIf { it.isNotBlank() }
            ?: node.contentDescription?.toString()?.takeIf { it.isNotBlank() }
        if (own != null) return own
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            captionOf(child)?.let { return it }
        }
        return null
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

    /** Visible captions per window, for a failure message. */
    private fun windowSummary(): String {
        val roots = mutableListOf<AccessibilityNodeInfo>()
        instrumentation.uiAutomation.rootInActiveWindow?.let { roots += it }
        runCatching { instrumentation.uiAutomation.windows }
            .getOrNull()
            ?.mapNotNull { it.root }
            ?.let { roots += it }

        return roots.joinToString(" ;; ") { root ->
            val captions = mutableListOf<String>()
            collectCaptions(root, captions, limit = 8)
            "${root.packageName}/${root.className}: ${captions.joinToString(" | ")}"
        }
    }

    private fun collectCaptions(
        node: AccessibilityNodeInfo,
        out: MutableList<String>,
        limit: Int,
    ) {
        if (out.size >= limit) return
        val caption = node.text?.toString()?.takeIf { it.isNotBlank() }
            ?: node.contentDescription?.toString()?.takeIf { it.isNotBlank() }
        if (caption != null) out += caption
        for (index in 0 until node.childCount) {
            node.getChild(index)?.let { collectCaptions(it, out, limit) }
        }
    }
}
