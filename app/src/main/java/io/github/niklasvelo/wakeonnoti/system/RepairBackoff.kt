package io.github.niklasvelo.wakeonnoti.system

import io.github.niklasvelo.wakeonnoti.data.Moment

/**
 * How long [ListenerDoctor] waits between automatic repairs: 2, 5, 15 and 30 minutes after the 1st,
 * 2nd, 3rd and every later one that failed. A check that finds the listener connected starts over;
 * the Repair button and the app coming to the front do not ask.
 *
 * Measured from the last failure as a rule's cooldown is ([Moment]): by the wall clock, a clock set
 * back a day after a failed repair held every automatic one for that day (AutoAI task #1434). Kept in
 * memory only, so a new process starts without a pause, as after every reboot; the boot count is in
 * the [Moment] all the same.
 *
 * One thread only (the doctor's). No Android in here, so tests reach it.
 */
internal class RepairBackoff(private val now: () -> Moment) {
    private var failures = 0
    private var lastFailure: Moment? = null

    /** Whether an automatic repair may run now. */
    fun due(): Boolean {
        val last = lastFailure ?: return true
        return last.ageAt(now()) >= pauseMs()
    }

    /** A repair left the listener disconnected. */
    fun failed() {
        failures++
        lastFailure = now()
    }

    /** A check found the listener connected. */
    fun connected() {
        failures = 0
        lastFailure = null
    }

    /** The pause after the failures so far; 0 after none. */
    fun pauseMs(): Long = if (failures == 0) 0 else PAUSE_MIN[minOf(failures, PAUSE_MIN.size) - 1] * 60_000L

    companion object {
        private val PAUSE_MIN = longArrayOf(2, 5, 15, 30)
    }
}
