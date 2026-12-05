package io.github.niklasvelo.wakeonnoti.alarm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An alarm's start (AutoAI task #1415): Android refusing the foreground service ends in the fallback
 * notification and a stopped service, never in a crash of the listener's process; the wake lock
 * lasts as long as the alarm may ring, a little more, and never adds up.
 */
class AlarmStartTest {
    /** Like Android's own (12+): ForegroundServiceStartNotAllowedException is an IllegalStateException. */
    private class ForegroundServiceStartNotAllowedException(msg: String) : IllegalStateException(msg)

    /** The Android side: records what the service would do, in order. */
    private class Service(private val refuse: Exception? = null) : AlarmStart.Steps {
        val did = mutableListOf<String>()
        var fallbackFails = false

        override fun foreground() {
            did += "foreground"
            refuse?.let { throw it }
        }

        override fun fallback(e: Exception) {
            did += "fallback ${e.javaClass.simpleName}"
            if (fallbackFails) throw IllegalArgumentException("bad notification")
        }

        override fun keepRinging(e: Exception) {
            did += "keep ringing ${e.javaClass.simpleName}"
        }

        override fun end() {
            did += "end"
        }

        override fun holdAwake(ms: Long) {
            did += "awake $ms"
        }

        override fun ring(first: Boolean) {
            did += if (first) "ring" else "ring on"
        }

        override fun autoStop(ms: Long?) {
            did += "auto-stop $ms"
        }
    }

    private val min = 60_000L

    @Test
    fun `the wake lock lasts the ringing and a minute more`() {
        assertEquals(11 * min, AlarmStart.wakeLockMs(10))
        assertEquals(2 * min, AlarmStart.wakeLockMs(1))
        assertEquals(61 * min, AlarmStart.wakeLockMs(60))
        // the old fixed hour fell short of anything longer
        assertEquals(91 * min, AlarmStart.wakeLockMs(90))
        assertEquals(AlarmStart.WAKE_LOCK_MAX_MS, AlarmStart.wakeLockMs(719))
    }

    @Test
    fun `ringing until stopped holds the lock for the most there is`() {
        assertEquals(12 * 60 * min, AlarmStart.WAKE_LOCK_MAX_MS)
        assertEquals(AlarmStart.WAKE_LOCK_MAX_MS, AlarmStart.wakeLockMs(0))
        // a hand-edited file: as the auto-stop reads it, ring until stopped
        assertEquals(AlarmStart.WAKE_LOCK_MAX_MS, AlarmStart.wakeLockMs(-5))
    }

    @Test
    fun `a longer ringing than the most is held to the most`() {
        assertEquals(AlarmStart.WAKE_LOCK_MAX_MS, AlarmStart.wakeLockMs(720))
        assertEquals(AlarmStart.WAKE_LOCK_MAX_MS, AlarmStart.wakeLockMs(9999))  // the editor's longest
        assertEquals(AlarmStart.WAKE_LOCK_MAX_MS, AlarmStart.wakeLockMs(Int.MAX_VALUE))
    }

    @Test
    fun `the auto-stop is the rule's minutes, or none`() {
        assertEquals(10 * min, AlarmStart.autoStopMs(10))
        assertEquals(9999 * min, AlarmStart.autoStopMs(9999))
        assertEquals(Int.MAX_VALUE * min, AlarmStart.autoStopMs(Int.MAX_VALUE))  // no Int overflow
        assertNull(AlarmStart.autoStopMs(0))
        assertNull(AlarmStart.autoStopMs(-1))
    }

    @Test
    fun `a started alarm holds the phone awake, rings and counts down`() {
        val s = Service()
        assertTrue(AlarmStart(s).start(autoStopMin = 10, ringing = false))
        assertEquals(listOf("foreground", "awake ${11 * min}", "ring", "auto-stop ${10 * min}"), s.did)
    }

    @Test
    fun `an alarm that rings until stopped has no countdown`() {
        val s = Service()
        assertTrue(AlarmStart(s).start(autoStopMin = 0, ringing = false))
        assertEquals(listOf("foreground", "awake ${AlarmStart.WAKE_LOCK_MAX_MS}", "ring", "auto-stop null"), s.did)
    }

    @Test
    fun `a second trigger renews the lock and the countdown with its own minutes, and the sound goes on`() {
        val s = Service()
        assertTrue(AlarmStart(s).start(autoStopMin = 30, ringing = true))
        assertEquals(listOf("foreground", "awake ${31 * min}", "ring on", "auto-stop ${30 * min}"), s.did)
    }

    @Test
    fun `refused with nothing ringing rings through the fallback and ends the service`() {
        val s = Service(ForegroundServiceStartNotAllowedException("startForeground() not allowed"))
        assertFalse(AlarmStart(s).start(autoStopMin = 10, ringing = false))
        // no wake lock, no sound, no countdown left behind
        assertEquals(listOf("foreground", "fallback ForegroundServiceStartNotAllowedException", "end"), s.did)
    }

    @Test
    fun `a SecurityException is a refusal too`() {
        val s = Service(SecurityException("Foreground not allowed as per app op"))
        assertFalse(AlarmStart(s).start(autoStopMin = 0, ringing = false))
        assertEquals(listOf("foreground", "fallback SecurityException", "end"), s.did)
    }

    @Test
    fun `refused while an alarm rings keeps that one ringing`() {
        val s = Service(ForegroundServiceStartNotAllowedException("not allowed"))
        assertTrue(AlarmStart(s).start(autoStopMin = 5, ringing = true))
        assertEquals(
            listOf("foreground", "keep ringing ForegroundServiceStartNotAllowedException", "awake ${6 * min}", "ring on", "auto-stop ${5 * min}"),
            s.did,
        )
    }

    @Test
    fun `the service ends even when the fallback fails`() {
        val s = Service(SecurityException("refused")).apply { fallbackFails = true }
        assertThrows(IllegalArgumentException::class.java) { AlarmStart(s).start(autoStopMin = 10, ringing = false) }
        assertEquals(listOf("foreground", "fallback SecurityException", "end"), s.did)
    }

    @Test
    fun `the log names what Android said and what to do`() {
        val note = AlarmStart.refusedNote(
            ForegroundServiceStartNotAllowedException("startForeground() not allowed due to mAllowStartForeground false"),
            notificationsOn = true,
        )
        assertTrue(note, note.startsWith(
            "Android refused the alarm: ForegroundServiceStartNotAllowedException: startForeground() not allowed due to mAllowStartForeground false\n"
        ))
        assertTrue(note, note.contains("rings through a notification instead"))
        assertTrue(note, note.contains("battery optimization"))
    }

    @Test
    fun `with notifications off the log says the fallback cannot ring either`() {
        val note = AlarmStart.refusedNote(SecurityException("refused"), notificationsOn = false)
        assertTrue(note, note.contains("Notifications for WakeOnNoti are off"))
        assertFalse(note, note.contains("rings through a notification instead"))
    }

    @Test
    fun `an exception without a message, or with a long one`() {
        assertTrue(AlarmStart.refusedNote(SecurityException(), true).startsWith("Android refused the alarm: SecurityException\n"))
        val long = AlarmStart.refusedNote(IllegalStateException("x".repeat(5000)), true)
        assertEquals("Android refused the alarm: IllegalStateException: " + "x".repeat(300), long.lines().first())
    }
}
