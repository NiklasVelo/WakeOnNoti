package io.github.niklasvelo.wakeonnoti.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The doctor's loud notification (AutoAI task #1410): notification access that was switched off is
 * reported once per loss, also over process restarts, and once more after it was granted in between.
 */
class OutageNoticeTest {
    private class Prefs : OutageNotice.Memory {
        override var hadAccess = false
        override var accessLossReported = false
    }

    /**
     * The phone: what is in the prefs and on the screen outlives a process, the [OutageNotice] does
     * not. Its calls are what ListenerDoctor makes of what it finds.
     */
    private class Phone {
        val prefs = Prefs()
        /** POST_NOTIFICATIONS: without it Android drops what is posted. */
        var canNotify = true
        /** Every notification the user got to see: "off" (access is off) or "gone" (listener gone). */
        val posted = mutableListOf<String>()
        /** The one on the screen now. */
        var showing: String? = null
        var cancels = 0
        var notice = start()

        /** The process ends and a new one starts: a boot, the watchdog job, opening the app. */
        fun restart() {
            notice = start()
        }

        private fun start() = OutageNotice(
            prefs,
            post = { noAccess ->
                if (canNotify) {
                    val what = if (noAccess) "off" else "gone"
                    posted += what
                    showing = what
                }
                canNotify
            },
            cancel = {
                cancels++
                showing = null
            },
        )
    }

    /** A phone on which the listener has worked. */
    private fun listening() = Phone().apply { notice.connected() }

    @Test
    fun accessThatWasNeverThereIsNoLoss() {
        val phone = Phone()
        phone.notice.accessOff()
        phone.restart()
        phone.notice.accessOff()
        assertEquals(emptyList<String>(), phone.posted)
        assertFalse(phone.prefs.accessLossReported)
    }

    @Test
    fun switchedOffAccessIsReportedOnceWhateverTheProcessDoes() {
        val phone = listening()
        phone.notice.accessOff()
        phone.notice.accessOff()  // the next check, 2 minutes later
        assertEquals(listOf("off"), phone.posted)
        assertTrue(phone.prefs.accessLossReported)

        repeat(3) {
            phone.restart()
            phone.notice.accessOff()
        }
        assertEquals(listOf("off"), phone.posted)
        assertEquals("the notice stays until access is on again", "off", phone.showing)

        phone.showing = null  // dismissed or lost in a reboot: not said again either
        phone.restart()
        phone.notice.accessOff()
        assertEquals(listOf("off"), phone.posted)
        assertNull(phone.showing)
    }

    @Test
    fun theNextLossAfterAccessWasGrantedIsReportedOnceAgain() {
        val phone = listening()
        phone.notice.accessOff()
        phone.notice.connected()
        assertNull(phone.showing)
        assertFalse(phone.prefs.accessLossReported)

        phone.notice.accessOff()
        phone.restart()
        phone.notice.accessOff()
        assertEquals(listOf("off", "off"), phone.posted)
    }

    @Test
    fun aNoticeOfAnEarlierProcessIsTakenBackWhenAccessIsOnAgain() {
        val phone = listening()
        phone.notice.accessOff()
        phone.restart()  // granting access starts the app anew
        phone.notice.connected()
        assertNull(phone.showing)
        assertFalse(phone.prefs.accessLossReported)
    }

    @Test
    fun grantedAccessCountsBeforeTheListenerIsConnected() {
        val phone = listening()
        phone.notice.accessOff()
        phone.restart()
        phone.notice.accessOn()  // access is on, Android has not bound the listener yet
        assertNull(phone.showing)
        assertFalse(phone.prefs.accessLossReported)

        phone.notice.accessOff()
        assertEquals(listOf("off", "off"), phone.posted)
    }

    @Test
    fun aLossNobodyCouldSeeIsReportedOnceItCanBeSeen() {
        val phone = listening()
        phone.canNotify = false
        phone.notice.accessOff()
        phone.restart()
        phone.notice.accessOff()
        assertFalse(phone.prefs.accessLossReported)

        phone.canNotify = true
        phone.notice.accessOff()
        phone.restart()
        phone.notice.accessOff()
        assertEquals(listOf("off"), phone.posted)
    }

    @Test
    fun aListenerThatStaysGoneIsReportedOncePerOutageAndProcess() {
        val phone = listening()
        phone.notice.accessOn()
        phone.notice.stillGone()
        phone.notice.stillGone()
        assertEquals(listOf("gone"), phone.posted)

        phone.notice.connected()
        assertNull(phone.showing)
        phone.notice.stillGone()
        assertEquals(listOf("gone", "gone"), phone.posted)

        phone.restart()
        phone.notice.accessOn()
        assertEquals("the check alone takes nothing back", "gone", phone.showing)
        phone.notice.stillGone()
        assertEquals(listOf("gone", "gone", "gone"), phone.posted)
    }

    @Test
    fun accessSwitchedOffAfterAGoneListenerIsReportedOnce() {
        // "turn notification access off and on again" is what the app advises for a gone listener
        val phone = listening()
        phone.notice.stillGone()
        phone.notice.accessOff()
        phone.notice.accessOff()
        phone.restart()
        phone.notice.accessOff()
        assertEquals(listOf("gone", "off"), phone.posted)
        assertEquals("off", phone.showing)
    }

    @Test
    fun aListenerStillGoneAfterAccessIsBackIsReportedAgain() {
        val phone = listening()
        phone.notice.stillGone()
        phone.notice.accessOff()
        phone.notice.accessOn()
        assertNull(phone.showing)
        phone.notice.stillGone()
        assertEquals(listOf("gone", "off", "gone"), phone.posted)
        assertEquals("gone", phone.showing)

        phone.notice.connected()
        assertNull(phone.showing)
    }

    @Test
    fun aHealthyListenerTakesNothingBack() {
        val phone = listening()
        repeat(5) { phone.notice.connected() }
        phone.restart()
        phone.notice.accessOn()
        phone.notice.connected()
        assertEquals(0, phone.cancels)
        assertEquals(emptyList<String>(), phone.posted)
    }
}
