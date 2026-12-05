package io.github.niklasvelo.wakeonnoti.system

/**
 * When ListenerDoctor's loud notification is posted, and when it is taken back (AutoAI task #1410).
 *
 * Switched off notification access is reported once per loss: the user may have done it on purpose,
 * and up to 0.4.1 every new process (a boot, the watchdog job, opening the app) said it again. That
 * it was said is kept in [Memory], across process starts, until access is on again; the next loss is
 * said once again. The status in the app shows it all along.
 *
 * A listener that stays gone although access is on is reported once per outage and process.
 *
 * Both are the same notification, so the newer one replaces the other. Called on the doctor's thread
 * only. No Android in it: unit-tested.
 */
internal class OutageNotice(
    private val memory: Memory,
    /** Posts the notification; false if Android shows none of this app's. */
    private val post: (noAccess: Boolean) -> Boolean,
    /** Takes it off the screen, if it is there. */
    private val cancel: () -> Unit,
) {
    /** SharedPreferences on the phone, plain fields in tests. */
    interface Memory {
        /** The listener was connected before: without that, access that is off was never lost. */
        var hadAccess: Boolean
        /** The user was told about the present loss of access. */
        var accessLossReported: Boolean
    }

    /** This process said that the listener is gone, and that notice has not been taken back. */
    private var goneReported = false

    fun accessOff() {
        if (!memory.hadAccess || memory.accessLossReported) return
        // one nobody can see has told nobody: say it once it can be seen
        if (!post(true)) return
        memory.accessLossReported = true
        goneReported = false  // replaced by this one
    }

    /** Access is on, the listener connected or not. */
    fun accessOn() {
        if (!memory.accessLossReported) return
        cancel()  // it says that access is off; it may well be from an earlier process
        memory.accessLossReported = false
    }

    /** Access is on and the listener connected. */
    fun connected() {
        memory.hadAccess = true
        accessOn()
        if (goneReported) {
            cancel()
            goneReported = false
        }
    }

    /** Access is on and the listener is still gone after a repair. */
    fun stillGone() {
        if (goneReported) return
        post(false)
        goneReported = true
    }
}
