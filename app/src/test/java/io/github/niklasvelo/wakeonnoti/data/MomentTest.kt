package io.github.niklasvelo.wakeonnoti.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A moment by both clocks (AutoAI tasks #1431, #1434): how long ago it was goes by the clock since
 * boot within its boot, by the wall clock after a reboot, and then never by less than the uptime.
 */
class MomentTest {
    private val sec = 1_000L
    private val hour = 3600 * sec
    private val day = 24 * hour
    private val t0 = 1_800_000_000_000L
    private val then = Moment(t0, 5 * hour, 7)

    @Test
    fun `within its boot the clock since boot tells, whatever the wall clock says`() {
        assertEquals(10 * sec, then.ageAt(Moment(t0 + 10 * sec, 5 * hour + 10 * sec, 7)))
        assertEquals(10 * sec, then.ageAt(Moment(t0 - day, 5 * hour + 10 * sec, 7)))
        assertEquals(10 * sec, then.ageAt(Moment(t0 + day, 5 * hour + 10 * sec, 7)))
    }

    @Test
    fun `after a reboot the wall clock tells, but never less than the phone is up`() {
        // off for an hour, up for 20 minutes
        assertEquals(hour + 20 * 60 * sec, then.ageAt(Moment(t0 + hour + 20 * 60 * sec, 20 * 60 * sec, 8)))
        // the clock set back a day across it: it was before this boot all the same
        assertEquals(20 * 60 * sec, then.ageAt(Moment(t0 - day, 20 * 60 * sec, 8)))
    }

    @Test
    fun `without a boot count a reboot still shows when the phone has been up for less than back then`() {
        val noCount = then.copy(boot = -1)
        assertEquals(10 * sec, noCount.ageAt(Moment(t0 + 10 * sec, 5 * hour + 10 * sec, -1)))
        assertEquals(20 * 60 * sec, noCount.ageAt(Moment(t0 - day, 20 * 60 * sec, -1)))
    }

    @Test
    fun `what an older version kept by the wall clock alone counts as before this boot`() {
        val old = Moment.byWallClock(t0)
        assertEquals(2 * hour, old.ageAt(Moment(t0 + 2 * hour, hour, 7)))
        assertEquals(hour, old.ageAt(Moment(t0 + 10 * sec, hour, 7)))
        assertEquals(hour, old.ageAt(Moment(t0 - day, hour, 7)))
        // also where Android gives no boot count
        assertEquals(hour, old.ageAt(Moment(t0 - day, hour, -1)))
    }

    @Test
    fun `kept as time, clock since boot and boot count, and read back`() {
        assertEquals("[$t0,${5 * hour},7]", then.toJson().toString())
        assertEquals(then, Moment.parse(then.toJson().toString()))
        assertEquals(Moment(t0, 5, -1), Moment.parse("[$t0,5,-1]"))
        for (other in listOf(null, "", "1800000000000", "[1,2]", "{\"time\":1}", "[\"a\",2,3]")) {
            assertNull(other, Moment.parse(other))
        }
    }

    @Test
    fun `put on today's clocks, within its boot only the wall reading moves`() {
        // the clock set back a day since
        val now = Moment(t0 - day + 10 * sec, 5 * hour + 10 * sec, 7)
        val moved = then.rebased(now)

        assertEquals(Moment(t0 - day, 5 * hour, 7), moved)
        assertEquals(10 * sec, moved.ageAt(now))
        // so after a reboot 2 h later (by the clock as it is now), the day set back no longer counts
        val rebooted = Moment(t0 - day + 2 * hour, 20 * 60 * sec, 8)
        assertEquals(2 * hour, moved.ageAt(rebooted))
        assertEquals(20 * 60 * sec, then.ageAt(rebooted))
    }

    @Test
    fun `put on today's clocks, one from an earlier boot moves into this one`() {
        // off for an hour, up for 20 minutes
        val now = Moment(t0 + hour + 20 * 60 * sec, 20 * 60 * sec, 8)
        val moved = then.rebased(now)

        assertEquals(Moment(t0, -hour, 8), moved)
        assertEquals(then.ageAt(now), moved.ageAt(now))
        // a clock set forward a day in this boot no longer adds a day
        val forward = Moment(t0 + day + hour + 30 * 60 * sec, 30 * 60 * sec, 8)
        assertEquals(hour + 30 * 60 * sec, moved.ageAt(forward))
        assertEquals(day + hour + 30 * 60 * sec, then.ageAt(forward))
    }

    @Test
    fun `without a boot count only the wall reading moves, so a later reboot still shows`() {
        // rebooted, up for less than back then, the clock set back a day
        val now = Moment(t0 - day, 20 * 60 * sec, -1)
        val moved = then.copy(boot = -1).rebased(now)

        assertEquals(Moment(t0 - day - 20 * 60 * sec, 5 * hour, -1), moved)
        assertEquals(20 * 60 * sec, moved.ageAt(now))
        // one by the wall clock alone stays before every boot
        val old = Moment.byWallClock(t0)
        assertEquals(old, old.rebased(Moment(t0 + hour, 20 * 60 * sec, -1)))
    }

    @Test
    fun `kept by the wall clock alone, read as long ago as it says`() {
        val now = Moment(t0, 5 * hour, 7)

        assertEquals(Moment(t0 - 3 * 60 * sec, 5 * hour - 3 * 60 * sec, 7), Moment.fromWallClock(t0 - 3 * 60 * sec, now))
        // ahead of the clock (it was set back since): now
        assertEquals(now, Moment.fromWallClock(t0 + day, now))
        // before this boot: below 0 on the clock since boot
        val before = Moment.fromWallClock(t0 - 7 * hour, now)
        assertEquals(Moment(t0 - 7 * hour, -2 * hour, 7), before)
        assertEquals(7 * hour, before.ageAt(now))
        // without a boot count the same within this boot, and before it one by the wall clock alone
        val noCount = now.copy(boot = -1)
        assertEquals(Moment(t0 - 3 * 60 * sec, 5 * hour - 3 * 60 * sec, -1), Moment.fromWallClock(t0 - 3 * 60 * sec, noCount))
        assertEquals(Moment.byWallClock(t0 - 7 * hour), Moment.fromWallClock(t0 - 7 * hour, noCount))
    }
}
