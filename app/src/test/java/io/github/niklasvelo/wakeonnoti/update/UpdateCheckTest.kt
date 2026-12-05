package io.github.niklasvelo.wakeonnoti.update

import io.github.niklasvelo.wakeonnoti.data.Moment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The background update check every 6 hours (AutoAI task #1434): measured like a rule's cooldown, so a
 * clock set back neither holds it until the clock has caught up nor does a reboot, and what 0.4.1
 * and older kept by the wall clock alone still counts.
 */
class UpdateCheckTest {
    private val sec = 1_000L
    private val hour = 3600 * sec
    private val day = 24 * hour
    private val every = Updater.BACKGROUND_EVERY_MS

    /** A phone with both its clocks: [wall] can be set to anything, [up] only runs on, until a reboot. */
    private class Phone(var wall: Long = 1_800_000_000_000L, var up: Long = 2 * 3600_000L, var boot: Int = 7) {
        /** What the prefs hold: [kept] in this form, [before] as 0.4.1 kept it. */
        var kept: String? = null
        var before: Long? = null

        fun now() = Moment(wall, up, boot)
        fun pass(ms: Long) {
            wall += ms
            up += ms
        }

        fun reboot(off: Long, since: Long) {
            wall += off + since
            up = since
            if (boot >= 0) boot++
        }

        fun due() = Updater.backgroundDue(Updater.lastChecked(kept, before), now())

        /** A check that got an answer, as Updater.checked keeps it; the old key goes with it. */
        fun check() {
            kept = now().toJson().toString()
            before = null
        }
    }

    @Test
    fun `never checked, it is due at once`() {
        assertTrue(Phone().due())
    }

    @Test
    fun `due 6 hours after the last check, not a millisecond sooner`() {
        val p = Phone()
        p.check()
        p.pass(every - 1)
        assertFalse(p.due())
        p.pass(1)
        assertTrue(p.due())
    }

    @Test
    fun `a clock set back a day does not hold the check for a day`() {
        val p = Phone()
        p.check()
        p.pass(hour)
        p.wall -= day
        p.pass(every - hour - 1)
        assertFalse(p.due())
        p.pass(1)
        assertTrue(p.due())
    }

    @Test
    fun `a clock set forward does not bring it sooner`() {
        val p = Phone()
        p.check()
        p.wall += day
        p.pass(hour)
        assertFalse(p.due())
    }

    @Test
    fun `after a reboot the wall clock tells how long ago the check was`() {
        val p = Phone()
        p.check()
        p.pass(2 * hour)
        p.reboot(off = hour, since = hour)
        assertFalse(p.due())
        p.pass(2 * hour)
        assertTrue(p.due())
    }

    @Test
    fun `with the clock set back across a reboot, it is due 6 hours after the boot at the latest`() {
        for (boot in listOf(7, -1)) {
            // without a boot count a reboot shows only while the phone has been up for less than
            // back then, so here it was up longer before (a shorter time: MomentTest)
            val p = Phone(boot = boot, up = 8 * hour)
            p.check()
            p.reboot(off = 10 * sec, since = 20 * sec)
            p.wall -= day
            p.pass(every - 20 * sec - 1)
            assertFalse("boot=$boot", p.due())
            p.pass(1)
            assertTrue("boot=$boot", p.due())
        }
    }

    @Test
    fun `what 0_4_1 kept by the wall clock counts by it, or by the uptime where that is longer`() {
        // checked 5 hours ago by the wall clock, the phone up for one: due at 6 by the wall clock
        val p = Phone(up = hour)
        p.before = p.wall - 5 * hour
        assertFalse(p.due())
        p.pass(hour)
        assertTrue(p.due())
        // checked an hour ago, the phone up for 2: nothing says that was in this boot, so it counts
        // as before it, and is due once the phone has been up 6 hours
        val q = Phone(up = 2 * hour)
        q.before = q.wall - hour
        q.pass(4 * hour - 1)
        assertFalse(q.due())
        q.pass(1)
        assertTrue(q.due())
        // a phone up 6 hours or longer checks at once, after the update to this version
        val longUp = Phone(up = every)
        longUp.before = longUp.wall - 10 * sec
        assertTrue(longUp.due())
    }

    @Test
    fun `what 0_4_1 kept with the clock set back since holds the check no longer than 6 hours of uptime`() {
        val p = Phone(up = hour)
        p.before = p.wall + day
        assertFalse(p.due())
        p.pass(every - hour - 1)
        assertFalse(p.due())
        p.pass(1)
        assertTrue(p.due())
    }

    @Test
    fun `the next check replaces the old form, and the new one counts first`() {
        val p = Phone(up = every)
        p.before = p.wall - 10 * sec
        assertTrue(p.due())
        p.check()
        assertNull(p.before)
        assertFalse(p.due())
        // should both be there, the new one counts
        p.before = p.wall - day
        assertFalse(p.due())
    }

    @Test
    fun `what cannot be read counts as no check`() {
        assertNull(Updater.lastChecked("garbage", null))
        assertNull(Updater.lastChecked(null, 0))
        val p = Phone()
        assertEquals(Moment.byWallClock(p.wall), Updater.lastChecked("[1,2]", p.wall))
        assertTrue(Updater.backgroundDue(null, p.now()))
    }
}
