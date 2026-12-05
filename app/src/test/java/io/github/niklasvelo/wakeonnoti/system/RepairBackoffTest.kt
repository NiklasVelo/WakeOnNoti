package io.github.niklasvelo.wakeonnoti.system

import io.github.niklasvelo.wakeonnoti.data.Moment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The doctor's pause between automatic repairs (AutoAI task #1434): 2, 5, 15, 30 minutes by the
 * clock since boot, so a clock set back after a failed repair does not hold the next one for as long.
 */
class RepairBackoffTest {
    private val sec = 1_000L
    private val min = 60 * sec
    private val day = 24 * 60 * min

    /** Both clocks of the phone: [wall] can be set to anything, [up] only runs on. */
    private class Clocks(var wall: Long = 1_800_000_000_000L, var up: Long = 3_600_000L, val boot: Int = 7) {
        fun now() = Moment(wall, up, boot)
        fun pass(ms: Long) {
            wall += ms
            up += ms
        }
    }

    @Test
    fun `with nothing failed yet a repair may run at once`() {
        assertTrue(RepairBackoff(Clocks()::now).due())
    }

    @Test
    fun `the pause grows with every failure, 2, 5, 15 and then 30 minutes`() {
        val c = Clocks()
        val b = RepairBackoff(c::now)
        for (pause in listOf(2L, 5L, 15L, 30L, 30L, 30L)) {
            b.failed()
            assertEquals(pause * min, b.pauseMs())
            c.pass(pause * min - 1)
            assertFalse("$pause min", b.due())
            c.pass(1)
            assertTrue("$pause min", b.due())
        }
    }

    @Test
    fun `a clock set back after a failed repair does not stretch the pause`() {
        val c = Clocks()
        val b = RepairBackoff(c::now)
        b.failed()
        c.wall -= day
        c.pass(2 * min - 1)
        assertFalse(b.due())
        c.pass(1)
        assertTrue(b.due())
    }

    @Test
    fun `a clock set forward does not cut it short`() {
        val c = Clocks()
        val b = RepairBackoff(c::now)
        b.failed()
        c.wall += day
        c.pass(min)
        assertFalse(b.due())
    }

    @Test
    fun `a connected check starts over`() {
        val c = Clocks()
        val b = RepairBackoff(c::now)
        repeat(3) { b.failed() }
        b.connected()
        assertTrue(b.due())
        assertEquals(0L, b.pauseMs())
        b.failed()
        assertEquals(2 * min, b.pauseMs())
    }

    @Test
    fun `nothing is kept, so the process after a reboot repairs at once, whatever the clock says`() {
        val c = Clocks()
        RepairBackoff(c::now).failed()
        val afterBoot = Clocks(wall = c.wall - day, up = 20 * sec, boot = 8)
        assertTrue(RepairBackoff(afterBoot::now).due())
    }
}
