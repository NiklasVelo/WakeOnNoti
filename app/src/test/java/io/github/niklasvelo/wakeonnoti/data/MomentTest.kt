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
}
