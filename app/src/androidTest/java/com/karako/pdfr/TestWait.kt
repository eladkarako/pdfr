package com.karako.pdfr

/**
 * Bounded waits shared by the instrumented tests.
 *
 * A fixed `Thread.sleep` is the right tool between an input event and the frame
 * it causes: there is no state to observe yet. A wait for a *state* (a node
 * exists, the window is focused, the IME is gone) should poll with a deadline
 * instead. It returns as soon as the state is true, so a fast device does not
 * pay the full timeout, and a slow device fails with a reason instead of
 * reading a half-applied frame.
 *
 * The condition is always evaluated once more after the deadline: a state that
 * becomes true exactly as the timer expires still counts, which removes the
 * "passed on the emulator, failed on the CI machine" edge.
 */
internal object TestWait {

    /** How often a poll re-reads the device by default. */
    const val INTERVAL_MS = 100L

    fun until(
        timeoutMs: Long = 5_000,
        intervalMs: Long = INTERVAL_MS,
        condition: () -> Boolean,
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(intervalMs)
        }
        return condition()
    }

    /** First non-null value produced before [timeoutMs], or null. */
    fun <T : Any> value(
        timeoutMs: Long = 5_000,
        intervalMs: Long = INTERVAL_MS,
        supplier: () -> T?,
    ): T? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            supplier()?.let { return it }
            Thread.sleep(intervalMs)
        }
        return supplier()
    }

    /**
     * The first value that has not changed for [stableForMs].
     *
     * Focus is reported before the window really takes it, and it can flicker
     * out for a frame. Acting on a single read therefore hits the control that
     * is about to lose focus. This returns the value only after it has held
     * still, or the last value seen when the deadline expires.
     */
    fun <T> stable(
        timeoutMs: Long = 2_000,
        stableForMs: Long = 250,
        intervalMs: Long = 50,
        supplier: () -> T,
    ): T? {
        val deadline = System.currentTimeMillis() + timeoutMs
        var last: T? = null
        var changedAt = System.currentTimeMillis()
        while (System.currentTimeMillis() < deadline) {
            val current = supplier()
            if (current != last) {
                last = current
                changedAt = System.currentTimeMillis()
            } else if (System.currentTimeMillis() - changedAt >= stableForMs) {
                return current
            }
            Thread.sleep(intervalMs)
        }
        return last
    }
}
